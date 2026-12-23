//! The pending-actions queue: an undoable action the server holds for a moment
//! before applying it, so the client can still take it back without leaving a
//! trace.
//!
//! It is a queue, not a log. A held answer writes no event: it passes the same
//! checks as answering now, then waits as a row beside the log until `due_at`.
//! `ApplyDueActions` writes it then, as the one `request.answered` it would
//! have been, by its actor and at the time it applied, and drops the row in the
//! same transaction. A take-back before that drops the row instead, and nothing
//! ever reaches the log. Whatever came due while the server was down applies
//! on its first pass, so closed tabs and restarts are covered.
//!
//! Only answers are held for now; the other undoables follow later.

use super::requests;
use super::{Decision, Who};
use crate::decision::AnswerDraft;
use crate::error::{Error, Result};
use crate::model::{Actor, Command, Effect, NewEvent, PendingAction, Request};
use crate::store::{Store, Tx, Viewer};

/// How long the apps offer Undo after an answer (`UNDO_WINDOW_MS` in the web
/// app and in the Android app). They count it from the tap, by their own clock.
pub const CLIENT_UNDO_WINDOW_MS: i64 = 5_000;

/// How much longer the server holds than the apps offer Undo. The apps count
/// from the tap and the server from the moment the answer reaches it, so an
/// Undo tapped at the last instant can reach the server later than the answer
/// did by up to the difference in the two trips; without a margin it could
/// find the answer already written. A second covers a slow network without
/// sending the server's clock to the apps.
pub const HOLD_MARGIN_MS: i64 = 1_000;

/// How long the server holds an action before applying it: the apps' Undo
/// window plus the margin, so an Undo they offer always finds the row.
pub const HOLD_MS: i64 = CLIENT_UNDO_WINDOW_MS + HOLD_MARGIN_MS;

/// The kind of an answer waiting in the queue.
pub const ANSWERED: &str = "request.answered";

/// Hold an answer instead of writing it. The checks are the ones answering now
/// makes, so a caller that gets it wrong gets the same refusal; a caller that
/// gets it right gets nothing in the log until `due_at`.
pub(super) fn hold_answer(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    answer: &AnswerDraft,
) -> Result<Decision> {
    let (request, payload) = requests::checked_answer(tx, who, id, answer)?;
    ensure_not_held(tx, &request.id)?;
    let action = PendingAction {
        id: format!("q_{}", crate::auth::random_hex(6)),
        kind: ANSWERED.to_string(),
        actor: who.id.clone(),
        target: request.id,
        // The answer as `request.answered` would carry it (labels filled,
        // words trimmed), not the raw draft; applying fits it again, which
        // leaves a fitted answer as it is.
        action: serde_json::to_value(&payload.answer)?,
        queued_at: now,
        due_at: now + HOLD_MS,
    };
    Ok(Decision {
        effects: vec![Effect::HoldAction { action }],
        ..Decision::default()
    })
}

/// Hold `answer` to request `id` as `actor`, and say when it is due: read from
/// the row in the transaction that queued it, so it is that row's deadline and
/// never a later one's.
pub fn hold(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
    id: &str,
    answer: AnswerDraft,
) -> Result<i64> {
    let now = crate::now_ms();
    let command = Command::HoldAnswer {
        id: id.to_string(),
        answer,
    };
    let mut due_at = None;
    store.transact(&mut |tx| {
        let written = super::apply_to_in(tx, actor, workspace, &command, now)?;
        due_at = tx.queued_action(ANSWERED, id)?.map(|held| held.due_at);
        Ok(written)
    })?;
    due_at.ok_or_else(|| Error::Internal(format!("the answer to {id} was held without a row")))
}

/// An answer on its way is not answered over: a second tab of the same human,
/// held or not, is refused until the first is written or taken back.
pub(super) fn ensure_not_held(tx: &mut dyn Tx, request: &str) -> Result<()> {
    if tx.queued_action(ANSWERED, request)?.is_some() {
        return Err(Error::Conflict(
            "this request is already being answered".into(),
        ));
    }
    Ok(())
}

/// Take back the answer `who` holds on `request`, if there is one: the row
/// goes and nothing is written. `None` when none is held, and the take-back is
/// the usual reopen.
pub(super) fn take_back(tx: &mut dyn Tx, who: &Who, request: &str) -> Result<Option<Decision>> {
    let Some(held) = tx.queued_action(ANSWERED, request)? else {
        return Ok(None);
    };
    if held.actor != who.id {
        return Err(Error::Forbidden(
            "only the human who answered a request can take the answer back".into(),
        ));
    }
    Ok(Some(Decision {
        effects: vec![Effect::DropAction { id: held.id }],
        ..Decision::default()
    }))
}

/// Apply every held action whose time has come, oldest first. The server's own
/// command: it runs at start and on a timer.
pub(super) fn apply_due(tx: &mut dyn Tx, who: &Who, now: i64) -> Result<Decision> {
    if who.kind.is_some() {
        return Err(Error::Forbidden(
            "only the system applies held actions".into(),
        ));
    }
    let mut decision = Decision::default();
    for action in tx.due_actions(now)? {
        if let Some(event) = apply(tx, &action, now)? {
            decision.events.push(event);
        }
        // Applied or past applying, the row goes with the event, in this same
        // transaction: an action applies once.
        decision.effects.push(Effect::DropAction { id: action.id });
    }
    Ok(decision)
}

/// What one held action writes, or `None` when the world moved past it: the
/// request was closed or deleted in the meantime, its human is gone (from the
/// instance, or from where they could see it), or the row is of a kind this
/// build does not know. Storage failures stay failures, so the row keeps its
/// place for the next pass.
fn apply(tx: &mut dyn Tx, action: &PendingAction, now: i64) -> Result<Option<NewEvent>> {
    if action.kind != ANSWERED {
        return Ok(None);
    }
    let who = match Who::resolve(tx, &Actor::Member(action.actor.clone())) {
        Ok(who) => who,
        Err(Error::Unauthenticated(_)) => return Ok(None),
        Err(e) => return Err(e),
    };
    // The pass runs as the system, which nothing is hidden from, so whether
    // they can still see what they answered is asked here.
    let hidden = tx.hidden_in(Viewer::everywhere(&who.id))?;
    let gone = |request: Request| hidden.issue(&request.issue_id);
    if tx.request(&action.target)?.is_none_or(gone) {
        return Ok(None);
    }
    let Ok(answer) = serde_json::from_value::<AnswerDraft>(action.action.clone()) else {
        return Ok(None);
    };
    match requests::checked_answer(tx, &who, &action.target, &answer) {
        Ok((request, payload)) => Ok(Some(requests::answered_event(
            &who, now, &request, &payload,
        )?)),
        Err(Error::Internal(e)) => Err(Error::Internal(e)),
        Err(_) => Ok(None),
    }
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{payload_id, Team, T0};
    use super::HOLD_MS;
    use crate::model::{Actor, AnswerDraft, Block, BlockValue, Command, Event, RequestState};
    use crate::store::Store;

    fn ask_bo(team: &Team) -> String {
        let events = team
            .run(
                &team.agent(),
                Command::CreateRequest {
                    issue_key: team.issue.clone(),
                    to: team.bo.clone(),
                    title: "Which one?".into(),
                    app: None,
                    blocks: vec![Block::FreeText {
                        id: String::new(),
                        label: None,
                        placeholder: None,
                        optional: false,
                    }],
                },
                T0,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn wrote(text: &str) -> AnswerDraft {
        AnswerDraft::value("free_text", BlockValue::FreeText { text: text.into() })
    }

    fn hold(id: &str, text: &str) -> Command {
        Command::HoldAnswer {
            id: id.into(),
            answer: wrote(text),
        }
    }

    fn log(team: &Team) -> Vec<Event> {
        team.store.events_after(0, 1000).unwrap()
    }

    fn state(team: &Team, id: &str) -> RequestState {
        team.store.request(id).unwrap().unwrap().state
    }

    #[test]
    fn a_held_answer_is_dropped_when_its_human_leaves_the_workspace() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        team.run(&bo, hold(&id, "late"), T0).unwrap();
        let remove = Command::RemoveMember {
            member: team.bo.clone(),
        };
        team.run(&team.human(), remove, T0 + 1).unwrap();

        let due = team.run(&Actor::System, Command::ApplyDueActions, T0 + HOLD_MS);
        assert_eq!(due.unwrap(), []);
        assert_eq!(state(&team, &id), RequestState::Withdrawn);
        assert_eq!(team.store.queued_actions().unwrap(), []);
    }

    #[test]
    fn a_held_answer_writes_nothing_until_it_is_due_then_once() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        let before = log(&team).len();

        let written = team.run(&bo, hold(&id, "The first"), T0 + 1).unwrap();
        assert!(written.is_empty());
        assert_eq!(log(&team).len(), before);
        assert_eq!(state(&team, &id), RequestState::Pending);
        let queued = team.store.queued_actions().unwrap();
        assert_eq!(queued.len(), 1);
        assert_eq!(
            (queued[0].actor.as_str(), queued[0].due_at),
            (team.bo.as_str(), T0 + 1 + HOLD_MS)
        );

        // Not yet due.
        let early = team
            .run(&Actor::System, Command::ApplyDueActions, T0 + HOLD_MS)
            .unwrap();
        assert!(early.is_empty());
        assert_eq!(team.store.queued_actions().unwrap().len(), 1);

        let due = T0 + 1 + HOLD_MS;
        let applied = team
            .run(&Actor::System, Command::ApplyDueActions, due)
            .unwrap();
        assert_eq!(applied.len(), 1);
        assert_eq!(applied[0].kind, "request.answered");
        assert_eq!(applied[0].actor, team.bo);
        assert_eq!(applied[0].at, due);
        assert_eq!(
            applied[0].payload["values"]["free_text"]["text"],
            "The first"
        );
        assert!(team.store.queued_actions().unwrap().is_empty());
        assert_eq!(state(&team, &id), RequestState::Answered);

        // Giving it again writes nothing.
        let again = team
            .run(&Actor::System, Command::ApplyDueActions, due + 1)
            .unwrap();
        assert!(again.is_empty());
        assert_eq!(log(&team).len(), before + 1);
    }

    #[test]
    fn taking_a_held_answer_back_leaves_no_trace() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        let before = log(&team).len();
        team.run(&bo, hold(&id, "The first"), T0 + 1).unwrap();

        // Only the human who answered takes it back.
        let reopen = || Command::ReopenRequest { id: id.clone() };
        assert_eq!(team.refused(&team.human(), reopen(), T0 + 2), "forbidden");
        assert_eq!(team.refused(&team.agent(), reopen(), T0 + 2), "human_only");

        let written = team.run(&bo, reopen(), T0 + 2).unwrap();
        assert!(written.is_empty());
        assert!(team.store.queued_actions().unwrap().is_empty());
        assert_eq!(state(&team, &id), RequestState::Pending);

        let later = team
            .run(&Actor::System, Command::ApplyDueActions, T0 + 10 * HOLD_MS)
            .unwrap();
        assert!(later.is_empty());
        assert_eq!(log(&team).len(), before);

        // And the request can be answered again.
        team.run(&bo, hold(&id, "The second"), T0 + 3).unwrap();
        assert_eq!(team.store.queued_actions().unwrap().len(), 1);
    }

    #[test]
    fn a_held_answer_is_checked_like_one_written_now() {
        let team = Team::new();
        let id = ask_bo(&team);
        assert_eq!(
            team.refused(&team.agent(), hold(&id, "x"), T0 + 1),
            "human_only"
        );
        assert_eq!(
            team.refused(&team.human(), hold(&id, "x"), T0 + 1),
            "forbidden"
        );
        assert_eq!(
            team.refused(&team.human(), hold("r_none", "x"), T0 + 1),
            "not_found"
        );
        assert!(team.store.queued_actions().unwrap().is_empty());
    }

    #[test]
    fn an_answer_on_its_way_is_not_answered_over() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        team.run(&bo, hold(&id, "From the laptop"), T0 + 1).unwrap();

        assert_eq!(
            team.refused(&bo, hold(&id, "From the phone"), T0 + 2),
            "conflict"
        );
        let now = Command::AnswerRequest {
            id: id.clone(),
            answer: wrote("From the phone"),
        };
        assert_eq!(team.refused(&bo, now, T0 + 2), "conflict");

        let applied = team
            .run(&Actor::System, Command::ApplyDueActions, T0 + 1 + HOLD_MS)
            .unwrap();
        assert_eq!(
            applied[0].payload["values"]["free_text"]["text"],
            "From the laptop"
        );
    }

    #[test]
    fn a_held_answer_the_world_moved_past_is_dropped_without_an_event() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        team.run(&bo, hold(&id, "Too late"), T0 + 1).unwrap();
        // The asker withdraws it in the meantime.
        team.run(
            &team.agent(),
            Command::ResolveRequest {
                id: id.clone(),
                resolution: crate::model::Resolution::Withdrawn { reason: None },
            },
            T0 + 2,
        )
        .unwrap();
        let before = log(&team).len();

        let applied = team
            .run(&Actor::System, Command::ApplyDueActions, T0 + 1 + HOLD_MS)
            .unwrap();
        assert!(applied.is_empty());
        assert_eq!(log(&team).len(), before);
        assert!(team.store.queued_actions().unwrap().is_empty());
    }

    #[test]
    fn a_held_answer_leaving_an_optional_text_blank_is_written_like_a_direct_one() {
        let team = Team::new();
        let free_text = |id: &str, optional: bool| Block::FreeText {
            id: id.into(),
            label: None,
            placeholder: None,
            optional,
        };
        let ask = || {
            let events = team
                .run(
                    &team.agent(),
                    Command::CreateRequest {
                        issue_key: team.issue.clone(),
                        to: team.bo.clone(),
                        title: "Which one, and why?".into(),
                        app: None,
                        blocks: vec![free_text("what", false), free_text("why", true)],
                    },
                    T0,
                )
                .unwrap();
            payload_id(&events[0])
        };
        let answer = || AnswerDraft {
            values: [
                (
                    "what".to_string(),
                    BlockValue::FreeText {
                        text: "Postgres".into(),
                    },
                ),
                (
                    "why".to_string(),
                    BlockValue::FreeText { text: "  ".into() },
                ),
            ]
            .into(),
            words: None,
        };
        let (held, direct) = (ask(), ask());
        let bo = Actor::Member(team.bo.clone());

        team.run(
            &bo,
            Command::HoldAnswer {
                id: held.clone(),
                answer: answer(),
            },
            T0 + 1,
        )
        .unwrap();
        let queued = team.store.queued_actions().unwrap();
        assert_eq!(
            queued[0].action,
            serde_json::json!({"values": {"what": {"type": "free_text", "text": "Postgres"}}})
        );
        let applied = team
            .run(&Actor::System, Command::ApplyDueActions, T0 + 1 + HOLD_MS)
            .unwrap();
        let answered = team
            .run(
                &bo,
                Command::AnswerRequest {
                    id: direct.clone(),
                    answer: answer(),
                },
                T0 + 2 + HOLD_MS,
            )
            .unwrap();

        let without_id = |event: &Event| {
            let mut payload = event.payload.clone();
            payload.as_object_mut().unwrap().remove("id");
            (event.kind.clone(), payload)
        };
        assert_eq!(applied.len(), 1);
        assert_eq!(applied[0].payload["id"], held.as_str());
        assert_eq!(without_id(&applied[0]), without_id(&answered[0]));
        assert_eq!(
            team.store
                .request(&held)
                .unwrap()
                .unwrap()
                .answer
                .unwrap()
                .draft,
            team.store
                .request(&direct)
                .unwrap()
                .unwrap()
                .answer
                .unwrap()
                .draft
        );
    }

    #[test]
    fn only_the_system_applies_held_actions() {
        let team = Team::new();
        assert_eq!(
            team.refused(&team.human(), Command::ApplyDueActions, T0),
            "forbidden"
        );
        assert_eq!(
            team.refused(&team.agent(), Command::ApplyDueActions, T0),
            "forbidden"
        );
    }
}
