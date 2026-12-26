//! IssueFiles on issues (law 21). The bytes are stored before the command runs, under
//! their sha256 (see `crate::issue_files`); the command only decides whether the
//! file may join the issue and writes its metadata to the log.

use super::tracker::{find_issue, no_issue};
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events;
use crate::model::{Effect, Event, Issue, IssueFile, IssueId, NewEvent, PendingFile};
use crate::store::Tx;

use super::restore::undoable;

pub const MAX_NAME_CHARS: usize = 255;
/// IssueFiles one comment can take in with it.
pub const MAX_PER_COMMENT: usize = 20;
/// Pending files one new issue can take in with it.
pub const MAX_ON_CREATE: usize = 20;
const SHA256_HEX_CHARS: usize = 64;

pub(super) struct NewAttachment<'a> {
    pub issue_key: &'a str,
    pub comment_id: Option<&'a str>,
    pub name: &'a str,
    pub size: i64,
    pub content_type: &'a str,
    pub sha256: &'a str,
}

pub(super) fn add(tx: &mut dyn Tx, who: &Who, now: i64, file: NewAttachment) -> Result<Decision> {
    let issue = find_issue(tx, who, file.issue_key)?;
    let name = file_name(file.name)?;
    if file.size < 0 {
        return Err(Error::Invalid("size must not be negative".into()));
    }
    let is_hash = file.sha256.len() == SHA256_HEX_CHARS
        && file
            .sha256
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b));
    if !is_hash {
        return Err(Error::Invalid(
            "sha256 must be 64 lowercase hex digits".into(),
        ));
    }
    if let Some(id) = file.comment_id {
        match tx.comment(id)? {
            Some(comment) if comment.issue_id == issue.id() => {}
            _ => {
                return Err(Error::Unprocessable(format!(
                    "comment {id} is not a comment of {}",
                    issue.key
                )))
            }
        }
    }
    let attachment = IssueFile {
        id: format!("a_{}", crate::auth::random_hex(6)),
        issue_id: issue.id(),
        issue_key: issue.key.clone(),
        comment_id: file.comment_id.map(str::to_string),
        name,
        size: file.size,
        content_type: file.content_type.to_string(),
        sha256: file.sha256.to_string(),
        by: who.id.clone(),
        at: now,
    };
    Ok(Decision {
        events: vec![who.event_on(now, events::FILE_ADDED, Some(&issue.id()), &attachment)?],
        ..Decision::default()
    })
}

pub(super) fn remove(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    let attachment = tx
        .issue_file(id)?
        .ok_or_else(|| Error::NotFound(format!("attachment {id} not found")))?;
    Ok(Decision {
        events: vec![who.event_on(
            now,
            events::FILE_REMOVED,
            Some(&attachment.issue_id),
            &attachment,
        )?],
        ..Decision::default()
    })
}

/// Undo of a removal: the same attachment, with its id, so the Markdown that
/// points at it works again.
pub(super) fn restore(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    let what = format!("attachment {id}");
    if tx.issue_file(id)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not removed")));
    }
    let about = |e: &Event| e.payload["id"].as_str() == Some(id);
    let removed = undoable(
        tx,
        now,
        [events::FILE_REMOVED, events::FILE_RESTORED],
        about,
        &what,
    )?;
    let on = removed
        .issue
        .clone()
        .ok_or_else(|| Error::Internal("attachment event without an issue".into()))?;
    let issue = tx.issue(&on)?.ok_or_else(|| no_issue(on.key()))?;
    let attachment: IssueFile = serde_json::from_value(removed.payload)?;
    Ok(Decision {
        events: vec![who.event_on(now, events::FILE_RESTORED, Some(&issue.id()), &attachment)?],
        ..Decision::default()
    })
}

/// The ids a comment takes in: each a file of the issue that no comment has.
pub(super) fn for_comment(tx: &mut dyn Tx, issue: &Issue, ids: &[String]) -> Result<Vec<String>> {
    let mut taken: Vec<String> = vec![];
    for id in ids {
        if !taken.contains(id) {
            taken.push(id.clone());
        }
    }
    if taken.len() > MAX_PER_COMMENT {
        return Err(Error::Invalid(format!(
            "a comment takes at most {MAX_PER_COMMENT} attachments"
        )));
    }
    for id in &taken {
        match tx.issue_file(id)? {
            Some(a) if a.issue_id == issue.id() && a.comment_id.is_none() => {}
            Some(a) if a.issue_id == issue.id() => {
                return Err(Error::Unprocessable(format!(
                    "attachment {id} already belongs to a comment"
                )))
            }
            _ => {
                return Err(Error::Unprocessable(format!(
                    "attachment {id} is not a file of {}; upload it to the issue first",
                    issue.key
                )))
            }
        }
    }
    Ok(taken)
}

/// What a new issue takes in (law 24): the pending files of the creator named
/// in `ids`, then those the description links to that are theirs too. The ids in
/// `ids` are all checked, and one that is not the creator's pending file refuses
/// the command; a link in the description to anything else is just a link.
/// `file.added` events for the new issue, and the rows that stop being pending.
pub(super) fn link_pending(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue: &IssueId,
    description: &str,
    ids: &[String],
) -> Result<(Vec<NewEvent>, Vec<Effect>)> {
    let mut taken: Vec<PendingFile> = vec![];
    for id in ids {
        if taken.iter().any(|f| f.id == *id) {
            continue;
        }
        match tx.pending_file(id)? {
            Some(file) if file.by == who.id => taken.push(file),
            _ => {
                return Err(Error::Unprocessable(format!(
                    "file {id} is not one of your uploads waiting for an issue: it is unknown, \
                     already on an issue, or someone else's. Upload it again (`upload_file` \
                     without `key`) and pass the new id in `files`"
                )))
            }
        }
    }
    for id in crate::issue_files::linked_ids(description) {
        if taken.iter().any(|f| f.id == id) {
            continue;
        }
        if let Some(file) = tx.pending_file(&id)?.filter(|f| f.by == who.id) {
            taken.push(file);
        }
    }
    if taken.len() > MAX_ON_CREATE {
        return Err(Error::Invalid(format!(
            "an issue takes at most {MAX_ON_CREATE} files when it is created; attach the rest \
             after it exists"
        )));
    }
    let mut events = vec![];
    let mut effects = vec![];
    for file in taken {
        let linked = IssueFile {
            id: file.id.clone(),
            issue_id: issue.clone(),
            issue_key: issue.key().to_string(),
            comment_id: None,
            name: file.name,
            size: file.size,
            content_type: file.content_type,
            sha256: file.sha256,
            by: file.by,
            at: now,
        };
        events.push(who.event_on(now, events::FILE_ADDED, Some(issue), &linked)?);
        effects.push(Effect::LinkPendingFile { id: file.id });
    }
    Ok((events, effects))
}

pub(crate) fn file_name(name: &str) -> Result<String> {
    let name = name.trim();
    if name.is_empty() {
        return Err(Error::Invalid("name is required".into()));
    }
    if name.chars().count() > MAX_NAME_CHARS {
        return Err(Error::Invalid(format!(
            "name must have at most {MAX_NAME_CHARS} characters"
        )));
    }
    if name.chars().any(char::is_control) {
        return Err(Error::Invalid(
            "name must not have control characters".into(),
        ));
    }
    Ok(name.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::apply::fixtures::ByKey;
    use crate::apply::fixtures::{payload_id, Team, T0};
    use crate::apply::restore::RESTORE_WINDOW_MS;
    use crate::model::{Actor, Command, Event, IssueDraft, PendingFile, Status};
    use crate::store::Store;

    const SHA: &str = "0000000000000000000000000000000000000000000000000000000000000001";

    fn add(key: &str, name: &str) -> Command {
        Command::AddAttachment {
            issue_key: key.into(),
            comment_id: None,
            name: name.into(),
            size: 12,
            content_type: "image/png".into(),
            sha256: SHA.into(),
        }
    }

    fn comment(key: &str, ids: &[&str]) -> Command {
        Command::CreateComment {
            idempotency_key: None,
            issue_key: key.into(),
            body: "see the file".into(),
            attachments: ids.iter().map(|s| s.to_string()).collect(),
            reply_to: None,
        }
    }

    fn attach(team: &Team, actor: &Actor, name: &str, now: i64) -> String {
        let events = team.run(actor, add(&team.issue, name), now).unwrap();
        payload_id(&events[0])
    }

    #[test]
    fn a_file_joins_the_issue_and_a_comment_takes_it_in() {
        let team = Team::new();
        let id = attach(&team, &team.agent(), "shot.png", T0);
        let before = team
            .store
            .issue_files(&team.store.id_of(&team.issue))
            .unwrap();
        assert_eq!(before.len(), 1);
        assert_eq!(before[0].by, team.bot);
        assert_eq!(before[0].comment_id, None);

        let events = team
            .run(&team.agent(), comment(&team.issue, &[&id, &id]), T0 + 1)
            .unwrap();
        let comment_id = payload_id(&events[0]);
        let after = team
            .store
            .issue_files(&team.store.id_of(&team.issue))
            .unwrap();
        assert_eq!(after[0].comment_id, Some(comment_id));
    }

    #[test]
    fn a_comment_with_a_file_that_is_not_free_writes_nothing() {
        let team = Team::new();
        let human = team.human();
        let id = attach(&team, &human, "a.png", T0);
        team.run(&human, comment(&team.issue, &[&id]), T0 + 1)
            .unwrap();
        let head = team.store.head_seq().unwrap();

        for ids in [vec![id.as_str()], vec!["a_nope"]] {
            assert_eq!(
                team.refused(&human, comment(&team.issue, &ids), T0 + 2),
                "unprocessable"
            );
        }
        let fresh = attach(&team, &human, "b.png", T0 + 3);
        let head = head + 1;
        assert_eq!(
            team.refused(&human, comment(&team.issue, &[&fresh, "a_nope"]), T0 + 4),
            "unprocessable"
        );
        assert_eq!(team.store.head_seq().unwrap(), head);
        assert_eq!(
            team.store
                .issue_files(&team.store.id_of(&team.issue))
                .unwrap()[1]
                .comment_id,
            None
        );
    }

    #[test]
    fn a_file_of_another_issue_cannot_go_in_a_comment() {
        let team = Team::new();
        let human = team.human();
        let id = attach(&team, &human, "a.png", T0);
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        let draft = IssueDraft {
            project_id,
            title: "Second".into(),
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
        let created = team.run(&human, Command::CreateIssue(draft), T0).unwrap();
        let other = created[0].issue_key.clone().unwrap();
        assert_eq!(
            team.refused(&human, comment(&other, &[&id]), T0 + 1),
            "unprocessable"
        );
    }

    #[test]
    fn a_name_and_a_hash_that_make_no_sense_are_refused() {
        let team = Team::new();
        let human = team.human();
        for name in ["", "  ", "a\nb.png", &"x".repeat(MAX_NAME_CHARS + 1)] {
            assert_eq!(
                team.refused(&human, add(&team.issue, name), T0),
                "invalid",
                "{name:?}"
            );
        }
        let bad_hash = Command::AddAttachment {
            issue_key: team.issue.clone(),
            comment_id: None,
            name: "a.png".into(),
            size: 1,
            content_type: "image/png".into(),
            sha256: "../../etc/passwd".into(),
        };
        assert_eq!(team.refused(&human, bad_hash, T0), "invalid");
        let orphan = add("TST-99", "a.png");
        assert_eq!(team.refused(&human, orphan, T0), "not_found");
        assert!(team
            .store
            .issue_files(&team.store.id_of(&team.issue))
            .unwrap()
            .is_empty());
    }

    #[test]
    fn a_removed_file_comes_back_with_its_id_within_the_window_only() {
        let team = Team::new();
        let human = team.human();
        let id = attach(&team, &human, "a.png", T0);
        let original = team.store.issue_file(&id).unwrap().unwrap();
        let remove = || Command::RemoveAttachment { id: id.clone() };
        let restore = || Command::RestoreAttachment { id: id.clone() };

        assert_eq!(team.refused(&human, restore(), T0 + 1), "conflict");
        team.run(&team.agent(), remove(), T0 + 2).unwrap();
        assert_eq!(team.store.issue_file(&id).unwrap(), None);
        assert_eq!(team.refused(&human, remove(), T0 + 3), "not_found");

        team.run(&human, restore(), T0 + 4).unwrap();
        assert_eq!(team.store.issue_file(&id).unwrap(), Some(original));

        team.run(&human, remove(), T0 + 5).unwrap();
        let late = T0 + 5 + RESTORE_WINDOW_MS + 1;
        assert_eq!(team.refused(&human, restore(), late), "not_found");
    }

    fn pend(team: &Team, owner: &str, name: &str) -> String {
        let id = format!("a_{}", crate::auth::random_hex(6));
        team.store
            .add_pending_file(&PendingFile {
                id: id.clone(),
                name: name.into(),
                size: 12,
                content_type: "image/png".into(),
                sha256: SHA.into(),
                by: owner.into(),
                at: T0,
            })
            .unwrap();
        id
    }

    fn create(team: &Team, description: Option<&str>, files: &[&str]) -> Command {
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        Command::CreateIssue(IssueDraft {
            project_id,
            title: "With files".into(),
            description: description.map(str::to_string),
            files: files.iter().map(|s| s.to_string()).collect(),
            ..IssueDraft::default()
        })
    }

    fn kinds(events: &[Event]) -> Vec<&str> {
        events.iter().map(|e| e.kind.as_str()).collect()
    }

    #[test]
    fn a_create_in_waiting_without_its_note_leaves_the_file_pending() {
        let team = Team::new();
        let bot = team.agent();
        let file = pend(&team, &team.bot, "a.png");
        let Command::CreateIssue(draft) = create(&team, None, &[&file]) else {
            unreachable!()
        };
        let waiting = |note: Option<&str>| {
            Command::CreateIssue(IssueDraft {
                status: Some(Status::Waiting),
                note: note.map(str::to_string),
                ..draft.clone()
            })
        };
        assert_eq!(team.refused(&bot, waiting(None), T0 + 1), "invalid");
        let events = team
            .run(&bot, waiting(Some("the logo, from Ana")), T0 + 2)
            .unwrap();
        assert_eq!(
            kinds(&events),
            [
                events::ISSUE_CREATED,
                events::FILE_ADDED,
                events::COMMENT_CREATED
            ]
        );
    }

    #[test]
    fn pending_files_join_the_new_issue_under_the_same_id_in_one_command() {
        let team = Team::new();
        let bot = team.agent();
        let (a, b) = (
            pend(&team, &team.bot, "a.png"),
            pend(&team, &team.bot, "b.pdf"),
        );
        let events = team
            .run(&bot, create(&team, None, &[&a, &b]), T0 + 1)
            .unwrap();
        assert_eq!(
            kinds(&events),
            [
                events::ISSUE_CREATED,
                events::FILE_ADDED,
                events::FILE_ADDED
            ]
        );
        let key = events[0].issue_key.clone().unwrap();
        assert!(events.iter().all(|e| e.issue_key.as_deref() == Some(&key)));
        let linked = team.store.issue_files(&team.store.id_of(&key)).unwrap();
        assert_eq!(
            linked
                .iter()
                .map(|f| (f.id.as_str(), f.name.as_str(), f.by.as_str()))
                .collect::<Vec<_>>(),
            [
                (a.as_str(), "a.png", team.bot.as_str()),
                (b.as_str(), "b.pdf", team.bot.as_str())
            ]
        );
        assert!(linked
            .iter()
            .all(|f| f.comment_id.is_none() && f.sha256 == SHA));
        assert_eq!(team.store.pending_file(&a).unwrap(), None);
        assert_eq!(team.store.pending_file(&b).unwrap(), None);

        team.store.rebuild_projections().unwrap();
        assert_eq!(
            team.store.issue_files(&team.store.id_of(&key)).unwrap(),
            linked
        );
    }

    #[test]
    fn a_create_with_a_file_that_is_not_the_callers_pending_file_writes_nothing() {
        let team = Team::new();
        let (ana, bo) = (team.human(), Actor::Member(team.bo.clone()));
        let mine = pend(&team, &team.ana, "mine.png");
        let theirs = pend(&team, &team.bo, "theirs.png");
        let on_issue = attach(&team, &ana, "linked.png", T0);
        let head = team.store.head_seq().unwrap();

        for bad in [theirs.as_str(), "a_nope", on_issue.as_str()] {
            let refused = team.run(&ana, create(&team, None, &[&mine, bad]), T0 + 1);
            assert_eq!(refused.unwrap_err().code(), "unprocessable", "{bad}");
        }
        // Linking is not something an agent or another member can do for you.
        assert_eq!(
            team.refused(&bo, create(&team, None, &[&mine]), T0 + 1),
            "unprocessable"
        );
        assert_eq!(team.store.head_seq().unwrap(), head);
        assert!(team.store.pending_file(&mine).unwrap().is_some());
        assert!(team.store.pending_file(&theirs).unwrap().is_some());
        assert_eq!(team.store.issues(&Default::default()).unwrap().len(), 1);
    }

    #[test]
    fn the_refusal_says_what_to_do() {
        let team = Team::new();
        let theirs = pend(&team, &team.bo, "theirs.png");
        let message = team
            .run(&team.human(), create(&team, None, &[&theirs]), T0)
            .unwrap_err()
            .to_string();
        assert!(message.contains(&theirs), "{message}");
        assert!(
            message.contains("upload_file") && message.contains("files"),
            "{message}"
        );
    }

    #[test]
    fn a_file_the_description_links_is_taken_when_it_is_the_callers_and_ignored_when_not() {
        let team = Team::new();
        let ana = team.human();
        let mine = pend(&team, &team.ana, "shot.png");
        let theirs = pend(&team, &team.bo, "secret.png");
        let on_issue = attach(&team, &ana, "old.png", T0);
        let listed = pend(&team, &team.ana, "list.pdf");
        let text = format!(
            "![shot](/api/files/{mine}/shot.png) ![x](/api/files/{theirs}/secret.png) \
             ![y](/api/files/{on_issue}/old.png) ![z](/api/files/a_nope/z.png) \
             ![again](/api/files/{mine}/shot.png) [l](/api/files/{listed}/list.pdf)"
        );
        let events = team
            .run(&ana, create(&team, Some(&text), &[&listed]), T0 + 1)
            .unwrap();
        let key = events[0].issue_key.clone().unwrap();
        let ids: Vec<String> = team
            .store
            .issue_files(&team.store.id_of(&key))
            .unwrap()
            .into_iter()
            .map(|f| f.id)
            .collect();
        assert_eq!(ids, [listed.clone(), mine]);
        // What was ignored stays as it was.
        assert!(team.store.pending_file(&theirs).unwrap().is_some());
        assert_eq!(
            team.store.issue_file(&on_issue).unwrap().unwrap().issue_key,
            team.issue
        );
    }

    #[test]
    fn the_same_file_listed_twice_is_linked_once() {
        let team = Team::new();
        let ana = team.human();
        let id = pend(&team, &team.ana, "a.png");
        let events = team
            .run(&ana, create(&team, None, &[&id, &id]), T0)
            .unwrap();
        assert_eq!(kinds(&events), [events::ISSUE_CREATED, events::FILE_ADDED]);
    }

    #[test]
    fn an_issue_takes_a_bounded_number_of_files() {
        let team = Team::new();
        let ana = team.human();
        let ids: Vec<String> = (0..=MAX_ON_CREATE)
            .map(|i| pend(&team, &team.ana, &format!("{i}.png")))
            .collect();
        let refs: Vec<&str> = ids.iter().map(String::as_str).collect();
        let head = team.store.head_seq().unwrap();
        assert_eq!(
            team.refused(&ana, create(&team, None, &refs), T0),
            "invalid"
        );
        assert_eq!(team.store.head_seq().unwrap(), head);
        let events = team
            .run(&ana, create(&team, None, &refs[..MAX_ON_CREATE]), T0)
            .unwrap();
        assert_eq!(events.len(), MAX_ON_CREATE + 1);
    }

    #[test]
    fn a_file_can_go_into_a_personal_project() {
        let team = Team::new();
        let bo = Actor::Member(team.bo.clone());
        let personal = team
            .store
            .projects()
            .unwrap()
            .into_iter()
            .find(|p| p.owner_id.as_deref() == Some(team.bo.as_str()))
            .unwrap();
        let id = pend(&team, &team.bo, "mine.png");
        let draft = IssueDraft {
            project_id: personal.id,
            title: "Private".into(),
            files: vec![id.clone()],
            ..IssueDraft::default()
        };
        let events = team.run(&bo, Command::CreateIssue(draft), T0).unwrap();
        let key = events[0].issue_key.clone().unwrap();
        assert_eq!(
            team.store.issue_files(&team.store.id_of(&key)).unwrap()[0].id,
            id
        );
    }

    #[test]
    fn a_deleted_issue_keeps_its_files_and_gets_them_back() {
        let team = Team::new();
        let human = team.human();
        let key = team.issue.clone();
        let id = attach(&team, &human, "a.png", T0);
        team.run(&human, comment(&key, &[&id]), T0 + 1).unwrap();
        let before = team.store.issue_files(&team.store.id_of(&key)).unwrap();

        team.run(&human, Command::DeleteIssue { key: key.clone() }, T0 + 2)
            .unwrap();
        assert_eq!(team.store.issue_file(&id).unwrap(), None);
        team.run(&human, Command::RestoreIssue { key: key.clone() }, T0 + 3)
            .unwrap();
        assert_eq!(
            team.store.issue_files(&team.store.id_of(&key)).unwrap(),
            before
        );
    }
}
