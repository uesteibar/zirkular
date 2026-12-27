use super::{create_due_copies, due, open_copy};
use crate::apply::fixtures::ByKey;
use crate::apply::fixtures::{payload_id, Team};
use crate::apply::restore::RESTORE_WINDOW_MS;
use crate::events;
use crate::model::{
    Actor, Command, Event, Issue, IssuePatch, NotificationsPatch, QuietPatch, RecurrenceDraft,
    RecurrencePatch, Status, WorkspaceRole, DEFAULT_TZ,
};
use crate::recur;
use crate::store::{IssueFilter, SqliteStore, Store};

const TZ: &str = "Europe/Madrid";
const TITLE: &str = "Water the plants";
const MINUTE: i64 = 60 * 1000;

/// A moment written as local time in Madrid, such as `2027-01-04T09:00`.
fn at(local: &str) -> i64 {
    local
        .parse::<jiff::civil::DateTime>()
        .unwrap()
        .to_zoned(jiff::tz::TimeZone::get(TZ).unwrap())
        .unwrap()
        .timestamp()
        .as_millisecond()
}

fn draft(team: &Team, text: &str) -> RecurrenceDraft {
    RecurrenceDraft {
        project_id: project_id(team),
        text: text.into(),
        tz: Some(TZ.into()),
        title: Some(TITLE.into()),
        ..RecurrenceDraft::default()
    }
}

fn project_id(team: &Team) -> String {
    team.store
        .issue(&team.store.id_of(&team.issue))
        .unwrap()
        .unwrap()
        .project_id
}

fn make(team: &Team, actor: &Actor, draft: RecurrenceDraft, now: i64) -> String {
    let events = team
        .run(actor, Command::CreateRecurrence(draft), now)
        .unwrap();
    payload_id(&events[0])
}

/// Every day at 9 in Madrid, made by Ana on Monday 4 January 2027 at 8.
fn daily(team: &Team) -> String {
    make(
        team,
        &team.human(),
        draft(team, "every day at 9"),
        at("2027-01-04T08:00"),
    )
}

fn pass(team: &Team, now: i64) -> Vec<Event> {
    let (written, failed) = create_due_copies(&team.store, now).unwrap();
    assert!(failed.is_empty(), "{failed:?}");
    written
}

fn copies(team: &Team, id: &str) -> Vec<Issue> {
    let mut copies = team
        .store
        .issues(&IssueFilter {
            recurrence: Some(id.into()),
            ..IssueFilter::default()
        })
        .unwrap();
    copies.sort_by_key(|issue| issue.number);
    copies
}

fn close(team: &Team, key: &str, now: i64) {
    let patch = IssuePatch {
        status: Some(Status::Done),
        ..IssuePatch::default()
    };
    team.run(
        &team.human(),
        Command::UpdateIssue {
            key: key.into(),
            patch,
        },
        now,
    )
    .unwrap();
}

fn update(team: &Team, actor: &Actor, id: &str, patch: RecurrencePatch, now: i64) -> Vec<Event> {
    team.run(
        actor,
        Command::UpdateRecurrence {
            id: id.into(),
            patch,
        },
        now,
    )
    .unwrap()
}

/// The periods each copy stands for, in the order they were made. An issue a
/// recurrence was made from stands for none.
fn periods(team: &Team, id: &str) -> Vec<i64> {
    copies(team, id)
        .iter()
        .filter_map(|issue| issue.occurrence_at)
        .collect()
}

fn queued(team: &Team, id: &str, now: i64) -> usize {
    let recurrence = team.store.recurrence(id).unwrap().unwrap();
    recur::progress(&recurrence, recurrence.paused, now)
        .unwrap()
        .queued
}

#[test]
fn a_copy_comes_at_its_period_and_never_before() {
    let team = Team::new();
    let id = daily(&team);

    assert!(pass(&team, at("2027-01-04T08:59")).is_empty());
    let written = pass(&team, at("2027-01-04T09:00"));

    assert_eq!(written.len(), 1);
    let event = &written[0];
    assert_eq!(event.kind, events::ISSUE_CREATED);
    assert_eq!(event.actor, team.ana, "the copy is the maker's");
    let copy = team
        .store
        .issue(&team.store.id_of(event.issue_key.as_deref().unwrap()))
        .unwrap()
        .unwrap();
    assert_eq!(copy.title, TITLE);
    assert_eq!(copy.status, Status::Todo);
    assert_eq!(copy.due_date.as_deref(), Some("2027-01-04"));
    assert_eq!(copy.recurrence_id.as_deref(), Some(id.as_str()));
    assert_eq!(copy.occurrence_at, Some(at("2027-01-04T09:00")));
}

#[test]
fn one_copy_is_open_at_a_time_and_the_periods_behind_it_follow_one_by_one() {
    let team = Team::new();
    let id = daily(&team);
    pass(&team, at("2027-01-04T09:00"));

    assert!(pass(&team, at("2027-01-05T09:00")).is_empty());
    assert!(pass(&team, at("2027-01-06T09:30")).is_empty());
    assert_eq!(queued(&team, &id, at("2027-01-06T09:30")), 2);

    let first = copies(&team, &id)[0].key.clone();
    close(&team, &first, at("2027-01-06T10:00"));
    assert_eq!(pass(&team, at("2027-01-06T10:00")).len(), 1);
    assert!(
        pass(&team, at("2027-01-06T10:00")).is_empty(),
        "one open copy at a time"
    );
    let second = copies(&team, &id)[1].clone();
    assert_eq!(second.due_date.as_deref(), Some("2027-01-05"));

    close(&team, &second.key, at("2027-01-06T10:01"));
    assert_eq!(pass(&team, at("2027-01-06T10:01")).len(), 1);
    let third = copies(&team, &id)[2].clone();
    close(&team, &third.key, at("2027-01-06T10:02"));

    assert!(pass(&team, at("2027-01-06T10:02")).is_empty());
    assert_eq!(
        periods(&team, &id),
        vec![
            at("2027-01-04T09:00"),
            at("2027-01-05T09:00"),
            at("2027-01-06T09:00")
        ]
    );
    assert_eq!(queued(&team, &id, at("2027-01-06T10:02")), 0);
}

#[test]
fn a_deleted_or_canceled_copy_is_not_open() {
    let team = Team::new();
    let id = daily(&team);
    pass(&team, at("2027-01-04T09:00"));
    let first = copies(&team, &id)[0].key.clone();
    team.run(
        &team.human(),
        Command::DeleteIssue { key: first },
        at("2027-01-05T09:30"),
    )
    .unwrap();

    assert_eq!(pass(&team, at("2027-01-05T09:30")).len(), 1);
    let second = copies(&team, &id)[0].clone();
    assert_eq!(second.due_date.as_deref(), Some("2027-01-05"));
    let patch = IssuePatch {
        status: Some(Status::Canceled),
        ..IssuePatch::default()
    };
    team.run(
        &team.human(),
        Command::UpdateIssue {
            key: second.key,
            patch,
        },
        at("2027-01-06T09:30"),
    )
    .unwrap();

    assert_eq!(pass(&team, at("2027-01-06T09:30")).len(), 1);
}

#[test]
fn a_restart_catches_up_once_from_the_log() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("zirkular.db");
    let id = {
        let team = Team::on(SqliteStore::open(&path).unwrap());
        let id = daily(&team);
        pass(&team, at("2027-01-04T09:00"));
        let first = copies(&team, &id)[0].key.clone();
        close(&team, &first, at("2027-01-04T09:30"));
        id
    };

    // Down from Monday 9:30 to Thursday noon; the projections are rebuilt.
    let store = SqliteStore::open(&path).unwrap();
    store.rebuild_projections().unwrap();
    let (written, _) = create_due_copies(&store, at("2027-01-07T12:00")).unwrap();
    let (again, _) = create_due_copies(&store, at("2027-01-07T12:00")).unwrap();

    assert_eq!(written.len(), 1);
    assert!(again.is_empty());
    let copy = store
        .issue(&store.id_of(written[0].issue_key.as_deref().unwrap()))
        .unwrap()
        .unwrap();
    assert_eq!(copy.recurrence_id.as_deref(), Some(id.as_str()));
    assert_eq!(
        copy.due_date.as_deref(),
        Some("2027-01-05"),
        "the oldest first"
    );
}

#[test]
fn two_passes_at_once_make_one_copy() {
    let team = Team::new();
    let id = daily(&team);
    let now = at("2027-01-04T09:00");
    // Both passes read the recurrence as due before either writes.
    assert_eq!(due(&team.store, now).unwrap(), vec![id.clone()]);
    assert_eq!(due(&team.store, now).unwrap(), vec![id.clone()]);
    let command = Command::CreateCopy {
        recurrence_id: id.clone(),
    };

    let first = team.run(&Actor::System, command.clone(), now).unwrap();
    let second = team.run(&Actor::System, command, now).unwrap();
    std::thread::scope(|s| {
        for _ in 0..4 {
            s.spawn(|| create_due_copies(&team.store, now + MINUTE).unwrap());
        }
    });

    assert_eq!(first.len(), 1);
    assert!(second.is_empty());
    assert_eq!(copies(&team, &id).len(), 1);
}

#[test]
fn only_the_server_makes_copies() {
    let team = Team::new();
    let id = daily(&team);
    let command = Command::CreateCopy { recurrence_id: id };

    assert_eq!(
        team.refused(&team.human(), command.clone(), at("2027-01-04T09:00")),
        "forbidden"
    );
    assert_eq!(
        team.refused(&team.agent(), command, at("2027-01-04T09:00")),
        "forbidden"
    );
}

#[test]
fn a_pause_skips_its_periods_and_a_resume_counts_from_then() {
    let team = Team::new();
    let id = daily(&team);
    let pause = |paused, now| {
        let patch = RecurrencePatch {
            paused: Some(paused),
            ..RecurrencePatch::default()
        };
        update(&team, &team.human(), &id, patch, now);
    };
    pause(true, at("2027-01-04T08:30"));
    assert!(pass(&team, at("2027-01-05T10:00")).is_empty());
    assert_eq!(queued(&team, &id, at("2027-01-05T10:00")), 0);

    pause(false, at("2027-01-05T10:00"));
    assert!(pass(&team, at("2027-01-05T10:00")).is_empty());
    pass(&team, at("2027-01-06T09:00"));

    assert_eq!(periods(&team, &id), vec![at("2027-01-06T09:00")]);
}

#[test]
fn a_new_rule_drops_the_queue_and_counts_from_the_change() {
    let team = Team::new();
    let id = daily(&team);
    pass(&team, at("2027-01-04T09:00"));
    let first = copies(&team, &id)[0].key.clone();
    let patch = RecurrencePatch {
        text: Some("every day at 18".into()),
        ..RecurrencePatch::default()
    };
    let written = update(&team, &team.human(), &id, patch, at("2027-01-06T10:00"));
    assert_eq!(
        written[0].payload["rule"]["to"],
        "FREQ=DAILY;BYHOUR=18;BYMINUTE=0"
    );
    close(&team, &first, at("2027-01-06T10:05"));

    assert!(pass(&team, at("2027-01-06T10:05")).is_empty());
    pass(&team, at("2027-01-06T18:00"));

    assert_eq!(
        periods(&team, &id),
        vec![at("2027-01-04T09:00"), at("2027-01-06T18:00")],
        "the copy made before stays"
    );
}

#[test]
fn a_template_edit_keeps_the_queue() {
    let team = Team::new();
    let id = daily(&team);
    pass(&team, at("2027-01-04T09:00"));
    let patch = RecurrencePatch {
        title: Some("Water the ferns".into()),
        ..RecurrencePatch::default()
    };
    update(&team, &team.human(), &id, patch, at("2027-01-05T10:00"));
    let first = copies(&team, &id)[0].clone();
    assert_eq!(first.title, TITLE, "a copy never follows its recurrence");
    close(&team, &first.key, at("2027-01-05T10:00"));

    pass(&team, at("2027-01-05T10:00"));

    let second = copies(&team, &id)[1].clone();
    assert_eq!(second.title, "Water the ferns");
    assert_eq!(second.due_date.as_deref(), Some("2027-01-05"));
}

#[test]
fn an_edit_that_changes_nothing_writes_nothing() {
    let team = Team::new();
    let id = daily(&team);
    let patch = RecurrencePatch {
        text: Some("every day at 9".into()),
        title: Some(TITLE.into()),
        paused: Some(false),
        ..RecurrencePatch::default()
    };

    assert!(update(&team, &team.human(), &id, patch, at("2027-01-04T08:30")).is_empty());
}

#[test]
fn a_delete_stops_copies_and_a_restore_counts_from_the_restore() {
    let team = Team::new();
    let id = daily(&team);
    pass(&team, at("2027-01-04T09:00"));
    let first = copies(&team, &id)[0].key.clone();
    close(&team, &first, at("2027-01-04T10:00"));
    let deleted_at = at("2027-01-05T08:55");
    team.run(
        &team.agent(),
        Command::DeleteRecurrence { id: id.clone() },
        deleted_at,
    )
    .unwrap();
    assert!(pass(&team, at("2027-01-05T09:00")).is_empty());
    assert_eq!(copies(&team, &id).len(), 1, "the copies stay");

    team.run(
        &team.agent(),
        Command::RestoreRecurrence { id: id.clone() },
        at("2027-01-05T09:04"),
    )
    .unwrap();
    assert!(pass(&team, at("2027-01-05T09:04")).is_empty());
    pass(&team, at("2027-01-06T09:00"));

    assert_eq!(
        periods(&team, &id),
        vec![at("2027-01-04T09:00"), at("2027-01-06T09:00")]
    );
}

#[test]
fn a_restore_does_not_copy_a_period_that_was_copied_before_the_delete() {
    let team = Team::new();
    let id = daily(&team);
    let period = at("2027-01-04T09:00");
    pass(&team, period);
    let copy = copies(&team, &id)[0].key.clone();
    team.run(
        &team.agent(),
        Command::DeleteRecurrence { id: id.clone() },
        period,
    )
    .unwrap();
    close(&team, &copy, period);
    team.run(
        &team.agent(),
        Command::RestoreRecurrence { id: id.clone() },
        period,
    )
    .unwrap();

    assert!(pass(&team, period).is_empty());
    assert_eq!(periods(&team, &id), vec![period]);
}

#[test]
fn a_restore_comes_once_and_within_the_window() {
    let team = Team::new();
    let id = daily(&team);
    let deleted_at = at("2027-01-05T08:00");
    let delete = || Command::DeleteRecurrence { id: id.clone() };
    let restore = || Command::RestoreRecurrence { id: id.clone() };
    team.run(&team.human(), delete(), deleted_at).unwrap();

    assert_eq!(
        team.refused(&team.human(), restore(), deleted_at + RESTORE_WINDOW_MS + 1),
        "not_found"
    );
    team.run(&team.human(), restore(), deleted_at + MINUTE)
        .unwrap();
    assert_eq!(
        team.refused(&team.human(), restore(), deleted_at + 2 * MINUTE),
        "conflict"
    );
}

#[test]
fn a_recurrence_made_from_an_issue_starts_after_it() {
    let team = Team::new();
    let now = at("2027-01-04T09:00");
    let id = make(
        &team,
        &team.agent(),
        RecurrenceDraft {
            project_id: project_id(&team),
            text: "every day at 9".into(),
            from_issue: Some(team.issue.clone()),
            ..RecurrenceDraft::default()
        },
        now,
    );
    let source = team
        .store
        .issue(&team.store.id_of(&team.issue))
        .unwrap()
        .unwrap();
    assert_eq!(source.recurrence_id.as_deref(), Some(id.as_str()));
    assert_eq!(source.occurrence_at, None);
    assert_eq!(
        open_copy(&team.store, &id).unwrap(),
        Some(team.issue.clone())
    );
    let recurrence = team.store.recurrence(&id).unwrap().unwrap();
    assert_eq!(recurrence.template.title, "First", "from the issue");
    assert_eq!(
        recurrence.tz, DEFAULT_TZ,
        "an agent's rules read in the default zone"
    );

    assert!(pass(&team, now).is_empty());
    close(&team, &team.issue, now + MINUTE);
    assert!(
        pass(&team, now + MINUTE).is_empty(),
        "nothing for the period the issue stood for"
    );
    pass(&team, at("2027-01-05T09:00"));

    assert_eq!(periods(&team, &id), vec![at("2027-01-05T09:00")]);
}

#[test]
fn an_issue_makes_one_recurrence_of_its_own_project() {
    let team = Team::new();
    let now = at("2027-01-04T09:00");
    let from = |project_id: String| RecurrenceDraft {
        project_id,
        text: "every day".into(),
        from_issue: Some(team.issue.clone()),
        ..RecurrenceDraft::default()
    };
    let other = team
        .run(
            &team.human(),
            Command::CreateProject {
                key: "OPS".into(),
                name: "Ops".into(),
            },
            now,
        )
        .unwrap();

    assert_eq!(
        team.refused(
            &team.human(),
            Command::CreateRecurrence(from(payload_id(&other[0]))),
            now
        ),
        "unprocessable"
    );
    make(&team, &team.human(), from(project_id(&team)), now);
    assert_eq!(
        team.refused(
            &team.human(),
            Command::CreateRecurrence(from(project_id(&team))),
            now
        ),
        "unprocessable"
    );
}

#[test]
fn a_human_s_rules_read_in_their_quiet_hours_zone() {
    let team = Team::new();
    let patch = NotificationsPatch {
        quiet: Some(QuietPatch {
            tz: Some("America/New_York".into()),
            ..QuietPatch::default()
        }),
        ..NotificationsPatch::default()
    };
    team.run(
        &team.human(),
        Command::UpdateNotifications { patch },
        at("2027-01-04T08:00"),
    )
    .unwrap();
    let id = make(
        &team,
        &team.human(),
        RecurrenceDraft {
            tz: None,
            ..draft(&team, "every day at 9")
        },
        at("2027-01-04T08:00"),
    );

    let recurrence = team.store.recurrence(&id).unwrap().unwrap();
    assert_eq!(recurrence.tz, "America/New_York");
}

#[test]
fn copies_stop_when_the_maker_leaves_until_a_member_takes_over() {
    let team = Team::new();
    let id = daily(&team);
    for command in [
        Command::SetWorkspaceRole {
            member: team.bo.clone(),
            role: WorkspaceRole::Owner,
        },
        Command::RemoveMember {
            member: team.ana.clone(),
        },
    ] {
        team.run(&team.human(), command, at("2027-01-04T08:30"))
            .unwrap();
    }
    assert!(pass(&team, at("2027-01-05T10:00")).is_empty());

    let bo = Actor::Member(team.bo.clone());
    let written = update(
        &team,
        &bo,
        &id,
        RecurrencePatch::default(),
        at("2027-01-05T10:00"),
    );
    assert_eq!(written[0].payload["maker_id"]["to"], team.bo.as_str());
    assert!(pass(&team, at("2027-01-05T10:00")).is_empty());
    let copy = pass(&team, at("2027-01-06T09:00"));

    assert_eq!(copy[0].actor, team.bo);
    assert_eq!(periods(&team, &id), vec![at("2027-01-06T09:00")]);
}

#[test]
fn a_copy_whose_assignee_can_no_longer_take_it_comes_unassigned() {
    let team = Team::new();
    let id = make(
        &team,
        &team.human(),
        RecurrenceDraft {
            assignee_id: Some(team.bo.clone()),
            ..draft(&team, "every day at 9")
        },
        at("2027-01-04T08:00"),
    );
    team.run(
        &team.human(),
        Command::RemoveMember {
            member: team.bo.clone(),
        },
        at("2027-01-04T08:30"),
    )
    .unwrap();

    pass(&team, at("2027-01-04T09:00"));

    let copy = copies(&team, &id)[0].clone();
    assert_eq!(copy.assignee_id, None);
}

#[test]
fn a_copy_tells_no_one_even_when_it_names_or_assigns_a_human() {
    let team = Team::new();
    let id = make(
        &team,
        &team.human(),
        RecurrenceDraft {
            description: Some(format!("Ask @{{{}}} for the key", team.bo)),
            assignee_id: Some(team.bo.clone()),
            ..draft(&team, "every day at 9")
        },
        at("2027-01-04T08:00"),
    );
    crate::push::notify::step(&team.store, at("2027-01-04T08:00"), 0).unwrap();

    pass(&team, at("2027-01-04T09:00"));
    team.run(
        &Actor::System,
        Command::SettleText,
        at("2027-01-04T09:00") + crate::apply::SETTLE_MS + 1,
    )
    .unwrap();

    assert_eq!(
        copies(&team, &id)[0].assignee_id.as_deref(),
        Some(team.bo.as_str())
    );
    assert!(team.store.inbox(&team.bo).unwrap().is_empty());
    let pushes = crate::push::notify::step(&team.store, at("2027-01-04T09:02"), 0).unwrap();
    assert!(pushes.is_empty(), "{pushes:?}");
}

#[test]
fn a_recurrence_in_a_personal_project_is_its_owner_s_alone() {
    let team = Team::new();
    let personal = team
        .store
        .projects()
        .unwrap()
        .into_iter()
        .find(|p| p.owner_id.as_deref() == Some(team.ana.as_str()))
        .unwrap();
    let id = make(
        &team,
        &team.human(),
        RecurrenceDraft {
            project_id: personal.id.clone(),
            ..draft(&team, "every day at 9")
        },
        at("2027-01-04T08:00"),
    );
    let bo = Actor::Member(team.bo.clone());

    for viewer in [&team.bo, &team.bot] {
        let snapshot = team.store.snapshot_for(viewer).unwrap();
        assert!(snapshot.recurrences.is_empty());
        let stream = team.store.events_after_for(viewer, 0, 1000).unwrap();
        assert!(stream.0.iter().all(|e| !e.kind.starts_with("recurrence.")));
    }
    assert_eq!(
        team.store
            .snapshot_for(&team.ana)
            .unwrap()
            .recurrences
            .len(),
        1
    );
    let patch = RecurrencePatch {
        paused: Some(true),
        ..RecurrencePatch::default()
    };
    assert_eq!(
        team.refused(
            &bo,
            Command::UpdateRecurrence { id, patch },
            at("2027-01-04T08:30")
        ),
        "not_found"
    );
}

#[test]
fn a_template_assignee_must_see_the_project() {
    let team = Team::new();
    let personal = team
        .store
        .projects()
        .unwrap()
        .into_iter()
        .find(|p| p.owner_id.as_deref() == Some(team.ana.as_str()))
        .unwrap();
    let command = Command::CreateRecurrence(RecurrenceDraft {
        project_id: personal.id,
        assignee_id: Some(team.bo.clone()),
        ..draft(&team, "every day at 9")
    });

    assert_eq!(
        team.refused(&team.human(), command, at("2027-01-04T08:00")),
        "unprocessable"
    );
}

#[test]
fn a_bad_text_teaches_the_three_forms() {
    let team = Team::new();
    let refused = team
        .run(
            &team.human(),
            Command::CreateRecurrence(draft(&team, "whenever it rains")),
            at("2027-01-04T08:00"),
        )
        .unwrap_err();

    assert_eq!(refused.code(), "invalid");
    let message = refused.to_string();
    assert!(message.contains(recur::EXAMPLES), "{message}");
}

#[test]
fn a_recurrence_needs_a_title_unless_an_issue_gives_it() {
    let team = Team::new();
    let command = Command::CreateRecurrence(RecurrenceDraft {
        title: None,
        ..draft(&team, "every day")
    });

    assert_eq!(
        team.refused(&team.human(), command, at("2027-01-04T08:00")),
        "invalid"
    );
}
