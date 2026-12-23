//! AppKit: the title bar over the page, and the script a page starts with.

use objc2::MainThreadMarker;
use objc2_app_kit::{NSResponder, NSWindow, NSWindowStyleMask, NSWindowTitleVisibility};
use objc2_foundation::NSString;
use objc2_web_kit::{WKUserContentController, WKUserScript, WKUserScriptInjectionTime};
use tauri::{Runtime, WebviewWindow};

use super::Top;

/// The window is built with the title bar over the page. `set_title_bar_style`
/// cannot undo that: its `Visible` keeps the page under the bar.
pub fn set_top<R: Runtime>(window: &WebviewWindow<R>, top: Top) -> tauri::Result<()> {
    window.with_webview(move |webview| {
        // SAFETY: `with_webview` runs on the main thread, and these are the
        // window's own NSWindow and WKWebView.
        let (window, view) = unsafe {
            (
                &*webview.ns_window().cast::<NSWindow>(),
                &*webview.inner().cast::<NSResponder>(),
            )
        };
        let page = top == Top::Page;
        let mut mask = window.styleMask();
        // Nothing to do on the usual way, so nothing flashes.
        if mask.contains(NSWindowStyleMask::FullSizeContentView) == page {
            return;
        }
        mask.set(NSWindowStyleMask::FullSizeContentView, page);
        window.setStyleMask(mask);
        window.setTitlebarAppearsTransparent(page);
        window.setTitleVisibility(if page {
            NSWindowTitleVisibility::Hidden
        } else {
            NSWindowTitleVisibility::Visible
        });
        // A new style mask takes the keyboard from the page.
        window.makeFirstResponder(Some(view));
    })
}

/// Every page from now on runs `source` before its own scripts, frames not.
pub fn add_script<R: Runtime>(window: &WebviewWindow<R>, source: String) -> tauri::Result<()> {
    window.with_webview(move |webview| {
        let main = MainThreadMarker::new().expect("with_webview runs on the main thread");
        // SAFETY: this is the webview's own WKUserContentController.
        let content = unsafe { &*webview.controller().cast::<WKUserContentController>() };
        // SAFETY: a plain script with no handler or world of its own.
        unsafe {
            let script = WKUserScript::initWithSource_injectionTime_forMainFrameOnly(
                main.alloc(),
                &NSString::from_str(&source),
                WKUserScriptInjectionTime::AtDocumentStart,
                true,
            );
            content.addUserScript(&script);
        }
    })
}

/// Full screen comes with the window's size: see `resized`.
pub fn watch_fullscreen<R: Runtime>(_window: &WebviewWindow<R>) -> tauri::Result<()> {
    Ok(())
}
