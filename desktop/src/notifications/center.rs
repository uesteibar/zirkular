//! What is up, by workspace and issue, and whether this computer shows any.

use std::collections::{HashMap, HashSet};

use serde::Serialize;

use super::{
    message::{Key, Note},
    picture::Picture,
};

/// What the system says about showing notifications.
#[derive(Clone, Debug, PartialEq, Eq)]
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub enum Permission {
    Granted,
    /// macOS has not been answered yet.
    NotAsked,
    /// The person said no; only the system's settings undo it.
    Blocked,
    /// Why nothing can be shown here, as one sentence.
    Unavailable(String),
}

/// What the Settings row shows.
#[derive(Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "state", rename_all = "lowercase")]
pub enum Status {
    On,
    Off,
    Blocked,
    Unavailable { reason: String },
}

/// The system's notifications.
pub trait Desktop {
    /// Names one notification that is up.
    type Id: PartialEq;
    fn permission(&mut self) -> Permission;
    /// Puts `note` up, in place of `previous` when there is one.
    fn show(&mut self, note: &Note, previous: Option<&Self::Id>) -> Result<Self::Id, String>;
    fn close(&mut self, id: &Self::Id);
}

struct Up<Id> {
    id: Id,
    path: String,
    /// Kept as long as the notification: its file goes when this entry does.
    _picture: Option<Picture>,
}

pub struct Center<D: Desktop> {
    pub desk: D,
    on: bool,
    up: HashMap<Key, Up<D::Id>>,
}

impl<D: Desktop> Center<D> {
    pub fn new(desk: D, on: bool) -> Self {
        Self {
            desk,
            on,
            up: HashMap::new(),
        }
    }

    pub fn status(&mut self) -> Status {
        match self.desk.permission() {
            Permission::Granted if self.on => Status::On,
            Permission::Granted | Permission::NotAsked => Status::Off,
            Permission::Blocked => Status::Blocked,
            Permission::Unavailable(reason) => Status::Unavailable { reason },
        }
    }

    /// Off takes down what is up.
    pub fn set(&mut self, on: bool) {
        self.on = on;
        if !on {
            self.clear_all();
        }
    }

    pub fn show(&mut self, note: Note) -> Result<(), String> {
        if !self.on {
            return Ok(());
        }
        let previous = self.up.get(&note.key).map(|up| &up.id);
        let id = self.desk.show(&note, previous)?;
        let Note {
            key, path, picture, ..
        } = note;
        self.up.insert(
            key,
            Up {
                id,
                path,
                _picture: picture,
            },
        );
        Ok(())
    }

    pub fn clear(&mut self, key: &Key) {
        if let Some(up) = self.up.remove(key) {
            self.desk.close(&up.id);
        }
    }

    /// "These are up": takes down the rest.
    pub fn keep(&mut self, keys: &HashSet<Key>) {
        let desk = &mut self.desk;
        self.up.retain(|key, up| {
            let keep = keys.contains(key);
            if !keep {
                desk.close(&up.id);
            }
            keep
        });
    }

    pub fn clear_all(&mut self) {
        self.keep(&HashSet::new());
    }

    /// The system took it down by itself: its id names nothing any more.
    pub fn closed(&mut self, id: &D::Id) {
        self.up.retain(|_, up| &up.id != id);
    }

    /// The notification service went away with everything it showed.
    pub fn forget_all(&mut self) {
        self.up.clear();
    }

    /// The page a click on `id` opens.
    pub fn path(&self, id: &D::Id) -> Option<&str> {
        self.up
            .values()
            .find(|up| &up.id == id)
            .map(|up| up.path.as_str())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::notifications::picture::{
        self,
        tests::{folder, uri},
    };

    #[derive(Debug, PartialEq)]
    enum Call {
        Show(String, Option<u32>),
        Close(u32),
    }

    struct Fake {
        calls: Vec<Call>,
        permission: Permission,
        next: u32,
        broken: bool,
    }

    impl Desktop for Fake {
        type Id = u32;

        fn permission(&mut self) -> Permission {
            self.permission.clone()
        }

        fn show(&mut self, note: &Note, previous: Option<&u32>) -> Result<u32, String> {
            if self.broken {
                return Err("no service".into());
            }
            self.calls
                .push(Call::Show(note.title.clone(), previous.copied()));
            Ok(previous.copied().unwrap_or_else(|| {
                self.next += 1;
                self.next
            }))
        }

        fn close(&mut self, id: &u32) {
            self.calls.push(Call::Close(*id));
        }
    }

    fn center(on: bool) -> Center<Fake> {
        let fake = Fake {
            calls: Vec::new(),
            permission: Permission::Granted,
            next: 0,
            broken: false,
        };
        Center::new(fake, on)
    }

    fn key(workspace: &str, issue: &str) -> Key {
        Key::new(workspace, issue).unwrap()
    }

    fn note(workspace: &str, issue: &str, title: &str) -> Note {
        Note {
            key: key(workspace, issue),
            title: title.into(),
            body: String::new(),
            sound: true,
            path: format!("/{workspace}/issue/{issue}"),
            picture: None,
        }
    }

    fn calls(center: &mut Center<Fake>) -> Vec<Call> {
        std::mem::take(&mut center.desk.calls)
    }

    /// `home` and `work` each have a ZIR-1, and `home` also a ZIR-2: ids 1, 2, 3.
    fn three() -> Center<Fake> {
        let mut center = center(true);
        for (workspace, issue) in [("home", "ZIR-1"), ("work", "ZIR-1"), ("home", "ZIR-2")] {
            center.show(note(workspace, issue, "first")).unwrap();
        }
        calls(&mut center);
        center
    }

    #[test]
    fn a_second_show_replaces_the_first_and_workspaces_are_apart() {
        let mut center = center(true);
        center.show(note("home", "ZIR-1", "a")).unwrap();
        center.show(note("work", "ZIR-1", "b")).unwrap();
        center.show(note("home", "ZIR-1", "c")).unwrap();
        assert_eq!(
            calls(&mut center),
            [
                Call::Show("a".into(), None),
                Call::Show("b".into(), None),
                Call::Show("c".into(), Some(1)),
            ]
        );
    }

    #[test]
    fn clear_takes_down_that_one_only() {
        let mut center = three();
        center.clear(&key("work", "ZIR-1"));
        center.clear(&key("work", "ZIR-1"));
        center.clear(&key("work", "ZIR-9"));
        assert_eq!(calls(&mut center), [Call::Close(2)]);
        assert_eq!(center.path(&1), Some("/home/issue/ZIR-1"));
    }

    #[test]
    fn up_takes_down_every_one_not_listed() {
        let mut center = three();
        center.keep(&HashSet::from([key("home", "ZIR-2"), key("home", "ZIR-9")]));
        let mut closed = calls(&mut center);
        closed.sort_by_key(|call| format!("{call:?}"));
        assert_eq!(closed, [Call::Close(1), Call::Close(2)]);
        assert_eq!(center.path(&3), Some("/home/issue/ZIR-2"));
    }

    #[test]
    fn takes_all_down_at_once() {
        let mut center = three();
        center.clear_all();
        assert_eq!(calls(&mut center).len(), 3);
        assert_eq!(center.path(&1), None);
    }

    #[test]
    fn never_replaces_into_a_notification_that_is_gone() {
        let mut center = three();
        center.closed(&1);
        center.show(note("home", "ZIR-1", "again")).unwrap();
        center.forget_all();
        center
            .show(note("home", "ZIR-2", "after a restart"))
            .unwrap();
        assert_eq!(
            calls(&mut center),
            [
                Call::Show("again".into(), None),
                Call::Show("after a restart".into(), None),
            ]
        );
    }

    #[test]
    fn a_failed_show_leaves_the_one_that_is_up() {
        let mut center = three();
        center.desk.broken = true;
        assert!(center.show(note("home", "ZIR-1", "lost")).is_err());
        assert_eq!(center.path(&1), Some("/home/issue/ZIR-1"));
    }

    #[test]
    fn off_shows_nothing_and_takes_down_what_was_up() {
        let mut center = three();
        center.set(false);
        assert_eq!(calls(&mut center).len(), 3);
        assert_eq!(center.status(), Status::Off);
        center.show(note("home", "ZIR-1", "unwanted")).unwrap();
        assert_eq!(calls(&mut center), []);
        center.set(true);
        center.show(note("home", "ZIR-1", "wanted")).unwrap();
        assert_eq!(calls(&mut center), [Call::Show("wanted".into(), None)]);
    }

    #[test]
    fn a_picture_is_kept_for_as_long_as_its_notification_is_up() {
        let dir = folder("center");
        let pictured = |issue: &str| Note {
            picture: picture::save(&dir, &uri(192, 192, 0)),
            ..note("home", issue, "with a face")
        };
        let files = || std::fs::read_dir(&dir).map_or(0, |entries| entries.count());
        let mut center = center(true);
        center.show(pictured("ZIR-1")).unwrap();
        center.show(pictured("ZIR-1")).unwrap();
        assert_eq!(files(), 1, "the replaced one's file is gone");
        center.desk.broken = true;
        assert!(center.show(pictured("ZIR-1")).is_err());
        assert_eq!(files(), 1);
        center.desk.broken = false;
        center.clear(&key("home", "ZIR-1"));
        assert_eq!(files(), 0);
        for issue in ["ZIR-1", "ZIR-2", "ZIR-3"] {
            center.show(pictured(issue)).unwrap();
        }
        center.closed(&2);
        center.keep(&HashSet::from([key("home", "ZIR-3")]));
        assert_eq!(files(), 1);
        center.clear_all();
        assert_eq!(files(), 0);
        center.show(pictured("ZIR-1")).unwrap();
        center.forget_all();
        assert_eq!(files(), 0);
        center.set(false);
        center.show(pictured("ZIR-1")).unwrap();
        assert_eq!(files(), 0);
    }

    #[test]
    fn says_what_the_system_allows_before_what_was_chosen() {
        let mut center = center(true);
        for (permission, status) in [
            (Permission::Granted, Status::On),
            (Permission::NotAsked, Status::Off),
            (Permission::Blocked, Status::Blocked),
            (
                Permission::Unavailable("why".into()),
                Status::Unavailable {
                    reason: "why".into(),
                },
            ),
        ] {
            center.desk.permission = permission;
            assert_eq!(center.status(), status);
        }
        assert_eq!(
            serde_json::to_string(&Status::Unavailable {
                reason: "why".into()
            })
            .unwrap(),
            r#"{"state":"unavailable","reason":"why"}"#
        );
    }
}
