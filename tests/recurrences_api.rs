//! Recurrences over HTTP (wire contract ZIR-169 §3 and §4): the preview, the
//! read shape every write answers, the copies, the upcoming periods, and who
//! sees them.

use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use jiff::civil::{Date, DateTime};
use jiff::tz::TimeZone;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::recurrences::create_due_copies;
use zirkular::apply::{apply, apply_in};
use zirkular::auth;
use zirkular::model::{
    Actor, Command, IssuePatch, NotificationsPatch, QuietPatch, RecurrenceDraft, Status,
};
use zirkular::server::router;
use zirkular::store::{IssueFilter, SqliteStore, Store};

const MADRID: &str = "Europe/Madrid";
const DAY_MS: i64 = 24 * 60 * 60 * 1000;

const RECURRENCE_FIELDS: [&str; 17] = [
    "created_at",
    "ended",
    "id",
    "maker_id",
    "next_at",
    "open_copy",
    "paused",
    "project_id",
    "queued",
    "rule",
    "rule_kind",
    "sentence",
    "starts_at",
    "template",
    "text",
    "tz",
    "updated_at",
];
const TEMPLATE_FIELDS: [&str; 6] = [
    "assignee_id",
    "complexity",
    "description",
    "epic_id",
    "labels",
    "title",
];

struct Client {
    store: Arc<SqliteStore>,
    token: String,
    id: String,
    human: bool,
}

impl Client {
    fn agent(store: &Arc<SqliteStore>, name: &str) -> Client {
        let events = apply(
            &**store,
            &Actor::System,
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::mint_token(&**store, &id, 1).unwrap();
        Client {
            store: store.clone(),
            token,
            id,
            human: false,
        }
    }

    fn human(store: &Arc<SqliteStore>, name: &str) -> Client {
        let events = apply(
            &**store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: format!("{}@example.com", name.to_lowercase()),
                role: None,
                password_hash: "x".into(),
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::start_session(&**store, &id, zirkular::now_ms()).unwrap();
        Client {
            store: store.clone(),
            token,
            id,
            human: true,
        }
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let req = Request::builder().method(method).uri(path);
        let mut req = if self.human {
            req.header(header::COOKIE, format!("zk_session={}", self.token))
        } else {
            req.header(header::AUTHORIZATION, format!("Bearer {}", self.token))
        };
        let body = match body {
            Some(b) => {
                req = req.header(header::CONTENT_TYPE, "application/json");
                Body::from(b.to_string())
            }
            None => Body::empty(),
        };
        let res = router(self.store.clone())
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap();
        let status = res.status();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        (
            status,
            serde_json::from_slice(&bytes).unwrap_or(Value::Null),
        )
    }

    async fn get(&self, path: &str) -> (StatusCode, Value) {
        self.call("GET", path, None).await
    }

    async fn post(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("POST", path, Some(body)).await
    }

    async fn patch(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("PATCH", path, Some(body)).await
    }

    async fn delete(&self, path: &str) -> (StatusCode, Value) {
        self.call("DELETE", path, None).await
    }
}

/// Ana (a human) and Forge (an agent) share the project OPS.
struct World {
    store: Arc<SqliteStore>,
    ana: Client,
    forge: Client,
    project: String,
}

async fn world() -> World {
    let store = Arc::new(SqliteStore::open_in_memory().unwrap());
    let ana = Client::human(&store, "Ana");
    let forge = Client::agent(&store, "Forge");
    let (code, body) = ana
        .post("/api/projects", json!({"key": "OPS", "name": "Operations"}))
        .await;
    assert_eq!(code, StatusCode::CREATED, "{body}");
    let project = body["project"]["id"].as_str().unwrap().to_string();
    World {
        store,
        ana,
        forge,
        project,
    }
}

/// A wall-clock time in Madrid, in ms.
fn madrid(at: &str) -> i64 {
    at.parse::<DateTime>()
        .unwrap()
        .to_zoned(TimeZone::get(MADRID).unwrap())
        .unwrap()
        .timestamp()
        .as_millisecond()
}

fn today_in_madrid() -> Date {
    jiff::Timestamp::from_millisecond(zirkular::now_ms())
        .unwrap()
        .to_zoned(TimeZone::get(MADRID).unwrap())
        .date()
}

fn error_code(body: &Value) -> &str {
    body["error"]["code"].as_str().unwrap_or_default()
}

fn error_message(body: &Value) -> &str {
    body["error"]["message"].as_str().unwrap_or_default()
}

fn keys(value: &Value) -> Vec<&str> {
    let mut keys: Vec<&str> = value
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    keys.sort_unstable();
    keys
}

async fn create(of: &Client, project: &str, body: Value) -> Value {
    let (code, answer) = of
        .post(&format!("/api/projects/{project}/recurrences"), body)
        .await;
    assert_eq!(code, StatusCode::CREATED, "{answer}");
    answer["recurrence"].clone()
}

#[tokio::test]
async fn a_preview_reads_each_form_and_stores_nothing() {
    let w = world().await;
    let monday = madrid("2030-01-07T00:00");
    let weekdays: Vec<i64> = ["07", "08", "09", "10", "11"]
        .iter()
        .map(|day| madrid(&format!("2030-01-{day}T09:00")))
        .collect();
    let mondays: Vec<i64> = ["07", "14", "21", "28"]
        .iter()
        .map(|day| madrid(&format!("2030-01-{day}T09:00")))
        .chain([madrid("2030-02-04T09:00")])
        .collect();
    let seq = w.store.head_seq().unwrap();
    for (text, rule, kind, sentence, next) in [
        (
            "every weekday at 9",
            "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0",
            "rrule",
            "Every weekday at 09:00",
            &weekdays,
        ),
        (
            "0 9 * * 1-5",
            "0 9 * * 1-5",
            "cron",
            "Every weekday at 09:00",
            &weekdays,
        ),
        (
            "RRULE:FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
            "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
            "rrule",
            "Every Monday at 09:00",
            &mondays,
        ),
    ] {
        let (code, body) = w
            .forge
            .post(
                "/api/recurrences/preview",
                json!({"text": text, "tz": MADRID, "starts_at": monday}),
            )
            .await;
        assert_eq!(code, StatusCode::OK, "{text}: {body}");
        assert_eq!(keys(&body), ["next", "rule", "rule_kind", "sentence", "tz"]);
        assert_eq!(body["rule"], rule, "{text}");
        assert_eq!(body["rule_kind"], kind, "{text}");
        assert_eq!(body["sentence"], sentence, "{text}");
        assert_eq!(body["tz"], MADRID);
        assert_eq!(body["next"], json!(next), "{text}");
    }
    assert_eq!(w.store.head_seq().unwrap(), seq, "a preview stores nothing");
}

#[tokio::test]
async fn a_preview_counts_from_now_and_reads_in_the_member_s_zone() {
    let w = world().await;
    apply(
        &*w.store,
        &Actor::Member(w.ana.id.clone()),
        Command::UpdateNotifications {
            patch: NotificationsPatch {
                quiet: Some(QuietPatch {
                    tz: Some("America/New_York".into()),
                    ..QuietPatch::default()
                }),
                ..NotificationsPatch::default()
            },
        },
    )
    .unwrap();
    let before = zirkular::now_ms();
    let (code, ana) = w
        .ana
        .post("/api/recurrences/preview", json!({"text": "every hour"}))
        .await;
    assert_eq!(code, StatusCode::OK, "{ana}");
    assert_eq!(ana["tz"], "America/New_York");
    let next: Vec<i64> = serde_json::from_value(ana["next"].clone()).unwrap();
    assert_eq!(next.len(), 5);
    assert!(next[0] >= before && next[0] <= before + 60 * 60 * 1000);
    assert!(next.windows(2).all(|w| w[1] - w[0] == 60 * 60 * 1000));

    let (_, forge) = w
        .forge
        .post("/api/recurrences/preview", json!({"text": "every hour"}))
        .await;
    assert_eq!(forge["tz"], MADRID, "an agent reads in the default zone");
}

#[tokio::test]
async fn a_text_that_cannot_be_kept_teaches_what_works() {
    let w = world().await;
    let preview = |text: &'static str| {
        let forge = &w.forge;
        async move {
            forge
                .post("/api/recurrences/preview", json!({"text": text}))
                .await
        }
    };
    let (code, body) = preview("whenever it rains").await;
    assert_eq!(code, StatusCode::BAD_REQUEST);
    assert_eq!(error_code(&body), "invalid");
    for example in [
        "every weekday at 9",
        "0 9 * * 1-5",
        "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
    ] {
        assert!(error_message(&body).contains(example), "{body}");
    }
    let (code, body) = preview("every 5 minutes").await;
    assert_eq!(code, StatusCode::BAD_REQUEST);
    assert!(error_message(&body).contains("15 minutes"), "{body}");

    let (code, body) = w
        .forge
        .post(
            &format!("/api/projects/{}/recurrences", w.project),
            json!({"text": "*/5 * * * *", "title": "Poll"}),
        )
        .await;
    assert_eq!(code, StatusCode::BAD_REQUEST, "{body}");
    assert!(error_message(&body).contains("15 minutes"), "{body}");
}

#[tokio::test]
async fn a_recurrence_reads_the_same_from_every_write_and_read() {
    let w = world().await;
    let (code, _) = w.ana.post("/api/labels", json!({"name": "ops"})).await;
    assert_eq!(code, StatusCode::CREATED);
    let starts = madrid("2030-01-07T00:00");
    let made = create(
        &w.forge,
        &w.project,
        json!({"text": "every weekday at 9", "tz": MADRID, "starts_at": starts,
               "title": "Daily report", "labels": ["ops"], "assignee_id": w.ana.id}),
    )
    .await;
    assert_eq!(keys(&made), RECURRENCE_FIELDS);
    assert_eq!(keys(&made["template"]), TEMPLATE_FIELDS);
    let id = made["id"].as_str().unwrap();
    assert!(
        id.starts_with("rec_") && id.len() == "rec_".len() + 12,
        "{id}"
    );
    assert_eq!(made["project_id"], w.project);
    assert_eq!(made["rule_kind"], "rrule");
    assert_eq!(made["sentence"], "Every weekday at 09:00");
    assert_eq!(made["starts_at"], starts);
    assert_eq!(made["maker_id"], w.forge.id);
    assert_eq!(made["paused"], false);
    assert_eq!(
        made["template"],
        json!({"title": "Daily report", "description": "", "labels": ["ops"],
               "assignee_id": w.ana.id, "epic_id": null, "complexity": null})
    );
    assert_eq!(made["open_copy"], Value::Null);
    assert_eq!(made["next_at"], madrid("2030-01-07T09:00"));
    assert_eq!(made["queued"], 0);
    assert_eq!(made["ended"], false);

    let (code, listed) = w
        .ana
        .get(&format!("/api/projects/{}/recurrences", w.project))
        .await;
    assert_eq!(code, StatusCode::OK);
    assert_eq!(listed["recurrences"], json!([made.clone()]));
    let (code, read) = w.ana.get(&format!("/api/recurrences/{id}")).await;
    assert_eq!(code, StatusCode::OK);
    assert_eq!(read["recurrence"], made);
    assert_eq!(read["copies"], json!([]));

    let (code, renamed) = w
        .ana
        .patch(
            &format!("/api/recurrences/{id}"),
            json!({"title": "Weekly report", "text": "every monday at 8:30", "assignee_id": null}),
        )
        .await;
    assert_eq!(code, StatusCode::OK, "{renamed}");
    let renamed = &renamed["recurrence"];
    assert_eq!(keys(renamed), RECURRENCE_FIELDS);
    assert_eq!(renamed["template"]["title"], "Weekly report");
    assert_eq!(renamed["template"]["assignee_id"], Value::Null);
    assert_eq!(renamed["text"], "every monday at 8:30");
    assert_eq!(renamed["sentence"], "Every Monday at 08:30");
    assert_eq!(renamed["next_at"], madrid("2030-01-07T08:30"));

    let (code, paused) = w
        .forge
        .patch(&format!("/api/recurrences/{id}"), json!({"paused": true}))
        .await;
    assert_eq!(code, StatusCode::OK, "{paused}");
    assert_eq!(paused["recurrence"]["paused"], true);
}

#[tokio::test]
async fn copies_list_newest_first_and_the_open_one_reads_on_the_recurrence() {
    let w = world().await;
    let made = create(
        &w.ana,
        &w.project,
        json!({"text": "every day at 9", "tz": MADRID, "title": "Water the plants"}),
    )
    .await;
    let id = made["id"].as_str().unwrap();
    let first = made["next_at"].as_i64().unwrap();
    let (events, failed) = create_due_copies(&*w.store, first + DAY_MS).unwrap();
    assert!(failed.is_empty(), "{failed:?}");
    assert_eq!(events.len(), 1, "one copy while it is open");
    let key = events[0].issue_key.clone().unwrap();

    let (_, read) = w.ana.get(&format!("/api/recurrences/{id}")).await;
    assert_eq!(read["recurrence"]["open_copy"], key);
    let day = jiff::Timestamp::from_millisecond(first)
        .unwrap()
        .to_zoned(TimeZone::get(MADRID).unwrap())
        .date()
        .to_string();
    assert_eq!(
        read["copies"],
        json!([{"key": key, "title": "Water the plants", "status": "todo",
                "due_date": day, "occurrence_at": first}])
    );

    let (_, issues) = w.forge.get(&format!("/api/issues?recurrence={id}")).await;
    let issues = issues.as_array().unwrap();
    assert_eq!(issues.len(), 1, "{issues:?}");
    assert_eq!(issues[0]["recurrence_id"], id);
    assert_eq!(issues[0]["occurrence_at"], first);
    let (_, one) = w.forge.get(&format!("/api/issues/{key}")).await;
    assert_eq!(one["issue"]["recurrence_id"], id, "{one}");
}

#[tokio::test]
async fn an_issue_becomes_the_first_copy_and_lends_its_fields() {
    let w = world().await;
    let (_, issue) = w
        .ana
        .post(
            "/api/issues",
            json!({"project_id": w.project, "title": "Pay the rent", "complexity": "mid"}),
        )
        .await;
    let key = issue["issue"]["key"].as_str().unwrap();
    let made = create(
        &w.ana,
        &w.project,
        json!({"text": "every month on the 1st", "from_issue": key}),
    )
    .await;
    assert_eq!(made["template"]["title"], "Pay the rent");
    assert_eq!(made["template"]["complexity"], "mid");
    assert_eq!(made["open_copy"], key);
    let (_, issue) = w.ana.get(&format!("/api/issues/{key}")).await;
    assert_eq!(issue["issue"]["recurrence_id"], made["id"]);
}

/// A recurrence made from an issue with a time leaves that issue its time; the
/// copies it makes are due on a day.
#[tokio::test]
async fn an_issue_keeps_its_due_time_and_its_copies_have_none() {
    let w = world().await;
    let (code, issue) = w
        .ana
        .post(
            "/api/issues",
            json!({"project_id": w.project, "title": "Pay the rent", "due_date": "2026-12-24",
                   "due_time": "15:00", "due_tz": MADRID}),
        )
        .await;
    assert_eq!(code, StatusCode::CREATED, "{issue}");
    let key = issue["issue"]["key"].as_str().unwrap().to_string();
    let made = create(
        &w.ana,
        &w.project,
        json!({"text": "every day at 9", "tz": MADRID, "from_issue": key}),
    )
    .await;
    let (_, after) = w.ana.get(&format!("/api/issues/{key}")).await;
    for field in ["due_date", "due_time", "due_tz", "due_at"] {
        assert_eq!(after["issue"][field], issue["issue"][field], "{after}");
    }

    let (code, closed) = w
        .ana
        .patch(&format!("/api/issues/{key}"), json!({"status": "done"}))
        .await;
    assert_eq!(code, StatusCode::OK, "{closed}");
    let next = made["next_at"].as_i64().unwrap();
    let (events, failed) = create_due_copies(&*w.store, next + DAY_MS).unwrap();
    assert!(failed.is_empty(), "{failed:?}");
    let copy = events[0].issue_key.clone().unwrap();
    let (_, copy) = w.ana.get(&format!("/api/issues/{copy}")).await;
    assert!(copy["issue"]["due_date"].is_string(), "{copy}");
    for field in ["due_time", "due_tz", "due_at"] {
        assert_eq!(copy["issue"][field], Value::Null, "{copy}");
    }
}

#[tokio::test]
async fn any_member_deletes_and_restores_a_recurrence_once() {
    let w = world().await;
    let made = create(
        &w.ana,
        &w.project,
        json!({"text": "every day", "title": "Back up"}),
    )
    .await;
    let path = format!("/api/recurrences/{}", made["id"].as_str().unwrap());
    let (code, body) = w.forge.delete(&path).await;
    assert_eq!(code, StatusCode::OK, "{body}");
    let (_, listed) = w
        .ana
        .get(&format!("/api/projects/{}/recurrences", w.project))
        .await;
    assert_eq!(listed["recurrences"], json!([]));
    let (code, _) = w.ana.get(&path).await;
    assert_eq!(code, StatusCode::NOT_FOUND);

    let (code, body) = w.forge.post(&format!("{path}/restore"), json!({})).await;
    assert_eq!(code, StatusCode::OK, "{body}");
    assert_eq!(keys(&body["recurrence"]), RECURRENCE_FIELDS);
    assert_eq!(body["recurrence"]["template"]["title"], "Back up");
    let (code, body) = w.forge.post(&format!("{path}/restore"), json!({})).await;
    assert_eq!(code, StatusCode::CONFLICT, "{body}");
}

#[tokio::test]
async fn upcoming_periods_show_what_is_queued_and_what_is_to_come() {
    let w = world().await;
    let now = zirkular::now_ms();
    // Made three days ago, so three periods are queued behind nothing.
    let draft = RecurrenceDraft {
        project_id: w.project.clone(),
        text: "every day at 12".into(),
        tz: Some(MADRID.into()),
        title: Some("Lunch order".into()),
        assignee_id: Some(w.ana.id.clone()),
        ..RecurrenceDraft::default()
    };
    let made = w
        .store
        .transact(&mut |tx| {
            apply_in(
                tx,
                &Actor::Member(w.ana.id.clone()),
                &Command::CreateRecurrence(draft.clone()),
                now - 3 * DAY_MS,
            )
        })
        .unwrap();
    let id = made[0].payload["id"].as_str().unwrap().to_string();
    let paused = create(
        &w.ana,
        &w.project,
        json!({"text": "every day", "title": "Never shown"}),
    )
    .await;
    w.ana
        .patch(
            &format!("/api/recurrences/{}", paused["id"].as_str().unwrap()),
            json!({"paused": true}),
        )
        .await;

    let today = today_in_madrid();
    let from = today.checked_sub(jiff::Span::new().days(3)).unwrap();
    let to = today.checked_add(jiff::Span::new().days(3)).unwrap();
    let (code, body) = w
        .forge
        .get(&format!("/api/occurrences?from={from}&to={to}"))
        .await;
    let after = zirkular::now_ms();
    assert_eq!(code, StatusCode::OK, "{body}");
    let occurrences = body["occurrences"].as_array().unwrap();
    assert!(occurrences
        .iter()
        .all(|o| o["recurrence_id"] == id.as_str()));
    let first = &occurrences[0];
    assert_eq!(
        keys(first),
        [
            "assignee_id",
            "at",
            "day",
            "project_id",
            "queued",
            "recurrence_id",
            "title"
        ]
    );
    assert_eq!(first["project_id"], w.project);
    assert_eq!(first["title"], "Lunch order");
    assert_eq!(first["assignee_id"], w.ana.id);
    let queued = occurrences.iter().filter(|o| o["queued"] == true).count();
    let (_, read) = w.ana.get(&format!("/api/recurrences/{id}")).await;
    assert_eq!(read["recurrence"]["queued"], queued, "{read}");
    assert!((2..=3).contains(&queued), "{occurrences:?}");
    for o in occurrences {
        let at = o["at"].as_i64().unwrap();
        if at <= now {
            assert_eq!(o["queued"], true, "{o}");
        }
        if at > after {
            assert_eq!(o["queued"], false, "{o}");
        }
        let day: Date = o["day"].as_str().unwrap().parse().unwrap();
        assert!(day >= from && day <= to);
        assert_eq!(
            jiff::Timestamp::from_millisecond(at)
                .unwrap()
                .to_zoned(TimeZone::get(MADRID).unwrap())
                .date(),
            day
        );
    }
    assert!(occurrences
        .windows(2)
        .all(|w| w[0]["at"].as_i64() <= w[1]["at"].as_i64()));
    assert!(occurrences.iter().any(|o| o["queued"] == false));

    let (_, filtered) = w
        .forge
        .get(&format!("/api/occurrences?from={from}&to={to}&project=OPS"))
        .await;
    assert_eq!(filtered["occurrences"], body["occurrences"]);
}

#[tokio::test]
async fn a_range_of_upcoming_periods_teaches_its_limits() {
    let w = world().await;
    for query in [
        "from=2030-01-01&to=2030-03-05",
        "from=2030-01-10&to=2030-01-01",
        "from=tomorrow&to=2030-01-01",
    ] {
        let (code, body) = w.forge.get(&format!("/api/occurrences?{query}")).await;
        assert_eq!(code, StatusCode::BAD_REQUEST, "{query}: {body}");
        assert_eq!(error_code(&body), "invalid");
    }
    let (code, body) = w
        .forge
        .get("/api/occurrences?from=2030-01-01&to=2030-03-04")
        .await;
    assert_eq!(code, StatusCode::OK, "62 days apart is the most: {body}");
}

#[tokio::test]
async fn a_personal_project_s_recurrences_are_its_owner_s_alone() {
    let w = world().await;
    let bo = Client::human(&w.store, "Bo");
    let (_, projects) = w.ana.get("/api/projects").await;
    let personal = projects
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == w.ana.id.as_str())
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_string();
    let made = create(
        &w.ana,
        &personal,
        json!({"text": "every day at 7", "title": "Stretch"}),
    )
    .await;
    let path = format!("/api/recurrences/{}", made["id"].as_str().unwrap());
    let today = today_in_madrid();
    let week = format!(
        "/api/occurrences?from={today}&to={}",
        today.checked_add(jiff::Span::new().days(6)).unwrap()
    );
    let (_, mine) = w.ana.get(&week).await;
    assert!(!mine["occurrences"].as_array().unwrap().is_empty());

    for outsider in [&bo, &w.forge] {
        let (code, _) = outsider.get(&path).await;
        assert_eq!(code, StatusCode::NOT_FOUND);
        let (code, _) = outsider
            .get(&format!("/api/projects/{personal}/recurrences"))
            .await;
        assert_eq!(code, StatusCode::NOT_FOUND);
        let (code, _) = outsider.patch(&path, json!({"paused": true})).await;
        assert_eq!(code, StatusCode::NOT_FOUND);
        let (code, _) = outsider.delete(&path).await;
        assert_eq!(code, StatusCode::NOT_FOUND);
        let (_, theirs) = outsider.get(&week).await;
        assert_eq!(theirs["occurrences"], json!([]));
        let (_, snapshot) = outsider.get("/api/snapshot").await;
        assert_eq!(snapshot["recurrences"], json!([]), "{snapshot}");
    }
    let (_, snapshot) = w.ana.get("/api/snapshot").await;
    let kept = &snapshot["recurrences"][0];
    assert_eq!(kept["id"], made["id"]);
    assert!(
        kept.get("next_at").is_none(),
        "the snapshot keeps only the definition"
    );
}

/// The copies of a recurrence, oldest first.
fn copies_of(store: &dyn Store, id: &str) -> Vec<(String, Option<i64>, Status)> {
    let mut copies = store
        .issues(&IssueFilter {
            recurrence: Some(id.to_string()),
            ..IssueFilter::default()
        })
        .unwrap();
    copies.sort_by_key(|issue| issue.number);
    copies
        .into_iter()
        .map(|issue| (issue.key, issue.occurrence_at, issue.status))
        .collect()
}

#[tokio::test]
async fn the_server_makes_what_came_due_while_it_was_down_then_the_next_as_soon_as_one_closes() {
    let dir = tempfile::tempdir().unwrap();
    let store = Arc::new(SqliteStore::open(&dir.path().join("zirkular.db")).unwrap());
    let ana = Client::human(&store, "Ana");
    let (_, project) = ana
        .post("/api/projects", json!({"key": "OPS", "name": "Operations"}))
        .await;
    // Made two days ago, with no server running since.
    let made = store
        .transact(&mut |tx| {
            apply_in(
                tx,
                &Actor::Member(ana.id.clone()),
                &Command::CreateRecurrence(RecurrenceDraft {
                    project_id: project["project"]["id"].as_str().unwrap().into(),
                    text: "every day at 9".into(),
                    tz: Some(MADRID.into()),
                    title: Some("Stand-up notes".into()),
                    ..RecurrenceDraft::default()
                }),
                zirkular::now_ms() - 2 * DAY_MS,
            )
        })
        .unwrap();
    let id = made[0].payload["id"].as_str().unwrap().to_string();
    assert!(copies_of(&*store, &id).is_empty());

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server = tokio::spawn(zirkular::server::serve(
        zirkular::server::AppState::new(store.clone()),
        listener,
    ));
    let made_by = |count: usize| {
        let store = store.clone();
        let id = id.clone();
        async move {
            for _ in 0..100 {
                if copies_of(&*store, &id).len() >= count {
                    return;
                }
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
            panic!("no copy number {count} within 5 s");
        }
    };
    made_by(1).await;
    let first = copies_of(&*store, &id);
    assert_eq!(
        first.len(),
        1,
        "one copy, however many periods came: {first:?}"
    );

    apply(
        &*store,
        &Actor::Member(ana.id.clone()),
        Command::UpdateIssue {
            key: first[0].0.clone(),
            patch: IssuePatch {
                status: Some(Status::Done),
                ..IssuePatch::default()
            },
        },
    )
    .unwrap();
    made_by(2).await;
    server.abort();
    let _ = server.await;
    let copies = copies_of(&*store, &id);
    assert_eq!(copies.len(), 2, "{copies:?}");
    assert_eq!(copies[1].2, Status::Todo);
    assert!(
        copies[0].1 < copies[1].1,
        "periods come in order: {copies:?}"
    );
}
