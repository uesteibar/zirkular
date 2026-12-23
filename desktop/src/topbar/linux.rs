//! GTK: the menu bar, full screen and the script a page starts with.

use gtk::{gdk::WindowState, glib::Propagation, prelude::*};
use tauri::{Runtime, WebviewWindow};
use webkit2gtk::{
    UserContentInjectedFrames, UserContentManagerExt, UserScript, UserScriptInjectionTime,
    WebViewExt,
};

use super::Top;

/// A hidden menu bar stays hidden when the window is shown again.
pub fn set_top<R: Runtime>(window: &WebviewWindow<R>, top: Top) -> tauri::Result<()> {
    match top {
        Top::Page => window.hide_menu(),
        Top::System => window.show_menu(),
    }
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
