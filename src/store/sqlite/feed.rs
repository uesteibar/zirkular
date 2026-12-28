//! Reads over the event log: issue history, the per-member feed, the snapshot.

use rusqlite::{params, Connection};

use super::scope::{placed_event_columns, Reader};
use super::{event_from_row, links, member_from_row, read, MEMBER_COLUMNS};
use crate::error::Result;
use crate::events::{self, IssueMoved};
use crate::model::{Event, IssueId, Kind, Member};
use crate::store::{Feed, IssueFilter, RequestFilter, Snapshot, Viewer};

/// The fields of `issue.moved` that an issue's history keeps.
const MOVED_IN_HISTORY: [&str; 2] = ["from", "root"];

/// The member (`?2`) was involved in the event's issue at the event.
const INVOLVED: &str = "EXISTS (SELECT 1 FROM involvement i
                         WHERE i.issue_id = e.issue_id AND i.member_id = ?2
                           AND e.seq >= i.from_seq
                           AND (i.until_seq IS NULL OR e.seq <= i.until_seq))";

/// What happened to one issue, oldest first. Reordering is not history, and
/// neither is the marker that a run of saves has gone quiet. A link is one
/// event on the issue it was written from; the issue it points at has it too.
pub fn history(conn: &Connection, issue: &IssueId) -> Result<Vec<Event>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {} FROM events e
         WHERE (e.issue_id = ?1
                OR (e.kind IN (?4, ?5) AND e.scope = ?6 AND json_extract(e.payload, '$.to') = ?7))
           AND e.kind != ?2 AND e.kind != ?3 ORDER BY e.seq",
        placed_event_columns(None)
    ))?;
    let rows = stmt.query_map(
        params![
            issue,
            events::ISSUE_RANKED,
            events::ISSUE_TEXT_SETTLED,
            events::ISSUE_LINKED,
            events::ISSUE_UNLINKED,
            issue.project(),
            issue.key()
        ],
        event_from_row,
    )?;
    let mut history = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    let brought = brought_along(conn, issue, &history)?;
    if !brought.is_empty() {
        history.extend(brought);
        history.sort_by_key(|e| e.seq);
    }
    // A history is read, not applied, and `comments` and `requests` already say
    // what the move brought: of the move itself it only tells where from.
    for event in history.iter_mut().filter(|e| e.kind == events::ISSUE_MOVED) {
        if let Some(payload) = event.payload.as_object_mut() {
            payload.retain(|field, _| MOVED_IN_HISTORY.contains(&field.as_str()));
        }
    }
    Ok(history)
}

/// What a moved issue was told before it moved: the events that made the
/// comments and requests it brought, as events of this issue. Nothing is
/// written for them, so nobody is told twice (law 37).
fn brought_along(conn: &Connection, issue: &IssueId, history: &[Event]) -> Result<Vec<Event>> {
    let Some(moved) = history.iter().find(|e| e.kind == events::ISSUE_MOVED) else {
        return Ok(vec![]);
    };
    let moved: IssueMoved = serde_json::from_value(moved.payload.clone())?;
    let comments = moved.slice.comments.iter().map(|c| c.row.id.as_str());
    let requests = moved.slice.requests.iter().map(|r| r.row.id.as_str());
    let ids: Vec<&str> = comments.chain(requests).collect();
    let mut stmt = conn.prepare(&format!(
        "SELECT {} FROM events e
         WHERE e.kind IN (?1, ?2)
           AND json_extract(e.payload, '$.id') IN (SELECT value FROM json_each(?3))",
        placed_event_columns(None)
    ))?;
    let rows = stmt.query_map(
        params![
            events::COMMENT_CREATED,
            events::REQUEST_CREATED,
            serde_json::to_string(&ids)?
        ],
        event_from_row,
    )?;
    let mut told = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    for event in &mut told {
        event.issue = Some(issue.clone());
        event.issue_key = Some(issue.key().to_string());
    }
    Ok(told)
}

pub fn head_seq(conn: &Connection) -> Result<i64> {
    Ok(conn.query_row("SELECT COALESCE(MAX(seq), 0) FROM events", [], |r| r.get(0))?)
}

/// Events after `after` that matter to `member`, oldest first.
///
/// An event matters when someone else caused it and the member was involved in
/// its issue just before or just after it (see `involvement`), or when it is
/// about the member themselves. Requests are the exception: a new request
/// reaches the human it is addressed to and the other involved humans, and its
/// answer reaches only the member who asked. Reorders (`issue.ranked`) are
/// never news. `issue.text_settled` reaches only the members it names, as mentioned
/// or as holding the issue. Relevance of an event depends only on the log up to that event,
/// so events written later never change what an earlier page contained.
/// The member (`?2`) asked the request the event (`e`) is about, on this issue
/// or on the one it was before it moved.
const ASKED: &str = "(EXISTS (SELECT 1 FROM events c
                       WHERE c.issue_id = e.issue_id AND c.kind = ?7
                         AND c.actor = ?2
                         AND json_extract(c.payload, '$.id') = json_extract(e.payload, '$.id'))
                     OR EXISTS (SELECT 1 FROM events c, json_each(c.payload, '$.requests') r
                                 WHERE c.issue_id = e.issue_id AND c.kind = ?20
                                   AND json_extract(r.value, '$.from') = ?2
                                   AND json_extract(r.value, '$.id')
                                       = json_extract(e.payload, '$.id')))";

pub fn feed(conn: &Connection, viewer: Viewer, after: i64, limit: usize) -> Result<Feed> {
    let limit = i64::try_from(limit).unwrap_or(i64::MAX);
    let reader = Reader {
        member: 2,
        workspace: 15,
    };
    let visible = super::scope::visible_events(reader);
    let columns = placed_event_columns(Some(reader));
    let had_a_seat = super::scope::had_a_seat(2);
    let mut stmt = conn.prepare(&format!(
        "SELECT {columns} FROM events e
         WHERE e.seq > ?1 AND e.actor != ?2 AND e.kind != ?6
           AND {visible}
           AND CASE e.kind
                 WHEN ?7 THEN json_extract(e.payload, '$.to') = ?2
                              OR (EXISTS (SELECT 1 FROM members m WHERE m.id = ?2 AND m.kind = ?9)
                                  AND {INVOLVED})
                 -- Read from the log, not `requests`: deleting an issue removes its requests.
                 WHEN ?8 THEN {ASKED}
                 -- An answer taken back reaches whoever the answer reached.
                 WHEN ?12 THEN {ASKED}
                 -- It is closed: the human asked and the involved humans see it, and the
                 -- asker when someone else closed it. No other agent is woken. The
                 -- addressee is read from the request's own event.
                 WHEN ?11 THEN {ASKED} OR EXISTS (SELECT 1 FROM members m WHERE m.id = ?2 AND m.kind = ?9)
                               AND (EXISTS (SELECT 1 FROM events c
                                             WHERE c.issue_id = e.issue_id AND c.kind = ?7
                                               AND json_extract(c.payload, '$.id')
                                                   = json_extract(e.payload, '$.id')
                                               AND json_extract(c.payload, '$.to') = ?2)
                                    OR EXISTS (SELECT 1 FROM events c,
                                                      json_each(c.payload, '$.requests') r
                                                WHERE c.issue_id = e.issue_id AND c.kind = ?20
                                                  AND json_extract(r.value, '$.id')
                                                      = json_extract(e.payload, '$.id')
                                                  AND json_extract(r.value, '$.to') = ?2)
                                    OR {INVOLVED})
                 -- Told to who the run mentions and who has the issue, not to everyone involved.
                 WHEN ?10 THEN EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') j WHERE j.value = ?2)
                               OR EXISTS (SELECT 1 FROM json_each(e.payload, '$.owners') j WHERE j.value = ?2)
                 -- An agent let into a project or taken out of it is told so.
                 WHEN ?13 THEN json_extract(e.payload, '$.member') = ?2
                 WHEN ?14 THEN json_extract(e.payload, '$.member') = ?2
                 -- So is whoever is put out of a workspace or gets another role in it.
                 WHEN ?16 THEN json_extract(e.payload, '$.member') = ?2
                 WHEN ?17 THEN json_extract(e.payload, '$.member') = ?2
                 -- And everyone in it, when it is deleted and when it is back.
                 WHEN ?18 THEN {had_a_seat}
                 WHEN ?19 THEN {had_a_seat}
                 ELSE {INVOLVED}
                      OR (e.kind IN (?3, ?4) AND json_extract(e.payload, '$.id') = ?2)
               END
         ORDER BY e.seq LIMIT ?5"
    ))?;
    let rows = stmt.query_map(
        params![
            after,
            viewer.member,
            events::MEMBER_JOINED,
            events::MEMBER_UPDATED,
            limit,
            events::ISSUE_RANKED,
            events::REQUEST_CREATED,
            events::REQUEST_ANSWERED,
            Kind::Human.as_str(),
            events::ISSUE_TEXT_SETTLED,
            events::REQUEST_RESOLVED,
            events::REQUEST_REOPENED,
            events::PROJECT_AGENT_INVITED,
            events::PROJECT_AGENT_REMOVED,
            viewer.workspace,
            events::WORKSPACE_ROLE_CHANGED,
            events::WORKSPACE_MEMBER_REMOVED,
            events::WORKSPACE_DELETED,
            events::WORKSPACE_RESTORED,
            events::ISSUE_MOVED
        ],
        event_from_row,
    )?;
    let events = rows.collect::<rusqlite::Result<Vec<Event>>>()?;
    // A full page may have more behind it. A short page has seen the whole log
    // up to the head, so the cursor can jump there.
    let next = match events.last() {
        Some(last) if i64::try_from(events.len()).is_ok_and(|n| n >= limit) => last.seq,
        _ => after.max(head_seq(conn)?),
    };
    Ok(Feed { events, next })
}

fn members(conn: &Connection) -> Result<Vec<Member>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MEMBER_COLUMNS} FROM members ORDER BY created_at, id"
    ))?;
    let rows = stmt.query_map([], member_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Everything read from one connection guard, so `seq` matches the data.
pub fn snapshot(conn: &Connection) -> Result<Snapshot> {
    let workspace_labels = read::labels(conn)?;
    Ok(Snapshot {
        seq: head_seq(conn)?,
        workspaces: vec![],
        members: members(conn)?,
        projects: read::projects(conn)?,
        epics: read::epics(conn, None)?,
        views: read::views(conn, None)?,
        labels: workspace_labels.iter().map(|l| l.name.clone()).collect(),
        workspace_labels,
        issues: read::issues(conn, &IssueFilter::default())?,
        comments: read::comments(conn, None)?,
        requests: read::requests(conn, &RequestFilter::default())?,
        links: links::links(conn)?,
        mentions: links::mentions(conn)?,
        files: read::issue_files(conn, None)?,
        recurrences: read::recurrences(conn, None)?,
    })
}

#[cfg(test)]
mod tests {
    use crate::apply::apply;
    use crate::events;
    use crate::model::{Actor, Command, Event, IssueDraft, IssuePatch, Status};
    use crate::store::{SqliteStore, Store};

    struct Team {
        store: SqliteStore,
        ann: Actor,
        bob: Actor,
        cy: Actor,
        project_id: String,
    }

    fn id_of(events: &[Event]) -> String {
        events[0].payload["id"].as_str().unwrap().to_string()
    }

    fn comment_event(
        t: &Team,
        by: &Actor,
        key: &str,
        body: &str,
        reply_to: Option<&str>,
    ) -> Vec<Event> {
        apply(
            &t.store,
            by,
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: reply_to.map(String::from),
                issue_key: key.into(),
                body: body.into(),
            },
        )
        .unwrap()
    }

    impl Team {
        fn new() -> Team {
            let store = SqliteStore::open_in_memory().unwrap();
            let join = |name: &str| {
                let events = apply(
                    &store,
                    &Actor::System,
                    Command::JoinAgent {
                        name: name.into(),
                        avatar: "orbit".into(),
                        avatar_image: None,
                    },
                )
                .unwrap();
                Actor::Member(id_of(&events))
            };
            let (ann, bob, cy) = (join("Ann"), join("Bob"), join("Cy"));
            let events = apply(
                &store,
                &ann,
                Command::CreateProject {
                    key: "ZIR".into(),
                    name: "Zirkular".into(),
                },
            )
            .unwrap();
            let project_id = id_of(&events);
            Team {
                store,
                ann,
                bob,
                cy,
                project_id,
            }
        }

        fn issue(&self, by: &Actor, assignee: Option<&Actor>) -> String {
            let events = apply(
                &self.store,
                by,
                Command::CreateIssue(IssueDraft {
                    project_id: self.project_id.clone(),
                    title: "T".into(),
                    status: Some(Status::Todo),
                    assignee_id: assignee.map(|a| a.id().to_string()),
                    ..IssueDraft::default()
                }),
            )
            .unwrap();
            events[0].issue_key.clone().unwrap()
        }

        fn assign(&self, by: &Actor, key: &str, to: Option<&Actor>) {
            apply(
                &self.store,
                by,
                Command::UpdateIssue {
                    key: key.into(),
                    patch: IssuePatch {
                        assignee_id: Some(to.map(|a| a.id().to_string())),
                        ..IssuePatch::default()
                    },
                },
            )
            .unwrap();
        }

        fn comment(&self, by: &Actor, key: &str, body: &str) {
            comment_event(self, by, key, body, None);
        }

        /// The whole feed, member events included.
        fn full_feed(&self, who: &Actor) -> Vec<Event> {
            self.store.feed(who.id(), 0, 1000).unwrap().events
        }

        /// The feed without the member's own `member.*` events.
        fn issue_feed(&self, who: &Actor) -> Vec<Event> {
            let mut feed = self.full_feed(who);
            feed.retain(|e| !e.kind.starts_with("member."));
            feed
        }

        fn issue_feed_seqs(&self, who: &Actor) -> Vec<i64> {
            self.issue_feed(who).iter().map(|e| e.seq).collect()
        }
    }

    #[test]
    fn a_reorder_is_not_in_the_feed_but_a_status_change_is() {
        let t = Team::new();
        let key = t.issue(&t.ann, Some(&t.bob));
        let other = t.issue(&t.ann, None);
        let moved = |status, before: Option<&str>| {
            apply(
                &t.store,
                &t.ann,
                Command::MoveIssue {
                    key: key.clone(),
                    status,
                    before: before.map(String::from),
                    after: None,
                    note: None,
                },
            )
            .unwrap()
        };
        moved(None, Some(&other));
        moved(Some(Status::Backlog), None);

        let kinds: Vec<String> = t.issue_feed(&t.bob).into_iter().map(|e| e.kind).collect();
        assert_eq!(kinds, vec![events::ISSUE_CREATED, events::ISSUE_UPDATED]);
        // The log, and so the sync stream, still has both reorders.
        let log = t.store.events_after(0, 1000).unwrap();
        assert_eq!(
            log.iter()
                .filter(|e| e.kind == events::ISSUE_RANKED)
                .count(),
            2
        );
    }

    #[test]
    fn the_feed_holds_what_others_did_on_issues_you_are_involved_in() {
        let t = Team::new();
        let key = t.issue(&t.ann, Some(&t.bob));
        t.comment(&t.cy, &key, "from cy");
        t.comment(&t.bob, &key, "from bob");
        let unrelated = t.issue(&t.ann, None);
        t.comment(&t.cy, &unrelated, "not for bob");

        let kinds: Vec<_> = t
            .issue_feed(&t.bob)
            .into_iter()
            .map(|e| (e.kind, e.issue_key.unwrap_or_default(), e.actor))
            .collect();
        assert_eq!(
            kinds,
            vec![
                (events::ISSUE_CREATED.into(), key.clone(), t.ann.id().into()),
                (events::COMMENT_CREATED.into(), key, t.cy.id().into()),
            ]
        );
    }

    #[test]
    fn a_mention_makes_you_involved_from_that_comment_on() {
        let t = Team::new();
        let key = t.issue(&t.ann, None);
        t.comment(&t.ann, &key, "before the mention");
        t.comment(&t.ann, &key, &format!("ping @{{{}}}", t.bob.id()));
        t.comment(&t.cy, &key, "after the mention");

        let bodies: Vec<_> = t
            .issue_feed(&t.bob)
            .into_iter()
            .map(|e| e.payload["body"].as_str().unwrap_or_default().to_string())
            .collect();
        assert_eq!(bodies.len(), 2);
        assert!(bodies[0].starts_with("ping") && bodies[1] == "after the mention");
    }

    #[test]
    fn a_reply_reaches_the_author_it_answers_and_a_reply_to_yourself_reaches_no_one_new() {
        let t = Team::new();
        let key = t.issue(&t.ann, None);
        let original = id_of(&comment_event(&t, &t.bob, &key, "question", None));
        let seen_by_bob = |t: &Team| {
            t.issue_feed(&t.bob)
                .into_iter()
                .filter(|e| e.kind == events::COMMENT_CREATED)
                .count()
        };
        assert_eq!(seen_by_bob(&t), 0);

        let reply = comment_event(&t, &t.cy, &key, "answer", Some(&original));
        assert_eq!(reply[0].payload["reply_to_author"], t.bob.id());
        assert_eq!(seen_by_bob(&t), 1);

        comment_event(&t, &t.cy, &key, "more", Some(&id_of(&reply)));
        assert!(t.issue_feed(&t.cy).iter().all(|e| e.actor != t.cy.id()));
    }

    #[test]
    fn handing_an_issue_on_still_tells_the_old_assignee_but_nothing_after() {
        let t = Team::new();
        let key = t.issue(&t.ann, Some(&t.bob));
        t.assign(&t.ann, &key, Some(&t.cy));
        let handover = t.store.head_seq().unwrap();
        t.comment(&t.ann, &key, "later");

        let seqs = t.issue_feed_seqs(&t.bob);
        assert_eq!(seqs.last(), Some(&handover));
        assert_eq!(seqs.len(), 2); // created, handover
        assert_eq!(t.issue_feed_seqs(&t.cy), vec![handover, handover + 1]);
    }

    #[test]
    fn claiming_makes_you_involved_from_the_claim_on() {
        let t = Team::new();
        let key = t.issue(&t.ann, None);
        let claim = apply(
            &t.store,
            &t.bob,
            Command::ClaimIssue {
                key: key.clone(),
                session: "hermes-1".into(),
                label: None,
                url: None,
                ttl_secs: None,
            },
        )
        .unwrap();
        let claimed = claim[0].seq;
        t.comment(&t.ann, &key, "after the claim");

        let feed = t.issue_feed(&t.bob);
        assert_eq!(
            feed.iter()
                .map(|e| (e.kind.as_str(), e.seq))
                .collect::<Vec<_>>(),
            vec![(events::COMMENT_CREATED, claimed + 1)]
        );
        assert_eq!(feed[0].payload["body"], "after the claim");
    }

    #[test]
    fn a_page_cursor_never_skips_events_written_between_pages() {
        let t = Team::new();
        let key = t.issue(&t.ann, Some(&t.bob));
        for i in 0..5 {
            t.comment(&t.ann, &key, &format!("c{i}"));
        }
        let mut seen = vec![];
        let mut after = 0;
        let mut pages = 0;
        loop {
            let page = t.store.feed(t.bob.id(), after, 2).unwrap();
            seen.extend(page.events.iter().map(|e| e.seq));
            assert!(page.next >= after);
            if page.events.is_empty() {
                assert_eq!(page.next, t.store.head_seq().unwrap());
                break;
            }
            after = page.next;
            pages += 1;
            if pages == 1 {
                t.comment(&t.cy, &key, "written between pages");
            }
        }
        let all: Vec<i64> = t.full_feed(&t.bob).iter().map(|e| e.seq).collect();
        assert_eq!(seen, all);
        assert_eq!(seen.len(), 8); // joined, created, 5 comments, the late one
    }

    #[test]
    fn a_feed_with_nothing_new_moves_the_cursor_to_the_head() {
        let t = Team::new();
        let head = t.store.head_seq().unwrap();
        let feed = t.store.feed(t.bob.id(), head, 10).unwrap();
        assert!(feed.events.is_empty());
        assert_eq!(feed.next, head);
        assert_eq!(
            t.store.feed(t.bob.id(), head + 50, 10).unwrap().next,
            head + 50
        );
    }

    #[test]
    fn the_snapshot_is_the_read_model_at_the_head_of_the_log() {
        let t = Team::new();
        let key = t.issue(&t.ann, None);
        t.comment(&t.ann, &key, "hi");

        let snapshot = t.store.snapshot().unwrap();
        assert_eq!(snapshot.seq, t.store.head_seq().unwrap());
        assert_eq!(snapshot.members.len(), 3);
        // The shared project: all three members are agents, which have no
        // personal one.
        assert_eq!(snapshot.projects.len(), 1);
        assert_eq!(snapshot.issues.len(), 1);
        assert_eq!(snapshot.comments.len(), 1);
    }

    mod requests {
        use crate::apply::fixtures::{payload_id, Team, T0};
        use crate::model::{Actor, AnswerDraft, Block, Command, Resolution};
        use crate::store::Store;

        fn kinds(team: &Team, member: &str) -> Vec<String> {
            let mut kinds: Vec<String> = team
                .store
                .feed(member, 0, 1000)
                .unwrap()
                .events
                .into_iter()
                .map(|e| e.kind)
                .filter(|k| k.starts_with("request.") || k.starts_with("comment."))
                .collect();
            kinds.dedup();
            kinds
        }

        fn comment(team: &Team, by: &str, body: &str, now: i64) {
            team.run(
                &Actor::Member(by.into()),
                Command::CreateComment {
                    idempotency_key: None,
                    attachments: vec![],
                    reply_to: None,
                    issue_key: team.issue.clone(),
                    body: body.into(),
                },
                now,
            )
            .unwrap();
        }

        fn ask(team: &Team, now: i64) -> String {
            let events = team
                .run(
                    &team.agent(),
                    Command::CreateRequest {
                        issue_key: team.issue.clone(),
                        to: team.bo.clone(),
                        title: "Which?".into(),
                        app: None,
                        blocks: serde_json::from_value::<Vec<Block>>(serde_json::json!([
                            {"type": "choice", "options": [
                                {"label": "A", "recommended": true},
                                {"label": "B"}
                            ]}
                        ]))
                        .unwrap(),
                    },
                    now,
                )
                .unwrap();
            payload_id(&events[0])
        }

        #[test]
        fn a_new_request_reaches_the_human_asked_and_involved_humans_not_agents() {
            let team = Team::new();
            comment(&team, &team.scout, "I am here too", T0);
            ask(&team, T0 + 1);

            // Bo is not involved in the issue, but was asked.
            assert_eq!(kinds(&team, &team.bo), ["request.created"]);
            // Ana made the issue, so she is involved.
            assert!(kinds(&team, &team.ana).contains(&"request.created".to_string()));
            // Another agent on the issue is not told about a request to a human.
            assert!(!kinds(&team, &team.scout).contains(&"request.created".to_string()));
        }

        #[test]
        fn an_answer_reaches_only_the_agent_that_asked() {
            let team = Team::new();
            comment(&team, &team.scout, "I am here too", T0);
            let id = ask(&team, T0 + 1);
            team.run(
                &Actor::Member(team.bo.clone()),
                Command::AnswerRequest {
                    id,
                    answer: AnswerDraft::words("Neither"),
                },
                T0 + 2,
            )
            .unwrap();

            assert_eq!(kinds(&team, &team.bot), ["request.answered"]);
            for bystander in [&team.ana, &team.scout] {
                assert!(!kinds(&team, bystander).contains(&"request.answered".to_string()));
            }
        }

        #[test]
        fn a_request_closed_by_its_asker_reaches_humans_and_wakes_no_agent() {
            let team = Team::new();
            comment(&team, &team.scout, "I am here too", T0);
            let id = ask(&team, T0 + 1);
            team.run(
                &team.agent(),
                Command::ResolveRequest {
                    id,
                    resolution: Resolution::Withdrawn { reason: None },
                },
                T0 + 2,
            )
            .unwrap();

            for human in [&team.bo, &team.ana] {
                assert!(kinds(&team, human).contains(&"request.resolved".to_string()));
            }
            for agent in [&team.bot, &team.scout] {
                assert!(!kinds(&team, agent).contains(&"request.resolved".to_string()));
            }
        }

        #[test]
        fn asking_makes_the_agent_involved_in_the_issue() {
            let team = Team::new();
            ask(&team, T0);
            comment(&team, &team.ana, "go on", T0 + 1);
            assert_eq!(kinds(&team, &team.bot), ["comment.created"]);
        }

        #[test]
        fn pausing_and_resuming_reach_the_involved_agents() {
            let team = Team::new();
            comment(&team, &team.bot, "on it", T0);
            team.run(
                &team.human(),
                Command::PauseIssue {
                    key: team.issue.clone(),
                },
                T0 + 1,
            )
            .unwrap();
            team.run(
                &team.human(),
                Command::ResumeIssue {
                    key: team.issue.clone(),
                },
                T0 + 2,
            )
            .unwrap();
            let kinds: Vec<String> = team
                .store
                .feed(&team.bot, 0, 1000)
                .unwrap()
                .events
                .into_iter()
                .map(|e| e.kind)
                .collect();
            assert!(kinds.contains(&"issue.paused".to_string()));
            assert!(kinds.contains(&"issue.resumed".to_string()));
        }
    }
}
