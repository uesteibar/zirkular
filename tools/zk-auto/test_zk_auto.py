#!/usr/bin/env python3
"""Tests for zk-auto against a fake board (local HTTP server), a fake `hermes`, a fake `t3` and a fake
`systemctl` (executables that record their argv). Nothing here touches a real board, a real
Hermes home or the real systemd user directory: every run gets its own HOME."""

import json
import os
import pathlib
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ZK_AUTO = pathlib.Path(__file__).resolve().with_name("zk-auto")
PROFILE = "agent-a"
TOKEN = "zkt_test_secret_token"
ME = "m_agent"
HUMAN = "u_human"
OTHER = "u_other"
SESSION_PROMPT_WAIT = 15

FAKE_HERMES = r'''#!__PYTHON__
import json, os, re, sqlite3, sys, time

ROOT = os.environ["FAKE_HERMES_ROOT"]
HOME = os.path.join(ROOT, "home")
argv = sys.argv[1:]


def record(**fields):
    with open(os.path.join(ROOT, "argv.log"), "a") as f:
        f.write(json.dumps({"ts": time.time_ns(), **fields}) + "\n")


def projects():
    try:
        return json.load(open(os.path.join(HOME, "projects.json")))
    except OSError:
        return []


def save_projects(items):
    json.dump(items, open(os.path.join(HOME, "projects.json"), "w"))


def db():
    con = sqlite3.connect(os.path.join(HOME, "state.db"), timeout=10)
    con.execute("CREATE TABLE IF NOT EXISTS sessions (id TEXT PRIMARY KEY, title TEXT, started_at REAL, "
                "cwd TEXT, archived INTEGER DEFAULT 0)")
    return con


def option(name):
    return argv[argv.index(name) + 1] if name in argv else None


if argv == ["--version"]:
    print("fake-hermes 1")
    sys.exit(0)
if argv[:2] == ["profile", "show"]:
    if argv[2] != os.environ["FAKE_HERMES_PROFILE"]:
        print("no such profile", file=sys.stderr)
        sys.exit(1)
    print(f"\nProfile: {argv[2]}\nPath:    {HOME}\nGateway: stopped\n")
    sys.exit(0)
if argv[:1] == ["-p"]:
    argv = argv[2:]
record(argv=argv, cwd=os.getcwd())

if argv[:2] == ["project", "list"]:
    items = projects()
    if not items:
        print("No projects yet. Create one with `hermes project create <name>`.")
    for p in items:
        print(f"  {p['slug']:<24} {p['name']}  [{len(p['folders'])} folder(s)]")
elif argv[:2] == ["project", "show"]:
    p = next((p for p in projects() if p["slug"] == argv[2]), None)
    if p is None:
        print("project: no such project", file=sys.stderr)
        sys.exit(1)
    print(f"{p['slug']}  [p_1]\n  name:    {p['name']}")
    if p["folders"]:
        print(f"  primary: {p['folders'][0]}\n  folders:")
        for i, f in enumerate(p["folders"]):
            print(f"   {' *' if i == 0 else '  '} {f}")
elif argv[:2] == ["project", "create"]:
    name, *folders = argv[argv.index("--") + 1:]
    slug = re.sub(r"[^a-z0-9]+", "-", name.strip().lower()).strip("-_") or "project"
    save_projects(projects() + [{"slug": slug, "name": name, "folders": folders}])
    print(f"Created project {slug} (p_2)")
elif argv[:1] == ["chat"]:
    workdir = option("--in")
    os.chdir(workdir)
    title = option("-c")
    record(kind="chat", resume=title is not None, title=title, workdir=workdir,
           prompt=open(option("--query-file")).read(), model=option("-m"), provider=option("--provider"), reasoning=option("--reasoning"),
           source=option("--source"))
    con = db()
    if title is None:
        sid = f"sess-{time.time_ns()}"
        con.execute("INSERT INTO sessions (id, title, started_at, cwd) VALUES (?, NULL, ?, ?)",
                    (sid, int(time.time()), os.getcwd()))
        con.commit()
        print(f"Session: {sid}")
    print('{"type": "result"}')
    sys.exit(int(os.environ.get("FAKE_HERMES_CHAT_EXIT", "0")))
elif argv[:2] == ["sessions", "rename"]:
    con = db()
    con.execute("UPDATE sessions SET title = ? WHERE id = ?", (argv[3], argv[2]))
    con.commit()
elif argv[:2] == ["sessions", "archive"]:
    fmt = "%Y-%m-%dT%H:%M:%S"
    after, before = (time.mktime(time.strptime(option(o), fmt)) for o in ("--after", "--before"))
    cwd = option("--cwd")
    con = db()
    rows = [r for r in con.execute("SELECT id, title, started_at, cwd FROM sessions WHERE archived = 0")
            if option("--title") in (r[1] or "") and after <= r[2] < before
            and (cwd is None or r[3] == cwd or (r[3] or "").startswith(cwd.rstrip("/") + "/"))]
    if "--dry-run" in argv:
        print(f"Would archive {len(rows)} session(s):")
        for sid, title, started, _ in rows:
            print(f"  {sid}  {time.strftime('%Y-%m-%d %H:%M', time.localtime(started))}  {title}")
    else:
        con.executemany("UPDATE sessions SET archived = 1 WHERE id = ?", [(r[0],) for r in rows])
        con.commit()
        print(f"Archived {len(rows)} session(s).")
else:
    print("fake hermes: unknown command", file=sys.stderr)
    sys.exit(2)
'''

FAKE_T3 = r'''#!__PYTHON__
# Flags, output and exit codes follow `t3 thread` of T3 Code 0.1.18; an unknown flag fails as there.
import argparse, json, os, sys, time

ROOT = os.environ["FAKE_HERMES_ROOT"]
STATE = os.path.join(ROOT, "threads.json")


def threads():
    try:
        return json.load(open(STATE))
    except OSError:
        return []


def save(items):
    json.dump(items, open(STATE + ".tmp", "w"))
    os.replace(STATE + ".tmp", STATE)


if sys.argv[1:] == ["--version"]:
    print("t3 v0")
    sys.exit(0)
p = argparse.ArgumentParser(allow_abbrev=False)
sub = p.add_subparsers(dest="group", required=True).add_parser("thread").add_subparsers(dest="cmd", required=True)
cmds = {name: sub.add_parser(name) for name in ("list", "start", "send", "show")}
for c in cmds.values():
    c.add_argument("--json", action="store_true")
cmds["list"].add_argument("--project", default=".")
for flag in ("--title", "--provider", "--model"):
    cmds["start"].add_argument(flag)
cmds["start"].add_argument("--option", action="append", default=[])
cmds["start"].add_argument("project")
for name in ("start", "send"):
    cmds[name].add_argument("--wait", action="store_true")
cmds["send"].add_argument("thread")
for name in ("start", "send"):
    cmds[name].add_argument("message")
cmds["show"].add_argument("--messages", type=int, default=10)
cmds["show"].add_argument("thread")
a = p.parse_args()

if os.environ.get("FAKE_T3_DOWN"):
    sys.exit("No running T3 Code server uses /x. Start T3 Code, then retry.")
project = getattr(a, "project", None)
if project and not os.path.isdir(project):
    sys.exit(f"No T3 Code project matches '{project}'.")
if a.cmd == "list":
    print(json.dumps([t for t in threads() if t["projectId"] == project]))
elif a.cmd == "show":
    t = next((t for t in threads() if t["threadId"] == a.thread), None)
    if t is None:
        sys.exit(f"Thread {a.thread} is no longer available.")
    print(json.dumps({"thread": t, "messages": [], "error": None}))
else:
    if a.cmd == "start" and bool(a.provider) != bool(a.model):
        sys.exit("--provider and --model go together.")
    if a.cmd == "start" and a.option and not a.model:
        sys.exit("--option needs --provider and --model.")
    prompt = sys.stdin.read() if a.message == "-" else a.message
    with open(os.path.join(ROOT, "argv.log"), "a") as f:
        f.write(json.dumps({"kind": "chat", "ts": time.time_ns(), "cwd": os.getcwd(), **vars(a), "prompt": prompt}) + "\n")
    items = threads()
    status = os.environ.get("FAKE_T3_STATUS", "completed")
    if a.cmd == "start":
        sid = f"mcp:{time.time_ns()}"
        items.append({"threadId": sid, "projectId": a.project, "title": a.title, "status": status,
                      "link": f"https://app.t3.codes/threads/env/{sid}", "waitingForInput": False,
                      "pendingBackgroundTasks": [], "createdAt": f"2026-12-20T14:00:{len(items):02}.000Z"})
        save(items)
        print(f"Thread {sid}", file=sys.stderr, flush=True)
    print("Done.\nThread of thought")
    sys.exit(int(os.environ.get("FAKE_T3_EXIT", "0")))
'''

FAKE_SYSTEMCTL = r'''#!__PYTHON__
import json, os, sys, time

home = os.environ["HOME"]
argv = sys.argv[1:]
with open(os.path.join(os.environ["FAKE_HERMES_ROOT"], "systemctl.log"), "a") as f:
    f.write(json.dumps(argv) + "\n")
wants = os.path.join(home, ".config/systemd/user/default.target.wants")
if argv[:2] == ["--user", "enable"]:
    os.makedirs(wants, exist_ok=True)
    open(os.path.join(wants, argv[-1]), "w").close()
elif argv[:2] == ["--user", "disable"]:
    path = os.path.join(wants, argv[-1])
    if os.path.exists(path):
        os.remove(path)
'''


class FakeBoard:
    """The few Zirkular endpoints zk-auto uses, with a request log."""

    def __init__(self):
        self.lock = threading.RLock()
        self.projects = [{"key": "ZIR", "name": "Zirkular"}, {"key": "BLD", "name": "Building Admin"}]
        self.issues = {}
        self.events = []
        self.requests = []
        self.claim_conflicts = set()
        self.token = TOKEN
        board = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def reply(self, status, body):
                raw = json.dumps(body).encode()
                self.send_response(status)
                self.send_header("content-type", "application/json")
                self.send_header("content-length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def handle_any(self, method):
                url = urllib.parse.urlparse(self.path)
                q = dict(urllib.parse.parse_qsl(url.query))
                length = int(self.headers.get("content-length") or 0)
                body = json.loads(self.rfile.read(length)) if length else None
                with board.lock:
                    board.requests.append({"ts": time.time_ns(), "method": method, "path": url.path, "body": body})
                    if self.headers.get("authorization") != "Bearer " + board.token:
                        return self.reply(401, {"error": "unauthorized"})
                    status, out = board.route(method, url.path, q, body)
                self.reply(status, out)

            def do_GET(self):
                self.handle_any("GET")

            def do_POST(self):
                self.handle_any("POST")

            def do_DELETE(self):
                self.handle_any("DELETE")

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def stop(self):
        self.server.shutdown()
        self.server.server_close()

    def add_issue(self, key, status="todo", claim=None, rank=None, title=None, **more):
        number = int(key.rsplit("-", 1)[1])
        self.issues[key] = {"key": key, "number": number, "title": title or f"Issue {key}", "status": status,
                            "rank": rank or f"a{number:03}", "paused_at": None, "claim": claim, **more}

    def add_event(self, key, kind, actor=HUMAN, **payload):
        self.events.append({"seq": len(self.events) + 1, "issue_key": key, "kind": kind, "actor": actor,
                            "payload": payload})

    def calls(self, method, suffix):
        return [r for r in self.requests if r["method"] == method and r["path"].endswith(suffix)]

    def route(self, method, path, q, body):
        if path == "/api/me":
            return 200, {"id": ME, "name": "Agent"}
        if path == "/api/projects":
            return 200, self.projects
        if path == "/api/members":
            return 200, [{"id": HUMAN, "name": "Alex", "short": "Alex"}, {"id": OTHER, "name": "Sam", "short": "Sam"}]
        if path == "/api/issues" and method == "GET":
            found = [i for i in self.issues.values()
                     if (q.get("status") in (None, i["status"]))
                     and (q.get("project") in (None, i["key"].rsplit("-", 1)[0]))
                     and (q.get("claimed") is None or (q["claimed"] == "true") == bool(i["claim"]))]
            return 200, found
        if path == "/api/me/events":
            after = int(q.get("after", 0))
            page = [e for e in self.events if e["seq"] > after]
            return 200, {"events": page, "next": max([after] + [e["seq"] for e in page])}
        key = path.split("/")[3] if path.startswith("/api/issues/") else None
        if key in self.issues:
            issue = self.issues[key]
            if path.endswith("/claim") and method == "POST":
                held = issue["claim"]
                if key in self.claim_conflicts or (held and held["session"] != body["session"]):
                    return 409, {"error": "claimed"}
                # Like the server: a renewal without a url keeps the held one.
                url = body.get("url") or (held or {}).get("url")
                issue["claim"] = {"member": ME, "session": body["session"], "label": body["label"], "url": url,
                                  "stale": False}
                return 200, {"issue": issue}
            if path.endswith("/claim") and method == "DELETE":
                issue["claim"] = None
                return 200, {"issue": issue}
            if path.endswith("/comments") and method == "POST":
                return 201, {"ok": True}
            if method == "GET" and path == f"/api/issues/{key}":
                return 200, {"issue": issue}
        return 404, {"error": "not found"}


def wait_for(condition, timeout=SESSION_PROMPT_WAIT):
    end = time.time() + timeout
    while time.time() < end:
        if condition():
            return True
        time.sleep(0.05)
    return False


class ZkAutoCase(unittest.TestCase):
    def setUp(self):
        self.board = FakeBoard()
        self.root = pathlib.Path(tempfile.mkdtemp(prefix="zk-auto-test-"))
        self.bin = self.root / "bin"
        self.home = self.root / "home"
        self.fake_user_home = self.root / "user-home"
        self.folder = self.root / "zirkular-folder"
        for d in (self.bin, self.home, self.fake_user_home, self.folder):
            d.mkdir()
        for name, source in (("hermes", FAKE_HERMES), ("systemctl", FAKE_SYSTEMCTL)):
            (self.bin / name).write_text(source.replace("__PYTHON__", sys.executable))
            (self.bin / name).chmod(0o755)
        self.state_dir = self.home / "cache" / "zk-auto"
        self.sleepers = []
        self.env = {k: v for k, v in os.environ.items()
                    if not k.startswith(("ZIRKULAR", "HERMES", "XDG_", "ZK_AUTO", "T3")) and k != "PATH"}
        self.env.update({"HOME": str(self.fake_user_home), "PATH": str(self.bin), "FAKE_HERMES_ROOT": str(self.root),
                         "FAKE_HERMES_PROFILE": PROFILE, "ZIRKULAR_URL": self.board.url, "ZIRKULAR_TOKEN": TOKEN})

    def tearDown(self):
        for p in self.sleepers:
            p.kill()
            p.wait()
        self.board.stop()
        shutil.rmtree(self.root, ignore_errors=True)

    # -- helpers --
    def zk(self, *args, env=None):
        return subprocess.run([sys.executable, str(ZK_AUTO), *args], capture_output=True, text=True,
                              env={**self.env, **(env or {})}, timeout=60)

    def once(self, *extra, env=None):
        run = self.zk("once", "--profile", PROFILE, *extra, env=env)
        self.assertEqual(run.returncode, 0, run.stderr + run.stdout)
        return run

    def hermes_calls(self):
        path = self.root / "argv.log"
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

    def chats(self):
        return [c for c in self.hermes_calls() if c.get("kind") == "chat"]

    def wait_chats(self, n):
        self.assertTrue(wait_for(lambda: len(self.chats()) >= n), f"expected {n} chat(s), got {self.chats()}")
        time.sleep(0.2)
        return self.chats()

    def add_project(self, slug, name, folders=()):
        path = self.home / "projects.json"
        items = json.loads(path.read_text()) if path.exists() else []
        path.write_text(json.dumps(items + [{"slug": slug, "name": name, "folders": [str(f) for f in folders]}]))

    def projects(self):
        return json.loads((self.home / "projects.json").read_text())

    def seed_session(self, sid, title, cwd=None, started=None, archived=0):
        con = sqlite3.connect(self.home / "state.db")
        con.execute("CREATE TABLE IF NOT EXISTS sessions (id TEXT PRIMARY KEY, title TEXT, started_at REAL, "
                    "cwd TEXT, archived INTEGER DEFAULT 0)")
        con.execute("INSERT INTO sessions VALUES (?, ?, ?, ?, ?)",
                    (sid, title, started or int(time.time()) - 3600, str(cwd or self.folder), archived))
        con.commit()
        con.close()

    def archived(self, sid):
        con = sqlite3.connect(self.home / "state.db")
        try:
            return bool(con.execute("SELECT archived FROM sessions WHERE id = ?", (sid,)).fetchone()[0])
        finally:
            con.close()

    def first_claims(self):
        """The claims that start a run; the renewal that carries the session link has a url."""
        return [c for c in self.board.calls("POST", "/claim") if "url" not in c["body"]]

    def dropin(self, profile, name="router.conf"):
        return self.fake_user_home / ".config" / "systemd" / "user" / f"zk-auto@{profile}.service.d" / name

    def claim(self, key, label="zk-auto", prefix=""):
        return {"member": ME, "session": f"hermes:{prefix}{key}", "label": label, "stale": False}

    def live_run(self, key):
        """A process that looks like zk-auto's detached `_run` for ``key``: a turn is live."""
        p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)", "zk-auto", "--state-dir",
                              str(self.state_dir), "_run", key])
        self.sleepers.append(p)
        return p


class StartTests(ZkAutoCase):
    def test_claims_before_starting_and_skips_an_issue_someone_else_claimed_first(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        self.board.claim_conflicts.add("ZIR-1")
        self.once()
        chats = self.wait_chats(1)
        self.assertEqual([c["title"] for c in chats], [None])
        claims = self.first_claims()
        self.assertEqual([c["path"] for c in claims], ["/api/issues/ZIR-1/claim", "/api/issues/ZIR-2/claim"])
        self.assertEqual(claims[1]["body"]["session"], "hermes:ZIR-2")
        self.assertEqual(claims[1]["body"]["label"], "zk-auto")
        self.assertLess(claims[1]["ts"], chats[0]["ts"])
        self.assertIn("ZIR-2", chats[0]["prompt"])
        self.assertEqual(len(chats), 1)  # ZIR-1 never started

    def test_issues_of_two_projects_go_to_two_hermes_projects(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.board.add_issue("BLD-1")
        self.once()
        by_prompt = {("ZIR-1" if "ZIR-1" in c["prompt"] else "BLD-1"): c for c in self.wait_chats(2)}
        self.assertEqual(by_prompt["ZIR-1"]["workdir"], str(self.folder))
        self.assertEqual(by_prompt["BLD-1"]["workdir"], str(self.home / "zk-projects" / "building-admin"))
        self.assertIn("Project: Building Admin", by_prompt["BLD-1"]["prompt"])
        self.assertIn("Project: Zirkular", by_prompt["ZIR-1"]["prompt"])

    def test_a_missing_hermes_project_is_created_with_its_own_folder_and_the_session_runs_there(self):
        self.board.add_issue("BLD-1")
        self.once()
        chat = self.wait_chats(1)[0]
        folder = self.home / "zk-projects" / "building-admin"
        self.assertTrue(folder.is_dir())
        self.assertEqual(self.projects(), [{"slug": "building-admin", "name": "Building Admin",
                                            "folders": [str(folder)]}])
        creates = [c for c in self.hermes_calls() if c.get("argv", [])[:2] == ["project", "create"]]
        self.assertEqual([c["argv"] for c in creates], [["project", "create", "--", "Building Admin", str(folder)]])
        self.assertLess(creates[0]["ts"], chat["ts"])
        self.assertEqual(chat["workdir"], str(folder))
        self.assertFalse(chat["resume"])

    def test_the_next_issue_of_that_project_reuses_the_created_project(self):
        self.board.add_issue("BLD-1")
        self.board.add_issue("BLD-2")
        self.once()
        chats = self.wait_chats(2)
        self.assertEqual({c["workdir"] for c in chats}, {str(self.home / "zk-projects" / "building-admin")})
        self.assertEqual(len(self.projects()), 1)

    def test_an_existing_project_without_a_folder_runs_in_the_profile_home_and_says_it_shows_under_home(self):
        self.add_project("building-admin", "Building Admin")
        self.board.add_issue("BLD-1")
        self.once()
        self.assertEqual(self.wait_chats(1)[0]["workdir"], str(self.home))
        self.assertFalse((self.home / "zk-projects").exists())
        log = self.state_dir / "BLD-1" / "zk-auto.log"
        self.assertTrue(wait_for(lambda: log.exists() and "will show under Home" in log.read_text()))

    def test_hermes_project_is_matched_by_name_ignoring_case_and_punctuation(self):
        self.add_project("building-admin", "BUILDING admin", [self.folder])
        self.board.add_issue("BLD-1")
        self.once()
        self.assertEqual(self.wait_chats(1)[0]["workdir"], str(self.folder))
        self.assertEqual(len(self.projects()), 1)

    def test_a_new_session_is_titled_with_the_issue_key(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.once()
        self.wait_chats(1)
        con = sqlite3.connect(self.home / "state.db")
        self.assertTrue(wait_for(lambda: con.execute("SELECT title FROM sessions").fetchall() == [("ZIR-1",)]))
        con.close()
        self.assertEqual(self.chats()[0]["source"], "cli")

    def test_a_new_session_renews_the_claim_with_its_link_once_the_id_is_known(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.once()
        self.wait_chats(1)
        self.assertTrue(wait_for(lambda: len(self.board.calls("POST", "/claim")) == 2))
        first, renewal = self.board.calls("POST", "/claim")
        self.assertNotIn("url", first["body"])  # no session yet
        sid = self.board.issues["ZIR-1"]["claim"]["url"].split("/open/")[1].split("?")[0]
        self.assertTrue(sid.startswith("sess-"))
        self.assertEqual(renewal["body"], {"session": "hermes:ZIR-1", "label": "zk-auto", "ttl_secs": 24 * 3600,
                                           "url": f"hermes://open/{sid}?profile={PROFILE}"})

    def test_a_resume_renews_the_claim_with_the_link_of_the_session_it_resumes(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("sess-2", "ZIR-2", cwd=self.folder)
        self.board.add_issue("ZIR-2", status="in_progress", claim=self.claim("ZIR-2"))
        self.once()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-2", "comment.created", body="More")
        self.once()
        self.assertTrue(self.wait_chats(1)[0]["resume"])
        self.assertEqual([c["body"]["url"] for c in self.board.calls("POST", "/claim")],
                         [f"hermes://open/sess-2?profile={PROFILE}"])

    def test_the_slot_limit_holds_back_the_second_issue(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        self.once("--max-running", "1")
        self.wait_chats(1)
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-1/claim"])

    def test_a_session_with_a_live_notifying_background_process_holds_a_slot(self):
        self.board.add_issue("ZIR-1", status="in_progress", claim=self.claim("ZIR-1"))
        self.board.add_issue("ZIR-2")
        self.seed_session("sess-1", "ZIR-1")
        (self.home / "processes.json").write_text(json.dumps([
            {"pid": os.getpid(), "notify_on_complete": True, "parent_session_id": "sess-1"}]))
        self.once("--max-running", "1")
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        (self.home / "processes.json").write_text("[]")
        self.once("--max-running", "1")
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-2/claim"])

    def test_an_issue_in_waiting_is_never_started(self):
        self.board.add_issue("ZIR-1", status="waiting")
        self.board.add_issue("ZIR-2")
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.once()
        self.wait_chats(1)
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-2/claim"])

    def test_project_filter_limits_the_issues_it_picks(self):
        self.board.add_issue("ZIR-1")
        self.board.add_issue("BLD-1")
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.once("--project", "ZIR")
        self.wait_chats(1)
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-1/claim"])

    def test_the_title_prefix_keeps_a_test_run_off_real_sessions(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("sess-real", "ZIR-1")
        self.board.add_issue("ZIR-1")
        self.once("--title-prefix", "t-")
        chat = self.wait_chats(1)[0]
        self.assertFalse(chat["resume"])
        self.assertEqual(self.board.calls("POST", "/claim")[0]["body"]["session"], "hermes:t-ZIR-1")

    def test_a_failing_session_releases_the_claim_with_a_comment(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "3"})
        self.assertTrue(wait_for(lambda: self.board.calls("DELETE", "/claim")
                                  and self.board.calls("POST", "/comments")))
        self.assertIsNone(self.board.issues["ZIR-1"]["claim"])
        comment = self.board.calls("POST", "/comments")[0]
        self.assertEqual(comment["path"], "/api/issues/ZIR-1/comments")
        self.assertIn("exit 3", comment["body"]["body"])

    def test_token_and_board_come_from_the_profile_env_file_when_the_process_has_none(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        (self.home / ".env").write_text(f'ZIRKULAR_URL={self.board.url}\nexport ZIRKULAR_TOKEN="{TOKEN}"\n')
        for var in ("ZIRKULAR_URL", "ZIRKULAR_TOKEN"):
            del self.env[var]
        self.once()
        self.wait_chats(1)

    def test_token_var_points_a_run_at_another_token(self):
        self.board.add_issue("ZIR-1")
        self.add_project("zirkular", "Zirkular", [self.folder])
        del self.env["ZIRKULAR_TOKEN"]
        self.once("--token-var", "OTHER_BOARD_TOKEN", env={"OTHER_BOARD_TOKEN": TOKEN})
        self.wait_chats(1)

    def test_a_missing_token_is_a_local_error(self):
        del self.env["ZIRKULAR_TOKEN"]
        run = self.zk("once", "--profile", PROFILE)
        self.assertEqual(run.returncode, 1)
        self.assertIn("ZIRKULAR_TOKEN", run.stderr)

    def test_a_rejected_token_exits_3_and_never_prints_the_token(self):
        run = self.zk("once", "--profile", PROFILE, env={"ZIRKULAR_TOKEN": "zkt_wrong"})
        self.assertEqual(run.returncode, 3)
        self.assertNotIn("zkt_wrong", run.stderr + run.stdout)

    def test_status_changes_nothing_and_says_where_each_issue_would_go(self):
        self.board.add_issue("BLD-1")
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("would start", run.stdout)
        self.assertIn(f"new Hermes project 'Building Admin', folder {self.home / 'zk-projects' / 'building-admin'}",
                      run.stdout)
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertFalse((self.home / "projects.json").exists())
        self.assertFalse((self.home / "zk-projects").exists())


class RouterTests(ZkAutoCase):
    """`--router`: the model, provider and effort of a new session come from a command."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.stdin_file = self.root / "router-stdin.json"

    def router(self, body, name="router"):
        """An executable router: it saves its stdin, then runs ``body`` (Python)."""
        path = self.root / name
        path.write_text(f"#!{sys.executable}\nimport sys\n"
                        f"data = sys.stdin.read()\nopen({str(self.stdin_file)!r}, 'w').write(data)\n{body}\n")
        path.chmod(0o755)
        return str(path)

    MAP = ("import json\nissue = json.loads(data)\n"
           "print(json.dumps({'deep': {'model': 'big', 'provider': 'acme', 'reasoning': 'high'},\n"
           "                  'trivial': {'model': 'small', 'reasoning': 'low'}}.get(issue['complexity'], {})))")

    def start(self, key="ZIR-1", **issue):
        self.board.add_issue(key, **issue)
        self.once("--router", self.router(self.MAP))
        return self.wait_chats(1)[0]

    def log_text(self, key="ZIR-1"):
        return (self.state_dir / key / "zk-auto.log").read_text()

    def test_a_mapped_route_becomes_model_provider_and_reasoning_flags(self):
        chat = self.start(complexity="deep")
        self.assertEqual((chat["model"], chat["provider"], chat["reasoning"]), ("big", "acme", "high"))
        self.assertIn("ZIR-1: complexity=deep → big (provider acme) high", self.log_text())

    def test_the_router_defaults_to_the_environment_variable(self):
        self.board.add_issue("ZIR-1", complexity="deep")
        self.once(env={"ZK_AUTO_ROUTER": self.router(self.MAP)})
        self.assertEqual(self.wait_chats(1)[0]["model"], "big")

    def test_the_router_gets_the_issue_as_json(self):
        self.start(title="Fix it", description="Typo", labels=["bug"], complexity="trivial")
        self.assertEqual(json.loads(self.stdin_file.read_text()), {
            "key": "ZIR-1", "title": "Fix it", "description": "Typo", "project_key": "ZIR",
            "project_name": "Zirkular", "labels": ["bug"], "status": "todo", "complexity": "trivial"})

    def test_an_unset_complexity_reaches_the_router_as_null_and_the_default_stays(self):
        chat = self.start()
        self.assertIsNone(json.loads(self.stdin_file.read_text())["complexity"])
        self.assertEqual((chat["model"], chat["provider"], chat["reasoning"]), (None, None, None))
        self.assertIn("ZIR-1: complexity=null → profile default", self.log_text())

    def test_a_key_the_router_leaves_out_falls_back_to_model(self):
        self.board.add_issue("ZIR-1", complexity="trivial")
        self.once("--router", self.router(self.MAP), "--model", "house-model")
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["model"], chat["reasoning"]), ("small", "low"))
        self.board.add_issue("ZIR-2")
        self.once("--router", self.router(self.MAP), "--model", "house-model")
        chat = self.wait_chats(2)[1]
        self.assertEqual((chat["model"], chat["reasoning"]), ("house-model", None))

    def assert_default_with_log(self, router, expect):
        self.board.add_issue("ZIR-1", complexity="deep")
        self.once("--router", router, "--model", "house-model")
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["model"], chat["provider"], chat["reasoning"]), ("house-model", None, None))
        text = self.log_text()
        self.assertIn("→ profile default", text)
        self.assertIn(expect, text)
        self.assertTrue(self.board.calls("POST", "/claim"))
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])

    def test_a_router_that_exits_non_zero_is_logged_and_the_session_starts_with_the_defaults(self):
        self.assert_default_with_log(self.router("sys.stderr.write('quota file missing\\n')\nsys.exit(3)"),
                                     "router exited 3: quota file missing")

    def test_a_router_that_prints_no_json_is_logged_and_the_session_starts_with_the_defaults(self):
        self.assert_default_with_log(self.router("print('deep please')"), "router printed no JSON")

    def test_a_router_that_gives_an_unknown_reasoning_is_logged_and_ignored(self):
        self.assert_default_with_log(self.router("print('{\"model\": \"big\", \"reasoning\": \"turbo\"}')"),
                                     "reasoning 'turbo'")

    def test_a_router_that_is_not_there_is_logged_and_the_session_starts_with_the_defaults(self):
        self.assert_default_with_log(str(self.root / "nowhere"), "router could not start")

    def test_a_router_that_hangs_is_killed_at_the_timeout_and_the_defaults_stay(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"router": self.router("import time\ntime.sleep(60)")})()
        saved, zk.ROUTER_TIMEOUT = zk.ROUTER_TIMEOUT, 0.5
        try:
            started = time.time()
            route, why = zk.route_issue(args, {"key": "ZIR-1", "title": "T", "status": "todo"}, "Zirkular")
        finally:
            zk.ROUTER_TIMEOUT = saved
        self.assertEqual(route, {})
        self.assertIn("timed out", why)
        self.assertLess(time.time() - started, 5)

    def test_a_resume_never_runs_the_router_and_never_passes_the_flags(self):
        self.seed_session("sess-1", "ZIR-1")
        self.board.add_issue("ZIR-1", claim=self.claim("ZIR-1"), complexity="deep")
        self.board.add_event("ZIR-1", "comment.created", body="hi")
        self.once("--router", self.router(self.MAP), "--model", "house-model")  # first pass: records the feed end
        self.board.add_event("ZIR-1", "comment.created", body="please continue")
        self.once("--router", self.router(self.MAP), "--model", "house-model")
        chat = self.wait_chats(1)[0]
        self.assertTrue(chat["resume"])
        self.assertEqual((chat["model"], chat["provider"], chat["reasoning"]), (None, None, None))
        self.assertFalse(self.stdin_file.exists())
        self.assertNotIn("complexity=", self.log_text())

    def test_the_start_prompt_does_not_carry_the_complexity(self):
        chat = self.start(complexity="deep")
        self.assertNotIn("deep", chat["prompt"])
        self.assertNotIn("complexity", chat["prompt"])

    def test_the_start_prompt_teaches_rich_blocks_and_the_rest_fallback(self):
        prompt = self.start()["prompt"]
        self.assertIn("`variants` with an `image` or a `demo`", prompt)
        self.assertIn("A plain `choice` is for trade-offs with no visual side", prompt)
        self.assertIn("POST /api/attachments", prompt)
        self.assertIn('{"html": "<!doctype html>...", "name": "x.html"}', prompt)
        self.assertIn("POST /api/issues/ZIR-1/requests", prompt)
        self.assertIn('"type": "variants"', prompt)

    def test_status_shows_the_route_each_waiting_issue_would_get(self):
        self.board.add_issue("ZIR-1", complexity="deep")
        self.board.add_issue("ZIR-2")
        run = self.zk("status", "--profile", PROFILE, "--router", self.router(self.MAP))
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("ZIR-1: complexity=deep → big (provider acme) high", run.stdout)
        self.assertIn("ZIR-2: complexity=null → profile default", run.stdout)
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(self.chats(), [])


class WakeTests(ZkAutoCase):
    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("sess-2", "ZIR-2", cwd=self.folder)
        self.board.add_issue("ZIR-2", status="in_progress", claim=self.claim("ZIR-2"))
        self.once()  # the first pass only records the end of the feed

    def test_a_comment_while_idle_resumes_the_session_with_a_digest(self):
        self.assertEqual(self.chats(), [])
        self.board.add_event("ZIR-2", "comment.created", body="Please use the second quote")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertTrue(chat["resume"])
        self.assertEqual(chat["title"], "ZIR-2")
        self.assertEqual(chat["workdir"], str(self.folder))
        self.assertIn('- Alex commented: "Please use the second quote"', chat["prompt"])
        self.assertIn("session `hermes:ZIR-2`", chat["prompt"])
        self.assertIn("`variants` with an `image` or a `demo`", chat["prompt"])
        self.assertIn("POST /api/attachments", chat["prompt"])
        self.assertIn("POST /api/issues/ZIR-2/requests", chat["prompt"])
        self.once()
        time.sleep(0.3)
        self.assertEqual(len(self.chats()), 1)  # delivered once

    def test_an_answered_request_resumes_the_session_with_what_was_typed(self):
        self.board.add_event("ZIR-2", "request.answered", id="r_1", values={"b": {"type": "choice", "option": "2", "label": "Dense"}})
        self.board.add_event("ZIR-2", "request.answered", id="r_2", values={"b": {"type": "range", "min": 10, "max": 30, "unit": "s"}, "c": {"type": "number", "value": 45, "unit": "$", "unit_first": True}})
        self.board.add_event("ZIR-2", "request.answered", id="r_3", values={"b": {"type": "draft", "approved": True, "changed": True}})
        self.board.add_event("ZIR-2", "request.answered", id="r_4", words="Neither, ship Friday")
        self.once()
        prompt = self.wait_chats(1)[0]["prompt"]
        self.assertIn('answered request r_1: picked Dense', prompt)
        self.assertIn('answered request r_2: 10–30 s · $45', prompt)
        self.assertIn('answered request r_3: approved with edits', prompt)
        self.assertIn('answered request r_4: "Neither, ship Friday"', prompt)

    def test_events_wait_while_a_turn_of_that_session_is_live(self):
        run = self.live_run("ZIR-2")
        self.board.add_event("ZIR-2", "comment.created", body="One more thing")
        self.once()
        time.sleep(0.3)
        self.assertEqual(self.chats(), [])
        self.assertTrue((self.state_dir / "ZIR-2" / "pending.json").exists())
        run.kill()
        run.wait()
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertIn("One more thing", chat["prompt"])
        self.assertFalse((self.state_dir / "ZIR-2" / "pending.json").exists())

    def test_events_on_issues_without_a_zk_auto_claim_or_from_the_agent_itself_do_not_wake(self):
        self.board.add_issue("ZIR-3", status="in_progress", claim=self.claim("ZIR-3", label="by-hand"))
        self.board.add_event("ZIR-3", "comment.created", body="not ours")
        self.board.add_event("ZIR-2", "comment.created", body="my own note")
        self.board.events[-1]["actor"] = ME
        self.once()
        time.sleep(0.3)
        self.assertEqual(self.chats(), [])


class MentionTests(ZkAutoCase):
    """A comment that mentions the agent, or replies to one of its comments, on an issue the agent
    does not hold: zk-auto starts or resumes the issue's session so it can answer."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-4", status="in_progress")
        self.once()  # the first pass only records the end of the feed

    def mention(self, key="ZIR-4", cid="c_1", **more):
        self.board.add_event(key, "comment.created", id=cid, body="@m_agent can you check this?",
                             mentions=[ME], **more)

    def turn_ended(self, key="ZIR-4"):
        log = self.state_dir / key / "zk-auto.log"
        n = len(self.chats())
        self.assertTrue(wait_for(lambda: log.exists() and log.read_text().count("exited 0") >= n))
        con = sqlite3.connect(self.home / "state.db")
        self.assertTrue(wait_for(lambda: ("ZIR-4",) in con.execute("SELECT title FROM sessions").fetchall()))
        con.close()

    def test_a_mention_on_an_unclaimed_issue_starts_the_session_without_claiming(self):
        self.mention()
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertFalse(chat["resume"])
        self.assertEqual(chat["workdir"], str(self.folder))
        for text in ("ZIR-4", "Alex mentioned you in comment c_1", "can you check this?", "`reply_to`"):
            self.assertIn(text, chat["prompt"])
        time.sleep(0.3)
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_a_mention_turn_that_fails_says_so_on_the_issue_without_a_claim(self):
        self.mention()
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "3"})
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/comments")))
        body = self.board.calls("POST", "/comments")[0]["body"]["body"]
        for text in ("could not answer", "`ZIR-4`", "exit 3", "hermes.log"):
            self.assertIn(text, body)
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_the_next_mention_resumes_the_session_of_that_issue(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.mention(cid="c_2")
        self.once()
        second = self.wait_chats(2)[1]
        self.assertTrue(second["resume"])
        self.assertEqual(second["title"], "ZIR-4")
        self.assertIn("comment c_2", second["prompt"])
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_a_reply_to_a_comment_of_the_agent_is_answered_like_a_mention(self):
        self.board.add_event("ZIR-4", "comment.created", id="c_9", body="No, use the first one",
                             mentions=[], reply_to="c_3", reply_to_author=ME)
        self.once()
        prompt = self.wait_chats(1)[0]["prompt"]
        self.assertIn("Alex replied to your comment c_3 with comment c_9", prompt)
        self.assertIn("No, use the first one", prompt)

    def test_a_mention_on_an_issue_with_the_agents_own_claim_is_one_wake(self):
        self.seed_session("sess-6", "ZIR-6", cwd=self.folder)
        self.board.add_issue("ZIR-6", status="in_progress", claim=self.claim("ZIR-6"))
        self.mention("ZIR-6")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertTrue(chat["resume"])
        self.assertIn("Alex mentioned you in comment c_1", chat["prompt"])
        self.assertIn("Your claim on ZIR-6 is still live", chat["prompt"])
        self.once()
        time.sleep(0.3)
        self.assertEqual(len(self.chats()), 1)

    def test_an_issue_the_agent_claimed_with_another_session_is_left_alone(self):
        self.board.add_issue("ZIR-5", status="in_progress",
                             claim={**self.claim("ZIR-5"), "session": "chat:somewhere", "label": "PM chat"})
        self.mention("ZIR-5")
        run = self.once()
        time.sleep(0.3)
        self.assertEqual(self.chats(), [])
        self.assertIn("ZIR-5", run.stderr + run.stdout)
        self.assertFalse((self.state_dir / "ZIR-5" / "pending.json").exists())

    def test_an_issue_claimed_by_another_member_still_gets_an_answer_and_no_claim(self):
        self.board.add_issue("ZIR-7", status="in_progress",
                             claim={**self.claim("ZIR-7"), "member": OTHER, "session": "chat:sam", "label": "Sam"})
        self.mention("ZIR-7")
        self.once()
        self.wait_chats(1)
        time.sleep(0.3)
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(self.board.issues["ZIR-7"]["claim"]["member"], OTHER)

    def test_a_stale_claim_of_another_session_does_not_hold_the_answer_back(self):
        self.board.add_issue("ZIR-5", status="in_progress",
                             claim={**self.claim("ZIR-5"), "session": "chat:old", "stale": True})
        self.mention("ZIR-5")
        self.once()
        self.wait_chats(1)

    def test_comments_that_do_not_address_the_agent_start_nothing(self):
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="just a note", mentions=[])
        self.board.add_event("ZIR-4", "comment.created", id="c_2", body="@u_other look", mentions=[OTHER])
        self.board.add_event("ZIR-4", "comment.created", id="c_3", body="agreed", mentions=[],
                             reply_to="c_0", reply_to_author=OTHER)
        self.board.add_event("ZIR-4", "comment.created", actor=ME, id="c_4", body="@m_agent me", mentions=[ME])
        self.board.add_event("ZIR-4", "issue.updated", status={"from": "todo", "to": "in_progress"})
        self.once()
        time.sleep(0.3)
        self.assertEqual(self.chats(), [])
        self.assertFalse((self.state_dir / "ZIR-4" / "pending.json").exists())

    def test_mention_turns_take_no_slot_and_a_live_one_does_not_hold_back_a_start(self):
        self.board.add_issue("ZIR-8", status="todo")
        self.live_run("ZIR-9")
        self.board.add_issue("ZIR-9", status="in_progress")
        self.mention("ZIR-4")
        self.mention("ZIR-7", cid="c_2")
        self.board.add_issue("ZIR-7", status="in_progress")
        self.once("--max-running", "1")
        chats = self.wait_chats(3)
        self.assertEqual(sorted(("ZIR-8" if "ZIR-8" in c["prompt"] else "ZIR-4" if "ZIR-4" in c["prompt"] else "ZIR-7")
                                for c in chats), ["ZIR-4", "ZIR-7", "ZIR-8"])
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-8/claim"])

    def test_a_mention_during_a_live_turn_waits_in_pending_and_goes_out_after_it(self):
        run = self.live_run("ZIR-4")
        self.mention()
        self.once()
        time.sleep(0.3)
        self.assertEqual(self.chats(), [])
        self.assertTrue((self.state_dir / "ZIR-4" / "pending.json").exists())
        run.kill()
        run.wait()
        self.once()
        self.assertIn("comment c_1", self.wait_chats(1)[0]["prompt"])
        self.assertFalse((self.state_dir / "ZIR-4" / "pending.json").exists())

    def test_a_later_start_of_the_issue_resumes_the_session_the_mention_made(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.board.issues["ZIR-4"]["status"] = "todo"
        self.once()
        second = self.wait_chats(2)[1]
        self.assertTrue(second["resume"])
        self.assertEqual(second["title"], "ZIR-4")
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-4/claim"])

    def test_a_turn_links_the_claim_only_when_the_issue_holds_the_session_claim(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_a_claim_the_session_made_during_a_mention_turn_gets_the_session_link(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.board.issues["ZIR-4"]["claim"] = {**self.claim("ZIR-4"), "url": None}
        self.mention(cid="c_2")
        self.once()
        self.wait_chats(2)
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/claim")))
        self.assertTrue(self.board.calls("POST", "/claim")[0]["body"]["url"].startswith("hermes://open/sess-"))

    def test_status_lists_the_mentions_it_would_answer_and_changes_nothing(self):
        self.mention()
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("would answer mention ZIR-4 (by Alex)", run.stdout)
        self.assertEqual(self.chats(), [])
        self.assertFalse((self.state_dir / "ZIR-4" / "pending.json").exists())


class ArchiveTests(ZkAutoCase):
    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-5", status="done")

    def test_a_done_issue_is_archived_once_it_is_quiet(self):
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        self.live_run("ZIR-5")
        self.once()
        self.assertFalse(self.archived("sess-5"), "a zk-auto turn still runs")
        stale = self.sleepers.pop()
        stale.kill()
        stale.wait()
        (self.home / "processes.json").write_text(json.dumps([
            {"pid": os.getpid(), "notify_on_complete": "true", "parent_session_id": "sess-5"}]))
        self.once()
        self.assertFalse(self.archived("sess-5"), "a notifying background process is live")
        (self.home / "processes.json").write_text("[]")
        (self.state_dir / "ZIR-5").mkdir(parents=True)
        (self.state_dir / "ZIR-5" / "pending.json").write_text("[]")
        self.once()
        self.assertFalse(self.archived("sess-5"), "a wake is pending")
        (self.state_dir / "ZIR-5" / "pending.json").unlink()
        self.once()
        self.assertTrue(self.archived("sess-5"))

    def test_an_issue_that_is_not_done_keeps_its_session(self):
        self.board.issues["ZIR-5"]["status"] = "in_review"
        self.seed_session("sess-5", "ZIR-5")
        self.once()
        self.assertFalse(self.archived("sess-5"))

    def test_it_archives_only_when_the_dry_run_lists_exactly_that_session(self):
        # `hermes sessions archive` matches titles as substrings: ZIR-5 would also take ZIR-50.
        started = int(time.time()) - 3600
        self.seed_session("sess-5", "ZIR-5", started=started)
        self.seed_session("sess-50", "ZIR-50", started=started)
        self.once()
        self.assertFalse(self.archived("sess-5"))
        self.assertFalse(self.archived("sess-50"))

    def test_a_session_of_a_project_without_a_folder_is_archived_by_its_own_folder(self):
        self.board.add_issue("BLD-7", status="done")
        self.seed_session("sess-7", "BLD-7", cwd=self.home)
        self.once()
        self.assertTrue(self.archived("sess-7"))
        archive = [c for c in self.hermes_calls() if c.get("argv", [])[:2] == ["sessions", "archive"]]
        self.assertIn(str(self.home), archive[-1]["argv"])


def mod_for_unit_tests():
    """The zk-auto script as a module, for tests that call its functions in-process."""
    import importlib.util
    from importlib.machinery import SourceFileLoader
    mod = sys.modules.get("zk_auto_under_test")
    if mod is None:
        spec = importlib.util.spec_from_loader(
            "zk_auto_under_test", SourceFileLoader("zk_auto_under_test", str(ZK_AUTO)))
        assert spec is not None and spec.loader is not None
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        sys.modules["zk_auto_under_test"] = mod
    return mod


class InstallTests(ZkAutoCase):
    def unit_dir(self):
        return self.fake_user_home / ".config" / "systemd" / "user"

    def test_the_unit_uses_an_interpreter_outside_any_virtualenv(self):
        # The install shell may run inside a tool's virtualenv whose path changes
        # when the tool updates: the unit must not point into it.
        fake_base = self.root / "base"
        (fake_base / "bin").mkdir(parents=True)
        (fake_base / "bin" / "python3").write_text("#!/bin/sh\necho 'Python 3.12.0'\n")
        (fake_base / "bin" / "python3").chmod(0o755)
        saved = (sys.base_prefix, getattr(sys, "_base_executable", None))
        try:
            sys.base_prefix = str(fake_base)          # differs from sys.prefix: a venv
            sys._base_executable = str(fake_base / "bin" / "python3")
            import unittest.mock
            with unittest.mock.patch.object(mod_for_unit_tests(), "_python_ok",
                                            lambda p: p != "/usr/bin/python3"):
                # The system python fails the check: the venv's base interpreter.
                self.assertEqual(mod_for_unit_tests().unit_python(),
                                 str(fake_base / "bin" / "python3"))
        finally:
            sys.base_prefix = saved[0]
            if saved[1] is None:
                del sys._base_executable
            else:
                sys._base_executable = saved[1]

    def systemctl_calls(self):
        path = self.root / "systemctl.log"
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

    def test_install_writes_the_template_unit_and_enables_the_instance(self):
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        unit = (self.unit_dir() / "zk-auto@.service").read_text()
        self.assertIn("KillMode=process", unit)
        self.assertIn("Restart=on-failure", unit)
        self.assertIn(f"{ZK_AUTO} watch --profile %i", unit)
        self.assertNotIn(TOKEN, unit)
        self.assertIn(["--user", "enable", "--now", f"zk-auto@{PROFILE}.service"], self.systemctl_calls())
        self.assertIn(f"journalctl --user -u zk-auto@{PROFILE}.service -f", run.stdout)
        self.assertNotIn(TOKEN, run.stdout + run.stderr)

    def make_router(self, name="route.py"):
        router = self.root / name
        router.write_text("#!/bin/sh\necho '{}'\n")
        router.chmod(0o755)
        return router

    def test_install_router_is_a_drop_in_of_that_profile_and_the_template_has_none(self):
        router = self.make_router()
        run = self.zk("install", "--profile", PROFILE, "--router", f"{router} --map 'a b'")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertNotIn("--router", (self.unit_dir() / "zk-auto@.service").read_text())
        self.assertEqual(self.dropin(PROFILE).read_text(),
                         f'[Service]\nEnvironment="ZK_AUTO_ROUTER={router} --map \'a b\'"\n')
        other = self.zk("install", "--profile", "other", env={"FAKE_HERMES_PROFILE": "other"})
        self.assertEqual(other.returncode, 0, other.stderr)
        self.assertFalse(self.dropin("other").exists())
        self.assertTrue(self.dropin(PROFILE).exists())

    def test_the_drop_in_escapes_what_systemd_would_expand(self):
        router = self.make_router("100%.sh")
        self.zk("install", "--profile", PROFILE, "--router", f"{router} 'say \"x\"'")
        text = self.dropin(PROFILE).read_text()
        self.assertIn("100%%.sh", text)
        self.assertIn('say \\"x\\"', text)

    def test_install_without_a_router_removes_the_drop_in_and_ignores_the_shell_variable(self):
        router = self.make_router()
        self.zk("install", "--profile", PROFILE, "--router", str(router))
        self.assertTrue(self.dropin(PROFILE).exists())
        run = self.zk("install", "--profile", PROFILE, env={"ZK_AUTO_ROUTER": str(router)})
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertFalse(self.dropin(PROFILE).exists())
        self.assertFalse(self.dropin(PROFILE).parent.exists())

    def test_uninstall_removes_the_drop_in_and_its_folder(self):
        router = self.make_router()
        self.zk("install", "--profile", PROFILE, "--router", str(router))
        run = self.zk("uninstall", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertFalse(self.dropin(PROFILE).parent.exists())
        self.assertEqual(self.systemctl_calls()[-1], ["--user", "daemon-reload"])

    def test_install_refuses_a_router_that_is_not_an_executable_file(self):
        run = self.zk("install", "--profile", PROFILE, "--router", str(self.root / "nowhere"))
        self.assertEqual(run.returncode, 1)
        self.assertIn("not an executable file", run.stderr)
        self.assertFalse((self.unit_dir() / "zk-auto@.service").exists())

    def test_uninstall_disables_the_instance_and_removes_the_template_when_none_is_left(self):
        self.zk("install", "--profile", PROFILE)
        run = self.zk("uninstall", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn(["--user", "disable", "--now", f"zk-auto@{PROFILE}.service"], self.systemctl_calls())
        self.assertFalse((self.unit_dir() / "zk-auto@.service").exists())

    def test_uninstall_keeps_the_template_while_another_profile_uses_it(self):
        self.zk("install", "--profile", PROFILE)
        wants = self.unit_dir() / "default.target.wants"
        (wants / "zk-auto@other.service").write_text("")
        self.zk("uninstall", "--profile", PROFILE)
        self.assertTrue((self.unit_dir() / "zk-auto@.service").exists())

    def test_install_reads_the_token_from_the_profile_env_file(self):
        del self.env["ZIRKULAR_TOKEN"]
        (self.home / ".env").write_text(f"ZIRKULAR_TOKEN={TOKEN}\n")
        self.assertEqual(self.zk("install", "--profile", PROFILE).returncode, 0)

    def test_install_refuses_when_the_token_is_missing(self):
        del self.env["ZIRKULAR_TOKEN"]
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 1)
        self.assertIn("ZIRKULAR_TOKEN is not set", run.stderr)
        self.assertFalse(self.unit_dir().exists())
        self.assertEqual(self.systemctl_calls(), [])

    def test_install_refuses_when_the_board_url_is_missing(self):
        del self.env["ZIRKULAR_URL"]
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 1)
        self.assertIn("ZIRKULAR_URL is not set", run.stderr)

    def test_install_refuses_when_the_board_rejects_the_token(self):
        run = self.zk("install", "--profile", PROFILE, env={"ZIRKULAR_TOKEN": "zkt_wrong"})
        self.assertEqual(run.returncode, 1)
        self.assertIn("rejected the token", run.stderr)
        self.assertNotIn("zkt_wrong", run.stderr + run.stdout)
        self.assertFalse(self.unit_dir().exists())

    def test_install_refuses_a_profile_that_does_not_exist(self):
        run = self.zk("install", "--profile", "nobody")
        self.assertEqual(run.returncode, 1)
        self.assertIn("no Hermes profile 'nobody'", run.stderr)
        self.assertFalse(self.unit_dir().exists())

    def test_install_refuses_when_the_harness_does_not_run(self):
        run = self.zk("install", "--profile", PROFILE, "--hermes", str(self.root / "missing" / "hermes"))
        self.assertEqual(run.returncode, 1)
        self.assertIn("cannot run", run.stderr)

    def test_install_refuses_options_that_the_unit_would_not_carry(self):
        run = self.zk("install", "--profile", PROFILE, "--url", self.board.url)
        self.assertEqual(run.returncode, 1)
        self.assertIn("drop --url", run.stderr)

    def test_without_systemctl_install_prints_the_foreground_command(self):
        (self.bin / "systemctl").unlink()
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("no `systemctl --user`", run.stdout)
        self.assertIn(f"{ZK_AUTO} watch --profile {PROFILE}", run.stdout)
        self.assertFalse(self.unit_dir().exists())


class T3Tests(ZkAutoCase):
    """`--harness t3`: one T3 Code thread per issue, in the folder `t3.json` maps its project to."""

    def setUp(self):
        super().setUp()
        (self.bin / "t3").write_text(FAKE_T3.replace("__PYTHON__", sys.executable))
        (self.bin / "t3").chmod(0o755)
        self.env["ZK_AUTO_HARNESS"] = "t3"
        self.home = self.fake_user_home / ".config" / "zk-auto" / PROFILE
        self.home.mkdir(parents=True)
        self.state_dir = self.home / "cache" / "zk-auto"
        self.configure(projects={"ZIR": str(self.folder)})

    def configure(self, **config):
        (self.home / "t3.json").write_text(json.dumps(config))

    def claim(self, key, **kw):
        return {**super().claim(key, **kw), "session": f"t3:{key}"}

    def seed_thread(self, sid, title, created="2026-12-20T10:00:00.000Z", **more):
        path = self.root / "threads.json"
        items = json.loads(path.read_text()) if path.exists() else []
        path.write_text(json.dumps(items + [{
            "threadId": sid, "projectId": str(self.folder), "title": title, "status": "completed",
            "link": f"https://app.t3.codes/threads/env/{sid}", "waitingForInput": False,
            "pendingBackgroundTasks": [], "createdAt": created, **more}]))

    def idle_issue(self, key="ZIR-2", **thread):
        """An issue in progress whose thread had its turn; the first pass records the end of the feed."""
        self.seed_thread("mcp:2", key, **thread)
        self.board.add_issue(key, status="in_progress", claim=self.claim(key))
        self.once()

    def run_log(self, key, text):
        path = self.state_dir / key / "zk-auto.log"
        self.assertTrue(wait_for(lambda: path.exists() and text in path.read_text()), f"no {text!r} in {path}")

    def router(self, route):
        path = self.root / "router"
        path.write_text(f"#!/bin/sh\necho '{json.dumps(route)}'\n")
        path.chmod(0o755)
        return str(path)

    def test_a_new_issue_is_claimed_and_gets_a_thread_titled_with_its_key(self):
        self.board.add_issue("ZIR-1")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["cmd"], chat["title"], chat["project"], chat["wait"]), ("start", "ZIR-1", str(self.folder), True))
        self.assertEqual((chat["cwd"], chat["message"]), (str(self.folder), "-"))
        self.assertIsNone(chat["model"])
        self.assertIn("session `t3:ZIR-1`", chat["prompt"])
        self.assertIn("settle this thread", chat["prompt"])
        self.assertEqual(self.first_claims()[0]["body"]["session"], "t3:ZIR-1")

    def test_the_claim_links_to_the_thread(self):
        self.board.add_issue("ZIR-1")
        self.once()
        self.assertTrue(wait_for(lambda: (self.board.issues["ZIR-1"]["claim"] or {}).get("url")))
        thread = json.loads((self.root / "threads.json").read_text())[0]
        self.assertEqual(self.board.issues["ZIR-1"]["claim"]["url"], thread["link"])

    def test_a_comment_is_sent_to_the_newest_thread_of_the_issue(self):
        self.seed_thread("mcp:old", "ZIR-2", created="2026-12-19T10:00:00.000Z")
        self.seed_thread("mcp:20", "ZIR-20")
        self.idle_issue()
        self.board.add_event("ZIR-2", "comment.created", body="Use the second quote")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["cmd"], chat["thread"], chat["wait"]), ("send", "mcp:2", True))
        self.assertIn('Alex commented: "Use the second quote"', chat["prompt"])

    def test_an_event_waits_while_the_thread_asks_something_in_t3_code(self):
        # `t3 thread send` would hand the digest over as the answer.
        self.idle_issue(waitingForInput=True, status="waiting")
        self.board.add_event("ZIR-2", "comment.created", body="Hi")
        self.assertIn("waiting for an answer in T3 Code", self.once().stdout)
        self.assertIn("asks something in T3 Code, 1 event(s) pending", self.zk("status", "--profile", PROFILE).stdout)
        self.assertEqual(self.chats(), [])
        (self.root / "threads.json").unlink()
        self.seed_thread("mcp:2", "ZIR-2")
        self.once()
        self.assertIn('Alex commented: "Hi"', self.wait_chats(1)[0]["prompt"])

    def test_a_thread_that_works_without_a_zk_auto_turn_holds_a_slot(self):
        self.idle_issue(status="running")
        self.board.add_issue("ZIR-3")
        self.assertIn("free slot", self.once("--max-running", "1").stdout)
        (self.root / "threads.json").unlink()
        self.seed_thread("mcp:2", "ZIR-2", pendingBackgroundTasks=[{"taskId": "t", "kind": "command"}])
        self.assertIn("free slot", self.once("--max-running", "1").stdout)
        (self.root / "threads.json").unlink()
        self.seed_thread("mcp:2", "ZIR-2", pendingBackgroundTasks=[{"taskId": "t", "kind": "command", "awaited": False}])
        self.once("--max-running", "1")
        self.assertEqual(self.wait_chats(1)[0]["title"], "ZIR-3")

    def test_an_issue_of_an_unmapped_project_is_not_claimed(self):
        self.board.add_issue("BLD-1")
        self.assertIn("not started, T3 Code has no project for: BLD-1", self.once().stdout)
        self.assertIn("project not mapped", self.zk("status", "--profile", PROFILE).stdout)
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_nothing_is_claimed_or_lost_while_t3_code_is_not_running(self):
        self.idle_issue()
        self.board.add_issue("ZIR-3")
        self.board.add_event("ZIR-2", "comment.created", body="Hi")
        run = self.zk("once", "--profile", PROFILE, env={"FAKE_T3_DOWN": "1"})
        self.assertEqual(run.returncode, 1)
        self.assertIn("No running T3 Code server", run.stderr)
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.once()
        self.assertEqual({c["cmd"] for c in self.wait_chats(2)}, {"send", "start"})

    def test_a_failed_turn_releases_the_claim_with_a_comment(self):
        self.board.add_issue("ZIR-1")
        self.once(env={"FAKE_T3_EXIT": "1", "FAKE_T3_STATUS": "failed"})
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/comments")))
        self.assertIsNone(self.board.issues["ZIR-1"]["claim"])
        self.assertIn("t3.log", self.board.calls("POST", "/comments")[0]["body"]["body"])

    def test_a_wake_that_t3_code_refuses_is_a_failure_although_the_last_turn_completed(self):
        self.idle_issue()
        self.board.add_event("ZIR-2", "comment.created", body="Hi")
        self.once(env={"FAKE_T3_EXIT": "1"})
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/comments")))
        self.assertIsNone(self.board.issues["ZIR-2"]["claim"])

    def test_a_turn_that_asks_or_goes_on_without_the_cli_keeps_the_claim(self):
        for n, (code, status) in enumerate((("2", "waiting"), ("1", "running")), start=1):
            self.board.add_issue(f"ZIR-{n}")
            self.once(env={"FAKE_T3_EXIT": code, "FAKE_T3_STATUS": status})
            self.run_log(f"ZIR-{n}", f"exited {code}")
            time.sleep(0.5)
            self.assertIsNotNone(self.board.issues[f"ZIR-{n}"]["claim"])
        self.assertEqual(self.board.calls("POST", "/comments"), [])

    def test_the_router_picks_provider_model_and_the_effort_option_of_that_provider(self):
        for n, (provider, option) in enumerate((("claudeAgent", ["effort=high"]), ("codex", ["reasoningEffort=high"]),
                                                ("other", [])), start=1):
            self.board.add_issue(f"ZIR-{n}")
            self.once("--max-running", "9", "--router", self.router({"model": "big", "provider": provider, "reasoning": "high"}))
            chat = self.wait_chats(n)[-1]
            self.assertEqual((chat["provider"], chat["model"], chat["option"]), (provider, "big", option))

    def test_a_model_without_a_provider_takes_the_one_in_t3_json_or_is_left_out(self):
        self.board.add_issue("ZIR-1")
        self.once("--model", "big")
        self.assertIsNone(self.wait_chats(1)[0]["model"])
        self.run_log("ZIR-1", "needs a model and a provider together")
        self.configure(projects={"ZIR": str(self.folder)}, provider="codex")
        self.board.add_issue("ZIR-2")
        self.once("--model", "big")
        chat = self.wait_chats(2)[-1]
        self.assertEqual((chat["provider"], chat["model"]), ("codex", "big"))

    def test_a_done_issue_keeps_its_thread(self):
        self.seed_thread("mcp:5", "ZIR-5")
        self.board.add_issue("ZIR-5", status="done")
        before = (self.root / "threads.json").read_text()
        self.assertNotIn("archive", self.zk("status", "--profile", PROFILE).stdout)
        self.once()
        self.assertEqual((self.root / "threads.json").read_text(), before)

    def test_a_missing_or_wrong_t3_json_is_a_local_error(self):
        for text in (None, "[]", '{"projects": {}}', '{"projects": {"ZIR": 1}}'):
            (self.home / "t3.json").unlink(missing_ok=True)
            if text:
                (self.home / "t3.json").write_text(text)
            run = self.zk("once", "--profile", PROFILE)
            self.assertEqual(run.returncode, 1, text)
            self.assertIn("t3.json", run.stderr)
            self.assertNotIn("Traceback", run.stderr)

    def test_install_keeps_the_harness_in_a_drop_in_of_that_profile(self):
        dropin = self.dropin(PROFILE, "harness.conf")
        run = self.zk("install", "--profile", PROFILE, "--harness", "t3")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(dropin.read_text(), '[Service]\nEnvironment="ZK_AUTO_HARNESS=t3"\n')
        unit = (self.fake_user_home / ".config/systemd/user/zk-auto@.service").read_text()
        self.assertNotIn("HARNESS", unit)
        self.zk("uninstall", "--profile", PROFILE)
        self.assertFalse(dropin.parent.exists())

    def test_install_refuses_when_t3_code_is_not_running(self):
        run = self.zk("install", "--profile", PROFILE, "--harness", "t3", env={"FAKE_T3_DOWN": "1"})
        self.assertEqual(run.returncode, 1)
        self.assertIn("No running T3 Code server", run.stderr)
        self.assertFalse(self.dropin(PROFILE, "harness.conf").exists())


if __name__ == "__main__":
    unittest.main()
