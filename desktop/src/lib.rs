//! A window on one Zirkular server. The page comes from the server; this crate
//! picks the address, keeps the window on it and sends other links out. The
//! server's pages get no command: see `capabilities/local.json`.

mod address;
mod answer;
mod downloads;
mod links;
mod menu;
mod notifications;
mod saved;

use std::{
    path::PathBuf,
    sync::{Mutex, MutexGuard},
};

use serde::Serialize;
use tauri::{
    webview::{DownloadEvent, NewWindowResponse},
    AppHandle, Manager, Runtime, Url, WebviewUrl, WebviewWindow, WebviewWindowBuilder,
};
use tauri_plugin_window_state::StateFlags;

use links::{NewWindow, Place};

const MAIN_WINDOW: &str = "main";
const LOCAL_PAGE: &str = "index.html";
/// Where `LOCAL_PAGE` is served on macOS and Linux.
const LOCAL_URL: &str = "tauri://localhost/index.html";
const LINKS_SCRIPT: &str = include_str!("links.js");
const WINDOW_SIZE: (f64, f64) = (1200.0, 800.0);
/// Narrow enough for the web app's phone layout.
const WINDOW_MIN_SIZE: (f64, f64) = (390.0, 500.0);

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
    navigate(app, server).map_err(|e| format!("Cannot open the server: {e}."))
}

fn navigate<R: Runtime>(app: &AppHandle<R>, url: Url) -> tauri::Result<()> {
    match app.get_webview_window(MAIN_WINDOW) {
        Some(window) => window.navigate(url),
        None => Ok(()),
    }
}

/// The address form, from the menu. The server's pages can never get here themselves.
fn change_server<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    {
        let mut view = lock(app);
        view.server = None;
        view.change = true;
        view.turn += 1;
    }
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
    Ok(Screen {
        address: saved.map(|server| server.origin().ascii_serialization()),
        change: lock(&app).change,
    })
}

/// Opens the saved server if it answers.
#[tauri::command]
async fn connect(app: AppHandle) -> Result<(), String> {
    let turn = lock(&app).turn;
    let server = saved::load(&config_dir(&app)?).ok_or("No server is saved.")?;
    answer::ask(&server).await.map_err(|e| e.to_string())?;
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
    WebviewWindowBuilder::new(app, MAIN_WINDOW, WebviewUrl::App(LOCAL_PAGE.into()))
        .title("Zirkular")
        .inner_size(WINDOW_SIZE.0, WINDOW_SIZE.1)
        .min_inner_size(WINDOW_MIN_SIZE.0, WINDOW_MIN_SIZE.1)
        // Tauri's own handler would swallow files dropped on the editor.
        .disable_drag_drop_handler()
        .initialization_script(LINKS_SCRIPT)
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
        })
        .build()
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

fn on_menu<R: Runtime>(app: &AppHandle<R>, id: &str) {
    let window = app.get_webview_window(MAIN_WINDOW);
    let done = match (id, window) {
        (menu::CHANGE_SERVER, _) => change_server(app),
        (menu::BACK, Some(window)) => window.eval("history.back()"),
        (menu::RELOAD, Some(window)) => window.reload(),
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
    tauri::Builder::default()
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
        .invoke_handler(tauri::generate_handler![screen, connect, use_server])
        .menu(menu::build)
        .on_menu_event(|app, event| on_menu(app, event.id().as_ref()))
        .setup(|app| {
            open_window(app.handle())?;
            Ok(())
        })
        // Closing the only window ends the process, on macOS too.
        .run(tauri::generate_context!())
        .expect("cannot start Zirkular");
}
