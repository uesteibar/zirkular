//! Requests (an agent asks a human) and pausing issues.

use super::tracker::{find_issue, title_field};
use super::{required, Decision, Who};
use crate::attachments;
use crate::decision::{self, Use};
use crate::error::{Error, Result};
use crate::events::{
    self, IssuePaused, RequestAnswered, RequestCreated, RequestResolved, ResolveOutcome,
};
use crate::model::{App, Block, Kind, MemberId, NewEvent, Request, RequestState, Resolution};
use crate::refusal;
use crate::store::Tx;

/// The human a request is addressed to.
fn resolve_addressee(tx: &mut dyn Tx, id: &str) -> Result<MemberId> {
    match tx.member(id)? {
        Some(m) if m.kind == Kind::Human && m.revoked_at.is_none() => Ok(m.id),
        _ => Err(Error::Unprocessable(format!(
            "{} is not an active human to ask; {}",
            refusal::shown(id),
            refusal::FIND_MEMBERS
        ))),
    }
}

/// A request shows only attachments its asker uploaded, each as what it is.
fn check_attachment(tx: &mut dyn Tx, who: &Who, id: &str, used: Use) -> Result<()> {
    let found = tx
        .attachment(id)?
        .filter(|a| a.created_by == who.id)
        .ok_or_else(|| {
            Error::Unprocessable(format!(
                "attachment {id} not found among yours: upload it first with POST /api/attachments"
            ))
        })?;
    if !attachments::fits(used, &found.media_type) {
        let wanted = match used {
            Use::Image => "a png, jpeg, webp or gif image",
            Use::Demo => "an HTML file",
        };
        return Err(Error::Unprocessable(format!(
            "attachment {id} is {}, but this place shows {wanted}",
            found.media_type
        )));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
pub(super) fn create_request(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue_key: &str,
    to: &str,
    title: &str,
    app: Option<&App>,
    blocks: &[Block],
) -> Result<Decision> {
    let issue = find_issue(tx, who, issue_key)?;
    let to = resolve_addressee(tx, to)?;
    let title = title_field(title)?;
    let blocks = decision::checked_blocks(blocks.to_vec())?;
    for (id, used) in decision::attachment_uses(&blocks) {
        check_attachment(tx, who, id, used)?;
    }
    let payload = RequestCreated {
        id: format!("r_{}", crate::auth::random_hex(6)),
        to,
        title,
        app: decision::checked_app(app.cloned())?,
        blocks,
    };
    Ok(Decision {
        events: vec![who.event_on(now, events::REQUEST_CREATED, Some(&issue.id()), &payload)?],
        ..Decision::default()
    })
}

fn find_request(tx: &mut dyn Tx, id: &str) -> Result<Request> {
    tx.request(id)?
        .ok_or_else(|| Error::NotFound(format!("request {id} not found")))
}

fn ensure_pending(request: &Request) -> Result<()> {
    if request.state != RequestState::Pending {
        return Err(Error::Conflict(format!(
            "this request is already {}",
            request.state.as_str()
        )));
    }
    Ok(())
}

pub(super) fn answer_request(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    answer: &decision::AnswerDraft,
) -> Result<Decision> {
    let (request, payload) = checked_answer(tx, who, id, answer)?;
    super::queue::ensure_not_held(tx, &request.id)?;
    Ok(Decision {
        events: vec![answered_event(who, now, &request, &payload)?],
        ..Decision::default()
    })
}

/// The checks every answer passes, now or held: a human, the one the request
/// is addressed to, a pending request, an answer that fits it.
pub(super) fn checked_answer(
    tx: &mut dyn Tx,
    who: &Who,
    id: &str,
    answer: &decision::AnswerDraft,
) -> Result<(Request, RequestAnswered)> {
    who.require_human()?;
    let request = find_request(tx, id)?;
    if request.to != who.id {
        return Err(Error::Forbidden(
            "only the human a request is addressed to can answer it".into(),
        ));
    }
    ensure_pending(&request)?;
    let payload = RequestAnswered {
        answer: decision::fitted_answer(&request.blocks, answer)?,
        id: request.id.clone(),
    };
    Ok((request, payload))
}

/// The `request.answered` event of a checked answer.
pub(super) fn answered_event(
    who: &Who,
    now: i64,
    request: &Request,
    payload: &RequestAnswered,
) -> Result<NewEvent> {
    who.event_on(
        now,
        events::REQUEST_ANSWERED,
        Some(&request.issue_id),
        payload,
    )
}

/// The asker closes a pending request: the human answered elsewhere, or the
/// request is not needed any more.
pub(super) fn resolve_request(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    resolution: &Resolution,
) -> Result<Decision> {
    let request = find_request(tx, id)?;
    if request.from != who.id {
        return Err(Error::NotRequester(
            "only the member who asked a request can close it".into(),
        ));
    }
    ensure_pending(&request)?;
    let mut payload = RequestResolved {
        id: request.id.clone(),
        outcome: ResolveOutcome::Withdrawn,
        answer: None,
        where_: None,
        reason: None,
    };
    match resolution {
        Resolution::AnsweredElsewhere { answer, note } => {
            payload.outcome = ResolveOutcome::AnsweredElsewhere;
            payload.answer = Some(decision::fitted_answer(&request.blocks, answer)?);
            payload.where_ = Some(required(note, "note")?);
        }
        Resolution::Withdrawn { reason } => {
            payload.reason = reason
                .as_deref()
                .map(str::trim)
                .filter(|r| !r.is_empty())
                .map(str::to_string);
        }
    }
    Ok(Decision {
        events: vec![who.event_on(
            now,
            events::REQUEST_RESOLVED,
            Some(&request.issue_id),
            &payload,
        )?],
        ..Decision::default()
    })
}

/// Pausing changes nothing a writer may do; it tells the people and agents on
/// the issue to stop. Pausing a paused issue is not a change.
pub(super) fn set_paused(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    paused: bool,
) -> Result<Decision> {
    who.require_human()?;
    let issue = find_issue(tx, who, key)?;
    if issue.paused_at.is_some() == paused {
        return Ok(Decision::default());
    }
    let kind = if paused {
        events::ISSUE_PAUSED
    } else {
        events::ISSUE_RESUMED
    };
    Ok(Decision {
        events: vec![who.event_on(now, kind, Some(&issue.id()), &IssuePaused {})?],
        ..Decision::default()
    })
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::ByKey;
    use serde_json::{json, Value};

    use super::super::fixtures::{payload_id, Team, T0};
    use crate::attachments::Attachment;
    use crate::model::{Actor, AnswerDraft, Block, BlockValue, Command, RequestState, Resolution};
    use crate::store::{RequestFilter, Store};

    fn blocks(value: Value) -> Vec<Block> {
        serde_json::from_value(value).unwrap()
    }

    fn choice() -> Vec<Block> {
        blocks(json!([
            {"type": "text", "text": "Because"},
            {"type": "choice", "options": [{"label": "SQLite"}, {"label": "Postgres", "recommended": true}]}
        ]))
    }

    fn approval() -> Vec<Block> {
        blocks(json!([{"type": "approval", "label": "Deploy"}]))
    }

    fn question() -> Vec<Block> {
        blocks(json!([{"type": "free_text"}]))
    }

    fn ask(team: &Team, blocks: Vec<Block>) -> Command {
        Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: team.bo.clone(),
            title: "Which one?".into(),
            app: None,
            blocks,
        }
    }

    fn chose(option: &str) -> AnswerDraft {
        AnswerDraft::value(
            "choice",
            BlockValue::Choice {
                option: option.into(),
                label: String::new(),
            },
        )
    }

    fn approved(approved: bool, note: Option<&str>) -> AnswerDraft {
        AnswerDraft::value(
            "approval",
            BlockValue::Approval {
                approved,
                note: note.map(str::to_string),
            },
        )
    }

    fn wrote(text: &str) -> AnswerDraft {
        AnswerDraft::value("free_text", BlockValue::FreeText { text: text.into() })
    }

    fn bo(team: &Team) -> Actor {
        Actor::Member(team.bo.clone())
    }

    /// Asks as the agent and returns the request id.
    fn asked(team: &Team, blocks: Vec<Block>) -> String {
        let events = team.run(&team.agent(), ask(team, blocks), T0).unwrap();
        payload_id(&events[0])
    }

    fn answer(id: &str, answer: AnswerDraft) -> Command {
        Command::AnswerRequest {
            id: id.into(),
            answer,
        }
    }

    #[test]
    fn an_agent_asks_a_human_and_the_issue_shows_it_pending() {
        let team = Team::new();
        let id = asked(&team, choice());
        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.from, team.bot);
        assert_eq!(request.to, team.bo);
        assert_eq!(request.state, RequestState::Pending);
        assert_eq!(request.issue_key, team.issue);
        assert_eq!(request.blocks.len(), 2);
        assert_eq!(request.blocks[1].answer_id(), Some("choice"));
        assert_eq!(
            team.store
                .issue_requests(&team.store.id_of(&team.issue))
                .unwrap()
                .len(),
            1
        );
    }

    #[test]
    fn requests_go_to_active_humans_only() {
        let team = Team::new();
        let to = |id: &str| Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: id.into(),
            title: "Which one?".into(),
            app: None,
            blocks: question(),
        };
        assert_eq!(
            team.refused(&team.agent(), to(&team.bot), T0),
            "unprocessable"
        );
        assert_eq!(
            team.refused(&team.agent(), to("ghost"), T0),
            "unprocessable"
        );
        team.run(
            &team.human(),
            Command::RemoveMember {
                member: team.bo.clone(),
            },
            T0,
        )
        .unwrap();
        assert_eq!(
            team.refused(&team.agent(), to(&team.bo), T0),
            "unprocessable"
        );
    }

    #[test]
    fn a_request_must_ask_one_valid_decision() {
        let team = Team::new();
        let refused = |value: Value| team.refused(&team.agent(), ask(&team, blocks(value)), T0);
        assert_eq!(
            refused(json!([{"type": "text", "text": "Only context"}])),
            "invalid"
        );
        assert_eq!(
            refused(json!([{"type": "range", "min": 10, "max": 5}])),
            "invalid"
        );
        assert_eq!(
            refused(json!([{"type": "approval"}, {"type": "free_text"}])),
            "invalid"
        );
    }

    #[test]
    fn a_request_names_the_app_it_is_about() {
        let team = Team::new();
        let mut command = ask(&team, approval());
        if let Command::CreateRequest { app, .. } = &mut command {
            *app = Some(serde_json::from_value(json!({"domain": "WWW.Figma.com"})).unwrap());
        }
        let id = payload_id(&team.run(&team.agent(), command, T0).unwrap()[0]);
        let app = team.store.request(&id).unwrap().unwrap().app.unwrap();
        assert_eq!(app.domain, "www.figma.com");
        assert_eq!(app.name.as_deref(), Some("figma.com"));
    }

    fn uploaded(team: &Team, id: &str, by: &str, media_type: &str) {
        team.store
            .add_attachment(&Attachment {
                id: id.into(),
                sha256: "0".repeat(64),
                media_type: media_type.into(),
                size: 10,
                name: None,
                source_url: None,
                created_by: by.into(),
                created_at: T0,
            })
            .unwrap();
    }

    #[test]
    fn a_request_shows_only_its_askers_attachments_each_as_what_it_is() {
        let team = Team::new();
        uploaded(&team, "att_mine", &team.bot, "image/png");
        uploaded(&team, "att_page", &team.bot, "text/html");
        uploaded(&team, "att_theirs", &team.scout, "image/png");
        let image =
            |id: &str| blocks(json!([{"type": "image", "attachment": id}, {"type": "approval"}]));
        let demo =
            |id: &str| blocks(json!([{"type": "demo", "attachment": id}, {"type": "approval"}]));
        for refused in [
            image("att_theirs"),
            image("att_missing"),
            image("att_page"),
            demo("att_mine"),
        ] {
            assert_eq!(
                team.refused(&team.agent(), ask(&team, refused.clone()), T0),
                "unprocessable",
                "{refused:?}"
            );
        }
        team.run(&team.agent(), ask(&team, image("att_mine")), T0)
            .unwrap();
        team.run(&team.agent(), ask(&team, demo("att_page")), T0)
            .unwrap();
    }

    #[test]
    fn a_human_answers_in_their_own_words_and_the_request_is_answered_once() {
        let team = Team::new();
        let id = asked(&team, choice());
        let own = answer(&id, AnswerDraft::words("Neither"));
        team.run(&bo(&team), own.clone(), T0 + 5).unwrap();

        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.state, RequestState::Answered);
        let recorded = request.answer.unwrap();
        assert_eq!(recorded.draft.words.as_deref(), Some("Neither"));
        assert_eq!((recorded.by, recorded.at), (team.bo.clone(), T0 + 5));
        assert_eq!(team.refused(&bo(&team), own, T0 + 6), "conflict");
    }

    #[test]
    fn only_the_addressed_human_answers_and_agents_never_do() {
        let team = Team::new();
        let id = asked(&team, question());
        let reply = answer(&id, wrote("yes"));
        assert_eq!(team.refused(&team.agent(), reply.clone(), T0), "human_only");
        assert_eq!(team.refused(&team.human(), reply.clone(), T0), "forbidden");
        team.run(&bo(&team), reply, T0).unwrap();
    }

    #[test]
    fn answers_must_fit_the_request() {
        let team = Team::new();
        let choice = asked(&team, choice());
        let question = asked(&team, question());
        let approval = asked(&team, approval());
        let bad = [
            (&choice, chose("3")),
            (&choice, AnswerDraft::words("  ")),
            (&choice, approved(true, None)),
            (&question, wrote("")),
            (&question, approved(true, None)),
            (&approval, AnswerDraft::words("ok")),
            (&approval, wrote("ok")),
        ];
        for (id, draft) in bad {
            let command = answer(id, draft);
            assert_eq!(
                team.refused(&bo(&team), command.clone(), T0),
                "invalid",
                "{command:?}"
            );
        }
        let ok = [
            (&choice, chose("2")),
            (&question, wrote("because")),
            (&approval, approved(false, Some("not yet"))),
        ];
        for (id, draft) in ok {
            team.run(&bo(&team), answer(id, draft), T0).unwrap();
        }
        assert_eq!(
            team.refused(&bo(&team), answer("r_missing", approved(true, None)), T0),
            "not_found"
        );
    }

    #[test]
    fn an_answer_event_carries_the_typed_value_with_its_label() {
        let team = Team::new();
        let id = asked(&team, choice());
        let events = team.run(&bo(&team), answer(&id, chose("2")), T0).unwrap();
        assert_eq!(
            events[0].payload["values"]["choice"],
            json!({"type": "choice", "option": "2", "label": "Postgres"})
        );
        assert!(events[0].payload.get("words").is_none());
    }

    #[test]
    fn an_approved_draft_carries_the_final_text() {
        let team = Team::new();
        let id = asked(
            &team,
            blocks(json!([{"type": "draft", "text": "Hello all"}])),
        );
        let edited = AnswerDraft::value(
            "draft",
            BlockValue::Draft {
                approved: true,
                text: Some("Hello everyone".into()),
                changed: false,
                note: None,
            },
        );
        team.run(&bo(&team), answer(&id, edited), T0).unwrap();
        let recorded = team.store.request(&id).unwrap().unwrap().answer.unwrap();
        assert_eq!(
            recorded.draft.values["draft"],
            BlockValue::Draft {
                approved: true,
                text: Some("Hello everyone".into()),
                changed: true,
                note: None,
            }
        );
    }

    fn resolve(id: &str, resolution: Resolution) -> Command {
        Command::ResolveRequest {
            id: id.into(),
            resolution,
        }
    }

    fn elsewhere(answer: AnswerDraft, note: &str) -> Resolution {
        Resolution::AnsweredElsewhere {
            answer,
            note: note.into(),
        }
    }

    fn inbox(team: &Team) -> usize {
        let filter = RequestFilter {
            to: Some(team.bo.clone()),
            state: Some(RequestState::Pending),
            ..RequestFilter::default()
        };
        team.store.requests(&filter).unwrap().len()
    }

    #[test]
    fn the_asker_records_an_answer_given_elsewhere_and_the_inbox_empties() {
        let team = Team::new();
        let id = asked(&team, choice());
        assert_eq!(inbox(&team), 1);
        let events = team
            .run(
                &team.agent(),
                resolve(&id, elsewhere(chose("1"), "Bo answered in chat")),
                T0 + 5,
            )
            .unwrap();
        assert_eq!(events[0].kind, "request.resolved");
        assert_eq!(events[0].payload["outcome"], "answered_elsewhere");
        assert_eq!(
            events[0].payload["answer"]["values"]["choice"]["label"],
            "SQLite"
        );
        assert_eq!(events[0].payload["where"], "Bo answered in chat");

        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.state, RequestState::Answered);
        let recorded = request.answer.unwrap();
        assert_eq!(
            recorded.draft.values["choice"],
            BlockValue::Choice {
                option: "1".into(),
                label: "SQLite".into()
            }
        );
        assert_eq!(recorded.where_.as_deref(), Some("Bo answered in chat"));
        assert_eq!((recorded.by, recorded.at), (team.bot.clone(), T0 + 5));
        assert_eq!(inbox(&team), 0);
    }

    #[test]
    fn the_asker_withdraws_a_request_with_or_without_a_reason() {
        let team = Team::new();
        let first = asked(&team, approval());
        let second = asked(&team, question());
        let withdraw = |id: &str, reason: Option<&str>| {
            resolve(
                id,
                Resolution::Withdrawn {
                    reason: reason.map(str::to_string),
                },
            )
        };
        team.run(
            &team.agent(),
            withdraw(&first, Some("  Not needed  ")),
            T0 + 1,
        )
        .unwrap();
        team.run(&team.agent(), withdraw(&second, None), T0 + 2)
            .unwrap();

        let first = team.store.request(&first).unwrap().unwrap();
        assert_eq!(first.state, RequestState::Withdrawn);
        let withdrawal = first.withdrawal.unwrap();
        assert_eq!(withdrawal.reason.as_deref(), Some("Not needed"));
        assert_eq!((withdrawal.by, withdrawal.at), (team.bot.clone(), T0 + 1));
        assert!(first.answer.is_none());
        let second = team.store.request(&second).unwrap().unwrap();
        assert_eq!(second.withdrawal.unwrap().reason, None);
        assert_eq!(inbox(&team), 0);
    }

    #[test]
    fn only_the_asker_resolves_a_request_and_only_while_it_is_pending() {
        let team = Team::new();
        let id = asked(&team, question());
        let withdraw = resolve(&id, Resolution::Withdrawn { reason: None });
        // Not the addressee, not another human, not another agent.
        assert_eq!(
            team.refused(&bo(&team), withdraw.clone(), T0),
            "not_requester"
        );
        assert_eq!(
            team.refused(&team.human(), withdraw.clone(), T0),
            "not_requester"
        );
        assert_eq!(
            team.refused(&Actor::Member(team.scout.clone()), withdraw.clone(), T0),
            "not_requester"
        );
        assert_eq!(inbox(&team), 1);

        team.run(&team.agent(), withdraw.clone(), T0 + 1).unwrap();
        assert_eq!(team.refused(&team.agent(), withdraw, T0 + 2), "conflict");
        let elsewhere_again = resolve(&id, elsewhere(wrote("x"), "in chat"));
        assert_eq!(
            team.refused(&team.agent(), elsewhere_again, T0 + 3),
            "conflict"
        );

        // An answered request cannot be withdrawn, and the human cannot answer a withdrawn one.
        let answered = asked(&team, question());
        team.run(&bo(&team), answer(&answered, wrote("yes")), T0 + 4)
            .unwrap();
        assert_eq!(
            team.refused(
                &team.agent(),
                resolve(&answered, Resolution::Withdrawn { reason: None }),
                T0 + 5
            ),
            "conflict"
        );
        assert_eq!(
            team.refused(&bo(&team), answer(&id, wrote("late")), T0 + 6),
            "conflict"
        );
    }

    #[test]
    fn an_answer_given_elsewhere_fits_the_request_and_says_where() {
        let team = Team::new();
        let choice = asked(&team, choice());
        let question = asked(&team, question());
        let approval = asked(&team, approval());
        let bad = [
            (&choice, chose("3"), "chat"),
            (&choice, approved(true, None), "chat"),
            (&question, wrote(" "), "chat"),
            (&approval, AnswerDraft::words("ok"), "chat"),
            (&approval, approved(true, None), "  "),
        ];
        for (id, draft, note) in bad {
            assert_eq!(
                team.refused(&team.agent(), resolve(id, elsewhere(draft, note)), T0),
                "invalid"
            );
        }
        assert_eq!(inbox(&team), 3);
        let ok = [
            (&choice, AnswerDraft::words("Neither")),
            (&question, wrote("Friday")),
            (&approval, approved(false, None)),
        ];
        for (id, draft) in ok {
            team.run(
                &team.agent(),
                resolve(id, elsewhere(draft, "on a call")),
                T0,
            )
            .unwrap();
        }
        assert_eq!(
            team.refused(
                &team.agent(),
                resolve("r_missing", Resolution::Withdrawn { reason: None }),
                T0
            ),
            "not_found"
        );
        assert_eq!(inbox(&team), 0);
    }

    #[test]
    fn humans_pause_and_resume_but_agents_cannot() {
        let team = Team::new();
        let pause = Command::PauseIssue {
            key: team.issue.clone(),
        };
        let resume = Command::ResumeIssue {
            key: team.issue.clone(),
        };
        assert_eq!(team.refused(&team.agent(), pause.clone(), T0), "human_only");
        assert_eq!(
            team.refused(&team.agent(), resume.clone(), T0),
            "human_only"
        );

        assert_eq!(
            team.run(&team.human(), pause.clone(), T0 + 1)
                .unwrap()
                .len(),
            1
        );
        let issue = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap();
        assert_eq!(issue.paused_by, Some(team.ana.clone()));
        assert_eq!(issue.paused_at, Some(T0 + 1));
        assert!(team.run(&team.human(), pause, T0 + 2).unwrap().is_empty());

        team.run(&team.human(), resume.clone(), T0 + 3).unwrap();
        let issue = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap();
        assert_eq!((issue.paused_by, issue.paused_at), (None, None));
        assert!(team.run(&team.human(), resume, T0 + 4).unwrap().is_empty());
    }

    #[test]
    fn deleting_an_issue_takes_its_pending_requests_out_of_every_inbox() {
        let team = Team::new();
        let id = asked(&team, approval());
        let inbox = || {
            let filter = RequestFilter {
                to: Some(team.bo.clone()),
                state: Some(RequestState::Pending),
                ..RequestFilter::default()
            };
            team.store.requests(&filter).unwrap().len()
        };
        assert_eq!(inbox(), 1);

        team.run(
            &team.agent(),
            Command::DeleteIssue {
                key: team.issue.clone(),
            },
            T0 + 1,
        )
        .unwrap();

        assert!(team.store.request(&id).unwrap().is_none());
        assert_eq!(inbox(), 0);
        assert!(team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .is_none());
    }

    #[test]
    fn a_paused_issue_still_takes_writes() {
        let team = Team::new();
        team.run(
            &team.human(),
            Command::PauseIssue {
                key: team.issue.clone(),
            },
            T0,
        )
        .unwrap();
        team.run(
            &team.agent(),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: team.issue.clone(),
                body: "still working".into(),
            },
            T0,
        )
        .unwrap();
    }
}
