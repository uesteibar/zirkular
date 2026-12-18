//! The tracker's REST endpoints. Every write goes through `apply`.

mod agents;

pub use agents::{invite_url, PUBLIC_URL_ENV};

use axum::extract::rejection::{JsonRejection, QueryRejection};
use axum::extract::{Path, Query, State};
use axum::http::StatusCode;
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use serde::{Deserialize, Deserializer};
use serde_json::{json, Value};

use crate::coalesce;
use crate::error::{Error, Result};
use crate::model::{Command, Event, IssueDraft, IssuePatch, Member, Status};
use crate::server::{blocking, json_body, AppState, Auth};
use crate::store::{AssigneeFilter, Feed, IssueFilter, Snapshot};

const DEFAULT_FEED_LIMIT: usize = 100;
const MAX_FEED_LIMIT: usize = 500;
const FILTER_ME: &str = "me";
const FILTER_NONE: &str = "none";

type Body<T> = std::result::Result<Json<T>, JsonRejection>;
type Params<T> = std::result::Result<Query<T>, QueryRejection>;

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/members", get(members))
        .route("/api/projects", get(projects).post(create_project))
        .route(
            "/api/projects/{id}",
            patch(update_project).delete(delete_project),
        )
        .route("/api/projects/{id}/epics", get(epics).post(create_epic))
        .route("/api/epics/{id}", patch(update_epic).delete(delete_epic))
        .route("/api/labels", get(labels).post(create_label))
        .route("/api/issues", get(issues).post(create_issue))
        .route(
            "/api/issues/{key}",
            get(issue).patch(update_issue).delete(delete_issue),
        )
        .route("/api/issues/{key}/move", post(move_issue))
        .route("/api/issues/{key}/comments", post(create_comment))
        .route(
            "/api/issues/{key}/claim",
            post(claim_issue).delete(release_issue),
        )
        .route("/api/me/events", get(my_events))
        .route("/api/snapshot", get(snapshot))
        .merge(agents::routes())
}

fn query<T>(params: Params<T>) -> Result<T> {
    params
        .map(|Query(v)| v)
        .map_err(|e| Error::Invalid(format!("bad query: {}", e.body_text())))
}

fn normalized_key(key: &str) -> String {
    key.trim().to_ascii_uppercase()
}

/// `{ <name>: value, "events": [...] }`, 201 when something was written.
fn written(
    name: &str,
    value: impl serde::Serialize,
    events: &[Event],
) -> (StatusCode, Json<Value>) {
    let status = if events.is_empty() {
        StatusCode::OK
    } else {
        StatusCode::CREATED
    };
    (status, Json(json!({ name: value, "events": events })))
}

fn changed(name: &str, value: impl serde::Serialize, events: &[Event]) -> Json<Value> {
    Json(json!({ name: value, "events": events }))
}

/// Reorders are quiet (law 5): they stay in the log but not in a move's result.
fn without_reorders(events: Vec<Event>) -> Vec<Event> {
    events
        .into_iter()
        .filter(|e| e.kind != crate::events::ISSUE_RANKED)
        .collect()
}

fn not_found(what: &str, id: &str) -> Error {
    Error::NotFound(format!("{what} {id} not found"))
}

/// Absent stays `None`; a present `null` becomes `Some(None)`.
fn nullable<'de, D, T>(deserializer: D) -> std::result::Result<Option<Option<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(Some)
}

// ---- members ----

async fn members(_auth: Auth, State(state): State<AppState>) -> Result<Json<Vec<Member>>> {
    let store = state.store.clone();
    Ok(Json(blocking(move || store.members()).await?))
}

// ---- projects and epics ----

async fn projects(_auth: Auth, State(state): State<AppState>) -> Result<Json<Value>> {
    let store = state.store.clone();
    Ok(Json(json!(blocking(move || store.projects()).await?)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewProject {
    key: String,
    name: String,
}

async fn create_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    body: Body<NewProject>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewProject { key, name } = json_body(body)?;
    let events = state
        .apply(&me, Command::CreateProject { key, name })
        .await?;
    let project = read_project(&state, &payload_id(&events)?).await?;
    Ok(written("project", project, &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Renamed {
    name: Option<String>,
}

async fn update_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<Renamed>,
) -> Result<Json<Value>> {
    let Renamed { name } = json_body(body)?;
    let events = state
        .apply(
            &me,
            Command::UpdateProject {
                id: id.clone(),
                name,
            },
        )
        .await?;
    let project = read_project(&state, &id).await?;
    Ok(changed("project", project, &events))
}

async fn delete_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    state.apply(&me, Command::DeleteProject { id }).await?;
    Ok(StatusCode::NO_CONTENT)
}

/// A project by id or key.
async fn read_project(state: &AppState, id_or_key: &str) -> Result<crate::model::Project> {
    let store = state.store.clone();
    let id_or_key = id_or_key.to_string();
    blocking(move || {
        store
            .project_by_id(&id_or_key)?
            .or(store.project_by_key(&normalized_key(&id_or_key))?)
            .ok_or_else(|| not_found("project", &id_or_key))
    })
    .await
}

async fn epics(
    _auth: Auth,
    State(state): State<AppState>,
    Path(project): Path<String>,
) -> Result<Json<Value>> {
    let store = state.store.clone();
    let epics = blocking(move || {
        let found = store
            .project_by_id(&project)?
            .or(store.project_by_key(&normalized_key(&project))?)
            .ok_or_else(|| not_found("project", &project))?;
        store.epics(Some(&found.id))
    })
    .await?;
    Ok(Json(json!(epics)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewEpic {
    name: String,
    description: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct EpicPatch {
    name: Option<String>,
    description: Option<String>,
}

async fn create_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project_id): Path<String>,
    body: Body<NewEpic>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewEpic { name, description } = json_body(body)?;
    let events = state
        .apply(
            &me,
            Command::CreateEpic {
                project_id,
                name,
                description,
            },
        )
        .await?;
    let id = payload_id(&events)?;
    let store = state.store.clone();
    let epic = blocking(move || store.epic(&id)).await?;
    Ok(written("epic", epic, &events))
}

async fn update_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<EpicPatch>,
) -> Result<Json<Value>> {
    let EpicPatch { name, description } = json_body(body)?;
    let events = state
        .apply(
            &me,
            Command::UpdateEpic {
                id: id.clone(),
                name,
                description,
            },
        )
        .await?;
    let store = state.store.clone();
    let epic = blocking(move || store.epic(&id)).await?;
    Ok(changed("epic", epic, &events))
}

/// Human-only. The epic's issues stay in the project, without an epic.
async fn delete_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    state.apply(&me, Command::DeleteEpic { id }).await?;
    Ok(StatusCode::NO_CONTENT)
}

fn payload_id(events: &[Event]) -> Result<String> {
    events
        .first()
        .and_then(|e| e.payload.get("id"))
        .and_then(Value::as_str)
        .map(str::to_string)
        .ok_or_else(|| Error::Internal("event without an id".into()))
}

// ---- labels ----

async fn labels(_auth: Auth, State(state): State<AppState>) -> Result<Json<Vec<String>>> {
    let store = state.store.clone();
    Ok(Json(blocking(move || store.labels()).await?))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewLabel {
    name: String,
}

async fn create_label(
    Auth(me): Auth,
    State(state): State<AppState>,
    body: Body<NewLabel>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewLabel { name } = json_body(body)?;
    let events = state.apply(&me, Command::CreateLabel { name }).await?;
    let label = events
        .first()
        .and_then(|e| e.payload.get("name"))
        .cloned()
        .unwrap_or(Value::Null);
    Ok(written("label", label, &events))
}

// ---- issues ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct IssueQuery {
    project: Option<String>,
    epic: Option<String>,
    status: Option<String>,
    assignee: Option<String>,
    label: Option<String>,
    /// `true`: an active claim. `false`: none, or a stale one.
    claimed: Option<bool>,
}

async fn issues(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<IssueQuery>,
) -> Result<Json<Value>> {
    let q = query(params)?;
    let store = state.store.clone();
    let issues = blocking(move || {
        let project_id = match &q.project {
            Some(p) => Some(
                store
                    .project_by_id(p)?
                    .or(store.project_by_key(&normalized_key(p))?)
                    .ok_or_else(|| not_found("project", p))?
                    .id,
            ),
            None => None,
        };
        let epic_id = match &q.epic {
            Some(e) => Some(store.epic(e)?.ok_or_else(|| not_found("epic", e))?.id),
            None => None,
        };
        let status = match &q.status {
            Some(s) => Some(
                Status::parse(s).ok_or_else(|| Error::Invalid(format!("unknown status {s}")))?,
            ),
            None => None,
        };
        let assignee = match q.assignee.as_deref() {
            None => None,
            Some(FILTER_ME) => Some(AssigneeFilter::Member(me.id.clone())),
            Some(FILTER_NONE) => Some(AssigneeFilter::Unassigned),
            Some(id) => Some(AssigneeFilter::Member(
                store.member(id)?.ok_or_else(|| not_found("member", id))?.id,
            )),
        };
        let label = match &q.label {
            Some(l) => Some(
                store
                    .labels()?
                    .into_iter()
                    .find(|known| known.eq_ignore_ascii_case(l.trim()))
                    .ok_or_else(|| not_found("label", l))?,
            ),
            None => None,
        };
        store.issues(&IssueFilter {
            project_id,
            epic_id,
            status,
            assignee,
            label,
            claimed: q.claimed,
        })
    })
    .await?;
    Ok(Json(json!(issues)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewIssue {
    project_id: Option<String>,
    /// The project's key, as an alternative to `project_id`.
    project: Option<String>,
    title: String,
    description: Option<String>,
    status: Option<Status>,
    assignee_id: Option<String>,
    epic_id: Option<String>,
    #[serde(default)]
    labels: Vec<String>,
}

async fn create_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    body: Body<NewIssue>,
) -> Result<(StatusCode, Json<Value>)> {
    let b = json_body(body)?;
    let project_id = b
        .project_id
        .or(b.project)
        .ok_or_else(|| Error::Invalid("project or project_id is required".into()))?;
    let draft = IssueDraft {
        project_id,
        title: b.title,
        description: b.description,
        status: b.status,
        assignee_id: b.assignee_id,
        epic_id: b.epic_id,
        labels: b.labels,
    };
    let events = state.apply(&me, Command::CreateIssue(draft)).await?;
    let key = issue_key(&events)?;
    let issue = read_issue(&state, &key).await?;
    Ok(written("issue", issue, &events))
}

fn issue_key(events: &[Event]) -> Result<String> {
    events
        .first()
        .and_then(|e| e.issue_key.clone())
        .ok_or_else(|| Error::Internal("event without an issue key".into()))
}

async fn read_issue(state: &AppState, key: &str) -> Result<crate::model::Issue> {
    let store = state.store.clone();
    let key = key.to_string();
    blocking(move || store.issue(&key)?.ok_or_else(|| not_found("issue", &key))).await
}

async fn issue(
    _auth: Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<Json<Value>> {
    let key = normalized_key(&key);
    let store = state.store.clone();
    let (issue, comments, requests, history) = blocking(move || {
        let issue = store.issue(&key)?.ok_or_else(|| not_found("issue", &key))?;
        let comments = store.comments(&key)?;
        let requests = store.issue_requests(&key)?;
        let history = coalesce::history(&*store, &key)?;
        Ok((issue, comments, requests, history))
    })
    .await?;
    Ok(Json(json!({
        "issue": issue,
        "comments": comments,
        "requests": requests,
        "history": history,
    })))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct IssueChanges {
    title: Option<String>,
    description: Option<String>,
    status: Option<Status>,
    #[serde(default, deserialize_with = "nullable")]
    assignee_id: Option<Option<String>>,
    /// Alias of `assignee_id`; sending both with different values is an error.
    #[serde(default, deserialize_with = "nullable")]
    assignee: Option<Option<String>>,
    #[serde(default, deserialize_with = "nullable")]
    epic_id: Option<Option<String>>,
    labels: Option<Vec<String>>,
}

impl IssueChanges {
    fn assignee(&self) -> Result<Option<Option<String>>> {
        match (&self.assignee_id, &self.assignee) {
            (Some(a), Some(b)) if a != b => Err(Error::Invalid(
                "assignee and assignee_id differ; send only assignee_id".into(),
            )),
            (Some(a), _) | (None, Some(a)) => Ok(Some(a.clone())),
            (None, None) => Ok(None),
        }
    }
}

async fn update_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<IssueChanges>,
) -> Result<Json<Value>> {
    let b = json_body(body)?;
    let key = normalized_key(&key);
    let assignee_id = b.assignee()?;
    let patch = IssuePatch {
        title: b.title,
        description: b.description,
        status: b.status,
        assignee_id,
        epic_id: b.epic_id,
        labels: b.labels,
    };
    let events = state
        .apply(
            &me,
            Command::UpdateIssue {
                key: key.clone(),
                patch,
            },
        )
        .await?;
    Ok(changed("issue", read_issue(&state, &key).await?, &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Move {
    status: Option<Status>,
    before: Option<String>,
    after: Option<String>,
}

async fn move_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<Move>,
) -> Result<Json<Value>> {
    let Move {
        status,
        before,
        after,
    } = json_body(body)?;
    let key = normalized_key(&key);
    let events = state
        .apply(
            &me,
            Command::MoveIssue {
                key: key.clone(),
                status,
                before: before.as_deref().map(normalized_key),
                after: after.as_deref().map(normalized_key),
            },
        )
        .await?;
    Ok(changed(
        "issue",
        read_issue(&state, &key).await?,
        &without_reorders(events),
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewComment {
    body: String,
}

async fn delete_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<StatusCode> {
    let key = normalized_key(&key);
    state.apply(&me, Command::DeleteIssue { key }).await?;
    Ok(StatusCode::NO_CONTENT)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewClaim {
    session: String,
    label: Option<String>,
    ttl_secs: Option<i64>,
}

async fn claim_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<NewClaim>,
) -> Result<Json<Value>> {
    let NewClaim {
        session,
        label,
        ttl_secs,
    } = json_body(body)?;
    let key = normalized_key(&key);
    let events = state
        .apply(
            &me,
            Command::ClaimIssue {
                key: key.clone(),
                session,
                label,
                ttl_secs,
            },
        )
        .await?;
    Ok(changed("issue", read_issue(&state, &key).await?, &events))
}

async fn release_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<Json<Value>> {
    let key = normalized_key(&key);
    let events = state
        .apply(&me, Command::ReleaseIssue { key: key.clone() })
        .await?;
    Ok(changed("issue", read_issue(&state, &key).await?, &events))
}

async fn create_comment(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<NewComment>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewComment { body } = json_body(body)?;
    let key = normalized_key(&key);
    let events = state
        .apply(
            &me,
            Command::CreateComment {
                issue_key: key.clone(),
                body,
            },
        )
        .await?;
    let id = payload_id(&events)?;
    let store = state.store.clone();
    let comment =
        blocking(move || Ok(store.comments(&key)?.into_iter().find(|c| c.id == id))).await?;
    Ok(written("comment", comment, &events))
}

// ---- feed and snapshot ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct FeedQuery {
    after: Option<i64>,
    limit: Option<usize>,
}

async fn my_events(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<FeedQuery>,
) -> Result<Json<Feed>> {
    let q = query(params)?;
    let after = q.after.unwrap_or(0).max(0);
    let limit = q
        .limit
        .unwrap_or(DEFAULT_FEED_LIMIT)
        .clamp(1, MAX_FEED_LIMIT);
    let store = state.store.clone();
    Ok(Json(
        blocking(move || coalesce::feed(&*store, &me.id, after, limit)).await?,
    ))
}

async fn snapshot(_auth: Auth, State(state): State<AppState>) -> Result<Json<Snapshot>> {
    let store = state.store.clone();
    Ok(Json(blocking(move || store.snapshot()).await?))
}
