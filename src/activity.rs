//! What the agent of an issue does right now, as whatever runs it reports
//! (law 42): a turn runs, or its work waits for a free slot.
//!
//! Zirkular watches nobody, so a report runs out by itself. It is kept in
//! memory only: never in the log, nor in anything built from it.

use std::collections::HashMap;
use std::sync::{Mutex, MutexGuard, PoisonError};

use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};
use crate::model::{Issue, IssueId, Kind, Member, MemberId, ProjectId};
use crate::relations::is_open;
use crate::store::{Store, Viewer};

/// A report lasts this long unless it asks for another time.
pub const DEFAULT_TTL_SECS: i64 = 300;
pub const MIN_TTL_SECS: i64 = 30;
pub const MAX_TTL_SECS: i64 = 6 * 60 * 60;
pub const MAX_REASON_CHARS: usize = 120;
const MILLIS_PER_SEC: i64 = 1000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ActivityState {
    /// A turn runs now, or work it left in the background.
    Working,
    /// Work or an answer waits for a free slot.
    Queued,
}

/// What a harness sends: `PUT /api/issues/{key}/activity`.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Report {
    pub state: ActivityState,
    /// Why, in plain words on one line.
    pub reason: Option<String>,
    /// How long it holds unless it is sent again.
    pub ttl_secs: Option<i64>,
}

/// What a reader of the issue sees.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Activity {
    pub state: ActivityState,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    /// When this state began (ms). Sending the same state again keeps it.
    pub since: i64,
    pub expires_at: i64,
}

/// An issue as REST lists and shows it. `activity` is absent when there is none.
#[derive(Debug, Serialize)]
pub struct WithActivity<'a> {
    #[serde(flatten)]
    pub issue: &'a Issue,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub activity: Option<Activity>,
}

/// One entry of the set the sync stream sends. The project and the key name
/// the issue.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Shown {
    pub project_id: ProjectId,
    pub issue_key: String,
    /// The agent that reported it.
    pub member: MemberId,
    #[serde(flatten)]
    pub activity: Activity,
}

#[derive(Debug, Clone)]
struct Kept {
    by: MemberId,
    activity: Activity,
}

/// The last report on each issue. Whether it still counts is worked out when it
/// is read, so no other command has to clear one.
#[derive(Debug, Default)]
pub struct Activities {
    kept: Mutex<HashMap<IssueId, Kept>>,
}

impl Activities {
    fn kept(&self) -> MutexGuard<'_, HashMap<IssueId, Kept>> {
        self.kept.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Takes the report of `member` on `issue`, in place of the one before.
    pub fn report(
        &self,
        issue: &Issue,
        member: &Member,
        report: Report,
        now: i64,
    ) -> Result<Activity> {
        only_its_agent(issue, member)?;
        let reason = reason(report.reason.as_deref())?;
        let ttl = ttl_secs(report.ttl_secs)?;
        if !is_open(issue.status) {
            return Err(Error::Unprocessable(format!(
                "{} is {}: a closed issue has no activity",
                issue.key,
                issue.status.as_str()
            )));
        }
        let mut kept = self.kept();
        // What ran out is only dropped here: nothing reads it any more.
        kept.retain(|_, held| held.activity.expires_at > now);
        let since = (kept.get(&issue.id()))
            .filter(|held| held.by == member.id && held.activity.state == report.state)
            .map_or(now, |held| held.activity.since);
        let activity = Activity {
            state: report.state,
            reason,
            since,
            expires_at: now + ttl * MILLIS_PER_SEC,
        };
        let held = Kept {
            by: member.id.clone(),
            activity: activity.clone(),
        };
        kept.insert(issue.id(), held);
        Ok(activity)
    }

    /// Takes back the report of `member`; none is fine. Whoever reported may,
    /// also once the issue is closed or someone else's.
    pub fn clear(&self, issue: &Issue, member: &Member) -> Result<()> {
        let mut kept = self.kept();
        if (kept.get(&issue.id())).is_some_and(|held| held.by == member.id) {
            kept.remove(&issue.id());
            return Ok(());
        }
        only_its_agent(issue, member)
    }

    /// The activity of an issue: a report that has not run out, by the agent
    /// it is still assigned to, while it is open.
    pub fn of(&self, issue: &Issue, now: i64) -> Option<Activity> {
        let held = self.kept().get(&issue.id())?.clone();
        counts(&held, issue, now).then_some(held.activity)
    }

    pub fn on<'a>(&self, issue: &'a Issue, now: i64) -> WithActivity<'a> {
        WithActivity {
            issue,
            activity: self.of(issue, now),
        }
    }

    /// Every activity `viewer` may see, in one fixed order.
    pub fn seen_by(&self, store: &dyn Store, viewer: Viewer, now: i64) -> Result<Vec<Shown>> {
        let live: Vec<(IssueId, Kept)> = (self.kept().iter())
            .filter(|(_, held)| held.activity.expires_at > now)
            .map(|(id, held)| (id.clone(), held.clone()))
            .collect();
        if live.is_empty() {
            return Ok(vec![]);
        }
        let mut found = vec![];
        for (id, held) in live {
            if let Some(issue) = store.issue(&id)?.filter(|i| counts(&held, i, now)) {
                found.push((id, held, issue));
            }
        }
        // Read last, so a project that leaves the reader meanwhile is not shown.
        let hidden = store.hidden_in(viewer)?;
        let mut shown: Vec<Shown> = (found.into_iter())
            .filter(|(id, ..)| !hidden.issue(id))
            .map(|(_, held, issue)| Shown {
                project_id: issue.project_id,
                issue_key: issue.key,
                member: held.by,
                activity: held.activity,
            })
            .collect();
        shown.sort_by(|a, b| (&a.project_id, &a.issue_key).cmp(&(&b.project_id, &b.issue_key)));
        Ok(shown)
    }
}

fn counts(held: &Kept, issue: &Issue, now: i64) -> bool {
    held.activity.expires_at > now
        && issue.assignee_id.as_deref() == Some(&held.by)
        && is_open(issue.status)
}

fn only_its_agent(issue: &Issue, member: &Member) -> Result<()> {
    if member.kind == Kind::Agent && issue.assignee_id.as_deref() == Some(&member.id) {
        return Ok(());
    }
    Err(Error::Forbidden(format!(
        "only the agent {} is assigned to reports its activity, and that is not you",
        issue.key
    )))
}

/// Plain text on one line; blank means none.
fn reason(sent: Option<&str>) -> Result<Option<String>> {
    let reason = sent.unwrap_or_default().trim();
    let breaks = |c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}');
    if reason.chars().any(breaks) || reason.chars().count() > MAX_REASON_CHARS {
        return Err(Error::Invalid(format!(
            "reason must be plain text on one line, at most {MAX_REASON_CHARS} characters, \
             for example `Project limit: 2 sessions at once`"
        )));
    }
    Ok((!reason.is_empty()).then(|| reason.to_string()))
}

fn ttl_secs(asked: Option<i64>) -> Result<i64> {
    let ttl = asked.unwrap_or(DEFAULT_TTL_SECS);
    if (MIN_TTL_SECS..=MAX_TTL_SECS).contains(&ttl) {
        return Ok(ttl);
    }
    Err(Error::Invalid(format!(
        "ttl_secs must be {MIN_TTL_SECS} to {MAX_TTL_SECS}, not {ttl}: leave it out for \
         {DEFAULT_TTL_SECS}, and report again before it ends"
    )))
}
