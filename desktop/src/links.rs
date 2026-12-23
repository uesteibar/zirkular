//! Where a URL may go: in the window, to the default app, or nowhere.

use url::Url;

/// The host of the app's own pages: `tauri://localhost/…` on macOS and Linux.
const LOCAL_HOST: &str = "localhost";
/// Where the server shows an agent's HTML demo: `DEMO_PATH` in the server.
const DEMO_PATHS: &str = "/demo/";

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
        "tauri" => matches!(place, Place::Local) && is_local(url),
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

/// The capability's pattern for the chosen server's pages, and no other's.
pub fn remote_pattern(server: &Url) -> String {
    // A URLPattern: its syntax is escaped where the host holds it, as the colons
    // of an IPv6 address do.
    let mut host = String::new();
    for c in server.host_str().unwrap_or_default().chars() {
        if matches!(c, '*' | ':' | '+' | '(' | ')' | '{' | '}') {
            host.push('\\');
        }
        host.push(c);
    }
    let port = server
        .port()
        .map(|port| format!(":{port}"))
        .unwrap_or_default();
    format!("{}://{host}{port}", server.scheme())
}

/// Whether the page at `page` may use the notification commands.
/// The capability cannot be taken back, so each command asks this too: after
/// "Change server…" the old server's page gets nothing.
pub fn may_notify(server: Option<&Url>, page: &Url) -> bool {
    // A demo opened as the whole page runs an agent's script at this origin. Its
    // sandbox keeps it from rewriting the path.
    server.is_some_and(|server| server.origin() == page.origin())
        && !page.path().starts_with(DEMO_PATHS)
}

/// Whether the page at `page` may move and zoom the window by its bar.
pub fn may_hold_window(server: Option<&Url>, page: &Url) -> bool {
    is_local(page) || may_notify(server, page)
}

/// One of the app's own pages.
pub fn is_local(url: &Url) -> bool {
    url.scheme() == "tauri" && url.host_str() == Some(LOCAL_HOST)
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
    fn the_app_and_the_chosen_server_may_hold_the_window() {
        let server = url("https://zirkular.example.com/");
        for (server, page, expected) in [
            (None, "tauri://localhost/index.html", true),
            (Some(&server), "https://zirkular.example.com/home/my", true),
            (None, "https://zirkular.example.com/home/my", false),
            (Some(&server), "https://other.example.com/", false),
            (
                Some(&server),
                "https://zirkular.example.com/demo/ticket",
                false,
            ),
            (None, "tauri://elsewhere/index.html", false),
        ] {
            assert_eq!(may_hold_window(server, &url(page)), expected, "{page}");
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

    #[test]
    fn only_the_chosen_servers_pages_may_notify() {
        let server = url("https://zirkular.example.com/");
        for page in [
            "https://zirkular.example.com/",
            "https://zirkular.example.com/home/issue/ZIR-1?x=1#y",
        ] {
            assert!(may_notify(Some(&server), &url(page)), "{page}");
            assert!(!may_notify(None, &url(page)), "{page} with no server");
        }
        for page in [
            "https://other.example.com/",
            "http://zirkular.example.com/",
            "https://zirkular.example.com:8443/",
            "tauri://localhost/index.html",
            "blob:null/0a1b",
            "about:blank",
            // A demo opened on its own carries the server's address.
            "https://zirkular.example.com/demo/ticket",
        ] {
            assert!(!may_notify(Some(&server), &url(page)), "{page}");
        }
    }

    #[test]
    fn the_capability_names_one_origin() {
        use tauri::utils::url::UrlPattern;
        for (server, inside, outside) in [
            (
                "https://zirkular.example.com/",
                "https://zirkular.example.com/home/my?a=1#b",
                vec![
                    "https://zirkular.example.com:8443/",
                    "http://zirkular.example.com/",
                    "https://a.zirkular.example.com/",
                    "https://zirkular.example.com.evil.example/",
                ],
            ),
            (
                "https://zirkular.example.com:8443/",
                "https://zirkular.example.com:8443/home",
                vec!["https://zirkular.example.com/"],
            ),
            (
                "http://localhost:7777/",
                "http://localhost:7777/",
                vec!["http://localhost:7778/", "http://localhost/"],
            ),
            (
                "http://127.0.0.1:7777/",
                "http://127.0.0.1:7777/home",
                vec!["http://127.0.0.2:7777/"],
            ),
            (
                "http://[::1]:7777/",
                "http://[::1]:7777/home",
                vec!["http://[::2]:7777/", "http://[::1]:7778/"],
            ),
            // A host may hold what a pattern reads as a wildcard.
            (
                "https://a*b.example.com/",
                "https://a*b.example.com/",
                vec!["https://axxb.example.com/"],
            ),
        ] {
            let pattern: UrlPattern = remote_pattern(&url(server)).parse().unwrap();
            assert!(pattern.test(&url(inside)), "{server} {inside}");
            for other in outside {
                assert!(!pattern.test(&url(other)), "{server} {other}");
            }
        }
    }
}
