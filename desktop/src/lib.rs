//! A window on one Zirkular server. The page comes from the server; this crate
//! picks the address, keeps the window on it, sends other links out, shows
//! notifications and gives the page the top of the window. The chosen server's
//! pages get the commands for those last two and no other: see `grant` and
//! `capabilities/local.json`.

mod address;
mod answer;
mod downloads;
mod links;
mod menu;
mod notifications;
mod saved;
mod topbar;
#[cfg(any(test, in_app_updates))]
mod updates;

use std::{
    collections::HashSet,
    path::PathBuf,
    sync::{Mutex, MutexGuard},
};

use serde::Serialize;
use tauri::{
    ipc::CapabilityBuilder,
    utils::config::BackgroundThrottlingPolicy,
    webview::{DownloadEvent, NewWindowResponse},
    AppHandle, Manager, RunEvent, Runtime, Url, WebviewUrl, WebviewWindow, WebviewWindowBuilder,
};
use tauri_plugin_window_state::StateFlags;

use links::{NewWindow, Place};
use notifications::Notifications;
use topbar::{Top, TopBar};

const MAIN_WINDOW: &str = "main";
const LOCAL_PAGE: &str = "index.html";
/// Where `LOCAL_PAGE` is served on macOS and Linux.
const LOCAL_URL: &str = "tauri://localhost/index.html";
const LINKS_SCRIPT: &str = include_str!("links.js");
const WINDOW_SIZE: (f64, f64) = (1200.0, 800.0);
/// Narrow enough for the web app's phone layout.
const WINDOW_MIN_SIZE: (f64, f64) = (390.0, 500.0);
/// Where the close button goes on a Mac: the buttons sit in the middle of the
/// page's 42 px bar. Matches the room that web/src/styles/frame.css leaves them.
#[cfg(target_os = "macos")]
const WINDOW_BUTTONS: (f64, f64) = (14.0, 21.0);

#[derive(Default)]
struct Shell {
    view: Mutex<View>,
}

#[derive(Default)]
struct View {
    /// The server in the window; `None` while a local page is.
    server: Option<Url>,
    /// The local page opens on the address form.
    change: bool,
    /// Counts "Change server…", so that a slow answer does not take the window back.
    turn: u64,
    /// The servers a capability was added for, as URL patterns.
    granted: HashSet<String>,
}

impl View {
    fn place(&self) -> Place<'_> {
        self.server.as_ref().map_or(Place::Local, Place::Server)
    }
}

fn lock<R: Runtime>(app: &AppHandle<R>) -> MutexGuard<'_, View> {
    let shell = app.state::<Shell>().inner();
    shell.view.lock().expect("the view lock is poisoned")
}

fn config_dir<R: Runtime>(app: &AppHandle<R>) -> Result<PathBuf, String> {
    app.path()
        .app_config_dir()
        .map_err(|e| format!("Cannot find the settings folder: {e}."))
}

/// Lets the server's pages call the notification and window commands. It cannot
/// be taken back: each command also checks that the server is still the chosen one.
fn grant<R: Runtime>(app: &AppHandle<R>, server: &Url) -> tauri::Result<()> {
    let pattern = links::remote_pattern(server);
    if !lock(app).granted.insert(pattern.clone()) {
        return Ok(());
    }
    let capability = CapabilityBuilder::new(format!("server {pattern}"))
        .local(false)
        .remote(pattern)
        .window(MAIN_WINDOW);
    let capability = notifications::PERMISSIONS
        .into_iter()
        .chain(topbar::PERMISSIONS)
        .fold(capability, CapabilityBuilder::permission);
    app.add_capability(capability)
}

/// Puts the server in the window, unless "Change server…" was chosen since `turn`.
fn show<R: Runtime>(app: &AppHandle<R>, turn: u64, server: Url) -> Result<(), String> {
    {
        let mut view = lock(app);
        if view.turn != turn {
            return Ok(());
        }
        view.server = Some(server.clone());
        view.change = false;
    }
    if let Err(e) = grant(app, &server) {
        // The server is usable without them: its pages keep the window as it is.
        eprintln!("notifications and the top bar are not available to this server: {e}");
    }
    navigate(app, server).map_err(|e| format!("Cannot open the server: {e}."))
}

fn navigate<R: Runtime>(app: &AppHandle<R>, url: Url) -> tauri::Result<()> {
    match app.get_webview_window(MAIN_WINDOW) {
        Some(window) => window.navigate(url),
        None => Ok(()),
    }
}

/// The address form, from the menu or from the chosen server's page. Nothing is
/// changed until someone types an address and it answers.
fn change_server<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    {
        let mut view = lock(app);
        view.server = None;
        view.change = true;
        view.turn += 1;
    }
    app.state::<Notifications>().clear_all();
    topbar::set_top(app, topbar::LOCAL_TOP);
    navigate(app, Url::parse(LOCAL_URL).expect("LOCAL_URL is a URL"))
}

/// What the local page starts with.
#[derive(Serialize)]
struct Screen {
    address: Option<String>,
    change: bool,
}

#[tauri::command]
fn screen(app: AppHandle) -> Result<Screen, String> {
    let saved = saved::load(&config_dir(&app)?);
    let change = lock(&app).change;
    // The address form, not the wait for a saved server.
    if change || saved.is_none() {
        topbar::set_top(&app, topbar::LOCAL_TOP);
    }
    Ok(Screen {
        address: saved.map(|server| server.origin().ascii_serialization()),
        change,
    })
}

/// Opens the saved server if it answers.
#[tauri::command]
async fn connect(app: AppHandle) -> Result<(), String> {
    let turn = lock(&app).turn;
    let server = saved::load(&config_dir(&app)?).ok_or("No server is saved.")?;
    if let Err(e) = answer::ask(&server).await {
        topbar::set_top(&app, topbar::LOCAL_TOP);
        return Err(e.to_string());
    }
    show(&app, turn, server)
}

/// Checks what was typed, saves it and opens it.
#[tauri::command]
async fn use_server(app: AppHandle, address: String) -> Result<(), String> {
    let turn = lock(&app).turn;
    let server = address::server_origin(&address).map_err(|e| e.to_string())?;
    answer::ask(&server).await.map_err(|e| e.to_string())?;
    saved::save(&config_dir(&app)?, &server)
        .map_err(|e| format!("Cannot save the address: {e}."))?;
    show(&app, turn, server)
}

/// `target="_blank"` and `window.open`: the server stays in this window, other
/// sites and mail go to the default app. No second window is ever made.
fn open_new<R: Runtime>(app: &AppHandle<R>, url: Url) {
    let action = links::new_window(lock(app).place(), &url);
    match action {
        NewWindow::InApp => {
            // Not from inside the webview's own callback.
            let app = app.clone();
            tauri::async_runtime::spawn(async move {
                if let Err(e) = navigate(&app, url) {
                    eprintln!("cannot open a link: {e}");
                }
            });
        }
        NewWindow::External => {
            if let Err(e) = tauri_plugin_opener::open_url(url.as_str(), None::<&str>) {
                eprintln!("cannot open a link in the default app: {e}");
            }
        }
        NewWindow::Refuse => {}
    }
}

fn open_window<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<WebviewWindow<R>> {
    let (navigation, new_window, download) = (app.clone(), app.clone(), app.clone());
    let loads = app.clone();
    let builder = WebviewWindowBuilder::new(app, MAIN_WINDOW, WebviewUrl::App(LOCAL_PAGE.into()))
        .title("Zirkular")
        .inner_size(WINDOW_SIZE.0, WINDOW_SIZE.1)
        .min_inner_size(WINDOW_MIN_SIZE.0, WINDOW_MIN_SIZE.1)
        // Tauri's own handler would swallow files dropped on the editor.
        .disable_drag_drop_handler()
        // macOS 14 and later: a hidden page keeps following what needs you.
        .background_throttling(BackgroundThrottlingPolicy::Disabled)
        .initialization_script(topbar::offer_script(
            &app.package_info().version.to_string(),
        ))
        .initialization_script(LINKS_SCRIPT)
        .on_page_load(move |_window, load| topbar::page_load(&loads, load.event(), load.url()))
        .on_navigation(move |url| links::may_navigate(lock(&navigation).place(), url))
        .on_new_window(move |url, _features| {
            open_new(&new_window, url);
            NewWindowResponse::Deny
        })
        .on_download(move |_webview, event| match event {
            DownloadEvent::Requested {
                url,
                destination: proposed,
            } => {
                let allowed = links::may_download(lock(&download).place(), &url);
                if allowed {
                    place_download(&download, proposed);
                }
                allowed
            }
            _ => true,
        });
    #[cfg(target_os = "macos")]
    let builder = builder
        .title_bar_style(tauri::TitleBarStyle::Overlay)
        .hidden_title(true)
        .traffic_light_position(tauri::LogicalPosition::new(
            WINDOW_BUTTONS.0,
            WINDOW_BUTTONS.1,
        ));
    builder.build()
}

fn place_download<R: Runtime>(app: &AppHandle<R>, proposed: &mut PathBuf) {
    // Without a home folder there is nowhere better than what was proposed.
    let Ok(home) = app.path().home_dir() else {
        return;
    };
    let system = app.path().download_dir().ok();
    *proposed = downloads::destination(proposed, system.as_deref(), &home, |path| path.exists());
    if let Some(folder) = proposed.parent() {
        // A folder that cannot be made fails the download itself.
        let _ = std::fs::create_dir_all(folder);
    }
}

fn focus<R: Runtime>(app: &AppHandle<R>) {
    if let Some(window) = app.get_webview_window(MAIN_WINDOW) {
        // Each of these may be refused by the system; try them all.
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

/// A click on a notification: the window to the front, then the page it is about.
fn open_notification<R: Runtime>(app: &AppHandle<R>, path: String, token: Option<String>) {
    let handle = app.clone();
    let done = app.run_on_main_thread(move || {
        let server = lock(&handle).server.clone();
        let window = handle.get_webview_window(MAIN_WINDOW);
        let (Some(server), Some(window)) = (server, window) else {
            return;
        };
        activate(&window, token);
        focus(&handle);
        let opened = server
            .join(&path)
            .map_err(|e| e.to_string())
            .and_then(|address| {
                let script = notifications::open_script(address.as_str(), &path);
                window.eval(script).map_err(|e| e.to_string())
            });
        if let Err(e) = opened {
            eprintln!("cannot open a notification: {e}");
        }
    });
    if let Err(e) = done {
        eprintln!("cannot open a notification: {e}");
    }
}

/// Wayland gives the focus only to who holds the token of the click.
#[cfg(target_os = "linux")]
fn activate<R: Runtime>(window: &WebviewWindow<R>, token: Option<String>) {
    use gtk::prelude::GtkWindowExt;
    let Ok(window) = window.gtk_window() else {
        return;
    };
    if let Some(token) = token {
        window.set_startup_id(&token);
    }
    // Tauri's `set_focus` does nothing for a window it still holds as minimized.
    window.present();
}

/// macOS activates the app of a clicked notification itself.
#[cfg(not(target_os = "linux"))]
fn activate<R: Runtime>(_window: &WebviewWindow<R>, _token: Option<String>) {}

fn on_menu<R: Runtime>(app: &AppHandle<R>, id: &str) {
    let window = app.get_webview_window(MAIN_WINDOW);
    let done = match (id, window) {
        (menu::CHANGE_SERVER, _) => change_server(app),
        (menu::BACK, Some(window)) => window.eval("history.back()"),
        (menu::FORWARD, Some(window)) => window.eval("history.forward()"),
        (menu::RELOAD, Some(window)) => window.reload(),
        #[cfg(in_app_updates)]
        (menu::CHECK_UPDATES, _) => {
            updates::check(app, true);
            Ok(())
        }
        (menu::QUIT, _) => {
            app.exit(0);
            Ok(())
        }
        _ => Ok(()),
    };
    if let Err(e) = done {
        eprintln!("menu {id}: {e}");
    }
}

pub fn run() {
    // What a browser would remember; not whether the window is visible or decorated.
    let remembered =
        StateFlags::SIZE | StateFlags::POSITION | StateFlags::MAXIMIZED | StateFlags::FULLSCREEN;
    // Before the app launches: see `Notifications::open`.
    let (notifications, inbox) = Notifications::open();
    let app = tauri::Builder::default()
        // First, so that a second start ends before it opens anything.
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            focus(app)
        }))
        .plugin(
            tauri_plugin_window_state::Builder::new()
                .with_state_flags(remembered)
                .build(),
        )
        .manage(Shell::default())
        .manage(TopBar::default())
        .manage(notifications)
        .invoke_handler(tauri::generate_handler![
            screen,
            connect,
            use_server,
            notifications::notifications_state,
            notifications::set_notifications,
            notifications::show_notification,
            notifications::clear_notification,
            notifications::notifications_up,
            topbar::use_top_bar,
            topbar::move_window,
            topbar::zoom_window,
            topbar::change_server
        ])
        .menu(menu::build)
        .on_menu_event(|app, event| on_menu(app, event.id().as_ref()))
        .setup(|app| {
            let handle = app.handle().clone();
            let on = config_dir(&handle).map_or(true, |dir| saved::notify(&dir));
            notifications::sweep_pictures(&handle);
            notifications::run(inbox, on, move |path, token| {
                open_notification(&handle, path, token)
            });
            let window = open_window(app.handle())?;
            // With a saved server the usual way is to its page, which has no use
            // for a menu bar: showing one first would make it flash.
            let saved = config_dir(app.handle())
                .ok()
                .and_then(|dir| saved::load(&dir));
            topbar::start(&window, saved.map_or(topbar::LOCAL_TOP, |_| Top::Page))?;
            #[cfg(in_app_updates)]
            updates::start(app.handle())?;
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("cannot start Zirkular");
    // Closing the only window ends the process, on macOS too.
    app.run(|app, event| match event {
        RunEvent::Exit => app.state::<Notifications>().clear_all_now(),
        #[cfg(target_os = "macos")]
        RunEvent::WindowEvent {
            event: tauri::WindowEvent::Resized(_),
            ..
        } => topbar::resized(app),
        _ => {}
    });
}
