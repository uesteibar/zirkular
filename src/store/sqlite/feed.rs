//! Reads over the event log: issue history, the per-member feed, the snapshot.

use rusqlite::{params, Connection};

use super::{event_from_row, links, member_from_row, read, EVENT_COLUMNS, MEMBER_COLUMNS};
use crate::error::Result;
use crate::events;
use crate::model::{Event, Kind, Member};
use crate::store::{Feed, IssueFilter, RequestFilter, Snapshot};

/// The member (`?2`) was involved in the event's issue at the event.
const INVOLVED: &str = "EXISTS (SELECT 1 FROM involvement i
                         WHERE i.issue_key = e.issue_key AND i.member_id = ?2
                           AND e.seq >= i.from_seq
                           AND (i.until_seq IS NULL OR e.seq <= i.until_seq))";

/// What happened to one issue, oldest first. Reordering is not history, and
/// neither is the marker that a run of saves has gone quiet. A link is one
/// event on the issue it was written from; the issue it points at has it too.
pub fn history(conn: &Connection, issue_key: &str) -> Result<Vec<Event>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {EVENT_COLUMNS} FROM events
         WHERE (issue_key = ?1
                OR (kind IN (?4, ?5) AND json_extract(payload, '$.to') = ?1))
           AND kind != ?2 AND kind != ?3 ORDER BY seq"
    ))?;
    let rows = stmt.query_map(
        params![
            issue_key,
            events::ISSUE_RANKED,
            events::ISSUE_TEXT_SETTLED,
            events::ISSUE_LINKED,
            events::ISSUE_UNLINKED
        ],
        event_from_row,
    )?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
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
/// The member (`?2`) asked the request the event (`e`) is about.
const ASKED: &str = "EXISTS (SELECT 1 FROM events c
                       WHERE c.issue_key = e.issue_key AND c.kind = ?7
                         AND c.actor = ?2
                         AND json_extract(c.payload, '$.id') = json_extract(e.payload, '$.id'))";

pub fn feed(conn: &Connection, member: &str, after: i64, limit: usize) -> Result<Feed> {
    let limit = i64::try_from(limit).unwrap_or(i64::MAX);
    let visible = super::scope::visible_events(2);
    let mut stmt = conn.prepare(&format!(
        "SELECT {EVENT_COLUMNS} FROM events e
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
                 -- The asker closed it: the human asked and the involved humans see it,
                 -- no agent is woken. The addressee is read from the request's own event.
                 WHEN ?11 THEN EXISTS (SELECT 1 FROM members m WHERE m.id = ?2 AND m.kind = ?9)
                               AND (EXISTS (SELECT 1 FROM events c
                                             WHERE c.issue_key = e.issue_key AND c.kind = ?7
                                               AND json_extract(c.payload, '$.id')
                                                   = json_extract(e.payload, '$.id')
                                               AND json_extract(c.payload, '$.to') = ?2)
                                    OR {INVOLVED})
                 -- Told to who the run mentions and who has the issue, not to everyone involved.
                 WHEN ?10 THEN EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') j WHERE j.value = ?2)
                               OR EXISTS (SELECT 1 FROM json_each(e.payload, '$.owners') j WHERE j.value = ?2)
                 -- An agent let into a project or taken out of it is told so.
                 WHEN ?13 THEN json_extract(e.payload, '$.member') = ?2
                 WHEN ?14 THEN json_extract(e.payload, '$.member') = ?2
                 ELSE {INVOLVED}
                      OR (e.kind IN (?3, ?4) AND json_extract(e.payload, '$.id') = ?2)
               END
         ORDER BY e.seq LIMIT ?5"
    ))?;
    let rows = stmt.query_map(
        params![
            after,
            member,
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
            events::PROJECT_AGENT_REMOVED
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
    Ok(Snapshot {
        seq: head_seq(conn)?,
        members: members(conn)?,
        projects: read::projects(conn)?,
        epics: read::epics(conn, None)?,
        labels: read::labels(conn)?,
        issues: read::issues(conn, &IssueFilter::default())?,
        comments: read::comments(conn, None)?,
        requests: read::requests(conn, &RequestFilter::default())?,
        links: links::links(conn)?,
        mentions: links::mentions(conn)?,
        files: read::issue_files(conn, None)?,
    })
}

#[cfg(test)]
mod tests {
    use crate::apply::apply;
    use crate::events;
    use crate::model::{Actor, Command, Event, IssueDraft, IssuePatch, LinkRef, Relation, Status};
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
    fn history_lists_the_events_of_one_issue_without_reordering() {
        let t = Team::new();
        let key = t.issue(&t.ann, None);
        let other = t.issue(&t.ann, None);
        t.comment(&t.ann, &key, "hello");
        t.comment(&t.ann, &other, "elsewhere");
        apply(
            &t.store,
            &t.ann,
            Command::MoveIssue {
                key: key.clone(),
                status: Some(Status::Done),
                before: None,
                after: None,
                note: None,
            },
        )
        .unwrap();

        let kinds: Vec<_> = t
            .store
            .issue_history(&key)
            .unwrap()
            .into_iter()
            .map(|e| e.kind)
            .collect();
        assert_eq!(
            kinds,
            vec![
                events::ISSUE_CREATED,
                events::COMMENT_CREATED,
                events::ISSUE_UPDATED
            ]
        );
    }

    #[test]
    fn a_link_is_in_the_history_of_both_issues_and_stored_once() {
        let t = Team::new();
        let (child, parent, other) = (
            t.issue(&t.ann, None),
            t.issue(&t.ann, None),
            t.issue(&t.ann, None),
        );
        let link = |add: bool, relation: Relation| {
            let refs = vec![LinkRef {
                relation,
                key: parent.clone(),
            }];
            let patch = if add {
                IssuePatch {
                    add_links: refs,
                    ..IssuePatch::default()
                }
            } else {
                IssuePatch {
                    remove_links: refs,
                    ..IssuePatch::default()
                }
            };
            apply(
                &t.store,
                &t.ann,
                Command::UpdateIssue {
                    key: child.clone(),
                    patch,
                },
            )
            .unwrap();
        };
        link(true, Relation::Parent);
        link(false, Relation::Parent);

        let kinds = |key: &str| -> Vec<String> {
            t.store
                .issue_history(key)
                .unwrap()
                .into_iter()
                .map(|e| e.kind)
                .collect()
        };
        let both = [
            events::ISSUE_CREATED,
            events::ISSUE_LINKED,
            events::ISSUE_UNLINKED,
        ];
        assert_eq!(kinds(&child), both);
        assert_eq!(kinds(&parent), both);
        assert_eq!(kinds(&other), [events::ISSUE_CREATED]);
        let log = t.store.events_after(0, 1000).unwrap();
        assert_eq!(
            log.iter()
                .filter(|e| e.kind == events::ISSUE_LINKED)
                .count(),
            1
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
    fn your_own_events_are_not_in_your_feed() {
        let t = Team::new();
        let key = t.issue(&t.ann, Some(&t.ann));
        t.comment(&t.ann, &key, "mine");
        assert!(t.issue_feed(&t.ann).is_empty());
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
        // The shared project, and one personal project for each of the three members.
        assert_eq!(snapshot.projects.len(), 4);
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

        #[test]
        fn rebuilding_projections_restores_requests_pauses_and_revocations() {
            let team = Team::new();
            let id = ask(&team, T0);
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
                Command::RevokeMember {
                    id: team.scout.clone(),
                },
                T0 + 2,
            )
            .unwrap();
            let before = (
                team.store.snapshot().unwrap(),
                team.store.request(&id).unwrap(),
            );
            team.store.rebuild_projections().unwrap();
            let after = (
                team.store.snapshot().unwrap(),
                team.store.request(&id).unwrap(),
            );
            assert_eq!(before, after);
        }
    }
}
