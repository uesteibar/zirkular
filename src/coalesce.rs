//! Text that is saved while it is typed comes out of the log as many small
//! `issue.updated` events. Readers (the issue history and the member feed) see
//! each run of them as one. The log itself is never touched (law 2): this
//! folds at read time, so the rule can change without a migration.
//!
//! Two edits are one when they are consecutive on their issue (nothing else
//! happened to it in between), by the same member, of the same single field
//! (`title` or `description`), at most `WINDOW_MS` apart.

use std::collections::HashMap;

use serde_json::{json, Map, Value};

use crate::error::Result;
use crate::events;
use crate::model::{Event, IssueId};
use crate::store::{Feed, Store, Viewer};

/// How long a pause may be before the next save counts as a new edit.
pub const WINDOW_MS: i64 = 10 * 60 * 1000;

const TITLE: &str = "title";
const DESCRIPTION: &str = "description";

/// The one field an edit changed, when it is only a title or a description.
fn text_field(e: &Event) -> Option<&'static str> {
    if e.kind != events::ISSUE_UPDATED {
        return None;
    }
    let fields = e.payload.as_object()?;
    if fields.len() != 1 {
        return None;
    }
    [TITLE, DESCRIPTION]
        .into_iter()
        .find(|f| fields.contains_key(*f))
}

/// `next` carries on what `prev` started. They must be neighbours in the issue's log.
fn continues(prev: &Event, next: &Event) -> bool {
    let field = text_field(prev);
    field.is_some()
        && field == text_field(next)
        && prev.issue_key == next.issue_key
        && prev.actor == next.actor
        && next.at - prev.at <= WINDOW_MS
}

/// One event for both: what the text was before the first, what it is after the
/// last, and the last one's `seq` and time, so a cursor that has passed it has passed both.
fn merge(prev: Event, next: Event) -> Event {
    let field = text_field(&next).unwrap_or(TITLE);
    let from = prev.payload[field]["from"].clone();
    let to = next.payload[field]["to"].clone();
    let mut payload = Map::new();
    payload.insert(field.into(), json!({ "from": from, "to": to }));
    Event {
        payload: Value::Object(payload),
        ..next
    }
}

/// An issue's history, oldest first, with runs of text edits folded.
pub fn fold(history: Vec<Event>) -> Vec<Event> {
    let mut out: Vec<Event> = Vec::with_capacity(history.len());
    for e in history {
        match out.last() {
            Some(last) if continues(last, &e) => {
                let last = out.pop().expect("checked above");
                out.push(merge(last, e));
            }
            _ => out.push(e),
        }
    }
    out
}

pub fn history(store: &dyn Store, issue: &IssueId) -> Result<Vec<Event>> {
    Ok(fold(store.issue_history(issue)?))
}

/// A page of the member's feed with runs of text edits folded. A run that was
/// already read up to the cursor is not read again: what comes after it is a
/// new item, so an edit made after the agent looked is never swallowed.
///
/// The page is filled after folding: it is shorter than `limit` only when the
/// log has nothing more for this viewer, so a short page means caught up.
pub fn feed(store: &dyn Store, viewer: Viewer, after: i64, limit: usize) -> Result<Feed> {
    if limit == 0 {
        return store.feed_in(viewer, after, 0);
    }
    fill(store, after, limit, |cursor| {
        store.feed_in(viewer, cursor, limit)
    })
}

/// `raw` reads the next batch of at most `limit` events after a cursor.
fn fill(
    store: &dyn Store,
    after: i64,
    limit: usize,
    mut raw: impl FnMut(i64) -> Result<Feed>,
) -> Result<Feed> {
    let mut histories: HashMap<IssueId, Vec<Event>> = HashMap::new();
    let mut events: Vec<Event> = Vec::new();
    let mut cursor = after;
    loop {
        // Always a whole `limit`, so a long run of saves is not a query per save.
        let page = raw(cursor)?;
        let exhausted = page.events.len() < limit;
        for e in page.events {
            let seq = e.seq;
            let before = match (text_field(&e), &e.issue) {
                (Some(_), Some(issue)) => {
                    // One read for an earlier batch may not reach this event.
                    let known = histories.get(issue).and_then(|h| h.last());
                    if known.is_none_or(|last| last.seq < e.seq) {
                        histories.insert(issue.clone(), store.issue_history(issue)?);
                    }
                    histories[issue].iter().rev().find(|p| p.seq < e.seq)
                }
                _ => None,
            };
            let joined = before
                .filter(|p| continues(p, &e))
                .and_then(|p| events.iter().rposition(|kept| kept.seq == p.seq));
            match joined {
                Some(at) => {
                    let kept = events.remove(at);
                    events.push(merge(kept, e));
                }
                None => events.push(e),
            }
            // Not the batch's `next`: that would skip what is left of the batch.
            if events.len() == limit {
                return Ok(Feed { events, next: seq });
            }
        }
        if exhausted {
            return Ok(Feed {
                events,
                next: page.next,
            });
        }
        cursor = page.next;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::apply::apply_in;
    use crate::apply::fixtures::ByKey;
    use crate::model::{Actor, Command, IssueDraft, IssuePatch, Status};
    use crate::store::SqliteStore;

    const PROJECT: &str = "p_1";
    const MINUTE: i64 = 60 * 1000;

    fn edit(seq: i64, at: i64, actor: &str, key: &str, field: &str, from: &str, to: &str) -> Event {
        Event {
            workspace_id: None,
            seq,
            at,
            actor: actor.into(),
            kind: events::ISSUE_UPDATED.into(),
            issue_key: Some(key.into()),
            issue: Some(IssueId::new(PROJECT, key)),
            payload: json!({ field: { "from": from, "to": to } }),
        }
    }

    fn comment(seq: i64, at: i64, actor: &str, key: &str) -> Event {
        Event {
            workspace_id: None,
            seq,
            at,
            actor: actor.into(),
            kind: events::COMMENT_CREATED.into(),
            issue_key: Some(key.into()),
            issue: Some(IssueId::new(PROJECT, key)),
            payload: json!({ "id": "c", "body": "hi", "mentions": [] }),
        }
    }

    fn texts(events: &[Event], field: &str) -> Vec<(i64, String, String)> {
        events
            .iter()
            .map(|e| {
                (
                    e.seq,
                    e.payload[field]["from"].as_str().unwrap_or_default().into(),
                    e.payload[field]["to"].as_str().unwrap_or_default().into(),
                )
            })
            .collect()
    }

    #[test]
    fn a_run_of_saves_is_one_edit_from_the_first_before_to_the_last_after() {
        let folded = fold(vec![
            edit(1, 0, "ann", "ZIR-1", DESCRIPTION, "", "H"),
            edit(2, 1000, "ann", "ZIR-1", DESCRIPTION, "H", "He"),
            edit(3, 2000, "ann", "ZIR-1", DESCRIPTION, "He", "Hey"),
        ]);
        assert_eq!(
            texts(&folded, DESCRIPTION),
            vec![(3, "".into(), "Hey".into())]
        );
        assert_eq!(folded[0].at, 2000);
    }

    #[test]
    fn saves_with_pauses_under_the_window_stay_one_edit_however_long_the_run() {
        let folded = fold(
            (0..5)
                .map(|i| {
                    edit(
                        i + 1,
                        i * 9 * MINUTE,
                        "ann",
                        "ZIR-1",
                        TITLE,
                        &i.to_string(),
                        &(i + 1).to_string(),
                    )
                })
                .collect(),
        );
        assert_eq!(texts(&folded, TITLE), vec![(5, "0".into(), "5".into())]);
    }

    #[test]
    fn a_pause_over_the_window_starts_a_new_edit() {
        let folded = fold(vec![
            edit(1, 0, "ann", "ZIR-1", TITLE, "a", "b"),
            edit(2, WINDOW_MS + 1, "ann", "ZIR-1", TITLE, "b", "c"),
        ]);
        assert_eq!(folded.len(), 2);
    }

    #[test]
    fn other_fields_other_members_and_other_events_in_between_keep_edits_apart() {
        let base = edit(1, 0, "ann", "ZIR-1", TITLE, "a", "b");
        for next in [
            edit(2, 1000, "ann", "ZIR-1", DESCRIPTION, "a", "b"),
            edit(2, 1000, "bob", "ZIR-1", TITLE, "b", "c"),
            comment(2, 1000, "ann", "ZIR-1"),
        ] {
            assert_eq!(fold(vec![base.clone(), next]).len(), 2);
        }
        let between = fold(vec![
            base.clone(),
            comment(2, 500, "bob", "ZIR-1"),
            edit(3, 1000, "ann", "ZIR-1", TITLE, "b", "c"),
        ]);
        assert_eq!(between.len(), 3);
    }

    #[test]
    fn an_edit_that_changes_more_than_one_field_is_never_folded() {
        let mut both = edit(2, 1000, "ann", "ZIR-1", TITLE, "b", "c");
        both.payload["description"] = json!({ "from": "x", "to": "y" });
        assert_eq!(
            fold(vec![edit(1, 0, "ann", "ZIR-1", TITLE, "a", "b"), both]).len(),
            2
        );
    }

    // ---- over a real store ----

    struct Team {
        store: SqliteStore,
        ann: Actor,
        bob: Actor,
        key: String,
    }

    fn run(store: &SqliteStore, actor: &Actor, command: Command, at: i64) -> Vec<Event> {
        store
            .transact(&mut |tx| apply_in(tx, actor, &command, at))
            .unwrap()
    }

    impl Team {
        fn new() -> Team {
            let store = SqliteStore::open_in_memory().unwrap();
            let join = |name: &str| {
                let events = run(
                    &store,
                    &Actor::System,
                    Command::JoinAgent {
                        name: name.into(),
                        avatar: "orbit".into(),
                        avatar_image: None,
                    },
                    0,
                );
                Actor::Member(events[0].payload["id"].as_str().unwrap().into())
            };
            let (ann, bob) = (join("Ann"), join("Bob"));
            let project = run(
                &store,
                &ann,
                Command::CreateProject {
                    key: "ZIR".into(),
                    name: "Zirkular".into(),
                },
                0,
            );
            let issue = run(
                &store,
                &ann,
                Command::CreateIssue(IssueDraft {
                    project_id: project[0].payload["id"].as_str().unwrap().into(),
                    title: "T".into(),
                    status: Some(Status::Todo),
                    assignee_id: Some(bob.id().into()),
                    ..IssueDraft::default()
                }),
                0,
            );
            let key = issue[0].issue_key.clone().unwrap();
            Team {
                store,
                ann,
                bob,
                key,
            }
        }

        fn describe(&self, text: &str, at: i64) {
            run(
                &self.store,
                &self.ann,
                Command::UpdateIssue {
                    key: self.key.clone(),
                    patch: IssuePatch {
                        description: Some(text.into()),
                        ..IssuePatch::default()
                    },
                },
                at,
            );
        }

        fn comment(&self, by: &Actor, at: i64) {
            run(
                &self.store,
                by,
                Command::CreateComment {
                    idempotency_key: None,
                    attachments: vec![],
                    reply_to: None,
                    issue_key: self.key.clone(),
                    body: "hi".into(),
                },
                at,
            );
        }

        fn bobs_feed(&self, after: i64) -> Vec<Event> {
            feed(&self.store, Viewer::everywhere(self.bob.id()), after, 100)
                .unwrap()
                .events
        }
    }

    #[test]
    fn the_history_shows_a_burst_of_saves_once_and_the_log_keeps_every_save() {
        let t = Team::new();
        for (i, text) in ["H", "He", "Hey"].iter().enumerate() {
            t.describe(text, 1000 + i as i64);
        }
        let hist = history(&t.store, &t.store.id_of(&t.key)).unwrap();
        let edits: Vec<_> = hist
            .iter()
            .filter(|e| e.kind == events::ISSUE_UPDATED)
            .collect();
        assert_eq!(edits.len(), 1);
        assert_eq!(
            edits[0].payload[DESCRIPTION],
            json!({ "from": "", "to": "Hey" })
        );
        assert_eq!(
            t.store.issue_history(&t.store.id_of(&t.key)).unwrap().len(),
            4,
            "created and three saves"
        );
    }

    #[test]
    fn the_feed_holds_a_burst_of_saves_as_one_event() {
        let t = Team::new();
        for (i, text) in ["H", "He", "Hey"].iter().enumerate() {
            t.describe(text, 1000 + i as i64);
        }
        let updates: Vec<_> = t
            .bobs_feed(0)
            .into_iter()
            .filter(|e| e.kind == events::ISSUE_UPDATED)
            .collect();
        assert_eq!(updates.len(), 1);
        assert_eq!(
            updates[0].payload[DESCRIPTION],
            json!({ "from": "", "to": "Hey" })
        );
    }

    #[test]
    fn an_edit_after_the_cursor_is_new_even_when_it_continues_an_edit_already_read() {
        let t = Team::new();
        t.describe("Hey", 1000);
        let first = feed(&t.store, Viewer::everywhere(t.bob.id()), 0, 100).unwrap();
        t.describe("Hey you", 2000);
        let second = feed(&t.store, Viewer::everywhere(t.bob.id()), first.next, 100).unwrap();
        assert_eq!(second.events.len(), 1);
        assert_eq!(
            second.events[0].payload[DESCRIPTION],
            json!({ "from": "Hey", "to": "Hey you" })
        );
    }

    #[test]
    fn a_comment_between_two_edits_keeps_them_apart_even_the_readers_own() {
        let t = Team::new();
        t.describe("One", 1000);
        t.comment(&t.bob, 1500); // Bob's own comment is not in Bob's feed, but it ended the run.
        t.describe("Two", 2000);
        let updates = t
            .bobs_feed(0)
            .into_iter()
            .filter(|e| e.kind == events::ISSUE_UPDATED)
            .count();
        assert_eq!(updates, 2);
    }

    #[test]
    fn a_page_cut_in_the_middle_of_a_run_still_delivers_every_save_once() {
        let t = Team::new();
        for (i, text) in ["a", "ab", "abc", "abcd"].iter().enumerate() {
            t.describe(text, 1000 + i as i64);
        }
        let mut after = 0;
        let mut delivered = vec![];
        loop {
            let page = feed(&t.store, Viewer::everywhere(t.bob.id()), after, 2).unwrap();
            delivered.extend(
                page.events
                    .iter()
                    .filter(|e| e.kind == events::ISSUE_UPDATED)
                    .cloned(),
            );
            if page.next == after {
                break;
            }
            after = page.next;
        }
        let joined: Vec<_> = delivered
            .iter()
            .map(|e| e.payload[DESCRIPTION].clone())
            .collect();
        assert_eq!(joined.first().unwrap()["from"], "");
        assert_eq!(joined.last().unwrap()["to"], "abcd");
        for pair in joined.windows(2) {
            assert_eq!(
                pair[0]["to"], pair[1]["from"],
                "no text is skipped between items"
            );
        }
    }

    /// The seq the issue of `t` was created at: a reader there has seen nothing after it.
    fn created(t: &Team) -> i64 {
        t.store.issue_history(&t.store.id_of(&t.key)).unwrap()[0].seq
    }

    fn bobs_page(t: &Team, after: i64, limit: usize) -> Feed {
        feed(&t.store, Viewer::everywhere(t.bob.id()), after, limit).unwrap()
    }

    #[test]
    fn a_page_is_filled_after_folding_so_nothing_behind_it_is_left_unread() {
        let t = Team::new();
        t.describe("One", 1000);
        t.describe("Two", 2000);
        t.comment(&t.ann, 3000);

        let page = bobs_page(&t, created(&t), 2);
        let kinds: Vec<_> = page.events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(kinds, [events::ISSUE_UPDATED, events::COMMENT_CREATED]);
        assert_eq!(
            page.events[0].payload[DESCRIPTION],
            json!({ "from": "", "to": "Two" })
        );
        assert_eq!(page.next, page.events[1].seq);

        let rest = bobs_page(&t, page.next, 2);
        assert!(rest.events.is_empty());
        assert!(rest.next >= page.next);
    }

    #[test]
    fn a_page_short_after_folding_means_the_reader_is_caught_up() {
        let t = Team::new();
        t.describe("One", 1000);
        t.describe("Two", 2000);
        let history = t.store.issue_history(&t.store.id_of(&t.key)).unwrap();
        let last_save = history.last().unwrap().seq;

        let page = bobs_page(&t, created(&t), 2);
        assert_eq!(page.events.len(), 1);
        assert_eq!(page.events[0].seq, last_save);
        assert_eq!(page.next, last_save);
        assert!(bobs_page(&t, page.next, 2).events.is_empty());
    }

    #[test]
    fn a_comment_written_while_a_page_is_filled_still_keeps_two_edits_apart() {
        let t = Team::new();
        let after = created(&t);
        t.describe("One", 1000);
        t.describe("Two", 2000);
        let mut batches = 0;
        let page = fill(&t.store, after, 2, |cursor| {
            batches += 1;
            if batches == 2 {
                t.comment(&t.bob, 2500); // Not in Bob's feed, but it ended the run.
                t.describe("Three", 3000);
            }
            t.store.feed_in(Viewer::everywhere(t.bob.id()), cursor, 2)
        })
        .unwrap();
        assert_eq!(page.events.len(), 2);
    }
}
