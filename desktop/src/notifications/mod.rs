//! System notifications for what needs you. The signed-in page holds the
//! server's stream and hands each message here; this side shows and clears.
//! One thread owns what is up, so the page's calls and the system's reports are
//! handled in the order they came, away from the window's thread.

mod center;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
mod message;
mod picture;

use std::{
    collections::HashSet,
    path::PathBuf,
    sync::mpsc::{self, Receiver, Sender},
    time::Duration,
};

use tauri::{AppHandle, Manager, Runtime, State, Webview};

use center::{Center, Desktop, Status};
pub use message::open_script;
use message::{Key, Named, Note, Show};

use crate::{links, saved};

#[cfg(target_os = "linux")]
use linux::Dbus as Platform;
#[cfg(target_os = "macos")]
use macos::UserNotifications as Platform;

type Id = <Platform as Desktop>::Id;

/// The commands the chosen server's pages get, and no other. Each is also named
/// in `build.rs`.
pub const PERMISSIONS: [&str; 5] = [
    "allow-notifications-state",
    "allow-set-notifications",
    "allow-show-notification",
    "allow-clear-notification",
    "allow-notifications-up",
];
const ANSWER_TIMEOUT: Duration = Duration::from_secs(10);
/// How long quitting waits for the notifications to come down.
const QUIT_TIMEOUT: Duration = Duration::from_secs(2);
const NOT_THIS_PAGE: &str = "Notifications are only for the chosen server's pages.";
const NOT_A_NOTIFICATION: &str = "That is not a notification.";
const NO_ANSWER: &str = "The system's notifications do not answer.";

/// What the system reports about a notification.
#[cfg_attr(target_os = "macos", allow(dead_code))]
pub enum Event<Id> {
    /// `token` lets the window take the focus on Wayland.
    Clicked {
        id: Id,
        token: Option<String>,
    },
    Closed(Id),
    /// The service went away with all it showed.
    Restarted,
}

enum Ask {
    Status(Sender<Status>),
    Set(bool, Sender<Status>),
    Show(Note),
    Clear(Key),
    Keep(HashSet<Key>),
    ClearAll(Sender<()>),
    System(Event<Id>),
}

/// The way to the thread that shows notifications.
pub struct Notifications(Sender<Ask>);

/// What that thread starts with.
pub struct Inbox(Platform, Receiver<Ask>);

impl Notifications {
    /// Hooks into the system. macOS wants this before the app has finished
    /// launching.
    pub fn open() -> (Self, Inbox) {
        let (sender, asks) = mpsc::channel();
        let system = sender.clone();
        let desk = Platform::start(move |event| {
            // Fails only when the app is leaving.
            let _ = system.send(Ask::System(event));
        });
        (Self(sender), Inbox(desk, asks))
    }

    fn send(&self, ask: Ask) {
        if self.0.send(ask).is_err() {
            eprintln!("notifications: the thread that shows them has stopped");
        }
    }

    /// Takes down all of them, without waiting.
    pub fn clear_all(&self) {
        self.send(Ask::ClearAll(mpsc::channel().0));
    }

    /// Takes down all of them before the process ends.
    pub fn clear_all_now(&self) {
        let (done, cleared) = mpsc::channel();
        self.send(Ask::ClearAll(done));
        // A service that hangs does not hold up quitting.
        let _ = cleared.recv_timeout(QUIT_TIMEOUT);
    }

    async fn answer(&self, ask: impl FnOnce(Sender<Status>) -> Ask) -> Result<Status, String> {
        let (reply, answer) = mpsc::channel();
        self.send(ask(reply));
        tauri::async_runtime::spawn_blocking(move || answer.recv_timeout(ANSWER_TIMEOUT))
            .await
            .ok()
            .and_then(Result::ok)
            .ok_or_else(|| NO_ANSWER.into())
    }
}

/// Where the pictures of what is up are kept.
const PICTURES: &str = "notification-pictures";

fn pictures<R: Runtime>(app: &AppHandle<R>) -> Option<PathBuf> {
    Some(app.path().app_cache_dir().ok()?.join(PICTURES))
}

/// Removes the pictures an earlier run left. Only once this is known to be the
/// one running app.
pub fn sweep_pictures<R: Runtime>(app: &AppHandle<R>) {
    if let Some(dir) = pictures(app) {
        picture::sweep(&dir);
    }
}

/// Starts the thread. `open` brings the window to a clicked notification's page.
pub fn run(inbox: Inbox, on: bool, open: impl Fn(String, Option<String>) + Send + 'static) {
    let Inbox(desk, asks) = inbox;
    std::thread::spawn(move || {
        let mut center = Center::new(desk, on);
        for ask in asks {
            match ask {
                Ask::Status(reply) => {
                    let _ = reply.send(center.status());
                }
                Ask::Set(on, reply) => {
                    center.set(on);
                    let _ = reply.send(center.status());
                }
                Ask::Show(note) => {
                    if let Err(e) = center.show(note) {
                        eprintln!("notifications: cannot show one: {e}");
                    }
                }
                Ask::Clear(key) => center.clear(&key),
                Ask::Keep(keys) => center.keep(&keys),
                Ask::ClearAll(done) => {
                    center.clear_all();
                    let _ = done.send(());
                }
                Ask::System(Event::Clicked { id, token }) => {
                    if let Some(path) = center.path(&id) {
                        open(path.to_string(), token);
                    }
                }
                Ask::System(Event::Closed(id)) => center.closed(&id),
                Ask::System(Event::Restarted) => center.forget_all(),
            }
        }
    });
}

/// The capability that grants these commands cannot be taken back, so each asks
/// who is calling.
fn from_the_server<R: Runtime>(webview: &Webview<R>) -> Result<(), String> {
    let page = webview.url().map_err(|e| e.to_string())?;
    let server = crate::lock(webview.app_handle()).server.clone();
    links::may_notify(server.as_ref(), &page)
        .then_some(())
        .ok_or_else(|| NOT_THIS_PAGE.into())
}

/// macOS asks the person once; this waits for the answer for a while.
async fn ask_permission() {
    #[cfg(target_os = "macos")]
    let _ = tauri::async_runtime::spawn_blocking(macos::ask).await;
}

#[tauri::command]
pub async fn notifications_state(
    webview: Webview,
    notifications: State<'_, Notifications>,
) -> Result<Status, String> {
    from_the_server(&webview)?;
    if saved::notify(&crate::config_dir(webview.app_handle())?) {
        ask_permission().await;
    }
    notifications.answer(Ask::Status).await
}

#[tauri::command]
pub async fn set_notifications(
    webview: Webview,
    notifications: State<'_, Notifications>,
    on: bool,
) -> Result<Status, String> {
    from_the_server(&webview)?;
    saved::save_notify(&crate::config_dir(webview.app_handle())?, on)
        .map_err(|e| format!("Cannot save the choice: {e}."))?;
    if on {
        ask_permission().await;
    }
    notifications.answer(|reply| Ask::Set(on, reply)).await
}

#[tauri::command]
pub fn show_notification(
    webview: Webview,
    notifications: State<'_, Notifications>,
    message: Show,
    // Any value: a bad picture costs the picture, never the notification.
    picture: Option<serde_json::Value>,
) -> Result<(), String> {
    from_the_server(&webview)?;
    let mut note = message.note().ok_or(NOT_A_NOTIFICATION)?;
    note.picture = picture
        .as_ref()
        .and_then(|uri| uri.as_str())
        .zip(pictures(webview.app_handle()))
        .and_then(|(uri, dir)| picture::save(&dir, uri));
    notifications.send(Ask::Show(note));
    Ok(())
}

#[tauri::command]
pub fn clear_notification(
    webview: Webview,
    notifications: State<'_, Notifications>,
    workspace: String,
    issue: String,
) -> Result<(), String> {
    from_the_server(&webview)?;
    let key = Key::new(&workspace, &issue).ok_or(NOT_A_NOTIFICATION)?;
    notifications.send(Ask::Clear(key));
    Ok(())
}

/// "These are up": the rest come down.
#[tauri::command]
pub fn notifications_up(
    webview: Webview,
    notifications: State<'_, Notifications>,
    issues: Vec<Named>,
) -> Result<(), String> {
    from_the_server(&webview)?;
    let keys = issues
        .iter()
        .filter_map(|named| Key::new(&named.workspace, &named.issue))
        .collect();
    notifications.send(Ask::Keep(keys));
    Ok(())
}
