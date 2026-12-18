//! Requests (an agent asks a human) and pausing issues.

use super::tracker::{find_issue, text_field, title_field};
use super::{required, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, IssuePaused, RequestAnswered, RequestCreated, RequestResolved, ResolveOutcome,
};
use crate::model::{
    AnswerDraft, AnswerKind, Kind, MemberId, RequestKind, RequestOption, RequestState, Resolution,
    MAX_OPTIONS, MIN_OPTIONS,
};
use crate::store::Tx;

const MAX_OPTION_CHARS: usize = 300;

/// The human a request is addressed to.
fn resolve_addressee(tx: &mut dyn Tx, id: &str) -> Result<MemberId> {
    match tx.member(id)? {
        Some(m) if m.kind == Kind::Human && m.revoked_at.is_none() => Ok(m.id),
        _ => Err(Error::Unprocessable(format!(
            "{id} is not an active human to ask"
        ))),
    }
}

fn valid_options(kind: RequestKind, options: &[RequestOption]) -> Result<Vec<RequestOption>> {
    if kind != RequestKind::Choice {
        if options.is_empty() {
            return Ok(vec![]);
        }
        return Err(Error::Invalid("only choice requests take options".into()));
    }
    if !(MIN_OPTIONS..=MAX_OPTIONS).contains(&options.len()) {
        return Err(Error::Invalid(format!(
            "a choice needs {MIN_OPTIONS} to {MAX_OPTIONS} options"
        )));
    }
    options
        .iter()
        .map(|option| {
            let label = required(&option.label, "option label")?;
            if label.chars().count() > MAX_OPTION_CHARS {
                return Err(Error::Invalid(format!(
                    "an option label must have at most {MAX_OPTION_CHARS} characters"
                )));
            }
            Ok(RequestOption {
                label,
                recommended: option.recommended,
            })
        })
        .collect()
}

#[allow(clippy::too_many_arguments)]
pub(super) fn create_request(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue_key: &str,
    to: &str,
    kind: RequestKind,
    title: &str,
    body: &str,
    options: &[RequestOption],
) -> Result<Decision> {
    let issue = find_issue(tx, issue_key)?;
    let payload = RequestCreated {
        id: format!("r_{}", crate::auth::random_hex(6)),
        to: resolve_addressee(tx, to)?,
        kind,
        title: title_field(title)?,
        body: text_field(body, "body")?,
        options: valid_options(kind, options)?,
    };
    Ok(Decision {
        events: vec![who.event_on(now, events::REQUEST_CREATED, Some(&issue.key), &payload)?],
        ..Decision::default()
    })
}

fn nonempty_text(answer: &AnswerDraft) -> Result<String> {
    match answer.text.as_deref().map(str::trim) {
        Some(text) if !text.is_empty() => Ok(text.to_string()),
        _ => Err(Error::Invalid("text is required".into())),
    }
}

/// The answer as recorded, or why it does not fit the request.
fn fitted_answer(
    kind: RequestKind,
    options: &[RequestOption],
    answer: &AnswerDraft,
) -> Result<AnswerDraft> {
    let mismatch = || {
        Err(Error::Invalid(format!(
            "this answer does not fit a {} request",
            kind.as_str()
        )))
    };
    let note = answer
        .note
        .as_deref()
        .map(str::trim)
        .filter(|n| !n.is_empty())
        .map(str::to_string);
    let draft = |kind, index, text, note| AnswerDraft {
        kind,
        index,
        text,
        note,
    };
    match (kind, answer.kind) {
        (RequestKind::Approval, AnswerKind::Approve | AnswerKind::Reject) => {
            Ok(draft(answer.kind, None, None, note))
        }
        (RequestKind::Choice, AnswerKind::Choose) => match answer.index {
            Some(index) if index < options.len() => {
                Ok(draft(AnswerKind::Choose, Some(index), None, None))
            }
            _ => Err(Error::Invalid(format!(
                "index must be 0 to {}",
                options.len().saturating_sub(1)
            ))),
        },
        (RequestKind::Choice, AnswerKind::Other) => Ok(draft(
            AnswerKind::Other,
            None,
            Some(nonempty_text(answer)?),
            None,
        )),
        (RequestKind::Question, AnswerKind::Answer) => Ok(draft(
            AnswerKind::Answer,
            None,
            Some(nonempty_text(answer)?),
            None,
        )),
        _ => mismatch(),
    }
}

pub(super) fn answer_request(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    answer: &AnswerDraft,
) -> Result<Decision> {
    who.require_human()?;
    let request = tx
        .request(id)?
        .ok_or_else(|| Error::NotFound(format!("request {id} not found")))?;
    if request.to != who.id {
        return Err(Error::Forbidden(
            "only the human a request is addressed to can answer it".into(),
        ));
    }
    if request.state != RequestState::Pending {
        return Err(Error::Conflict(format!(
            "this request is already {}",
            request.state.as_str()
        )));
    }
    let fitted = fitted_answer(request.kind, &request.options, answer)?;
    let label = fitted
        .index
        .and_then(|i| request.options.get(i))
        .map(|o| o.label.clone());
    let payload = RequestAnswered {
        id: request.id,
        request_type: Some(request.kind),
        label,
        answer: fitted,
    };
    Ok(Decision {
        events: vec![who.event_on(
            now,
            events::REQUEST_ANSWERED,
            Some(&request.issue_key),
            &payload,
        )?],
        ..Decision::default()
    })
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
    let request = tx
        .request(id)?
        .ok_or_else(|| Error::NotFound(format!("request {id} not found")))?;
    if request.from != who.id {
        return Err(Error::NotRequester(
            "only the member who asked a request can close it".into(),
        ));
    }
    if request.state != RequestState::Pending {
        return Err(Error::Conflict(format!(
            "this request is already {}",
            request.state.as_str()
        )));
    }
    let mut payload = RequestResolved {
        id: request.id.clone(),
        outcome: ResolveOutcome::Withdrawn,
        request_type: request.kind,
        answer: None,
        label: None,
        where_: None,
        reason: None,
    };
    match resolution {
        Resolution::AnsweredElsewhere { answer, note } => {
            let fitted = fitted_answer(request.kind, &request.options, answer)?;
            payload.outcome = ResolveOutcome::AnsweredElsewhere;
            payload.label = fitted
                .index
                .and_then(|i| request.options.get(i))
                .map(|o| o.label.clone());
            payload.answer = Some(fitted);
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
            Some(&request.issue_key),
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
    let issue = find_issue(tx, key)?;
    if issue.paused_at.is_some() == paused {
        return Ok(Decision::default());
    }
    let kind = if paused {
        events::ISSUE_PAUSED
    } else {
        events::ISSUE_RESUMED
    };
    Ok(Decision {
        events: vec![who.event_on(now, kind, Some(&issue.key), &IssuePaused {})?],
        ..Decision::default()
    })
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{payload_id, Team, T0};
    use crate::model::Resolution;
    use crate::model::{
        Actor, AnswerDraft, AnswerKind, Command, RequestKind, RequestOption, RequestState,
    };
    use crate::store::{RequestFilter, Store};

    fn ask(team: &Team, kind: RequestKind, options: &[&str]) -> Command {
        Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: team.bo.clone(),
            kind,
            title: "Which one?".into(),
            body: "Because".into(),
            options: options
                .iter()
                .map(|label| RequestOption {
                    label: (*label).into(),
                    recommended: false,
                })
                .collect(),
        }
    }

    fn answer(kind: AnswerKind, index: Option<usize>, text: Option<&str>) -> AnswerDraft {
        AnswerDraft {
            kind,
            index,
            text: text.map(str::to_string),
            note: None,
        }
    }

    fn bo(team: &Team) -> Actor {
        Actor::Member(team.bo.clone())
    }

    /// Asks as the agent and returns the request id.
    fn asked(team: &Team, kind: RequestKind, options: &[&str]) -> String {
        let events = team
            .run(&team.agent(), ask(team, kind, options), T0)
            .unwrap();
        payload_id(&events[0])
    }

    #[test]
    fn an_agent_asks_a_human_and_the_issue_shows_it_pending() {
        let team = Team::new();
        let id = asked(&team, RequestKind::Choice, &["A", "B"]);
        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.from, team.bot);
        assert_eq!(request.to, team.bo);
        assert_eq!(request.state, RequestState::Pending);
        assert_eq!(request.issue_key, team.issue);
        assert_eq!(team.store.issue_requests(&team.issue).unwrap().len(), 1);
    }

    #[test]
    fn requests_go_to_active_humans_only() {
        let team = Team::new();
        let to = |id: &str| Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: id.into(),
            kind: RequestKind::Question,
            title: "Which one?".into(),
            body: String::new(),
            options: vec![],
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
            Command::RevokeMember {
                id: team.bo.clone(),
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
    fn a_choice_has_two_to_nine_options_and_others_have_none() {
        let team = Team::new();
        let nine = ["1", "2", "3", "4", "5", "6", "7", "8", "9"];
        let ten = [nine.as_slice(), &["10"]].concat();
        assert_eq!(
            team.refused(
                &team.agent(),
                ask(&team, RequestKind::Choice, &["only"]),
                T0
            ),
            "invalid"
        );
        assert_eq!(
            team.refused(&team.agent(), ask(&team, RequestKind::Choice, &ten), T0),
            "invalid"
        );
        assert_eq!(
            team.refused(
                &team.agent(),
                ask(&team, RequestKind::Question, &["A", "B"]),
                T0
            ),
            "invalid"
        );
        team.run(&team.agent(), ask(&team, RequestKind::Choice, &nine), T0)
            .unwrap();
    }

    #[test]
    fn a_human_chooses_another_answer_and_the_request_is_answered_once() {
        let team = Team::new();
        let id = asked(&team, RequestKind::Choice, &["A", "B"]);
        let other = Command::AnswerRequest {
            id: id.clone(),
            answer: answer(AnswerKind::Other, None, Some("Neither")),
        };
        team.run(&bo(&team), other.clone(), T0 + 5).unwrap();

        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.state, RequestState::Answered);
        let recorded = request.answer.unwrap();
        assert_eq!(recorded.draft.text.as_deref(), Some("Neither"));
        assert_eq!((recorded.by, recorded.at), (team.bo.clone(), T0 + 5));
        assert_eq!(team.refused(&bo(&team), other, T0 + 6), "conflict");
    }

    #[test]
    fn only_the_addressed_human_answers_and_agents_never_do() {
        let team = Team::new();
        let id = asked(&team, RequestKind::Question, &[]);
        let reply = Command::AnswerRequest {
            id,
            answer: answer(AnswerKind::Answer, None, Some("yes")),
        };
        assert_eq!(team.refused(&team.agent(), reply.clone(), T0), "human_only");
        assert_eq!(team.refused(&team.human(), reply.clone(), T0), "forbidden");
        team.run(&bo(&team), reply, T0).unwrap();
    }

    #[test]
    fn answers_must_fit_the_request() {
        let team = Team::new();
        let choice = asked(&team, RequestKind::Choice, &["A", "B"]);
        let question = asked(&team, RequestKind::Question, &[]);
        let approval = asked(&team, RequestKind::Approval, &[]);
        let bad = [
            (&choice, answer(AnswerKind::Choose, Some(2), None)),
            (&choice, answer(AnswerKind::Choose, None, None)),
            (&choice, answer(AnswerKind::Other, None, Some("  "))),
            (&choice, answer(AnswerKind::Approve, None, None)),
            (&question, answer(AnswerKind::Answer, None, Some(""))),
            (&question, answer(AnswerKind::Approve, None, None)),
            (&approval, answer(AnswerKind::Answer, None, Some("ok"))),
        ];
        for (id, answer) in bad {
            let command = Command::AnswerRequest {
                id: id.clone(),
                answer,
            };
            assert_eq!(
                team.refused(&bo(&team), command.clone(), T0),
                "invalid",
                "{command:?}"
            );
        }
        let ok = [
            (&choice, answer(AnswerKind::Choose, Some(1), None)),
            (&question, answer(AnswerKind::Answer, None, Some("because"))),
            (
                &approval,
                AnswerDraft {
                    note: Some("go".into()),
                    ..answer(AnswerKind::Reject, None, None)
                },
            ),
        ];
        for (id, answer) in ok {
            team.run(
                &bo(&team),
                Command::AnswerRequest {
                    id: id.clone(),
                    answer,
                },
                T0,
            )
            .unwrap();
        }
        assert_eq!(
            team.refused(
                &bo(&team),
                Command::AnswerRequest {
                    id: "r_missing".into(),
                    answer: answer(AnswerKind::Approve, None, None)
                },
                T0
            ),
            "not_found"
        );
    }

    #[test]
    fn an_answer_event_says_what_was_asked_and_which_option_was_chosen() {
        let team = Team::new();
        let id = asked(&team, RequestKind::Choice, &["SQLite", "Postgres"]);
        let events = team
            .run(
                &bo(&team),
                Command::AnswerRequest {
                    id,
                    answer: answer(AnswerKind::Choose, Some(1), None),
                },
                T0,
            )
            .unwrap();
        assert_eq!(events[0].payload["request_type"], "choice");
        assert_eq!(events[0].payload["kind"], "choose");
        assert_eq!(events[0].payload["index"], 1);
        assert_eq!(events[0].payload["label"], "Postgres");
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
        let id = asked(&team, RequestKind::Choice, &["Agenda", "Notes"]);
        assert_eq!(inbox(&team), 1);
        let events = team
            .run(
                &team.agent(),
                resolve(
                    &id,
                    elsewhere(
                        answer(AnswerKind::Choose, Some(0), None),
                        "Bo answered in chat",
                    ),
                ),
                T0 + 5,
            )
            .unwrap();
        assert_eq!(events[0].kind, "request.resolved");
        assert_eq!(events[0].payload["outcome"], "answered_elsewhere");
        assert_eq!(events[0].payload["label"], "Agenda");
        assert_eq!(events[0].payload["where"], "Bo answered in chat");

        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(request.state, RequestState::Answered);
        let recorded = request.answer.unwrap();
        assert_eq!(recorded.draft.index, Some(0));
        assert_eq!(recorded.label.as_deref(), Some("Agenda"));
        assert_eq!(recorded.where_.as_deref(), Some("Bo answered in chat"));
        assert_eq!((recorded.by, recorded.at), (team.bot.clone(), T0 + 5));
        assert_eq!(inbox(&team), 0);
    }

    #[test]
    fn the_asker_withdraws_a_request_with_or_without_a_reason() {
        let team = Team::new();
        let first = asked(&team, RequestKind::Approval, &[]);
        let second = asked(&team, RequestKind::Question, &[]);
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
        let id = asked(&team, RequestKind::Question, &[]);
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
        let elsewhere_again = resolve(
            &id,
            elsewhere(answer(AnswerKind::Answer, None, Some("x")), "in chat"),
        );
        assert_eq!(
            team.refused(&team.agent(), elsewhere_again, T0 + 3),
            "conflict"
        );

        // An answered request cannot be withdrawn, and the human cannot answer a withdrawn one.
        let answered = asked(&team, RequestKind::Question, &[]);
        team.run(
            &bo(&team),
            Command::AnswerRequest {
                id: answered.clone(),
                answer: answer(AnswerKind::Answer, None, Some("yes")),
            },
            T0 + 4,
        )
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
            team.refused(
                &bo(&team),
                Command::AnswerRequest {
                    id,
                    answer: answer(AnswerKind::Answer, None, Some("late")),
                },
                T0 + 6
            ),
            "conflict"
        );
    }

    #[test]
    fn an_answer_given_elsewhere_fits_the_request_and_says_where() {
        let team = Team::new();
        let choice = asked(&team, RequestKind::Choice, &["A", "B"]);
        let question = asked(&team, RequestKind::Question, &[]);
        let approval = asked(&team, RequestKind::Approval, &[]);
        let bad = [
            (&choice, answer(AnswerKind::Choose, Some(2), None), "chat"),
            (&choice, answer(AnswerKind::Approve, None, None), "chat"),
            (
                &question,
                answer(AnswerKind::Answer, None, Some(" ")),
                "chat",
            ),
            (
                &approval,
                answer(AnswerKind::Answer, None, Some("ok")),
                "chat",
            ),
            (&approval, answer(AnswerKind::Approve, None, None), "  "),
        ];
        for (id, answer, note) in bad {
            assert_eq!(
                team.refused(&team.agent(), resolve(id, elsewhere(answer, note)), T0),
                "invalid"
            );
        }
        assert_eq!(inbox(&team), 3);
        let ok = [
            (&choice, answer(AnswerKind::Other, None, Some("Neither"))),
            (&question, answer(AnswerKind::Answer, None, Some("Friday"))),
            (&approval, answer(AnswerKind::Reject, None, None)),
        ];
        for (id, answer) in ok {
            team.run(
                &team.agent(),
                resolve(id, elsewhere(answer, "on a call")),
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
        let issue = team.store.issue(&team.issue).unwrap().unwrap();
        assert_eq!(issue.paused_by, Some(team.ana.clone()));
        assert_eq!(issue.paused_at, Some(T0 + 1));
        assert!(team.run(&team.human(), pause, T0 + 2).unwrap().is_empty());

        team.run(&team.human(), resume.clone(), T0 + 3).unwrap();
        let issue = team.store.issue(&team.issue).unwrap().unwrap();
        assert_eq!((issue.paused_by, issue.paused_at), (None, None));
        assert!(team.run(&team.human(), resume, T0 + 4).unwrap().is_empty());
    }

    #[test]
    fn deleting_an_issue_takes_its_pending_requests_out_of_every_inbox() {
        let team = Team::new();
        let id = asked(&team, RequestKind::Approval, &[]);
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
        assert!(team.store.issue(&team.issue).unwrap().is_none());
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
                issue_key: team.issue.clone(),
                body: "still working".into(),
            },
            T0,
        )
        .unwrap();
    }
}
