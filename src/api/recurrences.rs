//! Recurrences over REST (wire contract ZIR-169 §1, §3 and §4): a rule in a
//! zone and the issue each of its periods makes. Every read and write answers
//! the definition plus where it stands now (`View`). Recurrences follow their
//! project's visibility; agents and humans have the same powers (law 7).

use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{get, post};
use axum::{Json, Router};
use jiff::civil::Date;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use super::{
    changed, keyed, not_found, nullable, payload_id, query, visible_project, Body, Params,
};
use crate::apply::recurrences as copies;
use crate::error::{Error, Result};
use crate::model::{
    Command, Event, IssueKey, Kind, Recurrence, RecurrenceDraft, RecurrencePatch, Status,
};
use crate::placed::Places;
use crate::reader::Reader;
use crate::recur::{self, RuleKind};
use crate::server::{blocking, json_body, AppState, Auth};
use crate::store::{IssueFilter, Store};

/// The most copies a recurrence's read lists.
const COPIES_SHOWN: usize = 50;
/// The widest range of upcoming periods one read answers, in days apart.
const MAX_RANGE_DAYS: i32 = 62;

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/recurrences/preview", post(preview))
        .route(
            "/api/projects/{id}/recurrences",
            get(recurrences).post(create_recurrence),
        )
        .route(
            "/api/recurrences/{id}",
            get(recurrence)
                .patch(update_recurrence)
                .delete(delete_recurrence),
        )
        .route("/api/recurrences/{id}/restore", post(restore_recurrence))
        .route("/api/occurrences", get(occurrences))
}

/// A recurrence as REST and MCP read it: the definition, then what is
/// derived from it at read time.
#[derive(Serialize)]
pub struct View {
    #[serde(flatten)]
    recurrence: Recurrence,
    /// The copy that is not Done or Canceled, if any.
    open_copy: Option<IssueKey>,
    /// The earliest period not created yet: in the past while periods are
    /// queued, null once the rule has ended.
    next_at: Option<i64>,
    /// Periods whose time has come and that are not created yet.
    queued: usize,
    /// The rule has no period left (UNTIL or COUNT).
    ended: bool,
}

fn view(store: &dyn Store, recurrence: Recurrence, now: i64) -> Result<View> {
    let stopped = copies::stopped(store, &recurrence)?;
    let progress = recur::progress(&recurrence, stopped, now)?;
    Ok(View {
        open_copy: copies::open_copy(store, &recurrence.id)?,
        next_at: progress.next_at,
        queued: progress.queued,
        ended: progress.ended,
        recurrence,
    })
}

/// A recurrence the viewer can see, as read now.
fn visible(store: &dyn Store, me: &Reader, id: &str) -> Result<Recurrence> {
    let hidden = store.hidden_in(me.viewer())?;
    store
        .recurrence(id)?
        .filter(|r| !hidden.project(&r.project_id))
        .ok_or_else(|| not_found("recurrence", id))
}

async fn read_view(state: &AppState, me: &Reader, id: String) -> Result<View> {
    let store = state.store.clone();
    let me = me.clone();
    blocking(move || {
        let recurrence = visible(&*store, &me, &id)?;
        view(&*store, recurrence, crate::now_ms())
    })
    .await
}

/// `{ "recurrence": ..., "events": [...] }`, the answer of every write.
fn answer(places: &Places, status: StatusCode, recurrence: View, events: &[Event]) -> Response {
    (
        status,
        Json(json!({ "recurrence": recurrence, "events": places.all(events) })),
    )
}

type Response = (StatusCode, Json<Value>);

// ---- preview ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PreviewBody {
    text: String,
    tz: Option<String>,
    starts_at: Option<i64>,
}

/// What a text reads as, and its next periods. Stores nothing.
#[derive(Serialize)]
struct Preview {
    rule: String,
    rule_kind: RuleKind,
    sentence: String,
    tz: String,
    next: Vec<i64>,
}

async fn preview(
    Auth(me): Auth,
    State(state): State<AppState>,
    body: Body<PreviewBody>,
) -> Result<Json<Value>> {
    let PreviewBody {
        text,
        tz,
        starts_at,
    } = json_body(body)?;
    let store = state.store.clone();
    let preview = blocking(move || {
        let settings = store.notification_settings(&me.id)?;
        let tz = copies::zone_given_or_default(tz.as_deref(), me.kind == Kind::Agent, &settings);
        let now = crate::now_ms();
        let plan = recur::plan(&text, &tz, starts_at, now)?;
        let next = plan
            .schedule
            .periods_from(now)
            .take(recur::PREVIEW_PERIODS)
            .collect();
        Ok(Preview {
            sentence: plan.schedule.sentence(),
            rule: plan.rule,
            rule_kind: plan.kind,
            tz,
            next,
        })
    })
    .await?;
    Ok(Json(json!(preview)))
}

// ---- recurrences ----

async fn recurrences(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project): Path<String>,
) -> Result<Json<Value>> {
    let store = state.store.clone();
    let views = blocking(move || {
        let found = visible_project(&*store, &me, &project)?;
        let now = crate::now_ms();
        store
            .recurrences(Some(&found.id))?
            .into_iter()
            .map(|r| view(&*store, r, now))
            .collect::<Result<Vec<_>>>()
    })
    .await?;
    Ok(Json(json!({ "recurrences": views })))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewRecurrence {
    text: String,
    tz: Option<String>,
    starts_at: Option<i64>,
    title: Option<String>,
    description: Option<String>,
    labels: Option<Vec<String>>,
    assignee_id: Option<String>,
    epic_id: Option<String>,
    complexity: Option<String>,
    from_issue: Option<String>,
}

async fn create_recurrence(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project_id): Path<String>,
    headers: HeaderMap,
    body: Body<NewRecurrence>,
) -> Result<Response> {
    let NewRecurrence {
        text,
        tz,
        starts_at,
        title,
        description,
        labels,
        assignee_id,
        epic_id,
        complexity,
        from_issue,
    } = json_body(body)?;
    let draft = RecurrenceDraft {
        project_id,
        text,
        tz,
        starts_at,
        title,
        description,
        labels,
        assignee_id,
        epic_id,
        complexity,
        from_issue,
    };
    let command = keyed(&headers, Command::CreateRecurrence(draft));
    let events = state.apply(&me, command).await?;
    let made = read_view(&state, &me, payload_id(&events)?).await?;
    Ok(answer(
        &state.places().await?,
        StatusCode::CREATED,
        made,
        &events,
    ))
}

/// A copy as a recurrence's read lists it.
#[derive(Serialize)]
struct CopyView {
    key: IssueKey,
    title: String,
    status: Status,
    due_date: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    occurrence_at: Option<i64>,
}

async fn recurrence(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    let store = state.store.clone();
    let (recurrence, copies) = blocking(move || {
        let recurrence = visible(&*store, &me, &id)?;
        let mut copies = store.issues(&IssueFilter {
            recurrence: Some(id),
            ..IssueFilter::default()
        })?;
        copies.sort_by_key(|issue| std::cmp::Reverse(issue.number));
        let copies: Vec<CopyView> = copies
            .into_iter()
            .take(COPIES_SHOWN)
            .map(|issue| CopyView {
                key: issue.key,
                title: issue.title,
                status: issue.status,
                due_date: issue.due_date,
                occurrence_at: issue.occurrence_at,
            })
            .collect();
        Ok((view(&*store, recurrence, crate::now_ms())?, copies))
    })
    .await?;
    Ok(Json(json!({ "recurrence": recurrence, "copies": copies })))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Changes {
    text: Option<String>,
    tz: Option<String>,
    starts_at: Option<i64>,
    title: Option<String>,
    description: Option<String>,
    labels: Option<Vec<String>>,
    #[serde(default, deserialize_with = "nullable")]
    assignee_id: Option<Option<String>>,
    #[serde(default, deserialize_with = "nullable")]
    epic_id: Option<Option<String>>,
    #[serde(default, deserialize_with = "nullable")]
    complexity: Option<Option<String>>,
    paused: Option<bool>,
}

async fn update_recurrence(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<Changes>,
) -> Result<Json<Value>> {
    let Changes {
        text,
        tz,
        starts_at,
        title,
        description,
        labels,
        assignee_id,
        epic_id,
        complexity,
        paused,
    } = json_body(body)?;
    let patch = RecurrencePatch {
        text,
        tz,
        starts_at,
        title,
        description,
        labels,
        assignee_id,
        epic_id,
        complexity,
        paused,
    };
    let events = state
        .apply(
            &me,
            Command::UpdateRecurrence {
                id: id.clone(),
                patch,
            },
        )
        .await?;
    let changed_view = read_view(&state, &me, id).await?;
    Ok(changed(
        &state.places().await?,
        "recurrence",
        changed_view,
        &events,
    ))
}

/// Stops its copies and drops what is queued; the copies stay.
async fn delete_recurrence(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    let events = state.apply(&me, Command::DeleteRecurrence { id }).await?;
    let places = state.places().await?;
    Ok(Json(json!({ "events": places.all(&events) })))
}

/// Undo a delete, once, within ten minutes (law 17). It counts from now.
async fn restore_recurrence(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Response> {
    let events = state
        .apply(&me, Command::RestoreRecurrence { id: id.clone() })
        .await?;
    let restored = read_view(&state, &me, id).await?;
    Ok(answer(
        &state.places().await?,
        StatusCode::OK,
        restored,
        &events,
    ))
}

// ---- upcoming periods ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Range {
    from: String,
    to: String,
    project: Option<String>,
}

/// A period not created yet.
#[derive(Serialize)]
struct Occurrence {
    recurrence_id: String,
    project_id: String,
    at: i64,
    /// The period's day in the recurrence's zone: the copy's due date.
    day: String,
    title: String,
    assignee_id: Option<String>,
    /// Its time has come and it waits for the open copy to close.
    queued: bool,
}

fn day_of(field: &str, value: &str) -> Result<Date> {
    value.trim().parse().map_err(|_| {
        Error::Invalid(format!(
            "{field} {value:?} is not a day: give YYYY-MM-DD, such as \"2027-01-04\""
        ))
    })
}

fn range(from: &str, to: &str) -> Result<(Date, Date)> {
    let (from, to) = (day_of("from", from)?, day_of("to", to)?);
    if to < from {
        return Err(Error::Invalid(format!(
            "to {to} comes before from {from}: give the first day as from and the last as to"
        )));
    }
    let apart = from.until(to).map_or(i32::MAX, |span| span.get_days());
    if apart > MAX_RANGE_DAYS {
        return Err(Error::Invalid(format!(
            "from {from} and to {to} are {apart} days apart: ask for at most \
             {MAX_RANGE_DAYS}, such as a week or a month at a time"
        )));
    }
    Ok((from, to))
}

/// The periods of `recurrence` from day `from` to day `to`, both included.
fn periods_of(recurrence: &Recurrence, from: Date, to: Date, now: i64) -> Result<Vec<Occurrence>> {
    let schedule = recur::schedule_of(recurrence)?;
    let start = recur::floor(recurrence).max(schedule.start_of(from));
    let mut found = vec![];
    for at in schedule.periods_from(start) {
        let day = schedule.date(at);
        if day > to {
            break;
        }
        found.push(Occurrence {
            recurrence_id: recurrence.id.clone(),
            project_id: recurrence.project_id.clone(),
            at,
            day: day.to_string(),
            title: recurrence.template.title.clone(),
            assignee_id: recurrence.template.assignee_id.clone(),
            queued: at <= now,
        });
    }
    Ok(found)
}

async fn occurrences(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<Range>,
) -> Result<Json<Value>> {
    let Range { from, to, project } = query(params)?;
    let (from, to) = range(&from, &to)?;
    let store = state.store.clone();
    let found = blocking(move || {
        let project = match project {
            Some(project) => Some(visible_project(&*store, &me, &project)?.id),
            None => None,
        };
        let hidden = store.hidden_in(me.viewer())?;
        let now = crate::now_ms();
        let mut found = vec![];
        for recurrence in store.recurrences(project.as_deref())? {
            if hidden.project(&recurrence.project_id) || copies::stopped(&*store, &recurrence)? {
                continue;
            }
            found.extend(periods_of(&recurrence, from, to, now)?);
        }
        found.sort_by(|a, b| (a.at, &a.recurrence_id).cmp(&(b.at, &b.recurrence_id)));
        Ok(found)
    })
    .await?;
    Ok(Json(json!({ "occurrences": found })))
}
