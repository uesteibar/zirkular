//! IssueFiles on issues (law 21). The bytes are stored before the command runs, under
//! their sha256 (see `crate::issue_files`); the command only decides whether the
//! file may join the issue and writes its metadata to the log.

use super::tracker::find_issue;
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events;
use crate::model::{Event, IssueFile};
use crate::store::Tx;

use super::restore::undoable;

pub const MAX_NAME_CHARS: usize = 255;
/// IssueFiles one comment can take in with it.
pub const MAX_PER_COMMENT: usize = 20;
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
    let issue = find_issue(tx, file.issue_key)?;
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
            Some(comment) if comment.issue_key == issue.key => {}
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
        events: vec![who.event_on(now, events::ATTACHMENT_ADDED, Some(&issue.key), &attachment)?],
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
            events::ATTACHMENT_REMOVED,
            Some(&attachment.issue_key),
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
        [events::ATTACHMENT_REMOVED, events::ATTACHMENT_RESTORED],
        about,
        &what,
    )?;
    let key = removed
        .issue_key
        .clone()
        .ok_or_else(|| Error::Internal("attachment event without an issue key".into()))?;
    let issue = find_issue(tx, &key)?;
    let attachment: IssueFile = serde_json::from_value(removed.payload)?;
    Ok(Decision {
        events: vec![who.event_on(
            now,
            events::ATTACHMENT_RESTORED,
            Some(&issue.key),
            &attachment,
        )?],
        ..Decision::default()
    })
}

/// The ids a comment takes in: each a file of the issue that no comment has.
pub(super) fn for_comment(tx: &mut dyn Tx, issue_key: &str, ids: &[String]) -> Result<Vec<String>> {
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
            Some(a) if a.issue_key == issue_key && a.comment_id.is_none() => {}
            Some(a) if a.issue_key == issue_key => {
                return Err(Error::Unprocessable(format!(
                    "attachment {id} already belongs to a comment"
                )))
            }
            _ => {
                return Err(Error::Unprocessable(format!(
                    "attachment {id} is not a file of {issue_key}; upload it to the issue first"
                )))
            }
        }
    }
    Ok(taken)
}

fn file_name(name: &str) -> Result<String> {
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
    use crate::apply::fixtures::{payload_id, Team, T0};
    use crate::apply::restore::RESTORE_WINDOW_MS;
    use crate::model::{Actor, Command, IssueDraft};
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
            issue_key: key.into(),
            body: "see the file".into(),
            attachments: ids.iter().map(|s| s.to_string()).collect(),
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
        let before = team.store.issue_files(&team.issue).unwrap();
        assert_eq!(before.len(), 1);
        assert_eq!(before[0].by, team.bot);
        assert_eq!(before[0].comment_id, None);

        let events = team
            .run(&team.agent(), comment(&team.issue, &[&id, &id]), T0 + 1)
            .unwrap();
        let comment_id = payload_id(&events[0]);
        let after = team.store.issue_files(&team.issue).unwrap();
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
            team.store.issue_files(&team.issue).unwrap()[1].comment_id,
            None
        );
    }

    #[test]
    fn a_file_of_another_issue_cannot_go_in_a_comment() {
        let team = Team::new();
        let human = team.human();
        let id = attach(&team, &human, "a.png", T0);
        let project_id = team.store.issue(&team.issue).unwrap().unwrap().project_id;
        let draft = IssueDraft {
            project_id,
            title: "Second".into(),
            description: None,
            status: None,
            assignee_id: None,
            epic_id: None,
            due_date: None,
            labels: vec![],
            parent: None,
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
        assert!(team.store.issue_files(&team.issue).unwrap().is_empty());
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

    #[test]
    fn a_deleted_issue_keeps_its_files_and_gets_them_back() {
        let team = Team::new();
        let human = team.human();
        let key = team.issue.clone();
        let id = attach(&team, &human, "a.png", T0);
        team.run(&human, comment(&key, &[&id]), T0 + 1).unwrap();
        let before = team.store.issue_files(&key).unwrap();

        team.run(&human, Command::DeleteIssue { key: key.clone() }, T0 + 2)
            .unwrap();
        assert_eq!(team.store.issue_file(&id).unwrap(), None);
        team.run(&human, Command::RestoreIssue { key: key.clone() }, T0 + 3)
            .unwrap();
        assert_eq!(team.store.issue_files(&key).unwrap(), before);
    }
}
