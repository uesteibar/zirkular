//! The page's top bar as the window's title bar: the app gives the page the top of
//! its window, and keeps its own title bar or menu bar there for a server page that
//! does not draw one. `web/src/shell/appWindow.ts` is the other end.

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;

use std::{sync::Mutex, time::Duration};

use serde_json::{json, Value};
use tauri::{webview::PageLoadEvent, AppHandle, Manager, Runtime, Url, Webview, WebviewWindow};

#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(target_os = "macos")]
use macos as platform;

use crate::links;

/// The commands the chosen server's pages get for their window. Each is also named
/// in `build.rs`; `capabilities/local.json` gives two of them to the app's own pages.
pub const PERMISSIONS: [&str; 4] = [
    "allow-use-top-bar",
    "allow-move-window",
    "allow-zoom-window",
    "allow-change-server",
];
/// Matches `FULLSCREEN_EVENT` in web/src/shell/appWindow.ts.
const FULLSCREEN_EVENT: &str = "zirkular:fullscreen";
/// Matches the offer that appWindow.ts and ui/app.js read.
const OFFER: &str = "window.__ZIRKULAR_APP__";
/// The app's own releases, newest first: the page lists them beside the server's.
const CHANGELOG: &str = include_str!("../../changelog.json");
#[cfg(target_os = "macos")]
const OS: &str = "mac";
#[cfg(not(target_os = "macos"))]
const OS: &str = "linux";
/// A page claims its bar before it is loaded, but the call may arrive after.
const CLAIM_GRACE: Duration = Duration::from_secs(1);
const NOT_THIS_PAGE: &str = "The window is only for the app's own pages and the chosen server's.";

/// Who has the top of the window.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Top {
    /// The page: no title bar on a Mac, no menu bar on Linux.
    Page,
    /// The system, as any window has it.
    System,
}

/// What the app's own pages have: on a Mac they draw a strip under the window
/// buttons; on Linux the menu bar stays.
#[cfg(target_os = "macos")]
pub const LOCAL_TOP: Top = Top::Page;
#[cfg(not(target_os = "macos"))]
pub const LOCAL_TOP: Top = Top::System;

/// Which load of the window has said that it draws its own top bar.
#[derive(Default)]
pub struct Claim {
    load: u64,
    claimed: bool,
}

impl Claim {
    /// A new page is in the window: it has claimed nothing.
    pub fn begin(&mut self) {
        self.load += 1;
        self.claimed = false;
    }

    pub fn claim(&mut self) {
        self.claimed = true;
    }

    pub fn load(&self) -> u64 {
        self.load
    }

    /// Whether `load` is still the page in the window, and it has not claimed.
    pub fn unclaimed(&self, load: u64) -> bool {
        self.load == load && !self.claimed
    }
}

#[derive(Default)]
pub struct TopBar(Mutex<State>);

#[derive(Default)]
struct State {
    claim: Claim,
    fullscreen: bool,
}

fn state<R: Runtime>(app: &AppHandle<R>) -> std::sync::MutexGuard<'_, State> {
    let bar = app.state::<TopBar>().inner();
    bar.0.lock().expect("the top bar lock is poisoned")
}

/// What every page of the window starts with, before any script of its own.
pub fn offer_script(version: &str) -> String {
    let changelog: Value = serde_json::from_str(CHANGELOG).expect("changelog.json is JSON");
    let offer = json!({
        "topBar": 1,
        "os": OS,
        "fullscreen": false,
        "version": version,
        "releases": changelog["releases"],
    });
    format!("{OFFER} = {offer};")
}

/// The offer's `fullscreen` as it is now, for a page that is there.
fn set_fullscreen_script(on: bool) -> String {
    format!("if ({OFFER}) {OFFER}.fullscreen = {on};")
}

fn fullscreen_event_script(on: bool) -> String {
    format!(
        "{}window.dispatchEvent(new CustomEvent('{FULLSCREEN_EVENT}', {{ detail: {on} }}));",
        set_fullscreen_script(on)
    )
}

/// Gives the top of the window to the page or back to the system.
pub fn set_top<R: Runtime>(app: &AppHandle<R>, top: Top) {
    let Some(window) = app.get_webview_window(crate::MAIN_WINDOW) else {
        return;
    };
    if let Err(e) = platform::set_top(&window, top) {
        eprintln!("cannot change the top of the window: {e}");
    }
}

/// The window exists and nothing is drawn yet.
pub fn start<R: Runtime>(window: &WebviewWindow<R>, top: Top) -> tauri::Result<()> {
    platform::set_top(window, top)?;
    #[cfg(target_os = "linux")]
    platform::hold_keys(window)?;
    platform::watch_fullscreen(window)
}

/// A server page that is loaded and has not claimed its bar is one from before
/// there was one: the system takes the top back.
pub fn page_load<R: Runtime>(app: &AppHandle<R>, event: PageLoadEvent, url: &Url) {
    match event {
        PageLoadEvent::Started => state(app).claim.begin(),
        PageLoadEvent::Finished => {
            if links::is_local(url) {
                return;
            }
            let load = state(app).claim.load();
            let app = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(CLAIM_GRACE);
                let handle = app.clone();
                let done = app.run_on_main_thread(move || {
                    // Not once "Change server…" has taken the window elsewhere.
                    let remote = crate::lock(&handle).server.is_some();
                    if remote && state(&handle).claim.unclaimed(load) {
                        set_top(&handle, Top::System);
                    }
                });
                if let Err(e) = done {
                    eprintln!("cannot change the top of the window: {e}");
                }
            });
        }
    }
}

/// The window went into full screen or out of it, by whichever way.
fn turned<R: Runtime>(window: &WebviewWindow<R>, on: bool) {
    if std::mem::replace(&mut state(window.app_handle()).fullscreen, on) == on {
        return;
    }
    // For the pages to come, then for the one that is there.
    let done = platform::add_script(window, set_fullscreen_script(on))
        .and_then(|()| window.eval(fullscreen_event_script(on)));
    if let Err(e) = done {
        eprintln!("cannot tell the page about full screen: {e}");
    }
}

/// macOS says full screen through the size of the window. Linux has a signal for it.
#[cfg(target_os = "macos")]
pub fn resized<R: Runtime>(app: &AppHandle<R>) {
    if let Some(window) = app.get_webview_window(crate::MAIN_WINDOW) {
        match window.is_fullscreen() {
            Ok(on) => turned(&window, on),
            Err(e) => eprintln!("cannot tell the page about full screen: {e}"),
        }
    }
}

fn from_the_chosen<R: Runtime>(
    webview: &Webview<R>,
    may: fn(Option<&Url>, &Url) -> bool,
) -> Result<(), String> {
    let page = webview.url().map_err(|e| e.to_string())?;
    let server = crate::lock(webview.app_handle()).server.clone();
    may(server.as_ref(), &page)
        .then_some(())
        .ok_or_else(|| NOT_THIS_PAGE.into())
}

/// The page draws its own top bar.
#[tauri::command]
pub async fn use_top_bar<R: Runtime>(webview: Webview<R>) -> Result<(), String> {
    from_the_chosen(&webview, links::may_notify)?;
    let app = webview.app_handle();
    state(app).claim.claim();
    set_top(app, Top::Page);
    Ok(())
}

/// The pointer went down on the bar and moved: the window goes with it.
#[tauri::command]
pub async fn move_window<R: Runtime>(webview: Webview<R>) -> Result<(), String> {
    from_the_chosen(&webview, links::may_hold_window)?;
    webview.window().start_dragging().map_err(|e| e.to_string())
}

/// A double click on the bar, as on a title bar.
#[tauri::command]
pub async fn zoom_window<R: Runtime>(webview: Webview<R>) -> Result<(), String> {
    from_the_chosen(&webview, links::may_hold_window)?;
    let window = webview.window();
    let done = if window.is_maximized().map_err(|e| e.to_string())? {
        window.unmaximize()
    } else {
        window.maximize()
    };
    done.map_err(|e| e.to_string())
}

/// Only opens the address form, as the menu item does: it changes nothing by itself.
#[tauri::command]
pub async fn change_server<R: Runtime>(webview: Webview<R>) -> Result<(), String> {
    from_the_chosen(&webview, links::may_notify)?;
    crate::change_server(webview.app_handle()).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn loaded(claim: &mut Claim) -> u64 {
        claim.begin();
        claim.load()
    }

    #[test]
    fn the_page_is_given_the_apps_version_and_its_changelog() {
        let script = offer_script("1.2.3");
        let offer = script
            .strip_prefix("window.__ZIRKULAR_APP__ = ")
            .and_then(|script| script.strip_suffix(';'))
            .expect("one assignment to the offer");
        let offer: serde_json::Value = serde_json::from_str(offer).expect("a plain object");
        let listed: serde_json::Value =
            serde_json::from_str(include_str!("../../changelog.json")).unwrap();
        assert_eq!(offer["version"], "1.2.3");
        assert_eq!(offer["releases"], listed["releases"]);
        assert_eq!(offer["topBar"], 1);
        assert_eq!(offer["os"], OS);
        assert_eq!(offer["fullscreen"], false);
    }

    #[test]
    fn a_page_that_says_nothing_leaves_the_window_its_top() {
        let mut claim = Claim::default();
        let old = loaded(&mut claim);
        assert!(claim.unclaimed(old));
    }

    #[test]
    fn a_page_that_claims_keeps_it() {
        let mut claim = Claim::default();
        let new = loaded(&mut claim);
        claim.claim();
        assert!(!claim.unclaimed(new));
    }

    #[test]
    fn a_reload_asks_again_and_the_load_before_it_is_over() {
        let mut claim = Claim::default();
        let first = loaded(&mut claim);
        claim.claim();
        let again = loaded(&mut claim);
        assert!(claim.unclaimed(again));
        assert!(!claim.unclaimed(first));
    }
}
