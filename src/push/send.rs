//! Sending: each message encrypted to each of the human's subscriptions and
//! posted to its push service with VAPID (wire §1). A subscription gets its
//! messages in order; different subscriptions are sent to at once.

use std::collections::HashMap;
use std::time::Duration;

use reqwest::header::{
    HeaderMap, HeaderName, HeaderValue, AUTHORIZATION, CONTENT_ENCODING, CONTENT_TYPE,
};
use reqwest::StatusCode;

use crate::error::{Error, Result};
use crate::fetch::{self, Answer, Policy};
use crate::model::{MemberId, PushSubscription};
use crate::push::crypto;
use crate::push::notify::Outgoing;
use crate::push::payload::Message;
use crate::push::Push;
use crate::store::Store;

/// One message for one subscription.
#[derive(Debug, Clone)]
pub struct Job {
    pub subscription: PushSubscription,
    pub message: Message,
}

/// Tries for one message, the first included, while the service answers 429
/// or 5xx or cannot be reached.
pub const MAX_TRIES: u32 = 3;
/// The wait before the second try; it doubles before the third.
pub const BACKOFF: Duration = Duration::from_secs(1);
/// How long a push service keeps a message for a device that is offline.
pub const TTL_SECONDS: &str = "86400";

const TTL: HeaderName = HeaderName::from_static("ttl");
const URGENCY: HeaderName = HeaderName::from_static("urgency");
const TOPIC: HeaderName = HeaderName::from_static("topic");
const AES128GCM: &str = "aes128gcm";
const OCTET_STREAM: &str = "application/octet-stream";
const URGENT: &str = "high";
const NOT_URGENT: &str = "normal";

/// What waited while an earlier delivery ran, as one message for each human
/// and notification: the newest, which alerts if one it replaces was to.
pub fn coalesce(outgoing: Vec<Outgoing>) -> Vec<Outgoing> {
    let mut newest: Vec<Outgoing> = vec![];
    for next in outgoing {
        let same = newest.iter_mut().find(|last| {
            last.member == next.member
                && last.message.issue() == next.message.issue()
                && last.message.workspace() == next.message.workspace()
        });
        let Some(last) = same else {
            newest.push(next);
            continue;
        };
        let was_to_alert = matches!(&last.message, Message::Show(show) if show.alert);
        *last = next;
        if let Message::Show(show) = &mut last.message {
            show.alert |= was_to_alert;
        }
    }
    newest
}

/// Each message for each subscription its human has now.
pub fn jobs(store: &dyn Store, outgoing: Vec<Outgoing>, now: i64) -> Result<Vec<Job>> {
    let mut subscriptions: HashMap<MemberId, Vec<PushSubscription>> = HashMap::new();
    let mut jobs = vec![];
    for Outgoing { member, message } in outgoing {
        if !subscriptions.contains_key(&member) {
            let theirs = store.push_subscriptions(&member, now)?;
            subscriptions.insert(member.clone(), theirs);
        }
        jobs.extend(subscriptions[&member].iter().map(|subscription| Job {
            subscription: subscription.clone(),
            message: message.clone(),
        }));
    }
    Ok(jobs)
}

/// What became of one message.
enum Outcome {
    Delivered,
    /// The service no longer knows the subscription.
    Gone,
    Failed(String),
}

/// Sends the jobs: the ids of the subscriptions whose service answered 404 or
/// 410, which no longer exist.
pub async fn deliver(push: &Push, policy: &Policy, jobs: Vec<Job>, now: i64) -> Vec<String> {
    let mut queues: Vec<(PushSubscription, Vec<Message>)> = vec![];
    for job in jobs {
        match queues.iter_mut().find(|(s, _)| s.id == job.subscription.id) {
            Some((_, messages)) => messages.push(job.message),
            None => queues.push((job.subscription, vec![job.message])),
        }
    }
    let sends = queues
        .into_iter()
        .map(|(subscription, messages)| async move {
            for message in &messages {
                match send(push, policy, &subscription, message, now).await {
                    Outcome::Delivered => {}
                    Outcome::Gone => return Some(subscription.id),
                    Outcome::Failed(why) => {
                        tracing::warn!(
                            "push {} to {} not sent: {why}",
                            message.issue().as_str(),
                            subscription.id
                        );
                    }
                }
            }
            None
        });
    futures_util::future::join_all(sends)
        .await
        .into_iter()
        .flatten()
        .collect()
}

async fn send(
    push: &Push,
    policy: &Policy,
    subscription: &PushSubscription,
    message: &Message,
    now: i64,
) -> Outcome {
    let request = encrypt_and_sign(push, subscription, message, now);
    let (headers, body) = match request {
        Ok(request) => request,
        Err(e) => return Outcome::Failed(e.to_string()),
    };
    let mut wait = push.backoff();
    let mut last = String::new();
    for attempt in 1..=MAX_TRIES {
        if attempt > 1 {
            tokio::time::sleep(wait).await;
            wait *= 2;
        }
        match fetch::post(
            policy,
            &subscription.endpoint,
            headers.clone(),
            body.clone(),
        )
        .await
        {
            Ok(answer) if answer.status.is_success() => return Outcome::Delivered,
            Ok(Answer {
                status: StatusCode::NOT_FOUND | StatusCode::GONE,
                ..
            }) => return Outcome::Gone,
            Ok(answer)
                if answer.status == StatusCode::TOO_MANY_REQUESTS
                    || answer.status.is_server_error() =>
            {
                last = answered(&answer);
            }
            Ok(answer) => return Outcome::Failed(answered(&answer)),
            Err(e) => last = e.to_string(),
        }
    }
    Outcome::Failed(format!("{last}, {MAX_TRIES} times"))
}

/// "answered 502 Bad Gateway: <what it said>", for the log line.
fn answered(answer: &Answer) -> String {
    if answer.body.is_empty() {
        format!("answered {}", answer.status)
    } else {
        format!("answered {}: {}", answer.status, answer.body)
    }
}

fn encrypt_and_sign(
    push: &Push,
    subscription: &PushSubscription,
    message: &Message,
    now: i64,
) -> Result<(HeaderMap, Vec<u8>)> {
    let body = crypto::encrypt(
        &subscription.p256dh,
        &subscription.auth,
        &message.plaintext(),
    )?;
    let value = |text: &str| {
        HeaderValue::from_str(text)
            .map_err(|_| Error::Internal(format!("not a header value: {text:?}")))
    };
    let urgency = match message {
        Message::Show(_) => URGENT,
        Message::Clear { .. } => NOT_URGENT,
    };
    let mut headers = HeaderMap::new();
    headers.insert(TTL, HeaderValue::from_static(TTL_SECONDS));
    headers.insert(URGENCY, HeaderValue::from_static(urgency));
    headers.insert(TOPIC, value(&message.topic())?);
    headers.insert(CONTENT_ENCODING, HeaderValue::from_static(AES128GCM));
    headers.insert(CONTENT_TYPE, HeaderValue::from_static(OCTET_STREAM));
    headers.insert(
        AUTHORIZATION,
        value(&push.vapid().authorization(&subscription.endpoint, now)?)?,
    );
    Ok((headers, body))
}

#[cfg(test)]
mod tests {
    use std::collections::VecDeque;
    use std::sync::{Arc, Mutex};

    use axum::extract::State;
    use axum::http::{HeaderMap, StatusCode};
    use axum::Router;
    use serde_json::Value;

    use super::*;
    use crate::model::IssueId;
    use crate::push::crypto::{Receiver, Vapid};
    use crate::push::payload::{Kind, Newest, Open, Show};

    const ISSUE: &str = "ZIR-12";
    const PROJECT: &str = "p_1";
    const WORKSPACE: &str = "home";
    const PATH: &str = "/wpush/v2/sub";
    const T0: i64 = 1_800_000_000_000;

    #[derive(Debug, Clone)]
    struct Received {
        headers: HeaderMap,
        body: Vec<u8>,
    }

    /// A push service on this machine: it keeps what it gets and answers the
    /// statuses it is given, then 201.
    #[derive(Clone, Default)]
    struct Service {
        received: Arc<Mutex<Vec<Received>>>,
        answers: Arc<Mutex<VecDeque<(u16, String)>>>,
    }

    impl Service {
        async fn start(answers: &[u16]) -> (Service, String) {
            let answers: Vec<_> = answers.iter().map(|s| (*s, "")).collect();
            Service::start_with_bodies(&answers).await
        }

        async fn start_with_bodies(answers: &[(u16, &str)]) -> (Service, String) {
            let service = Service::default();
            service
                .answers
                .lock()
                .unwrap()
                .extend(answers.iter().map(|(s, b)| (*s, b.to_string())));
            let app = Router::new()
                .route(PATH, axum::routing::post(receive))
                .with_state(service.clone());
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let endpoint = format!("http://{}{PATH}", listener.local_addr().unwrap());
            tokio::spawn(async move { axum::serve(listener, app).await });
            (service, endpoint)
        }

        fn received(&self) -> Vec<Received> {
            self.received.lock().unwrap().clone()
        }
    }

    async fn receive(
        State(service): State<Service>,
        headers: HeaderMap,
        body: axum::body::Bytes,
    ) -> (StatusCode, String) {
        service.received.lock().unwrap().push(Received {
            headers,
            body: body.to_vec(),
        });
        let (status, body) = service
            .answers
            .lock()
            .unwrap()
            .pop_front()
            .unwrap_or((201, String::new()));
        (StatusCode::from_u16(status).unwrap(), body)
    }

    fn quick() -> (Push, Policy) {
        let push = Push::new(Vapid::generate()).with_backoff(Duration::from_millis(1));
        let policy = Policy {
            allow_loopback: true,
            ..Policy::default()
        };
        (push, policy)
    }

    fn subscription(id: &str, endpoint: &str, receiver: &Receiver) -> PushSubscription {
        PushSubscription {
            id: id.into(),
            member_id: "m_ana".into(),
            endpoint: endpoint.into(),
            p256dh: receiver.public_key(),
            auth: receiver.auth.to_vec(),
            device_id: None,
            name: Some("Firefox".into()),
            created_at: T0,
        }
    }

    fn show() -> Message {
        Message::Show(Show {
            issue: IssueId::new(PROJECT, ISSUE),
            workspace: WORKSPACE.into(),
            title: "Ship the push".into(),
            count: 1,
            alert: true,
            newest: Newest {
                kind: Kind::Mention,
                actor: "Bo Lee".into(),
                actor_id: "m_bo".into(),
                text: "@Ana Ruiz have a look".into(),
                due_at: None,
            },
            open: Open::Issue(ISSUE.into()),
        })
    }

    #[test]
    fn what_queued_up_goes_out_as_one_message_for_each_human_and_issue() {
        let show_of = |issue: &str, title: &str, alert| {
            let Message::Show(mut show) = show() else {
                unreachable!()
            };
            (show.issue, show.title, show.alert) = (IssueId::new("p", issue), title.into(), alert);
            Message::Show(show)
        };
        let clear_in = |issue: &str, workspace: &str| Message::Clear {
            issue: IssueId::new("p", issue),
            workspace: workspace.into(),
        };
        let out = |member: &str, message| Outgoing {
            member: member.into(),
            message,
        };

        let queued = vec![
            out("ada", show_of("ZIR-1", "first", true)),
            out("ada", show_of("ZIR-2", "gone", true)),
            out("bo", show_of("ZIR-1", "his", false)),
            out("ada", show_of("ZIR-1", "second", false)),
            out("ada", clear_in("ZIR-2", WORKSPACE)),
            out("ada", clear_in("ZIR-3", WORKSPACE)),
            out("ada", show_of("ZIR-3", "back", false)),
            // Moved: the old workspace's notification still has to come down.
            out("ada", clear_in("ZIR-4", "old")),
            out("ada", show_of("ZIR-4", "moved", false)),
        ];

        // The newest of each, and the sound an unsent one was to make.
        assert_eq!(
            coalesce(queued),
            [
                out("ada", show_of("ZIR-1", "second", true)),
                out("ada", clear_in("ZIR-2", WORKSPACE)),
                out("bo", show_of("ZIR-1", "his", false)),
                out("ada", show_of("ZIR-3", "back", false)),
                out("ada", clear_in("ZIR-4", "old")),
                out("ada", show_of("ZIR-4", "moved", false)),
            ]
        );
    }

    fn header<'a>(received: &'a Received, name: &str) -> &'a str {
        received.headers.get(name).unwrap().to_str().unwrap()
    }

    #[tokio::test]
    async fn a_show_arrives_encrypted_to_the_subscription_with_the_wire_headers() {
        let (service, endpoint) = Service::start(&[]).await;
        let (push, policy) = quick();
        let receiver = Receiver::generate();
        let job = Job {
            subscription: subscription("pb_1", &endpoint, &receiver),
            message: show(),
        };

        let gone = deliver(&push, &policy, vec![job], T0).await;

        assert!(gone.is_empty());
        let [got] = service.received().try_into().unwrap();
        assert_eq!(header(&got, "ttl"), "86400");
        assert_eq!(header(&got, "urgency"), "high");
        assert_eq!(header(&got, "topic"), show().topic());
        assert_eq!(header(&got, "content-encoding"), "aes128gcm");
        let authorization = header(&got, "authorization");
        assert!(authorization.starts_with("vapid t="), "{authorization}");
        assert!(authorization.ends_with(&format!(", k={}", push.vapid().public_key_b64())));
        let plaintext = receiver.decrypt(&got.body).unwrap();
        assert_eq!(
            serde_json::from_slice::<Value>(&plaintext).unwrap(),
            show().json()
        );
    }

    #[tokio::test]
    async fn a_clear_goes_at_normal_urgency_after_the_show_before_it() {
        let (service, endpoint) = Service::start(&[]).await;
        let (push, policy) = quick();
        let receiver = Receiver::generate();
        let sub = subscription("pb_1", &endpoint, &receiver);
        let clear = Message::Clear {
            issue: IssueId::new(PROJECT, ISSUE),
            workspace: WORKSPACE.into(),
        };
        let jobs = vec![
            Job {
                subscription: sub.clone(),
                message: show(),
            },
            Job {
                subscription: sub,
                message: clear.clone(),
            },
        ];

        deliver(&push, &policy, jobs, T0).await;

        let got = service.received();
        assert_eq!(got.len(), 2);
        assert_eq!(header(&got[1], "urgency"), "normal");
        let plaintext = receiver.decrypt(&got[1].body).unwrap();
        assert_eq!(
            serde_json::from_slice::<Value>(&plaintext).unwrap(),
            clear.json()
        );
    }

    #[tokio::test]
    async fn a_subscription_its_service_no_longer_knows_is_gone_after_one_try() {
        for status in [404, 410] {
            let (service, endpoint) = Service::start(&[status]).await;
            let (push, policy) = quick();
            let job = Job {
                subscription: subscription("pb_old", &endpoint, &Receiver::generate()),
                message: show(),
            };

            let gone = deliver(&push, &policy, vec![job], T0).await;

            assert_eq!(gone, ["pb_old"], "{status}");
            assert_eq!(service.received().len(), 1, "{status}");
        }
    }

    #[tokio::test]
    async fn a_busy_or_failing_service_is_tried_at_most_three_times() {
        let cases: [(&[u16], usize); 4] = [
            (&[503], 2),
            (&[429, 500], 3),
            (&[502, 503, 504], 3),
            (&[400], 1),
        ];
        for (answers, tries) in cases {
            let (service, endpoint) = Service::start(answers).await;
            let (push, policy) = quick();
            let job = Job {
                subscription: subscription("pb_1", &endpoint, &Receiver::generate()),
                message: show(),
            };

            let gone = deliver(&push, &policy, vec![job], T0).await;

            assert!(gone.is_empty(), "{answers:?}");
            assert_eq!(service.received().len(), tries, "{answers:?}");
        }
    }

    /// What `send` would log for a message when the service answers `answers`.
    async fn failure_reason(answers: &[(u16, &str)]) -> String {
        let (_service, endpoint) = Service::start_with_bodies(answers).await;
        let (push, policy) = quick();
        let sub = subscription("pb_1", &endpoint, &Receiver::generate());
        match send(&push, &policy, &sub, &show(), T0).await {
            Outcome::Failed(why) => why,
            _ => panic!("expected a failure"),
        }
    }

    #[tokio::test]
    async fn a_refusal_carries_the_relays_reason_into_the_log_line() {
        let relay = r#"{"error":{"code":"upstream","message":"FCM did not accept the message (403 PERMISSION_DENIED). Retry later.","fcm":{"stage":"send","status":403,"code":"PERMISSION_DENIED"}}}"#;

        let why = failure_reason(&[(502, relay), (502, relay), (502, relay)]).await;

        assert_eq!(why, format!("answered 502 Bad Gateway: {relay}, 3 times"));
        assert!(why.contains("PERMISSION_DENIED"));
    }

    #[tokio::test]
    async fn a_client_error_keeps_its_body_in_the_reason() {
        let why = failure_reason(&[(400, "bad vapid")]).await;

        assert_eq!(why, "answered 400 Bad Request: bad vapid");
    }

    #[tokio::test]
    async fn a_long_body_is_cut_to_300_bytes_and_marked() {
        let body = "x".repeat(10_000);

        let why = failure_reason(&[(400, &body)]).await;

        assert_eq!(
            why,
            format!("answered 400 Bad Request: {}…", "x".repeat(300))
        );
    }

    #[tokio::test]
    async fn a_body_with_newlines_comes_out_on_one_line() {
        let why = failure_reason(&[(400, "line one\r\nline two\n\ttabbed\n")]).await;

        assert_eq!(why, "answered 400 Bad Request: line one  line two  tabbed");
    }

    #[test]
    fn a_cut_inside_a_character_drops_the_half_character() {
        let body = format!("{}é", "x".repeat(299));

        assert_eq!(
            fetch::loggable(body.as_bytes(), 300),
            format!("{}…", "x".repeat(299))
        );
    }

    #[tokio::test]
    async fn nothing_is_posted_to_a_private_address() {
        let (service, endpoint) = Service::start(&[]).await;
        let push = Push::new(Vapid::generate()).with_backoff(Duration::from_millis(1));
        let job = Job {
            subscription: subscription("pb_1", &endpoint, &Receiver::generate()),
            message: show(),
        };

        let gone = deliver(&push, &Policy::default(), vec![job], T0).await;

        assert!(gone.is_empty());
        assert!(service.received().is_empty());
    }
}
