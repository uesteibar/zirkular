//! Who gets which push, and when (law 28). The notifier reads the log on from
//! its cursor. For each human and issue it touches it works out what they
//! have open there, exactly what their Inbox and Needs you show: something new
//! from someone else since the last time is a `show`, so is a notification up
//! that no longer says what is open, and nothing left is a `clear`. Quiet
//! hours hold a `show` until their window ends; a `clear` always goes. An open
//! issue's due time adds a reminder for its assignee, which comes from the
//! clock and not from the log, and which quiet hours do not hold.

use std::collections::HashMap;

use serde_json::Value;

use crate::error::Result;
use crate::events::{self, InboxMarked};
use crate::model::{
    Event, IssueId, Kind as MemberKind, MemberId, NotificationKind, NotificationSettings, OpenItem,
    OpenItemKind, PushIssue, WorkspaceId,
};
use crate::push::payload::{one_line, Kind, Message, Newest, Open, Show};
use crate::push::quiet;
use crate::store::Store;

/// A `show` within this long of the last one for the issue does not alert.
pub const ALERT_GAP_MS: i64 = 2 * 60 * 1000;
/// Events read in one step.
pub const BATCH: usize = 500;
/// How a reminder's text starts.
const DUE_NOW: &str = "Due now";
/// The text field whose new mentions notify.
const DESCRIPTION: &str = "description";

/// A message for every device and browser of one human.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Outgoing {
    pub member: MemberId,
    pub message: Message,
}

/// Why a human and an issue are looked at again in this step.
#[derive(Debug, Clone, Copy, Default)]
struct Touch {
    /// Someone else did something there.
    by_other: bool,
    /// They took an answer back: the request is theirs to answer again.
    reopened: bool,
    /// Its due time came since the last pass.
    due: bool,
}

/// Reads the log on from the cursor, releases what quiet hours no longer
/// hold, rings the due times that came, and moves the cursor: the messages to
/// send now. The state is kept before anything is sent. `looked` is when this
/// process last did it, 0 if never.
pub fn step(store: &dyn Store, now: i64, looked: i64) -> Result<Vec<Outgoing>> {
    let cursor = store.push_cursor()?;
    let events = store.events_after(cursor, BATCH)?;
    let through = events.last().map_or(cursor, |e| e.seq);
    let open = store.open_push_issues()?;
    // An idle pass records nothing, so the record alone would take a time set
    // into the past just now for one that came: `looked` covers that. After a
    // restart the record alone is right, as nothing changed while down.
    let looked_at = store.push_looked_at()?;
    let due = store.due_between(looked_at.max(looked), now)?;

    let mut touched: Vec<((MemberId, IssueId), Touch)> = vec![];
    let mut touch = |member: &str, issue: &IssueId, what: Touch| {
        let key = (member.to_string(), issue.clone());
        let at = match touched.iter().position(|(k, _)| *k == key) {
            Some(at) => at,
            None => {
                touched.push((key, Touch::default()));
                touched.len() - 1
            }
        };
        touched[at].1.by_other |= what.by_other;
        touched[at].1.reopened |= what.reopened;
        touched[at].1.due |= what.due;
    };
    for event in &events {
        let reopened = event.kind == events::REQUEST_REOPENED;
        for (member, issue) in targets(store, event, &open)? {
            let what = Touch {
                by_other: event.actor != member,
                reopened,
                ..Touch::default()
            };
            touch(&member, &issue, what);
        }
    }
    for row in open.iter().filter(|row| row.due || row.stale) {
        touch(&row.member_id, &row.issue_id, Touch::default());
    }
    for (member, issue) in &due {
        let what = Touch {
            due: true,
            ..Touch::default()
        };
        touch(member, issue, what);
    }

    let mut humans = Humans::new(store);
    let mut out = vec![];
    let mut rows = vec![];
    for ((member, issue), touch) in touched {
        let Some(settings) = humans.settings(&member)? else {
            continue;
        };
        let items: Vec<OpenItem> = store
            .open_items(&member, &issue, through)?
            .into_iter()
            .filter(|item| wanted(&settings, &item.kind))
            .collect();
        let prev = store
            .push_issue(&member, &issue)?
            .unwrap_or_else(|| PushIssue::empty(&member, &issue));
        let held = quiet::holds(&settings.quiet, now);
        let possible = match touch.due || prev.reminder_at.is_some() {
            true => store
                .reminder_due(&member, &issue)?
                .filter(|_| settings.due),
            false => None,
        };
        // The one up, or one whose time came: a time set after it passed is
        // neither.
        let reminder = possible.filter(|&at| touch.due || prev.reminder_at == Some(at));
        let workspace = match items.is_empty() && reminder.is_none() {
            true => String::new(),
            false => workspace_of(store, &issue)?,
        };
        let (row, sent) = settle(&prev, &items, &workspace, touch, reminder, held, now);
        let message = match sent {
            None => None,
            // What is on the device is under the workspace it was shown with:
            // the project may have left it since.
            Some(Sent::Clear) => Some(Message::Clear {
                workspace: prev.shown_workspace.clone(),
                issue: issue.clone(),
            }),
            Some(Sent::Show { alert }) => {
                let mut told = items;
                told.retain(|item| item.seq <= row.shown_seq);
                let show = shown(store, &mut humans, &issue, &told, row.reminder_at, alert)?;
                Some(Message::Show(show))
            }
        };
        if let Some(message) = message {
            out.push(Outgoing {
                member: member.clone(),
                message,
            });
        }
        if row != prev {
            rows.push(row);
        }
    }
    // Written only along with the cursor, or when a due time passed.
    let looked_at = match due.is_empty() && through == cursor {
        true => looked_at,
        false => looked_at.max(now),
    };
    store.save_push(&rows, through, looked_at)?;
    Ok(out)
}

/// What a stream that opens tells a human.
pub struct Up {
    /// Every issue with a notification up, with its workspace's slug.
    pub issues: Vec<(String, IssueId)>,
    /// When they were last shown anything, 0 if never.
    pub shown_at: i64,
    /// A `show` again for each issue up and shown after the given time, with
    /// when it was, oldest first. It counts what is still open and wanted up
    /// to what was last shown; quiet hours silence it.
    pub replay: Vec<(i64, Message)>,
}

pub fn up(store: &dyn Store, member: &str, after: Option<i64>, now: i64) -> Result<Up> {
    let mut up = Up {
        issues: vec![],
        shown_at: 0,
        replay: vec![],
    };
    let mut humans = Humans::new(store);
    let Some(settings) = humans.settings(member)? else {
        return Ok(up);
    };
    let alert = !quiet::holds(&settings.quiet, now);
    let through = store.push_cursor()?;
    let mut rows = store.push_issues_of(member)?;
    rows.sort_by_key(|row| row.shown_at);
    for row in rows {
        up.shown_at = up.shown_at.max(row.shown_at.unwrap_or(0));
        if !row.showing {
            continue;
        }
        // Nothing when they can no longer see it: its `clear` is on the way.
        let mut items = store.open_items(member, &row.issue_id, through)?;
        let reminder = match row.reminder_at {
            Some(at) => store
                .reminder_due(member, &row.issue_id)?
                .filter(|&due| due == at),
            None => None,
        };
        if items.is_empty() && reminder.is_none() {
            continue;
        }
        up.issues
            .push((workspace_of(store, &row.issue_id)?, row.issue_id.clone()));
        let since = |at: &i64| after.is_some_and(|after| *at > after);
        let Some(at) = row.shown_at.filter(since) else {
            continue;
        };
        items.retain(|item| item.seq <= row.shown_seq && wanted(&settings, &item.kind));
        let reminder = reminder.filter(|_| settings.due);
        if reminder.is_some() || from_others(&row, &items) {
            // Quiet hours silence a replay, but not a reminder's.
            let alert = alert || reminder.is_some();
            let show = shown(store, &mut humans, &row.issue_id, &items, reminder, alert)?;
            up.replay.push((at, Message::Show(show)));
        }
    }
    Ok(up)
}

/// The humans and issues an event may change what is open for: whoever it
/// asks, mentions or answers, whoever marked their Inbox, and everyone with
/// something open on its issue (or anywhere, for an event on no issue, such
/// as a deleted project).
fn targets(
    store: &dyn Store,
    event: &Event,
    open: &[PushIssue],
) -> Result<Vec<(MemberId, IssueId)>> {
    let mut found: Vec<(MemberId, IssueId)> = vec![];
    let on_issue = |members: Vec<String>| -> Vec<(MemberId, IssueId)> {
        match &event.issue {
            Some(issue) => members.into_iter().map(|m| (m, issue.clone())).collect(),
            None => vec![],
        }
    };
    let ids = |value: &Value| -> Vec<String> {
        value
            .as_array()
            .map(|ids| {
                ids.iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            })
            .unwrap_or_default()
    };
    let payload = &event.payload;
    match event.kind.as_str() {
        events::COMMENT_CREATED => {
            let mut members = ids(&payload["mentions"]);
            members.extend(payload["reply_to_author"].as_str().map(str::to_string));
            found.extend(on_issue(members));
        }
        events::ISSUE_TEXT_SETTLED if payload["field"] == DESCRIPTION => {
            found.extend(on_issue(ids(&payload["mentions"])));
        }
        events::REQUEST_CREATED => {
            found.extend(on_issue(
                payload["to"]
                    .as_str()
                    .map(str::to_string)
                    .into_iter()
                    .collect(),
            ));
        }
        events::REQUEST_ANSWERED | events::REQUEST_RESOLVED | events::REQUEST_REOPENED => {
            if let Some(request) = payload["id"]
                .as_str()
                .map(|id| store.request(id))
                .transpose()?
            {
                found.extend(request.map(|r| (r.to, r.issue_id)));
            }
        }
        events::INBOX_MARKED => {
            let marked: InboxMarked = serde_json::from_value(payload.clone())?;
            if let Some(workspace) = marked_in(store, event)? {
                for mark in marked.marks {
                    let issue = store.issue_in(&workspace, &mark.issue_key)?;
                    found.extend(issue.map(|i| (event.actor.clone(), i.id())));
                }
            }
        }
        _ => {}
    }
    let everywhere = event.issue.is_none()
        && ![events::INBOX_MARKED, events::NOTIFICATIONS_UPDATED].contains(&event.kind.as_str());
    found.extend(
        open.iter()
            .filter(|row| everywhere || event.issue.as_ref() == Some(&row.issue_id))
            .map(|row| (row.member_id.clone(), row.issue_id.clone())),
    );
    Ok(found)
}

/// Where the keys of an Inbox mark are looked up. An older binary wrote no
/// workspace, when there was one.
fn marked_in(store: &dyn Store, event: &Event) -> Result<Option<WorkspaceId>> {
    if event.workspace_id.is_some() {
        return Ok(event.workspace_id.clone());
    }
    Ok(match store.workspaces()?.as_slice() {
        [only] => Some(only.id.clone()),
        _ => None,
    })
}

/// Whether the human gets pushes for this kind of item.
fn wanted(settings: &NotificationSettings, kind: &OpenItemKind) -> bool {
    match kind {
        OpenItemKind::Request(_) => settings.requests,
        OpenItemKind::Notification(NotificationKind::Reply) => settings.replies,
        OpenItemKind::Notification(NotificationKind::Mention | NotificationKind::Description) => {
            settings.mentions
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Sent {
    Show { alert: bool },
    Clear,
}

/// The next state of a human's issue and what to send for it.
///
/// Something new from someone else is due: it shows now, or when quiet hours
/// end if it is still open then. Without anything new, a notification already
/// up is kept true to what the last `show` said (how many, which is newest,
/// which workspace), and a request they took back comes back, both silently.
/// Quiet hours leave such an update `stale`, owed like what is `due`.
/// Nothing left clears whatever is up, quiet hours or not.
///
/// A `reminder` counts as one more item. When its time has just come it rings,
/// quiet hours or not, and it stays until something newer is shown.
fn settle(
    prev: &PushIssue,
    items: &[OpenItem],
    workspace: &str,
    touch: Touch,
    reminder: Option<i64>,
    held: bool,
    now: i64,
) -> (PushIssue, Option<Sent>) {
    let mut row = prev.clone();
    row.reminder_at = reminder;
    let newest_seq = items.last().map_or(0, |item| item.seq);
    let open = items.len() + usize::from(reminder.is_some());
    if open == 0 {
        row.count = 0;
        row.newest_seq = 0;
        row.due = false;
        row.stale = false;
        row.showing = false;
        return (row, prev.showing.then_some(Sent::Clear));
    }
    let counted = |n: usize| u32::try_from(n).unwrap_or(u32::MAX);
    let before = prev.count - u32::from(prev.reminder_at.is_some());
    let grew = counted(items.len()) > before || newest_seq > prev.newest_seq;
    row.count = counted(open);
    row.newest_seq = newest_seq;
    let unseen = items.iter().any(|item| item.seq > prev.shown_seq);
    row.due = (prev.due || (grew && touch.by_other)) && unseen;
    let differs = row.count != prev.shown_count
        || newest_seq != prev.shown_seq
        || workspace != prev.shown_workspace;
    let theirs = reminder.is_some() || prev.reminder_at.is_some() || from_others(prev, items);
    row.stale = prev.showing && differs && theirs;
    if touch.due && reminder.is_some() {
        // It tells what is on the devices and the reminder: what quiet hours
        // hold is neither counted nor taken for shown.
        let told = items
            .iter()
            .take_while(|item| !held || item.seq <= prev.shown_seq);
        let (told, last) = told.fold((0, 0), |(n, _), item| (n + 1, item.seq));
        row.due &= held;
        row.stale = false;
        record_show(&mut row, last, counted(told + 1), workspace, now);
        return (row, Some(Sent::Show { alert: true }));
    }
    if held {
        // A reminder that is over goes now, though what else is open waits.
        let only_reminder_up = prev.reminder_at.is_some()
            && reminder.is_none()
            && !items.iter().any(|item| item.seq <= prev.shown_seq);
        if prev.showing && only_reminder_up {
            row.showing = false;
            row.stale = false;
            return (row, Some(Sent::Clear));
        }
        return (row, None);
    }
    let alert = if row.due {
        // Something newer takes the reminder's place. What was already owed,
        // quiet hours held: it rings, however recent the last `show`.
        row.reminder_at = None;
        row.count = counted(items.len());
        prev.due || prev.shown_at.is_none_or(|at| now - at >= ALERT_GAP_MS)
    } else if row.stale || (!prev.showing && grew && touch.reopened && from_others(prev, items)) {
        false
    } else {
        return (row, None);
    };
    row.due = false;
    row.stale = false;
    let count = row.count;
    record_show(&mut row, newest_seq, count, workspace, now);
    (row, Some(Sent::Show { alert }))
}

/// Notes what a `show` going out now tells the devices.
fn record_show(row: &mut PushIssue, newest_seq: i64, count: u32, workspace: &str, now: i64) {
    row.showing = true;
    row.shown_at = Some(now);
    row.shown_seq = newest_seq;
    row.shown_count = count;
    row.shown_workspace = workspace.to_string();
}

/// Whether anything open came from someone else: a push never shows a human
/// only their own doing (a request they asked themselves).
fn from_others(prev: &PushIssue, items: &[OpenItem]) -> bool {
    items.iter().any(|item| item.actor != prev.member_id)
}

/// The slug of the workspace an issue is in, a deleted one too.
fn workspace_of(store: &dyn Store, issue: &IssueId) -> Result<String> {
    match store.workspace_of_project(issue.project())? {
        Some(id) => slug_of(store, &id),
        None => Ok(String::new()),
    }
}

fn slug_of(store: &dyn Store, workspace: &str) -> Result<String> {
    Ok(store.places()?.slugs.remove(workspace).unwrap_or_default())
}

/// The `show` of an issue: the reminder when one is up, or else the newest of
/// the items.
fn shown(
    store: &dyn Store,
    humans: &mut Humans,
    issue: &IssueId,
    items: &[OpenItem],
    reminder: Option<i64>,
    alert: bool,
) -> Result<Show> {
    let found = store.issue(issue)?;
    let count = items.len() + usize::from(reminder.is_some());
    let (newest, open) = match reminder {
        Some(due_at) => {
            // The issue's own clock time: only a client that does not know
            // the kind shows it.
            let time = found.as_ref().and_then(|i| i.due_time.as_deref());
            let newest = Newest {
                kind: Kind::Due,
                actor: String::new(),
                actor_id: String::new(),
                text: format!("{DUE_NOW} · {}", time.unwrap_or_default()),
                due_at: Some(due_at),
            };
            (newest, Open::Issue(issue.key().to_string()))
        }
        None => newest_of(humans, issue, items)?,
    };
    Ok(Show {
        issue: issue.clone(),
        workspace: workspace_of(store, issue)?,
        title: found.map(|i| i.title).unwrap_or_default(),
        count,
        alert,
        newest,
        open,
    })
}

fn newest_of(humans: &mut Humans, issue: &IssueId, items: &[OpenItem]) -> Result<(Newest, Open)> {
    let newest = items.last().expect("a show has an open item");
    let (kind, open) = match &newest.kind {
        OpenItemKind::Request(id) => (Kind::Request, Open::Request(id.clone())),
        OpenItemKind::Notification(NotificationKind::Reply) => {
            (Kind::Reply, Open::Issue(issue.key().to_string()))
        }
        OpenItemKind::Notification(_) => (Kind::Mention, Open::Issue(issue.key().to_string())),
    };
    let mut names = HashMap::new();
    for id in crate::push::payload::mentioned(&newest.text).chain([newest.actor.as_str()]) {
        if !names.contains_key(id) {
            names.insert(id.to_string(), humans.name(id)?);
        }
    }
    let name = |id: &str| names.get(id).cloned().flatten();
    let newest = Newest {
        kind,
        actor: name(&newest.actor).unwrap_or_else(|| newest.actor.clone()),
        actor_id: newest.actor.clone(),
        text: one_line(&newest.text, name),
        due_at: None,
    };
    Ok((newest, open))
}

/// Members looked up once per step: names, and settings for the humans who
/// can still get pushes.
struct Humans<'a> {
    store: &'a dyn Store,
    names: HashMap<String, Option<String>>,
    settings: HashMap<String, Option<NotificationSettings>>,
}

impl<'a> Humans<'a> {
    fn new(store: &'a dyn Store) -> Humans<'a> {
        Humans {
            store,
            names: HashMap::new(),
            settings: HashMap::new(),
        }
    }

    fn name(&mut self, id: &str) -> Result<Option<String>> {
        if let Some(name) = self.names.get(id) {
            return Ok(name.clone());
        }
        let name = self.store.member(id)?.map(|m| m.name);
        self.names.insert(id.to_string(), name.clone());
        Ok(name)
    }

    /// The settings of an active human; nothing for agents and the revoked.
    fn settings(&mut self, id: &str) -> Result<Option<NotificationSettings>> {
        if let Some(settings) = self.settings.get(id) {
            return Ok(settings.clone());
        }
        let human = self
            .store
            .member(id)?
            .is_some_and(|m| m.kind == MemberKind::Human && m.revoked_at.is_none());
        let settings = if human {
            Some(self.store.notification_settings(id)?)
        } else {
            None
        };
        self.settings.insert(id.to_string(), settings.clone());
        Ok(settings)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::apply::fixtures::ByKey;
    use crate::apply::fixtures::{hashed, payload_id, Team, T0};
    use crate::apply::SETTLE_MS;
    use crate::model::{
        Actor, AnswerDraft, Block, BlockValue, CodeKind, Command, InboxMark, IssueDraft,
        IssuePatch, NotificationsPatch, QuietPatch, Resolution, Status,
    };
    use crate::push::payload::{Kind, Newest, Open, Show};
    use crate::store::SqliteStore;
    use crate::workspace::FIRST_SLUG;

    const MADRID: &str = "Europe/Madrid";
    const ISSUE_TITLE: &str = "First";
    const ANA_NAME: &str = "Ana Ruiz";
    const BO_NAME: &str = "Bo Lee";
    const BOT_NAME: &str = "Forge";
    const LATER: i64 = T0 + 10 * ALERT_GAP_MS;
    const HOME: &str = "home";

    fn mention(id: &str) -> String {
        format!("@{{{id}}}")
    }

    fn comment(team: &Team, by: &str, body: &str, reply_to: Option<&str>, now: i64) -> String {
        let events = team
            .run(
                &Actor::Member(by.into()),
                Command::CreateComment {
                    idempotency_key: None,
                    attachments: vec![],
                    reply_to: reply_to.map(str::to_string),
                    issue_key: team.issue.clone(),
                    body: body.into(),
                },
                now,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn describe(team: &Team, by: &str, text: &str, now: i64) {
        let patch = IssuePatch {
            description: Some(text.into()),
            ..IssuePatch::default()
        };
        let key = team.issue.clone();
        team.run(
            &Actor::Member(by.into()),
            Command::UpdateIssue { key, patch },
            now,
        )
        .unwrap();
        team.run(&Actor::System, Command::SettleText, now + SETTLE_MS + 1)
            .unwrap();
    }

    fn ask(team: &Team, to: &str, title: &str, now: i64) -> String {
        let events = team
            .run(
                &team.agent(),
                Command::CreateRequest {
                    issue_key: team.issue.clone(),
                    to: to.into(),
                    title: title.into(),
                    app: None,
                    blocks: vec![Block::FreeText {
                        id: String::new(),
                        label: None,
                        placeholder: None,
                        optional: false,
                    }],
                },
                now,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn answer(team: &Team, by: &str, id: &str, now: i64) {
        let answer = AnswerDraft::value("free_text", BlockValue::FreeText { text: "Yes".into() });
        team.run(
            &Actor::Member(by.into()),
            Command::AnswerRequest {
                id: id.into(),
                answer,
            },
            now,
        )
        .unwrap();
    }

    /// Marks everything on the team's issue so far read, and archived too
    /// when `archive`.
    fn mark(team: &Team, by: &str, archive: bool, now: i64) {
        let head = team.store.head_seq().unwrap();
        let mark = InboxMark::asked(&team.issue, head, if archive { head } else { 0 });
        team.run(
            &Actor::Member(by.into()),
            Command::MarkInbox { marks: vec![mark] },
            now,
        )
        .unwrap();
    }

    fn set(team: &Team, member: &str, patch: NotificationsPatch, now: i64) {
        team.run(
            &Actor::Member(member.into()),
            Command::UpdateNotifications { patch },
            now,
        )
        .unwrap();
    }

    /// Quiet from 22:00 to 08:00 in Madrid.
    fn nights_off(team: &Team, member: &str) {
        let quiet = QuietPatch {
            enabled: Some(true),
            from: Some("22:00".into()),
            to: Some("08:00".into()),
            tz: Some(MADRID.into()),
            ..QuietPatch::default()
        };
        let patch = NotificationsPatch {
            quiet: Some(quiet),
            ..NotificationsPatch::default()
        };
        set(team, member, patch, T0);
    }

    /// A Madrid wall-clock time, `2026-12-22T23:30` style, as ms.
    fn madrid(local: &str) -> i64 {
        format!("{local}:00[{MADRID}]")
            .parse::<jiff::Zoned>()
            .unwrap()
            .timestamp()
            .as_millisecond()
    }

    fn sent(team: &Team, now: i64) -> Vec<Outgoing> {
        step(&team.store, now, 0).unwrap()
    }

    fn shows(team: &Team, now: i64) -> Vec<Show> {
        sent(team, now)
            .into_iter()
            .filter_map(|o| match o.message {
                Message::Show(show) => Some(show),
                Message::Clear { .. } => None,
            })
            .collect()
    }

    fn show(team: &Team, count: usize, alert: bool, newest: Newest, open: Open) -> Show {
        Show {
            issue: team.store.id_of(&team.issue),
            workspace: FIRST_SLUG.into(),
            title: ISSUE_TITLE.into(),
            count,
            alert,
            newest,
            open,
        }
    }

    fn newest(kind: Kind, by: (&str, &str), text: &str) -> Newest {
        Newest {
            kind,
            actor: by.1.into(),
            actor_id: by.0.into(),
            text: text.into(),
            due_at: None,
        }
    }

    fn to(member: &str, message: Message) -> Outgoing {
        Outgoing {
            member: member.into(),
            message,
        }
    }

    fn clear(team: &Team, member: &str) -> Outgoing {
        let message = Message::Clear {
            issue: team.store.id_of(&team.issue),
            workspace: FIRST_SLUG.into(),
        };
        to(member, message)
    }

    #[test]
    fn a_mention_by_someone_else_shows_the_comment() {
        let team = Team::new();
        sent(&team, T0);
        comment(
            &team,
            &team.bo,
            &format!("{} have a look", mention(&team.ana)),
            None,
            T0,
        );

        let out = sent(&team, T0);

        let text = format!("@{ANA_NAME} have a look");
        let expected = show(
            &team,
            1,
            true,
            newest(Kind::Mention, (&team.bo, BO_NAME), &text),
            Open::Issue(team.issue.clone()),
        );
        assert_eq!(out, [to(&team.ana, Message::Show(expected))]);
        assert_eq!(sent(&team, T0), [], "each event is read once");
    }

    #[test]
    fn an_answer_to_their_comment_shows_as_a_reply() {
        let team = Team::new();
        let theirs = comment(&team, &team.ana, "Ship it?", None, T0);
        sent(&team, T0);
        comment(&team, &team.bo, "Not yet", Some(&theirs), T0);

        let out = shows(&team, T0);

        assert_eq!(out.len(), 1);
        assert_eq!(
            out[0].newest,
            newest(Kind::Reply, (&team.bo, BO_NAME), "Not yet")
        );
    }

    #[test]
    fn a_description_that_newly_mentions_them_shows_as_a_mention() {
        let team = Team::new();
        sent(&team, T0);
        describe(
            &team,
            &team.bo,
            &format!("Owner: {}", mention(&team.ana)),
            T0,
        );

        let out = shows(&team, T0 + SETTLE_MS + 1);

        let text = format!("Owner: @{ANA_NAME}");
        assert_eq!(out.len(), 1);
        assert_eq!(
            out[0].newest,
            newest(Kind::Mention, (&team.bo, BO_NAME), &text)
        );
    }

    #[test]
    fn a_request_shows_and_opens_the_request() {
        let team = Team::new();
        sent(&team, T0);
        let id = ask(&team, &team.ana, "Which name?", T0);

        let out = sent(&team, T0);

        let expected = show(
            &team,
            1,
            true,
            newest(Kind::Request, (&team.bot, BOT_NAME), "Which name?"),
            Open::Request(id),
        );
        assert_eq!(out, [to(&team.ana, Message::Show(expected))]);
    }

    #[test]
    fn a_mention_after_a_request_opens_the_issue() {
        let team = Team::new();
        ask(&team, &team.ana, "Which name?", T0);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);

        let out = shows(&team, LATER);

        assert_eq!(out.len(), 1);
        assert_eq!(out[0].count, 2);
        assert_eq!(out[0].open, Open::Issue(team.issue.clone()));
    }

    #[test]
    fn two_requests_open_the_newest_one() {
        let team = Team::new();
        ask(&team, &team.ana, "Which name?", T0);
        sent(&team, T0);
        let newest = ask(&team, &team.ana, "And the colour?", LATER);

        let out = shows(&team, LATER);

        assert_eq!(out.len(), 1);
        assert_eq!(out[0].count, 2);
        assert_eq!(out[0].open, Open::Request(newest));
    }

    #[test]
    fn answering_the_newest_request_opens_the_remaining_one_silently() {
        let team = Team::new();
        let first = ask(&team, &team.ana, "Which name?", T0);
        let second = ask(&team, &team.ana, "And the colour?", T0);
        sent(&team, T0);
        answer(&team, &team.ana, &second, LATER);

        let out = shows(&team, LATER);

        assert_eq!(out.len(), 1);
        assert_eq!((out[0].count, out[0].alert), (1, false));
        assert_eq!(out[0].open, Open::Request(first));
    }

    #[test]
    fn a_count_that_falls_updates_the_notification_silently() {
        let team = Team::new();
        let first = ask(&team, &team.ana, "Which name?", T0);
        ask(&team, &team.ana, "And the colour?", T0);
        sent(&team, T0);
        answer(&team, &team.ana, &first, LATER);

        let out = shows(&team, LATER);

        assert_eq!(out.len(), 1);
        assert_eq!((out[0].count, out[0].alert), (1, false));
    }

    #[test]
    fn their_own_actions_never_push() {
        let team = Team::new();
        sent(&team, T0);
        let theirs = comment(&team, &team.ana, &mention(&team.ana), None, T0);
        comment(&team, &team.ana, "And me", Some(&theirs), T0);

        assert_eq!(sent(&team, T0), []);
    }

    #[test]
    fn nothing_pushes_from_an_issue_they_cannot_see() {
        let team = Team::new();
        let bo = Actor::Member(team.bo.clone());
        let personal = team
            .store
            .projects()
            .unwrap()
            .into_iter()
            .find(|p| p.owner_id.as_deref() == Some(team.bo.as_str()))
            .unwrap();
        let draft = IssueDraft {
            project_id: personal.id,
            title: "Private".into(),
            description: None,
            status: None,
            note: None,
            assignee_id: None,
            epic_id: None,
            due_date: None,
            due_time: None,
            due_tz: None,
            complexity: None,
            labels: vec![],
            parent: None,
            files: vec![],
        };
        let created = team.run(&bo, Command::CreateIssue(draft), T0).unwrap();
        let key = created[0].issue_key.clone().unwrap();
        sent(&team, T0);
        team.run(
            &bo,
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: key,
                body: mention(&team.ana),
            },
            T0,
        )
        .unwrap();

        assert_eq!(sent(&team, T0), []);
    }

    #[test]
    fn agents_get_no_pushes() {
        let team = Team::new();
        sent(&team, T0);
        comment(&team, &team.ana, &mention(&team.bot), None, T0);

        assert_eq!(sent(&team, T0), []);
    }

    #[test]
    fn a_kind_turned_off_never_shows() {
        let off = |requests, mentions, replies| NotificationsPatch {
            requests,
            mentions,
            replies,
            ..NotificationsPatch::default()
        };
        let cases: [(&str, NotificationsPatch); 3] = [
            ("requests", off(Some(false), None, None)),
            ("mentions", off(None, Some(false), None)),
            ("replies", off(None, None, Some(false))),
        ];
        for (kind, patch) in cases {
            let team = Team::new();
            let theirs = comment(&team, &team.ana, "Ship it?", None, T0);
            set(&team, &team.ana, patch, T0);
            sent(&team, T0);
            ask(&team, &team.ana, "Which name?", T0);
            comment(&team, &team.bo, &mention(&team.ana), None, T0);
            describe(&team, &team.bo, &mention(&team.ana), T0);
            comment(&team, &team.bo, "Not yet", Some(&theirs), T0);

            let out = shows(&team, LATER);

            let kinds: Vec<Kind> = match out.as_slice() {
                [only] => vec![only.newest.kind],
                _ => panic!("{kind}: {out:?}"),
            };
            let counted = out[0].count;
            match kind {
                "requests" => assert_eq!((kinds, counted), (vec![Kind::Reply], 3), "{kind}"),
                "mentions" => assert_eq!((kinds, counted), (vec![Kind::Reply], 2), "{kind}"),
                _ => assert_eq!((kinds, counted), (vec![Kind::Mention], 3), "{kind}"),
            }
        }
    }

    #[test]
    fn a_clear_goes_out_even_for_a_kind_turned_off_since() {
        let team = Team::new();
        let id = ask(&team, &team.ana, "Which name?", T0);
        sent(&team, T0);
        let off = NotificationsPatch {
            requests: Some(false),
            ..NotificationsPatch::default()
        };
        set(&team, &team.ana, off, T0);
        answer(&team, &team.ana, &id, T0);

        assert_eq!(sent(&team, T0), [clear(&team, &team.ana)]);
    }

    #[test]
    fn a_burst_alerts_once_and_alerts_again_after_two_quiet_minutes() {
        let team = Team::new();
        sent(&team, T0);
        let alerts = |now: i64| -> Vec<(usize, bool)> {
            comment(&team, &team.bo, &mention(&team.ana), None, now);
            shows(&team, now)
                .into_iter()
                .map(|s| (s.count, s.alert))
                .collect()
        };

        let first = alerts(T0);
        let soon = alerts(T0 + ALERT_GAP_MS - 1);
        let after_a_pause = alerts(T0 + ALERT_GAP_MS - 1 + ALERT_GAP_MS);

        assert_eq!(first, [(1, true)]);
        assert_eq!(soon, [(2, false)]);
        assert_eq!(after_a_pause, [(3, true)]);
    }

    #[test]
    fn reading_or_archiving_clears_the_issue() {
        for archive in [false, true] {
            let team = Team::new();
            comment(&team, &team.bo, &mention(&team.ana), None, T0);
            sent(&team, T0);
            mark(&team, &team.ana, archive, T0);

            assert_eq!(
                sent(&team, T0),
                [clear(&team, &team.ana)],
                "archive: {archive}"
            );
        }
    }

    #[test]
    fn who_leaves_the_workspace_has_its_issues_cleared_and_gets_nothing_more() {
        let team = Team::new();
        comment(&team, &team.ana, &mention(&team.bo), None, T0);
        assert_eq!(shows(&team, T0).len(), 1);
        let leave = Command::RemoveMember {
            member: team.bo.clone(),
        };
        team.run(&team.human(), leave, T0).unwrap();

        assert_eq!(sent(&team, T0), [clear(&team, &team.bo)]);
        comment(&team, &team.ana, &mention(&team.bo), None, T0);
        assert_eq!(sent(&team, T0), []);
    }

    #[test]
    fn deleting_a_workspace_clears_its_issues_and_says_which_workspace_it_was() {
        let team = Team::new();
        let run = |actor: &Actor, command: Command| team.run_in(actor, HOME, command, T0).unwrap();
        let create = Command::CreateWorkspace {
            name: "Home".into(),
            slug: HOME.into(),
        };
        let home = payload_id(&team.run(&team.human(), create, T0).unwrap()[0]);
        let code_hash = hashed("home");
        run(
            &team.human(),
            Command::CreateConnectCode {
                code_hash: code_hash.clone(),
            },
        );
        let come_in = Command::JoinWorkspace {
            kind: CodeKind::Connect,
            code_hash,
        };
        team.run(&team.agent(), come_in, T0).unwrap();
        let own = team
            .store
            .projects()
            .unwrap()
            .into_iter()
            .find(|p| p.workspace_id == home && p.owner_id.as_ref() == Some(&team.ana));
        let own = own.unwrap();
        run(
            &team.human(),
            Command::InviteProjectAgent {
                project_id: own.id.clone(),
                member: team.bot.clone(),
            },
        );
        let made = Command::CreateIssue(IssueDraft {
            project_id: own.id.clone(),
            title: "Paint".into(),
            ..IssueDraft::default()
        });
        let made = run(&team.agent(), made);
        let issue = made[0].issue.clone().unwrap();
        let comment = Command::CreateComment {
            idempotency_key: None,
            issue_key: issue.key().into(),
            body: mention(&team.ana),
            reply_to: None,
            attachments: vec![],
        };
        run(&team.agent(), comment);
        assert_eq!(shows(&team, T0).len(), 1);

        run(&team.human(), Command::DeleteWorkspace);
        let cleared = Message::Clear {
            issue,
            workspace: HOME.into(),
        };
        assert_eq!(sent(&team, T0), [to(&team.ana, cleared)]);
    }

    #[test]
    fn a_transferred_project_moves_what_is_up_and_clears_it_for_who_lost_it() {
        let team = Team::new();
        let create = Command::CreateWorkspace {
            name: "Home".into(),
            slug: HOME.into(),
        };
        team.run(&team.human(), create, T0).unwrap();
        let both = format!("{} {}", mention(&team.ana), mention(&team.bo));
        comment(&team, &team.bot, &both, None, T0);
        assert_eq!(shows(&team, T0).len(), 2);

        let gone = clear(&team, &team.bo);
        let transfer = Command::TransferProject {
            project: "TST".into(),
            to: HOME.into(),
        };
        team.run_in(&team.human(), FIRST_SLUG, transfer, LATER)
            .unwrap();

        let out = sent(&team, LATER);
        assert_eq!(out.len(), 2);
        assert!(out.contains(&gone));
        let moved = out.into_iter().find(|o| o.member == team.ana).unwrap();
        let Message::Show(show) = moved.message else {
            panic!("Ana still has it open");
        };
        assert_eq!((&*show.workspace, show.count, show.alert), (HOME, 1, false));
    }

    #[test]
    fn answering_or_withdrawing_the_request_clears_the_issue() {
        let team = Team::new();
        let id = ask(&team, &team.ana, "Which name?", T0);
        sent(&team, T0);
        answer(&team, &team.ana, &id, T0);
        assert_eq!(sent(&team, T0), [clear(&team, &team.ana)]);

        let id = ask(&team, &team.ana, "And the colour?", LATER);
        sent(&team, LATER);
        let withdraw = Command::ResolveRequest {
            id,
            resolution: Resolution::Withdrawn { reason: None },
        };
        team.run(&team.agent(), withdraw, LATER).unwrap();
        assert_eq!(sent(&team, LATER), [clear(&team, &team.ana)]);
    }

    #[test]
    fn taking_an_answer_back_shows_the_request_again_without_alerting() {
        let team = Team::new();
        let id = ask(&team, &team.ana, "Which name?", T0);
        sent(&team, T0);
        answer(&team, &team.ana, &id, LATER);
        sent(&team, LATER);
        let ana = Actor::Member(team.ana.clone());
        team.run(&ana, Command::ReopenRequest { id: id.clone() }, LATER)
            .unwrap();

        let out = shows(&team, LATER);

        assert_eq!(out.len(), 1);
        assert_eq!((out[0].count, out[0].alert), (1, false));
        assert_eq!(out[0].open, Open::Request(id));
    }

    #[test]
    fn quiet_hours_hold_a_show_and_release_it_once_when_they_end() {
        let team = Team::new();
        nights_off(&team, &team.ana);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        comment(&team, &team.bo, "Also this", None, T0);
        comment(
            &team,
            &team.bo,
            &format!("{} and this", mention(&team.ana)),
            None,
            T0,
        );

        let at_night = sent(&team, madrid("2026-12-22T23:30"));
        let before_eight = sent(&team, madrid("2026-12-23T07:59"));
        let at_eight = shows(&team, madrid("2026-12-23T08:00"));
        let after = sent(&team, madrid("2026-12-23T08:01"));

        assert_eq!(at_night, []);
        assert_eq!(before_eight, []);
        let text = format!("@{ANA_NAME} and this");
        let expected = show(
            &team,
            2,
            true,
            newest(Kind::Mention, (&team.bo, BO_NAME), &text),
            Open::Issue(team.issue.clone()),
        );
        assert_eq!(at_eight, [expected]);
        assert_eq!(after, []);
    }

    /// Two requests up, then `answered` of them answered during the night.
    /// What goes out when it ends, and the request still pending.
    fn answered_overnight(answered: usize) -> (Vec<Show>, String) {
        let team = Team::new();
        nights_off(&team, &team.ana);
        let ids = [
            ask(&team, &team.ana, "Which name?", T0),
            ask(&team, &team.ana, "And the colour?", T0),
        ];
        sent(&team, madrid("2026-12-22T21:00"));
        answer(&team, &team.ana, &ids[answered], T0);
        assert_eq!(sent(&team, madrid("2026-12-22T23:30")), []);

        let at_eight = shows(&team, madrid("2026-12-23T08:00"));

        assert_eq!(sent(&team, madrid("2026-12-23T08:01")), [], "only once");
        (at_eight, ids[1 - answered].clone())
    }

    #[test]
    fn a_count_that_fell_during_quiet_hours_is_updated_silently_when_they_end() {
        let (out, left) = answered_overnight(0);

        assert_eq!(out.len(), 1);
        assert_eq!((out[0].count, out[0].alert), (1, false));
        assert_eq!(out[0].open, Open::Request(left));
    }

    #[test]
    fn a_newest_request_closed_during_quiet_hours_no_longer_takes_the_tap() {
        let (out, left) = answered_overnight(1);

        assert_eq!(out.len(), 1);
        assert_eq!((out[0].count, out[0].alert), (1, false));
        assert_eq!(out[0].open, Open::Request(left));
    }

    #[test]
    fn what_came_back_to_what_is_up_during_quiet_hours_is_not_sent_again() {
        let team = Team::new();
        nights_off(&team, &team.ana);
        let id = ask(&team, &team.ana, "Which name?", T0);
        ask(&team, &team.ana, "And the colour?", T0);
        sent(&team, madrid("2026-12-22T21:00"));
        answer(&team, &team.ana, &id, T0);
        sent(&team, madrid("2026-12-22T23:30"));
        let ana = Actor::Member(team.ana.clone());
        team.run(&ana, Command::ReopenRequest { id }, T0).unwrap();
        sent(&team, madrid("2026-12-22T23:45"));

        assert_eq!(sent(&team, madrid("2026-12-23T08:00")), []);
    }

    #[test]
    fn taking_back_an_answer_in_the_same_turn_sends_nothing_for_what_is_still_up() {
        let team = Team::new();
        ask(&team, &team.ana, "Which name?", T0);
        let id = ask(&team, &team.ana, "And the colour?", T0);
        nights_off(&team, &team.ana);
        sent(&team, madrid("2026-12-22T21:00"));
        answer(&team, &team.ana, &id, T0);
        sent(&team, madrid("2026-12-22T23:30"));
        let ana = Actor::Member(team.ana.clone());
        team.run(&ana, Command::ReopenRequest { id }, T0).unwrap();

        assert_eq!(sent(&team, madrid("2026-12-23T08:00")), []);
    }

    #[test]
    fn turning_quiet_hours_off_or_moving_the_window_updates_what_is_out_of_date() {
        let off = QuietPatch {
            enabled: Some(false),
            ..QuietPatch::default()
        };
        let moved = QuietPatch {
            from: Some("01:00".into()),
            ..QuietPatch::default()
        };
        for quiet in [off, moved] {
            let team = Team::new();
            nights_off(&team, &team.ana);
            let id = ask(&team, &team.ana, "Which name?", T0);
            ask(&team, &team.ana, "And the colour?", T0);
            sent(&team, madrid("2026-12-22T21:00"));
            answer(&team, &team.ana, &id, T0);
            sent(&team, madrid("2026-12-22T23:30"));
            let patch = NotificationsPatch {
                quiet: Some(quiet.clone()),
                ..NotificationsPatch::default()
            };
            set(&team, &team.ana, patch, T0);

            let out = shows(&team, madrid("2026-12-22T23:45"));

            let got: Vec<(usize, bool)> = out.iter().map(|s| (s.count, s.alert)).collect();
            assert_eq!(got, [(1, false)], "{quiet:?}");
        }
    }

    /// Ana's mention up, then the project moved to another workspace while
    /// her quiet hours hold.
    fn moved_overnight() -> Team {
        let team = Team::new();
        nights_off(&team, &team.ana);
        let create = Command::CreateWorkspace {
            name: "Home".into(),
            slug: HOME.into(),
        };
        team.run(&team.human(), create, T0).unwrap();
        comment(&team, &team.bot, &mention(&team.ana), None, T0);
        sent(&team, madrid("2026-12-22T21:00"));
        let transfer = Command::TransferProject {
            project: "TST".into(),
            to: HOME.into(),
        };
        team.run_in(&team.human(), FIRST_SLUG, transfer, T0)
            .unwrap();
        assert_eq!(sent(&team, madrid("2026-12-22T23:30")), []);
        team
    }

    #[test]
    fn a_project_moved_during_quiet_hours_moves_what_is_up_when_they_end() {
        let team = moved_overnight();

        let out = shows(&team, madrid("2026-12-23T08:00"));

        let got: Vec<(&str, usize, bool)> = out
            .iter()
            .map(|s| (&*s.workspace, s.count, s.alert))
            .collect();
        assert_eq!(got, [(HOME, 1, false)]);
    }

    #[test]
    fn a_clear_after_an_unsent_move_names_the_workspace_on_the_device() {
        let team = moved_overnight();
        let head = team.store.head_seq().unwrap();
        let read = Command::MarkInbox {
            marks: vec![InboxMark::asked("TST-1", head, 0)],
        };
        team.run_in(&Actor::Member(team.ana.clone()), HOME, read, T0)
            .unwrap();

        let out = sent(&team, madrid("2026-12-22T23:45"));

        let got: Vec<&str> = out
            .iter()
            .map(|o| match &o.message {
                Message::Clear { workspace, .. } => &**workspace,
                Message::Show(show) => panic!("nothing is open: {show:?}"),
            })
            .collect();
        assert_eq!(got, [FIRST_SLUG]);
    }

    #[test]
    fn what_they_read_during_quiet_hours_is_never_sent() {
        let team = Team::new();
        nights_off(&team, &team.ana);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, madrid("2026-12-22T23:30"));
        mark(&team, &team.ana, false, T0);

        let while_quiet = sent(&team, madrid("2026-12-22T23:45"));
        let at_eight = sent(&team, madrid("2026-12-23T08:00"));

        assert_eq!(while_quiet, []);
        assert_eq!(at_eight, []);
    }

    #[test]
    fn a_release_needs_something_new_left_not_just_something_open() {
        let team = Team::new();
        nights_off(&team, &team.ana);
        ask(&team, &team.ana, "Which name?", T0);
        sent(&team, madrid("2026-12-22T21:00"));
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, madrid("2026-12-22T23:30"));
        mark(&team, &team.ana, false, T0);
        sent(&team, madrid("2026-12-22T23:45"));

        assert_eq!(sent(&team, madrid("2026-12-23T08:00")), []);
    }

    #[test]
    fn a_clear_goes_out_during_quiet_hours() {
        let team = Team::new();
        nights_off(&team, &team.ana);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, madrid("2026-12-22T21:00"));
        mark(&team, &team.ana, false, T0);

        assert_eq!(
            sent(&team, madrid("2026-12-22T23:00")),
            [clear(&team, &team.ana)]
        );
    }

    #[test]
    fn a_held_show_survives_a_restart() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("zirkular.db");
        let team = Team::on(SqliteStore::open(&path).unwrap());
        nights_off(&team, &team.ana);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        assert_eq!(sent(&team, madrid("2026-12-22T23:30")), []);
        let ana = team.ana.clone();
        drop(team);

        let reopened = SqliteStore::open(&path).unwrap();
        let out = step(&reopened, madrid("2026-12-23T08:00"), 0).unwrap();

        assert_eq!(out.len(), 1);
        assert_eq!(out[0].member, ana);
    }

    const DAY: &str = "2100-06-22";
    const DUE_TEXT: &str = "Due now · 15:00";

    /// A Madrid wall-clock time on the day the tests are about.
    fn on_day(time: &str) -> i64 {
        madrid(&format!("{DAY}T{time}"))
    }

    fn update(team: &Team, patch: IssuePatch, now: i64) {
        let key = team.issue.clone();
        team.run(&team.human(), Command::UpdateIssue { key, patch }, now)
            .unwrap();
    }

    fn assign(team: &Team, to: &str, now: i64) {
        let patch = IssuePatch {
            assignee_id: Some(Some(to.into())),
            ..IssuePatch::default()
        };
        update(team, patch, now);
    }

    /// Ana sets the issue's due time, in Madrid.
    fn due(team: &Team, time: &str, now: i64) {
        let patch = IssuePatch {
            due_date: Some(Some(DAY.into())),
            due_time: Some(Some(time.into())),
            due_tz: Some(Some(MADRID.into())),
            ..IssuePatch::default()
        };
        update(team, patch, now);
    }

    fn move_status(team: &Team, status: Status, now: i64) {
        let patch = IssuePatch {
            status: Some(status),
            ..IssuePatch::default()
        };
        update(team, patch, now);
    }

    /// Ana's issue, due at 15:00, with the log read.
    fn due_at_three() -> Team {
        let team = Team::new();
        assign(&team, &team.ana, T0);
        due(&team, "15:00", T0);
        sent(&team, T0);
        team
    }

    fn reminder(team: &Team, count: usize, alert: bool) -> Show {
        let newest = Newest {
            kind: Kind::Due,
            actor: String::new(),
            actor_id: String::new(),
            text: DUE_TEXT.into(),
            due_at: Some(on_day("15:00")),
        };
        show(team, count, alert, newest, Open::Issue(team.issue.clone()))
    }

    #[test]
    fn a_due_time_rings_its_assignee_when_it_comes() {
        let team = due_at_three();
        assert_eq!(sent(&team, on_day("14:59")), []);

        let out = sent(&team, on_day("15:00"));

        let expected = Message::Show(reminder(&team, 1, true));
        assert_eq!(out, [to(&team.ana, expected)]);
    }

    /// The count and alert of each `show`, and how many `clear`s.
    fn told(out: &[Outgoing]) -> Vec<Option<(Kind, usize, bool)>> {
        out.iter()
            .map(|o| match &o.message {
                Message::Show(s) => Some((s.newest.kind, s.count, s.alert)),
                Message::Clear { .. } => None,
            })
            .collect()
    }

    const CLEARED: Option<(Kind, usize, bool)> = None;

    fn rang(count: usize) -> Option<(Kind, usize, bool)> {
        Some((Kind::Due, count, true))
    }

    fn corrected(count: usize) -> Option<(Kind, usize, bool)> {
        Some((Kind::Due, count, false))
    }

    /// A pass of a process whose last one was at `looked`.
    fn pass(team: &Team, looked: i64, now: i64) -> Vec<Option<(Kind, usize, bool)>> {
        told(&step(&team.store, now, looked).unwrap())
    }

    fn set_due(team: &Team, member: &str, on: bool, now: i64) {
        let patch = NotificationsPatch {
            due: Some(on),
            ..NotificationsPatch::default()
        };
        set(team, member, patch, now);
    }

    #[test]
    fn a_due_time_rings_whoever_has_the_open_issue_and_nobody_else() {
        let team = Team::new();
        due(&team, "15:00", T0);
        assert_eq!(sent(&team, on_day("15:00")), [], "nobody has it");

        for status in [Status::Done, Status::Canceled] {
            let team = due_at_three();
            move_status(&team, status, T0);
            assert_eq!(sent(&team, on_day("15:00")), [], "{status:?}");
        }

        let team = due_at_three();
        assign(&team, &team.bot, T0);
        assert_eq!(sent(&team, on_day("15:00")), [], "an agent");

        let team = due_at_three();
        assign(&team, &team.bo, T0);
        let out = sent(&team, on_day("15:00"));
        let members: Vec<&str> = out.iter().map(|o| &*o.member).collect();
        assert_eq!(members, [&*team.bo]);
    }

    #[test]
    fn a_due_day_without_a_time_does_not_ring() {
        let team = Team::new();
        assign(&team, &team.ana, T0);
        let patch = IssuePatch {
            due_date: Some(Some(DAY.into())),
            ..IssuePatch::default()
        };
        update(&team, patch, T0);

        assert_eq!(sent(&team, madrid("2100-06-23T09:00")), []);
    }

    #[test]
    fn a_due_time_rings_in_quiet_hours() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "23:00", T0);
        sent(&team, T0);

        assert_eq!(pass(&team, 0, on_day("23:00")), [rang(1)]);
    }

    #[test]
    fn a_due_time_rings_once_and_a_moved_one_rings_again() {
        let team = due_at_three();

        assert_eq!(pass(&team, 0, on_day("15:00")), [rang(1)]);
        assert_eq!(pass(&team, 0, on_day("15:01")), []);

        due(&team, "17:00", on_day("15:02"));
        let moved = pass(&team, on_day("15:01"), on_day("15:02"));
        assert_eq!(moved, [CLEARED]);
        assert_eq!(pass(&team, on_day("16:59"), on_day("17:00")), [rang(1)]);

        due(&team, "15:00", on_day("17:01"));
        let back = pass(&team, on_day("17:00"), on_day("17:01"));
        assert_eq!(back, [CLEARED], "15:00 is past when set");
    }

    #[test]
    fn a_time_already_past_when_set_does_not_ring() {
        let team = due_at_three();
        // Passes with nothing to do record nothing.
        sent(&team, on_day("08:00"));

        due(&team, "09:00", on_day("12:00"));

        assert_eq!(pass(&team, on_day("11:59"), on_day("12:00")), []);
        assert_eq!(pass(&team, 0, on_day("12:01")), [], "after a restart");
    }

    #[test]
    fn what_becomes_true_after_the_time_does_not_ring() {
        let assigned = |team: &Team, now| assign(team, &team.ana, now);
        let reopened = |team: &Team, now| move_status(team, Status::Todo, now);
        let switched_on = |team: &Team, now| set_due(team, &team.ana, true, now);
        let restored = |team: &Team, now| {
            let key = team.issue.clone();
            team.run(&team.human(), Command::RestoreIssue { key }, now)
                .unwrap();
        };
        type Change<'a> = &'a dyn Fn(&Team, i64);
        let cases: [(&str, Change, Change); 4] = [
            (
                "assigned",
                &|team, now| assign(team, &team.bo, now),
                &assigned,
            ),
            (
                "reopened",
                &|team, now| move_status(team, Status::Done, now),
                &reopened,
            ),
            (
                "switched on",
                &|team, now| set_due(team, &team.ana, false, now),
                &switched_on,
            ),
            (
                "restored",
                &|team, now| {
                    let key = team.issue.clone();
                    team.run(&team.human(), Command::DeleteIssue { key }, now)
                        .unwrap();
                },
                &restored,
            ),
        ];
        for (case, before, after) in cases {
            let team = due_at_three();
            before(&team, on_day("14:55"));
            sent(&team, on_day("14:55"));
            sent(&team, on_day("15:00"));

            after(&team, on_day("15:04"));

            let out = pass(&team, on_day("15:03"), on_day("15:04"));
            assert!(!out.iter().any(|o| o.is_some()), "{case}: {out:?}");
        }
    }

    #[test]
    fn a_time_that_came_while_the_server_was_down_rings_when_it_is_back() {
        let team = due_at_three();

        assert_eq!(pass(&team, 0, madrid("2100-06-24T09:00")), [rang(1)]);
    }

    #[test]
    fn a_reminder_rings_right_after_another_notification() {
        let team = due_at_three();
        let at = on_day("15:00");
        comment(&team, &team.bo, &mention(&team.ana), None, at - 1);
        sent(&team, at - 1);

        assert_eq!(pass(&team, at - 1, at), [rang(2)]);
    }

    #[test]
    fn a_reminder_goes_away_when_it_is_over() {
        type Change<'a> = &'a dyn Fn(&Team, i64);
        let later = |team: &Team, now| due(team, "23:50", now);
        let cases: [(&str, Change); 5] = [
            ("done", &|team, now| move_status(team, Status::Done, now)),
            ("canceled", &|team, now| {
                move_status(team, Status::Canceled, now)
            }),
            ("deleted", &|team, now| {
                let key = team.issue.clone();
                team.run(&team.human(), Command::DeleteIssue { key }, now)
                    .unwrap();
            }),
            ("someone else", &|team, now| assign(team, &team.bo, now)),
            ("another time", &later),
        ];
        for (case, change) in cases {
            let team = due_at_three();
            // Quiet by then, to show that a clear goes anyway.
            nights_off(&team, &team.ana);
            due(&team, "23:00", T0);
            sent(&team, T0);
            sent(&team, on_day("23:00"));

            change(&team, on_day("23:05"));
            let out = sent(&team, on_day("23:05"));

            assert!(out.contains(&clear(&team, &team.ana)), "{case}: {out:?}");
        }
    }

    #[test]
    fn a_reminder_that_is_over_leaves_what_else_is_open() {
        let team = due_at_three();
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, T0);
        sent(&team, on_day("15:00"));

        move_status(&team, Status::Done, on_day("15:05"));
        let out = sent(&team, on_day("15:05"));

        assert_eq!(told(&out), [Some((Kind::Mention, 1, false))]);
    }

    #[test]
    fn something_newer_takes_the_reminders_place() {
        let team = due_at_three();
        sent(&team, on_day("15:00"));
        comment(&team, &team.bo, &mention(&team.ana), None, on_day("15:10"));

        let out = sent(&team, on_day("15:10"));
        assert_eq!(told(&out), [Some((Kind::Mention, 1, true))]);

        mark(&team, &team.ana, false, on_day("15:11"));
        assert_eq!(told(&sent(&team, on_day("15:11"))), [CLEARED]);
    }

    #[test]
    fn reading_what_is_older_keeps_the_reminder() {
        let team = due_at_three();
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, T0);
        assert_eq!(pass(&team, 0, on_day("15:00")), [rang(2)]);

        mark(&team, &team.ana, false, on_day("15:05"));

        assert_eq!(told(&sent(&team, on_day("15:05"))), [corrected(1)]);
        assert_eq!(sent(&team, on_day("15:06")), [], "and it stays");
    }

    #[test]
    fn what_quiet_hours_hold_stays_held_when_a_reminder_rings() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "07:59", T0);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, madrid("2100-06-21T23:00"));

        assert_eq!(pass(&team, 0, on_day("07:59")), [rang(1)]);
        assert_eq!(sent(&team, on_day("07:59") + 1000), [], "still quiet");
        // With a sound, though within the gap that silences a burst.
        let out = sent(&team, on_day("08:00"));

        assert_eq!(told(&out), [Some((Kind::Mention, 1, true))]);
    }

    #[test]
    fn a_reminder_in_quiet_hours_counts_what_was_already_on_the_device() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "23:00", T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, on_day("21:00"));
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, on_day("22:30"));

        assert_eq!(pass(&team, 0, on_day("23:00")), [rang(2)]);
    }

    #[test]
    fn a_reminder_that_is_over_goes_in_quiet_hours_though_something_is_held() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "23:00", T0);
        sent(&team, T0);
        sent(&team, on_day("23:00"));
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, on_day("23:05"));

        move_status(&team, Status::Done, T0);
        let out = sent(&team, on_day("23:10"));
        assert_eq!(out, [clear(&team, &team.ana)]);

        let morning = sent(&team, madrid("2100-06-23T08:00"));
        assert_eq!(told(&morning), [Some((Kind::Mention, 1, true))]);
    }

    #[test]
    fn what_quiet_hours_held_rings_right_after_a_reminder_that_is_over() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "07:59", T0);
        sent(&team, T0);
        comment(&team, &team.bo, &mention(&team.ana), None, T0);
        sent(&team, madrid("2100-06-21T23:00"));
        assert_eq!(pass(&team, 0, on_day("07:59")), [rang(1)]);
        move_status(&team, Status::Done, T0);
        assert_eq!(told(&sent(&team, on_day("07:59") + 1000)), [CLEARED]);

        let out = sent(&team, on_day("08:00"));

        assert_eq!(told(&out), [Some((Kind::Mention, 1, true))]);
    }

    #[test]
    fn a_due_switch_that_is_off_acts_forward_only() {
        let team = due_at_three();
        set_due(&team, &team.ana, false, T0);
        sent(&team, T0);
        assert_eq!(sent(&team, on_day("15:00")), []);

        let team = due_at_three();
        sent(&team, on_day("15:00"));
        set_due(&team, &team.ana, false, on_day("15:01"));
        assert_eq!(sent(&team, on_day("15:01")), [], "what is up stays");
    }

    #[test]
    fn a_move_clears_the_old_key_and_only_a_time_to_come_rings_under_the_new() {
        for (rings_before, expected) in [(true, vec![CLEARED]), (false, vec![])] {
            let team = due_at_three();
            let other = Command::CreateProject {
                key: "OTH".into(),
                name: "Other".into(),
            };
            team.run(&team.human(), other, T0).unwrap();
            let moved_at = if rings_before { "15:05" } else { "14:00" };
            if rings_before {
                sent(&team, on_day("15:00"));
            }
            let project = team
                .store
                .projects()
                .unwrap()
                .into_iter()
                .find(|p| p.key == "OTH")
                .unwrap();
            let command = Command::MoveToProject {
                key: team.issue.clone(),
                project: project.id.to_string(),
            };
            team.run(&team.human(), command, on_day(moved_at)).unwrap();

            assert_eq!(told(&sent(&team, on_day(moved_at))), expected);
            let later = sent(&team, on_day("15:10"));
            if rings_before {
                assert_eq!(later, []);
            } else {
                let [Outgoing {
                    message: Message::Show(show),
                    ..
                }] = later.as_slice()
                else {
                    panic!("{later:?}");
                };
                assert_eq!(show.issue.key().to_string(), "OTH-1");
            }
        }
    }

    #[test]
    fn a_stream_that_opens_hears_a_reminder_again_unsilenced() {
        let team = due_at_three();
        nights_off(&team, &team.ana);
        due(&team, "23:00", T0);
        sent(&team, T0);
        sent(&team, on_day("23:00"));

        let heard = up(&team.store, &team.ana, Some(0), on_day("23:30")).unwrap();

        let issue = team.store.id_of(&team.issue);
        assert_eq!(heard.issues, [(FIRST_SLUG.to_string(), issue)]);
        let got: Vec<(Kind, usize, bool)> = heard
            .replay
            .iter()
            .filter_map(|(_, message)| match message {
                Message::Show(s) => Some((s.newest.kind, s.count, s.alert)),
                Message::Clear { .. } => None,
            })
            .collect();
        assert_eq!(got, [(Kind::Due, 1, true)]);
    }

    #[test]
    fn a_reminder_survives_a_restart_without_ringing_again() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("zirkular.db");
        let team = Team::on(SqliteStore::open(&path).unwrap());
        assign(&team, &team.ana, T0);
        due(&team, "15:00", T0);
        sent(&team, T0);
        assert_eq!(pass(&team, 0, on_day("15:00")), [rang(1)]);
        drop(team);

        let reopened = SqliteStore::open(&path).unwrap();

        assert_eq!(step(&reopened, on_day("15:01"), 0).unwrap(), []);
    }

    #[test]
    fn a_pass_with_nothing_to_do_writes_nothing() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("zirkular.db");
        let team = Team::on(SqliteStore::open(&path).unwrap());
        assign(&team, &team.ana, T0);
        due(&team, "15:00", T0);
        sent(&team, T0);
        sent(&team, on_day("15:00"));
        // Changes with each commit of another connection that writes.
        let other = rusqlite::Connection::open(&path).unwrap();
        let version = || -> i64 {
            other
                .query_row("PRAGMA data_version", [], |r| r.get(0))
                .unwrap()
        };
        let before = version();

        for time in ["15:01", "15:02", "18:00"] {
            sent(&team, on_day(time));
        }

        assert_eq!(version(), before);
    }
}
