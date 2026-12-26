//! Closing a run of saves.
//!
//! A title or a description is saved while it is typed, so one edit is a run
//! of `issue.updated` events by one member on one field. The run is over when
//! that member has not saved the field for `SETTLE_MS`. Only then is anything
//! told about it, so a half-typed edit never is: `SettleText` writes one
//! `issue.text_settled` event per run, by the editor, and the feed hands it to
//! everyone involved, to the members the run newly mentioned, and to `zk-wait`.
//!
//! The command only reads the log and the clock. It decides nothing that is
//! not in the log, it writes a run once, and giving it again writes nothing.

use std::collections::{BTreeMap, HashSet};

use super::tracker::mentioned_ids;
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, TextSettled};
use crate::model::{Event, IssueId, MemberId, NewEvent};
use crate::store::Tx;

/// A run goes on while its saves are at most this far apart.
pub const SETTLE_MS: i64 = 60 * 1000;

/// How far back runs are looked at. A run older than this that the server
/// never got to close (it was down) stays closed for good.
const LOOKBACK_MS: i64 = 7 * 24 * 60 * 60 * 1000;

const TITLE: &str = "title";
const DESCRIPTION: &str = "description";
const TEXT_FIELDS: [&str; 2] = [TITLE, DESCRIPTION];

pub(super) fn settle_text(tx: &mut dyn Tx, who: &Who, now: i64) -> Result<Decision> {
    if who.kind.is_some() {
        return Err(Error::Forbidden("only the system settles edits".into()));
    }
    let since = now - LOOKBACK_MS;
    let saves = tx.events_of_kinds_since(&[events::ISSUE_UPDATED], since)?;
    let closed: HashSet<(IssueId, String, String, i64)> = tx
        .events_of_kinds_since(&[events::ISSUE_TEXT_SETTLED], since)?
        .into_iter()
        .filter_map(|e| {
            let issue = e.issue?;
            let field = e.payload["field"].as_str()?.to_string();
            Some((issue, e.actor, field, e.payload["through"].as_i64()?))
        })
        .collect();

    let mut events = vec![];
    for run in runs(&saves) {
        let last = run.last().expect("a run has a save");
        let (Some(id), through) = (last.issue.clone(), last.seq) else {
            continue;
        };
        let field = run.field;
        let quiet = now - last.at > SETTLE_MS;
        if !quiet || closed.contains(&(id.clone(), last.actor.clone(), field.to_string(), through))
        {
            continue;
        }
        // An issue that is gone has nothing left to tell.
        let Some(issue) = tx.issue(&id)? else {
            continue;
        };
        let mentions = if field == DESCRIPTION {
            added_mentions(tx, run.first(), last)?
        } else {
            vec![]
        };
        let mut owners: Vec<MemberId> = vec![];
        let claimer = issue.claim.filter(|c| !c.is_stale(now)).map(|c| c.member);
        for id in issue.assignee_id.into_iter().chain(claimer) {
            if id != last.actor && !owners.contains(&id) {
                owners.push(id);
            }
        }
        let payload = TextSettled {
            field: field.to_string(),
            through,
            mentions,
            owners,
        };
        events.push((
            through,
            NewEvent {
                workspace_id: None,
                at: now,
                actor: last.actor.clone(),
                kind: events::ISSUE_TEXT_SETTLED.to_string(),
                issue: Some(id),
                payload: serde_json::to_value(&payload)?,
            },
        ));
    }
    events.sort_by_key(|(through, _)| *through);
    Ok(Decision {
        events: events.into_iter().map(|(_, e)| e).collect(),
        ..Decision::default()
    })
}

/// The saves of one member on one field of one issue, in order.
struct Run<'a> {
    field: &'static str,
    saves: Vec<&'a Event>,
}

impl<'a> Run<'a> {
    fn first(&self) -> &'a Event {
        self.saves[0]
    }
    fn last(&self) -> Option<&'a Event> {
        self.saves.last().copied()
    }
}

/// Cut the saves of each (issue, member, field) where the gap is over `SETTLE_MS`.
fn runs(saves: &[Event]) -> Vec<Run<'_>> {
    let mut open: BTreeMap<(IssueId, String, &'static str), Run<'_>> = BTreeMap::new();
    let mut done = vec![];
    for e in saves {
        let Some(issue) = e.issue.clone() else {
            continue;
        };
        for field in TEXT_FIELDS {
            if e.payload.get(field).is_none() {
                continue;
            }
            let id = (issue.clone(), e.actor.clone(), field);
            let continues = open
                .get(&id)
                .and_then(Run::last)
                .is_some_and(|prev| e.at - prev.at <= SETTLE_MS);
            if !continues {
                if let Some(old) = open.remove(&id) {
                    done.push(old);
                }
            }
            open.entry(id)
                .or_insert_with(|| Run {
                    field,
                    saves: vec![],
                })
                .saves
                .push(e);
        }
    }
    done.extend(open.into_values());
    done
}

/// Members in the text after the run and not in the text before it: a mention
/// typed, taken out and typed again counts once, and one that was there
/// already not at all. The editor and unknown ids are left out.
fn added_mentions(tx: &mut dyn Tx, first: &Event, last: &Event) -> Result<Vec<MemberId>> {
    let before = first.payload[DESCRIPTION]["from"]
        .as_str()
        .unwrap_or_default();
    let after = last.payload[DESCRIPTION]["to"].as_str().unwrap_or_default();
    let had: HashSet<&str> = mentioned_ids(before).into_iter().collect();
    let mut added: Vec<MemberId> = vec![];
    for id in mentioned_ids(after) {
        let new = !had.contains(id) && id != last.actor && !added.iter().any(|m| m == id);
        if new && tx.member(id)?.is_some() {
            added.push(id.to_string());
        }
    }
    Ok(added)
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{Team, T0};
    use super::SETTLE_MS;
    use crate::apply::fixtures::ByKey;
    use crate::events;
    use crate::model::{Actor, Command, Event, IssuePatch};

    const SEC: i64 = 1000;

    impl Team {
        fn save(&self, actor: &Actor, field: &str, text: &str, at: i64) {
            let patch = match field {
                "title" => IssuePatch {
                    title: Some(text.into()),
                    ..IssuePatch::default()
                },
                _ => IssuePatch {
                    description: Some(text.into()),
                    ..IssuePatch::default()
                },
            };
            let key = self.issue.clone();
            self.run(actor, Command::UpdateIssue { key, patch }, at)
                .unwrap();
        }

        fn settle(&self, at: i64) -> Vec<Event> {
            self.run(&Actor::System, Command::SettleText, at).unwrap()
        }

        fn feed_kinds(&self, member: &str) -> Vec<String> {
            let feed = crate::store::Store::feed(&self.store, member, 0, 100).unwrap();
            feed.events
                .into_iter()
                .filter(|e| e.issue_key.is_some())
                .map(|e| e.kind)
                .collect()
        }
    }

    fn at(m: &str) -> String {
        format!("@{{{m}}}")
    }

    fn mentions(e: &Event) -> Vec<String> {
        e.payload["mentions"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| m.as_str().unwrap().to_string())
            .collect()
    }

    #[test]
    fn a_run_closes_once_it_has_been_quiet_for_a_minute_and_only_once() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "description", "a", T0 + SEC);
        t.save(&ana, "description", "ab", T0 + 20 * SEC);
        t.save(&ana, "description", "abc", T0 + 40 * SEC);

        assert!(
            t.settle(T0 + 40 * SEC + SETTLE_MS).is_empty(),
            "exactly a minute is not over"
        );
        let closed = t.settle(T0 + 40 * SEC + SETTLE_MS + 1);
        assert_eq!(closed.len(), 1);
        assert_eq!(closed[0].kind, events::ISSUE_TEXT_SETTLED);
        assert_eq!(closed[0].actor, t.ana);
        assert_eq!(closed[0].issue_key.as_deref(), Some(t.issue.as_str()));
        assert_eq!(closed[0].payload["field"], "description");
        assert!(t.settle(T0 + 10 * 60 * SEC).is_empty());
    }

    #[test]
    fn saves_a_minute_apart_are_two_runs() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "description", "a", T0 + SEC);
        t.save(&ana, "description", "ab", T0 + SEC + SETTLE_MS + 1);
        assert_eq!(t.settle(T0 + 10 * 60 * SEC).len(), 2);
    }

    #[test]
    fn title_and_description_runs_close_apart_and_a_title_mentions_nobody() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "title", &format!("Hi {}", at(&t.bo)), T0 + SEC);
        t.save(&ana, "description", "text", T0 + 2 * SEC);
        let closed = t.settle(T0 + 10 * 60 * SEC);
        let fields: Vec<_> = closed
            .iter()
            .map(|e| e.payload["field"].as_str().unwrap())
            .collect();
        assert_eq!(fields, vec!["title", "description"]);
        assert!(closed.iter().all(|e| mentions(e).is_empty()));
    }

    #[test]
    fn a_new_mention_notifies_once_and_the_member_is_involved_from_then_on() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "description", "ping", T0 + SEC);
        t.save(
            &ana,
            "description",
            &format!("ping {}", at(&t.bo)),
            T0 + 5 * SEC,
        );
        assert!(
            t.feed_kinds(&t.bo).is_empty(),
            "nothing while it is being typed"
        );

        let closed = t.settle(T0 + 10 * 60 * SEC);
        assert_eq!(mentions(&closed[0]), vec![t.bo.clone()]);
        assert_eq!(t.feed_kinds(&t.bo), vec![events::ISSUE_TEXT_SETTLED]);
        assert!(t.feed_kinds(&t.ana).is_empty(), "never the editor");

        t.run(
            &Actor::Member(t.scout.clone()),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: t.issue.clone(),
                body: "later".into(),
            },
            T0 + 11 * 60 * SEC,
        )
        .unwrap();
        assert_eq!(
            t.feed_kinds(&t.bo),
            vec![events::ISSUE_TEXT_SETTLED, events::COMMENT_CREATED]
        );
    }

    #[test]
    fn a_mention_that_was_already_there_does_not_notify_again() {
        let t = Team::new();
        let ana = t.human();
        let with = format!("see {}", at(&t.bo));
        t.save(&ana, "description", &with, T0);
        t.settle(T0 + 10 * 60 * SEC);

        t.save(
            &ana,
            "description",
            &format!("{with} and more"),
            T0 + 20 * 60 * SEC,
        );
        let closed = t.settle(T0 + 30 * 60 * SEC);
        assert_eq!(closed.len(), 1);
        assert!(mentions(&closed[0]).is_empty());
        let settled = t
            .feed_kinds(&t.bo)
            .iter()
            .filter(|k| *k == events::ISSUE_TEXT_SETTLED)
            .count();
        assert_eq!(settled, 1);
    }

    #[test]
    fn taking_a_mention_out_and_putting_it_back_in_one_run_notifies_once() {
        let t = Team::new();
        let ana = t.human();
        let bo = at(&t.bo);
        t.save(&ana, "description", &format!("hi {bo}"), T0 + SEC);
        t.save(&ana, "description", "hi", T0 + 5 * SEC);
        t.save(&ana, "description", &format!("hi again {bo}"), T0 + 9 * SEC);
        let closed = t.settle(T0 + 10 * 60 * SEC);
        assert_eq!(closed.len(), 1);
        assert_eq!(mentions(&closed[0]), vec![t.bo.clone()]);
    }

    #[test]
    fn a_mention_that_was_there_before_the_run_and_is_retyped_in_it_is_not_new() {
        let t = Team::new();
        let ana = t.human();
        let bo = at(&t.bo);
        t.save(&ana, "description", &format!("hi {bo}"), T0);
        t.settle(T0 + 10 * 60 * SEC);
        let start = T0 + 20 * 60 * SEC;
        t.save(&ana, "description", "hi", start);
        t.save(&ana, "description", &format!("hi {bo}"), start + 5 * SEC);
        assert!(mentions(&t.settle(start + 10 * 60 * SEC)[0]).is_empty());
    }

    #[test]
    fn a_mention_typed_and_taken_out_before_the_run_ends_never_notifies() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "description", &format!("hi {}", at(&t.bo)), T0 + SEC);
        t.save(&ana, "description", "hi", T0 + 5 * SEC);
        assert!(mentions(&t.settle(T0 + 10 * 60 * SEC)[0]).is_empty());
        assert!(t.feed_kinds(&t.bo).is_empty());
    }

    #[test]
    fn yourself_and_unknown_ids_are_not_notified() {
        let t = Team::new();
        let ana = t.human();
        t.save(
            &ana,
            "description",
            &format!("{} {}", at(&t.ana), at("nobody")),
            T0,
        );
        assert!(mentions(&t.settle(T0 + 10 * 60 * SEC)[0]).is_empty());
    }

    #[test]
    fn each_editor_has_their_own_run() {
        let t = Team::new();
        let (ana, bo) = (t.human(), Actor::Member(t.bo.clone()));
        t.save(&ana, "description", "ana", T0 + SEC);
        t.save(&bo, "description", "bo", T0 + 2 * SEC);
        t.save(&ana, "description", "ana again", T0 + 3 * SEC);
        let closed = t.settle(T0 + 10 * 60 * SEC);
        let actors: Vec<_> = closed.iter().map(|e| e.actor.clone()).collect();
        assert_eq!(actors, vec![t.bo.clone(), t.ana.clone()]);
    }

    #[test]
    fn a_deleted_issue_settles_nothing() {
        let t = Team::new();
        let ana = t.human();
        t.save(&ana, "description", "x", T0);
        t.run(
            &ana,
            Command::DeleteIssue {
                key: t.issue.clone(),
            },
            T0 + SEC,
        )
        .unwrap();
        assert!(t.settle(T0 + 10 * 60 * SEC).is_empty());
    }

    #[test]
    fn only_the_system_settles() {
        let t = Team::new();
        assert_eq!(t.refused(&t.human(), Command::SettleText, T0), "forbidden");
        assert_eq!(t.refused(&t.agent(), Command::SettleText, T0), "forbidden");
    }

    #[test]
    fn a_settled_run_is_not_part_of_the_issue_history() {
        let t = Team::new();
        t.save(&t.human(), "description", "x", T0);
        t.settle(T0 + 10 * 60 * SEC);
        let kinds: Vec<_> = crate::store::Store::issue_history(&t.store, &t.store.id_of(&t.issue))
            .unwrap()
            .into_iter()
            .map(|e| e.kind)
            .collect();
        assert!(
            !kinds.contains(&events::ISSUE_TEXT_SETTLED.to_string()),
            "{kinds:?}"
        );
    }

    #[test]
    fn rebuilding_from_the_log_keeps_the_mentioned_member_involved() {
        let t = Team::new();
        t.save(&t.human(), "description", &format!("hi {}", at(&t.bo)), T0);
        t.settle(T0 + 10 * 60 * SEC);
        let before = t.feed_kinds(&t.bo);
        crate::store::Store::rebuild_projections(&t.store).unwrap();
        assert_eq!(t.feed_kinds(&t.bo), before);
    }

    #[test]
    fn the_assignee_and_the_holder_of_a_live_claim_hear_about_a_run_and_nobody_else() {
        let t = Team::new();
        let ana = t.human();
        let key = t.issue.clone();
        let patch = IssuePatch {
            assignee_id: Some(Some(t.bot.clone())),
            ..IssuePatch::default()
        };
        t.run(
            &ana,
            Command::UpdateIssue {
                key: key.clone(),
                patch,
            },
            T0,
        )
        .unwrap();
        let claim = Command::ClaimIssue {
            key,
            session: "s".into(),
            label: None,
            url: None,
            ttl_secs: Some(120),
        };
        t.run(&Actor::Member(t.scout.clone()), claim, T0).unwrap();

        t.save(&ana, "description", "typing", T0 + SEC);
        t.settle(T0 + 100 * SEC);
        for who in [&t.bot, &t.scout] {
            assert_eq!(
                t.feed_kinds(who).last().map(String::as_str),
                Some(events::ISSUE_TEXT_SETTLED)
            );
        }
        assert!(!t
            .feed_kinds(&t.bo)
            .contains(&events::ISSUE_TEXT_SETTLED.to_string()));

        // Two minutes on the claim is stale, so its holder is no longer told.
        t.save(&ana, "description", "typing more", T0 + 500 * SEC);
        let closed = t.settle(T0 + 600 * SEC);
        assert_eq!(closed[0].payload["owners"], serde_json::json!([t.bot]));
    }

    #[test]
    fn the_editor_is_never_told_about_their_own_run_even_when_they_have_the_issue() {
        let t = Team::new();
        let bot = t.agent();
        let key = t.issue.clone();
        let patch = IssuePatch {
            assignee_id: Some(Some(t.bot.clone())),
            ..IssuePatch::default()
        };
        t.run(&t.human(), Command::UpdateIssue { key, patch }, T0)
            .unwrap();
        t.save(&bot, "description", "mine", T0 + SEC);
        let closed = t.settle(T0 + 10 * 60 * SEC);
        assert_eq!(closed[0].payload["owners"], serde_json::json!([]));
        assert!(!t
            .feed_kinds(&t.bot)
            .contains(&events::ISSUE_TEXT_SETTLED.to_string()));
    }
}
