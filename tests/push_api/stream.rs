//! The live stream of a human's notifications (law 28): what an app that Web
//! Push does not reach shows while it is open, over HTTP.

use std::time::Duration;

use axum::body::BodyDataStream;
use futures_util::StreamExt;
use tokio::net::TcpListener;
use tokio::time::timeout;
use zirkular::push::stream::BACKLOG;

use super::*;

const STREAM: &str = "/api/me/notifications/stream";
const LAST_EVENT_ID: &str = "last-event-id";
/// Long enough for a loaded machine, shorter than one try at a push service.
const WAIT: Duration = Duration::from_secs(5);
const WORKSPACE: &str = "zirkular";

/// An open stream.
struct Feed {
    body: BodyDataStream,
    text: String,
}

impl Feed {
    /// The next message with its id, or `None` once the server ended it.
    async fn next(&mut self) -> Option<(i64, Value)> {
        loop {
            while let Some(end) = self.text.find("\n\n") {
                let block: String = self.text.drain(..end + 2).collect();
                let field = |name: &str| {
                    block
                        .lines()
                        .find_map(|line| line.strip_prefix(name))
                        .map(str::trim)
                };
                // Anything else is a keep-alive comment.
                if let Some(data) = field("data:") {
                    let id = field("id:").expect("every message has an id");
                    return Some((id.parse().unwrap(), serde_json::from_str(data).unwrap()));
                }
            }
            let chunk = timeout(WAIT, self.body.next())
                .await
                .expect("the stream went quiet")?;
            self.text
                .push_str(&String::from_utf8_lossy(&chunk.unwrap()));
        }
    }

    async fn message(&mut self) -> Value {
        self.next().await.expect("the stream ended").1
    }

    /// The first message: the keys of the issues that are up, and the id.
    async fn up(&mut self) -> (i64, Vec<String>) {
        let (id, up) = self.next().await.expect("the stream ended");
        assert_eq!((&up["v"], &up["type"]), (&json!(1), &json!("up")), "{up}");
        let keys = up["issues"].as_array().unwrap().iter().map(|issue| {
            assert_eq!(issue["workspace"], WORKSPACE, "{up}");
            issue["issue"].as_str().unwrap().to_string()
        });
        (id, sorted(keys.collect()))
    }

    async fn ends(&mut self) {
        let last = self.next().await;
        assert_eq!(last, None, "expected the stream to end");
    }
}

fn sorted(mut keys: Vec<String>) -> Vec<String> {
    keys.sort();
    keys
}

impl Client {
    async fn request_stream(
        &self,
        path: &str,
        last_event_id: Option<&str>,
    ) -> axum::response::Response {
        let mut req = Request::get(path);
        req = match &self.credential {
            None => req,
            Some(Credential::Bearer(t)) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Some(Credential::Cookie(s)) => {
                req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}"))
            }
        };
        if let Some(id) = last_event_id {
            req = req.header(LAST_EVENT_ID, id);
        }
        router_with(self.state.clone())
            .oneshot(req.body(Body::empty()).unwrap())
            .await
            .unwrap()
    }

    async fn listen_at(&self, path: &str, last_event_id: Option<&str>) -> Feed {
        let res = self.request_stream(path, last_event_id).await;
        assert_eq!(res.status(), StatusCode::OK);
        assert_eq!(res.headers()[header::CONTENT_TYPE], "text/event-stream");
        Feed {
            body: res.into_body().into_data_stream(),
            text: String::new(),
        }
    }

    async fn listen(&self) -> Feed {
        self.listen_at(STREAM, None).await
    }

    /// Reconnects after a break, having got as far as `id`.
    async fn listen_after(&self, id: i64) -> Feed {
        self.listen_at(STREAM, Some(&id.to_string())).await
    }

    /// A new issue of the shared project, by this client.
    async fn files(&self, title: &str) -> String {
        let (status, created) = self
            .post("/api/issues", json!({"project": "ZIR", "title": title}))
            .await;
        assert_eq!(status, StatusCode::CREATED, "{created}");
        created["issue"]["key"].as_str().unwrap().to_string()
    }

    async fn mentions(&self, who: &Client, issue: &str) {
        let body = json!({"body": format!("Look, @{{{}}}", who.id().await)});
        let (status, answer) = self
            .post(&format!("/api/issues/{issue}/comments"), body)
            .await;
        assert_eq!(status, StatusCode::CREATED, "{answer}");
    }

    async fn reads(&self, issue: &str) {
        let (_, inbox) = self.get("/api/me/inbox").await;
        let row = inbox["rows"]
            .as_array()
            .unwrap()
            .iter()
            .find(|row| row["issue_key"] == issue)
            .unwrap_or_else(|| panic!("no row for {issue}: {inbox}"));
        let mark = json!({"marks": [{
            "issue_key": issue,
            "read_through": row["latest"]["seq"],
            "archived_through": 0,
        }]});
        let (status, answer) = self.post("/api/me/inbox/marks", mark).await;
        assert_eq!(status, StatusCode::OK, "{answer}");
    }

    /// One turn of the notifier.
    async fn notifier_runs(&self) {
        self.state.send_pushes().await.unwrap();
    }
}

/// A server with two humans and a shared project: Ada, its owner, and Bo.
async fn two_humans() -> (Client, Client) {
    let client = Client::new().sending_here();
    let ada = client.human("Ada", ADA).await;
    let bo = client.human("Bo", BO).await;
    let (status, body) = bo
        .post("/api/projects", json!({"key": "ZIR", "name": "Zirkular"}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    (ada, bo)
}

/// Quiet hours that hold right now, whatever the time.
fn quiet_now() -> Value {
    let now = jiff::Timestamp::now().to_zoned(jiff::tz::TimeZone::UTC);
    let at = |hours: i64| {
        let time = now
            .checked_add(jiff::Span::new().hours(hours))
            .unwrap()
            .strftime("%H:%M");
        time.to_string()
    };
    json!({"quiet": {"enabled": true, "tz": "UTC", "from": at(-1), "to": at(2)}})
}

async fn show(by: &Client, issue: &str, title: &str, count: usize, alert: bool) -> Value {
    let by = by.id().await;
    json!({
        "v": 1, "type": "show", "issue": issue, "workspace": WORKSPACE, "title": title,
        "count": count, "alert": alert,
        "newest": {"kind": "mention", "actor": "Bo", "actor_id": by, "text": "Look, @Ada"},
        "open": {"issue": issue},
    })
}

fn clear(issue: &str) -> Value {
    json!({"v": 1, "type": "clear", "issue": issue, "workspace": WORKSPACE})
}

/// The type and issue of a message, for when the rest is not the point.
fn told(message: &Value) -> (String, String) {
    let text = |field: &str| message[field].as_str().unwrap_or_default().to_string();
    (text("type"), text("issue"))
}

fn shows(issue: &str) -> (String, String) {
    ("show".into(), issue.into())
}

#[tokio::test]
async fn it_says_what_is_up_then_carries_what_the_phone_gets() {
    let (ada, bo) = two_humans().await;
    let first = bo.files("Ship push").await;

    let mut feed = ada.listen().await;
    assert_eq!(feed.up().await.1, Vec::<String>::new(), "sent when empty");

    bo.mentions(&ada, &first).await;
    ada.notifier_runs().await;
    assert_eq!(
        feed.message().await,
        show(&bo, &first, "Ship push", 1, true).await
    );

    // Within the alert gap the notification is replaced without a sound.
    bo.mentions(&ada, &first).await;
    ada.notifier_runs().await;
    assert_eq!(
        feed.message().await,
        show(&bo, &first, "Ship push", 2, false).await
    );

    let mut second = ada.listen().await;
    assert_eq!(second.up().await.1, std::slice::from_ref(&first));

    ada.reads(&first).await;
    ada.notifier_runs().await;
    assert_eq!(feed.message().await, clear(&first));
    assert_eq!(second.message().await, clear(&first));
}

#[tokio::test]
async fn it_is_for_the_signed_in_human_and_carries_only_theirs() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let mut hers = ada.listen().await;
    let mut his = bo.listen().await;
    hers.up().await;
    his.up().await;

    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    ada.mentions(&bo, &issue).await;
    ada.notifier_runs().await;

    assert_eq!(
        hers.message().await,
        show(&bo, &issue, "Ship push", 1, true).await
    );
    // Replying is not reading: hers stays up, and his first message is his own.
    let newest = his.message().await["newest"].clone();
    assert_eq!(newest["actor"], "Ada");
    assert_eq!(newest["actor_id"], ada.id().await);

    let phone = ada.phone(PHONE).await;
    assert_eq!(phone.listen().await.up().await.1, [issue]);

    let res = ada.agent().request_stream(STREAM, None).await;
    assert_eq!(res.status(), StatusCode::FORBIDDEN);
    let body = res.into_body().collect().await.unwrap().to_bytes();
    let body: Value = serde_json::from_slice(&body).unwrap();
    assert!(message(&body).contains("/api/me/events"), "{body}");

    let nobody = Client {
        credential: None,
        ..ada.clone()
    };
    let res = nobody.request_stream(STREAM, None).await;
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn it_follows_the_settings_as_the_phone_does() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let mut feed = ada.listen().await;
    feed.up().await;

    ada.patch(NOTIFICATIONS, json!({"mentions": false})).await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    ada.patch(NOTIFICATIONS, json!({"mentions": true})).await;
    ada.patch(NOTIFICATIONS, quiet_now()).await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    ada.patch(NOTIFICATIONS, json!({"quiet": {"enabled": false}}))
        .await;
    ada.notifier_runs().await;
    ada.reads(&issue).await;
    ada.notifier_runs().await;

    // One show, when quiet hours let go of it, and its clear: nothing sooner.
    assert_eq!(
        feed.message().await,
        show(&bo, &issue, "Ship push", 2, true).await
    );
    assert_eq!(feed.message().await, clear(&issue));
}

#[tokio::test]
async fn a_break_is_made_up_with_a_show_for_what_is_up_and_was_shown_since() {
    let (ada, bo) = two_humans().await;
    let grows = bo.files("Grows").await;
    let read = bo.files("Read").await;
    let same = bo.files("Same").await;
    let new = bo.files("New").await;
    let later = bo.files("Later").await;
    let mut feed = ada.listen().await;
    feed.up().await;
    for issue in [&grows, &read, &same] {
        bo.mentions(&ada, issue).await;
    }
    ada.notifier_runs().await;
    let mut cursor = 0;
    for _ in 0..3 {
        cursor = feed.next().await.unwrap().0;
    }
    drop(feed);

    bo.mentions(&ada, &grows).await;
    bo.mentions(&ada, &new).await;
    ada.reads(&read).await;
    ada.notifier_runs().await;

    let header = ada.listen_after(cursor).await;
    let query = ada
        .listen_at(&format!("{STREAM}?after={cursor}"), None)
        .await;
    let mut resumed = 0;
    for mut feed in [header, query] {
        let (_, up) = feed.up().await;
        assert_eq!(up, sorted(vec![grows.clone(), new.clone(), same.clone()]));
        // They alert: this computer has not shown them, whatever the phone did.
        let mut replayed = vec![];
        for _ in 0..2 {
            let (id, message) = feed.next().await.unwrap();
            resumed = id;
            replayed.push(message);
        }
        replayed.sort_by_key(|m| m["count"].as_u64());
        assert_eq!(
            replayed,
            [
                show(&bo, &new, "New", 1, true).await,
                show(&bo, &grows, "Grows", 2, true).await
            ]
        );
    }

    // Caught up: nothing again, and live messages go on.
    let mut feed = ada.listen_after(resumed).await;
    feed.up().await;
    bo.mentions(&ada, &later).await;
    ada.notifier_runs().await;
    assert_eq!(told(&feed.message().await), shows(&later));
}

#[tokio::test]
async fn without_an_id_nothing_is_replayed() {
    let (ada, bo) = two_humans().await;
    let old = bo.files("Old").await;
    let new = bo.files("New").await;
    bo.mentions(&ada, &old).await;
    ada.notifier_runs().await;

    let mut feed = ada.listen().await;
    let (id, up) = feed.up().await;
    assert_eq!(up, [old]);
    bo.mentions(&ada, &new).await;
    ada.notifier_runs().await;
    assert_eq!(told(&feed.message().await), shows(&new));

    // The first message's id is already a place to resume from.
    let mut feed = ada.listen_after(id).await;
    feed.up().await;
    assert_eq!(told(&feed.message().await), shows(&new));
}

#[tokio::test]
async fn a_break_in_the_middle_of_a_turns_messages_loses_none_of_them() {
    let (ada, bo) = two_humans().await;
    let one = bo.files("One").await;
    let two = bo.files("Two").await;
    let later = bo.files("Later").await;
    let mut feed = ada.listen().await;
    feed.up().await;
    bo.mentions(&ada, &one).await;
    bo.mentions(&ada, &two).await;
    ada.notifier_runs().await;

    let (first, message) = feed.next().await.unwrap();
    assert_eq!(told(&message), shows(&one));
    let (second, message) = feed.next().await.unwrap();
    assert_eq!(told(&message), shows(&two));
    assert!(first < second, "{first} {second}");

    let mut after_first = ada.listen_after(first).await;
    after_first.up().await;
    after_first.gets(&[&two]).await;

    let mut after_both = ada.listen_after(second).await;
    after_both.up().await;
    bo.mentions(&ada, &later).await;
    ada.notifier_runs().await;
    assert_eq!(told(&after_both.message().await), shows(&later));

    // A replay resumes the same way.
    let mut replay = ada.listen_after(0).await;
    replay.up().await;
    let (cursor, seen) = replay.next().await.unwrap();
    let mut resumed = ada.listen_after(cursor).await;
    resumed.up().await;
    let unseen: Vec<&String> = [&one, &two, &later]
        .into_iter()
        .filter(|issue| told(&seen) != shows(issue))
        .collect();
    resumed.gets(&unseen).await;
}

#[tokio::test]
async fn a_replay_is_silent_in_quiet_hours_and_respects_the_kinds_as_they_are_now() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let later = bo.files("Later").await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;

    ada.patch(NOTIFICATIONS, quiet_now()).await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    // What quiet hours hold is not replayed: the count is what was shown.
    let mut feed = ada.listen_after(0).await;
    feed.up().await;
    assert_eq!(
        feed.message().await,
        show(&bo, &issue, "Ship push", 1, false).await
    );

    // Still up on the phone, so still listed, but no longer shown anew.
    ada.patch(
        NOTIFICATIONS,
        json!({"mentions": false, "quiet": {"enabled": false}}),
    )
    .await;
    let mut feed = ada.listen_after(0).await;
    assert_eq!(feed.up().await.1, [issue]);
    ada.patch(NOTIFICATIONS, json!({"mentions": true})).await;
    bo.mentions(&ada, &later).await;
    ada.notifier_runs().await;
    assert_eq!(told(&feed.message().await), shows(&later));
}

#[tokio::test]
async fn a_replay_never_shows_someone_only_their_own_doing() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let later = bo.files("Later").await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    let note = json!({
        "to": ada.id().await,
        "title": "Ship it?",
        "blocks": [{"id": "ok", "type": "approval", "label": "Ship"}],
    });
    let (status, body) = ada
        .post(&format!("/api/issues/{issue}/requests"), note)
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    // Shown with the mention, while that was open beside it.
    ada.notifier_runs().await;
    ada.reads(&issue).await;
    ada.notifier_runs().await;

    // The phone keeps what it had; only her own request is open now.
    let mut feed = ada.listen_after(0).await;
    assert_eq!(feed.up().await.1, [issue]);
    bo.mentions(&ada, &later).await;
    ada.notifier_runs().await;
    assert_eq!(told(&feed.message().await), shows(&later));
}

#[tokio::test]
async fn what_they_can_no_longer_see_is_not_listed_before_the_notifier_says_so() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    bo.mentions(&ada, &issue).await;
    ada.notifier_runs().await;
    let (status, _) = bo
        .call("DELETE", &format!("/api/issues/{issue}"), None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let mut feed = ada.listen_after(0).await;
    assert_eq!(feed.up().await.1, Vec::<String>::new());
    ada.notifier_runs().await;
    assert_eq!(feed.message().await, clear(&issue));
}

#[tokio::test]
async fn an_id_it_did_not_give_is_refused_with_how_to_ask() {
    let (ada, _) = two_humans().await;
    let header = |id: &'static str| (STREAM.to_string(), Some(id));
    let query = |q: &str| (format!("{STREAM}?{q}"), None);

    for (path, id) in [
        header("yesterday"),
        header("-1"),
        header("1.5"),
        query("after=yesterday"),
        query("after=-1"),
        query("since=1"),
    ] {
        let res = ada.request_stream(&path, id).await;
        assert_eq!(res.status(), StatusCode::BAD_REQUEST, "{path} {id:?}");
        let body = res.into_body().collect().await.unwrap().to_bytes();
        let body: Value = serde_json::from_slice(&body).unwrap();
        let taught = message(&body);
        assert!(taught.contains("Last-Event-ID"), "{path} {id:?} → {body}");
        assert!(taught.contains("after"), "{path} {id:?} → {body}");
    }
}

#[tokio::test]
async fn a_stream_that_is_not_read_is_ended_rather_than_skipped_over() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let mut feed = ada.listen().await;

    for _ in 0..=BACKLOG {
        bo.mentions(&ada, &issue).await;
        ada.notifier_runs().await;
    }

    feed.up().await;
    let mut counts = vec![];
    while let Some((_, message)) = feed.next().await {
        counts.push(message["count"].as_u64().unwrap());
    }
    let first: Vec<u64> = (1..=counts.len() as u64).collect();
    assert_eq!(counts, first, "what arrived has no hole in it");
    assert!(counts.len() <= BACKLOG, "{counts:?}");
}

#[tokio::test]
async fn it_ends_when_the_server_shuts_down() {
    let (ada, _) = two_humans().await;
    let mut feed = ada.listen().await;
    feed.up().await;

    ada.state.hub.close();

    feed.ends().await;
    ada.listen().await.ends_after_up().await;
}

impl Feed {
    /// Reads until each of these issues was shown.
    async fn gets(&mut self, issues: &[&String]) {
        let mut wanted: Vec<_> = issues.iter().map(|issue| shows(issue)).collect();
        while !wanted.is_empty() {
            let message = told(&self.message().await);
            wanted.retain(|one| *one != message);
        }
    }

    /// Opened while shutting down: at most the first message, then the end.
    async fn ends_after_up(mut self) {
        while let Some((_, message)) = self.next().await {
            assert_eq!(message["type"], "up");
        }
    }
}

#[tokio::test]
async fn it_ends_with_the_session_and_says_nothing_more() {
    let (ada, bo) = two_humans().await;
    let issue = bo.files("Ship push").await;
    let elsewhere = ada.signed_in_again(ADA);
    let mut feed = ada.listen().await;
    let mut other = elsewhere.listen().await;
    feed.up().await;
    other.up().await;

    let (status, _) = ada.call("POST", "/api/logout", None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    bo.mentions(&elsewhere, &issue).await;
    elsewhere.notifier_runs().await;

    feed.ends().await;
    assert_eq!(told(&other.message().await), shows(&issue));
}

#[tokio::test]
async fn it_ends_when_the_phone_is_unpaired_or_the_account_ended() {
    let (ada, bo) = two_humans().await;
    let phone = ada.phone(PHONE).await;
    let mut feed = phone.listen().await;
    feed.up().await;
    let (status, _) = phone.call("DELETE", "/api/devices/current", None).await;
    assert!(status.is_success(), "{status}");
    feed.ends().await;

    let mut feed = bo.listen().await;
    feed.up().await;
    let end = Command::EndAccount { id: bo.id().await };
    apply(&*bo.store, &Actor::System, end).unwrap();
    feed.ends().await;
}

#[tokio::test]
async fn someone_removed_from_a_workspace_gets_only_the_clear_of_what_is_up() {
    let (ada, bo) = two_humans().await;
    let issue = ada.files("Ship push").await;
    ada.mentions(&bo, &issue).await;
    bo.notifier_runs().await;
    let mut feed = bo.listen().await;
    assert_eq!(feed.up().await.1, std::slice::from_ref(&issue));

    let path = format!("/api/workspaces/{WORKSPACE}/members/{}", bo.id().await);
    let (status, body) = ada.call("DELETE", &path, None).await;
    assert_eq!(status, StatusCode::OK, "{body}");

    // Signed in still, so told to take down what they may no longer see.
    let mut reopened = bo.listen_after(0).await;
    assert_eq!(reopened.up().await.1, Vec::<String>::new());
    bo.notifier_runs().await;
    assert_eq!(feed.message().await, clear(&issue));
    assert_eq!(reopened.message().await, clear(&issue));
}

#[tokio::test]
async fn a_push_service_that_never_answers_does_not_hold_the_stream() {
    let (ada, bo) = two_humans().await;
    // It takes the connection and says nothing.
    let silent = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let phone = ada.phone(PHONE).await;
    let (_, devices) = phone.get("/api/devices").await;
    let device = devices["devices"]
        .as_array()
        .unwrap()
        .iter()
        .find(|d| d["current"] == true)
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_string();
    let receiver = Receiver::generate();
    let sub = NewPushSubscription {
        endpoint: format!("http://{}/wpush/ada", silent.local_addr().unwrap()),
        p256dh: receiver.public_key(),
        auth: receiver.auth.to_vec(),
    };
    ada.store
        .put_device_push(&ada.id().await, &device, &sub, zirkular::now_ms())
        .unwrap();
    let one = bo.files("One").await;
    let two = bo.files("Two").await;
    let mut feed = ada.listen().await;
    feed.up().await;

    // The server with its own loops, sharing this state.
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    tokio::spawn(zirkular::server::serve(ada.state.clone(), listener));
    bo.mentions(&ada, &one).await;
    assert_eq!(told(&feed.message().await), shows(&one));
    let held = timeout(WAIT, silent.accept())
        .await
        .expect("the phone's push was tried")
        .unwrap();
    bo.mentions(&ada, &two).await;

    assert_eq!(told(&feed.message().await), shows(&two));
    drop(held);
}
