//! Claims: which session handles an issue now.
//!
//! The assignee is who answers for an issue; the claim is the one concrete
//! session that works on it. Staleness is read from `expires_at` and never
//! logged, so replay stays exact.

use super::tracker::find_issue;
use super::{required, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, IssueClaimed, IssueReleased};
use crate::model::{
    Issue, NewEvent, ReleaseReason, Status, DEFAULT_CLAIM_TTL_SECS, MAX_CLAIM_LABEL_CHARS,
    MAX_CLAIM_TTL_SECS, MAX_CLAIM_URL_CHARS, MAX_SESSION_CHARS, MIN_CLAIM_TTL_SECS,
};
use crate::refusal;
use crate::store::Tx;

const MILLIS_PER_SEC: i64 = 1000;

fn bounded(value: &str, field: &str, max: usize) -> Result<String> {
    let value = value.trim();
    if value.chars().count() > max {
        return Err(Error::Invalid(format!(
            "{field} must have at most {max} characters"
        )));
    }
    Ok(value.to_string())
}

fn ttl_secs(requested: Option<i64>) -> Result<i64> {
    let ttl = requested.unwrap_or(DEFAULT_CLAIM_TTL_SECS);
    if (MIN_CLAIM_TTL_SECS..=MAX_CLAIM_TTL_SECS).contains(&ttl) {
        Ok(ttl)
    } else {
        Err(Error::Invalid(format!(
            "ttl_secs must be {MIN_CLAIM_TTL_SECS} to {MAX_CLAIM_TTL_SECS}"
        )))
    }
}

/// Schemes refused because the claimer is not the viewer: opening them would
/// run the claimer's script, or read the viewer's files, in the viewer's browser.
const REFUSED_URL_SCHEMES: [&str; 5] = ["javascript", "data", "vbscript", "file", "blob"];

/// The one check of a claim's `url`, shared by REST and MCP (both end here):
/// an absolute URL with a scheme, at most `MAX_CLAIM_URL_CHARS` characters.
/// Blank means no url.
pub fn claim_url(url: Option<&str>) -> Result<Option<String>> {
    let Some(url) = url.map(str::trim).filter(|url| !url.is_empty()) else {
        return Ok(None);
    };
    let teach = |why: String| {
        Error::Unprocessable(format!(
            "url {why}. Send the link a human opens to reach your session, for example \
             `hermes://open/<id>`: an absolute URL with a scheme, at most {MAX_CLAIM_URL_CHARS} \
             characters, not javascript:, data:, vbscript:, file: or blob:. Omit it to keep the held one"
        ))
    };
    if url.chars().count() > MAX_CLAIM_URL_CHARS {
        return Err(teach(format!("is over {MAX_CLAIM_URL_CHARS} characters")));
    }
    let scheme = url
        .split_once(':')
        .map(|(scheme, _)| scheme)
        .filter(|scheme| {
            scheme.starts_with(|c: char| c.is_ascii_alphabetic())
                && scheme
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'))
        });
    let Some(scheme) = scheme else {
        return Err(teach("has no scheme".into()));
    };
    if REFUSED_URL_SCHEMES.contains(&scheme.to_ascii_lowercase().as_str()) {
        return Err(teach(format!("uses the refused scheme `{scheme}:`")));
    }
    if url.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(teach("has whitespace or control characters".into()));
    }
    Ok(Some(url.to_string()))
}

#[allow(clippy::too_many_arguments)]
pub(super) fn claim_issue(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    session: &str,
    label: Option<&str>,
    url: Option<&str>,
    ttl_secs_requested: Option<i64>,
) -> Result<Decision> {
    if who.kind.is_none() {
        return Err(Error::Forbidden("only members can claim an issue".into()));
    }
    let session = bounded(&required(session, "session")?, "session", MAX_SESSION_CHARS)?;
    let label = label
        .map(|label| bounded(label, "label", MAX_CLAIM_LABEL_CHARS))
        .transpose()?
        .filter(|label| !label.is_empty());
    let url = claim_url(url)?;
    let ttl = ttl_secs(ttl_secs_requested)?;

    let issue = find_issue(tx, who, key)?;
    if matches!(issue.status, Status::Done | Status::Canceled) {
        return Err(Error::Unprocessable(format!(
            "{} is {}: a closed issue is not claimed",
            issue.key,
            issue.status.as_str()
        )));
    }
    let (label, url) = match &issue.claim {
        Some(held) if !held.is_stale(now) => {
            if !held.is_held_by(&who.id, &session) {
                let message = format!(
                    "claimed by {} (session {}) until {}",
                    holder_name(tx, &held.member)?,
                    held.session,
                    refusal::utc_minute(held.expires_at)
                );
                return Err(Error::Claimed(Box::new(held.clone()), message));
            }
            // Renewing without a label or url keeps the ones the claim has.
            (
                label.or_else(|| held.label.clone()),
                url.or_else(|| held.url.clone()),
            )
        }
        _ => (label, url),
    };
    let payload = IssueClaimed {
        member: who.id.clone(),
        session,
        label,
        url,
        expires_at: now.saturating_add(ttl * MILLIS_PER_SEC),
    };
    Ok(Decision {
        events: vec![who.event_on(now, events::ISSUE_CLAIMED, Some(&issue.id()), &payload)?],
        ..Decision::default()
    })
}

/// What a refusal calls whoever holds a claim.
pub(super) fn holder_name(tx: &mut dyn Tx, member: &str) -> Result<String> {
    let found = tx.member(member)?;
    Ok(found.map_or_else(|| member.to_string(), |m| m.name))
}

pub(super) fn release_issue(tx: &mut dyn Tx, who: &Who, now: i64, key: &str) -> Result<Decision> {
    let issue = find_issue(tx, who, key)?;
    let Some(held) = &issue.claim else {
        return Ok(Decision::default());
    };
    if who.is_agent() && held.member != who.id {
        return Err(Error::Forbidden(
            "only the member who holds a claim, or a human, can release it".into(),
        ));
    }
    let event = released(who, now, &issue, ReleaseReason::Released)?;
    Ok(Decision {
        events: event.into_iter().collect(),
        ..Decision::default()
    })
}

/// The release a move to `status` brings with it: Done and Canceled end a
/// claim, stale or not, so no claim outlives its issue's work.
pub(super) fn release_on_close(
    who: &Who,
    now: i64,
    issue: &Issue,
    status: Status,
) -> Result<Option<NewEvent>> {
    let reason = match status {
        Status::Done => ReleaseReason::Done,
        Status::Canceled => ReleaseReason::Canceled,
        _ => return Ok(None),
    };
    released(who, now, issue, reason)
}

fn released(who: &Who, now: i64, issue: &Issue, reason: ReleaseReason) -> Result<Option<NewEvent>> {
    let Some(held) = &issue.claim else {
        return Ok(None);
    };
    let payload = IssueReleased {
        member: held.member.clone(),
        reason,
    };
    who.event_on(now, events::ISSUE_RELEASED, Some(&issue.id()), &payload)
        .map(Some)
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{Team, T0};
    use crate::apply::fixtures::ByKey;
    use crate::events;
    use crate::model::{Actor, Command, IssuePatch, ReleaseReason, Status};
    use crate::store::Store;

    const MINUTE: i64 = 60_000;
    const HOUR: i64 = 60 * MINUTE;
    const DAY: i64 = 24 * HOUR;

    fn claim(team: &Team, session: &str) -> Command {
        Command::ClaimIssue {
            key: team.issue.clone(),
            session: session.into(),
            label: Some("PM chat".into()),
            url: None,
            ttl_secs: None,
        }
    }

    fn release(team: &Team) -> Command {
        Command::ReleaseIssue {
            key: team.issue.clone(),
        }
    }

    fn held(team: &Team) -> Option<crate::model::Claim> {
        team.store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .claim
    }

    fn set_status(team: &Team, status: Status, now: i64) {
        team.run(
            &team.human(),
            Command::UpdateIssue {
                key: team.issue.clone(),
                patch: IssuePatch {
                    status: Some(status),
                    ..IssuePatch::default()
                },
            },
            now,
        )
        .unwrap();
    }

    #[test]
    fn a_claim_defaults_to_a_day_and_changes_nothing_else_on_the_issue() {
        let team = Team::new();
        let before = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap();
        let events = team
            .run(&team.agent(), claim(&team, "hermes-1"), T0 + 5)
            .unwrap();

        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, events::ISSUE_CLAIMED);
        assert_eq!(events[0].payload["member"], team.bot.as_str());
        let after = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap();
        let claim = after.claim.clone().unwrap();
        assert_eq!(claim.session, "hermes-1");
        assert_eq!(claim.label.as_deref(), Some("PM chat"));
        assert_eq!(claim.expires_at, T0 + 5 + DAY);
        assert_eq!(claim.renewed_at, T0 + 5);
        assert_eq!(after.updated_at, before.updated_at);
        assert_eq!(
            (after.status, after.assignee_id, after.rank),
            (before.status, before.assignee_id, before.rank)
        );
    }

    #[test]
    fn the_same_member_and_session_renews_and_a_label_stays_unless_replaced() {
        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        let renew = Command::ClaimIssue {
            key: team.issue.clone(),
            session: "s1".into(),
            label: None,
            url: None,
            ttl_secs: Some(120),
        };
        team.run(&team.agent(), renew, T0 + HOUR).unwrap();
        let claim = held(&team).unwrap();
        assert_eq!(claim.expires_at, T0 + HOUR + 120_000);
        assert_eq!(claim.renewed_at, T0 + HOUR);
        assert_eq!(claim.label.as_deref(), Some("PM chat"));
    }

    #[test]
    fn another_session_or_member_is_refused_with_the_holder_until_the_claim_is_stale() {
        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();

        let other_member = team.run(
            &Actor::Member(team.scout.clone()),
            claim(&team, "s1"),
            T0 + 1,
        );
        let error = other_member.unwrap_err();
        assert_eq!(error.code(), "claimed");
        match error {
            crate::error::Error::Claimed(holder, _) => {
                assert_eq!(
                    (holder.member.as_str(), holder.session.as_str()),
                    (team.bot.as_str(), "s1")
                );
            }
            other => panic!("expected the holder, got {other}"),
        }
        // The same member in another session is another context.
        assert_eq!(
            team.refused(&team.agent(), claim(&team, "s2"), T0 + 1),
            "claimed"
        );
        assert_eq!(held(&team).unwrap().session, "s1");

        // Past `expires_at` the claim counts as free, with no event of its own.
        let events = team
            .run(
                &Actor::Member(team.scout.clone()),
                claim(&team, "s9"),
                T0 + DAY,
            )
            .unwrap();
        assert_eq!(events.len(), 1);
        assert_eq!(held(&team).unwrap().member, team.scout);
    }

    #[test]
    fn session_label_and_ttl_have_limits() {
        let team = Team::new();
        let with = |session: &str, label: &str, ttl: Option<i64>| Command::ClaimIssue {
            key: team.issue.clone(),
            session: session.into(),
            label: Some(label.into()),
            url: None,
            ttl_secs: ttl,
        };
        for bad in [
            with("", "ok", None),
            with("   ", "ok", None),
            with(&"s".repeat(201), "ok", None),
            with("s", &"l".repeat(81), None),
            with("s", "ok", Some(59)),
            with("s", "ok", Some(7 * 24 * 3600 + 1)),
            with("s", "ok", Some(-5)),
        ] {
            assert_eq!(team.refused(&team.agent(), bad, T0), "invalid");
        }
        team.run(
            &team.agent(),
            with(&"s".repeat(200), &"l".repeat(80), Some(60)),
            T0,
        )
        .unwrap();
        let fresh = Team::new();
        let blank_label = Command::ClaimIssue {
            key: fresh.issue.clone(),
            session: "s".into(),
            label: Some("  ".into()),
            url: None,
            ttl_secs: Some(7 * 24 * 3600),
        };
        fresh.run(&fresh.agent(), blank_label, T0).unwrap();
        assert_eq!(held(&fresh).unwrap().label, None);
    }

    fn claim_with_url(team: &Team, session: &str, url: Option<&str>) -> Command {
        Command::ClaimIssue {
            key: team.issue.clone(),
            session: session.into(),
            label: None,
            url: url.map(str::to_string),
            ttl_secs: None,
        }
    }

    #[test]
    fn a_url_stays_on_renewals_and_starts_fresh_for_another_session() {
        let team = Team::new();
        let link = "hermes://open/abc?profile=p";
        team.run(&team.agent(), claim_with_url(&team, "s1", Some(link)), T0)
            .unwrap();
        team.run(&team.agent(), claim_with_url(&team, "s1", None), T0 + HOUR)
            .unwrap();
        assert_eq!(held(&team).unwrap().url.as_deref(), Some(link));
        team.run(
            &Actor::Member(team.scout.clone()),
            claim_with_url(&team, "s2", None),
            T0 + 2 * DAY,
        )
        .unwrap();
        assert_eq!(held(&team).unwrap().url, None);
    }

    #[test]
    fn a_url_must_be_an_absolute_link_that_is_safe_to_open() {
        let team = Team::new();
        for bad in [
            "javascript:alert(1)",
            "JavaScript:alert(1)",
            "data:text/html,x",
            "vbscript:x",
            "file:///etc/passwd",
            "blob:https://a/b",
            "/relative/path",
            "no scheme",
            "https://a.test/x y",
        ] {
            assert_eq!(
                team.refused(&team.agent(), claim_with_url(&team, "s", Some(bad)), T0),
                "unprocessable",
                "{bad}"
            );
        }
        let long = format!("https://a.test/{}", "x".repeat(500));
        assert_eq!(
            team.refused(&team.agent(), claim_with_url(&team, "s", Some(&long)), T0),
            "unprocessable"
        );
        team.run(&team.agent(), claim_with_url(&team, "s", Some("  ")), T0)
            .unwrap();
        assert_eq!(held(&team).unwrap().url, None);
    }

    #[test]
    fn a_claim_logged_before_urls_existed_still_replays() {
        let team = Team::new();
        team.run(
            &team.agent(),
            claim_with_url(&team, "s1", Some("https://example.test/chat/1")),
            T0,
        )
        .unwrap();
        team.store
            .raw_exec_for_tests(
                "DROP TRIGGER events_no_update;
                 UPDATE events SET payload = json_remove(payload, '$.url') WHERE kind = 'issue.claimed'",
            )
            .unwrap();

        team.store.rebuild_projections().unwrap();

        let claim = held(&team).expect("the claim replays");
        assert_eq!((claim.session.as_str(), claim.url), ("s1", None));
    }

    #[test]
    fn claiming_needs_an_open_issue_and_a_member() {
        let team = Team::new();
        let ghost = Command::ClaimIssue {
            key: "TST-99".into(),
            session: "s".into(),
            label: None,
            url: None,
            ttl_secs: None,
        };
        assert_eq!(team.refused(&team.agent(), ghost, T0), "not_found");
        assert_eq!(
            team.refused(&Actor::System, claim(&team, "s"), T0),
            "forbidden"
        );
        set_status(&team, Status::Done, T0);
        assert_eq!(
            team.refused(&team.agent(), claim(&team, "s"), T0 + 1),
            "unprocessable"
        );
    }

    #[test]
    fn the_holder_or_any_human_releases_and_other_agents_may_not() {
        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        let scout = Actor::Member(team.scout.clone());
        assert_eq!(team.refused(&scout, release(&team), T0 + 1), "forbidden");
        assert!(held(&team).is_some());

        let events = team.run(&team.agent(), release(&team), T0 + 2).unwrap();
        assert_eq!(events[0].kind, events::ISSUE_RELEASED);
        assert_eq!(events[0].payload["reason"], "released");
        assert!(held(&team).is_none());

        // A human frees a claim that is not theirs, and says whose it was.
        team.run(&team.agent(), claim(&team, "s1"), T0 + 3).unwrap();
        let events = team.run(&team.human(), release(&team), T0 + 4).unwrap();
        assert_eq!(events[0].payload["member"], team.bot.as_str());
        assert!(held(&team).is_none());
    }

    #[test]
    fn releasing_without_a_claim_writes_nothing_and_a_stale_claim_can_be_cleared() {
        let team = Team::new();
        assert!(team
            .run(&team.agent(), release(&team), T0)
            .unwrap()
            .is_empty());
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        let events = team
            .run(&team.human(), release(&team), T0 + 2 * DAY)
            .unwrap();
        assert_eq!(events.len(), 1);
        assert!(held(&team).is_none());
    }

    #[test]
    fn done_and_canceled_release_the_claim_in_the_same_command() {
        for (status, reason) in [
            (Status::Done, ReleaseReason::Done),
            (Status::Canceled, ReleaseReason::Canceled),
        ] {
            let team = Team::new();
            team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
            let events = team
                .run(
                    &team.human(),
                    Command::MoveIssue {
                        key: team.issue.clone(),
                        status: Some(status),
                        before: None,
                        after: None,
                        note: None,
                    },
                    T0 + 1,
                )
                .unwrap();
            let kinds: Vec<_> = events.iter().map(|e| e.kind.as_str()).collect();
            assert_eq!(
                kinds,
                [
                    events::ISSUE_UPDATED,
                    events::ISSUE_RANKED,
                    events::ISSUE_RELEASED
                ]
            );
            assert_eq!(events[2].payload["reason"], serde_json::json!(reason));
            assert_eq!(events[2].payload["member"], team.bot.as_str());
            assert!(held(&team).is_none());
        }
    }

    #[test]
    fn other_status_changes_and_deletes_leave_no_claim_behind() {
        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        set_status(&team, Status::InProgress, T0 + 1);
        assert!(held(&team).is_some());
        set_status(&team, Status::Done, T0 + 2);
        assert!(held(&team).is_none());

        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        team.run(
            &team.human(),
            Command::DeleteIssue {
                key: team.issue.clone(),
            },
            T0 + 1,
        )
        .unwrap();
        assert!(team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .is_none());
    }

    #[test]
    fn deleting_the_project_drops_the_claims_of_its_issues_also_after_a_replay() {
        let team = Team::new();
        team.run(&team.agent(), claim(&team, "s1"), T0).unwrap();
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        team.run(
            &team.human(),
            Command::DeleteProject { id: project_id },
            T0 + 1,
        )
        .unwrap();
        let claimed = |team: &Team| {
            team.store
                .issues(&Default::default())
                .unwrap()
                .iter()
                .any(|i| i.claim.is_some())
        };
        assert!(team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .is_none());
        assert!(!claimed(&team));
        assert!(team.run(&team.agent(), release(&team), T0 + 2).is_err());

        team.store.rebuild_projections().unwrap();
        assert!(team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .is_none());
        assert!(!claimed(&team));
    }
}
