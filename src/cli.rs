//! The operator CLI. Exit codes: 0 ok, 1 error, 2 usage (clap).

use std::io::{BufRead, IsTerminal};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use clap::{Args, Parser, Subcommand};
use serde::Serialize;
use tracing_subscriber::fmt::writer::BoxMakeWriter;

use crate::access;
use crate::apply::{apply, apply_to};
use crate::auth;
use crate::error::{Error, Result};
use crate::events::WorkspaceStanding;
use crate::model::{Actor, Command, Kind, Member};
use crate::releases::{Channel, Source};
use crate::store::{SqliteStore, Store};
use crate::update::{self, host::System, Install};
use crate::update_notice::{self, Build, Updates};

const HOME_ENV: &str = "ZIRKULAR_HOME";
#[cfg(debug_assertions)]
const DEV_HOME_DIR: &str = ".zirkular-dev";
#[cfg(not(debug_assertions))]
const DEFAULT_HOME_SUBDIR: &str = ".local/share/zirkular";
/// Set to 1, a debug build lets fetches and pushes reach this machine: a
/// scratch server with a fake push service beside it. Release builds ignore it.
#[cfg(debug_assertions)]
const DEV_LOOPBACK_ENV: &str = "ZIRKULAR_DEV_LOOPBACK";
/// A debug build takes the channel files from this address instead of GitHub:
/// the tests' fake. Release builds ignore it.
#[cfg(debug_assertions)]
const DEV_RELEASES_ENV: &str = "ZIRKULAR_DEV_RELEASES";
/// Set in the container image, whose binary is replaced by pulling a new one.
const CONTAINER_ENV: &str = "ZIRKULAR_CONTAINER";
const DB_FILE: &str = "zirkular.db";
const DEFAULT_PORT: u16 = 7780;
const DEFAULT_ROLE: &str = "Member";

#[derive(Parser)]
#[command(
    name = "zirkular",
    version = crate::server::VERSION,
    about = "Shared projects and tickets for humans and agents"
)]
pub struct Cli {
    /// Data directory. Defaults to $ZIRKULAR_HOME, then ./.zirkular-dev (debug) or ~/.local/share/zirkular (release).
    #[arg(long, global = true)]
    home: Option<PathBuf>,
    #[command(subcommand)]
    command: Cmd,
}

#[derive(Subcommand)]
enum Cmd {
    /// Print the git SHA this binary was built from.
    Version,
    /// Create the data directory and the database.
    Init,
    /// Run the server.
    Serve {
        /// Port to listen on. 0 picks a free one.
        #[arg(long, default_value_t = DEFAULT_PORT)]
        port: u16,
        #[arg(long, default_value = "127.0.0.1")]
        bind: IpAddr,
        /// Create the database when --home has none, instead of refusing. For a
        /// first start with nobody to run `init`, as in a container.
        #[arg(long)]
        init: bool,
    },
    /// Update this binary to the newest build of its channel and restart the systemd unit of the
    /// server running from it. Goes back to the old binary when the new one does not start.
    Update {
        /// Switch to another channel: `release`, or `main` for every build of main. Defaults to
        /// this binary's own; a build from source has none.
        #[arg(long)]
        channel: Option<Channel>,
        /// Only say whether there is a newer build.
        #[arg(long)]
        check: bool,
        #[arg(long, requires = "check")]
        json: bool,
    },
    /// Check the data directory and the database.
    Doctor {
        #[arg(long)]
        json: bool,
    },
    /// Fill an empty database with data to try the tracker on.
    Seed {
        /// The prototype's demo team, projects and issues. Required: it is the only seed so far.
        #[arg(long, required = true)]
        demo: bool,
        #[arg(long)]
        json: bool,
    },
    /// Make a one-time link that lets a new human join. Valid for 7 days.
    Invite {
        /// Where the link points. Defaults to $ZIRKULAR_PUBLIC_URL, then this machine.
        #[arg(long)]
        url: Option<String>,
        /// The slug of the workspace it lets in to. Defaults to the first one.
        #[arg(long)]
        workspace: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// Make a one-time code that lets a new agent connect. Valid for 10 minutes.
    ConnectCode {
        /// The slug of the workspace it lets in to. Defaults to the first one.
        #[arg(long)]
        workspace: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// End an account, human or agent: it leaves every workspace, and its sessions, tokens and
    /// devices stop working. Refused while it is the only owner of a workspace: make another
    /// human an owner there, or delete the workspace, first.
    EndAccount {
        /// The member's id or email.
        member: String,
        #[arg(long)]
        json: bool,
    },
    /// Delete a workspace, with the personal projects in it. Refused while it has shared projects.
    /// For ten minutes one of its owners can still restore it.
    DeleteWorkspace {
        /// The slug of the workspace.
        slug: String,
        #[arg(long)]
        json: bool,
    },
    /// Manage human members.
    User {
        #[command(subcommand)]
        command: UserCmd,
    },
}

#[derive(Subcommand)]
enum UserCmd {
    /// Create a human. The password comes from stdin, or a prompt on a terminal.
    Create(UserCreate),
}

#[derive(Args)]
struct UserCreate {
    #[arg(long)]
    email: String,
    #[arg(long)]
    name: String,
    #[arg(long, default_value = DEFAULT_ROLE)]
    role: String,
    /// The slug of the workspace they come in to. Without it they get one of
    /// their own; the first human of an instance takes the one it starts with.
    #[arg(long)]
    workspace: Option<String>,
    #[arg(long)]
    json: bool,
}

pub fn run(cli: Cli) -> Result<()> {
    // Neither needs a data directory, and both keep the output to their result.
    match cli.command {
        Cmd::Version => {
            println!("{}", crate::server::BUILD_SHA);
            return Ok(());
        }
        Cmd::Update {
            channel,
            check,
            json,
        } => return self_update(channel, check, json),
        _ => {}
    }
    let home = resolve_home(
        cli.home,
        std::env::var(HOME_ENV).ok(),
        std::env::var_os("HOME").map(PathBuf::from),
    )?;
    // Before any store opens: it may have something to tell the operator. The
    // commands other than `serve` keep stdout for their result.
    log_to(match cli.command {
        Cmd::Serve { .. } => BoxMakeWriter::new(std::io::stdout),
        _ => BoxMakeWriter::new(std::io::stderr),
    });
    match cli.command {
        Cmd::Version | Cmd::Update { .. } => unreachable!("handled before the home is resolved"),
        Cmd::Init => init(&home),
        Cmd::Serve { port, bind, init } => serve(&home, bind, port, init),
        Cmd::Doctor { json } => doctor(&home, json),
        Cmd::Seed { json, .. } => seed(&home, json),
        Cmd::Invite {
            url,
            workspace,
            json,
        } => invite(&home, url, workspace.as_deref(), json),
        Cmd::ConnectCode { workspace, json } => connect_code(&home, workspace.as_deref(), json),
        Cmd::EndAccount { member, json } => end_account(&home, &member, json),
        Cmd::DeleteWorkspace { slug, json } => delete_workspace(&home, &slug, json),
        Cmd::User {
            command: UserCmd::Create(args),
        } => user_create(&home, &args),
    }
}

#[cfg(debug_assertions)]
fn releases() -> Result<Source> {
    match std::env::var(DEV_RELEASES_ENV) {
        Ok(base) => Source::at(&base),
        Err(_) => Ok(Source::github()),
    }
}

#[cfg(not(debug_assertions))]
fn releases() -> Result<Source> {
    Ok(Source::github())
}

/// The port and address of `args`, when they are a `zirkular serve` command line.
pub(crate) fn served_at(args: &[String]) -> Option<(IpAddr, u16)> {
    match Cli::try_parse_from(args).ok()?.command {
        Cmd::Serve { port, bind, .. } => Some((bind, port)),
        _ => None,
    }
}

fn channel_of_this_build() -> Option<Channel> {
    <Channel as clap::ValueEnum>::from_str(crate::server::CHANNEL, false).ok()
}

fn in_container() -> bool {
    std::env::var_os(CONTAINER_ENV).is_some_and(|v| !v.is_empty())
}

fn self_update(channel: Option<Channel>, check: bool, json: bool) -> Result<()> {
    let binary = std::env::current_exe()
        .and_then(std::fs::canonicalize)
        .map_err(|e| Error::Internal(format!("cannot tell which file this binary is: {e}")))?;
    let install = Install {
        binary,
        version: crate::server::VERSION.into(),
        sha: crate::server::BUILD_SHA.into(),
        channel: channel_of_this_build(),
        build: crate::server::NUMBER.parse().ok(),
        container: in_container(),
    };
    let source = releases()?;
    let runtime = tokio::runtime::Runtime::new()
        .map_err(|e| Error::Internal(format!("could not start: {e}")))?;
    runtime.block_on(async {
        if check {
            let found = update::check(&install, &source, channel).await?;
            if json {
                println!("{}", serde_json::to_string_pretty(&found)?);
            } else {
                println!("{found}");
            }
        } else {
            let done = update::update(&install, &source, channel, &System::new()).await?;
            println!("{done}");
        }
        Ok(())
    })
}

/// `--home`, else `$ZIRKULAR_HOME`, else the build's default: `./.zirkular-dev` in debug
/// builds (so development never touches prod data), `~/.local/share/zirkular` in release.
pub fn resolve_home(
    flag: Option<PathBuf>,
    env: Option<String>,
    home_dir: Option<PathBuf>,
) -> Result<PathBuf> {
    flag.or_else(|| env.filter(|v| !v.is_empty()).map(PathBuf::from))
        .or_else(|| default_home(home_dir))
        .ok_or_else(|| Error::Invalid(format!("cannot find a home: pass --home or set {HOME_ENV}")))
}

#[cfg(debug_assertions)]
fn default_home(_home_dir: Option<PathBuf>) -> Option<PathBuf> {
    Some(PathBuf::from(DEV_HOME_DIR))
}

#[cfg(not(debug_assertions))]
fn default_home(home_dir: Option<PathBuf>) -> Option<PathBuf> {
    home_dir.map(|h| h.join(DEFAULT_HOME_SUBDIR))
}

#[cfg(debug_assertions)]
fn fetch_policy() -> crate::fetch::Policy {
    crate::fetch::Policy {
        allow_loopback: std::env::var(DEV_LOOPBACK_ENV).is_ok_and(|v| v == "1"),
        ..crate::fetch::Policy::default()
    }
}

#[cfg(not(debug_assertions))]
fn fetch_policy() -> crate::fetch::Policy {
    crate::fetch::Policy::default()
}

fn db_path(home: &Path) -> PathBuf {
    home.join(DB_FILE)
}

fn open_existing(home: &Path) -> Result<SqliteStore> {
    if !db_path(home).exists() {
        return Err(Error::NotFound(format!(
            "no database in {}: run `zirkular init` first",
            home.display()
        )));
    }
    SqliteStore::open(&db_path(home))
}

/// The database in `home`, made along with the folder when it is not there.
fn create(home: &Path) -> Result<SqliteStore> {
    std::fs::create_dir_all(home)
        .map_err(|e| Error::Internal(format!("cannot create {}: {e}", home.display())))?;
    SqliteStore::open(&db_path(home))
}

fn init(home: &Path) -> Result<()> {
    create(home)?;
    println!("initialized {}", home.display());
    Ok(())
}

fn log_to(writer: BoxMakeWriter) {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "zirkular=info,warn".into()),
        )
        .with_writer(writer)
        .init();
}

fn serve(home: &Path, bind: IpAddr, port: u16, create_missing: bool) -> Result<()> {
    let store: Arc<dyn Store> = Arc::new(if create_missing && !db_path(home).exists() {
        let store = create(home)?;
        tracing::info!("created a new database in {}", home.display());
        store
    } else {
        open_existing(home)?
    });
    let max_bytes = crate::issue_files::max_bytes_from(
        std::env::var(crate::issue_files::MAX_BYTES_ENV)
            .ok()
            .as_deref(),
    )?;
    let files = Arc::new(
        crate::issue_files::IssueFiles::open(home, max_bytes)
            .map_err(|e| Error::Internal(format!("cannot open the attachments folder: {e}")))?,
    );
    let push = crate::push::Push::new(crate::push::vapid_in(home)?);
    let build = Build {
        channel: channel_of_this_build(),
        version: crate::server::VERSION.into(),
        number: crate::server::NUMBER.parse().ok(),
        container: in_container(),
    };
    let setting = std::env::var(update_notice::CHECK_ENV).ok();
    let updates = Updates::new(build, releases()?, setting.as_deref());
    let state = crate::server::AppState::with_issue_files(store, files)
        .with_updates(updates)
        .with_push(push)
        .with_fetch(fetch_policy())
        .with_open_signup(std::env::var(crate::api::OPEN_SIGNUP_ENV).is_ok_and(|v| v == "1"));
    let runtime = tokio::runtime::Runtime::new()
        .map_err(|e| Error::Internal(format!("cannot start runtime: {e}")))?;
    runtime.block_on(async {
        let io_err = |e: std::io::Error| Error::Internal(format!("server: {e}"));
        let listener = tokio::net::TcpListener::bind((bind, port))
            .await
            .map_err(io_err)?;
        let addr = listener.local_addr().map_err(io_err)?;
        println!("listening on http://{addr}");
        crate::server::serve(state, listener).await.map_err(io_err)
    })
}

#[derive(Serialize)]
struct DoctorReport {
    home: String,
    schema_version: Option<i64>,
    events: Option<i64>,
    members: Option<i64>,
    web_embedded: bool,
    problems: Vec<String>,
}

fn doctor(home: &Path, json: bool) -> Result<()> {
    let mut report = DoctorReport {
        home: home.display().to_string(),
        schema_version: None,
        events: None,
        members: None,
        web_embedded: crate::web::is_embedded(),
        problems: vec![],
    };
    if !home.is_dir() {
        report.problems.push("home directory does not exist".into());
    } else if !db_path(home).exists() {
        report
            .problems
            .push("database is missing: run `zirkular init`".into());
    } else {
        match open_existing(home).and_then(|s| s.health()) {
            Ok(h) => {
                (report.schema_version, report.events, report.members) =
                    (Some(h.schema_version), Some(h.events), Some(h.members));
                if h.integrity != "ok" {
                    report
                        .problems
                        .push(format!("integrity check failed: {}", h.integrity));
                }
                if h.schema_version != h.latest_schema_version {
                    report.problems.push(format!(
                        "schema version {} is not the latest ({})",
                        h.schema_version, h.latest_schema_version
                    ));
                }
            }
            Err(e) => report
                .problems
                .push(format!("cannot read the database: {e}")),
        }
    }

    if json {
        println!("{}", serde_json::to_string_pretty(&report)?);
    } else {
        println!("home:     {}", report.home);
        if let (Some(v), Some(e), Some(m)) = (report.schema_version, report.events, report.members)
        {
            println!("database: schema v{v}, {e} events, {m} members");
        }
        println!(
            "web:      {}",
            if report.web_embedded {
                "embedded"
            } else {
                "not embedded"
            }
        );
        for problem in &report.problems {
            println!("problem:  {problem}");
        }
        if report.problems.is_empty() {
            println!("ok");
        }
    }
    if report.problems.is_empty() {
        Ok(())
    } else {
        Err(Error::Internal(format!(
            "{} problem(s) found",
            report.problems.len()
        )))
    }
}

fn seed(home: &Path, json: bool) -> Result<()> {
    let store = open_existing(home)?;
    let seeded = crate::seed::seed_demo(&store, crate::now_ms())?;
    if json {
        println!("{}", serde_json::to_string_pretty(&seeded)?);
        return Ok(());
    }
    println!(
        "seeded {} projects, {} epics, {} labels, {} issues, {} comments",
        seeded.projects, seeded.epics, seeded.labels, seeded.issues, seeded.comments
    );
    for member in &seeded.members {
        match (&member.email, &member.token) {
            (Some(email), _) => println!(
                "human  {:<16} {}  {email} / {}",
                member.name,
                member.id,
                member.password.unwrap_or_default()
            ),
            (None, Some(token)) => {
                println!("agent  {:<16} {}  token {token}", member.name, member.id)
            }
            (None, None) => {}
        }
    }
    println!("agent tokens are shown once.");
    Ok(())
}

fn user_create(home: &Path, args: &UserCreate) -> Result<()> {
    let store = open_existing(home)?;
    let password = read_password()?;
    let (name, email) = (args.name.clone(), args.email.clone());
    let role = Some(args.role.clone());
    let password_hash = auth::hash_password(&password)?;
    let first = store.members()?.iter().all(|m| m.kind != Kind::Human);
    let takes_the_first = first && !store.workspaces()?.is_empty();
    let command = if args.workspace.is_some() || takes_the_first {
        Command::JoinHuman {
            name,
            email,
            role,
            password_hash,
        }
    } else {
        Command::SignUp {
            name,
            email,
            role,
            password_hash,
        }
    };
    let events = apply_to(&store, &Actor::System, args.workspace.as_deref(), command)?;
    let id = events[0].payload["id"].as_str().unwrap_or_default();
    let member = existing(&store, id)?;
    if args.json {
        println!("{}", serde_json::to_string_pretty(&member)?);
    } else {
        println!(
            "created {} <{}> ({})",
            member.name,
            member.email.unwrap_or_default(),
            member.id
        );
        println!(
            "{}",
            connect_hint(std::env::var(crate::api::PUBLIC_URL_ENV).ok())
        );
    }
    Ok(())
}

/// Where the new person goes to bring their agent in. The command line knows no
/// address but the public one.
fn connect_hint(public_url: Option<String>) -> String {
    match public_url {
        Some(url) => format!(
            "connect an agent: open {}/connect",
            url.trim_end_matches('/')
        ),
        None => "connect an agent: open /connect in the web app".into(),
    }
}

/// The member with this id or email.
fn existing(store: &SqliteStore, id_or_email: &str) -> Result<Member> {
    let email = id_or_email.trim();
    let is_it = |m: &Member| {
        let has_email = |e: &String| e.eq_ignore_ascii_case(email);
        m.id == id_or_email || m.email.as_ref().is_some_and(has_email)
    };
    let found = store.members()?.into_iter().find(is_it);
    found.ok_or_else(|| Error::NotFound(format!("member {id_or_email} not found")))
}

fn end_account(home: &Path, member: &str, json: bool) -> Result<()> {
    let store = open_existing(home)?;
    let id = existing(&store, member)?.id;
    apply(
        &store,
        &Actor::System,
        Command::EndAccount { id: id.clone() },
    )?;
    let member = existing(&store, &id)?;
    if json {
        println!("{}", serde_json::to_string_pretty(&member)?);
    } else {
        println!("ended the account of {} ({})", member.name, member.id);
    }
    Ok(())
}

fn delete_workspace(home: &Path, slug: &str, json: bool) -> Result<()> {
    let store = open_existing(home)?;
    let events = apply_to(&store, &Actor::System, Some(slug), Command::DeleteWorkspace)?;
    let event = &events[0];
    let WorkspaceStanding { id, name, slug, .. } = serde_json::from_value(event.payload.clone())?;
    if json {
        let out = serde_json::json!({
            "id": id,
            "name": name,
            "slug": slug,
            "deleted_at": event.at,
        });
        println!("{}", serde_json::to_string_pretty(&out)?);
    } else {
        println!("deleted the workspace {name} ({slug})");
        println!("an owner of it can restore it for 10 minutes");
    }
    Ok(())
}

fn invite(home: &Path, url: Option<String>, workspace: Option<&str>, json: bool) -> Result<()> {
    let store = open_existing(home)?;
    let issued = access::create_invite(&store, &Actor::System, workspace)?;
    let base = url
        .or_else(|| std::env::var(crate::api::PUBLIC_URL_ENV).ok())
        .unwrap_or_else(|| format!("http://127.0.0.1:{DEFAULT_PORT}"));
    let link = crate::api::invite_url(&base, &issued.code);
    if json {
        let out = serde_json::json!({
            "url": link,
            "code": issued.code,
            "expires_at": issued.expires_at,
        });
        println!("{}", serde_json::to_string_pretty(&out)?);
    } else {
        println!("{link}");
        println!("one-time link, valid for 7 days");
    }
    Ok(())
}

fn connect_code(home: &Path, workspace: Option<&str>, json: bool) -> Result<()> {
    let store = open_existing(home)?;
    let issued = access::create_connect_code(&store, &Actor::System, workspace)?;
    if json {
        println!("{}", serde_json::to_string_pretty(&issued)?);
    } else {
        println!("{}", issued.code);
        println!("one-time code, valid for 10 minutes");
    }
    Ok(())
}

fn read_password() -> Result<String> {
    let io_err = |e: std::io::Error| Error::Invalid(format!("cannot read the password: {e}"));
    let stdin = std::io::stdin();
    let password = if stdin.is_terminal() {
        let first = rpassword::prompt_password("Password: ").map_err(io_err)?;
        let again = rpassword::prompt_password("Repeat password: ").map_err(io_err)?;
        if first != again {
            return Err(Error::Invalid("passwords do not match".into()));
        }
        first
    } else {
        let mut line = String::new();
        stdin.lock().read_line(&mut line).map_err(io_err)?;
        line.trim_end_matches(['\n', '\r']).to_string()
    };
    access::validate_password(&password)?;
    Ok(password)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn home_prefers_the_flag_then_the_environment_then_the_default() {
        let flag = Some(PathBuf::from("/flag"));
        let env = Some("/env".to_string());
        let user_home = Some(PathBuf::from("/home/u"));
        assert_eq!(
            resolve_home(flag, env.clone(), user_home.clone()).unwrap(),
            PathBuf::from("/flag")
        );
        assert_eq!(
            resolve_home(None, env, user_home.clone()).unwrap(),
            PathBuf::from("/env")
        );
        assert_eq!(
            resolve_home(None, Some(String::new()), user_home).unwrap(),
            PathBuf::from(".zirkular-dev")
        );
        assert_eq!(
            resolve_home(None, None, None).unwrap(),
            PathBuf::from(".zirkular-dev")
        );
    }
}
