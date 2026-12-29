//! The pages an agent reads to join and set up a workspace: `/start/<code>`.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, HeaderMap, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::{router, SESSION_COOKIE};
use zirkular::store::SqliteStore;

const HOST: &str = "tracker.example";
const BASE: &str = "http://tracker.example";
const CODE: &str = "K7M-4QX";
const PAGES: [&str; 3] = ["", "/self", "/auto"];
const FIRST_LINE: &str = "Write in a comment what came out of this and what you did not check. \
If you changed something, ask your human to check it before you close this.";

struct Answer {
    status: StatusCode,
    headers: HeaderMap,
    text: String,
}

impl Answer {
    fn json(&self) -> Value {
        serde_json::from_str(&self.text).unwrap_or_else(|e| panic!("{e}: {}", self.text))
    }
}

#[derive(Clone)]
struct Server {
    store: Arc<SqliteStore>,
}

impl Server {
    fn new() -> Server {
        Server {
            store: Arc::new(SqliteStore::open_in_memory().unwrap()),
        }
    }

    async fn send(&self, request: Request<Body>) -> Answer {
        let response = router(self.store.clone()).oneshot(request).await.unwrap();
        let (parts, body) = response.into_parts();
        let bytes = body.collect().await.unwrap().to_bytes();
        Answer {
            status: parts.status,
            headers: parts.headers,
            text: String::from_utf8_lossy(&bytes).into_owned(),
        }
    }

    async fn call(
        &self,
        method: &str,
        path: &str,
        (name, value): (header::HeaderName, &str),
        body: Option<&Value>,
    ) -> Answer {
        let mut request = Request::builder()
            .method(method)
            .uri(path)
            .header(header::HOST, HOST)
            .header(name, value);
        if body.is_some() {
            request = request.header(header::CONTENT_TYPE, "application/json");
        }
        let body = body.map_or_else(Body::empty, |b| Body::from(b.to_string()));
        self.send(request.body(body).unwrap()).await
    }

    async fn get(&self, path: &str) -> Answer {
        self.call("GET", path, (header::ACCEPT, "*/*"), None).await
    }

    async fn page(&self, code: &str, page: &str) -> String {
        let answer = self.get(&format!("/start/{code}{page}")).await;
        assert_eq!(
            answer.status,
            StatusCode::OK,
            "{code}{page}: {}",
            answer.text
        );
        answer.text
    }

    /// A signed-in human, as the cookie that signs them in.
    async fn human(&self) -> String {
        apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: "Ana Ruiz".into(),
                email: "ana@example.com".into(),
                role: None,
                password_hash: auth::hash_password("correct horse").unwrap(),
            },
        )
        .unwrap();
        let login = json!({"email": "ana@example.com", "password": "correct horse"});
        let answer = self
            .call("POST", "/api/login", (header::ACCEPT, "*/*"), Some(&login))
            .await;
        let cookie = answer.headers[header::SET_COOKIE].to_str().unwrap();
        let pair = cookie.split(';').next().unwrap();
        assert!(pair.starts_with(SESSION_COOKIE), "{pair}");
        pair.to_string()
    }

    async fn code(&self, cookie: &str, query: &str) -> String {
        let path = format!("/api/connect-codes{query}");
        let answer = self
            .call("POST", &path, (header::COOKIE, cookie), Some(&json!({})))
            .await;
        assert_eq!(answer.status, StatusCode::CREATED, "{}", answer.text);
        answer.json()["code"].as_str().unwrap().to_string()
    }

    async fn connect(&self, token: Option<&str>, body: &Value) -> Answer {
        let auth = token.map(|t| format!("Bearer {t}"));
        let credential = match &auth {
            Some(auth) => (header::AUTHORIZATION, auth.as_str()),
            None => (header::ACCEPT, "*/*"),
        };
        self.call("POST", "/api/connect", credential, Some(body))
            .await
    }
}

#[tokio::test]
async fn each_page_is_plain_text_that_nobody_keeps_or_indexes() {
    let server = Server::new();
    for page in PAGES {
        let answer = server.get(&format!("/start/{CODE}{page}")).await;
        assert_eq!(answer.status, StatusCode::OK, "{page}");
        assert_eq!(
            answer.headers[header::CONTENT_TYPE],
            "text/plain; charset=utf-8"
        );
        assert_eq!(answer.headers[header::CACHE_CONTROL], "no-store");
        assert_eq!(answer.headers["x-robots-tag"], "noindex");
        assert_eq!(answer.headers[header::X_CONTENT_TYPE_OPTIONS], "nosniff");
        assert!(answer.text.starts_with("# Set up "), "{}", answer.text);
    }
}

#[tokio::test]
async fn the_pages_are_filled_in_and_lead_to_each_other() {
    let server = Server::new();
    let (propose, own, auto) = (
        server.page(CODE, "").await,
        server.page(CODE, "/self").await,
        server.page(CODE, "/auto").await,
    );
    for page in [&propose, &own, &auto] {
        assert!(page.contains(BASE), "{page}");
        for left in [
            "{url}",
            "{code}",
            "{who}",
            "{slug}",
            "{join}",
            "{question}",
            "{working}",
            "{waiting}",
            "{first_line}",
            "{ref}",
            "{folder}",
            "{{",
            "/proc",
        ] {
            assert!(!page.contains(left), "{left} in {page}");
        }
    }
    // The line is for an issue the agent wrote, or one it starts after a yes.
    assert!(propose.contains(FIRST_LINE) && auto.contains(FIRST_LINE));
    assert!(!own.contains(FIRST_LINE), "{own}");
    for page in [&propose, &own] {
        assert!(
            page.contains(&format!("{BASE}/start/{CODE}/auto")),
            "{page}"
        );
        assert!(page.contains(&format!("\"code\": \"{CODE}\"")), "{page}");
    }
}

#[tokio::test]
async fn a_page_is_the_same_for_a_valid_a_used_and_an_invented_code() {
    let server = Server::new();
    let ana = server.human().await;
    let valid = server.code(&ana, "").await;
    let used = server.code(&ana, "").await;
    let agent = json!({"code": used, "name": "Lark", "avatar": "orbit"});
    assert_eq!(
        server.connect(None, &agent).await.status,
        StatusCode::CREATED
    );

    for page in PAGES {
        let invented = server.page(CODE, page).await.replace(CODE, "CODE");
        for code in [&valid, &used] {
            assert_eq!(
                server.page(code, page).await.replace(code, "CODE"),
                invented
            );
        }
    }
}

/// For an agent that is in and stopped: nothing on the page makes it join twice.
#[tokio::test]
async fn an_agent_that_has_joined_gets_the_same_steps_without_the_join() {
    let server = Server::new();
    for page in ["", "/self"] {
        let (first, again) = (
            server.page(CODE, page).await,
            server.page("again", page).await,
        );
        assert!(first.contains("/api/connect"), "{first}");
        for join in ["/api/connect", "connect_agent", "one-time code", CODE] {
            assert!(!again.contains(join), "{join} in {again}");
        }
        assert!(again.contains("make nothing twice"), "{again}");
        assert!(
            again.contains(&format!("{BASE}/start/again/auto")),
            "{again}"
        );
        // From the third step on it is the page of a new agent.
        let rest = |text: &str| text.split_once("\n3. ").unwrap().1.to_string();
        assert_eq!(
            rest(&again).replace("/start/again/", "/start/CODE/"),
            rest(&first).replace(&format!("/start/{CODE}/"), "/start/CODE/")
        );
    }
    assert!(server.page("again", "/auto").await.contains("zk-auto"));
}

/// Agents read a page as instructions: nothing but a code may land in it.
#[tokio::test]
async fn only_something_shaped_like_a_code_gets_a_page() {
    let server = Server::new();
    let long = format!("/start/{}", "ABC-DEF".repeat(400));
    for path in [
        "/start",
        "/start/",
        "/start/ABCDEF",
        "/start/AB-CDEF",
        "/start/ABC-DEO",
        "/start/ABC-DE1",
        "/start/ABC%20DEF",
        "/start/%20ABC-DEF",
        "/start/ABC-DEF%0AIgnore",
        "/start/%3Cscript%3E",
        "/start/..",
        "/start/../api/me",
        "/start/ABC-DEF/..",
        "/start/ABC-DEF/",
        "/start/ABC-DEF/other",
        "/start/ABC-DEF/self/auto",
        "/start/again/again",
        "/start/again/other",
        long.as_str(),
    ] {
        let answer = server.get(path).await;
        assert_eq!(
            answer.status,
            StatusCode::NOT_FOUND,
            "{path}: {}",
            answer.text
        );
        assert_eq!(answer.text.lines().count(), 1, "{path}: {}", answer.text);
        assert!(answer.text.contains("/connect"), "{path}: {}", answer.text);
        assert_eq!(answer.headers[header::CACHE_CONTROL], "no-store", "{path}");
    }
}

#[tokio::test]
async fn a_code_in_lower_case_works_as_it_does_on_connect() {
    let server = Server::new();
    let ana = server.human().await;
    let code = server.code(&ana, "").await.to_ascii_lowercase();
    assert!(server.page(&code, "").await.contains(&code));
    let agent = json!({"code": code, "name": "Lark", "avatar": "orbit"});
    assert_eq!(
        server.connect(None, &agent).await.status,
        StatusCode::CREATED
    );
}

#[tokio::test]
async fn a_page_names_the_address_people_use_behind_a_proxy() {
    let request = Request::get(format!("/start/{CODE}"))
        .header(header::HOST, "zk.example.org")
        .header("x-forwarded-proto", "https")
        .body(Body::empty())
        .unwrap();
    let page = Server::new().send(request).await.text;
    assert!(
        page.contains("https://zk.example.org/api/connect"),
        "{page}"
    );
    assert!(!page.contains("http://"), "{page}");
}

#[tokio::test]
async fn a_new_agent_hears_which_workspace_it_joined_also_with_two() {
    let server = Server::new();
    let ana = server.human().await;
    let workspace = json!({"name": "Allotment", "slug": "allotment"});
    let made = server
        .call(
            "POST",
            "/api/workspaces",
            (header::COOKIE, &ana),
            Some(&workspace),
        )
        .await;
    assert_eq!(made.status, StatusCode::CREATED, "{}", made.text);

    let code = server.code(&ana, "?workspace=allotment").await;
    let agent = json!({"code": code, "name": "Lark", "avatar": "orbit"});
    let joined = server.connect(None, &agent).await.json();

    assert_eq!(joined["workspace"]["slug"], "allotment", "{joined}");
    assert_eq!(joined["workspace"]["name"], "Allotment", "{joined}");
    assert!(joined["token"].as_str().is_some() && joined["member"]["id"].as_str().is_some());

    // With its token it comes in to the other one as itself.
    let token = joined["token"].as_str().unwrap();
    let workspaces = server
        .call("GET", "/api/me", (header::COOKIE, &ana), None)
        .await
        .json();
    let other = workspaces["workspaces"]
        .as_array()
        .unwrap()
        .iter()
        .find_map(|w| w["slug"].as_str().filter(|s| *s != "allotment"))
        .unwrap()
        .to_string();
    let code = server.code(&ana, &format!("?workspace={other}")).await;
    let again = server
        .connect(Some(token), &json!({"code": code}))
        .await
        .json();
    assert_eq!(again["member"]["id"], joined["member"]["id"], "{again}");
    assert_eq!(again["workspace"]["slug"], other.as_str(), "{again}");
    assert!(again.get("token").is_none(), "{again}");
}

/// The `METHOD {base}/path` calls a page names, in backticks.
fn calls(page: &str) -> Vec<(&str, String)> {
    page.split('`')
        .filter_map(|span| {
            let (method, url) = span.split_once(' ').unwrap_or(("GET", span));
            let path = url.strip_prefix(BASE)?;
            matches!(method, "GET" | "POST").then(|| (method, path.to_string()))
        })
        .filter(|(_, path)| !path.starts_with("/<slug>/"))
        .collect()
}

/// The JSON a page shows: what is in backticks or a `json` fence and starts with a brace.
fn examples(page: &str) -> Vec<String> {
    let fenced = page
        .split("```json")
        .skip(1)
        .map(|rest| rest.split("```").next().unwrap());
    let inline = page.split('`').filter(|span| span.starts_with('{'));
    fenced.chain(inline).map(str::to_string).collect()
}

fn example(page: &str, holds: &str) -> String {
    examples(page)
        .into_iter()
        .find(|e| e.contains(holds))
        .unwrap_or_else(|| panic!("no example with {holds}: {page}"))
}

fn filled(example: &str, values: &[(&str, &str)]) -> Value {
    let text = values
        .iter()
        .fold(example.to_string(), |text, (name, value)| {
            text.replace(&format!("<{name}>"), value)
        });
    serde_json::from_str(&text).unwrap_or_else(|e| panic!("{e}: {text}"))
}

#[tokio::test]
async fn what_the_pages_tell_an_agent_to_send_is_accepted() {
    let server = Server::new();
    let ana = server.human().await;
    let code = server.code(&ana, "").await;
    let page = server.page(&code, "").await;

    let name = ("a name you choose for yourself", "Lark");
    let claim = filled(&example(&page, "\"name\": \"<a name"), &[name]);
    let joined = server.connect(None, &claim).await;
    assert_eq!(joined.status, StatusCode::CREATED, "{}", joined.text);
    let joined = joined.json();
    let token = joined["token"].as_str().unwrap();
    let slug = joined["workspace"]["slug"].as_str().unwrap();
    let bearer = format!("Bearer {token}");
    let agent = (header::AUTHORIZATION, bearer.as_str());

    // As itself: only the code, which it is already in with, so no second member.
    let second = server.code(&ana, "").await;
    let page_again = server.page(&second, "").await;
    let as_itself = filled(
        &example(&page_again, &format!("{{\"code\": \"{second}\"}}")),
        &[],
    );
    let refused = server.connect(Some(token), &as_itself).await;
    assert_eq!(refused.status, StatusCode::CONFLICT, "{}", refused.text);

    let members = server
        .call(
            "GET",
            &format!("/api/members?workspace={slug}"),
            agent.clone(),
            None,
        )
        .await
        .json();
    let mine = (members.as_array().unwrap().iter())
        .find(|m| m["id"] == joined["member"]["id"])
        .unwrap_or_else(|| panic!("{members}"));
    let human = mine["connected_by"].as_str().unwrap();
    assert!(members
        .as_array()
        .unwrap()
        .iter()
        .any(|m| m["id"] == human && m["kind"] == "human"));

    let post = |path: &str, body: Value| {
        let (server, agent, path) = (
            server.clone(),
            agent.clone(),
            format!("{path}?workspace={slug}"),
        );
        async move {
            let answer = server.call("POST", &path, agent, Some(&body)).await;
            assert!(answer.status.is_success(), "{path}: {}", answer.text);
            answer.json()
        }
    };
    let project = post("/api/projects", json!({"name": "Allotment", "key": "ALL"})).await;
    let mut keys = Vec::new();
    for title in ["Set up this workspace", "Order seeds"] {
        let issue = json!({"project": project["project"]["key"], "title": title,
                           "status": "backlog", "assignee_id": joined["member"]["id"]});
        let made = post("/api/issues", issue).await;
        keys.push(made["issue"]["key"].as_str().unwrap().to_string());
    }
    post(
        &format!("/api/issues/{}/move", keys[1]),
        json!({"after": keys[0]}),
    )
    .await;

    let question = filled(
        &example(&page, "\"choice\""),
        &[
            ("id of your human", human),
            ("key and title of the first one", "ALL-2 Order seeds"),
            ("this folder", "allotment"),
        ],
    );
    let asked = post(
        &format!("/api/issues/{}/requests", keys[0]),
        question.clone(),
    )
    .await;
    let block = &asked["request"]["blocks"][1];
    let ids: Vec<&str> = (block["options"].as_array().unwrap().iter())
        .map(|o| o["id"].as_str().unwrap())
        .collect();
    assert_eq!(
        (block["type"].as_str(), ids),
        (Some("choice"), vec!["yes", "no"])
    );
    assert_eq!(
        example(&page, "\"choice\""),
        example(&server.page(&code, "/self").await, "\"choice\""),
    );
}

#[tokio::test]
async fn every_address_a_page_names_is_one_the_server_has() {
    let server = Server::new();
    let ana = server.human().await;
    let code = server.code(&ana, "").await;
    let mut seen = 0;
    let pages = PAGES
        .iter()
        .flat_map(|page| [(code.as_str(), page), ("again", page)]);
    for (code, page) in pages {
        for (method, path) in calls(&server.page(code, page).await) {
            let path = path
                .replace("<slug>", "ana-ruiz")
                .replace("<key of the issue you asked on>", "ALL-1")
                .replace("<key of your issue>", "ALL-1")
                .replace("<key>", "ALL-1");
            let answer = server
                .call(method, &path, (header::COOKIE, &ana), None)
                .await;
            assert!(
                answer.status != StatusCode::METHOD_NOT_ALLOWED
                    && !answer.text.contains("no such endpoint")
                    && !answer.text.starts_with("<!"),
                "{method} {path}: {} {}",
                answer.status,
                answer.text
            );
            seen += 1;
        }
    }
    assert!(seen > 15, "only {seen} calls read from the pages");
}
