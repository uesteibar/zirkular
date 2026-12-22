//! Where a URL may go: in the window, to the default app, or nowhere.

use url::Url;

/// The host of the app's own pages: `tauri://localhost/…` on macOS and Linux.
const LOCAL_HOST: &str = "localhost";

/// What the window shows: one of the app's own pages, or the chosen server.
#[derive(Clone, Copy)]
pub enum Place<'a> {
    Local,
    Server(&'a Url),
}

#[derive(Debug, PartialEq, Eq)]
pub enum NewWindow {
    InApp,
    External,
    Refuse,
}

/// A navigation of the window or of any frame in it. The webview does not say
/// which frame asks, so this never hands a URL to the default app.
pub fn may_navigate(place: Place, url: &Url) -> bool {
    match url.scheme() {
        // What frames start as; neither can leave the page that made it.
        "about" => matches!(url.path(), "blank" | "srcdoc"),
        "tauri" => matches!(place, Place::Local) && url.host_str() == Some(LOCAL_HOST),
        // A blob opens only in the origin that made it.
        "blob" => matches!(place, Place::Server(_)),
        _ => matches!(place, Place::Server(server) if url.origin() == server.origin()),
    }
}

/// A request for a new window: `target="_blank"` or `window.open` by the page.
/// A sandboxed frame (an HTML demo) cannot make one.
pub fn new_window(place: Place, url: &Url) -> NewWindow {
    let Place::Server(server) = place else {
        return NewWindow::Refuse;
    };
    match url.scheme() {
        "http" | "https" if url.origin() == server.origin() => NewWindow::InApp,
        "http" | "https" | "mailto" => NewWindow::External,
        _ => NewWindow::Refuse,
    }
}

pub fn may_download(place: Place, url: &Url) -> bool {
    // The origin of `blob:https://host/id` is the one that made it.
    matches!(place, Place::Server(server) if url.origin() == server.origin())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn url(s: &str) -> Url {
        Url::parse(s).unwrap()
    }

    #[test]
    fn the_window_stays_on_the_chosen_server() {
        let server = url("https://zirkular.example.com/");
        let place = Place::Server(&server);
        for allowed in [
            "https://zirkular.example.com/",
            "https://zirkular.example.com:443/ZIR-1",
            "https://zirkular.example.com/demo/ticket",
            "about:blank",
            "about:srcdoc",
            "blob:https://zirkular.example.com/0a1b",
            "blob:null/0a1b",
        ] {
            assert!(may_navigate(place, &url(allowed)), "{allowed}");
        }
        for refused in [
            "https://other.example.com/",
            "http://zirkular.example.com/",
            "https://zirkular.example.com.evil.example/",
            "https://zirkular.example.com:8443/",
            "mailto:someone@example.com",
            "file:///etc/passwd",
            "data:text/html,hello",
            "javascript:alert(1)",
            "tauri://localhost/index.html",
            "about:config",
        ] {
            assert!(!may_navigate(place, &url(refused)), "{refused}");
        }
    }

    #[test]
    fn a_local_page_cannot_be_left_by_a_link() {
        for allowed in ["tauri://localhost/index.html", "about:blank"] {
            assert!(may_navigate(Place::Local, &url(allowed)), "{allowed}");
        }
        for refused in [
            "https://zirkular.example.com/",
            "tauri://elsewhere/index.html",
            "file:///etc/passwd",
        ] {
            assert!(!may_navigate(Place::Local, &url(refused)), "{refused}");
        }
    }

    #[test]
    fn a_new_window_is_the_app_or_the_default_app() {
        let server = url("http://127.0.0.1:7777/");
        let place = Place::Server(&server);
        for (target, expected) in [
            ("http://127.0.0.1:7777/api/files/1/a.png", NewWindow::InApp),
            ("http://localhost:7777/", NewWindow::External),
            ("https://example.com/", NewWindow::External),
            ("http://example.com/", NewWindow::External),
            ("mailto:someone@example.com", NewWindow::External),
            ("file:///etc/passwd", NewWindow::Refuse),
            ("tel:+15550100", NewWindow::Refuse),
            ("smb://example.com/share", NewWindow::Refuse),
            ("javascript:alert(1)", NewWindow::Refuse),
            ("data:text/html,hello", NewWindow::Refuse),
            ("tauri://localhost/index.html", NewWindow::Refuse),
            ("about:blank", NewWindow::Refuse),
        ] {
            assert_eq!(new_window(place, &url(target)), expected, "{target}");
        }
        assert_eq!(
            new_window(Place::Local, &url("https://example.com/")),
            NewWindow::Refuse
        );
    }

    #[test]
    fn only_the_server_hands_out_downloads() {
        let server = url("https://zirkular.example.com/");
        let place = Place::Server(&server);
        assert!(may_download(
            place,
            &url("https://zirkular.example.com/api/files/1/a.pdf")
        ));
        assert!(may_download(
            place,
            &url("blob:https://zirkular.example.com/0a1b")
        ));
        assert!(!may_download(place, &url("https://example.com/a.pdf")));
        assert!(!may_download(place, &url("blob:null/0a1b")));
        assert!(!may_download(
            Place::Local,
            &url("https://zirkular.example.com/a.pdf")
        ));
    }
}
