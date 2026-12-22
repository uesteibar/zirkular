//! Which workspace each row of an answer is of. A key means one issue only
//! inside a workspace, so what leaves the server says the slug beside it.

use std::collections::HashMap;

use serde::Serialize;

use crate::model::{
    Comment, Event, InboxRow, Issue, IssueFile, IssueLink, Mention, Project, ProjectId, Request,
    WorkspaceId,
};

/// The slug of every workspace, and the workspace of every project, deleted
/// ones included. Only for rows the reader may see.
#[derive(Debug, Clone, Default)]
pub struct Places {
    pub slugs: HashMap<WorkspaceId, String>,
    pub projects: HashMap<ProjectId, WorkspaceId>,
}

/// A row with the slug of its workspace; `null` for what is in none.
#[derive(Debug, Serialize)]
pub struct Placed<'a, T> {
    #[serde(flatten)]
    row: T,
    workspace: Option<&'a str>,
}

/// Something that is in a workspace, by its project or by itself.
pub trait InWorkspace {
    fn project(&self) -> Option<&str>;

    fn workspace_id(&self) -> Option<&str> {
        None
    }
}

impl Places {
    pub fn of<'a, T: InWorkspace>(&'a self, row: &'a T) -> Placed<'a, &'a T> {
        self.shown(row, row)
    }

    pub fn all<'a, T: InWorkspace>(&'a self, rows: &'a [T]) -> Vec<Placed<'a, &'a T>> {
        rows.iter().map(|row| self.of(row)).collect()
    }

    /// How many of `rows` are in the workspace with this slug.
    pub fn count<T: InWorkspace>(&self, rows: &[T], slug: &str) -> usize {
        (rows.iter())
            .filter(|row| self.slug(*row) == Some(slug))
            .count()
    }

    /// `row` as `view` shows it.
    pub fn shown<'a, V>(&'a self, row: &impl InWorkspace, view: V) -> Placed<'a, V> {
        Placed {
            row: view,
            workspace: self.slug(row),
        }
    }

    /// The workspace `row` is in.
    pub fn slug(&self, row: &impl InWorkspace) -> Option<&str> {
        let of_project = || self.projects.get(row.project()?).map(String::as_str);
        let id = row.workspace_id().or_else(of_project)?;
        self.slugs.get(id).map(String::as_str)
    }
}

macro_rules! in_the_workspace_of {
    ($($row:ty => |$it:ident| $project:expr;)+) => {
        $(impl InWorkspace for $row {
            fn project(&self) -> Option<&str> {
                let $it = self;
                Some($project)
            }
        })+
    };
}

in_the_workspace_of! {
    Issue => |issue| &issue.project_id;
    Request => |request| request.issue_id.project();
    Comment => |comment| comment.issue_id.project();
    IssueLink => |link| &link.project_id;
    Mention => |mention| mention.from_id.project();
    IssueFile => |file| file.issue_id.project();
    InboxRow => |row| row.issue_id.project();
}

impl InWorkspace for Project {
    fn project(&self) -> Option<&str> {
        None
    }

    fn workspace_id(&self) -> Option<&str> {
        Some(&self.workspace_id)
    }
}

/// An event as readers get it (`Store::events_as_read`) says its own.
impl InWorkspace for Event {
    fn project(&self) -> Option<&str> {
        self.issue.as_ref().map(|issue| issue.project())
    }

    fn workspace_id(&self) -> Option<&str> {
        self.workspace_id.as_deref()
    }
}
