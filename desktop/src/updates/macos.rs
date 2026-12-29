//! The updater of the macOS release build: the plugin asks GitHub, `rfd` shows the dialogs.
//! No page gets a command: no capability grants the plugin's, and `rfd` has none. Not
//! `tauri-plugin-dialog`: it replaces `window.confirm` and `window.alert` in every page,
//! the server's included.

use std::time::{Duration, SystemTime};

use rfd::{AsyncMessageDialog, MessageButtons, MessageDialogResult};
use tauri::{AppHandle, Manager, Runtime, WindowEvent};
use tauri_plugin_updater::{Error, Update, UpdaterExt};

use super::{download_failed, install_failed, next, offer, Gate, Looks, Message, Next};

const UPDATE: &str = "Update and restart";
const LATER: &str = "Later";
/// Without a limit a request that hangs would hold the gate until quit.
const CHECK_TIMEOUT: Duration = Duration::from_secs(30);
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(10 * 60);

/// Sets the updater up and looks for a newer version, now and when the window gets the focus
/// after a while.
pub fn start<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    app.plugin(tauri_plugin_updater::Builder::new().build())?;
    app.manage(Gate::default());
    app.manage(Looks::default());
    look_on_focus(app);
    check(app, false);
    Ok(())
}

fn look_on_focus<R: Runtime>(app: &AppHandle<R>) {
    let Some(window) = app.get_webview_window(crate::MAIN_WINDOW) else {
        return;
    };
    let app = app.clone();
    window.on_window_event(move |event| {
        let focused = matches!(event, WindowEvent::Focused(true));
        if focused && app.state::<Looks>().due(SystemTime::now()) {
            check(&app, false);
        }
    });
}

/// Looks for a newer version without making the caller wait. `asked`: the person chose
/// "Check for updates…", so they are answered also when there is nothing.
pub fn check<R: Runtime>(app: &AppHandle<R>, asked: bool) {
    if asked {
        // A dialog on a minimized window would not show.
        crate::focus(app);
    }
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let gate = app.state::<Gate>();
        let Some(turn) = gate.enter(asked) else {
            return;
        };
        let looks = app.state::<Looks>();
        looks.looked(SystemTime::now());
        let found = find(&app).await;
        match &found {
            Ok(Some(_)) => {}
            Ok(None) => eprintln!("no newer version of Zirkular"),
            Err(e) => eprintln!("cannot check for updates: {e}"),
        }
        let current = app.package_info().version.to_string();
        let asked = turn.answer();
        match next(found, asked, &current) {
            Some(Next::Offer(update)) if looks.offers(&update.version, asked) => {
                update_if_wanted(&app, update).await;
            }
            // Put off with "Later", and nobody asked.
            Some(Next::Offer(_)) => {}
            Some(Next::Say(message)) => {
                show(&app, message, MessageButtons::Ok).await;
            }
            None => {}
        }
    });
}

async fn find<R: Runtime>(app: &AppHandle<R>) -> Result<Option<Update>, Error> {
    let updater = app.updater_builder().timeout(CHECK_TIMEOUT).build()?;
    updater.check().await
}

/// Asks, then downloads, installs and restarts.
async fn update_if_wanted<R: Runtime>(app: &AppHandle<R>, mut update: Update) {
    let version = update.version.clone();
    let buttons = MessageButtons::OkCancelCustom(UPDATE.into(), LATER.into());
    let question = offer(&version, update.body.as_deref());
    let chosen = show(app, question, buttons).await;
    if chosen != MessageDialogResult::Custom(UPDATE.into()) {
        app.state::<Looks>().later(&version);
        return;
    }
    // The plugin does not carry the check's limit over to the download.
    update.timeout = Some(DOWNLOAD_TIMEOUT);
    // The signature is verified here.
    let bytes = match update.download(|_, _| {}, || {}).await {
        Ok(bytes) => bytes,
        Err(e) => {
            eprintln!("cannot download Zirkular {version}: {e}");
            show(app, download_failed(&version), MessageButtons::Ok).await;
            return;
        }
    };
    // Off the main thread: `install` waits on it when it has to ask for an administrator.
    let installed = tauri::async_runtime::spawn_blocking(move || update.install(bytes))
        .await
        .map_err(Error::from)
        .and_then(|installed| installed);
    match installed {
        // Through the event loop, so the window's state is saved and notifications come down.
        Ok(()) => app.request_restart(),
        Err(e) => {
            eprintln!("cannot install Zirkular {version}: {e}");
            show(app, install_failed(&version), MessageButtons::Ok).await;
        }
    }
}

async fn show<R: Runtime>(
    app: &AppHandle<R>,
    message: Message,
    buttons: MessageButtons,
) -> MessageDialogResult {
    // Closing the only window ends the app: without one there is nobody to tell.
    let Some(window) = app.get_webview_window(crate::MAIN_WINDOW) else {
        return MessageDialogResult::Cancel;
    };
    let dialog = AsyncMessageDialog::new()
        .set_title(message.title)
        .set_description(message.text)
        .set_buttons(buttons)
        .set_parent(&window)
        .show();
    dialog.await
}
