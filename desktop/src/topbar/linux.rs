//! GTK: the menu bar, its keys, full screen and the script a page starts with.

use gtk::{gdk::WindowState, glib::Propagation, prelude::*};
use tauri::{Manager, Runtime, WebviewWindow};
use webkit2gtk::{
    UserContentInjectedFrames, UserContentManagerExt, UserScript, UserScriptInjectionTime,
    WebViewExt,
};

use super::Top;
use crate::menu;

/// A hidden menu bar stays hidden when the window is shown again.
pub fn set_top<R: Runtime>(window: &WebviewWindow<R>, top: Top) -> tauri::Result<()> {
    match top {
        Top::Page => window.hide_menu(),
        Top::System => window.show_menu(),
    }
}

/// GTK refuses the key of a menu item while the menu bar is hidden, so the window
/// holds the keys itself. One press still runs once, menu bar or not.
pub fn hold_keys<R: Runtime>(window: &WebviewWindow<R>) -> tauri::Result<()> {
    let keys = gtk::AccelGroup::new();
    for key in menu::KEYS {
        let (code, mods) = gtk::accelerator_parse(key.gtk);
        let app = window.app_handle().clone();
        keys.connect_accel_group(code, mods, gtk::AccelFlags::empty(), move |_, _, _, _| {
            crate::on_menu(&app, key.item);
            true
        });
    }
    window.gtk_window()?.add_accel_group(&keys);
    Ok(())
}

/// Every page from now on runs `source` before its own scripts, frames not.
pub fn add_script<R: Runtime>(window: &WebviewWindow<R>, source: String) -> tauri::Result<()> {
    window.with_webview(move |webview| {
        if let Some(content) = webview.inner().user_content_manager() {
            content.add_script(&UserScript::new(
                &source,
                UserContentInjectedFrames::TopFrame,
                UserScriptInjectionTime::Start,
                &[],
                &[],
            ));
        }
    })
}

/// Tauri knows only the full screen it asked for itself; the compositor makes one
/// too, on its own key.
pub fn watch_fullscreen<R: Runtime>(window: &WebviewWindow<R>) -> tauri::Result<()> {
    let turned = window.clone();
    window
        .gtk_window()?
        .connect_window_state_event(move |_, event| {
            if event.changed_mask().contains(WindowState::FULLSCREEN) {
                let on = event.new_window_state().contains(WindowState::FULLSCREEN);
                super::turned(&turned, on);
            }
            Propagation::Proceed
        });
    Ok(())
}
