//! The tracker's REST endpoints. Every write goes through `apply`.

mod activity;
mod agents;
mod attachments;
mod changelog;
mod devices;
mod issue_files;
mod pulse;
mod push;
mod recurrences;
mod update;
mod views;
mod workspaces;

pub use agents::{invite_url, refuse_misplaced_hold, HOLD_PARAM, OPEN_SIGNUP_ENV, PUBLIC_URL_ENV};
pub use attachments::{DEMO_CSP, DEMO_PATH};

use std::collections::HashSet;

use axum::extract::{Path, State};
use axum::http::{HeaderMap, HeaderName, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use serde::{Deserialize, Deserializer};
use serde_json::{json, Value};

use crate::apply::MoveOutcome;
use crate::coalesce;
use crate::error::{Error, Result};
use crate::events::PROJECT_UPDATED;
use crate::issue_files::view as file_view;
use crate::mentions;
use crate::model::{
    Actor, AgentAccess, Command, Comment, Epic, Event, InboxMark, Issue, IssueDraft, IssueId,
    IssueLink, IssuePatch, Kind, Label, LinkRef, Member, Mention, MyWorkspace, Project, ProjectId,
    Recurrence, Request, Status,
};
use crate::placed::{Placed, Places};
use crate::reader::Reader;
use crate::relations;
use crate::server::{blocking, json_body, query, AppState, Auth, Body, Params};
use crate::store::{AssigneeFilter, IssueFilter, ParentFilter, Viewer};
use crate::views::View;

const DEFAULT_FEED_LIMIT: usize = 100;
const MAX_FEED_LIMIT: usize = 500;
/// The member field that holds a picture as a data URI.
const AVATAR_IMAGE: &str = "avatar_image";
const FILTER_ME: &str = "me";
const FILTER_NONE: &str = "none";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/members", get(members))
        .route("/api/projects", get(projects).post(create_project))
        .route(
            "/api/projects/{id}",
            patch(update_project).delete(delete_project),
        )
        .route("/api/projects/{id}/restore", post(restore_project))
        .route("/api/projects/{id}/transfer", post(transfer_project))
        .route("/api/projects/{id}/epics", get(epics).post(create_epic))
        .route("/api/projects/{id}/events", get(project_events))
        .route("/api/epics/{id}", patch(update_epic).delete(delete_epic))
        .route("/api/epics/{id}/restore", post(restore_epic))
        .route("/api/labels", get(labels).post(create_label))
        .route("/api/issues", get(issues).post(create_issue))
        .route(
            "/api/issues/{key}",
            get(issue).patch(update_issue).delete(delete_issue),
        )
        .route("/api/issues/{key}/move", get(preview_move).post(move_issue))
        .route("/api/issues/{key}/restore", post(restore_issue))
        .route("/api/issues/{key}/comments", post(create_comment))
        .route(
            "/api/issues/{key}/claim",
            post(claim_issue).delete(release_issue),
        )
        .route("/api/me/events", get(my_events))
        .route("/api/me/inbox", get(my_inbox))
        .route("/api/me/inbox/marks", post(mark_inbox))
        .route("/api/snapshot", get(snapshot))
        .merge(activity::routes())
        .merge(agents::routes())
        .merge(attachments::routes())
        .merge(changelog::routes())
        .merge(devices::routes())
        .merge(pulse::routes())
        .merge(push::routes())
        .merge(recurrences::routes())
        .merge(update::routes())
        .merge(views::routes())
        .merge(workspaces::routes())
}

/// The routes of files, with the body limit only the upload gets.
pub fn attachment_routes(upload_limit: usize) -> Router<AppState> {
    issue_files::routes(upload_limit)
}

fn normalized_key(key: &str) -> String {
    key.trim().to_ascii_uppercase()
}

/// `{ <name>: value, "events": [...] }`, 201 when something was written.
fn written(
    places: &Places,
    name: &str,
    value: impl serde::Serialize,
    events: &[Event],
) -> (StatusCode, Json<Value>) {
    let status = if events.is_empty() {
        StatusCode::OK
    } else {
        StatusCode::CREATED
    };
    let events = places.all(events);
    (status, Json(json!({ name: value, "events": events })))
}

fn changed(
    places: &Places,
    name: &str,
    value: impl serde::Serialize,
    events: &[Event],
) -> Json<Value> {
    Json(json!({ name: value, "events": places.all(events) }))
}

/// What an answer adds when the text just written, `now` over `before`, names a
/// member as `@Name`: the form that would have told them. Only members who can
/// be mentioned there, as the writer sees them, and never the writer.
///
/// It is asked once the write is committed, so a lookup that fails is no hint:
/// an error would have the caller write again.
async fn name_hint(
    state: &AppState,
    me: &Reader,
    project_id: &str,
    before: &str,
    now: &str,
) -> Option<String> {
    find_name_hint(state, me, project_id, before, now)
        .await
        .unwrap_or_else(|e| {
            tracing::warn!("looking up who a text names failed: {e}");
            None
        })
}

async fn find_name_hint(
    state: &AppState,
    me: &Reader,
    project_id: &str,
    before: &str,
    now: &str,
) -> Result<Option<String>> {
    if !now.contains('@') {
        return Ok(None);
    }
    let store = state.store.clone();
    let (me, project_id) = (me.clone(), project_id.to_string());
    let (before, now) = (before.to_string(), now.to_string());
    blocking(move || {
        let Some(workspace) = store.workspace_of_project(&project_id)? else {
            return Ok(None);
        };
        let members = store.members_in(Viewer {
            member: &me.id,
            workspace: Some(&workspace),
        })?;
        let members: Vec<Member> = (members.into_iter())
            .filter(|m| m.revoked_at.is_none())
            .collect();
        let names: Vec<&str> = members.iter().map(|m| m.name.as_str()).collect();
        let had = mentions::written_names(&before, &names);
        let has = mentions::written_names(&now, &names);
        let mut meant = vec![];
        for ((member, had), has) in members.iter().zip(had).zip(has) {
            // The writer stays among the names, so a longer one still wins.
            if member.id == me.id || has <= had || now.contains(&format!("@{{{}}}", member.id)) {
                continue;
            }
            let theirs = Viewer {
                member: &member.id,
                workspace: Some(&workspace),
            };
            if !store.hidden_in(theirs)?.project(&project_id) {
                meant.push(format!("@{{{}}} for @{}", member.id, member.name));
            }
        }
        Ok((!meant.is_empty()).then(|| {
            format!(
                "An @Name is saved as plain text and notifies nobody. A mention is \
                 @{{member_id}}: write {}.",
                meant.join(", ")
            )
        }))
    })
    .await
}

fn add_hint(answer: &mut Value, hint: Option<String>) {
    if let (Some(fields), Some(hint)) = (answer.as_object_mut(), hint) {
        fields.insert("hint".into(), hint.into());
    }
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

async fn members(Auth(me): Auth, State(state): State<AppState>) -> Result<Json<Vec<Member>>> {
    let store = state.store.clone();
    Ok(Json(blocking(move || store.members_in(me.viewer())).await?))
}

// ---- projects and epics ----

async fn projects(Auth(me): Auth, State(state): State<AppState>) -> Result<Json<Value>> {
    let store = state.store.clone();
    let found = blocking(move || {
        let hidden = store.hidden_in(me.viewer())?;
        let mut found = store.projects()?;
        found.retain(|p| !hidden.project(&p.id));
        Ok(json!(store.places()?.all(&found)))
    })
    .await?;
    Ok(Json(found))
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
    let project = read_project(&state, &me, &payload_id(&events)?).await?;
    let places = state.places().await?;
    Ok(written(&places, "project", places.of(&project), &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Renamed {
    name: Option<String>,
    /// A shared project's icon, one of the project icons; empty puts the default back.
    icon: Option<String>,
    /// Which agents can use the project: `all`, or `selected` with `agents`.
    agent_access: Option<AgentAccess>,
    /// With `agent_access: selected`, the agents let in (member ids).
    agents: Option<Vec<String>>,
    /// Agents to let in (member ids).
    #[serde(default)]
    invite: Vec<String>,
    /// Agents to take out.
    #[serde(default)]
    remove: Vec<String>,
}

async fn update_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<Renamed>,
) -> Result<Json<Value>> {
    let Renamed {
        name,
        icon,
        agent_access,
        agents,
        invite,
        remove,
    } = json_body(body)?;
    let access = match (agent_access, agents) {
        (Some(access), agents) => Some((access, agents.unwrap_or_default())),
        (None, None) => None,
        (None, Some(_)) => {
            return Err(Error::Invalid(
                "`agents` goes with `agent_access: selected`".into(),
            ))
        }
    };
    // A request that only changes agents is not a rename: it must not be refused as one.
    let only_agents = name.is_none()
        && icon.is_none()
        && !(access.is_none() && invite.is_empty() && remove.is_empty());
    let mut events = if only_agents {
        Vec::new()
    } else {
        state
            .apply(
                &me,
                Command::UpdateProject {
                    id: id.clone(),
                    name,
                    icon,
                },
            )
            .await?
    };
    // Who can use the project, one command each, in this order.
    let project_id = read_project(&state, &me, &id).await?.id;
    let set_access = access.map(|(access, agents)| Command::SetProjectAgentAccess {
        project_id: project_id.clone(),
        access,
        agents,
    });
    let agents = set_access
        .into_iter()
        .chain(
            invite
                .into_iter()
                .map(|member| Command::InviteProjectAgent {
                    project_id: project_id.clone(),
                    member,
                }),
        )
        .chain(
            remove
                .into_iter()
                .map(|member| Command::RemoveProjectAgent {
                    project_id: project_id.clone(),
                    member,
                }),
        );
    for command in agents {
        events.extend(state.apply(&me, command).await?);
    }
    let project = read_project(&state, &me, &id).await?;
    let places = state.places().await?;
    Ok(changed(&places, "project", places.of(&project), &events))
}

async fn delete_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    state.apply(&me, Command::DeleteProject { id }).await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Undo a delete, within ten minutes (law 17). Human-only.
async fn restore_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let events = state.apply(&me, Command::RestoreProject { id }).await?;
    Ok(restored(&state.places().await?, &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Transfer {
    /// The slug of the workspace the project goes to.
    to: String,
}

/// Take a project to another workspace, for an owner of both (law 34).
async fn transfer_project(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<Transfer>,
) -> Result<(StatusCode, Json<Value>)> {
    let Transfer { to } = json_body(body)?;
    let command = Command::TransferProject {
        project: id.clone(),
        to: to.clone(),
    };
    let events = state.apply(&me, command).await?;
    // The request named the workspace the project is no longer in.
    let (store, member) = (state.store.clone(), me.member.clone());
    let there = blocking(move || Reader::load(&*store, member, Some(&to))).await?;
    let project = read_project(&state, &there, &id).await?;
    // A personal project that gave its key up may be one they never see.
    let (store, me) = (state.store.clone(), there.clone());
    let hidden = blocking(move || store.hidden_in(me.viewer())).await?;
    let mut events = events;
    events.retain(|e| {
        let given_up = e.kind == PROJECT_UPDATED;
        !(given_up && hidden.project(e.payload["id"].as_str().unwrap_or_default()))
    });
    let places = state.places().await?;
    Ok(written(&places, "project", places.of(&project), &events))
}

/// `{ "events": [...] }`: what a restore wrote.
fn restored(places: &Places, events: &[Event]) -> (StatusCode, Json<Value>) {
    let events = places.all(events);
    (StatusCode::CREATED, Json(json!({ "events": events })))
}

/// A project by id or key. One the viewer cannot see is not found.
async fn read_project(state: &AppState, me: &Reader, id_or_key: &str) -> Result<Project> {
    let store = state.store.clone();
    let id_or_key = id_or_key.to_string();
    let me = me.clone();
    blocking(move || visible_project(&*store, &me, &id_or_key)).await
}

/// `?project=KEY[,KEY…]` on a list: the projects it names, each like any other
/// route that takes a project (id or key, the same `not_found`). `None` when
/// it is left out.
fn named_projects(
    store: &dyn crate::store::Store,
    me: &Reader,
    value: Option<&str>,
) -> Result<Option<HashSet<ProjectId>>> {
    let Some(value) = value else { return Ok(None) };
    value
        .split(',')
        .map(|named| Ok(visible_project(store, me, named.trim())?.id))
        .collect::<Result<_>>()
        .map(Some)
}

/// A project by id or key, as the reader sees it: a personal project they
/// are not in answers like one that does not exist. An id says its workspace;
/// a key needs one.
fn visible_project(
    store: &dyn crate::store::Store,
    me: &Reader,
    id_or_key: &str,
) -> Result<Project> {
    let by_id = store.project_by_id(id_or_key)?;
    if let Some(found) = visible(store, me, by_id)? {
        return Ok(found);
    }
    let by_key = store.project_by_key(&me.here()?.id, &normalized_key(id_or_key))?;
    visible(store, me, by_key)?.ok_or_else(|| not_found("project", id_or_key))
}

/// The issue a request names by its key, in the workspace it means, when the
/// reader may see it.
fn visible_issue(store: &dyn crate::store::Store, me: &Reader, key: &str) -> Result<Issue> {
    let hidden = store.hidden_in(me.viewer())?;
    store
        .issue_in(&me.here()?.id, key)?
        .filter(|i| !hidden.issue(&i.id()))
        .ok_or_else(|| not_found("issue", key))
}

fn visible(
    store: &dyn crate::store::Store,
    me: &Reader,
    project: Option<Project>,
) -> Result<Option<Project>> {
    let hidden = store.hidden_in(me.viewer())?;
    Ok(project.filter(|p| !hidden.project(&p.id)))
}

async fn epics(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project): Path<String>,
) -> Result<Json<Value>> {
    let store = state.store.clone();
    let epics = blocking(move || {
        let found = visible_project(&*store, &me, &project)?;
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
    archived: Option<bool>,
}

async fn create_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project_id): Path<String>,
    headers: HeaderMap,
    body: Body<NewEpic>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewEpic { name, description } = json_body(body)?;
    let command = Command::CreateEpic {
        project_id,
        name,
        description,
    };
    let events = state.apply(&me, keyed(&headers, command)).await?;
    let id = payload_id(&events)?;
    let store = state.store.clone();
    let epic = blocking(move || store.epic(&id)).await?;
    Ok(written(&state.places().await?, "epic", epic, &events))
}

async fn update_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<EpicPatch>,
) -> Result<Json<Value>> {
    let EpicPatch {
        name,
        description,
        archived,
    } = json_body(body)?;
    let events = state
        .apply(
            &me,
            Command::UpdateEpic {
                id: id.clone(),
                name,
                description,
                archived,
            },
        )
        .await?;
    let store = state.store.clone();
    let epic = blocking(move || store.epic(&id)).await?;
    Ok(changed(&state.places().await?, "epic", epic, &events))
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

/// Undo a delete, within ten minutes: the epic and the issues it left. Human-only.
async fn restore_epic(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let events = state.apply(&me, Command::RestoreEpic { id }).await?;
    Ok(restored(&state.places().await?, &events))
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

async fn labels(Auth(me): Auth, State(state): State<AppState>) -> Result<Json<Vec<Label>>> {
    let store = state.store.clone();
    let mut labels = blocking(move || store.labels()).await?;
    labels.retain(|l| match me.named() {
        Some(named) => named.id == l.workspace_id,
        None => me.slug_of(&l.workspace_id).is_some(),
    });
    Ok(Json(labels))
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
    Ok(written(&state.places().await?, "label", label, &events))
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
    /// `true`: some blocker is open. `false`: none is.
    blocked: Option<bool>,
    /// The key of a parent: only its sub-issues. `none`: only top-level issues, those that are
    /// no one's sub-issue.
    parent: Option<String>,
    /// `YYYY-MM-DD`, inclusive: issues due on or after this day. Both bounds compare
    /// the stored `due_date` (with a time, the day in `due_tz`), not `due_at`.
    due_from: Option<String>,
    /// `YYYY-MM-DD`, inclusive: issues due on or before this day.
    due_to: Option<String>,
    /// A recurrence id: only its copies.
    recurrence: Option<String>,
    /// A view id: only the issues that view holds for the caller.
    view: Option<String>,
    /// The caller's IANA zone, for a view that filters by due day.
    tz: Option<String>,
}

/// A due date bound of the list: a real day, or a 400 that shows how to write one.
fn due_bound(field: &str, value: Option<&str>) -> Result<Option<String>> {
    match value {
        None => Ok(None),
        Some(v) if crate::apply::is_calendar_day(v) => Ok(Some(v.to_string())),
        Some(v) => Err(Error::Invalid(format!(
            "{field} must be a real date written YYYY-MM-DD, for example 2026-12-21, not {v:?}"
        ))),
    }
}

fn assignee_filter(
    store: &dyn crate::store::Store,
    me: &Reader,
    asked: Option<&str>,
) -> Result<Option<AssigneeFilter>> {
    Ok(match asked {
        None => None,
        Some(FILTER_ME) => Some(AssigneeFilter::Member(me.id.clone())),
        Some(FILTER_NONE) => Some(AssigneeFilter::Unassigned),
        Some(id) => Some(AssigneeFilter::Member(
            (store.members_in(me.viewer())?.into_iter())
                .find(|m| m.id == id)
                .ok_or_else(|| Error::NotFound(crate::refusal::no_member(id)))?
                .id,
        )),
    })
}

/// The label of the caller's workspace with this name, spelled as it is kept.
fn known_label(store: &dyn crate::store::Store, me: &Reader, asked: &str) -> Result<String> {
    let here = &me.here()?.id;
    (store.labels()?.into_iter())
        .filter(|known| known.workspace_id == *here)
        .map(|known| known.name)
        .find(|known| known.eq_ignore_ascii_case(asked.trim()))
        .ok_or_else(|| {
            Error::NotFound(format!(
                "label {} not found; {}",
                crate::refusal::shown(asked),
                crate::refusal::FIND_LABELS
            ))
        })
}

async fn issues(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<IssueQuery>,
) -> Result<Json<Value>> {
    let q = query(params)?;
    let due_from = due_bound("due_from", q.due_from.as_deref())?;
    let due_to = due_bound("due_to", q.due_to.as_deref())?;
    if matches!((&due_from, &due_to), (Some(from), Some(to)) if from > to) {
        return Err(Error::Invalid("due_from is after due_to".into()));
    }
    let store = state.store.clone();
    let issues = blocking(move || {
        let hidden = store.hidden_in(me.viewer())?;
        let view = match &q.view {
            Some(id) => Some(views::visible(&*store, &me, id)?),
            None => None,
        };
        let project_id = match &q.project {
            Some(p) => Some(visible_project(&*store, &me, p)?.id),
            None => view.as_ref().map(|v| v.project_id.clone()),
        };
        let epic_id = match &q.epic {
            Some(e) => Some(
                store
                    .epic(e)?
                    .filter(|epic| !hidden.project(&epic.project_id))
                    .ok_or_else(|| Error::NotFound(crate::apply::no_epic(e)))?
                    .id,
            ),
            None => None,
        };
        let status = match &q.status {
            Some(s) => Some(Status::parse(s).ok_or_else(|| {
                let valid = Status::ALL.map(Status::as_str);
                Error::Invalid(crate::refusal::not_one_of("status", s, &valid))
            })?),
            None => None,
        };
        let assignee = assignee_filter(&*store, &me, q.assignee.as_deref())?;
        let label = q
            .label
            .as_deref()
            .map(|l| known_label(&*store, &me, l))
            .transpose()?;
        let found = store.issues(&IssueFilter {
            project_id,
            epic_id,
            status,
            assignee,
            label,
            claimed: q.claimed,
            blocked: q.blocked,
            parent: match q.parent.as_deref() {
                Some(FILTER_NONE) => Some(ParentFilter::TopLevel),
                Some(p) => Some(ParentFilter::Of(
                    visible_issue(&*store, &me, &normalized_key(p))?.id(),
                )),
                None => None,
            },
            due_from,
            due_to,
            recurrence: q.recurrence.clone(),
        })?;
        let mut found: Vec<Issue> = (found.into_iter())
            .filter(|i| !hidden.issue(&i.id()))
            .collect();
        if let Some(view) = view {
            views::keep_held(&*store, &view, &me.id, q.tz.as_deref(), &mut found)?;
        }
        Ok(found)
    })
    .await?;
    let (places, now) = (state.places().await?, crate::now_ms());
    let listed: Vec<_> = (issues.iter())
        .map(|issue| places.shown(issue, state.activities.on(issue, now)))
        .collect();
    Ok(Json(json!(listed)))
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
    /// Only with `status: "waiting"`, which needs it: what the issue waits for, and from whom.
    note: Option<String>,
    assignee_id: Option<String>,
    epic_id: Option<String>,
    /// `YYYY-MM-DD`. With `due_time`, the day in `due_tz`.
    due_date: Option<String>,
    /// `HH:MM`, 24 hours. Needs `due_date` and `due_tz`.
    due_time: Option<String>,
    /// The IANA zone `due_time` was meant in.
    due_tz: Option<String>,
    /// `trivial`, `mid` or `deep`.
    complexity: Option<String>,
    #[serde(default)]
    labels: Vec<String>,
    /// The key of the parent issue, in the same project.
    parent: Option<String>,
    /// Ids of your files uploaded with `POST /api/files` (no issue yet): they join the new issue.
    #[serde(default)]
    files: Vec<String>,
}

async fn create_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body<NewIssue>,
) -> Result<(StatusCode, Json<Value>)> {
    let b = json_body(body)?;
    let project_id = b
        .project_id
        .or(b.project)
        .ok_or_else(|| Error::Invalid("project or project_id is required".into()))?;
    let written_text = [&b.description, &b.note]
        .into_iter()
        .flatten()
        .map(String::as_str)
        .collect::<Vec<_>>()
        .join("\n\n");
    let draft = IssueDraft {
        project_id,
        title: b.title,
        description: b.description,
        status: b.status,
        note: b.note,
        assignee_id: b.assignee_id,
        epic_id: b.epic_id,
        due_date: b.due_date,
        due_time: b.due_time,
        due_tz: b.due_tz,
        complexity: b.complexity,
        labels: b.labels,
        parent: b.parent.as_deref().map(normalized_key),
        files: b.files,
    };
    let command = keyed(&headers, Command::CreateIssue(draft));
    let events = state.apply(&me, command).await?;
    let id = issue_id(&events)?;
    let store = state.store.clone();
    let (issue, files) = blocking(move || {
        let issue = store
            .issue(&id)?
            .ok_or_else(|| not_found("issue", id.key()))?;
        Ok((issue, store.issue_files(&id)?))
    })
    .await?;
    let hint = name_hint(&state, &me, &issue.project_id, "", &written_text).await;
    let places = state.places().await?;
    let (status, mut answer) = written(&places, "issue", places.of(&issue), &events);
    add_hint(&mut answer.0, hint);
    if let Some(fields) = answer.0.as_object_mut() {
        fields.insert("attachments".into(), files.iter().map(file_view).collect());
    }
    Ok((status, answer))
}

fn issue_id(events: &[Event]) -> Result<IssueId> {
    events
        .first()
        .and_then(|e| e.issue.clone())
        .ok_or_else(|| Error::Internal("event without an issue".into()))
}

async fn read_issue(state: &AppState, me: &Reader, key: &str) -> Result<Issue> {
    let store = state.store.clone();
    let (me, key) = (me.clone(), key.to_string());
    blocking(move || visible_issue(&*store, &me, &key)).await
}

async fn issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<Json<Value>> {
    let key = normalized_key(&key);
    let store = state.store.clone();
    let (issue, comments, requests, history, relations, files) = blocking(move || {
        let hidden = store.hidden_in(me.viewer())?;
        let issue = visible_issue(&*store, &me, &key)?;
        let id = issue.id();
        let comments = store.comments(&id)?;
        let requests = store.issue_requests(&id)?;
        let history = coalesce::history(&*store, &id)?;
        let relations = relations::view(&*store, &issue, &hidden)?;
        let files = store.issue_files(&id)?;
        Ok((issue, comments, requests, history, relations, files))
    })
    .await?;
    let places = state.places().await?;
    let mut page = json!({
        "issue": places.shown(&issue, state.activities.on(&issue, crate::now_ms())),
        "comments": comments,
        "attachments": files.iter().map(file_view).collect::<Vec<_>>(),
        "requests": places.all(&requests),
        "history": places.all(&history),
    });
    if let (Some(page), Value::Object(links)) = (page.as_object_mut(), relations) {
        page.extend(links);
    }
    Ok(Json(page))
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
    /// `YYYY-MM-DD`; null removes it, and the time with it.
    #[serde(default, deserialize_with = "nullable")]
    due_date: Option<Option<String>>,
    /// `HH:MM`; null removes the time and keeps the day.
    #[serde(default, deserialize_with = "nullable")]
    due_time: Option<Option<String>>,
    /// The IANA zone of `due_time`; alone, it moves the moment.
    #[serde(default, deserialize_with = "nullable")]
    due_tz: Option<Option<String>>,
    /// `trivial`, `mid` or `deep`; null removes it.
    #[serde(default, deserialize_with = "nullable")]
    complexity: Option<Option<String>>,
    labels: Option<Vec<String>>,
    /// Labels to put on and to take off; the others stay. Not with `labels`.
    add_labels: Option<Vec<String>>,
    remove_labels: Option<Vec<String>>,
    pull_requests: Option<PullRequestChanges>,
    #[serde(default)]
    add_links: Vec<LinkRef>,
    #[serde(default)]
    remove_links: Vec<LinkRef>,
    #[serde(default)]
    close_sub_issues: bool,
    /// With a move into `waiting`: what it waits for, and from whom.
    note: Option<String>,
}

/// Links to add and to remove, by URL. Adding one that is linked and removing
/// one that is not change nothing.
#[derive(Deserialize, Default)]
#[serde(deny_unknown_fields)]
struct PullRequestChanges {
    #[serde(default)]
    add: Vec<String>,
    #[serde(default)]
    remove: Vec<String>,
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
    let pull_requests = b.pull_requests.unwrap_or_default();
    let patch = IssuePatch {
        title: b.title,
        description: b.description,
        status: b.status,
        assignee_id,
        epic_id: b.epic_id,
        due_date: b.due_date,
        due_time: b.due_time,
        due_tz: b.due_tz,
        complexity: b.complexity,
        labels: b.labels,
        add_labels: b.add_labels.unwrap_or_default(),
        remove_labels: b.remove_labels.unwrap_or_default(),
        pull_requests_add: pull_requests.add,
        pull_requests_remove: pull_requests.remove,
        add_links: b.add_links,
        remove_links: b.remove_links,
        close_sub_issues: b.close_sub_issues,
        note: b.note,
    };
    // The description this write replaces, to tell what it adds.
    let rewritten = match &patch.description {
        // Unread, there is no hint: whether the write goes through is its own matter.
        Some(text) if text.contains('@') => (read_issue(&state, &me, &key).await.ok())
            .map(|issue| (issue.description, text.clone())),
        _ => None,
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
    let store = state.store.clone();
    let reader = me.clone();
    let (issue, relations, files) = blocking(move || {
        let issue = visible_issue(&*store, &me, &key)?;
        let hidden = store.hidden_in(me.viewer())?;
        let relations = relations::view(&*store, &issue, &hidden)?;
        let files = store.issue_files(&issue.id())?;
        Ok((issue, relations, files))
    })
    .await?;
    let hint = match &rewritten {
        Some((before, now)) => name_hint(&state, &reader, &issue.project_id, before, now).await,
        None => None,
    };
    let places = state.places().await?;
    let mut answer = changed(&places, "issue", places.of(&issue), &events);
    add_hint(&mut answer.0, hint);
    if let (Some(fields), Value::Object(links)) = (answer.0.as_object_mut(), relations) {
        fields.extend(links);
    }
    if let Some(fields) = answer.0.as_object_mut() {
        fields.insert("attachments".into(), files.iter().map(file_view).collect());
    }
    Ok(answer)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Move {
    status: Option<Status>,
    before: Option<String>,
    after: Option<String>,
    /// With a move into `waiting`: what it waits for, and from whom.
    note: Option<String>,
    /// Another project, by id or key: the issue becomes a new one there. On
    /// its own, without the fields above.
    project: Option<String>,
}

const PROJECT_MOVES_ALONE: &str = "`project` moves the issue to another project on its own: \
     send status, before, after and note in a second request, to the new key";

#[derive(Deserialize)]
struct MoveTo {
    project: String,
}

/// What a move to another project would take and leave behind. Writes nothing.
async fn preview_move(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    params: Params<MoveTo>,
) -> Result<Json<MoveOutcome>> {
    let MoveTo { project } = query(params)?;
    let key = normalized_key(&key);
    let store = state.store.clone();
    let actor = Actor::Member(me.id.clone());
    let workspace = me.slug().map(str::to_string);
    let outcome = blocking(move || {
        crate::apply::preview_move(&*store, &actor, workspace.as_deref(), &key, &project)
    });
    Ok(Json(outcome.await?))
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
        note,
        project,
    } = json_body(body)?;
    let key = normalized_key(&key);
    if let Some(project) = project {
        if status.is_some() || before.is_some() || after.is_some() || note.is_some() {
            return Err(Error::Unprocessable(PROJECT_MOVES_ALONE.into()));
        }
        return move_to_project(&state, &me, key, project).await;
    }
    let events = state
        .apply(
            &me,
            Command::MoveIssue {
                key: key.clone(),
                status,
                before: before.as_deref().map(normalized_key),
                after: after.as_deref().map(normalized_key),
                note,
            },
        )
        .await?;
    let issue = read_issue(&state, &me, &key).await?;
    let places = state.places().await?;
    Ok(changed(&places, "issue", places.of(&issue), &events))
}

/// `{ "issue": the new one, "moved": what the move did, "events": [...] }`.
async fn move_to_project(
    state: &AppState,
    me: &Reader,
    key: String,
    project: String,
) -> Result<Json<Value>> {
    let command = Command::MoveToProject { key, project };
    let events = state.apply(me, command).await?;
    let store = state.store.clone();
    let (events, moved) = blocking(move || {
        let moved = crate::apply::move_outcome(&*store, &events)?;
        Ok((events, moved))
    })
    .await?;
    let new_key = moved.issues.first().map(|issue| issue.to.clone());
    let issue = read_issue(state, me, &new_key.unwrap_or_default()).await?;
    let places = state.places().await?;
    let events = places.all(&events);
    let answer = json!({"issue": places.of(&issue), "moved": moved, "events": events});
    Ok(Json(answer))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewComment {
    body: String,
    /// Ids of files already on this issue and not yet on a comment.
    #[serde(default)]
    attachments: Vec<String>,
    /// Id of an earlier comment of this issue that the new one answers.
    #[serde(default)]
    reply_to: Option<String>,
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

/// Undo a delete, within ten minutes, with its comments and requests. Open
/// to agents too, like the delete.
async fn restore_issue(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let key = normalized_key(&key);
    let events = state
        .apply(&me, Command::RestoreIssue { key: key.clone() })
        .await?;
    let issue = read_issue(&state, &me, &key).await?;
    let places = state.places().await?;
    let (_, answer) = written(&places, "issue", places.of(&issue), &events);
    Ok((StatusCode::CREATED, answer))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewClaim {
    session: String,
    label: Option<String>,
    url: Option<String>,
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
        url,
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
                url,
                ttl_secs,
            },
        )
        .await?;
    let issue = read_issue(&state, &me, &key).await?;
    let places = state.places().await?;
    Ok(changed(&places, "issue", places.of(&issue), &events))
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
    let issue = read_issue(&state, &me, &key).await?;
    let places = state.places().await?;
    Ok(changed(&places, "issue", places.of(&issue), &events))
}

/// The writer's key for one write (law 40). A header and not a field of the
/// body: a server from before it ignores it instead of refusing.
pub(crate) const IDEMPOTENCY_KEY: HeaderName = HeaderName::from_static("idempotency-key");

/// The key as sent. Bytes that are not ASCII are refused with the command's own
/// words.
fn sent_key(headers: &HeaderMap) -> Option<String> {
    headers
        .get(IDEMPOTENCY_KEY)
        .map(|value| String::from_utf8_lossy(value.as_bytes()).into_owned())
}

/// A create or an upload under the writer's key, when one came (law 40).
pub(crate) fn keyed(headers: &HeaderMap, command: Command) -> Command {
    match sent_key(headers) {
        Some(key) => Command::Keyed {
            key,
            command: Box::new(command),
        },
        None => command,
    }
}

async fn create_comment(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    headers: HeaderMap,
    body: Body<NewComment>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewComment {
        body,
        attachments,
        reply_to,
    } = json_body(body)?;
    let key = normalized_key(&key);
    let written_text = body.clone();
    let idempotency_key = sent_key(&headers);
    let events = state
        .apply(
            &me,
            Command::CreateComment {
                idempotency_key,
                attachments,
                reply_to,
                issue_key: key.clone(),
                body,
            },
        )
        .await?;
    let (id, issue) = (payload_id(&events)?, issue_id(&events)?);
    let issue_project = issue.project().to_string();
    let store = state.store.clone();
    let (comment, files) = blocking(move || {
        let comment = store.comments(&issue)?.into_iter().find(|c| c.id == id);
        let files = store.issue_files(&issue)?;
        Ok((comment, files))
    })
    .await?;
    let mut comment = serde_json::to_value(comment).map_err(|e| Error::Internal(e.to_string()))?;
    let comment_id = comment["id"].as_str().map(str::to_string);
    if let (Some(fields), Some(id)) = (comment.as_object_mut(), comment_id) {
        let on_it: Vec<_> = files
            .iter()
            .filter(|a| a.comment_id.as_deref() == Some(id.as_str()))
            .map(file_view)
            .collect();
        fields.insert("attachments".into(), on_it.into());
    }
    let project = issue_project;
    let hint = name_hint(&state, &me, &project, "", &written_text).await;
    let (status, mut answer) = written(&state.places().await?, "comment", comment, &events);
    add_hint(&mut answer.0, hint);
    Ok((status, answer))
}

// ---- inbox ----

/// Only a human has an Inbox: an agent reads its feed.
fn require_human(me: &Member) -> Result<()> {
    match me.kind {
        Kind::Human => Ok(()),
        Kind::Agent => Err(Error::HumanOnly),
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct InboxQuery {
    /// Keys or ids, comma-separated: only the rows of these projects.
    project: Option<String>,
}

async fn my_inbox(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<InboxQuery>,
) -> Result<Json<Value>> {
    require_human(&me)?;
    let InboxQuery { project } = query(params)?;
    let store = state.store.clone();
    let (rows, places) = blocking(move || {
        let projects = named_projects(&*store, &me, project.as_deref())?;
        let mut rows = store.inbox_in(me.viewer())?;
        if let Some(projects) = projects {
            rows.retain(|r| projects.contains(r.issue_id.project()));
        }
        Ok((rows, store.places()?))
    })
    .await?;
    Ok(Json(json!({ "rows": places.all(&rows) })))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct InboxMarks {
    marks: Vec<MarkBody>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct MarkBody {
    issue_key: String,
    read_through: i64,
    archived_through: i64,
}

/// Sets the marks in one event and answers the whole Inbox after it: a row
/// archived here is no longer in it.
async fn mark_inbox(
    Auth(me): Auth,
    State(state): State<AppState>,
    body: Body<InboxMarks>,
) -> Result<Json<Value>> {
    let InboxMarks { marks } = json_body(body)?;
    let marks = marks
        .into_iter()
        .map(|m| InboxMark {
            issue_id: IssueId::default(),
            issue_key: normalized_key(&m.issue_key),
            read_through: m.read_through,
            archived_through: m.archived_through,
        })
        .collect();
    let events = state.apply(&me, Command::MarkInbox { marks }).await?;
    let store = state.store.clone();
    let rows = blocking(move || store.inbox_in(me.viewer())).await?;
    let places = state.places().await?;
    Ok(changed(&places, "rows", places.all(&rows), &events))
}

// ---- feed and snapshot ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct FeedQuery {
    after: Option<i64>,
    /// Signed, so that a negative one is told the range too.
    limit: Option<i64>,
}

/// How many events a page of either feed holds.
fn feed_limit(asked: Option<i64>) -> Result<usize> {
    let Some(asked) = asked else {
        return Ok(DEFAULT_FEED_LIMIT);
    };
    (usize::try_from(asked).ok())
        .filter(|n| (1..=MAX_FEED_LIMIT).contains(n))
        .ok_or_else(|| {
            Error::Invalid(format!(
                "limit must be from 1 to {MAX_FEED_LIMIT}, not {asked}: leave it out for \
                 {DEFAULT_FEED_LIMIT}, and read on with after set to next"
            ))
        })
}

async fn my_events(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<FeedQuery>,
) -> Result<Json<Value>> {
    let q = query(params)?;
    let after = q.after.unwrap_or(0).max(0);
    let limit = feed_limit(q.limit)?;
    let store = state.store.clone();
    let mut feed = blocking(move || coalesce::feed(&*store, me.viewer(), after, limit)).await?;
    // This feed is for agents, who read text: a picture's bytes are for screens.
    for event in &mut feed.events {
        if let Some(payload) = event.payload.as_object_mut() {
            payload.remove(AVATAR_IMAGE);
        }
    }
    let places = state.places().await?;
    Ok(Json(
        json!({ "events": places.all(&feed.events), "next": feed.next }),
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ProjectFeedQuery {
    after: Option<i64>,
    limit: Option<i64>,
}

/// Everything that happened in one project, the reader's own included.
async fn project_events(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    params: Params<ProjectFeedQuery>,
) -> Result<Json<Value>> {
    let q = query(params)?;
    let after = q.after.unwrap_or(0).max(0);
    let limit = feed_limit(q.limit)?;
    let project = read_project(&state, &me, &id).await?;
    let store = state.store.clone();
    let feed =
        blocking(move || store.project_feed_in(me.viewer(), &project.id, after, limit)).await?;
    let places = state.places().await?;
    Ok(Json(
        json!({ "events": places.all(&feed.events), "next": feed.next }),
    ))
}

/// What `GET /api/snapshot` answers: the read model, every row of a workspace
/// with its slug, and each file with its address.
#[derive(serde::Serialize)]
struct SnapshotView<'a> {
    seq: i64,
    workspaces: &'a [MyWorkspace],
    members: &'a [Member],
    projects: Vec<Placed<'a, &'a Project>>,
    epics: &'a [Epic],
    views: &'a [View],
    labels: &'a [String],
    workspace_labels: &'a [Label],
    issues: Vec<Placed<'a, &'a Issue>>,
    comments: Vec<Placed<'a, &'a Comment>>,
    requests: Vec<Placed<'a, &'a Request>>,
    links: Vec<Placed<'a, &'a IssueLink>>,
    mentions: Vec<Placed<'a, &'a Mention>>,
    files: Vec<Placed<'a, Value>>,
    recurrences: &'a [Recurrence],
}

async fn snapshot(Auth(me): Auth, State(state): State<AppState>) -> Result<Response> {
    let store = state.store.clone();
    let (snapshot, places) =
        blocking(move || Ok((store.snapshot_in(me.viewer())?, store.places()?))).await?;
    let view = SnapshotView {
        seq: snapshot.seq,
        workspaces: &snapshot.workspaces,
        members: &snapshot.members,
        projects: places.all(&snapshot.projects),
        epics: &snapshot.epics,
        views: &snapshot.views,
        labels: &snapshot.labels,
        workspace_labels: &snapshot.workspace_labels,
        issues: places.all(&snapshot.issues),
        comments: places.all(&snapshot.comments),
        requests: places.all(&snapshot.requests),
        links: places.all(&snapshot.links),
        mentions: places.all(&snapshot.mentions),
        files: (snapshot.files.iter())
            .map(|file| places.shown(file, file_view(file)))
            .collect(),
        recurrences: &snapshot.recurrences,
    };
    Ok(Json(view).into_response())
}
