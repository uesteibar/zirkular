//! The projection updater: the only code that writes projection tables.

use rusqlite::{params, Connection, OptionalExtension};

use super::links;
use crate::error::{Error, Result};
use crate::events::{
    self, Change, CommentCreated, EpicCreated, EpicDeleted, EpicUpdated, ImageChange, InboxMarked,
    IssueClaimed, IssueCreated, IssueMoved, IssueRanked, IssueSlice, IssueUpdated, LabelCreated,
    MemberJoined, MemberRevoked, MemberUpdated, ProjectAgent, ProjectAgentAccess, ProjectCreated,
    ProjectDeleted, ProjectRestored, ProjectTransferred, ProjectUpdated, RecurrenceCreated,
    RecurrenceUpdated, RequestAnswered, RequestCreated, RequestReopened, RequestResolved,
    ResolveOutcome, TextSettled, ViewUpdated, WorkspaceCreated, WorkspaceMemberAdded,
    WorkspaceMemberRemoved, WorkspaceRoleChanged, WorkspaceSeat, WorkspaceStanding,
    WorkspaceUpdated,
};
use crate::model::{
    AgentAccess, Answer, AnswerDraft, AnswerVia, Complexity, Epic, Event, IssueFile, IssueId,
    Recurrence, RequestState, Withdrawal,
};
use crate::views::View;

/// Projection tables, children before parents, so they can be cleared in order.
pub const PROJECTION_TABLES: &[&str] = &[
    "inbox_marks",
    "notification_settings",
    "issue_links",
    "issue_mentions",
    "involvement",
    "requests",
    "issue_attachments",
    "comments",
    "issue_labels",
    "issue_pull_requests",
    "issues",
    "recurrences",
    "deleted_recurrences",
    "labels",
    "epics",
    "views",
    "project_agents",
    "deleted_projects",
    "project_people",
    "projects",
    "memberships",
    "workspaces",
    "members",
];

pub fn project(conn: &Connection, event: &Event) -> Result<()> {
    if links::project(conn, event)? {
        return Ok(());
    }
    links::index_text(conn, event)?;
    match event.kind.as_str() {
        events::MEMBER_JOINED => {
            let p: MemberJoined = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT INTO members (id, kind, name, short, avatar, email, role, created_at, avatar_image, connected_by)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
                params![
                    p.id,
                    p.kind.as_str(),
                    p.name,
                    p.short,
                    p.avatar,
                    p.email,
                    p.role,
                    event.at,
                    p.avatar_image,
                    p.connected_by
                ],
            )?;
        }
        events::MEMBER_UPDATED => {
            let p: MemberUpdated = serde_json::from_value(event.payload.clone())?;
            for (column, change) in [
                ("name", &p.name),
                ("short", &p.short),
                ("avatar", &p.avatar),
                ("connected_by", &p.connected_by),
            ] {
                if let Some(Change { to, .. }) = change {
                    // `column` comes from the fixed list above, never from input.
                    conn.execute(
                        &format!("UPDATE members SET {column} = ?1 WHERE id = ?2"),
                        params![to, p.id],
                    )?;
                }
            }
            if let Some(ImageChange { to }) = &p.avatar_image {
                // Clearing the image is an empty `to`; the column then holds NULL.
                conn.execute(
                    "UPDATE members SET avatar_image = NULLIF(?1, '') WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
        }
        events::MEMBER_REVOKED => {
            let p: MemberRevoked = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE members SET revoked_at = ?1 WHERE id = ?2",
                params![event.at, p.id],
            )?;
        }
        events::WORKSPACE_CREATED => {
            let p: WorkspaceCreated = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT INTO workspaces (id, name, slug, created_at) VALUES (?1, ?2, ?3, ?4)",
                params![p.id, p.name, p.slug, event.at],
            )?;
        }
        events::WORKSPACE_UPDATED => {
            let p: WorkspaceUpdated = serde_json::from_value(event.payload.clone())?;
            for (column, change) in [("name", &p.name), ("slug", &p.slug)] {
                if let Some(Change { to, .. }) = change {
                    // `column` comes from the fixed list above, never from input.
                    conn.execute(
                        &format!("UPDATE workspaces SET {column} = ?1 WHERE id = ?2"),
                        params![to, p.id],
                    )?;
                }
            }
            if let Some(ImageChange { to }) = &p.avatar_image {
                conn.execute(
                    "UPDATE workspaces SET avatar_image = NULLIF(?1, '') WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
        }
        events::WORKSPACE_MEMBER_ADDED => {
            let p: WorkspaceMemberAdded = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT INTO memberships (workspace_id, member_id, role, joined_at)
                 VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT (workspace_id, member_id) DO UPDATE
                   SET role = excluded.role, joined_at = excluded.joined_at, ended_at = NULL",
                params![p.id, p.member, p.role.as_str(), event.at],
            )?;
        }
        events::WORKSPACE_ROLE_CHANGED => {
            let p: WorkspaceRoleChanged = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE memberships SET role = ?1 WHERE workspace_id = ?2 AND member_id = ?3",
                params![p.to.as_str(), p.id, p.member],
            )?;
        }
        events::WORKSPACE_MEMBER_REMOVED => {
            let p: WorkspaceMemberRemoved = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE memberships SET ended_at = ?1 WHERE workspace_id = ?2 AND member_id = ?3",
                params![event.at, p.id, p.member],
            )?;
        }
        events::WORKSPACE_DELETED => {
            let p: WorkspaceStanding = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE workspaces SET deleted_at = ?1 WHERE id = ?2",
                params![event.at, p.id],
            )?;
            conn.execute(
                "UPDATE memberships SET ended_at = ?1 WHERE workspace_id = ?2 AND ended_at IS NULL",
                params![event.at, p.id],
            )?;
        }
        events::WORKSPACE_RESTORED => {
            let p: WorkspaceStanding = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE workspaces SET deleted_at = NULL WHERE id = ?1",
                [&p.id],
            )?;
            for WorkspaceSeat { member, role } in &p.members {
                conn.execute(
                    "UPDATE memberships SET ended_at = NULL, role = ?1
                     WHERE workspace_id = ?2 AND member_id = ?3",
                    params![role.as_str(), p.id, member],
                )?;
            }
        }
        events::PROJECT_CREATED => {
            let p: ProjectCreated = serde_json::from_value(event.payload.clone())?;
            // A personal project starts closed to agents, a shared one open to all.
            conn.execute(
                "INSERT INTO projects
                   (id, key, name, created_at, owner_id, agents_restricted, workspace_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?5 IS NOT NULL, ?6)",
                params![
                    p.id,
                    p.key,
                    p.name,
                    event.at,
                    p.owner_id,
                    event.workspace_id
                ],
            )?;
        }
        events::PROJECT_AGENT_ACCESS => {
            let p: ProjectAgentAccess = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE projects SET agents_restricted = ?1 WHERE id = ?2",
                params![p.access == AgentAccess::Selected, p.id],
            )?;
            set_agents(conn, &p.id, &p.agents)?;
        }
        events::PROJECT_TRANSFERRED => {
            let p: ProjectTransferred = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE projects SET workspace_id = ?1 WHERE id = ?2",
                params![p.to, p.id],
            )?;
            conn.execute(
                "INSERT OR REPLACE INTO project_people (project_id, member_id, at)
                 SELECT ?1, m.id, ?2 FROM members m
                 WHERE (m.id IN (SELECT member_id FROM memberships WHERE workspace_id = ?3)
                        OR m.id IN (SELECT member_id FROM project_people WHERE project_id = ?1))
                   AND EXISTS (SELECT 1 FROM events e
                               WHERE e.scope = ?1 AND e.seq <= ?4
                                 AND (e.actor = m.id OR instr(e.payload, m.id) > 0))",
                params![p.id, event.at, p.from, event.seq],
            )?;
        }
        events::PROJECT_AGENT_INVITED => {
            let p: ProjectAgent = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT OR IGNORE INTO project_agents (project_id, member_id, position)
                 VALUES (?1, ?2, ?3)",
                params![p.id, p.member, event.seq],
            )?;
        }
        events::PROJECT_AGENT_REMOVED => {
            let p: ProjectAgent = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "DELETE FROM project_agents WHERE project_id = ?1 AND member_id = ?2",
                params![p.id, p.member],
            )?;
        }
        events::PROJECT_UPDATED => {
            let p: ProjectUpdated = serde_json::from_value(event.payload.clone())?;
            if let Some(Change { to, .. }) = p.name {
                conn.execute(
                    "UPDATE projects SET name = ?1 WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
            if let Some(Change { to, .. }) = p.icon {
                conn.execute(
                    "UPDATE projects SET icon = ?1 WHERE id = ?2",
                    params![Some(to).filter(|icon| !icon.is_empty()), p.id],
                )?;
            }
            if let Some(Change { to, .. }) = p.key {
                conn.execute(
                    "UPDATE projects SET key = ?1 WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
        }
        // Like `issue.deleted`, for everything under the project. `involvement`
        // stays, for the same reason.
        events::PROJECT_DELETED => {
            let p: ProjectDeleted = serde_json::from_value(event.payload.clone())?;
            links::forget_project(conn, &p.id)?;
            for table in [
                "requests",
                "issue_attachments",
                "comments",
                "issue_labels",
                "issue_pull_requests",
            ] {
                conn.execute(
                    &format!(
                        "DELETE FROM {table} WHERE issue_id IN
                           (SELECT id FROM issues WHERE project_id = ?1)"
                    ),
                    params![p.id],
                )?;
            }
            conn.execute("DELETE FROM issues WHERE project_id = ?1", params![p.id])?;
            conn.execute("DELETE FROM epics WHERE project_id = ?1", params![p.id])?;
            conn.execute("DELETE FROM views WHERE project_id = ?1", params![p.id])?;
            // Who could see it stays, for its events: `project_agents` keeps its rows.
            conn.execute(
                "INSERT OR REPLACE INTO deleted_projects
                   (id, owner_id, agents_restricted, workspace_id)
                 SELECT id, owner_id, agents_restricted, workspace_id FROM projects WHERE id = ?1",
                params![p.id],
            )?;
            conn.execute("DELETE FROM projects WHERE id = ?1", params![p.id])?;
        }
        events::PROJECT_RESTORED => {
            let p: ProjectRestored = serde_json::from_value(event.payload.clone())?;
            let project = &p.contents.project;
            conn.execute(
                "INSERT INTO projects
                   (id, key, name, next_number, created_at, owner_id, agents_restricted, icon, workspace_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8,
                         (SELECT workspace_id FROM deleted_projects WHERE id = ?1))",
                params![
                    project.id,
                    project.key,
                    project.name,
                    project.next_number,
                    project.created_at,
                    project.owner_id,
                    project.agent_access == AgentAccess::Selected,
                    project.icon
                ],
            )?;
            conn.execute(
                "DELETE FROM deleted_projects WHERE id = ?1",
                params![project.id],
            )?;
            set_agents(conn, &project.id, &project.agents)?;
            for epic in &p.contents.epics {
                insert_epic(conn, epic)?;
            }
            for view in &p.contents.views {
                insert_view(conn, view)?;
            }
            for slice in &p.contents.issues {
                restore_issue(conn, slice, event.seq)?;
            }
            // Its recurrences stayed, out of sight; the periods while it was
            // deleted are skipped.
            conn.execute(
                "UPDATE recurrences SET counts_from = MAX(counts_from, ?1) WHERE project_id = ?2",
                params![event.at, project.id],
            )?;
        }
        events::EPIC_RESTORED => {
            let epic: Epic = serde_json::from_value(event.payload.clone())?;
            insert_epic(conn, &epic)?;
        }
        events::ISSUE_RESTORED => {
            let slice: IssueSlice = serde_json::from_value(event.payload.clone())?;
            restore_issue(conn, &slice, event.seq)?;
        }
        events::ISSUE_MOVED => {
            let moved: IssueMoved = serde_json::from_value(event.payload.clone())?;
            arrive(conn, &moved, event.seq)?;
        }
        events::REQUEST_REOPENED => {
            let p: RequestReopened = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE requests SET state = ?1, answer = NULL WHERE id = ?2",
                params![RequestState::Pending.as_str(), p.id],
            )?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, issue_id(event)?],
            )?;
        }
        events::EPIC_CREATED => {
            let p: EpicCreated = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT INTO epics (id, project_id, name, description, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5)",
                params![p.id, p.project_id, p.name, p.description, event.at],
            )?;
        }
        events::EPIC_UPDATED => {
            let p: EpicUpdated = serde_json::from_value(event.payload.clone())?;
            if let Some(Change { to, .. }) = p.name {
                conn.execute(
                    "UPDATE epics SET name = ?1 WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
            if let Some(Change { to, .. }) = p.description {
                conn.execute(
                    "UPDATE epics SET description = ?1 WHERE id = ?2",
                    params![to, p.id],
                )?;
            }
            if let Some(archived) = p.archived {
                conn.execute(
                    "UPDATE epics SET archived = ?1 WHERE id = ?2",
                    params![archived, p.id],
                )?;
            }
        }
        // The epic's issues were taken out of it by their own `issue.updated`.
        events::EPIC_DELETED => {
            let p: EpicDeleted = serde_json::from_value(event.payload.clone())?;
            conn.execute("DELETE FROM epics WHERE id = ?1", params![p.id])?;
        }
        events::VIEW_CREATED | events::VIEW_RESTORED => {
            insert_view(conn, &serde_json::from_value(event.payload.clone())?)?;
        }
        events::VIEW_UPDATED => update_view(conn, serde_json::from_value(event.payload.clone())?)?,
        events::VIEW_DELETED => {
            let view: View = serde_json::from_value(event.payload.clone())?;
            conn.execute("DELETE FROM views WHERE id = ?1", params![view.id])?;
        }
        events::RECURRENCE_CREATED => {
            let p: RecurrenceCreated = serde_json::from_value(event.payload.clone())?;
            // A recurrence made from an issue starts after that issue: its
            // first new period is the first one after now.
            let counts_from = if p.from_issue.is_some() {
                event.at + 1
            } else {
                event.at
            };
            insert_recurrence(conn, &p.recurrence, counts_from)?;
            if let Some(key) = &p.from_issue {
                conn.execute(
                    "UPDATE issues SET recurrence_id = ?1 WHERE id = ?2",
                    params![p.recurrence.id, IssueId::new(&p.recurrence.project_id, key)],
                )?;
            }
        }
        events::RECURRENCE_UPDATED => {
            let p: RecurrenceUpdated = serde_json::from_value(event.payload.clone())?;
            project_recurrence_updated(conn, event.at, &p)?;
        }
        events::RECURRENCE_DELETED => {
            let r: Recurrence = serde_json::from_value(event.payload.clone())?;
            // Where its count stood stays, for a restore.
            conn.execute(
                "INSERT OR REPLACE INTO deleted_recurrences (id, last_at)
                 SELECT id, last_at FROM recurrences WHERE id = ?1",
                params![r.id],
            )?;
            conn.execute("DELETE FROM recurrences WHERE id = ?1", params![r.id])?;
        }
        // Periods count from the restore: the ones while it was deleted are
        // skipped, and the ones copied before the delete stay taken.
        events::RECURRENCE_RESTORED => {
            let r: Recurrence = serde_json::from_value(event.payload.clone())?;
            insert_recurrence(conn, &r, event.at)?;
            conn.execute(
                "UPDATE recurrences SET last_at = (SELECT last_at FROM deleted_recurrences WHERE id = ?1)
                 WHERE id = ?1",
                params![r.id],
            )?;
            conn.execute(
                "DELETE FROM deleted_recurrences WHERE id = ?1",
                params![r.id],
            )?;
        }
        events::LABEL_CREATED => {
            let p: LabelCreated = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT INTO labels (name, created_at, workspace_id) VALUES (?1, ?2, ?3)",
                params![p.name, event.at, event.workspace_id],
            )?;
        }
        events::ISSUE_CREATED => {
            let p: IssueCreated = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            conn.execute(
                "INSERT INTO issues (key, project_id, number, epic_id, title, description,
                   status, assignee_id, due_date, due_time, due_tz, due_at, complexity, rank,
                   creator_id, created_at, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16,
                   ?16)",
                params![
                    id.key(),
                    p.project_id,
                    p.number,
                    p.epic_id,
                    p.title,
                    p.description,
                    p.status.as_str(),
                    p.assignee_id,
                    p.due_date,
                    p.due_time,
                    p.due_tz,
                    p.due_at,
                    p.complexity.map(Complexity::as_str),
                    p.rank,
                    event.actor,
                    event.at
                ],
            )?;
            conn.execute(
                "UPDATE projects SET next_number = MAX(next_number, ?1 + 1) WHERE id = ?2",
                params![p.number, p.project_id],
            )?;
            set_labels(conn, id, &p.labels)?;
            involve_permanently(conn, id, &event.actor, event.seq)?;
            if let Some(assignee) = &p.assignee_id {
                open_assignment(conn, id, assignee, event.seq)?;
            }
            if let Some(recurrence) = &p.recurrence_id {
                conn.execute(
                    "UPDATE issues SET recurrence_id = ?1, occurrence_at = ?2 WHERE id = ?3",
                    params![recurrence, p.occurrence_at, id],
                )?;
                // The period is taken for good, even if this copy is deleted later.
                conn.execute(
                    "UPDATE recurrences SET last_at = MAX(COALESCE(last_at, ?1), ?1) WHERE id = ?2",
                    params![p.occurrence_at, recurrence],
                )?;
            }
        }
        events::ISSUE_UPDATED => {
            let p: IssueUpdated = serde_json::from_value(event.payload.clone())?;
            project_issue_updated(conn, issue_id(event)?, event, &p)?;
        }
        // Reordering is not an edit, so `updated_at` stays as it is.
        events::ISSUE_RANKED => {
            let p: IssueRanked = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "UPDATE issues SET rank = ?1 WHERE id = ?2",
                params![p.rank, issue_id(event)?],
            )?;
        }
        events::ISSUE_PAUSED => {
            let id = issue_id(event)?;
            conn.execute(
                "UPDATE issues SET paused_by = ?1, paused_at = ?2, updated_at = ?2 WHERE id = ?3",
                params![event.actor, event.at, id],
            )?;
        }
        events::ISSUE_RESUMED => {
            let id = issue_id(event)?;
            conn.execute(
                "UPDATE issues SET paused_by = NULL, paused_at = NULL, updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
        }
        // A claim is not an edit: `updated_at` stays, like a reorder.
        events::ISSUE_CLAIMED => {
            let p: IssueClaimed = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            conn.execute(
                "UPDATE issues SET claim_member = ?1, claim_session = ?2, claim_label = ?3,
                   claim_expires_at = ?4, claim_at = ?5, claim_url = ?6 WHERE id = ?7",
                params![
                    &p.member,
                    &p.session,
                    &p.label,
                    p.expires_at,
                    event.at,
                    &p.url,
                    id
                ],
            )?;
            involve_permanently(conn, id, &p.member, event.seq)?;
        }
        events::ISSUE_RELEASED => {
            conn.execute(
                "UPDATE issues SET claim_member = NULL, claim_session = NULL, claim_label = NULL,
                   claim_expires_at = NULL, claim_at = NULL, claim_url = NULL WHERE id = ?1",
                params![issue_id(event)?],
            )?;
        }
        // The log keeps the issue. `involvement` stays too: it only serves the
        // feed, and unread earlier events of the issue must still reach whoever
        // was involved. The number stays taken in `projects.next_number`.
        events::ISSUE_DELETED => {
            let id = issue_id(event)?;
            links::forget_issue(conn, id)?;
            for table in [
                "requests",
                "issue_attachments",
                "comments",
                "issue_labels",
                "issue_pull_requests",
            ] {
                conn.execute(
                    &format!("DELETE FROM {table} WHERE issue_id = ?1"),
                    params![id],
                )?;
            }
            conn.execute("DELETE FROM issues WHERE id = ?1", params![id])?;
        }
        events::REQUEST_CREATED => {
            let p: RequestCreated = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            conn.execute(
                "INSERT INTO requests
                   (id, seq, issue_key, from_id, to_id, title, app, blocks, state, created_at,
                    issue_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
                params![
                    p.id,
                    event.seq,
                    id.key(),
                    event.actor,
                    p.to,
                    p.title,
                    p.app.as_ref().map(serde_json::to_string).transpose()?,
                    serde_json::to_string(&p.blocks)?,
                    RequestState::Pending.as_str(),
                    event.at,
                    id
                ],
            )?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
            involve_permanently(conn, id, &event.actor, event.seq)?;
        }
        events::REQUEST_ANSWERED => {
            let p: RequestAnswered = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            let answer = Answer {
                draft: labelled(conn, &p.id, p.answer)?,
                via: None,
                where_: None,
                at: event.at,
                by: event.actor.clone(),
            };
            conn.execute(
                "UPDATE requests SET state = ?1, answer = ?2 WHERE id = ?3",
                params![
                    RequestState::Answered.as_str(),
                    serde_json::to_string(&answer)?,
                    p.id
                ],
            )?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
        }
        events::REQUEST_RESOLVED => {
            let p: RequestResolved = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            match (p.outcome, p.answer) {
                (ResolveOutcome::AnsweredElsewhere, Some(draft)) => {
                    let answer = Answer {
                        draft: labelled(conn, &p.id, draft)?,
                        via: Some(AnswerVia::Elsewhere),
                        where_: p.where_,
                        at: event.at,
                        by: event.actor.clone(),
                    };
                    conn.execute(
                        "UPDATE requests SET state = ?1, answer = ?2 WHERE id = ?3",
                        params![
                            RequestState::Answered.as_str(),
                            serde_json::to_string(&answer)?,
                            p.id
                        ],
                    )?;
                }
                _ => {
                    let withdrawal = Withdrawal {
                        reason: p.reason,
                        at: event.at,
                        by: event.actor.clone(),
                    };
                    conn.execute(
                        "UPDATE requests SET state = ?1, withdrawal = ?2 WHERE id = ?3",
                        params![
                            RequestState::Withdrawn.as_str(),
                            serde_json::to_string(&withdrawal)?,
                            p.id
                        ],
                    )?;
                }
            }
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
        }
        // Nothing to show or change in the issue: the run was already saved.
        // The members it mentions are involved from here on, as with a comment.
        events::ISSUE_TEXT_SETTLED => {
            let p: TextSettled = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            for member in &p.mentions {
                involve_permanently(conn, id, member, event.seq)?;
            }
        }
        events::COMMENT_CREATED => {
            let p: CommentCreated = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            conn.execute(
                "INSERT INTO comments
                   (id, seq, issue_key, author_id, body, mentions, at, reply_to, reply_to_author,
                    issue_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
                params![
                    p.id,
                    event.seq,
                    id.key(),
                    event.actor,
                    p.body,
                    serde_json::to_string(&p.mentions)?,
                    event.at,
                    p.reply_to,
                    p.reply_to_author,
                    id
                ],
            )?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
            involve_permanently(conn, id, &event.actor, event.seq)?;
            for member in &p.mentions {
                involve_permanently(conn, id, member, event.seq)?;
            }
            for file in &p.attachments {
                conn.execute(
                    "UPDATE issue_attachments SET comment_id = ?1 WHERE id = ?2 AND issue_id = ?3",
                    params![p.id, file, id],
                )?;
            }
        }
        // A file joins the issue; its bytes were stored before the command ran.
        // Adding and restoring are the same row. The row keeps the event's seq,
        // so a restored file sorts where it came back, not where it began.
        events::FILE_ADDED | events::FILE_RESTORED => {
            let a: IssueFile = serde_json::from_value(event.payload.clone())?;
            let id = issue_id(event)?;
            insert_attachment(conn, id, event.seq, &a)?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, id],
            )?;
            involve_permanently(conn, id, &event.actor, event.seq)?;
        }
        events::FILE_REMOVED => {
            let a: IssueFile = serde_json::from_value(event.payload.clone())?;
            conn.execute("DELETE FROM issue_attachments WHERE id = ?1", params![a.id])?;
            conn.execute(
                "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
                params![event.at, issue_id(event)?],
            )?;
        }
        events::NOTIFICATIONS_UPDATED => {
            conn.execute(
                "INSERT INTO notification_settings (member_id, settings) VALUES (?1, ?2)
                 ON CONFLICT (member_id) DO UPDATE SET settings = excluded.settings",
                params![event.actor, event.payload.to_string()],
            )?;
        }
        events::INBOX_MARKED => {
            let p: InboxMarked = serde_json::from_value(event.payload.clone())?;
            for m in p.marks {
                let Some(id) = marked_issue(conn, event, &m.issue_key)? else {
                    continue;
                };
                conn.execute(
                    &format!(
                        "INSERT INTO inbox_marks
                           (member_id, issue_key, read_through, archived_through, issue_id)
                         VALUES (?1, {key}, ?4, ?5, ?3)
                         ON CONFLICT (member_id, issue_id) DO UPDATE
                           SET read_through = excluded.read_through,
                               archived_through = excluded.archived_through",
                        key = key_once("inbox_marks")
                    ),
                    params![
                        event.actor,
                        m.issue_key,
                        id,
                        m.read_through,
                        m.archived_through
                    ],
                )?;
            }
        }
        other => {
            return Err(Error::Internal(format!(
                "no projection for event kind {other}"
            )))
        }
    }
    Ok(())
}

pub(super) fn issue_id(event: &Event) -> Result<&IssueId> {
    event
        .issue
        .as_ref()
        .ok_or_else(|| Error::Internal(format!("event {} says no issue", event.seq)))
}

/// The key a row of member `?1` about the issue `?3` keeps beside its id: null
/// when another workspace already has a row of theirs with this key. An older
/// binary keeps one row per member and key.
pub(super) fn key_once(table: &str) -> String {
    format!(
        "(CASE WHEN EXISTS (SELECT 1 FROM {table} o WHERE o.member_id = ?1 AND o.issue_key = ?2
                              AND o.issue_id IS NOT ?3)
            THEN NULL ELSE ?2 END)"
    )
}

/// The issue a mark names by key, in the workspace of the event. An older
/// binary says none: then the key must name one project alone.
fn marked_issue(conn: &Connection, event: &Event, key: &str) -> Result<Option<IssueId>> {
    let Some((project, _)) = key.rsplit_once('-') else {
        return Ok(None);
    };
    let found = conn
        .prepare(
            "SELECT id FROM projects WHERE key = ?1 AND (?2 IS NULL OR workspace_id = ?2) LIMIT 2",
        )?
        .query_map(params![project, event.workspace_id], |r| {
            r.get::<_, String>(0)
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(match found.as_slice() {
        [only] => Some(IssueId::new(only, key)),
        _ => None,
    })
}

fn project_issue_updated(
    conn: &Connection,
    id: &IssueId,
    event: &Event,
    p: &IssueUpdated,
) -> Result<()> {
    conn.execute(
        "UPDATE issues SET updated_at = ?1 WHERE id = ?2",
        params![event.at, id],
    )?;
    if let Some(d) = &p.title {
        conn.execute(
            "UPDATE issues SET title = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.description {
        conn.execute(
            "UPDATE issues SET description = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.status {
        conn.execute(
            "UPDATE issues SET status = ?1 WHERE id = ?2",
            params![d.to.as_str(), id],
        )?;
    }
    if let Some(d) = &p.epic {
        conn.execute(
            "UPDATE issues SET epic_id = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.due_date {
        conn.execute(
            "UPDATE issues SET due_date = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.due_time {
        conn.execute(
            "UPDATE issues SET due_time = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.due_tz {
        conn.execute(
            "UPDATE issues SET due_tz = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.due_at {
        conn.execute(
            "UPDATE issues SET due_at = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
    }
    if let Some(d) = &p.complexity {
        conn.execute(
            "UPDATE issues SET complexity = ?1 WHERE id = ?2",
            params![d.to.map(Complexity::as_str), id],
        )?;
    }
    if let Some(d) = &p.labels {
        set_labels(conn, id, &d.to)?;
    }
    if let Some(d) = &p.pull_requests {
        set_pull_requests(conn, id, &d.to)?;
    }
    if let Some(d) = &p.assignee {
        conn.execute(
            "UPDATE issues SET assignee_id = ?1 WHERE id = ?2",
            params![d.to, id],
        )?;
        if let Some(previous) = &d.from {
            close_assignment(conn, id, previous, event.seq)?;
        }
        if let Some(next) = &d.to {
            open_assignment(conn, id, next, event.seq)?;
        }
    }
    Ok(())
}

/// Make `agents` the project's allowed agents, in that order.
fn set_agents(conn: &Connection, project_id: &str, agents: &[String]) -> Result<()> {
    conn.execute(
        "DELETE FROM project_agents WHERE project_id = ?1",
        params![project_id],
    )?;
    for (position, agent) in agents.iter().enumerate() {
        conn.execute(
            "INSERT INTO project_agents (project_id, member_id, position) VALUES (?1, ?2, ?3)",
            params![
                project_id,
                agent,
                i64::try_from(position).unwrap_or(i64::MAX)
            ],
        )?;
    }
    Ok(())
}

fn insert_recurrence(conn: &Connection, r: &Recurrence, counts_from: i64) -> Result<()> {
    let t = &r.template;
    conn.execute(
        "INSERT INTO recurrences (id, project_id, text, rule, rule_kind, sentence, tz, starts_at,
           title, description, labels, assignee_id, epic_id, complexity, paused, maker_id,
           created_at, updated_at, counts_from)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19)",
        params![
            r.id,
            r.project_id,
            r.text,
            r.rule,
            r.rule_kind.as_str(),
            r.sentence,
            r.tz,
            r.starts_at,
            t.title,
            t.description,
            serde_json::to_string(&t.labels)?,
            t.assignee_id,
            t.epic_id,
            t.complexity.map(Complexity::as_str),
            r.paused,
            r.maker_id,
            r.created_at,
            r.updated_at,
            counts_from
        ],
    )?;
    Ok(())
}

fn project_recurrence_updated(conn: &Connection, at: i64, p: &RecurrenceUpdated) -> Result<()> {
    // `column` comes from the fixed lists below, never from input.
    let set = |column: &str, value: &dyn rusqlite::ToSql| -> Result<()> {
        conn.execute(
            &format!("UPDATE recurrences SET {column} = ?1 WHERE id = ?2"),
            params![value, p.id],
        )?;
        Ok(())
    };
    for (column, change) in [
        ("text", &p.text),
        ("rule", &p.rule),
        ("sentence", &p.sentence),
        ("tz", &p.tz),
        ("title", &p.title),
        ("description", &p.description),
        ("maker_id", &p.maker_id),
    ] {
        if let Some(change) = change {
            set(column, &change.to)?;
        }
    }
    if let Some(change) = &p.rule_kind {
        set("rule_kind", &change.to.as_str())?;
    }
    if let Some(change) = &p.starts_at {
        set("starts_at", &change.to)?;
    }
    if let Some(change) = &p.labels {
        set("labels", &serde_json::to_string(&change.to)?)?;
    }
    if let Some(change) = &p.assignee_id {
        set("assignee_id", &change.to)?;
    }
    if let Some(change) = &p.epic_id {
        set("epic_id", &change.to)?;
    }
    if let Some(change) = &p.complexity {
        set("complexity", &change.to.map(Complexity::as_str))?;
    }
    if let Some(change) = &p.paused {
        set("paused", &change.to)?;
    }
    if p.counts_again() {
        set("counts_from", &at)?;
    }
    set("updated_at", &at)
}

fn insert_epic(conn: &Connection, epic: &Epic) -> Result<()> {
    conn.execute(
        "INSERT INTO epics (id, project_id, name, description, created_at, archived)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
        params![
            epic.id,
            epic.project_id,
            epic.name,
            epic.description,
            epic.created_at,
            epic.archived
        ],
    )?;
    Ok(())
}

fn insert_view(conn: &Connection, view: &View) -> Result<()> {
    conn.execute(
        "INSERT INTO views (id, project_id, name, filters, display, rank, maker_id, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            view.id,
            view.project_id,
            view.name,
            serde_json::to_string(&view.filters)?,
            serde_json::to_string(&view.display)?,
            view.rank,
            view.maker_id,
            view.created_at
        ],
    )?;
    Ok(())
}

fn update_view(conn: &Connection, p: ViewUpdated) -> Result<()> {
    let filters = p
        .filters
        .map(|d| serde_json::to_string(&d.to))
        .transpose()?;
    let display = p
        .display
        .map(|d| serde_json::to_string(&d.to))
        .transpose()?;
    conn.execute(
        "UPDATE views SET name = COALESCE(?2, name), filters = COALESCE(?3, filters),
           display = COALESCE(?4, display), rank = COALESCE(?5, rank) WHERE id = ?1",
        params![
            p.id,
            p.name.map(|c| c.to),
            filters,
            display,
            p.rank.map(|c| c.to)
        ],
    )?;
    Ok(())
}

/// A moved issue comes in as a restored one does. Its number is taken from
/// then on, and whoever was involved in the issue it was stays involved.
fn arrive(conn: &Connection, moved: &IssueMoved, seq: i64) -> Result<()> {
    let issue = &moved.slice.issue;
    restore_issue(conn, &moved.slice, seq)?;
    conn.execute(
        "UPDATE projects SET next_number = MAX(next_number, ?1 + 1) WHERE id = ?2",
        params![issue.number, issue.project_id],
    )?;
    // The issue it was is gone already: its key says which project it was in.
    let was = moved.from.rsplit_once('-').map_or("", |(prefix, _)| prefix);
    conn.execute(
        "INSERT OR IGNORE INTO involvement (issue_key, member_id, reason, from_seq, issue_id)
         SELECT ?1, i.member_id, 'permanent', ?2, ?3 FROM involvement i
         WHERE i.reason = 'permanent' AND i.issue_id = (
           SELECT p.id || '/' || ?4 FROM projects p WHERE p.key = ?5
             AND p.workspace_id IS (SELECT workspace_id FROM projects WHERE id = ?6))",
        params![
            issue.key,
            seq,
            issue.id(),
            moved.from,
            was,
            issue.project_id
        ],
    )?;
    Ok(())
}

/// Put an issue back as the restore decided it. Its `involvement` rows stayed
/// through the delete; only the assignee's may change, when the restore left
/// the assignee out.
fn restore_issue(conn: &Connection, slice: &IssueSlice, seq: i64) -> Result<()> {
    let i = &slice.issue;
    conn.execute(
        "INSERT INTO issues (key, project_id, number, epic_id, title, description, status,
           assignee_id, due_date, complexity, rank, creator_id, created_at, updated_at, paused_by,
           paused_at, recurrence_id, occurrence_at, due_time, due_tz, due_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18,
           ?19, ?20, ?21)",
        params![
            i.key,
            i.project_id,
            i.number,
            i.epic_id,
            i.title,
            i.description,
            i.status.as_str(),
            i.assignee_id,
            i.due_date,
            i.complexity.map(Complexity::as_str),
            i.rank,
            i.creator_id,
            i.created_at,
            i.updated_at,
            i.paused_by,
            i.paused_at,
            i.recurrence_id,
            i.occurrence_at,
            i.due_time,
            i.due_tz,
            i.due_at
        ],
    )?;
    let id = &i.id();
    set_labels(conn, id, &i.labels)?;
    set_pull_requests(conn, id, &i.pull_requests)?;
    for c in &slice.comments {
        conn.execute(
            "INSERT INTO comments
               (id, seq, issue_key, author_id, body, mentions, at, reply_to, reply_to_author,
                issue_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
            params![
                c.row.id,
                c.seq,
                id.key(),
                c.row.author_id,
                c.row.body,
                serde_json::to_string(&c.row.mentions)?,
                c.row.at,
                c.row.reply_to,
                c.row.reply_to_author,
                id
            ],
        )?;
    }
    for r in &slice.requests {
        conn.execute(
            "INSERT INTO requests (id, seq, issue_key, from_id, to_id, title, app, blocks,
               state, answer, created_at, withdrawal, issue_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
            params![
                r.row.id,
                r.seq,
                id.key(),
                r.row.from,
                r.row.to,
                r.row.title,
                r.row.app.as_ref().map(serde_json::to_string).transpose()?,
                serde_json::to_string(&r.row.blocks)?,
                r.row.state.as_str(),
                r.row
                    .answer
                    .as_ref()
                    .map(serde_json::to_string)
                    .transpose()?,
                r.row.created_at,
                r.row
                    .withdrawal
                    .as_ref()
                    .map(serde_json::to_string)
                    .transpose()?,
                id
            ],
        )?;
    }
    for a in &slice.files {
        insert_attachment(conn, id, a.seq, &a.row)?;
    }
    links::restore(conn, id, &slice.links, &slice.mentions)?;
    conn.execute(
        "UPDATE involvement SET until_seq = ?3
         WHERE issue_id = ?1 AND reason = 'assignee' AND until_seq IS NULL AND member_id IS NOT ?2",
        params![id, i.assignee_id, seq],
    )?;
    if let Some(assignee) = &i.assignee_id {
        conn.execute(
            "INSERT INTO involvement (issue_key, member_id, reason, from_seq, issue_id)
             SELECT ?4, ?2, 'assignee', ?3, ?1
             WHERE NOT EXISTS (SELECT 1 FROM involvement WHERE issue_id = ?1 AND member_id = ?2
                                 AND reason = 'assignee' AND until_seq IS NULL)",
            params![id, assignee, seq, id.key()],
        )?;
    }
    Ok(())
}

fn insert_attachment(conn: &Connection, id: &IssueId, seq: i64, a: &IssueFile) -> Result<()> {
    conn.execute(
        "INSERT INTO issue_attachments
           (id, seq, issue_key, comment_id, name, size, type, sha256, by_id, at, issue_id)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
        params![
            a.id,
            seq,
            id.key(),
            a.comment_id,
            a.name,
            a.size,
            a.content_type,
            a.sha256,
            a.by,
            a.at,
            id
        ],
    )?;
    Ok(())
}

fn set_labels(conn: &Connection, id: &IssueId, labels: &[String]) -> Result<()> {
    conn.execute("DELETE FROM issue_labels WHERE issue_id = ?1", [id])?;
    for label in labels {
        conn.execute(
            "INSERT INTO issue_labels (issue_key, label, issue_id) VALUES (?1, ?2, ?3)",
            params![id.key(), label, id],
        )?;
    }
    Ok(())
}

/// The answer with the option labels its request gives, where it has none.
fn labelled(conn: &Connection, id: &str, draft: AnswerDraft) -> Result<AnswerDraft> {
    let blocks: Option<String> = conn
        .query_row("SELECT blocks FROM requests WHERE id = ?1", [id], |r| {
            r.get(0)
        })
        .optional()?;
    let blocks: Vec<crate::model::Block> = blocks
        .and_then(|b| serde_json::from_str(&b).ok())
        .unwrap_or_default();
    Ok(crate::decision::labelled(&blocks, draft))
}

fn set_pull_requests(conn: &Connection, id: &IssueId, urls: &[String]) -> Result<()> {
    conn.execute("DELETE FROM issue_pull_requests WHERE issue_id = ?1", [id])?;
    for (position, url) in urls.iter().enumerate() {
        conn.execute(
            "INSERT INTO issue_pull_requests (issue_key, position, url, issue_id)
             VALUES (?1, ?2, ?3, ?4)",
            params![id.key(), position as i64, url, id],
        )?;
    }
    Ok(())
}

/// Created, commented, mentioned or claimed: involved from this event on, for good.
fn involve_permanently(conn: &Connection, id: &IssueId, member: &str, seq: i64) -> Result<()> {
    conn.execute(
        "INSERT OR IGNORE INTO involvement (issue_key, member_id, reason, from_seq, issue_id)
         VALUES (?1, ?2, 'permanent', ?3, ?4)",
        params![id.key(), member, seq, id],
    )?;
    Ok(())
}

fn open_assignment(conn: &Connection, id: &IssueId, member: &str, seq: i64) -> Result<()> {
    conn.execute(
        "INSERT INTO involvement (issue_key, member_id, reason, from_seq, issue_id)
         VALUES (?1, ?2, 'assignee', ?3, ?4)",
        params![id.key(), member, seq, id],
    )?;
    Ok(())
}

/// The event that hands the issue on still belongs to the old assignee.
fn close_assignment(conn: &Connection, id: &IssueId, member: &str, seq: i64) -> Result<()> {
    conn.execute(
        "UPDATE involvement SET until_seq = ?3
         WHERE issue_id = ?1 AND member_id = ?2 AND reason = 'assignee' AND until_seq IS NULL",
        params![id, member, seq],
    )?;
    Ok(())
}
