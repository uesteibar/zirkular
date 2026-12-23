//! The menu bar. On Linux it sits in the window; on macOS at the top of the screen.

use tauri::{
    menu::{Menu, MenuBuilder, MenuItem, MenuItemBuilder, SubmenuBuilder},
    AppHandle, Runtime,
};

pub const CHANGE_SERVER: &str = "change-server";
pub const BACK: &str = "back";
pub const FORWARD: &str = "forward";
pub const RELOAD: &str = "reload";
pub const QUIT: &str = "quit";
#[cfg(in_app_updates)]
pub const CHECK_UPDATES: &str = "check-updates";

/// A key of the Linux menu, as the menu writes it and as GTK does. The window holds
/// these too (`topbar::linux`), for when the menu bar is hidden.
#[cfg(not(target_os = "macos"))]
pub struct Key {
    pub item: &'static str,
    menu: &'static str,
    pub gtk: &'static str,
}

#[cfg(not(target_os = "macos"))]
const BACK_KEY: Key = Key {
    item: BACK,
    menu: "Alt+Left",
    gtk: "<Alt>Left",
};
#[cfg(not(target_os = "macos"))]
const RELOAD_KEY: Key = Key {
    item: RELOAD,
    menu: "Ctrl+R",
    gtk: "<Primary>r",
};
#[cfg(not(target_os = "macos"))]
const QUIT_KEY: Key = Key {
    item: QUIT,
    menu: "Ctrl+Q",
    gtk: "<Primary>q",
};
#[cfg(not(target_os = "macos"))]
pub const KEYS: [Key; 3] = [BACK_KEY, RELOAD_KEY, QUIT_KEY];

fn item<R: Runtime>(
    app: &AppHandle<R>,
    id: &str,
    label: &str,
    keys: Option<&str>,
) -> tauri::Result<MenuItem<R>> {
    let item = MenuItemBuilder::with_id(id, label);
    match keys {
        Some(keys) => item.accelerator(keys),
        None => item,
    }
    .build(app)
}

#[cfg(target_os = "macos")]
pub fn build<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<Menu<R>> {
    let zirkular = SubmenuBuilder::new(app, "Zirkular").about(None);
    #[cfg(in_app_updates)]
    let zirkular = zirkular.item(&item(app, CHECK_UPDATES, "Check for updates…", None)?);
    let zirkular = zirkular
        .separator()
        .item(&item(app, CHANGE_SERVER, "Change server…", None)?)
        .separator()
        .hide()
        .hide_others()
        .show_all()
        .separator()
        // Not the system's Quit: ours leaves through the event loop, which saves the window.
        .item(&item(app, QUIT, "Quit Zirkular", Some("Cmd+Q"))?)
        .build()?;
    // Without an Edit menu the webview gets no copy and paste shortcuts.
    let edit = SubmenuBuilder::new(app, "Edit")
        .undo()
        .redo()
        .separator()
        .cut()
        .copy()
        .paste()
        .select_all()
        .build()?;
    let view = SubmenuBuilder::new(app, "View")
        .item(&item(app, BACK, "Back", Some("Cmd+["))?)
        .item(&item(app, FORWARD, "Forward", Some("Cmd+]"))?)
        .item(&item(app, RELOAD, "Reload", Some("Cmd+R"))?)
        .build()?;
    let window = SubmenuBuilder::new(app, "Window")
        .minimize()
        .maximize()
        .close_window()
        .build()?;
    MenuBuilder::new(app)
        .items(&[&zirkular, &edit, &view, &window])
        .build()
}

/// One menu. Copy and paste need none here: the webview handles the keys.
#[cfg(not(target_os = "macos"))]
pub fn build<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<Menu<R>> {
    let zirkular = SubmenuBuilder::new(app, "Zirkular")
        .item(&item(app, CHANGE_SERVER, "Change server…", None)?)
        .separator()
        .item(&item(app, BACK, "Back", Some(BACK_KEY.menu))?)
        .item(&item(app, RELOAD, "Reload", Some(RELOAD_KEY.menu))?)
        .separator()
        .item(&item(app, QUIT, "Quit", Some(QUIT_KEY.menu))?)
        .build()?;
    MenuBuilder::new(app).item(&zirkular).build()
}
