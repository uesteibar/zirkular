//! A small team for the tests of the commands: two humans and an agent.

use crate::apply::{apply_in, apply_to_in};
use crate::auth::hash_secret;
use crate::error::Result;
use crate::model::{Actor, Command, Event, IssueDraft, IssueId, MemberId, Project};
use crate::store::{SqliteStore, Store};

pub const T0: i64 = 1_000_000;

pub struct Team {
    pub store: SqliteStore,
    pub ana: MemberId,
    pub bo: MemberId,
    pub bot: MemberId,
    /// A second agent.
    pub scout: MemberId,
    /// The first issue, `TST-1`.
    pub issue: String,
}

/// For a test in one workspace, where a key is enough to name an issue.
pub trait ByKey {
    fn id_of(&self, key: &str) -> IssueId;
}

impl<S: Store + ?Sized> ByKey for S {
    fn id_of(&self, key: &str) -> IssueId {
        let (project, _) = key.rsplit_once('-').unwrap();
        let workspace = &self.workspaces().unwrap()[0].id;
        let found = self.project_by_key(workspace, project).unwrap();
        found.map_or_else(IssueId::default, |p| IssueId::new(&p.id, key))
    }
}

impl Team {
    pub fn new() -> Team {
        Team::on(SqliteStore::open_in_memory().unwrap())
    }

    /// The same team in `store`, such as one in a file that outlives it.
    pub fn on(store: SqliteStore) -> Team {
        let mut team = Team {
            store,
            ana: String::new(),
            bo: String::new(),
            bot: String::new(),
            scout: String::new(),
            issue: String::new(),
        };
        team.ana = team.join_human("Ana Ruiz", "ana@example.com");
        team.bo = team.join_human("Bo Lee", "bo@example.com");
        team.bot = team.join_agent("Forge");
        team.scout = team.join_agent("Scout");
        let ana = Actor::Member(team.ana.clone());
        let project = team
            .run(
                &ana,
                Command::CreateProject {
                    key: "TST".into(),
                    name: "Test".into(),
                },
                T0,
            )
            .unwrap();
        team.issue = {
            let events = team
                .run(
                    &ana,
                    Command::CreateIssue(IssueDraft {
                        project_id: payload_id(&project[0]),
                        title: "First".into(),
                        description: None,
                        status: None,
                        assignee_id: None,
                        epic_id: None,
                        due_date: None,
                        due_time: None,
                        due_tz: None,
                        complexity: None,
                        labels: vec![],
                        parent: None,
                        files: vec![],
                    }),
                    T0,
                )
                .unwrap();
            events[0].issue_key.clone().unwrap()
        };
        team
    }

    fn join_agent(&self, name: &str) -> MemberId {
        let events = self
            .run(
                &self.human(),
                Command::JoinAgent {
                    name: name.into(),
                    avatar: "orbit".into(),
                    avatar_image: None,
                },
                T0,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn join_human(&self, name: &str, email: &str) -> MemberId {
        let events = self
            .run(
                &Actor::System,
                Command::JoinHuman {
                    name: name.into(),
                    email: email.into(),
                    role: None,
                    password_hash: "hash".into(),
                },
                T0,
            )
            .unwrap();
        payload_id(&events[0])
    }

    pub fn run(&self, actor: &Actor, command: Command, now: i64) -> Result<Vec<Event>> {
        self.store
            .transact(&mut |tx| apply_in(tx, actor, &command, now))
    }

    /// `run`, in the workspace named by slug.
    pub fn run_in(
        &self,
        actor: &Actor,
        workspace: &str,
        command: Command,
        now: i64,
    ) -> Result<Vec<Event>> {
        self.store
            .transact(&mut |tx| apply_to_in(tx, actor, Some(workspace), &command, now))
    }

    pub fn project(&self) -> Project {
        let id = self.store.id_of(&self.issue);
        self.store.project_by_id(id.project()).unwrap().unwrap()
    }

    pub fn human(&self) -> Actor {
        Actor::Member(self.ana.clone())
    }

    pub fn agent(&self) -> Actor {
        Actor::Member(self.bot.clone())
    }

    /// The error code of a command that must fail.
    pub fn refused(&self, actor: &Actor, command: Command, now: i64) -> &'static str {
        self.run(actor, command, now).unwrap_err().code()
    }
}

pub fn payload_id(event: &Event) -> String {
    event.payload["id"].as_str().unwrap().to_string()
}

pub fn hashed(code: &str) -> String {
    hash_secret(code)
}
