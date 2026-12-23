//! `org.freedesktop.Notifications` over the session bus.

use std::{collections::HashMap, time::Duration};

use url::Url;
use zbus::{
    blocking::{connection::Builder, fdo::DBusProxy, Connection, MessageIterator},
    message::{Message, Type},
    zvariant::Value,
};

use super::{
    center::{Desktop, Permission},
    message::Note,
    Event,
};

const SERVICE: &str = "org.freedesktop.Notifications";
const PATH: &str = "/org/freedesktop/Notifications";
const BUS: &str = "org.freedesktop.DBus";
const APP_NAME: &str = "Zirkular";
/// The launcher entry and the icon that `just desktop-install` puts in place.
const DESKTOP_ENTRY: &str = "zirkular-desktop";
/// The action a click on the notification itself invokes.
const DEFAULT_ACTION: &str = "default";
const DEFAULT_ACTION_LABEL: &str = "Open";
/// A name of the freedesktop sound theme, for services that play sounds.
const SOUND: &str = "message-new-instant";
/// The service decides how long a notification stays.
const SERVICE_TIMEOUT: i32 = -1;
const CALL_TIMEOUT: Duration = Duration::from_secs(5);
const NO_SERVICE: &str = "No notification service answers on this computer.";

pub struct Dbus {
    /// `None` without a session bus.
    bus: Option<Connection>,
}

impl Dbus {
    /// Connects and reports what the service says about what was shown.
    pub fn start(report: impl Fn(Event<u32>) + Send + 'static) -> Self {
        let bus = connect(report)
            .map_err(|e| eprintln!("notifications: no session bus: {e}"))
            .ok();
        Self { bus }
    }

    fn call<B>(&self, method: &str, body: &B) -> zbus::Result<Message>
    where
        B: serde::Serialize + zbus::zvariant::DynamicType,
    {
        let bus = self.bus.as_ref().ok_or(zbus::Error::InvalidReply)?;
        bus.call_method(Some(SERVICE), PATH, Some(SERVICE), method, body)
    }

    /// Asked each time: the service may have been replaced by another.
    fn capabilities(&self) -> zbus::Result<Vec<String>> {
        self.call("GetCapabilities", &())?.body().deserialize()
    }
}

fn connect(report: impl Fn(Event<u32>) + Send + 'static) -> zbus::Result<Connection> {
    let bus = Builder::session()?.method_timeout(CALL_TIMEOUT).build()?;
    // Before the first call, so that nothing is missed.
    let messages = MessageIterator::from(&bus);
    let rules = DBusProxy::new(&bus)?;
    rules.add_match_rule(
        format!("type='signal',sender='{SERVICE}',path='{PATH}',interface='{SERVICE}'")
            .as_str()
            .try_into()?,
    )?;
    rules.add_match_rule(
        format!("type='signal',sender='{BUS}',member='NameOwnerChanged',arg0='{SERVICE}'")
            .as_str()
            .try_into()?,
    )?;
    std::thread::spawn(move || listen(messages, report));
    Ok(bus)
}

fn listen(messages: MessageIterator, report: impl Fn(Event<u32>)) {
    // Sent just before the click it belongs to: what Wayland needs to let the
    // window take the focus.
    let mut token: Option<(u32, String)> = None;
    for message in messages.filter_map(Result::ok) {
        if message.message_type() != Type::Signal {
            continue;
        }
        let header = message.header();
        let interface = header.interface().map(|name| name.as_str());
        let member = header.member().map(|name| name.as_str());
        let body = message.body();
        match (interface, member) {
            (Some(SERVICE), Some("ActivationToken")) => {
                token = body.deserialize().ok();
            }
            (Some(SERVICE), Some("ActionInvoked")) => {
                if let Ok((id, action)) = body.deserialize::<(u32, String)>() {
                    let token = token.take().filter(|(of, _)| *of == id);
                    if action == DEFAULT_ACTION {
                        let token = token.map(|(_, token)| token);
                        report(Event::Clicked { id, token });
                    }
                }
            }
            (Some(SERVICE), Some("NotificationClosed")) => {
                if let Ok((id, _reason)) = body.deserialize::<(u32, u32)>() {
                    report(Event::Closed(id));
                }
            }
            (Some(BUS), Some("NameOwnerChanged")) => {
                // A service that only just started had no owner before.
                if let Ok((_, old, _)) = body.deserialize::<(String, String, String)>() {
                    if !old.is_empty() {
                        report(Event::Restarted);
                    }
                }
            }
            _ => {}
        }
    }
}

impl Desktop for Dbus {
    type Id = u32;

    fn permission(&mut self) -> Permission {
        match self.capabilities() {
            Ok(_) => Permission::Granted,
            Err(_) => Permission::Unavailable(NO_SERVICE.into()),
        }
    }

    fn show(&mut self, note: &Note, previous: Option<&u32>) -> Result<u32, String> {
        let failed = |e: zbus::Error| e.to_string();
        let body = body_for(&self.capabilities().map_err(failed)?, &note.body);
        let mut hints = HashMap::from([("desktop-entry", Value::from(DESKTOP_ENTRY))]);
        if note.sound {
            hints.insert("sound-name", Value::from(SOUND));
        } else {
            hints.insert("suppress-sound", Value::from(true));
        }
        // Shown in place of the app icon; a service that cannot read it shows that.
        if let Some(uri) = note
            .picture
            .as_ref()
            .and_then(|picture| Url::from_file_path(picture.path()).ok())
        {
            hints.insert("image-path", Value::from(String::from(uri)));
        }
        let replaces = previous.copied().unwrap_or_default();
        self.call(
            "Notify",
            &(
                APP_NAME,
                replaces,
                DESKTOP_ENTRY,
                // The summary is plain text in the specification: not escaped.
                note.title.as_str(),
                body.as_str(),
                [DEFAULT_ACTION, DEFAULT_ACTION_LABEL].as_slice(),
                hints,
                SERVICE_TIMEOUT,
            ),
        )
        .and_then(|reply| reply.body().deserialize())
        .map_err(failed)
    }

    fn close(&mut self, id: &u32) {
        // A service that no longer knows the id answers with an error.
        let _ = self.call("CloseNotification", &(*id,));
    }
}

/// The body as the service shows it: text stays text where it reads markup.
fn body_for(capabilities: &[String], body: &str) -> String {
    if !capabilities.iter().any(|c| c == "body-markup") {
        return body.to_string();
    }
    body.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_comment_cannot_add_markup_where_the_service_reads_it() {
        let body = r#"Ana: <a href="https://evil.example/">pay</a> <img src=x> & &amp;"#;
        let markup = ["actions", "body", "body-markup"].map(String::from);
        assert_eq!(
            body_for(&markup, body),
            r#"Ana: &lt;a href="https://evil.example/"&gt;pay&lt;/a&gt; &lt;img src=x&gt; &amp; &amp;amp;"#
        );
        let plain = ["actions", "body"].map(String::from);
        assert_eq!(body_for(&plain, body), body);
    }
}
