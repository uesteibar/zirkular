//! Whether a newer release than this server is out, for the line the web app
//! shows to whoever runs it. Kept in memory: a restart asks again.

use std::sync::Mutex;

use serde::Serialize;

use crate::changelog::{self, Entry};
use crate::releases::{self, Channel, Release, Source};

/// Set to 0, the server never asks.
pub const CHECK_ENV: &str = "ZIRKULAR_UPDATE_CHECK";

/// The build that is running.
#[derive(Debug, Clone)]
pub struct Build {
    /// None for a build from source.
    pub channel: Option<Channel>,
    pub version: String,
    pub number: Option<u64>,
    /// The container image, which is updated by pulling a new one.
    pub container: bool,
}

#[derive(Debug, Serialize)]
pub struct Notice {
    pub current: String,
    pub newest: String,
    pub notes: Option<String>,
    pub command: &'static str,
    /// What the releases after the running one bring, newest first.
    pub releases: Vec<Entry>,
}

#[derive(Debug)]
pub struct Updates {
    current: String,
    number: u64,
    command: &'static str,
    source: Source,
    /// The last good answer.
    found: Mutex<Option<Release>>,
}

impl Updates {
    /// None, so that nothing is ever asked, for a build that is no release and
    /// when `setting`, the value of `CHECK_ENV`, is 0.
    pub fn new(build: Build, source: Source, setting: Option<&str>) -> Option<Updates> {
        if build.channel != Some(Channel::Release) || setting == Some("0") {
            return None;
        }
        Some(Updates {
            number: build.number?,
            current: build.version,
            command: if build.container {
                crate::update::COMPOSE_UPDATE
            } else {
                crate::update::UPDATE
            },
            source,
            found: Mutex::default(),
        })
    }

    pub(crate) async fn check(&self) {
        match releases::newest(&self.source, Channel::Release).await {
            Ok(Some(release)) => {
                *self.found.lock().unwrap_or_else(|e| e.into_inner()) = Some(release)
            }
            Ok(None) => tracing::debug!("the release channel has no build"),
            Err(e) => tracing::debug!("looking for a newer release failed: {e}"),
        }
    }

    pub(crate) fn notice(&self) -> Option<Notice> {
        let found = self.found.lock().unwrap_or_else(|e| e.into_inner());
        let newest = found.as_ref().filter(|r| r.build > self.number)?;
        Some(Notice {
            current: self.current.clone(),
            newest: newest.version.clone(),
            notes: newest.notes.clone(),
            command: self.command,
            releases: changelog::newer_than(&newest.releases, &self.current),
        })
    }
}
