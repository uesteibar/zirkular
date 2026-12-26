//! The real machine: `/proc` and `systemctl`.

use std::fs;
use std::io::ErrorKind;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::os::unix::fs::MetadataExt;
use std::path::Path;
use std::time::{Duration, Instant};

use tokio::process::Command;

use super::{Host, Owner, Probe, Server, Unit, UnitState};

const HEALTH_PATH: &str = "/api/health";
/// Long enough for the database check behind a health answer.
const PROBE_TIMEOUT: Duration = Duration::from_secs(10);
/// The unit of a user's own systemd, under which their units are.
const USER_MANAGER: (&str, &str) = ("user@", ".service");
const SERVICE: &str = ".service";

pub struct System {
    started: Instant,
}

impl System {
    pub fn new() -> System {
        System {
            started: Instant::now(),
        }
    }
}

impl Default for System {
    fn default() -> System {
        System::new()
    }
}

/// The unit a process is in, from its `/proc/<pid>/cgroup`, and for a user unit
/// whose systemd it is.
fn unit_of(cgroup: &str) -> Option<(Unit, Option<u32>)> {
    // The unified hierarchy, or the one systemd keeps beside the old ones.
    let path = cgroup.lines().find_map(|line| {
        line.strip_prefix("0::")
            .or_else(|| Some(line.split_once(":name=systemd:")?.1))
    })?;
    let mut manager = None;
    let mut unit = None;
    for part in path.split('/') {
        let (prefix, suffix) = USER_MANAGER;
        let user = part
            .strip_prefix(prefix)
            .and_then(|p| p.strip_suffix(suffix))
            .and_then(|uid| uid.parse().ok());
        if user.is_some() {
            manager = user;
            unit = None;
        } else if part.ends_with(SERVICE) {
            unit = Some(part.to_string());
        }
    }
    let unit = Unit {
        name: unit?,
        user: manager.is_some(),
    };
    Some((unit, manager))
}

/// Where this machine reaches a server that listens on `bind`.
fn reach(bind: IpAddr) -> IpAddr {
    match bind {
        IpAddr::V4(ip) if ip.is_unspecified() => Ipv4Addr::LOCALHOST.into(),
        IpAddr::V6(ip) if ip.is_unspecified() => Ipv6Addr::LOCALHOST.into(),
        ip => ip,
    }
}

fn arguments(cmdline: &[u8]) -> Vec<String> {
    let cmdline = cmdline.strip_suffix(b"\0").unwrap_or(cmdline);
    cmdline
        .split(|b| *b == 0)
        .map(|a| String::from_utf8_lossy(a).into_owned())
        .collect()
}

fn my_uid() -> Option<u32> {
    fs::metadata("/proc/self").ok().map(|m| m.uid())
}

fn systemctl(unit: &Unit) -> std::process::Command {
    let mut command = std::process::Command::new("systemctl");
    if unit.user {
        command.arg("--user");
    }
    command.arg("--no-ask-password");
    command
}

fn show(unit: &Unit) -> Option<UnitState> {
    let out = systemctl(unit)
        .args([
            "show",
            "--property=ActiveState,SubState,MainPID",
            &unit.name,
        ])
        .output()
        .ok()
        .filter(|o| o.status.success())?;
    let mut state = UnitState::default();
    for line in String::from_utf8_lossy(&out.stdout).lines() {
        match line.split_once('=') {
            Some(("ActiveState", value)) => state.active = value.into(),
            Some(("SubState", value)) => state.sub = value.into(),
            Some(("MainPID", value)) => state.main_pid = value.parse().unwrap_or(0),
            _ => {}
        }
    }
    Some(state)
}

/// Who can restart the server `pid`. Only a unit whose main process it is: a
/// server inside some other unit (a terminal multiplexer, a CI runner) has
/// nobody to restart it, and restarting that unit would end all that runs in it.
fn owner(pid: u32) -> Owner {
    let cgroup = fs::read_to_string(format!("/proc/{pid}/cgroup")).unwrap_or_default();
    let Some((unit, manager)) = unit_of(&cgroup) else {
        return Owner::ByHand;
    };
    // Another user's systemd is out of reach.
    if unit.user && manager != my_uid() {
        return Owner::ByHand;
    }
    if show(&unit).is_none_or(|state| state.main_pid != pid) {
        return Owner::ByHand;
    }
    if !unit.user && my_uid() != Some(0) {
        return Owner::NeedsRoot(unit);
    }
    Owner::Unit(unit)
}

impl Host for System {
    fn servers(&self, binary: &Path) -> Vec<Server> {
        let file = fs::metadata(binary).ok().map(|m| (m.dev(), m.ino()));
        // What a server started from a file that was replaced since points at.
        let replaced = format!("{} (deleted)", binary.display());
        let mut pids: Vec<u32> = fs::read_dir("/proc")
            .into_iter()
            .flatten()
            .filter_map(|entry| entry.ok()?.file_name().to_str()?.parse().ok())
            .filter(|pid| *pid != std::process::id())
            .collect();
        pids.sort_unstable();
        pids.into_iter()
            .filter_map(|pid| {
                // Another user's processes cannot be looked at, except by root.
                let exe = format!("/proc/{pid}/exe");
                let same = fs::metadata(&exe).ok().map(|m| (m.dev(), m.ino())) == file
                    || fs::read_link(&exe).is_ok_and(|to| to.as_os_str() == replaced.as_str());
                if !same {
                    return None;
                }
                let cmdline = fs::read(format!("/proc/{pid}/cmdline")).ok()?;
                let (bind, port) = crate::cli::served_at(&arguments(&cmdline))?;
                Some(Server {
                    pid,
                    address: SocketAddr::new(reach(bind), port),
                    // With a port picked at start there is nothing to ask for
                    // its health.
                    owner: if port == 0 { Owner::ByHand } else { owner(pid) },
                })
            })
            .collect()
    }

    async fn restart(&self, unit: &Unit) -> Result<(), String> {
        let run = async |verb: &str| {
            let out = Command::from(systemctl(unit))
                .args([verb, &unit.name])
                .output()
                .await
                .map_err(|e| format!("systemctl: {e}"))?;
            if out.status.success() {
                return Ok(());
            }
            let said = String::from_utf8_lossy(&out.stderr);
            Err(crate::fetch::loggable(said.as_bytes(), 300))
        };
        // A unit that failed too often is not started again until this.
        let _ = run("reset-failed").await;
        run("restart").await
    }

    fn state(&self, unit: &Unit) -> UnitState {
        show(unit).unwrap_or_default()
    }

    async fn probe(&self, address: SocketAddr) -> Probe {
        crate::fetch::install_crypto();
        let Ok(client) = reqwest::Client::builder()
            .no_proxy()
            .timeout(PROBE_TIMEOUT)
            .build()
        else {
            return Probe::Unhealthy;
        };
        let answer = client
            .get(format!("http://{address}{HEALTH_PATH}"))
            .send()
            .await;
        match answer {
            Ok(response) if response.status().is_success() => sha_in(response)
                .await
                .map_or(Probe::Unhealthy, Probe::Healthy),
            Ok(_) => Probe::Unhealthy,
            Err(e) if refused(&e) => Probe::Refused,
            Err(e) if e.is_timeout() => Probe::Busy,
            Err(_) => Probe::Unhealthy,
        }
    }

    async fn pause(&self, time: Duration) {
        tokio::time::sleep(time).await;
    }

    fn now(&self) -> Duration {
        self.started.elapsed()
    }
}

/// Whether nothing accepted the connection.
fn refused(error: &reqwest::Error) -> bool {
    let mut cause = std::error::Error::source(error);
    while let Some(e) = cause {
        if let Some(io) = e.downcast_ref::<std::io::Error>() {
            return io.kind() == ErrorKind::ConnectionRefused;
        }
        cause = e.source();
    }
    false
}

/// The sha a health answer names.
async fn sha_in(response: reqwest::Response) -> Option<String> {
    let body = response.bytes().await.ok()?;
    let body: serde_json::Value = serde_json::from_slice(&body).ok()?;
    Some(body.get("sha")?.as_str()?.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unit(name: &str, user: bool) -> Unit {
        Unit {
            name: name.into(),
            user,
        }
    }

    #[test]
    fn a_cgroup_names_the_unit_and_whose_it_is() {
        for (cgroup, expected) in [
            (
                "0::/system.slice/zirkular.service\n",
                Some((unit("zirkular.service", false), None)),
            ),
            (
                "0::/user.slice/user-1000.slice/user@1000.service/app.slice/zirkular.service\n",
                Some((unit("zirkular.service", true), Some(1000))),
            ),
            (
                "4:memory:/\n1:name=systemd:/system.slice/zirkular@acme.service\n",
                Some((unit("zirkular@acme.service", false), None)),
            ),
            // A shell in a user's session, and a server outside systemd.
            (
                "0::/user.slice/user-1000.slice/user@1000.service/app.slice/app-term.scope\n",
                None,
            ),
            ("0::/user.slice/user-1000.slice/session-2.scope\n", None),
            ("0::/\n", None),
        ] {
            assert_eq!(unit_of(cgroup), expected, "{cgroup}");
        }
    }

    #[test]
    fn a_serve_command_line_says_where_the_server_listens() {
        let at = |cmdline: &str| {
            let cmdline = cmdline.replace(' ', "\0") + "\0";
            crate::cli::served_at(&arguments(cmdline.as_bytes()))
                .map(|(bind, port)| SocketAddr::new(reach(bind), port).to_string())
        };
        assert_eq!(at("zirkular serve").as_deref(), Some("127.0.0.1:7780"));
        assert_eq!(
            at("/opt/zirkular --home /data serve --port=7801 --bind 0.0.0.0").as_deref(),
            Some("127.0.0.1:7801")
        );
        assert_eq!(
            at("zirkular serve --bind :: --port 7802").as_deref(),
            Some("[::1]:7802")
        );
        assert_eq!(at("zirkular update"), None);
        assert_eq!(at("zirkular doctor"), None);
    }
}
