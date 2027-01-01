//! The one write path: `apply(actor, command)` checks the command, then in one
//! transaction appends events and updates the projections.
//!
//! To add a command: add a `Command` variant, a `decide_*` function that checks
//! it and returns the events, an event kind with its projection, and a case in
//! `decide`.

mod access;
mod claims;
mod devices;
#[cfg(test)]
pub(crate) mod fixtures;
mod inbox;
mod issue_files;
mod notifications;
mod once;
pub(crate) use issue_files::{file_name, MAX_NAME_CHARS};
mod links;
mod personal;
#[cfg(test)]
mod project_icon_tests;
pub mod queue;
pub mod recurrences;
mod relocate;
mod requests;
pub use relocate::MoveOutcome;
pub mod restore;
mod settle;
pub use settle::SETTLE_MS;
mod tracker;
mod transfer;
mod views;
mod workspaces;

pub use tracker::is_calendar_day;
pub(crate) use tracker::{no_epic, zone_named};

use serde::Serialize;

use crate::avatar_image;
use crate::error::{Error, Result};
use crate::events::{self, Change, ImageChange, MemberJoined, MemberUpdated};
use crate::model::{
    Actor, CodeKind, Command, Effect, Event, IssueId, Kind, Member, MemberId, NewEvent,
    WorkspaceId, WorkspaceRole, GLYPHS,
};
use crate::refusal;
use crate::store::{Store, Tx};
use crate::workspace;

/// For MCP, which refuses a bad key before it can be a header.
pub(crate) use tracker::idempotency_key;

/// Check `command` and commit its events with their projections, or nothing.
pub fn apply(store: &dyn Store, actor: &Actor, command: Command) -> Result<Vec<Event>> {
    apply_to(store, actor, None, command)
}

/// `apply`, in the workspace the caller named by slug.
pub fn apply_to(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
    command: Command,
) -> Result<Vec<Event>> {
    let now = crate::now_ms();
    store.transact(&mut |tx| apply_to_in(tx, actor, workspace, &command, now))
}

/// The body of `apply`, for callers that own the transaction (and for tests
/// that need to fail after the events are written).
pub fn apply_in(tx: &mut dyn Tx, actor: &Actor, command: &Command, now: i64) -> Result<Vec<Event>> {
    apply_to_in(tx, actor, None, command, now)
}

/// `apply_in`, in the workspace the caller named by slug.
pub fn apply_to_in(
    tx: &mut dyn Tx,
    actor: &Actor,
    workspace: Option<&str>,
    command: &Command,
    now: i64,
) -> Result<Vec<Event>> {
    let who = Who::resolve(tx, actor)?.within(workspace)?;
    let decision = decide(tx, &who, command, now)?;

    if let Some(first) = decision.repeat {
        return Ok(vec![first]);
    }

    let mut written = Vec::with_capacity(decision.events.len());
    for new_event in decision.events {
        let event = tx.append(new_event)?;
        tx.project(&event)?;
        written.push(event);
    }
    for effect in &decision.effects {
        tx.effect(effect)?;
    }
    Ok(written)
}

/// What `Command::MoveToProject` would do now, refused as it would be, with
/// nothing written.
pub fn preview_move(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
    key: &str,
    project: &str,
) -> Result<MoveOutcome> {
    let command = Command::MoveToProject {
        key: key.into(),
        project: project.into(),
    };
    let mut outcome = MoveOutcome::default();
    store.transact(&mut |tx| {
        let who = Who::resolve(tx, actor)?.within(workspace)?;
        let decision = decide(tx, &who, &command, crate::now_ms())?;
        let events = decision.events.iter();
        outcome = relocate::outcome(tx, events.map(|e| (e.kind.as_str(), &e.payload)))?;
        Ok(vec![])
    })?;
    Ok(outcome)
}

/// What the move that wrote `events` did.
pub fn move_outcome(store: &dyn Store, events: &[Event]) -> Result<MoveOutcome> {
    let mut outcome = MoveOutcome::default();
    store.transact(&mut |tx| {
        let events = events.iter();
        outcome = relocate::outcome(tx, events.map(|e| (e.kind.as_str(), &e.payload)))?;
        Ok(vec![])
    })?;
    Ok(outcome)
}

/// What a command resolved to, before anything is written.
#[derive(Default)]
struct Decision {
    events: Vec<NewEvent>,
    /// Stored next to the log, never in it, after the events.
    effects: Vec<Effect>,
    /// An event already in the log that answers a repeated command, which
    /// writes nothing (law 40).
    repeat: Option<Event>,
}

/// The actor, checked against the current members.
struct Who {
    id: String,
    /// `None` for the system actor.
    kind: Option<Kind>,
    /// The workspaces they may act in, the oldest first: every one for the
    /// system actor.
    places: Vec<Place>,
    /// The one of `places` the command names.
    named: Option<Place>,
}

/// A workspace, as whoever acts in it.
#[derive(Clone)]
struct Place {
    id: WorkspaceId,
    slug: String,
    name: String,
    /// Whether they may do what its owners may.
    owner: bool,
}

impl Who {
    fn resolve(tx: &mut dyn Tx, actor: &Actor) -> Result<Who> {
        match actor {
            Actor::System => Ok(Who {
                id: actor.id().to_string(),
                kind: None,
                places: tx
                    .workspaces()?
                    .into_iter()
                    .map(|w| Place {
                        id: w.id,
                        slug: w.slug,
                        name: w.name,
                        owner: true,
                    })
                    .collect(),
                named: None,
            }),
            Actor::Member(id) => match tx.member(id)? {
                Some(m) if m.revoked_at.is_none() => Ok(Who {
                    places: tx
                        .workspaces_of(&m.id)?
                        .into_iter()
                        .map(|w| Place {
                            id: w.id,
                            slug: w.slug,
                            name: w.name,
                            owner: w.role == WorkspaceRole::Owner,
                        })
                        .collect(),
                    id: m.id,
                    kind: Some(m.kind),
                    named: None,
                }),
                _ => Err(Error::Unauthenticated("unknown or revoked member".into())),
            },
        }
    }

    /// The same actor, in the workspace the caller named. One they are not in
    /// is refused like one that does not exist.
    fn within(mut self, workspace: Option<&str>) -> Result<Who> {
        if let Some(slug) = workspace {
            let place = self.places.iter().find(|p| p.slug == slug).cloned();
            self.named = Some(place.ok_or_else(|| workspace::unknown(slug))?);
        }
        Ok(self)
    }

    /// The workspace a command acts in when nothing else says it: the one it
    /// names, or the actor's only one. The system actor's is the first.
    fn place(&self) -> Result<&Place> {
        if let Some(named) = &self.named {
            return Ok(named);
        }
        match self.places.as_slice() {
            [only] => Ok(only),
            [first, ..] if self.kind.is_none() => Ok(first),
            places => Err(workspace::which(
                places.iter().map(|p| (p.slug.as_str(), p.name.as_str())),
            )),
        }
    }

    fn is_agent(&self) -> bool {
        self.kind == Some(Kind::Agent)
    }

    /// Agents may not do this. The system actor (the operator CLI) may.
    fn require_human(&self) -> Result<()> {
        if self.is_agent() {
            Err(Error::HumanOnly)
        } else {
            Ok(())
        }
    }

    fn event<P: Serialize>(&self, now: i64, kind: &str, payload: &P) -> Result<NewEvent> {
        self.event_on(now, kind, None, payload)
    }

    /// An event about one issue: the log keeps which one beside the payload.
    fn event_on<P: Serialize>(
        &self,
        now: i64,
        kind: &str,
        issue: Option<&IssueId>,
        payload: &P,
    ) -> Result<NewEvent> {
        Ok(NewEvent {
            workspace_id: None,
            at: now,
            actor: self.id.clone(),
            kind: kind.to_string(),
            issue: issue.cloned(),
            payload: serde_json::to_value(payload)?,
        })
    }
}

fn decide(tx: &mut dyn Tx, who: &Who, command: &Command, now: i64) -> Result<Decision> {
    if who.kind.is_some() && names_by_key(command) {
        // What only a human may do is refused for that first.
        if let Command::PauseIssue { .. } | Command::ResumeIssue { .. } = command {
            who.require_human()?;
        }
        who.place()?;
    }
    personal::decide(tx, who, command, now)
}

/// Whether a command says what it acts on by an issue key, which only means
/// something inside one workspace.
fn names_by_key(command: &Command) -> bool {
    if let Command::Keyed { command, .. } = command {
        return names_by_key(command);
    }
    matches!(
        command,
        Command::UpdateIssue { .. }
            | Command::MoveIssue { .. }
            | Command::MoveToProject { .. }
            | Command::DeleteIssue { .. }
            | Command::RestoreIssue { .. }
            | Command::ClaimIssue { .. }
            | Command::ReleaseIssue { .. }
            | Command::PauseIssue { .. }
            | Command::ResumeIssue { .. }
            | Command::CreateComment { .. }
            | Command::AddAttachment { .. }
            | Command::CreateRequest { .. }
    )
}

/// The command itself, against the store as the actor sees it.
fn decide_command(tx: &mut dyn Tx, who: &Who, command: &Command, now: i64) -> Result<Decision> {
    match command {
        Command::Keyed { key, command } => once::keyed(tx, who, now, key, command),
        Command::JoinHuman {
            name,
            email,
            role,
            password_hash,
        } => decide_join_human(tx, who, now, name, email, role.as_deref(), password_hash),
        Command::SignUp {
            name,
            email,
            role,
            password_hash,
        } => access::sign_up(tx, who, now, name, email, role.as_deref(), password_hash),
        Command::JoinAgent {
            name,
            avatar,
            avatar_image,
        } => decide_join_agent(tx, who, now, name, avatar, avatar_image.as_deref()),
        Command::UpdateMember {
            id,
            name,
            short,
            avatar,
            avatar_image,
        } => decide_update_member(
            tx,
            who,
            now,
            id,
            name.as_deref(),
            short.as_deref(),
            avatar.as_deref(),
            avatar_image.as_deref(),
        ),
        Command::CreateInvite { code_hash } => {
            access::create_code(who, now, CodeKind::Invite, code_hash)
        }
        Command::CreateConnectCode { code_hash } => {
            access::create_code(who, now, CodeKind::Connect, code_hash)
        }
        Command::AcceptInvite {
            code_hash,
            name,
            email,
            password_hash,
        } => access::accept_invite(tx, who, now, code_hash, name, email, password_hash),
        Command::Connect {
            code_hash,
            name,
            avatar,
            avatar_image,
            token_hash,
        } => access::connect(
            tx,
            who,
            now,
            code_hash,
            name,
            avatar,
            avatar_image.as_deref(),
            token_hash,
        ),
        Command::CreatePairingCode { code_hash } => {
            access::create_code(who, now, CodeKind::Pair, code_hash)
        }
        Command::PairDevice {
            code_hash,
            name,
            platform,
            token_hash,
        } => devices::pair(tx, who, now, code_hash, name, *platform, token_hash),
        Command::LoginDevice {
            member_id,
            name,
            platform,
            token_hash,
        } => devices::login(tx, who, now, member_id, name, *platform, token_hash),
        Command::CreateWorkspace { name, slug } => {
            workspaces::create_workspace(tx, who, now, name, slug)
        }
        Command::UpdateWorkspace {
            name,
            slug,
            avatar_image,
        } => workspaces::update_workspace(
            tx,
            who,
            now,
            name.as_deref(),
            slug.as_deref(),
            avatar_image.as_deref(),
        ),
        Command::SetWorkspaceRole { member, role } => {
            workspaces::set_role(tx, who, now, member, *role)
        }
        Command::RemoveMember { member } => workspaces::remove_member(tx, who, now, member),
        Command::DeleteWorkspace => workspaces::delete_workspace(tx, who, now),
        Command::RestoreWorkspace { slug } => workspaces::restore_workspace(tx, who, now, slug),
        Command::TransferProject { project, to } => {
            transfer::transfer_project(tx, who, now, project, to)
        }
        Command::JoinWorkspace { kind, code_hash } => {
            access::join_workspace(tx, who, now, *kind, code_hash)
        }
        Command::EndAccount { id } => access::end_account(tx, who, now, id),
        Command::CreateRequest {
            issue_key,
            to,
            title,
            app,
            blocks,
        } => requests::create_request(tx, who, now, issue_key, to, title, app.as_ref(), blocks),
        Command::AnswerRequest { id, answer } => requests::answer_request(tx, who, now, id, answer),
        Command::HoldAnswer { id, answer } => queue::hold_answer(tx, who, now, id, answer),
        Command::ApplyDueActions => queue::apply_due(tx, who, now),
        Command::ReopenRequest { id } => restore::reopen_request(tx, who, now, id),
        Command::ResolveRequest { id, resolution } => {
            requests::resolve_request(tx, who, now, id, resolution)
        }
        Command::PauseIssue { key } => requests::set_paused(tx, who, now, key, true),
        Command::ResumeIssue { key } => requests::set_paused(tx, who, now, key, false),
        Command::CreateProject { key, name } => tracker::create_project(tx, who, now, key, name),
        Command::UpdateProject { id, name, icon } => {
            tracker::update_project(tx, who, now, id, name.as_deref(), icon.as_deref())
        }
        Command::DeleteProject { id } => tracker::delete_project(tx, who, now, id),
        Command::RestoreProject { id } => restore::restore_project(tx, who, now, id),
        Command::InviteProjectAgent { project_id, member } => {
            personal::invite_agent(tx, who, now, project_id, member)
        }
        Command::RemoveProjectAgent { project_id, member } => {
            personal::remove_agent(tx, who, now, project_id, member)
        }
        Command::SetProjectAgentAccess {
            project_id,
            access,
            agents,
        } => personal::set_access(tx, who, now, project_id, *access, agents),
        Command::CreateEpic {
            project_id,
            name,
            description,
        } => tracker::create_epic(tx, who, now, project_id, name, description.as_deref()),
        Command::UpdateEpic {
            id,
            name,
            description,
            archived,
        } => tracker::update_epic(
            tx,
            who,
            now,
            id,
            name.as_deref(),
            description.as_deref(),
            *archived,
        ),
        Command::DeleteEpic { id } => tracker::delete_epic(tx, who, now, id),
        Command::RestoreEpic { id } => restore::restore_epic(tx, who, now, id),
        Command::CreateView { .. }
        | Command::UpdateView { .. }
        | Command::DeleteView { .. }
        | Command::RestoreView { .. } => views::decide(tx, who, command, now),
        Command::CreateRecurrence(draft) => recurrences::create_recurrence(tx, who, now, draft),
        Command::UpdateRecurrence { id, patch } => {
            recurrences::update_recurrence(tx, who, now, id, patch)
        }
        Command::DeleteRecurrence { id } => recurrences::delete_recurrence(tx, who, now, id),
        Command::RestoreRecurrence { id } => recurrences::restore_recurrence(tx, who, now, id),
        Command::CreateCopy { recurrence_id } => {
            recurrences::create_copy(tx, who, now, recurrence_id)
        }
        Command::CreateLabel { name } => tracker::create_label(tx, who, now, name),
        Command::CreateIssue(draft) => tracker::create_issue(tx, who, now, draft),
        Command::UpdateIssue { key, patch } => tracker::update_issue(tx, who, now, key, patch),
        Command::MoveIssue {
            key,
            status,
            before,
            after,
            note,
        } => tracker::move_issue(
            tx,
            who,
            now,
            key,
            *status,
            before.as_deref(),
            after.as_deref(),
            note.as_deref(),
        ),
        Command::MoveToProject { key, project } => {
            relocate::move_to_project(tx, who, now, key, project)
        }
        Command::SettleText => settle::settle_text(tx, who, now),
        Command::DeleteIssue { key } => tracker::delete_issue(tx, who, now, key),
        Command::RestoreIssue { key } => restore::restore_issue(tx, who, now, key),
        Command::ClaimIssue {
            key,
            session,
            label,
            url,
            ttl_secs,
        } => claims::claim_issue(
            tx,
            who,
            now,
            key,
            session,
            label.as_deref(),
            url.as_deref(),
            *ttl_secs,
        ),
        Command::ReleaseIssue { key } => claims::release_issue(tx, who, now, key),
        Command::CreateComment {
            issue_key,
            body,
            attachments,
            reply_to,
            idempotency_key,
        } => tracker::create_comment(
            tx,
            who,
            now,
            issue_key,
            body,
            attachments,
            reply_to.as_deref(),
            idempotency_key.as_deref(),
        ),
        Command::AddAttachment {
            issue_key,
            comment_id,
            name,
            size,
            content_type,
            sha256,
        } => issue_files::add(
            tx,
            who,
            now,
            issue_files::NewAttachment {
                issue_key,
                comment_id: comment_id.as_deref(),
                name,
                size: *size,
                content_type,
                sha256,
            },
        ),
        Command::RemoveAttachment { id } => issue_files::remove(tx, who, now, id),
        Command::RestoreAttachment { id } => issue_files::restore(tx, who, now, id),
        Command::MarkInbox { marks } => inbox::mark(tx, who, now, marks),
        Command::UpdateNotifications { patch } => notifications::update(tx, who, now, patch),
    }
}

fn decide_join_human(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: &str,
    email: &str,
    role: Option<&str>,
    password_hash: &str,
) -> Result<Decision> {
    who.require_human()?;
    let workspace = who.place()?.id.clone();
    let (mut decision, member) = human_account(tx, who, now, name, email, role, password_hash)?;
    let came_in = workspaces::member_added(tx, who, now, &workspace, &member.id, Kind::Human)?;
    decision.events.push(came_in);
    Ok(decision)
}

/// A new human account, in no workspace yet. The caller has decided that `who`
/// may do this, and brings them in to one.
fn human_account(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: &str,
    email: &str,
    role: Option<&str>,
    password_hash: &str,
) -> Result<(Decision, MemberJoined)> {
    let name = required(name, "name")?;
    let email = valid_email(email)?;
    if password_hash.is_empty() {
        return Err(Error::Invalid("password hash is required".into()));
    }
    if tx.member_by_email(&email)?.is_some() {
        return Err(Error::Conflict(
            "a member with this email already exists".into(),
        ));
    }
    let member = MemberJoined {
        id: new_member_id(),
        kind: Kind::Human,
        short: short_name(&name),
        avatar: initials(&name),
        avatar_image: None,
        name,
        email: Some(email),
        role: role
            .map(str::trim)
            .filter(|r| !r.is_empty())
            .map(str::to_string),
        connected_by: None,
    };
    let decision = Decision {
        repeat: None,
        events: vec![who.event(now, events::MEMBER_JOINED, &member)?],
        effects: vec![Effect::Credential {
            member_id: member.id.clone(),
            password_hash: password_hash.to_string(),
        }],
    };
    Ok((decision, member))
}

fn decide_join_agent(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: &str,
    avatar: &str,
    avatar_image: Option<&str>,
) -> Result<Decision> {
    who.require_human()?;
    let workspace = who.place()?.id.clone();
    // No code, so nobody to name.
    join_agent(tx, who, now, &workspace, name, avatar, avatar_image, None)
        .map(|(decision, _)| decision)
}

/// A new agent joins a workspace; also returns its id. The caller has decided
/// that `who` may do this.
#[allow(clippy::too_many_arguments)]
fn join_agent(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    workspace: &str,
    name: &str,
    avatar: &str,
    avatar_image: Option<&str>,
    connected_by: Option<MemberId>,
) -> Result<(Decision, MemberId)> {
    let name = required(name, "name")?;
    let id = new_member_id();
    let payload = MemberJoined {
        id: id.clone(),
        kind: Kind::Agent,
        short: short_name(&name),
        avatar: glyph(avatar)?,
        avatar_image: image(avatar_image)?,
        name,
        email: None,
        role: None,
        connected_by,
    };
    let decision = Decision {
        events: vec![
            who.event(now, events::MEMBER_JOINED, &payload)?,
            workspaces::member_added(tx, who, now, workspace, &id, Kind::Agent)?,
        ],
        ..Decision::default()
    };
    Ok((decision, id))
}

/// The image an agent joins with: none when it is absent or empty.
fn image(avatar_image: Option<&str>) -> Result<Option<String>> {
    avatar_image
        .filter(|uri| !uri.trim().is_empty())
        .map(avatar_image::validate)
        .transpose()
}

/// An avatar glyph the prototype knows.
fn glyph(avatar: &str) -> Result<String> {
    let avatar = avatar.trim();
    if GLYPHS.contains(&avatar) {
        Ok(avatar.to_string())
    } else {
        Err(Error::Unprocessable(format!(
            "avatar must be one of: {}",
            GLYPHS.join(", ")
        )))
    }
}

#[allow(clippy::too_many_arguments)]
fn decide_update_member(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    name: Option<&str>,
    short: Option<&str>,
    avatar: Option<&str>,
    avatar_image: Option<&str>,
) -> Result<Decision> {
    let target: Member = tx
        .member(id)?
        .ok_or_else(|| Error::NotFound(refusal::no_member(id)))?;
    if who.kind.is_some() && who.id != target.id {
        return Err(Error::Forbidden(
            "members edit only their own profile".into(),
        ));
    }
    let mut payload = MemberUpdated {
        id: target.id.clone(),
        name: None,
        short: None,
        avatar: None,
        avatar_image: None,
        connected_by: None,
    };
    let mut new_short = short.map(|s| required(s, "short")).transpose()?;
    if let Some(name) = name {
        let name = required(name, "name")?;
        // A short name the member never customised follows the name.
        if new_short.is_none() && target.short == short_name(&target.name) {
            new_short = Some(short_name(&name));
        }
        payload.name = changed(&target.name, name);
    }
    if let Some(short) = new_short {
        payload.short = changed(&target.short, short);
    }
    if let Some(avatar) = avatar {
        let avatar = match target.kind {
            Kind::Agent => glyph(avatar)?,
            Kind::Human => required(avatar, "avatar")?,
        };
        payload.avatar = changed(&target.avatar, avatar);
    }
    if let Some(uri) = avatar_image {
        // An empty value clears the image.
        let uri = image(Some(uri))?.unwrap_or_default();
        if target.avatar_image.as_deref().unwrap_or_default() != uri {
            payload.avatar_image = Some(ImageChange { to: uri });
        }
    }
    if payload.name.is_none()
        && payload.short.is_none()
        && payload.avatar.is_none()
        && payload.avatar_image.is_none()
    {
        return Ok(Decision::default());
    }
    Ok(Decision {
        events: vec![who.event(now, events::MEMBER_UPDATED, &payload)?],
        ..Decision::default()
    })
}

fn changed(from: &str, to: String) -> Option<Change> {
    (from != to).then(|| Change {
        from: from.to_string(),
        to,
    })
}

fn required(value: &str, field: &str) -> Result<String> {
    let value = value.trim();
    if value.is_empty() {
        return Err(Error::Invalid(format!("{field} is required")));
    }
    Ok(value.to_string())
}

fn valid_email(email: &str) -> Result<String> {
    let email = email.trim().to_lowercase();
    let well_formed = match email.split_once('@') {
        Some((local, domain)) => {
            !local.is_empty()
                && domain.contains('.')
                && !domain.starts_with('.')
                && !domain.ends_with('.')
                && !domain.contains('@')
                && !email.chars().any(char::is_whitespace)
        }
        None => false,
    };
    if well_formed {
        Ok(email)
    } else {
        Err(Error::Invalid("email is not valid".into()))
    }
}

fn short_name(name: &str) -> String {
    name.split_whitespace().next().unwrap_or(name).to_string()
}

fn initials(name: &str) -> String {
    let words: Vec<Vec<char>> = name
        .split_whitespace()
        .filter(|w| w.starts_with(char::is_alphabetic))
        .map(|w| w.chars().filter(|c| c.is_alphabetic()).collect::<Vec<_>>())
        .collect();
    let letters: Vec<char> = match words.as_slice() {
        [] => vec![],
        [only] => only.iter().take(2).copied().collect(),
        [first, .., last] => vec![first[0], last[0]],
    };
    letters.into_iter().flat_map(char::to_uppercase).collect()
}

fn new_member_id() -> MemberId {
    format!("m_{}", crate::auth::random_hex(6))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn initials_are_letters_only() {
        assert_eq!(initials("Tenex PM (test)"), "TP");
        assert_eq!(initials("(test)"), "");
        assert_eq!(initials("ana maria de la Cruz"), "AC");
        assert_eq!(initials("Ana"), "AN");
        assert_eq!(initials("(1) 42"), "");
    }
    use crate::avatar_image::fixtures::{PNG_URI, WEBP_URI};
    use crate::events::{MEMBER_JOINED, MEMBER_UPDATED};
    use crate::model::{Event, Kind};
    use crate::store::SqliteStore;

    fn store() -> SqliteStore {
        SqliteStore::open_in_memory().unwrap()
    }

    fn join_human(store: &SqliteStore, name: &str, email: &str) -> String {
        let events = apply(
            store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: Some("Admin".into()),
                password_hash: "hash".into(),
            },
        )
        .unwrap();
        events[0].payload["id"].as_str().unwrap().to_string()
    }

    fn join_agent(store: &SqliteStore, name: &str) -> String {
        let events = apply(
            store,
            &Actor::System,
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        events[0].payload["id"].as_str().unwrap().to_string()
    }

    #[test]
    fn joining_a_human_appends_the_member_and_their_personal_project() {
        let store = store();
        let id = join_human(&store, "Unai Esteibar", "Unai@Example.com");

        let log = store.events_after(0, 100).unwrap();
        let written: Vec<_> = log
            .iter()
            .map(|e| (e.kind.as_str(), e.actor.as_str()))
            .collect();
        assert_eq!(
            written,
            [
                (events::WORKSPACE_CREATED, "system"),
                (MEMBER_JOINED, "system"),
                (events::WORKSPACE_MEMBER_ADDED, "system"),
                (events::PROJECT_CREATED, id.as_str())
            ]
        );

        let member = store.member(&id).unwrap().unwrap();
        assert_eq!(member.kind, Kind::Human);
        assert_eq!(member.short, "Unai");
        assert_eq!(member.avatar, "UE");
        assert_eq!(member.email.as_deref(), Some("unai@example.com"));
        assert_eq!(member.created_at, log[1].at);
        assert!(store.login_candidate("unai@example.com").unwrap().is_some());
    }

    #[test]
    fn the_password_hash_never_enters_the_log() {
        const SECRET: &str = "argon2-secret-7f3a9c";
        let store = store();
        apply(
            &store,
            &Actor::System,
            Command::JoinHuman {
                name: "Unai".into(),
                email: "u@example.com".into(),
                role: None,
                password_hash: SECRET.into(),
            },
        )
        .unwrap();
        let log = serde_json::to_string(&store.events_after(0, 10).unwrap()).unwrap();
        assert!(!log.contains(SECRET));
    }

    #[test]
    fn rejected_commands_report_a_code_and_write_nothing() {
        let store = store();
        let human = join_human(&store, "Unai", "u@example.com");
        let agent = join_agent(&store, "Tenex");
        let join = |name: &str, email: &str| Command::JoinHuman {
            name: name.into(),
            email: email.into(),
            role: None,
            password_hash: "h".into(),
        };
        let cases = [
            (Actor::System, join("  ", "a@b.co"), "invalid"),
            (Actor::System, join("A", "not-an-email"), "invalid"),
            (Actor::System, join("A", "U@example.com"), "conflict"),
            (
                Actor::Member(agent.clone()),
                join("A", "a@b.co"),
                "human_only",
            ),
            (
                Actor::Member("ghost".into()),
                join("A", "a@b.co"),
                "unauthenticated",
            ),
            (
                Actor::Member(human.clone()),
                Command::UpdateMember {
                    id: agent.clone(),
                    name: Some("X".into()),
                    short: None,
                    avatar: None,
                    avatar_image: None,
                },
                "forbidden",
            ),
            (
                Actor::Member(human.clone()),
                Command::UpdateMember {
                    id: human.clone(),
                    name: Some(" ".into()),
                    short: None,
                    avatar: None,
                    avatar_image: None,
                },
                "invalid",
            ),
            (
                Actor::System,
                Command::UpdateMember {
                    id: "ghost".into(),
                    name: Some("X".into()),
                    short: None,
                    avatar: None,
                    avatar_image: None,
                },
                "not_found",
            ),
        ];
        for (actor, command, code) in cases {
            let before = (
                store.events_after(0, 100).unwrap(),
                store.members().unwrap(),
            );
            let err = apply(&store, &actor, command.clone()).unwrap_err();
            assert_eq!(err.code(), code, "{command:?}");
            assert_eq!(
                before,
                (
                    store.events_after(0, 100).unwrap(),
                    store.members().unwrap()
                )
            );
        }
    }

    #[test]
    fn a_member_updates_its_own_profile_and_the_event_records_from_and_to() {
        let store = store();
        let agent = join_agent(&store, "Tenex");
        let events = apply(
            &store,
            &Actor::Member(agent.clone()),
            Command::UpdateMember {
                id: agent.clone(),
                name: Some("Forge".into()),
                short: None,
                avatar: Some("stack".into()),
                avatar_image: None,
            },
        )
        .unwrap();

        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, MEMBER_UPDATED);
        assert_eq!(events[0].actor, agent);
        assert_eq!(events[0].payload["name"]["from"], "Tenex");
        let member = store.member(&agent).unwrap().unwrap();
        assert_eq!(
            (member.name.as_str(), member.avatar.as_str()),
            ("Forge", "stack")
        );
    }

    fn set_image(store: &SqliteStore, id: &str, image: Option<&str>) -> Result<Vec<Event>> {
        apply(
            store,
            &Actor::Member(id.into()),
            Command::UpdateMember {
                id: id.into(),
                name: None,
                short: None,
                avatar: None,
                avatar_image: image.map(str::to_string),
            },
        )
    }

    #[test]
    fn an_agent_sets_and_clears_its_image_and_replay_keeps_it_exact() {
        let store = store();
        let agent = join_agent(&store, "Tenex");

        let set = set_image(&store, &agent, Some(PNG_URI)).unwrap();
        assert_eq!(set[0].kind, MEMBER_UPDATED);
        assert_eq!(set[0].payload["avatar_image"]["to"], PNG_URI);
        let with_png = store.member(&agent).unwrap().unwrap();
        assert_eq!(with_png.avatar_image.as_deref(), Some(PNG_URI));

        set_image(&store, &agent, Some(WEBP_URI)).unwrap();
        let with_webp = store.member(&agent).unwrap().unwrap();
        store.rebuild_projections().unwrap();
        assert_eq!(store.member(&agent).unwrap().unwrap(), with_webp);
        assert_eq!(with_webp.avatar_image.as_deref(), Some(WEBP_URI));

        let cleared = set_image(&store, &agent, Some("")).unwrap();
        assert_eq!(
            cleared[0].payload["avatar_image"],
            serde_json::json!({"to": ""})
        );
        assert_eq!(store.member(&agent).unwrap().unwrap().avatar_image, None);
        store.rebuild_projections().unwrap();
        assert_eq!(store.member(&agent).unwrap().unwrap().avatar_image, None);
    }

    #[test]
    fn every_image_change_is_an_event_even_when_the_last_was_moments_ago() {
        let store = store();
        let agent = join_agent(&store, "Tenex");
        let before = store.events_after(0, 100).unwrap().len();
        set_image(&store, &agent, Some(PNG_URI)).unwrap();
        set_image(&store, &agent, Some(WEBP_URI)).unwrap();
        set_image(&store, &agent, Some(PNG_URI)).unwrap();
        assert_eq!(store.events_after(0, 100).unwrap().len(), before + 3);
        // The same image again is no change.
        assert!(set_image(&store, &agent, Some(PNG_URI)).unwrap().is_empty());
    }

    #[test]
    fn a_bad_image_changes_nothing() {
        let store = store();
        let agent = join_agent(&store, "Tenex");
        set_image(&store, &agent, Some(PNG_URI)).unwrap();
        let error = set_image(&store, &agent, Some("data:image/gif;base64,R0lGODlh")).unwrap_err();
        assert_eq!(error.code(), "unprocessable");
        assert_eq!(
            store
                .member(&agent)
                .unwrap()
                .unwrap()
                .avatar_image
                .as_deref(),
            Some(PNG_URI)
        );
    }

    #[test]
    fn an_image_change_keeps_no_previous_image_and_an_old_one_that_did_still_replays() {
        let store = store();
        let agent = join_agent(&store, "Tenex");
        set_image(&store, &agent, Some(PNG_URI)).unwrap();
        let replaced = set_image(&store, &agent, Some(WEBP_URI)).unwrap();
        assert_eq!(
            replaced[0].payload["avatar_image"],
            serde_json::json!({"to": WEBP_URI})
        );

        // An event written before this carried `from` too.
        let other = join_agent(&store, "Lark");
        store
            .transact(&mut |tx| {
                let event = tx.append(NewEvent {
                    workspace_id: None,
                    at: 2,
                    actor: other.clone(),
                    kind: MEMBER_UPDATED.into(),
                    issue: None,
                    payload: serde_json::json!({
                        "id": other, "avatar_image": {"from": "", "to": PNG_URI}
                    }),
                })?;
                tx.project(&event)?;
                Ok(vec![event])
            })
            .unwrap();
        let live = (
            store.member(&agent).unwrap().unwrap(),
            store.member(&other).unwrap().unwrap(),
        );
        assert_eq!(live.0.avatar_image.as_deref(), Some(WEBP_URI));
        assert_eq!(live.1.avatar_image.as_deref(), Some(PNG_URI));
        store.rebuild_projections().unwrap();
        assert_eq!(
            (
                store.member(&agent).unwrap().unwrap(),
                store.member(&other).unwrap().unwrap()
            ),
            live
        );
    }

    #[test]
    fn a_human_sets_and_clears_their_picture_and_replay_agrees() {
        let store = store();
        let human = join_human(&store, "Unai", "u@example.com");
        set_image(&store, &human, Some(PNG_URI)).unwrap();
        let set = store.member(&human).unwrap().unwrap();
        assert_eq!(set.avatar_image.as_deref(), Some(PNG_URI));
        assert_eq!(set.avatar, "UN", "initials stay as the fallback");
        store.rebuild_projections().unwrap();
        assert_eq!(store.member(&human).unwrap().unwrap(), set);

        set_image(&store, &human, Some("")).unwrap();
        assert_eq!(store.member(&human).unwrap().unwrap().avatar_image, None);
    }

    #[test]
    fn a_member_joined_event_from_before_images_replays_without_one() {
        let store = store();
        let old = serde_json::json!({
            "id": "m_old", "kind": "agent", "name": "Old", "short": "Old",
            "avatar": "star", "email": null, "role": null
        });
        store
            .transact(&mut |tx| {
                let event = tx.append(NewEvent {
                    workspace_id: None,
                    at: 1,
                    actor: "system".into(),
                    kind: MEMBER_JOINED.into(),
                    issue: None,
                    payload: old.clone(),
                })?;
                tx.project(&event)?;
                Ok(vec![event])
            })
            .unwrap();
        store.rebuild_projections().unwrap();
        let member = store.member("m_old").unwrap().unwrap();
        assert_eq!(
            (member.avatar.as_str(), member.avatar_image),
            ("star", None)
        );
    }

    #[test]
    fn an_update_that_changes_nothing_writes_no_event() {
        let store = store();
        let human = join_human(&store, "Unai", "u@example.com");
        let head = store.head_seq().unwrap();
        let events = apply(
            &store,
            &Actor::Member(human.clone()),
            Command::UpdateMember {
                id: human,
                name: Some("Unai".into()),
                short: None,
                avatar: None,
                avatar_image: None,
            },
        )
        .unwrap();
        assert!(events.is_empty());
        assert_eq!(store.head_seq().unwrap(), head);
    }

    #[test]
    fn rebuilding_projections_restores_the_live_state() {
        let store = store();
        let human = join_human(&store, "Unai Esteibar", "u@example.com");
        join_agent(&store, "Tenex");
        apply(
            &store,
            &Actor::Member(human.clone()),
            Command::UpdateMember {
                id: human,
                name: Some("Unai E".into()),
                short: None,
                avatar: None,
                avatar_image: None,
            },
        )
        .unwrap();
        let live = store.members().unwrap();

        store.rebuild_projections().unwrap();

        assert_eq!(store.members().unwrap(), live);
        assert!(store.login_candidate("u@example.com").unwrap().is_some());
    }

    #[test]
    fn the_database_refuses_to_change_or_delete_events() {
        let store = store();
        join_agent(&store, "Tenex");
        let log = store.events_after(0, 10).unwrap();
        for sql in ["UPDATE events SET kind = 'x'", "DELETE FROM events"] {
            assert!(store.raw_exec_for_tests(sql).is_err(), "{sql}");
        }
        assert_eq!(store.events_after(0, 10).unwrap(), log);
    }
}
