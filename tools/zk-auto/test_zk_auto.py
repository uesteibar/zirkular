#!/usr/bin/env python3
"""Tests for zk-auto against a fake board (local HTTP server), a fake `hermes` and a fake `systemctl`
and `launchctl` (executables that record their argv). Nothing here touches a real board, a real Hermes
home, the real systemd user directory or the real LaunchAgents: every run gets its own HOME. The tests
of `install` say which system they are on, so those of Linux and of a Mac run on both."""

import contextlib
import datetime
import fcntl
import io
import json
import os
import pathlib
import plistlib
import re
import shutil
import signal
import socketserver
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import unittest.mock
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ZK_AUTO = pathlib.Path(__file__).resolve().with_name("zk-auto")
README = ZK_AUTO.with_name("README.md")
# How each of the two start prompts about background work begins.
BACKGROUND_WAKES = "The harness session owns background work."
BACKGROUND_DOES_NOT_WAKE = "This harness does not wake the session for background work."
FAKE_PI = """#!__PYTHON__
import json, sys
sys.stdin.read()
print(json.dumps({"type": "session", "id": "00000000-0000-4000-8000-000000000001"}), flush=True)
print(json.dumps({"type": "agent_settled"}))
"""
HERMES_ADAPTER = ZK_AUTO.parent / "adapters" / "hermes"
PROFILE = "agent-a"
TOKEN = "zkt_test_secret_token"
ONE_SHOT_WAIT = "terminal.oneshot_completion_wait_seconds"
ME = "m_agent"
HUMAN = "u_human"
OTHER = "u_other"
AGENT = "m_other_agent"  # an agent that is not the one under test
FIRST = "zirkular"  # the workspace of a ref that names none
# A detached _run starts python and calls the fake hermes several times; under load that took over
# 15 s. The wait ends as soon as the condition holds, so a long limit costs nothing when it is quick.
SESSION_PROMPT_WAIT = 60

FAKE_HERMES = r'''#!__PYTHON__
import json, os, re, sqlite3, subprocess, sys, time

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
    con = sqlite3.connect(os.path.join(HOME, "state.db"), timeout=60)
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
elif argv[:2] in (["config", "get"], ["config", "set"]):
    path = os.path.join(HOME, "settings.json")
    settings = json.load(open(path)) if os.path.exists(path) else {}
    if argv[1] == "get":  # a key that nobody set prints its default
        print(settings.get(argv[2], {"terminal.oneshot_completion_wait_seconds": "600.0"}[argv[2]]))
    elif os.environ.get("FAKE_HERMES_CONFIG_SET") == "refused":
        print("\u2717 config.yaml cannot be written", file=sys.stderr)
        sys.exit(1)
    elif os.environ.get("FAKE_HERMES_CONFIG_SET") == "managed":  # a package manager owns it: says so, exits 0
        print("Cannot set configuration values: this Hermes is managed.", file=sys.stderr)
    else:
        json.dump({**settings, argv[2]: argv[3]}, open(path, "w"))
        print(f"\u2713 Set {argv[2]} = {argv[3]}")
elif argv[:1] == ["chat"]:
    workdir = option("--in")
    title = option("-c")
    resumed = launched = None
    if title is not None:  # a resume: its folder is the one the session was launched in, and must exist
        # As Hermes resolves it: the newest `<title> #...` (a SQL prefix, archived or not), else `<title>`.
        con = db()
        prefix = title.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + " #%"
        row = (con.execute("SELECT id, title, cwd FROM sessions WHERE title LIKE ? ESCAPE '\\' "
                           "ORDER BY started_at DESC LIMIT 1", (prefix,)).fetchone()
               or con.execute("SELECT id, title, cwd FROM sessions WHERE title = ?", (title,)).fetchone())
        resumed, launched = row[0] if row else None, row[2] if row else None
        if launched and workdir and os.path.realpath(workdir) != os.path.realpath(launched):
            record(kind="refused", title=title, workdir=workdir)
            print("Error: Resume retains gateway session policy; creation overrides are unsupported on resume.\n"
                  "--in differs from this session's launch: resume without it, or start a new session to use it.",
                  file=sys.stderr)
            sys.exit(2)
        if launched and not os.path.isdir(launched):
            record(kind="refused", title=title, workdir=workdir)
            print(f"This chat's working folder no longer exists ({launched}), so your message was not run.",
                  file=sys.stderr)
            sys.exit(1)
    os.chdir(workdir)
    record(kind="chat", resume=title is not None, title=title, session=resumed, workdir=workdir,
           prompt=open(option("--query-file")).read(), model=option("-m"), provider=option("--provider"), reasoning=option("--reasoning"),
           source=option("--source"))
    con = db()
    con.execute("CREATE TABLE IF NOT EXISTS pins (id TEXT PRIMARY KEY, model TEXT)")  # as the gateway keeps them
    model = option("-m")
    if title is None:
        sid = f"sess-{time.time_ns()}"
        con.execute("INSERT INTO sessions (id, title, started_at, cwd) VALUES (?, NULL, ?, ?)",
                    (sid, int(time.time()), os.getcwd()))
        con.execute("INSERT INTO pins VALUES (?, ?)", (sid, model))
        con.commit()
        print(f"Session: {sid}")
    else:
        pin = con.execute("SELECT model FROM pins WHERE id = ?", (resumed,)).fetchone()
        model = pin[0] if pin else None
    if os.environ.get("FAKE_HERMES_CHAT_LEAVES"):  # a server that keeps the output of this command open
        left = subprocess.Popen(["/bin/sleep", "60"], start_new_session=True)
        open(os.environ["FAKE_HERMES_CHAT_LEAVES"], "w").write(str(left.pid))
    go, deadline = os.environ.get("FAKE_HERMES_CHAT_GO"), time.time() + 60
    while go and not os.path.exists(go) and time.time() < deadline:  # the turn stays open until the test says so
        time.sleep(0.05)
    if (model or "default") in os.environ.get("FAKE_HERMES_LIMITED", "").split():
        print(os.environ["FAKE_HERMES_LIMIT_RESULT"])
        sys.exit(1)
    if os.environ.get("FAKE_HERMES_OPEN_TURN"):  # a question: the client leaves, the gateway keeps the turn
        con.execute("CREATE TABLE IF NOT EXISTS session_admissions (target_session_id TEXT, status TEXT, "
                    "payload_json TEXT)")
        con.execute("INSERT INTO session_admissions VALUES (?, 'started', ?)",
                    (resumed or sid, json.dumps({"finite": True})))
        con.commit()
    print(os.environ.get("FAKE_HERMES_CHAT_RESULT", '{"type": "result"}'))
    sys.exit(int(os.environ.get("FAKE_HERMES_CHAT_EXIT", "0")))
elif argv[:2] == ["sessions", "rename"]:
    con = db()
    holder = con.execute("SELECT id FROM sessions WHERE title = ? AND id != ?", (argv[3], argv[2])).fetchone()
    if holder:  # titles are unique, archived sessions included
        print(f"Title '{argv[3]}' is already in use by session {holder[0]}", file=sys.stderr)
        sys.exit(1)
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


# As launchctl of macOS: `bootout` returns before the service is gone, and `bootstrap` refuses one that is
# still there or that was disabled. $FAKE_LAUNCHD_NO_SESSION: nobody is logged in on the screen.
FAKE_LAUNCHCTL = r'''#!__PYTHON__
import json, os, plistlib, sys

root = os.environ["FAKE_HERMES_ROOT"]
argv = sys.argv[1:]
with open(os.path.join(root, "launchctl.log"), "a") as f:
    f.write(json.dumps(argv) + "\n")
store = os.path.join(root, "launchd.json")
services = json.load(open(store)) if os.path.exists(store) else {}
domain = f"gui/{os.getuid()}"


def leave(code, said=""):
    json.dump(services, open(store, "w"))
    print(said, file=sys.stderr)
    sys.exit(code)


if os.environ.get("FAKE_LAUNCHD_NO_SESSION"):
    leave(125, "Domain does not support specified action")
if argv == ["print", domain]:
    leave(0)
verb, target = argv[0], argv[1]
label = target.removeprefix(domain + "/")
state = services.get(label, "gone")
if verb == "print":
    if state == "leaving":
        services[label] = "gone"
    leave(113 if state in ("gone", "disabled") else 0)
elif verb == "enable":
    if state == "disabled":
        services[label] = "gone"
    leave(0)
elif verb == "bootout":
    if state != "loaded":
        leave(3, "Boot-out failed: 3: No such process")
    services[label] = "leaving"
    leave(36, "Boot-out failed: 36: Operation now in progress")
elif verb == "bootstrap" and target == domain:
    label = plistlib.load(open(argv[2], "rb"))["Label"]
    if services.get(label, "gone") != "gone":
        leave(5, "Bootstrap failed: 5: Input/output error")
    if os.environ.get("FAKE_LAUNCHD_REFUSES"):
        leave(5, "Bootstrap failed: 5: Input/output error")
    services[label] = "loaded"
    leave(0)
leave(64, "unknown command")
'''

# Run zk-auto as if on the system $1. What reads sys.platform at its import comes first.
ON_PLATFORM = "import runpy, subprocess, sys, urllib.request; sys.platform = sys.argv[1]; " \
              "sys.argv = sys.argv[2:]; runpy.run_path(sys.argv[0], run_name='__main__')"


def split_ref(ref):
    """("home", "T-1") of "home/T-1"; a bare key is in the first workspace."""
    slug, _, key = ref.rpartition("/")
    return slug or FIRST, key


def stored(ref):
    """What the fake board files an issue under: the bare key in the first workspace."""
    slug, key = split_ref(ref)
    return key if slug == FIRST else f"{slug}/{key}"


def named(key):
    """What zk-auto calls a session it makes for ``key`` of the first workspace: claim id, title, folder."""
    return f"{FIRST}/{key}"


class BoardServer(ThreadingHTTPServer):
    request_queue_size = 64  # many passes can call at the same moment

    def server_bind(self):
        socketserver.TCPServer.server_bind(self)  # HTTPServer also looks its own name up: seconds on some Macs


class FakeBoard:
    """The few Zirkular endpoints zk-auto uses, with a request log."""

    def __init__(self):
        self.lock = threading.RLock()
        self.workspaces = [FIRST]
        self.projects = [{"key": "ZIR", "name": "Zirkular"}, {"key": "BLD", "name": "Building Admin"}]
        self.issues = {}
        self.events = []
        self.requests = []
        self.claim_conflicts = set()
        self.activity = {}  # {stored ref: what was reported and not cleared}
        self.activity_answer = None  # the error of a server that takes no report
        self.activity_stalls = False  # it gives no answer to a report
        self.stopped = threading.Event()
        self.comment_failures = 0  # how many of the next comments are refused
        self.members = [{"id": HUMAN, "name": "Alex", "short": "Alex", "kind": "human"},
                        {"id": OTHER, "name": "Sam", "short": "Sam", "kind": "human"},
                        {"id": ME, "name": "Agent", "short": "Agent", "kind": "agent"},
                        {"id": AGENT, "name": "Forge", "short": "Forge", "kind": "agent"}]
        self.owners = []  # of every workspace
        self.asked = {}  # {stored ref: the requests of that issue}
        self.on_claim = self.on_release = None  # called with the issue, before the answer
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
                    board.requests.append({"ts": time.time_ns(), "method": method, "path": url.path, "body": body,
                                           "workspace": q.get("workspace")})
                    if self.headers.get("authorization") != "Bearer " + board.token:
                        return self.reply(401, {"error": "unauthorized"})
                    status, out = board.route(method, url.path, q, body)
                if board.activity_stalls and url.path.endswith("/activity"):
                    if status >= 400:  # an error says so at once, and its body never comes
                        self.send_response(status)
                        self.send_header("content-length", "9")
                        self.end_headers()
                    return board.stopped.wait(60)  # the caller is gone by then
                self.reply(status, out)

            def do_GET(self):
                self.handle_any("GET")

            def do_POST(self):
                self.handle_any("POST")

            def do_PUT(self):
                self.handle_any("PUT")

            def do_DELETE(self):
                self.handle_any("DELETE")

        self.server = BoardServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=lambda: self.server.serve_forever(poll_interval=0.02), daemon=True).start()

    def stop(self):
        self.stopped.set()
        self.server.shutdown()
        self.server.server_close()

    def add_issue(self, ref, status="todo", claim=None, rank=None, title=None, **more):
        slug, key = split_ref(ref)
        number = int(key.rsplit("-", 1)[1])
        self.issues[stored(ref)] = {"key": key, "workspace": slug, "number": number, "title": title or f"Issue {key}",
                                    "status": status, "rank": rank or f"a{number:03}", "paused_at": None, "assignee_id": ME,
                                    "claim": claim, **more}

    def add_event(self, ref, kind, actor=HUMAN, **payload):
        slug, key = split_ref(ref)
        self.events.append({"seq": len(self.events) + 1, "issue_key": key, "workspace": slug, "kind": kind,
                            "actor": actor, "payload": payload})
        if stored(ref) in self.issues and kind != "issue.claimed":  # as the server: a claim is no edit
            self.issues[stored(ref)]["updated_at"] = self.events[-1]["seq"]

    def ask(self, ref, rid, asker=ME, state="pending"):
        self.asked.setdefault(stored(ref), []).append({"id": rid, "from": asker, "to": HUMAN, "state": state})
        self.add_event(ref, "request.created", actor=asker, id=rid)

    def answer(self, ref, rid, words="Yes, go on"):
        """A person answers the request ``rid``."""
        next(r for r in self.asked[stored(ref)] if r["id"] == rid)["state"] = "answered"
        self.add_event(ref, "request.answered", id=rid, words=words)

    def calls(self, method, suffix):
        return [r for r in self.requests if r["method"] == method and r["path"].endswith(suffix)]

    def which_workspace(self):
        """The server's answer to an agent in two or more that does not say which."""
        names = ", ".join(f"{slug} ({slug.title()})" for slug in self.workspaces)
        return 400, {"error": {"code": "bad_request", "message": (
            f"You are in {len(self.workspaces)} workspaces, so say which one: add workspace. Yours: {names}.")}}

    def route(self, method, path, q, body):
        slug = q.get("workspace")
        several = len(self.workspaces) > 1
        if slug is not None and slug not in self.workspaces:
            return 404, {"error": "not found"}
        if path == "/api/me":
            return 200, {"id": ME, "name": "Agent", "workspaces": [
                {"id": f"w_{w}", "slug": w, "name": w.title(), "role": "member", "owners": self.owners} for w in self.workspaces]}
        if path == "/api/projects":
            return 200, [{"workspace": FIRST, **p} for p in self.projects
                         if slug in (None, p.get("workspace", FIRST))]
        if path == "/api/members":
            return 200, self.members
        for issue in self.issues.values():  # as the server: past its end a claim is stale
            claim = issue["claim"]
            if claim and claim.get("expires_at", float("inf")) <= time.time() * 1000:
                claim["stale"] = True
        if path == "/api/issues" and method == "GET":
            if "project" in q and slug is None and several:
                return self.which_workspace()
            found = [i for i in self.issues.values()
                     if slug in (None, i["workspace"])
                     and (q.get("status") in (None, i["status"]))
                     and (q.get("assignee") is None or i["assignee_id"] == ME)
                     and (q.get("project") in (None, i["key"].rsplit("-", 1)[0]))
                     and (q.get("claimed") is None or (q["claimed"] == "true") == bool(i["claim"] and not i["claim"]["stale"]))]
            return 200, found
        if path == "/api/me/events":
            after = int(q.get("after", 0))
            page = [e for e in self.events if e["seq"] > after]
            return 200, {"events": page, "next": max([after] + [e["seq"] for e in page])}
        if not path.startswith("/api/issues/"):
            return 404, {"error": "not found"}
        if slug is None and several:
            return self.which_workspace()
        key = stored(f"{slug or self.workspaces[0]}/{path.split('/')[3]}")
        if key in self.issues:
            issue = self.issues[key]
            if path.endswith("/claim") and method == "POST":
                held = issue["claim"]
                if key in self.claim_conflicts or (held and not held["stale"] and held["session"] != body["session"]):
                    return 409, {"error": "claimed"}
                # Like the server: a renewal without a url keeps the held one.
                url = body.get("url") or (held or {}).get("url")
                issue["claim"] = {"member": ME, "session": body["session"], "label": body["label"], "url": url,
                                  "stale": False, "expires_at": int((time.time() + body["ttl_secs"]) * 1000)}
                self.add_event(f"{issue['workspace']}/{issue['key']}", "issue.claimed", actor=ME)
                if self.on_claim:
                    self.on_claim(issue)
                return 200, {"issue": issue}
            if path.endswith("/claim") and method == "DELETE":
                if self.on_release:
                    self.on_release(issue)
                issue["claim"] = None
                return 200, {"issue": issue}
            if path.endswith("/activity"):
                if self.activity_answer:
                    return self.activity_answer, {"error": "no reports here"}
                if method == "DELETE":
                    self.activity.pop(key, None)
                else:
                    self.activity[key] = body
                return 200, {}
            if path.endswith("/comments") and method == "POST":
                if self.comment_failures:
                    self.comment_failures -= 1
                    return 500, {"error": "the board is down"}
                self.add_event(f"{issue['workspace']}/{issue['key']}", "comment.created", actor=ME, **body)
                return 201, {"ok": True}
            if method == "GET" and path.count("/") == 3:
                return 200, {"issue": issue, "requests": self.asked.get(key, []), "history": [
                    e for e in self.events if (e["workspace"], e["issue_key"]) == (issue["workspace"], issue["key"])]}
        return 404, {"error": "not found"}


def wait_for(condition, timeout=SESSION_PROMPT_WAIT):
    end = time.time() + timeout
    while time.time() < end:
        if condition():
            return True
        time.sleep(0.05)
    return False


def complete_records(path):
    """The records of a JSON-lines log that another process appends to. A line with no newline yet is
    still being written: a later read gets it."""
    return [json.loads(line) for line in path.read_bytes().split(b"\n")[:-1]] if path.exists() else []


class CompleteRecordsTests(unittest.TestCase):
    def test_a_line_that_is_still_being_written_waits_for_its_newline(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = pathlib.Path(tmp) / "fake.log"
            self.assertEqual(complete_records(log), [])
            log.write_text('{"n": 1}\n{"n": "tw')
            self.assertEqual(complete_records(log), [{"n": 1}])
            with log.open("a") as f:
                f.write('o"}')  # whole JSON, but the line has not ended
            self.assertEqual(complete_records(log), [{"n": 1}])
            with log.open("a") as f:
                f.write("\n")
            self.assertEqual(complete_records(log), [{"n": 1}, {"n": "two"}])


def ended(pid):
    """Whether process ``pid`` is over: gone, or a zombie that nothing reaped yet."""
    state = subprocess.run(["ps", "-o", "stat=", "-p", str(int(pid))], capture_output=True, text=True).stdout.strip()
    return not state or state.startswith("Z")


class ZkAutoCase(unittest.TestCase):
    platform = "linux"  # what `install` and `uninstall` find themselves on, wherever the tests run

    def setUp(self):
        self.board = FakeBoard()
        self.root = pathlib.Path(tempfile.mkdtemp(prefix="zk-auto-test-")).resolve()
        self.bin = self.root / "bin"
        self.home = self.root / "home"
        self.fake_user_home = self.root / "user-home"
        self.folder = self.root / "zirkular-folder"
        for d in (self.bin, self.home, self.fake_user_home, self.folder):
            d.mkdir()
        for name, source in (("hermes", FAKE_HERMES), ("systemctl", FAKE_SYSTEMCTL), ("launchctl", FAKE_LAUNCHCTL)):
            (self.bin / name).write_text(source.replace("__PYTHON__", sys.executable))
            (self.bin / name).chmod(0o755)
        self.state_dir = self.home / "cache" / "zk-auto"
        self.sleepers = []
        self.spawned = []
        self.env = {k: v for k, v in os.environ.items()
                    if not k.startswith(("ZIRKULAR", "HERMES", "XDG_", "ZK_AUTO")) and k != "PATH"}
        self.env.update({"HOME": str(self.fake_user_home), "PATH": str(self.bin), "FAKE_HERMES_ROOT": str(self.root),
                         "FAKE_HERMES_PROFILE": PROFILE, "ZIRKULAR_URL": self.board.url, "ZIRKULAR_TOKEN": TOKEN})

    def tearDown(self):
        for p in self.sleepers:
            p.kill()
            p.wait()
        for pid in self.spawned:  # a detached `_run` leads its own process group
            try:
                os.killpg(pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):  # a Mac refuses it when all have ended
                pass
        self.board.stop()
        shutil.rmtree(self.root, ignore_errors=True)

    # -- helpers --
    def zk(self, *args, env=None):
        on = [] if args[0] not in ("install", "uninstall") else ["-c", ON_PLATFORM, self.platform]
        return subprocess.run([sys.executable, *on, str(ZK_AUTO), *args], capture_output=True, text=True,
                              env={**self.env, **(env or {})}, timeout=60)

    def once(self, *extra, env=None):
        run = self.zk("once", "--profile", PROFILE, *extra, env=env)
        self.assertEqual(run.returncode, 0, run.stderr + run.stdout)
        # `once` decides synchronously and logs "(pid N" for every turn it starts.
        run.pids = [int(pid) for pid in re.findall(r"\(pid (\d+)", run.stdout)]
        self.spawned.extend(run.pids)
        return run

    def shift(self, path, name, seconds=301):
        data = json.loads(path.read_text())
        for entry in data if isinstance(data, list) else [data]:
            if entry.get(name):
                entry[name] -= seconds
        path.write_text(json.dumps(data))

    def five_minutes(self):
        for path in self.state_dir.glob("*/*/stopped.json"):
            self.shift(path, "quiet")
        for path in self.state_dir.glob("*/*/pending.json"):
            self.shift(path, "seen")

    def settle(self, run):
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))), "a turn still runs")
        return run

    def transcript(self, sid, content, role="tool"):
        """A row of the session's transcript in state.db."""
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        con.execute("CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY, session_id TEXT, role TEXT, "
                    "content TEXT)")
        con.execute("INSERT INTO messages (session_id, role, content) VALUES (?, ?, ?)", (sid, role, content))
        con.commit()
        con.close()

    def hermes_calls(self):
        return complete_records(self.root / "argv.log")

    def chats(self):
        return [c for c in self.hermes_calls() if c.get("kind") == "chat"]

    def hold_for(self, seconds):
        """Set the profile's one-shot wait, as the fake `hermes config` keeps it."""
        (self.home / "settings.json").write_text(json.dumps({ONE_SHOT_WAIT: seconds}))

    def one_shot_wait(self):
        path = self.home / "settings.json"
        return json.loads(path.read_text())[ONE_SHOT_WAIT] if path.exists() else None

    def config_sets(self):
        return [c["argv"] for c in self.hermes_calls() if c.get("argv", [])[:2] == ["config", "set"]]

    def wait_chats(self, n):
        self.assertTrue(wait_for(lambda: len(self.chats()) >= n), f"expected {n} chat(s), got {self.chats()}")
        return self.chats()

    def add_project(self, slug, name, folders=()):
        path = self.home / "projects.json"
        items = json.loads(path.read_text()) if path.exists() else []
        path.write_text(json.dumps(items + [{"slug": slug, "name": name, "folders": [str(f) for f in folders]}]))

    def projects(self):
        return json.loads((self.home / "projects.json").read_text())

    def seed_session(self, sid, title, cwd=None, started=None, archived=0):
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        con.execute("CREATE TABLE IF NOT EXISTS sessions (id TEXT PRIMARY KEY, title TEXT, started_at REAL, "
                    "cwd TEXT, archived INTEGER DEFAULT 0)")
        con.execute("INSERT INTO sessions VALUES (?, ?, ?, ?, ?)",
                    (sid, title, started or int(time.time()) - 3600, str(cwd or self.folder), archived))
        con.commit()
        con.close()

    def session_rows(self, query):
        """Rows of state.db's sessions table; none while the fake hermes has not created it yet."""
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        try:
            return con.execute(query).fetchall()
        except sqlite3.OperationalError as e:
            if str(e) != "no such table: sessions":
                raise
            return []
        finally:
            con.close()

    def archived(self, sid):
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        try:
            return bool(con.execute("SELECT archived FROM sessions WHERE id = ?", (sid,)).fetchone()[0])
        finally:
            con.close()

    def first_claims(self):
        """The claims that start a run; the renewal that carries the session link has a url."""
        return [c for c in self.board.calls("POST", "/claim") if "url" not in c["body"]]

    def claim(self, key, label="zk-auto", prefix="", hours_left=24):
        """A claim as the server lists it; with no `hours_left` it has lapsed."""
        return {"member": ME, "session": f"hermes:{prefix}{key}", "label": label, "stale": hours_left <= 0,
                "expires_at": int((time.time() + hours_left * 3600) * 1000)}

    def run_lock(self, key):
        """The lock file of the runs of ``key``: by workspace and key, whatever its session is called."""
        return self.state_dir.joinpath(*split_ref(key)) / "run.lock"

    def live_run(self, key):
        """A process that holds the lock of a detached `_run` for ``key``: a turn is live."""
        lock = self.run_lock(key)
        lock.parent.mkdir(parents=True, exist_ok=True)
        with open(lock, "w") as held:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"], pass_fds=[held.fileno()])
        self.sleepers.append(p)
        return p


# The result record of a turn that a usage limit ended: the wording of Hermes's own copy, nothing else.
LIMIT_TEXT = ("Provider rate-limited every one of 3 attempts. Send /retry after that, or switch models with /model.\n\n"
              "Provider said: HTTP 429: upstream said: You've hit your spend limit \u00b7 your 5-hour limit resets 7:10pm.\n\n"
              "{reset}Your request was not processed. Send it again if you still want me to carry it out.")


def limit_record(reset="Limit resets at 19:10 (in 1h 01m).\n\n", **more):
    return {"type": "result", "session_id": "sess-x", "exit_code": 1, "text": LIMIT_TEXT.format(reset=reset),
            "tokens": {"input": 10, "output": 1}, "duration_ms": 5,
            "error": "HTTP 429: upstream said: You've hit your spend limit", **more}


def limit_env(reset="Limit resets at 19:10 (in 1h 01m).\n\n", **more):
    """The environment that makes the fake `hermes chat` fail on a usage limit."""
    return {"FAKE_HERMES_CHAT_EXIT": "1", "FAKE_HERMES_CHAT_RESULT": json.dumps(limit_record(reset, **more))}


class StartTests(ZkAutoCase):
    def test_claims_before_starting_and_skips_an_issue_someone_else_claimed_first(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        self.board.claim_conflicts.add("ZIR-1")
        run = self.once()
        chats = self.wait_chats(1)
        self.assertEqual([c["title"] for c in chats], [None])
        claims = self.first_claims()
        self.assertEqual([c["path"] for c in claims], ["/api/issues/ZIR-1/claim", "/api/issues/ZIR-2/claim"])
        self.assertEqual(claims[1]["body"]["session"], f"hermes:{named('ZIR-2')}")
        self.assertEqual(claims[1]["body"]["label"], "zk-auto")
        self.assertLess(claims[1]["ts"], chats[0]["ts"])
        self.assertIn("ZIR-2", chats[0]["prompt"])
        self.assertEqual(len(run.pids), 1)  # ZIR-1 never started

    def test_issues_of_two_projects_go_to_two_hermes_projects(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.board.add_issue("BLD-1")
        run = self.once()
        self.assertEqual(len(run.pids), 2)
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
        log = self.state_dir / named("BLD-1") / "harness.log"
        self.assertTrue(wait_for(lambda: log.exists() and "will show under Home" in log.read_text()))

    def test_hermes_project_is_matched_by_name_ignoring_case_and_punctuation(self):
        self.add_project("building-admin", "BUILDING admin", [self.folder])
        self.board.add_issue("BLD-1")
        self.once()
        self.assertEqual(self.wait_chats(1)[0]["workdir"], str(self.folder))
        self.assertEqual(len(self.projects()), 1)

    def test_a_new_session_is_titled_with_its_workspace_and_issue_key(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        self.once()
        self.wait_chats(1)
        self.assertTrue(wait_for(lambda: self.session_rows("SELECT title FROM sessions") == [(named("ZIR-1"),)]))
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
        self.assertEqual(renewal["body"], {"session": f"hermes:{named('ZIR-1')}", "label": "zk-auto", "ttl_secs": 24 * 3600,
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
        run = self.once("--max-running", "1")
        self.wait_chats(1)
        self.assertEqual(len(run.pids), 1)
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
        self.assertEqual(self.board.calls("POST", "/claim")[0]["body"]["session"], f"hermes:t-{named('ZIR-1')}")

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

    def test_a_turn_that_needs_a_person_keeps_the_claim_asks_once_and_holds_comments(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1", creator_id=HUMAN)
        said = "Input required; detached."
        self.once(env={"FAKE_HERMES_OPEN_TURN": "1", "FAKE_HERMES_CHAT_EXIT": "3",
                       "FAKE_HERMES_CHAT_RESULT": json.dumps({"type": "result", "error": said})})
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned)) and self.board.calls("POST", "/comments")))
        [comment] = [c["body"]["body"] for c in self.board.calls("POST", "/comments")]
        url = self.board.issues["ZIR-1"]["claim"]["url"]
        for part in (f"@{{{HUMAN}}}", f"`{named('ZIR-1')}`", "Hermes", said, "**Open** next to the claim",
                     "keeps the claim"):
            self.assertIn(part, comment)
        self.assertNotIn(url, comment)  # no link a comment can follow: Open on the claim has it
        self.assertTrue(url.startswith("hermes://open/sess-"))
        self.assertFalse((self.state_dir / named("ZIR-1") / "failed.json").exists())

        self.board.add_event("ZIR-1", "comment.created", body="Approved, go on")
        self.assertEqual(self.once().pids, [])
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        with con:
            con.execute("UPDATE session_admissions SET status = 'terminal'")
        con.close()
        self.assertEqual(len(self.once().pids), 1)
        self.assertIn("Approved, go on", self.wait_chats(2)[1]["prompt"])
        self.assertEqual(len(self.board.calls("POST", "/comments")), 1)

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


class WorkspaceTests(ZkAutoCase):
    """One watcher for an agent in two workspaces that both have a T-1."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.projects = [{"key": "T", "name": "Zirkular", "workspace": slug} for slug in (FIRST, "home")]
        self.board.workspaces = [FIRST, "home"]

    def by_workspace(self, chats):
        return {("home" if "workspace home" in c["prompt"] else FIRST): c for c in chats}

    def issue_calls(self):
        return [r for r in self.board.requests if r["path"].startswith("/api/issues/")]

    def titles(self):
        return sorted(t for (t,) in self.session_rows("SELECT title FROM sessions WHERE title IS NOT NULL"))

    def baseline(self):
        """The first pass only records the end of the feed."""
        self.once()

    def test_the_same_key_in_two_workspaces_gets_a_claim_a_session_and_a_link_each(self):
        self.board.add_issue("zirkular/T-1")
        self.board.add_issue("home/T-1")
        run = self.once("--max-running", "2")
        self.assertEqual(len(run.pids), 2, run.stdout)
        chats = self.by_workspace(self.wait_chats(2))
        self.assertEqual(sorted((c["workspace"], c["body"]["session"]) for c in self.first_claims()),
                         [("home", "hermes:home/T-1"), (FIRST, "hermes:zirkular/T-1")])
        for slug, chat in chats.items():
            with self.subTest(slug):
                self.assertIn(f"T-1 in workspace {slug}", chat["prompt"])
                self.assertIn(f'workspace: "{slug}"', chat["prompt"])
                self.assertIn(f"Link: {self.board.url}/{slug}/issue/T-1", chat["prompt"])
                self.assertIn(f"session `hermes:{slug}/T-1`", chat["prompt"])
                self.assertIn(f"?workspace={slug}", chat["prompt"])
        self.assertTrue(wait_for(lambda: self.titles() == ["home/T-1", "zirkular/T-1"]), self.titles())
        self.assertTrue(wait_for(lambda: all((self.board.issues[r]["claim"] or {}).get("url")
                                             for r in ("T-1", "home/T-1"))))
        self.assertEqual({r["workspace"] for r in self.issue_calls()}, {FIRST, "home"})

    def test_one_workspace_names_it_on_every_call_and_leaves_the_prompt_as_it_was(self):
        self.board.workspaces = [FIRST]
        self.board.projects = [{"key": "T", "name": "Zirkular"}]
        self.board.add_issue("T-1")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertTrue(wait_for(lambda: (self.board.issues["T-1"]["claim"] or {}).get("url")))
        self.assertTrue(chat["prompt"].startswith("Zirkular issue T-1 is assigned to you"), chat["prompt"][:80])
        self.assertEqual({r["workspace"] for r in self.issue_calls()}, {FIRST})

    def test_an_event_wakes_the_session_of_the_workspace_it_happened_in(self):
        for slug in (FIRST, "home"):
            self.seed_session(f"sess-{slug}", f"{slug}/T-1")
            self.board.add_issue(f"{slug}/T-1", status="in_progress", claim=self.claim(f"{slug}/T-1"))
        self.baseline()
        self.board.add_event("home/T-1", "comment.created", body="only at home")
        run = self.once()
        self.assertEqual(len(run.pids), 1, run.stdout)
        chat = self.wait_chats(1)[0]
        self.assertEqual(chat["title"], "home/T-1")
        self.assertIn("only at home", chat["prompt"])
        self.assertIn("T-1 in workspace home", chat["prompt"])

    def test_a_claim_and_a_session_from_before_workspaces_are_its_own(self):
        self.seed_session("sess-old", "T-1")
        self.board.add_issue("T-1", status="in_progress", claim=self.claim("T-1"))
        self.baseline()
        self.board.add_event("T-1", "comment.created", body="carry on")
        run = self.once()
        self.assertEqual(len(run.pids), 1, run.stdout)
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["resume"], chat["title"]), (True, "T-1"))
        self.assertIn("session `hermes:T-1`", chat["prompt"])
        renewed = lambda: self.board.calls("POST", "/claim")
        self.assertTrue(wait_for(lambda: renewed()), "the claim never got its link")
        self.assertEqual([(r["workspace"], r["body"]["session"]) for r in renewed()], [(FIRST, "hermes:T-1")])
        self.assertEqual(self.titles(), ["T-1"])

    def test_a_failed_turn_releases_a_claim_from_before_workspaces(self):
        self.seed_session("sess-old", "T-1")
        self.board.add_issue("T-1", status="in_progress", claim=self.claim("T-1"))
        self.baseline()
        self.board.add_event("T-1", "comment.created", body="carry on")
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "1"})
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/comments")))
        self.assertEqual([r["workspace"] for r in self.board.calls("DELETE", "/claim")], [FIRST])

    def test_a_failure_series_stays_with_a_folder_from_before_workspaces(self):
        self.board.add_issue("T-1", claim=self.claim("T-1"))
        self.baseline()
        self.board.add_event("T-1", "comment.created", body="carry on")
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "1"})
        failed = self.state_dir / "T-1" / "failed.json"
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned)) and failed.exists()))
        failed.write_text(json.dumps({**json.loads(failed.read_text()), "until": time.time() - 1}))
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "1"})
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))))
        self.assertEqual(json.loads(failed.read_text())["attempt"], 2)
        self.assertEqual(len(self.board.calls("POST", "/comments")), 1)

    def test_a_new_start_of_an_issue_with_an_old_session_resumes_it_and_claims_the_new_way(self):
        self.seed_session("sess-old", "T-1")
        self.board.add_issue("T-1")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertEqual((chat["resume"], chat["title"]), (True, "T-1"))
        self.assertEqual([c["body"]["session"] for c in self.first_claims()], ["hermes:zirkular/T-1"])
        self.assertTrue(wait_for(lambda: (self.board.issues["T-1"]["claim"] or {}).get("url")))
        self.assertEqual(self.titles(), ["T-1"])

    def test_an_old_session_is_only_of_the_workspace_that_was_first(self):
        self.seed_session("sess-old", "T-1")
        self.board.add_issue("home/T-1")
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertEqual(chat["resume"], False)
        self.assertTrue(wait_for(lambda: self.titles() == ["T-1", "home/T-1"]), self.titles())

    def test_leaving_the_first_workspace_never_hands_its_old_sessions_to_another(self):
        self.seed_session("sess-old", "T-1")
        self.baseline()
        self.board.workspaces = ["home"]
        self.board.projects = [{"key": "T", "name": "Zirkular", "workspace": "home"}]
        self.board.add_issue("home/T-1")
        self.once()
        self.assertEqual(self.wait_chats(1)[0]["resume"], False)

    def test_a_done_issue_archives_only_the_session_of_its_own_workspace(self):
        self.seed_session("sess-old", "T-1", started=int(time.time()) - 7200)
        self.seed_session("sess-home", "home/T-1")
        self.board.add_issue("zirkular/T-1", status="in_review")
        self.board.add_issue("home/T-1", status="done")
        self.once()
        self.assertEqual((self.archived("sess-home"), self.archived("sess-old")), (True, False))
        self.board.issues["T-1"]["status"] = "done"
        self.once()
        self.assertTrue(self.archived("sess-old"))

    def test_a_mention_in_the_second_workspace_is_answered_there(self):
        self.seed_session("sess-first", "T-1")
        self.board.add_issue("zirkular/T-1", status="in_review")
        self.board.add_issue("home/T-1", status="in_review")
        self.baseline()
        self.board.add_event("home/T-1", "comment.created", body="@agent look", mentions=[ME], id="c_1")
        run = self.once()
        self.assertEqual(len(run.pids), 1, run.stdout)
        chat = self.wait_chats(1)[0]
        self.assertEqual(chat["resume"], False)
        self.assertIn("T-1 in workspace home", chat["prompt"])
        self.assertIn("?workspace=home", chat["prompt"])
        self.assertIn(f"`{self.board.url}/skill.md`", chat["prompt"])
        self.assertTrue(wait_for(lambda: "home/T-1" in self.titles()), self.titles())

    def test_a_turn_stopped_by_a_usage_limit_runs_again_in_its_workspace(self):
        self.board.add_issue("home/T-1")
        self.once(env=limit_env())
        limit_file = self.state_dir / "limit.json"
        retry = self.state_dir / "home" / "T-1" / "retry.json"
        self.assertTrue(wait_for(lambda: retry.is_file() and limit_file.is_file()))
        limit_file.write_text(json.dumps({**json.loads(limit_file.read_text()), "until": time.time() - 1}))
        run = self.once()
        self.assertEqual(len(run.pids), 1, run.stdout)
        again = self.wait_chats(2)[1]
        self.assertEqual(again["title"], "home/T-1")
        self.assertIn("T-1 in workspace home", again["prompt"])

    def test_the_project_option_works_with_two_workspaces(self):
        self.board.add_issue("home/T-1")
        self.board.add_issue("zirkular/ZIR-1")
        run = self.once("--project", "T")
        self.assertEqual(len(run.pids), 1, run.stdout)
        self.assertEqual([(c["workspace"], c["path"]) for c in self.first_claims()], [("home", "/api/issues/T-1/claim")])

    def test_a_project_key_that_no_workspace_has_fails_and_names_both(self):
        self.board.add_issue("home/T-1")
        run = self.zk("once", "--profile", PROFILE, "--project", "NOPE")
        self.assertEqual(run.returncode, 4, run.stdout + run.stderr)
        self.assertIn("NOPE", run.stderr)
        self.assertIn(f"{FIRST}, home", run.stderr)
        self.assertEqual(self.first_claims(), [])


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
        return (self.state_dir / named(key) / "zk-auto.log").read_text()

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
        self.assertNotIn("complexity=", (self.state_dir / "ZIR-1" / "zk-auto.log").read_text())

    def test_the_start_prompt_does_not_carry_the_complexity(self):
        chat = self.start(complexity="deep")
        self.assertNotIn("deep", chat["prompt"])
        self.assertNotIn("complexity", chat["prompt"])

    def test_the_start_prompt_says_where_to_read_the_skill_with_and_without_mcp_resources(self):
        prompt = self.start()["prompt"]
        self.assertIn("`skill://zirkular/SKILL.md`", prompt)
        self.assertIn(f"`{self.board.url}/skill.md`", prompt)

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
        self.assertIn("`skill://zirkular/SKILL.md`", chat["prompt"])
        self.assertIn(f"`{self.board.url}/skill.md`", chat["prompt"])
        self.assertIn("move it to `in_progress`", chat["prompt"])
        self.assertEqual(self.once().pids, [])  # delivered once
        self.assertEqual(len(self.chats()), 1)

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

    def test_a_wake_waits_for_a_free_slot(self):
        self.board.add_issue("ZIR-3", status="in_progress", claim=self.claim("ZIR-3"))
        self.live_run("ZIR-3")  # takes the only slot
        self.board.add_event("ZIR-2", "comment.created", actor=AGENT, body="One more thing")
        status = self.zk("status", "--profile", PROFILE, "--max-running", "1")
        self.assertIn(f"queued wake {named('ZIR-2')}:", status.stdout)
        run = self.once("--max-running", "1")
        self.assertEqual(run.pids, [])
        self.assertIn(f"waiting for a free slot (limit 1): wake {named('ZIR-2')}", run.stdout)

    def test_events_wait_while_a_turn_of_that_session_is_live(self):
        run = self.live_run("ZIR-2")
        self.board.add_event("ZIR-2", "comment.created", body="One more thing")
        self.assertEqual(self.once().pids, [])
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
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.chats(), [])


class ClaimRenewalTests(ZkAutoCase):
    """A session that waits on a person keeps its claim, however long they take to answer."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.once()  # the first pass only records the end of the feed

    def waiting_on_a_person(self, key="ZIR-2", status="in_review", hours_left=0, **claim):
        self.seed_session(f"sess-{key}", key, cwd=self.folder)
        self.board.add_issue(key, status=status, claim={**self.claim(key, hours_left=hours_left), **claim})

    def renewals(self):
        """The paths of the claim POSTs that are not the one that adds the session link."""
        return [c["path"].split("/")[3] for c in self.first_claims()]

    def test_a_comment_after_the_claim_lapsed_still_wakes_the_session(self):
        for n, status in enumerate(("in_progress", "waiting", "in_review"), 1):
            self.waiting_on_a_person(f"ZIR-{n}", status)
            self.board.add_event(f"ZIR-{n}", "comment.created", body=f"Answer {n}")
        self.once("--max-running", "3")
        chats = self.wait_chats(3)
        self.assertEqual(sorted(c["title"] for c in chats), ["ZIR-1", "ZIR-2", "ZIR-3"])
        self.assertEqual(sorted(self.renewals()), ["ZIR-1", "ZIR-2", "ZIR-3"])
        self.assertEqual([i["claim"]["stale"] for i in self.board.issues.values()], [False] * 3)

    def test_a_claim_is_renewed_at_half_its_ttl_and_a_renewal_alone_starts_no_turn(self):
        self.waiting_on_a_person(hours_left=13)
        self.once()
        self.assertEqual(self.renewals(), [])
        self.board.issues["ZIR-2"]["claim"]["expires_at"] = int((time.time() + 11 * 3600) * 1000)
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.once().pids, [])
        self.assertEqual([c["body"] for c in self.board.calls("POST", "/claim")],
                         [{"session": "hermes:ZIR-2", "label": "zk-auto", "ttl_secs": 24 * 3600}])
        self.assertEqual(self.chats(), [])

    def test_a_paused_issue_keeps_its_claim(self):
        self.waiting_on_a_person()
        self.board.issues["ZIR-2"]["paused_at"] = 1
        self.once()
        self.assertEqual(self.renewals(), ["ZIR-2"])

    def test_a_lapsed_claim_in_todo_starts_the_issue_once_and_does_not_wake_it_too(self):
        self.waiting_on_a_person(status="todo")
        self.board.add_event("ZIR-2", "comment.created", body="Go on")
        self.assertEqual(len(self.once().pids), 1)
        self.wait_chats(1)
        self.assertEqual(self.renewals(), ["ZIR-2"])  # the claim of the start
        self.assertFalse((self.state_dir / "ZIR-2" / "pending.json").exists())

    def test_claims_that_are_not_renewed(self):
        self.waiting_on_a_person("ZIR-1", "backlog", hours_left=1)
        self.waiting_on_a_person("ZIR-2", "todo", hours_left=1)
        self.waiting_on_a_person("ZIR-3", member=OTHER)
        self.waiting_on_a_person("ZIR-4", session="chat:somewhere")
        self.waiting_on_a_person("ZIR-5", label="by-hand")
        self.waiting_on_a_person("ZIR-6", "backlog")
        for n in (3, 4, 5, 6):
            self.board.add_event(f"ZIR-{n}", "comment.created", body="not a wake")
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_status_shows_the_wake_of_a_lapsed_claim_and_posts_nothing(self):
        self.waiting_on_a_person()
        self.board.add_event("ZIR-2", "comment.created", body="Ship it")
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("would wake zirkular/ZIR-2:", run.stdout)
        self.assertIn("Ship it", run.stdout)
        self.assertEqual([r for r in self.board.requests if r["method"] != "GET"], [])

    def test_a_refused_renewal_is_logged_and_the_pass_goes_on_without_that_wake(self):
        self.waiting_on_a_person("ZIR-1")
        self.waiting_on_a_person("ZIR-2")
        for key in ("ZIR-1", "ZIR-2"):
            self.board.add_event(key, "comment.created", body=f"For {key}")
        self.board.claim_conflicts.add("ZIR-1")
        run = self.once()
        self.assertIn("zirkular/ZIR-1: could not renew the claim: ", run.stdout)
        self.assertEqual([c["title"] for c in self.wait_chats(1)], ["ZIR-2"])
        self.assertEqual(len(run.pids), 1)  # a session without its claim is not told it has one
        self.board.claim_conflicts.clear()
        self.once()
        self.assertIn("For ZIR-1", self.wait_chats(2)[1]["prompt"])  # nothing was lost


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
        log = self.state_dir / named(key) / "zk-auto.log"
        n = len(self.chats())
        self.assertTrue(wait_for(lambda: log.exists() and log.read_text().count("exited 0") >= n))
        con = sqlite3.connect(self.home / "state.db", timeout=SESSION_PROMPT_WAIT)
        self.assertTrue(wait_for(lambda: (named(key),) in con.execute("SELECT title FROM sessions").fetchall()))
        con.close()

    def test_a_mention_on_an_unclaimed_issue_starts_the_session_without_claiming(self):
        self.mention()
        self.once()
        chat = self.wait_chats(1)[0]
        self.assertFalse(chat["resume"])
        self.assertEqual(chat["workdir"], str(self.folder))
        for text in ("ZIR-4", "Alex mentioned you in comment c_1", "can you check this?", "`reply_to`"):
            self.assertIn(text, chat["prompt"])

    def test_a_mention_turn_that_fails_says_so_on_the_issue_without_a_claim(self):
        self.mention()
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "3"})
        self.assertTrue(wait_for(lambda: self.board.calls("POST", "/comments")))
        body = self.board.calls("POST", "/comments")[0]["body"]["body"]
        for text in ("could not answer", f"`{named('ZIR-4')}`", "exit 3", "harness.log"):
            self.assertIn(text, body)
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_a_mention_turn_that_fails_holds_back_no_start(self):
        self.mention()
        run = self.once(env={"FAKE_HERMES_CHAT_EXIT": "3"})
        self.assertTrue(wait_for(lambda: all(map(ended, run.pids))))
        self.assertEqual(len(self.once().pids), 0)
        self.assertEqual(list(self.state_dir.rglob("failed.json")), [])

    def test_the_next_mention_resumes_the_session_of_that_issue(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.mention(cid="c_2")
        self.once()
        second = self.wait_chats(2)[1]
        self.assertTrue(second["resume"])
        self.assertEqual(second["title"], named("ZIR-4"))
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
        self.assertEqual(self.once().pids, [])
        self.assertEqual(len(self.chats()), 1)

    def test_an_issue_the_agent_claimed_with_another_session_is_left_alone(self):
        self.board.add_issue("ZIR-5", status="in_progress",
                             claim={**self.claim("ZIR-5"), "session": "chat:somewhere", "label": "PM chat"})
        self.mention("ZIR-5")
        run = self.once()
        self.assertEqual(run.pids, [])
        self.assertEqual(self.chats(), [])
        self.assertIn("ZIR-5", run.stderr + run.stdout)
        self.assertFalse((self.state_dir / named("ZIR-5") / "pending.json").exists())

    def test_an_issue_claimed_by_another_member_still_gets_an_answer_and_no_claim(self):
        self.board.add_issue("ZIR-7", status="in_progress",
                             claim={**self.claim("ZIR-7"), "member": OTHER, "session": "chat:sam", "label": "Sam"})
        self.mention("ZIR-7")
        self.once()
        self.wait_chats(1)
        log = self.state_dir / named("ZIR-7") / "zk-auto.log"
        self.assertTrue(wait_for(lambda: log.exists() and "exited" in log.read_text()))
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
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.chats(), [])
        self.assertFalse((self.state_dir / named("ZIR-4") / "pending.json").exists())

    def test_mention_turns_take_no_slot_and_a_live_one_does_not_hold_back_a_start(self):
        self.board.add_issue("ZIR-8", status="todo")
        self.live_run("ZIR-9")
        self.board.add_issue("ZIR-9", status="in_progress")
        self.mention("ZIR-4")
        self.mention("ZIR-7", cid="c_2")
        self.board.add_issue("ZIR-7", status="in_progress")
        run = self.once("--max-running", "1")
        self.assertEqual(len(run.pids), 3)
        chats = self.wait_chats(3)
        self.assertEqual(sorted(("ZIR-8" if "ZIR-8" in c["prompt"] else "ZIR-4" if "ZIR-4" in c["prompt"] else "ZIR-7")
                                for c in chats), ["ZIR-4", "ZIR-7", "ZIR-8"])
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-8/claim"])

    def test_a_mention_during_a_live_turn_waits_in_pending_and_goes_out_after_it(self):
        run = self.live_run(named("ZIR-4"))
        self.mention()
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.chats(), [])
        self.assertTrue((self.state_dir / named("ZIR-4") / "pending.json").exists())
        run.kill()
        run.wait()
        self.once()
        self.assertIn("comment c_1", self.wait_chats(1)[0]["prompt"])
        self.assertFalse((self.state_dir / named("ZIR-4") / "pending.json").exists())

    def test_a_later_start_of_the_issue_resumes_the_session_the_mention_made(self):
        self.mention()
        self.once()
        self.wait_chats(1)
        self.turn_ended()
        self.board.issues["ZIR-4"]["status"] = "todo"
        self.once()
        second = self.wait_chats(2)[1]
        self.assertTrue(second["resume"])
        self.assertEqual(second["title"], named("ZIR-4"))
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
        self.assertIn(f"would answer mention {named('ZIR-4')} (by Alex)", run.stdout)
        self.assertEqual(self.chats(), [])
        self.assertFalse((self.state_dir / named("ZIR-4") / "pending.json").exists())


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
        self.once()
        self.assertTrue(self.archived("sess-5"))

    def pending(self, mention=False):
        """Write ZIR-5's pending.json as the feed pass does."""
        entry = {"seq": 1, "line": "Alex edited the description"}
        if mention:
            entry = {"seq": 1, "line": "Alex mentioned you in comment c_1", "mention": True, "by": "Alex",
                     "workspace": FIRST}
        path = self.state_dir / "ZIR-5" / "pending.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps([entry]))
        return path

    def limit_wait(self, seconds):
        self.state_dir.mkdir(parents=True, exist_ok=True)
        (self.state_dir / "limit.json").write_text(json.dumps({"until": time.time() + seconds, "attempt": 1}))

    def test_events_nothing_can_deliver_are_dropped_when_the_session_is_archived(self):
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        path = self.pending()
        run = self.once()
        self.assertTrue(self.archived("sess-5"))
        self.assertFalse(path.exists())
        self.assertIn(f"{FIRST}/ZIR-5: issue is Done; dropped 1 event(s) nothing can deliver", run.stdout)

    def test_dead_events_stay_while_the_session_is_not_archived(self):
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        path = self.pending()
        self.live_run("ZIR-5")
        self.once()
        self.assertFalse(self.archived("sess-5"))
        self.assertTrue(path.exists())

    def test_status_lists_dead_events_as_archivable_and_keeps_them(self):
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        path = self.pending()
        before = path.read_text()
        status = self.zk("status", "--profile", PROFILE)
        self.assertRegex(status.stdout, rf"would archive +{FIRST}/ZIR-5")
        self.assertEqual(path.read_text(), before)
        self.assertFalse(self.archived("sess-5"))

    def test_a_mention_on_a_done_issue_is_answered_before_the_session_is_archived(self):
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        path = self.pending(mention=True)
        self.limit_wait(3600)  # nothing answers now
        self.once()
        self.assertFalse(self.archived("sess-5"))
        self.assertTrue(path.exists())
        self.limit_wait(-1)
        run = self.once()
        self.assertFalse(self.archived("sess-5"), "the turn that answers was only just started")
        self.assertIn("mentioned you", self.wait_chats(1)[0]["prompt"])
        self.assertTrue(wait_for(lambda: ended(run.pids[0])))
        self.once()
        self.assertTrue(self.archived("sess-5"))

    def test_events_on_a_done_issue_that_is_still_claimed_wake_it_before_it_is_archived(self):
        self.board.add_issue("ZIR-5", status="done", claim=self.claim("ZIR-5"))
        self.seed_session("sess-5", "ZIR-5", cwd=self.folder)
        path = self.pending()
        self.limit_wait(3600)
        self.once()
        self.assertFalse(self.archived("sess-5"))
        self.assertTrue(path.exists())
        self.limit_wait(-1)
        run = self.once()
        self.assertFalse(self.archived("sess-5"), "the turn that was woken was only just started")
        self.assertIn("edited the description", self.wait_chats(1)[0]["prompt"])
        self.assertTrue(wait_for(lambda: ended(run.pids[0])))
        self.once()
        self.assertTrue(self.archived("sess-5"))

    def test_a_reopened_issue_titles_its_new_session_and_later_wakes_resume_that_one(self):
        title = named("ZIR-5")
        self.seed_session("sess-old-5", title, cwd=self.folder)
        self.once()
        self.assertTrue(self.archived("sess-old-5"))
        self.board.issues["ZIR-5"]["status"] = "todo"  # reopened
        self.once()
        self.assertFalse(self.wait_chats(1)[0]["resume"])
        live = lambda: self.session_rows(f"SELECT id FROM sessions WHERE title = '{title}' AND archived = 0")
        self.assertTrue(wait_for(lambda: len(live()) == 1), self.session_rows("SELECT * FROM sessions"))
        self.assertEqual(self.session_rows("SELECT title FROM sessions WHERE id = 'sess-old-5'"),
                         [(f"{title} (archived ss-old-5)",)])
        log = (self.state_dir / title / "harness.log").read_text()
        self.assertIn(f"renamed archived session sess-old-5 '{title}' to '{title} (archived ss-old-5)'", log)
        self.assertTrue(wait_for(lambda: "exited 0" in (self.state_dir / title / "zk-auto.log").read_text()))
        self.board.add_event("ZIR-5", "comment.created", body="More")
        self.once()
        self.assertTrue(self.wait_chats(2)[1]["resume"])
        self.assertIn(f"resuming session {live()[0][0]} ", (self.state_dir / title / "zk-auto.log").read_text())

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


class UsageLimitTests(ZkAutoCase):
    """A turn that a usage limit ended keeps its claim; the profile waits, then the turn runs again.
    Time is not slept: a test ends the wait by moving `until` in limit.json into the past."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])

    def settle(self, run):
        for pid in run.pids:
            self.assertTrue(wait_for(lambda: ended(pid)), f"run {pid} did not end")
        return run

    def hit(self, key="ZIR-1", *extra, env=None, **issue):
        """Start ``key`` (a new issue unless it exists) on a turn that hits the usage limit."""
        if key not in self.board.issues:
            self.board.add_issue(key, **issue)
        return self.settle(self.once(*extra, env=env or limit_env()))

    def limit(self):
        return json.loads((self.state_dir / "limit.json").read_text())

    def end_wait(self):
        limit = self.limit()
        limit["until"] = time.time() - 1
        (self.state_dir / "limit.json").write_text(json.dumps(limit))

    def retry_file(self, key="ZIR-1"):
        return self.state_dir / named(key) / "retry.json"

    def comments(self, key="ZIR-1"):
        return [c["body"]["body"] for c in self.board.calls("POST", "/comments") if c["path"] == f"/api/issues/{key}/comments"]

    def renewals(self, key="ZIR-1"):
        return [c for c in self.board.calls("POST", "/claim") if c["path"] == f"/api/issues/{key}/claim"]

    def log_text(self, key="ZIR-1"):
        return (self.state_dir / named(key) / "zk-auto.log").read_text()

    def test_a_limit_keeps_the_claim_and_comments_once(self):
        started = time.time()
        self.hit()
        self.assertEqual(self.board.issues["ZIR-1"]["claim"]["session"], f"hermes:{named('ZIR-1')}")
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        comments = self.comments()
        self.assertEqual(len(comments), 1)
        self.assertRegex(comments[0], r"^Usage limit reached \(resets (?:\d{4}-\d\d-\d\d )?\d\d:\d\d\)\. "
                                      r"zk-auto keeps the claim and runs this turn again then\.$")
        limit = self.limit()
        self.assertEqual((limit["attempt"], limit["key"]), (1, named("ZIR-1")))
        self.assertAlmostEqual(limit["until"], started + 3660, delta=120)  # "in 1h 01m"
        self.assertEqual(json.loads(self.retry_file().read_text()), {"prompt": "retry-prompt.md", "claimed": True, "workspace": FIRST})
        self.assertEqual((self.state_dir / named("ZIR-1") / "retry-prompt.md").read_text(),
                         (self.state_dir / named("ZIR-1") / "prompt.md").read_text())
        self.assertIn("usage limit reached", self.log_text())

    def test_nothing_starts_wakes_or_answers_during_the_wait_and_events_pile_up(self):
        self.hit()
        self.board.add_issue("ZIR-2")
        self.board.add_issue("ZIR-3", status="in_progress")
        self.board.add_event("ZIR-1", "comment.created", body="Use the second quote")
        self.board.add_event("ZIR-3", "comment.created", id="c_1", body="@m_agent look", mentions=[ME])
        run = self.once()
        self.assertEqual(run.pids, [])
        self.assertEqual(len(self.chats()), 1)
        self.assertEqual(self.renewals("ZIR-2"), [])  # ZIR-2 was not claimed
        self.assertIn("Use the second quote", (self.state_dir / named("ZIR-1") / "pending.json").read_text())
        self.assertIn("look", (self.state_dir / named("ZIR-3") / "pending.json").read_text())
        self.assertNotIn("waiting for a free slot", run.stdout)

    def test_the_claim_is_renewed_once_while_many_passes_wait_and_again_when_it_nears_its_end(self):
        self.hit()
        before = len(self.renewals())
        for _ in range(3):
            self.once()
        self.assertEqual(len(self.renewals()), before)  # 24 h left: no renewal, no event on the issue
        self.board.issues["ZIR-1"]["claim"]["expires_at"] = int((time.time() + 11 * 3600) * 1000)
        self.once()
        self.once()
        renewals = self.renewals()[before:]
        self.assertEqual([r["body"] for r in renewals], [{"session": f"hermes:{named('ZIR-1')}", "label": "zk-auto", "ttl_secs": 24 * 3600}])
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])

    def test_the_turn_runs_again_after_the_wait_first_and_with_the_events_that_came_in(self):
        self.hit()
        self.board.add_issue("ZIR-2")
        self.board.add_event("ZIR-1", "comment.created", body="Use the second quote")
        self.once("--max-running", "1")
        self.end_wait()
        run = self.once("--max-running", "1")
        self.assertIn("usage limit wait is over", run.stdout)
        self.assertEqual(len(run.pids), 1)  # the slot went to the saved turn: ZIR-2 does not start yet
        again = self.wait_chats(2)[1]
        self.assertTrue(again["resume"])
        self.assertEqual(again["title"], named("ZIR-1"))
        first = self.chats()[0]["prompt"]
        self.assertTrue(again["prompt"].startswith(first))
        self.assertIn("zk-auto runs this turn again", again["prompt"])
        self.assertIn('- Alex commented: "Use the second quote"', again["prompt"])
        self.assertFalse(self.retry_file().exists())
        self.assertFalse((self.state_dir / named("ZIR-1") / "pending.json").exists())
        self.assertEqual(self.renewals("ZIR-2"), [])
        self.settle(run)
        self.once("--max-running", "1")  # the saved turn ended well: the wait is closed, ZIR-2 starts
        self.assertFalse((self.state_dir / "limit.json").exists())
        self.assertEqual(len(self.renewals("ZIR-2")), 1)
        self.assertEqual(len(self.comments()), 1)

    def test_a_saved_turn_with_a_claim_waits_for_a_free_slot(self):
        self.hit()
        self.end_wait()
        self.board.add_issue("ZIR-3", status="in_progress", claim=self.claim("ZIR-3"))
        self.live_run("ZIR-3")  # takes the only slot
        status = self.zk("status", "--profile", PROFILE, "--max-running", "1")
        self.assertIn(f"retry {named('ZIR-1')}: queued (limit)", status.stdout)
        run = self.once("--max-running", "1")
        self.assertEqual(run.pids, [])
        self.assertIn(f"waiting for a free slot (limit 1): retry {named('ZIR-1')}", run.stdout)
        self.assertTrue(self.retry_file().exists())

    def test_a_second_limit_extends_the_wait_and_says_nothing_new(self):
        started = time.time()
        self.hit(env=limit_env(""))
        self.assertEqual(self.comments()[0], "Usage limit reached. zk-auto keeps the claim and tries again in 15 min.")
        self.assertAlmostEqual(self.limit()["until"], started + 900, delta=120)
        self.end_wait()
        self.settle(self.once(env=limit_env("")))
        limit = self.limit()
        self.assertEqual(limit["attempt"], 2)
        self.assertAlmostEqual(limit["until"], time.time() + 1800, delta=120)
        self.assertEqual(len(self.comments()), 1)
        self.assertEqual(len(self.chats()), 2)
        self.assertTrue(self.chats()[1]["resume"])
        self.assertTrue(self.retry_file().exists())
        self.assertIn("usage limit reached again", self.log_text())
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        self.assertEqual(self.once().pids, [])  # waiting again

    def test_a_mention_turn_waits_instead_of_posting_could_not_answer(self):
        self.board.add_issue("ZIR-4", status="in_progress")
        self.once()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="@m_agent can you check?", mentions=[ME])
        self.settle(self.once(env=limit_env()))
        comments = self.comments("ZIR-4")
        self.assertEqual(len(comments), 1)
        self.assertRegex(comments[0], r"^Usage limit reached \(resets (?:\d{4}-\d\d-\d\d )?\d\d:\d\d\)\. zk-auto runs this turn again then\.$")
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        self.assertEqual(json.loads(self.retry_file("ZIR-4").read_text())["claimed"], False)
        self.board.add_event("ZIR-4", "comment.created", id="c_2", body="@m_agent and this?", mentions=[ME])
        self.assertEqual(self.once().pids, [])
        self.end_wait()
        self.once()
        again = self.wait_chats(2)[1]
        self.assertIn("comment c_1", again["prompt"])
        self.assertIn("comment c_2", again["prompt"])
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(len(self.comments("ZIR-4")), 1)

    def test_the_claim_of_a_waiting_session_is_renewed_during_a_usage_limit_wait(self):
        self.hit()
        self.board.add_issue("ZIR-3", status="waiting", claim=self.claim("ZIR-3", hours_left=0))
        self.assertEqual(self.once().pids, [])
        self.assertEqual(len(self.renewals("ZIR-3")), 1)

    def test_a_saved_turn_outlives_a_claim_that_lapsed_while_zk_auto_was_off(self):
        self.hit()
        self.board.issues["ZIR-1"]["status"] = "in_progress"  # as the session left it
        self.board.issues["ZIR-1"]["claim"]["expires_at"] = int((time.time() - 3600) * 1000)
        self.once()
        self.assertTrue(self.retry_file().exists())

    def test_a_saved_turn_is_dropped_when_the_issue_leaves_the_work_or_the_claim_is_gone(self):
        keys = ["ZIR-1", "ZIR-2", "ZIR-3", "ZIR-4"]
        for key in keys:
            self.board.add_issue(key)
        self.settle(self.once("--max-running", "4", env=limit_env()))
        self.assertEqual(sorted(self.limit()["notified"]), [named(k) for k in keys])  # four turns hit it at once: one comment each
        self.assertEqual([len(self.comments(k)) for k in keys], [1, 1, 1, 1])
        self.assertEqual(self.limit()["attempt"], 1)
        self.board.issues["ZIR-1"]["status"] = "done"
        self.board.issues["ZIR-2"]["status"] = "canceled"
        self.board.issues["ZIR-3"]["status"] = "backlog"
        self.board.issues["ZIR-4"]["claim"]["session"] = "chat:someone-else"
        run = self.once("--max-running", "4")  # the wait is still on: the drops happen anyway
        for key, why in (("ZIR-1", "the issue is in Done"), ("ZIR-2", "the issue is in Canceled"),
                         ("ZIR-3", "the issue is in Backlog"), ("ZIR-4", "this session no longer holds the claim")):
            self.assertIn(f"{named(key)}: not running the turn again after the usage limit: {why}", run.stdout)
            self.assertFalse(self.retry_file(key).exists())
        self.assertTrue((self.state_dir / "limit.json").exists())
        self.end_wait()
        run = self.once("--max-running", "4")
        self.assertEqual(run.pids, [])
        self.assertEqual(len(self.chats()), 4)
        self.assertFalse((self.state_dir / "limit.json").exists())

    def test_a_paused_issue_keeps_its_saved_turn_until_it_is_resumed(self):
        self.hit()
        self.end_wait()
        self.board.issues["ZIR-1"]["paused_at"] = 1
        self.board.issues["ZIR-1"]["claim"]["expires_at"] = int((time.time() + 3600) * 1000)
        before = len(self.renewals())
        self.assertEqual(self.once().pids, [])
        self.assertEqual(len(self.chats()), 1)
        self.assertTrue(self.retry_file().exists())
        self.assertEqual(len(self.renewals()), before + 1)
        self.board.issues["ZIR-1"]["paused_at"] = None
        self.once()
        self.assertTrue(self.wait_chats(2)[1]["resume"])
        self.assertFalse(self.retry_file().exists())

    def test_a_failure_that_is_not_a_limit_still_releases_the_claim_and_comments(self):
        self.board.add_issue("ZIR-1")
        record = {"type": "result", "exit_code": 1, "text": "The tool crashed.", "error": "tool crashed"}
        self.once(env={"FAKE_HERMES_CHAT_EXIT": "1", "FAKE_HERMES_CHAT_RESULT": json.dumps(record)})
        self.assertTrue(wait_for(lambda: self.board.calls("DELETE", "/claim") and self.comments()))
        self.assertIsNone(self.board.issues["ZIR-1"]["claim"])
        self.assertIn("exit 1", self.comments()[0])
        self.assertFalse((self.state_dir / "limit.json").exists())
        self.assertFalse(self.retry_file().exists())

    def test_words_about_a_limit_in_a_turn_that_succeeded_start_no_wait(self):
        self.board.add_issue("ZIR-1")
        record = {"type": "result", "exit_code": 0, "text": "Done. The API has a rate limit of 100 per minute (HTTP 429)."}
        self.once(env={"FAKE_HERMES_CHAT_RESULT": json.dumps(record)})
        self.wait_chats(1)
        self.assertTrue(wait_for(lambda: "exited 0" in self.log_text()))
        self.assertFalse((self.state_dir / "limit.json").exists())
        self.assertEqual(self.comments(), [])

    def test_status_shows_the_wait_and_the_saved_turns_and_changes_nothing(self):
        self.hit()
        self.board.add_event("ZIR-1", "comment.created", body="More")
        self.once()
        mutating = lambda: [r for r in self.board.requests if r["method"] != "GET"]
        files = lambda: {str(p): p.read_text() for p in self.state_dir.rglob("*") if p.is_file()}
        before, state = len(mutating()), files()
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertRegex(run.stdout, r"usage limit: waits until (?:\d{4}-\d\d-\d\d )?\d\d:\d\d \(attempt 1, hit on zirkular/ZIR-1\)")
        self.assertIn(f"retry {named('ZIR-1')}: runs its turn (holds the claim) again after the wait", run.stdout)
        self.assertEqual((len(mutating()), files()), (before, state))
        self.end_wait()
        state = files()
        run = self.zk("status", "--profile", PROFILE)
        self.assertIn(f"retry {named('ZIR-1')}: would run its turn (holds the claim) again", run.stdout)
        self.assertNotIn("usage limit: waits", run.stdout)
        self.assertEqual((len(mutating()), files()), (before, state))
        self.assertEqual(len(self.chats()), 1)

    def test_done_sessions_are_still_archived_during_the_wait(self):
        self.hit()
        self.board.add_issue("ZIR-9", status="done")
        self.seed_session("sess-9", "ZIR-9", cwd=self.folder)
        self.once()
        self.assertTrue(self.archived("sess-9"))

    def test_a_hit_during_a_wait_keeps_its_attempt_and_an_unknown_reset_does_not_move_the_end(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"state_dir": self.state_dir})()
        self.state_dir.mkdir(parents=True)
        now = 1_000_000.0
        with contextlib.redirect_stdout(io.StringIO()):
            limit, first, known = zk.extend_limit(args, "ZIR-1", now + 7200, "429", now)
            self.assertEqual((limit["attempt"], limit["until"], first, known), (1, now + 7200 + 60, True, True))
            limit, first, known = zk.extend_limit(args, "ZIR-2", None, "429", now + 60)
            self.assertEqual((limit["attempt"], limit["until"], first, known), (1, now + 7200 + 60, True, False))
            limit, first, _ = zk.extend_limit(args, "ZIR-2", None, "429", now + 90)
            self.assertEqual((limit["attempt"], first, limit["notified"]), (1, False, ["ZIR-1", "ZIR-2"]))

    def test_a_reset_time_the_harness_gave_gets_a_minute_of_margin_and_the_comment_keeps_the_providers_time(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"state_dir": self.state_dir})()
        self.state_dir.mkdir(parents=True)
        now = 1_000_000.0
        with contextlib.redirect_stdout(io.StringIO()):
            limit, _, _ = zk.extend_limit(args, "ZIR-1", now + 600, "429", now)
        self.assertEqual(limit["until"], now + 660)
        self.assertEqual(zk.clock(limit["until"] - zk.LIMIT_MARGIN, now), zk.clock(now + 600, now))

    def test_a_wait_that_a_retried_turn_wrote_while_the_pass_ran_survives_the_end_of_the_old_one(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"state_dir": self.state_dir})()
        self.state_dir.mkdir(parents=True)
        now = 1_000_000.0
        old = {"until": now - 1, "reason": "429", "attempt": 1, "key": "ZIR-1", "notified": ["ZIR-1"]}
        zk.write_json(self.state_dir / "limit.json", old)
        read_at_the_start = zk.read_limit(args)
        with contextlib.redirect_stdout(io.StringIO()):
            limit, _, _ = zk.extend_limit(args, "ZIR-1", None, "429", now)  # the retry hit it again
            zk.end_limit_wait(args, read_at_the_start, False, [], [], set(), now)
        self.assertEqual(zk.read_limit(args), limit)
        self.assertEqual((limit["attempt"], limit["until"]), (2, now + 1800))
        with contextlib.redirect_stdout(io.StringIO()):  # and the end of a wait nothing changed still removes it
            zk.write_json(self.state_dir / "limit.json", old)
            zk.end_limit_wait(args, zk.read_limit(args), False, [], [], set(), now)
        self.assertIsNone(zk.read_limit(args))

    def test_without_a_reset_time_the_wait_backs_off_15_30_60_then_every_120_minutes(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"state_dir": self.state_dir})()
        self.state_dir.mkdir(parents=True)
        now, waits = 1_000_000.0, []
        with contextlib.redirect_stdout(io.StringIO()):
            for _ in range(5):
                limit, _, known = zk.extend_limit(args, "ZIR-1", None, "429", now)
                self.assertFalse(known)
                waits.append((limit["until"] - now) / 60)
                now = limit["until"] + 1  # the wait ended and the retry hit again
        self.assertEqual(waits, [15, 30, 60, 120, 120])


CLOCK = r"(?:\d{4}-\d\d-\d\d )?\d\d:\d\d"  # the date too once it is not today
FAIL = {"FAKE_HERMES_CHAT_EXIT": "3"}
PROMISE = (rf"It tries again after {CLOCK}; "
           r"a comment or a change on the issue by a person tries at once\.")


class FailedStartTests(ZkAutoCase):
    """A turn that failed frees its issue, and zk-auto waits before it starts it again. Time is not slept:
    a test ends a wait by moving `until` in failed.json into the past."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])

    def settle(self, run):
        for pid in run.pids:
            self.assertTrue(wait_for(lambda: ended(pid)), f"run {pid} did not end")
        return run

    def turn(self, *extra, env=FAIL):
        """A pass, and the end of the turns it started: they fail unless ``env`` says otherwise."""
        return self.settle(self.once(*extra, env=env))

    def fail_first(self, key="ZIR-1", *extra, **issue):
        self.board.add_issue(key, **issue)
        run = self.turn(*extra)
        self.assertEqual(len(run.pids), 1, run.stdout)
        return run

    def failed_file(self, key="ZIR-1"):
        return self.state_dir / named(key) / "failed.json"

    def failed(self, key="ZIR-1"):
        return json.loads(self.failed_file(key).read_text())

    def end_wait(self, key="ZIR-1"):
        self.failed_file(key).write_text(json.dumps({**self.failed(key), "until": time.time() - 1}))

    def comments(self, key="ZIR-1"):
        return [c["body"]["body"] for c in self.board.calls("POST", f"/{key}/comments")]

    def claims(self, key="ZIR-1"):
        return [c for c in self.first_claims() if c["path"] == f"/api/issues/{key}/claim"]

    def test_a_failed_issue_is_not_started_again_while_it_waits(self):
        self.fail_first()
        for _ in range(3):
            self.assertEqual(self.turn().pids, [])
        self.assertEqual((len(self.claims()), len(self.chats()), len(self.comments())), (1, 1, 1))
        self.assertIsNone(self.board.issues["ZIR-1"]["claim"])

    def test_a_held_issue_takes_no_slot_and_others_start(self):
        self.fail_first()
        self.board.add_issue("ZIR-2")
        run = self.turn("--max-running", "1", env=None)
        self.assertEqual(len(run.pids), 1, run.stdout)
        self.assertEqual((len(self.claims("ZIR-1")), len(self.claims("ZIR-2"))), (1, 1))
        self.assertNotIn("waiting for a free slot", run.stdout)

    def test_the_wait_grows_and_only_the_first_failure_of_the_series_comments(self):
        self.board.add_issue("ZIR-1")
        for attempt, minutes in enumerate((15, 30, 60, 120, 120), 1):
            with self.subTest(attempt=attempt):
                if attempt > 1:
                    self.end_wait()
                before = time.time()
                self.assertEqual(len(self.turn().pids), 1)
                self.assertEqual(self.failed()["attempt"], attempt)
                self.assertAlmostEqual(self.failed()["until"], before + minutes * 60, delta=60)
                self.assertIsNone(self.board.issues["ZIR-1"]["claim"])
                self.assertEqual(len(self.comments()), 1)
        log = (self.state_dir / named("ZIR-1") / "zk-auto.log").read_text()
        self.assertRegex(log, rf"attempt 5.*released the claim.*next try after {CLOCK}")

    def test_a_series_whose_comment_was_not_accepted_is_told_by_a_later_failure(self):
        self.board.comment_failures = 1
        self.fail_first()
        for posts in (2, 2):  # the next failure comments; once that is accepted, silence
            self.end_wait()
            self.assertEqual(len(self.turn().pids), 1)
            self.assertEqual(len(self.comments()), posts)

    def test_the_wait_is_on_disk_before_the_claim_is_released(self):
        on_disk = []
        self.board.on_release = lambda issue: on_disk.append(self.failed_file().exists())
        self.fail_first()
        self.assertEqual(on_disk, [True])

    def test_the_first_comment_says_when_the_next_try_is(self):
        self.fail_first()
        self.assertRegex(self.comments()[0], PROMISE)

    def test_no_next_try_is_promised_for_an_issue_that_zk_auto_would_not_start(self):
        ways = {"ZIR-1": {"status": "in_progress"}, "ZIR-2": {"paused_at": 1}, "ZIR-3": {"assignee_id": HUMAN}}
        for key, change in ways.items():
            with self.subTest(change=change):
                self.board.on_claim = lambda issue: issue.update(change)  # the turn did it before it failed
                self.fail_first(key)
                self.assertNotIn("tries", self.comments(key)[0])
                self.assertIn("released the claim", self.comments(key)[0])

    def test_a_next_try_is_promised_for_a_status_given_with_the_option(self):
        self.fail_first("ZIR-1", "--status", "in_progress", status="in_progress")
        self.assertRegex(self.comments()[0], PROMISE)

    def test_a_persons_change_tries_again_on_the_next_pass_and_starts_a_new_series(self):
        changes = {"a comment": ("comment.created", {"body": "Try now"}),
                   "a status move": ("issue.updated", {"status": {"from": "backlog", "to": "todo"}}),
                   "an edit": ("issue.updated", {"labels": {"from": [], "to": ["tool"]}}),
                   "an answer": ("request.answered", {"id": "r_1"}),
                   "a resume": ("issue.resumed", {})}
        for n, (what, (kind, payload)) in enumerate(changes.items(), 1):
            key = f"ZIR-{n}"
            with self.subTest(what):
                self.fail_first(key)
                self.end_wait(key)
                self.turn()  # the second failure of the series, in silence
                self.assertEqual((self.failed(key)["attempt"], len(self.comments(key))), (2, 1))
                self.board.add_event(key, kind, **payload)
                run = self.turn()
                self.assertEqual(len(run.pids), 1, run.stdout)
                self.assertEqual((self.failed(key)["attempt"], len(self.comments(key))), (1, 2))
                self.assertEqual(self.turn().pids, [])  # the change bought one try

    def test_agents_and_the_server_following_up_an_edit_do_not_try_again(self):
        self.fail_first()
        self.board.add_event("ZIR-1", "comment.created", actor=AGENT, body="I saw it fail")
        self.board.add_event("ZIR-1", "issue.updated", actor=AGENT, status={"from": "todo", "to": "todo"})
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="mine")
        self.board.add_event("ZIR-1", "issue.text_settled", field="description", mentions=[], owners=[ME])
        for _ in range(2):
            self.assertEqual(self.turn().pids, [])
        self.assertEqual(len(self.chats()), 1)

    def while_a_turn_runs(self, chats):
        """Start the turn that fails and is number ``chats``; a person comments, and a pass reads that,
        before it ends."""
        go = self.root / f"go-{chats}"
        running = self.once(env={**FAIL, "FAKE_HERMES_CHAT_GO": str(go)})
        self.assertEqual(len(running.pids), 1, running.stdout)
        self.wait_chats(chats)
        self.board.add_event("ZIR-1", "comment.created", body="Try the other folder")
        self.assertEqual(self.once().pids, [])
        go.touch()
        self.settle(running)

    def test_a_change_during_the_failing_turn_buys_one_try(self):
        self.board.add_issue("ZIR-1")
        self.while_a_turn_runs(1)
        self.assertEqual(len(self.turn().pids), 1)
        self.assertEqual(len(self.comments()), 2)  # after a person's change: a new series
        for _ in range(2):
            self.assertEqual(self.turn().pids, [])
        self.assertEqual(len(self.chats()), 2)

    def test_a_change_during_a_later_turn_of_a_series_does_not_end_the_series_under_it(self):
        self.fail_first()
        self.end_wait()
        self.while_a_turn_runs(2)
        self.assertEqual((self.failed()["attempt"], len(self.comments())), (2, 1))
        self.assertEqual(len(self.turn().pids), 1)
        self.assertEqual((self.failed()["attempt"], len(self.comments())), (1, 2))
        self.assertEqual(self.turn().pids, [])

    def test_a_turn_that_ends_ends_the_series(self):
        self.fail_first()
        self.end_wait()
        self.assertEqual(len(self.turn(env=None).pids), 1)
        self.assertFalse(self.failed_file().exists())
        self.board.issues["ZIR-1"]["claim"] = None
        self.turn()
        self.assertEqual((self.failed()["attempt"], len(self.comments())), (1, 2))

    def test_a_usage_limit_is_not_a_failure_of_the_series(self):
        self.fail_first()
        self.end_wait()
        before = self.failed()
        self.turn(env=limit_env())
        self.assertEqual((self.failed()["attempt"], self.failed()["until"]), (1, before["until"]))

    def test_status_shows_a_held_issue_with_its_next_try_and_reason(self):
        self.fail_first()
        status = self.zk("status", "--profile", PROFILE).stdout
        self.assertRegex(status, rf"held: failed, next try after {CLOCK} +{named('ZIR-1')}")
        self.assertRegex(status, r"last failure: .*exit 3")
        self.assertNotIn("would start", status)
        self.assertNotIn("nothing waits", status)
        self.board.add_event("ZIR-1", "comment.created", body="Try now")
        kept = self.failed()
        self.assertRegex(self.zk("status", "--profile", PROFILE).stdout, rf"would start +{named('ZIR-1')}")
        self.assertEqual(self.failed(), kept)  # status changes nothing


def limited(*models, reset="Limit resets at 19:10 (in 1h 01m).\n\n"):
    """The environment in which every chat on one of ``models`` ("default": no model) hits a usage limit."""
    return {"FAKE_HERMES_LIMITED": " ".join(models), "FAKE_HERMES_LIMIT_RESULT": json.dumps(limit_record(reset))}


REPLACES = "zk-auto started this session in place of an earlier one on Zirkular issue"


class FallbackTests(ZkAutoCase):
    """A usage limit on a routed model: the turn goes on in a new session on the default model, and the
    profile does not wait."""

    settle, limit, end_wait, retry_file, comments, log_text = (
        UsageLimitTests.settle, UsageLimitTests.limit, UsageLimitTests.end_wait, UsageLimitTests.retry_file,
        UsageLimitTests.comments, UsageLimitTests.log_text)

    ROUTES = {"deep": {"model": "big", "provider": "acme", "reasoning": "high"},
              "mid": {"model": "medium", "provider": "globex"},
              "trivial": {"reasoning": "low"}}

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        router = self.root / "router"
        router.write_text(f"#!{sys.executable}\nimport json, sys\n"
                          f"print(json.dumps({self.ROUTES!r}.get(json.load(sys.stdin)['complexity'], {{}})))\n")
        router.chmod(0o755)
        self.routed = ("--router", str(router), "--max-running", "9")

    def run_pass(self, *extra, env=None):
        return self.settle(self.once(*(extra or self.routed), env=env))

    def issue(self, key, complexity="deep", env=None, **more):
        self.board.add_issue(key, complexity=complexity, **more)
        return self.run_pass(env=env)

    def fallbacks(self):
        return json.loads((self.state_dir / "fallback.json").read_text())

    def end_fallback(self, key="acme"):
        entries = self.fallbacks()
        entries[key]["until"] = time.time() - 1
        (self.state_dir / "fallback.json").write_text(json.dumps(entries))

    def flags(self, chat):
        return chat["model"], chat["provider"], chat["reasoning"]

    def session_ids(self):
        return [sid for (sid,) in self.session_rows("SELECT id FROM sessions ORDER BY rowid")]

    def title(self, sid):
        return self.session_rows(f"SELECT title FROM sessions WHERE id = '{sid}'")[0][0]

    def sessions_of(self, key):
        return [sid for sid in self.session_ids() if self.title(sid).startswith(named(key))]

    def test_a_limit_on_a_routed_model_goes_on_in_a_new_session_on_the_default_without_a_wait(self):
        started = time.time()
        self.issue("ZIR-1", env=limited("big"))
        first, second = self.chats()
        self.assertEqual((self.flags(first), self.flags(second)), (("big", "acme", "high"), (None, None, None)))
        self.assertFalse(second["resume"])
        old, new = self.session_ids()
        self.assertEqual((self.archived(old), self.archived(new)), (True, False))
        self.assertEqual(self.title(new), named("ZIR-1"))
        self.assertFalse((self.state_dir / "limit.json").exists())
        self.assertFalse(self.retry_file().exists())
        claim = self.board.issues["ZIR-1"]["claim"]
        self.assertEqual((claim["session"], claim["url"]),
                         (f"hermes:{named('ZIR-1')}", f"hermes://open/{new}?profile={PROFILE}"))
        self.assertEqual(self.board.calls("DELETE", "/claim"), [])
        comments = self.comments()
        self.assertEqual(len(comments), 1, comments)
        self.assertRegex(comments[0], r"^Usage limit of `acme` reached \(resets (?:\d{4}-\d\d-\d\d )?\d\d:\d\d\)\. "
                                      r"zk-auto goes on with the default model, in a new session\.$")
        entry = self.fallbacks()["acme"]
        self.assertEqual((entry["attempt"], entry["issue"], entry["known"]), (1, named("ZIR-1"), True))
        self.assertAlmostEqual(entry["until"], started + 3660, delta=120)
        prompt = second["prompt"]
        self.assertTrue(prompt.startswith(f"{REPLACES} ZIR-1"), prompt[:200])
        self.assertIn(f"The claim on ZIR-1 is yours: session `hermes:{named('ZIR-1')}`", prompt)
        for word in ("its comments and its requests", "worktrees", "open pull requests", "start your own wait", "AGENTS.md",
                     "When you must wait on a person"):
            self.assertIn(word, prompt)
        self.assertLess(prompt.index("that was then"), prompt.index("nobody had claimed it"))
        self.assertEqual(prompt.count("nobody had claimed it, so zk-auto started"), 1)
        self.assertEqual((self.state_dir / named("ZIR-1") / "prompt.md").read_text(), prompt)
        self.assertFalse((self.state_dir / named("ZIR-1") / "route.json").exists())
        self.assertIn("usage limit of acme", self.log_text())

    def test_a_second_issue_of_that_provider_goes_straight_to_the_default_and_is_told_once(self):
        self.issue("ZIR-1", env=limited("big"))
        self.issue("ZIR-2", env=limited("big"))
        self.assertEqual(len(self.chats()), 3)
        chat = self.chats()[2]
        self.assertEqual(self.flags(chat), (None, None, None))
        self.assertTrue(chat["prompt"].startswith("Zirkular issue ZIR-2 is assigned to you"), chat["prompt"][:80])
        self.assertEqual(len(self.comments("ZIR-2")), 1)
        self.assertIn("default model", self.comments("ZIR-2")[0])
        self.assertIn("default model", self.log_text("ZIR-2"))
        self.board.add_event("ZIR-2", "comment.created", body="Go on")
        self.run_pass(env=limited("big"))
        self.assertTrue(self.chats()[3]["resume"])  # it runs on the default: nothing to replace
        self.assertEqual(len(self.comments("ZIR-2")), 1)

    def test_a_wake_of_a_session_pinned_to_the_limited_provider_goes_to_a_new_session_without_trying_it(self):
        template = self.root / "prompt-template.md"
        template.write_text("House rules: tidy up. Issue {key}, session {session}.\n")
        extra = (*self.routed, "--prompt-file", str(template))
        self.board.add_issue("ZIR-1", complexity="deep")
        self.run_pass(*extra)
        self.board.add_issue("ZIR-2", complexity="deep")
        self.run_pass(*extra, env=limited("big"))
        old = self.sessions_of("ZIR-1")[0]
        self.board.add_event("ZIR-1", "comment.created", body="Use the second quote")
        self.run_pass(*extra, env=limited("big"))
        chats = self.chats()
        self.assertEqual(len(chats), 4)  # no attempt on the pinned session
        self.assertEqual((chats[3]["resume"], self.flags(chats[3])), (False, (None, None, None)))
        self.assertTrue(self.archived(old))
        prompt = chats[3]["prompt"]
        self.assertTrue(prompt.startswith(f"{REPLACES} ZIR-1"), prompt[:200])
        self.assertIn("House rules: tidy up. Issue ZIR-1", prompt)
        self.assertIn('- Alex commented: "Use the second quote"', prompt)
        self.assertEqual(len(self.comments("ZIR-1")), 1)

    def test_a_resumed_session_that_hits_the_limit_during_its_turn_is_replaced(self):
        self.issue("ZIR-1")
        self.board.add_event("ZIR-1", "comment.created", body="Go on")
        self.run_pass(env=limited("big"))
        chats = self.chats()
        self.assertEqual([c["resume"] for c in chats], [False, True, False])
        self.assertEqual(self.flags(chats[2]), (None, None, None))
        self.assertIn('- Alex commented: "Go on"', chats[2]["prompt"])
        old, new = self.session_ids()
        self.assertEqual((self.archived(old), self.archived(new)), (True, False))
        self.assertEqual(len(self.comments()), 1)

    def test_a_question_on_a_finished_issue_is_still_answered_on_the_default(self):
        self.board.add_issue("ZIR-4", status="done", complexity="deep")
        self.run_pass()
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="@m_agent why?", mentions=[ME])
        self.run_pass(env=limited("big"))
        self.assertEqual([c["model"] for c in self.wait_chats(2)], ["big", None])

    def test_a_session_of_another_provider_resumes_as_before(self):
        self.issue("ZIR-1", "mid")
        self.issue("ZIR-2", env=limited("big"))
        self.board.add_event("ZIR-1", "comment.created", body="Go on")
        self.run_pass(env=limited("big"))
        chat = self.chats()[-1]
        self.assertEqual((chat["resume"], chat["session"]), (True, self.sessions_of("ZIR-1")[0]))
        self.assertEqual(self.comments("ZIR-1"), [])

    def test_the_model_option_alone_is_a_routed_model(self):
        self.board.add_issue("ZIR-1")
        self.run_pass("--model", "house-model", env=limited("house-model"))
        self.assertEqual([c["model"] for c in self.chats()], ["house-model", None])
        self.assertEqual(list(self.fallbacks()), ["house-model"])
        self.assertFalse((self.state_dir / "limit.json").exists())

    def test_a_route_with_only_an_effort_is_not_a_routed_model_so_the_profile_waits(self):
        self.issue("ZIR-1", "trivial", env=limited("default"))
        self.assertEqual(len(self.chats()), 1)
        self.assertEqual(self.limit()["key"], named("ZIR-1"))
        self.assertFalse((self.state_dir / "fallback.json").exists())

    def test_when_the_default_is_limited_too_the_profile_waits_and_the_retry_resumes_the_new_session(self):
        self.issue("ZIR-1", env=limited("big", "default"))
        self.assertEqual(len(self.chats()), 2)  # one second attempt, no third
        self.assertEqual(self.limit()["key"], named("ZIR-1"))
        comments = self.comments()
        self.assertEqual(len(comments), 2, comments)
        self.assertTrue(comments[0].startswith("Usage limit of `acme` reached"))
        self.assertIn("runs this turn again then", comments[1])
        self.assertTrue(self.retry_file().exists())
        self.end_wait()
        self.run_pass()
        chat = self.chats()[2]
        self.assertEqual((chat["resume"], chat["session"]), (True, self.session_ids()[-1]))
        self.assertEqual(chat["prompt"], self.chats()[1]["prompt"])  # nothing happened in between

    def test_after_a_fallback_ends_the_route_is_used_again_and_a_second_hit_waits_longer(self):
        self.issue("ZIR-1", env=limited("big", reset=""))
        self.assertEqual(self.comments()[0],
                         "Usage limit of `acme` reached. zk-auto goes on with the default model, in a new session.")
        self.assertAlmostEqual(self.fallbacks()["acme"]["until"], time.time() + 900, delta=120)
        self.end_fallback()
        self.issue("ZIR-2", env=limited("big", reset=""))
        self.assertEqual(self.chats()[2]["model"], "big")
        entry = self.fallbacks()["acme"]
        self.assertEqual((entry["attempt"], entry["issue"]), (2, named("ZIR-2")))
        self.assertAlmostEqual(entry["until"], time.time() + 1800, delta=120)
        self.end_fallback()
        self.issue("ZIR-3")
        self.assertEqual(self.chats()[-1]["model"], "big")
        self.assertEqual(self.fallbacks(), {})
        self.assertIn("acme works again", self.log_text("ZIR-3"))

    def test_a_routed_turn_that_began_before_the_hit_does_not_end_the_fallback(self):
        zk = mod_for_unit_tests()
        args = type("A", (), {"state_dir": self.state_dir})()
        self.state_dir.mkdir(parents=True)
        now = 1_000_000.0
        with contextlib.redirect_stdout(io.StringIO()):
            zk.record_fallback(args, "zirkular/ZIR-1", "acme", now + 600, "429", now)
            zk.clear_fallback(args, "acme", now - 30)
            self.assertIn("acme", zk.read_fallbacks(args))
            zk.record_fallback(args, "zirkular/ZIR-2", "acme", None, "429", now + 60)  # keeps the real reset
            entry = zk.read_fallbacks(args)["acme"]
            self.assertEqual((entry["attempt"], entry["until"], entry["known"]), (1, now + 660, True))
            zk.clear_fallback(args, "acme", now + 700)
        self.assertEqual(zk.read_fallbacks(args), {})

    def test_a_mention_turn_without_a_claim_is_not_told_it_holds_one(self):
        self.board.add_issue("ZIR-4", status="in_progress", complexity="deep")
        self.run_pass()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="@m_agent can you check?", mentions=[ME])
        self.run_pass(env=limited("big"))
        prompt = self.wait_chats(2)[1]["prompt"]
        self.assertTrue(prompt.startswith(f"{REPLACES} ZIR-4"), prompt[:200])
        self.assertIn("You hold no claim on ZIR-4", prompt)
        self.assertNotIn("is yours", prompt)
        self.assertNotIn("zk-auto already claimed", prompt)
        self.assertIn("comment c_1", prompt)
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(len(self.comments("ZIR-4")), 1)

    def test_the_replacement_prompt_names_the_workspace_once(self):
        self.board.workspaces = [FIRST, "home"]
        self.board.projects = [{"key": "T", "name": "Zirkular", "workspace": slug} for slug in (FIRST, "home")]
        self.issue("home/T-1", env=limited("big"))
        prompt = self.chats()[1]["prompt"]
        self.assertTrue(prompt.startswith("T-1 in workspace home"), prompt[:80])
        self.assertEqual(prompt.count("T-1 in workspace home"), 1)

    def test_status_shows_the_fallback_and_the_target_each_issue_would_really_get(self):
        self.issue("ZIR-1")
        self.issue("ZIR-2", env=limited("big"))
        self.board.add_issue("ZIR-3", complexity="deep")
        self.board.add_event("ZIR-1", "comment.created", body="More")
        mutating = lambda: [r for r in self.board.requests if r["method"] != "GET"]
        files = lambda: {str(p): p.read_text() for p in self.state_dir.rglob("*") if p.is_file()}
        before, state = len(mutating()), files()
        run = self.zk("status", "--profile", PROFILE, *self.routed)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertRegex(run.stdout, r"fallback: acme is at its usage limit until (?:\d{4}-\d\d-\d\d )?\d\d:\d\d "
                                     r"\(attempt 1, hit on zirkular/ZIR-2\)")
        self.assertRegex(run.stdout, r"ZIR-3: complexity=deep → .*\n +-> default model: acme is at its usage limit")
        self.assertRegex(run.stdout,
                         r"would wake zirkular/ZIR-1:\n +-> new session on the default model: acme is at its usage limit")
        self.assertEqual((len(mutating()), files()), (before, state))
        self.end_fallback()
        self.assertNotIn("usage limit", self.zk("status", "--profile", PROFILE, *self.routed).stdout)

    def test_status_says_under_a_mention_that_its_model_is_at_its_limit(self):
        self.board.add_issue("ZIR-4", status="in_progress", complexity="deep")
        self.run_pass()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="@m_agent?", mentions=[ME])
        self.run_pass()  # a session on the routed model answers it
        self.issue("ZIR-1", env=limited("big"))
        self.board.add_event("ZIR-4", "comment.created", id="c_2", body="@m_agent again?", mentions=[ME])
        run = self.zk("status", "--profile", PROFILE, *self.routed)
        self.assertRegex(run.stdout, rf"would answer mention {named('ZIR-4')} \(by Alex\)\n +-> .*default model: acme")


class UsageLimitDetectionTests(unittest.TestCase):
    NOW = datetime.datetime(2026, 12, 21, 18, 9).timestamp()

    def limit(self, record):
        return mod_for_unit_tests(HERMES_ADAPTER).usage_limit(record, self.NOW)

    def at(self, hour, minute, days=0):
        return (datetime.datetime(2026, 12, 21, hour, minute) + datetime.timedelta(days=days)).timestamp()

    def test_the_relative_part_of_the_reset_sentence_gives_the_reset_time(self):
        self.assertEqual(self.limit(limit_record()), (True, self.NOW + 3660))
        self.assertEqual(self.limit(limit_record("Limit resets at 20:09 (in 2h).\n\n")), (True, self.NOW + 7200))
        self.assertEqual(self.limit(limit_record("Limit resets at 18:39 (in 30m).\n\n")), (True, self.NOW + 1800))
        self.assertEqual(self.limit(limit_record("Limit resets at 18:09 (in 2d 3h 1m).\n\n")),
                         (True, self.NOW + 2 * 86400 + 3 * 3600 + 60))

    def test_without_the_relative_part_the_next_clock_time_is_used(self):
        self.assertEqual(self.limit(limit_record("Limit resets at 19:10.\n\n")), (True, self.at(19, 10)))
        self.assertEqual(self.limit(limit_record("Limit resets at 17:00.\n\n")), (True, self.at(17, 0, days=1)))

    def test_a_structured_epoch_wins_and_may_be_in_milliseconds(self):
        self.assertEqual(self.limit(limit_record(failure_resets_at=1_798_000_000)), (True, 1_798_000_000))
        self.assertEqual(self.limit(limit_record(failure_resets_at=1_798_000_000_000)), (True, 1_798_000_000))

    def test_a_limit_without_a_reset_time_has_none(self):
        self.assertEqual(self.limit(limit_record("")), (True, None))

    def test_a_failure_that_is_not_a_limit_is_none(self):
        self.assertEqual(self.limit({"type": "result", "text": "The tool crashed.", "error": "HTTP 500 upstream"}),
                         (False, None))
        self.assertEqual(self.limit({"type": "result"}), (False, None))


def mod_for_unit_tests(path=ZK_AUTO):
    """The zk-auto script (or its Hermes adapter) as a module, for tests that call its functions in-process."""
    import importlib.util
    from importlib.machinery import SourceFileLoader
    name = f"{path.name.replace('-', '_')}_under_test"
    mod = sys.modules.get(name)
    if mod is None:
        spec = importlib.util.spec_from_loader(name, SourceFileLoader(name, str(path)))
        assert spec is not None and spec.loader is not None
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        sys.modules[name] = mod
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
        return complete_records(self.root / "systemctl.log")

    def test_install_writes_the_template_unit_and_enables_the_instance(self):
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        unit = (self.unit_dir() / "zk-auto@.service").read_text()
        self.assertIn("KillMode=process", unit)
        self.assertIn("Restart=on-failure", unit)
        self.assertIn(f"{ZK_AUTO} watch --profile %i", unit)
        self.assertNotIn(TOKEN, unit)
        unit = f"zk-auto@{PROFILE}.service"  # a restart, because `enable --now` leaves one that runs as it is
        self.assertEqual(self.systemctl_calls()[-3:],
                         [["--user", "daemon-reload"], ["--user", "enable", unit], ["--user", "restart", unit]])
        self.assertIn(f"journalctl --user -u zk-auto@{PROFILE}.service -f", run.stdout)
        self.assertNotIn(TOKEN, run.stdout + run.stderr)

    def make_router(self, name="route.py"):
        router = self.root / name
        router.write_text("#!/bin/sh\necho '{}'\n")
        router.chmod(0o755)
        return router

    def dropin(self, profile):
        return self.unit_dir() / f"zk-auto@{profile}.service.d" / "router.conf"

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

    def test_install_sets_the_one_shot_wait_to_0_and_says_the_old_value(self):
        for old, said in ((None, "600.0"), ("43200", "43200")):  # never set, and set by someone
            with self.subTest(old=old):
                (self.home / "settings.json").unlink(missing_ok=True)
                if old:
                    self.hold_for(old)
                run = self.zk("install", "--profile", PROFILE)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertEqual(self.one_shot_wait(), "0")
                self.assertRegex(run.stdout, rf"{ONE_SHOT_WAIT}.* 0 .*was {said}\b")

    def test_install_leaves_a_one_shot_wait_of_0_alone_and_says_nothing(self):
        for zero in ("0", "0.0"):
            with self.subTest(zero=zero):
                self.hold_for(zero)
                run = self.zk("install", "--profile", PROFILE)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertNotIn(ONE_SHOT_WAIT, run.stdout)
                self.assertEqual(self.config_sets(), [])

    def test_a_one_shot_wait_that_cannot_be_set_fails_the_install_and_starts_nothing(self):
        for how, held, why in (("refused", "600.0", "config.yaml cannot be written"),
                               ("managed", "600.0", "is still 600.0"),
                               ("", "soon", "not a number")):
            with self.subTest(why=why):
                self.hold_for(held)
                run = self.zk("install", "--profile", PROFILE, "--max-running", "3",
                              env={"FAKE_HERMES_CONFIG_SET": how})
                self.assertEqual(run.returncode, 1, run.stdout)
                self.assertIn(why, run.stderr)
                self.assertFalse(self.unit_dir().exists())
                self.assertEqual(self.systemctl_calls(), [])
                self.assertFalse((self.home / "zk-auto-limits.json").exists())

    def test_status_once_and_uninstall_leave_the_one_shot_wait(self):
        self.hold_for("43200")
        for command in ("status", "once", "uninstall"):
            with self.subTest(command=command):
                run = self.zk(command, "--profile", PROFILE)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertEqual((self.one_shot_wait(), self.config_sets()), ("43200", []))

    def test_without_systemctl_install_prints_the_foreground_command(self):
        (self.bin / "systemctl").unlink()
        run = self.zk("install", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("no `systemctl --user`", run.stdout)
        self.assertIn(f"{ZK_AUTO} watch --profile {PROFILE}", run.stdout)
        self.assertFalse(self.unit_dir().exists())
        self.assertEqual(self.one_shot_wait(), "0")


class MacInstallTests(ZkAutoCase):
    """`install` and `uninstall` on a Mac: a LaunchAgent for each profile."""

    platform = "darwin"

    def setUp(self):
        super().setUp()
        self.label = f"com.uesteibar.zk-auto.{PROFILE}"
        self.domain = f"gui/{os.getuid()}"
        self.plist = self.fake_user_home / "Library" / "LaunchAgents" / f"{self.label}.plist"
        self.log = self.fake_user_home / "Library" / "Logs" / "zk-auto" / f"{PROFILE}.log"
        self.router = self.root / "route & go.sh"
        self.router.write_text("#!/bin/sh\necho '{}'\n")
        self.router.chmod(0o755)

    def install(self, *extra, env=None):
        run = self.zk("install", "--profile", PROFILE, *extra, env=env)
        self.assertEqual(run.returncode, 0, run.stderr)
        return run

    def agent(self):
        return plistlib.loads(self.plist.read_bytes())

    def launchctl_calls(self, *without):
        return [c for c in complete_records(self.root / "launchctl.log") if c[0] not in without]

    def loaded(self):
        return [label for label, state in json.loads((self.root / "launchd.json").read_text()).items()
                if state == "loaded"]

    def test_install_writes_a_launch_agent_and_starts_it(self):
        run = self.install()
        agent = self.agent()
        python, *command = agent.pop("ProgramArguments")
        self.assertTrue(os.access(python, os.X_OK))
        self.assertEqual(command, [str(ZK_AUTO), "--launchd", "watch", "--profile", PROFILE])
        self.assertEqual(agent, {
            "Label": self.label, "EnvironmentVariables": {"PATH": str(self.bin)},
            "WorkingDirectory": str(self.fake_user_home), "RunAtLoad": True, "KeepAlive": {"SuccessfulExit": False},
            "ThrottleInterval": 30, "AbandonProcessGroup": True,
            "StandardOutPath": str(self.log), "StandardErrorPath": str(self.log)})
        self.assertTrue(self.log.parent.is_dir())  # launchd does not make it
        self.assertEqual(self.loaded(), [self.label])
        self.assertIn(f"tail -F {self.log}", run.stdout)
        self.assertIn(f"{ZK_AUTO} uninstall --profile {PROFILE}", run.stdout)
        self.assertFalse((self.fake_user_home / ".config" / "systemd").exists())
        self.assertFalse((self.root / "systemctl.log").exists())

    def test_the_file_is_one_that_launchd_accepts_whatever_the_umask(self):
        saved = os.umask(0o002)  # launchd refuses a file that the group can write
        try:
            self.install()
        finally:
            os.umask(saved)
        self.assertEqual(self.plist.stat().st_mode & 0o777, 0o644)

    def test_no_secret_goes_into_the_file_or_the_output(self):
        run = self.install()
        self.assertNotIn(TOKEN, self.plist.read_text() + run.stdout + run.stderr)
        self.assertNotIn(self.board.url, self.plist.read_text())

    def test_the_router_and_the_harness_go_into_the_file_and_a_shell_variable_does_not(self):
        env = {"ZK_AUTO_ROUTER": "/shell/router", "ZK_AUTO_HARNESS_CMD": "/shell/adapter"}
        self.install("--router", f"'{self.router}' --map 'a b'", "--harness", "hermes", env=env)
        self.assertEqual(self.agent()["EnvironmentVariables"], {
            "PATH": str(self.bin), "ZK_AUTO_HARNESS": "hermes", "ZK_AUTO_ROUTER": f"'{self.router}' --map 'a b'"})

    def test_an_adapter_of_your_own_goes_into_the_file_by_its_full_path(self):
        adapter = self.bin / "my-adapter"
        shutil.copy2(HERMES_ADAPTER, adapter)
        adapter.write_text(adapter.read_text().replace("/usr/bin/env python3", sys.executable, 1))
        self.install("--harness-cmd", "my-adapter")
        self.assertEqual(self.agent()["EnvironmentVariables"]["ZK_AUTO_HARNESS_CMD"], str(adapter))

    def test_installing_again_restarts_it_with_the_new_options(self):
        self.install("--router", f"'{self.router}'")
        self.install()
        self.assertNotIn("ZK_AUTO_ROUTER", self.agent()["EnvironmentVariables"])
        self.assertEqual(self.loaded(), [self.label])
        self.assertEqual([c[0] for c in self.launchctl_calls("print")],
                         ["enable", "bootstrap", "bootout", "enable", "bootstrap"])

    def test_install_starts_one_that_was_disabled(self):
        (self.root / "launchd.json").write_text(json.dumps({self.label: "disabled"}))
        self.install()
        self.assertEqual(self.loaded(), [self.label])

    def test_each_profile_has_its_own(self):
        self.install()
        other = self.zk("install", "--profile", "other", env={"FAKE_HERMES_PROFILE": "other"})
        self.assertEqual(other.returncode, 0, other.stderr)
        self.assertEqual(len(self.loaded()), 2)
        self.zk("uninstall", "--profile", "other")
        self.assertEqual(self.loaded(), [self.label])
        self.assertEqual([f.name for f in self.plist.parent.iterdir()], [self.plist.name])

    def test_uninstall_stops_it_and_removes_the_file_and_keeps_the_log(self):
        self.install()
        self.log.write_text("a line\n")
        run = self.zk("uninstall", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(self.loaded(), [])
        self.assertFalse(self.plist.exists())
        self.assertTrue(self.log.exists())
        self.assertIn("sessions it started keep running", run.stdout)
        again = self.zk("uninstall", "--profile", PROFILE)
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertIn(f"nothing is installed for profile {PROFILE}", again.stdout)

    def test_uninstall_removes_the_file_of_one_that_was_stopped_by_hand(self):
        self.install()
        (self.root / "launchd.json").write_text("{}")
        self.assertEqual(self.zk("uninstall", "--profile", PROFILE).returncode, 0)
        self.assertFalse(self.plist.exists())

    def test_a_one_shot_wait_that_cannot_be_set_writes_no_agent(self):
        run = self.zk("install", "--profile", PROFILE, env={"FAKE_HERMES_CONFIG_SET": "refused"})
        self.assertEqual(run.returncode, 1, run.stdout)
        self.assertFalse(self.plist.exists())
        self.assertEqual(self.launchctl_calls(), [])

    def test_install_says_why_launchd_did_not_take_it(self):
        run = self.zk("install", "--profile", PROFILE, env={"FAKE_LAUNCHD_REFUSES": "1"})
        self.assertEqual(run.returncode, 1)
        self.assertIn("Bootstrap failed: 5", run.stderr)

    def test_install_refuses_the_same_things_as_on_linux(self):
        for env, extra, why in (({"ZIRKULAR_TOKEN": ""}, (), "ZIRKULAR_TOKEN is not set"),
                                ({"ZIRKULAR_TOKEN": "zkt_wrong"}, (), "rejected the token"),
                                ({}, ("--router", "/no/such/router"), "not an executable file"),
                                ({}, ("--url", "https://other.example"), "drop --url")):
            with self.subTest(why=why):
                run = self.zk("install", "--profile", PROFILE, *extra, env=env)
                self.assertEqual(run.returncode, 1)
                self.assertIn(why, run.stderr)
                self.assertFalse(self.plist.exists())
        self.assertEqual(self.launchctl_calls(), [])

    def test_without_a_login_session_install_prints_the_foreground_command(self):
        run = self.install("--harness", "hermes", env={"FAKE_LAUNCHD_NO_SESSION": "1"})
        self.assertIn(f"{ZK_AUTO} watch --profile {PROFILE} --harness hermes", run.stdout)
        self.assertFalse(self.plist.exists())

    def test_without_launchctl_install_prints_the_foreground_command(self):
        (self.bin / "launchctl").unlink()
        self.assertIn(f"{ZK_AUTO} watch --profile {PROFILE}", self.install().stdout)
        self.assertFalse(self.plist.exists())

    # -- what launchd runs: the command and the environment of the file --
    def start_agent(self, **env):
        agent = self.agent()
        watcher = subprocess.Popen(
            agent["ProgramArguments"], cwd=agent["WorkingDirectory"], start_new_session=True, text=True,
            env={**self.env, **agent["EnvironmentVariables"], "PYTHONDONTWRITEBYTECODE": "1", **env},
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.addCleanup(watcher.stdout.close)
        self.sleepers.append(watcher)
        return watcher

    def test_launchd_does_not_try_again_what_a_restart_cannot_fix(self):
        self.install()
        for env, why in (({"ZIRKULAR_TOKEN": ""}, "set ZIRKULAR_TOKEN"), ({"ZIRKULAR_TOKEN": "zkt_wrong"}, "401"),
                         ({"FAKE_HERMES_PROFILE": "renamed"}, "no Hermes profile")):
            with self.subTest(why=why):
                watcher = self.start_agent(**env)
                self.assertIn(why, watcher.communicate(timeout=60)[0])
                self.assertEqual(watcher.returncode, 0)  # KeepAlive starts again what exits with another code

    def test_launchd_starts_it_again_after_a_crash(self):
        self.install()
        self.state_dir.parent.mkdir(parents=True)
        self.state_dir.write_text("in the way")
        watcher = self.start_agent()
        self.assertIn("Traceback", watcher.communicate(timeout=60)[0])
        self.assertNotEqual(watcher.returncode, 0)

    def test_stopping_the_watcher_leaves_its_session_and_the_next_one_sees_it(self):
        self.install()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.board.add_issue("ZIR-1")
        go = self.root / "go"
        watcher = self.start_agent(FAKE_HERMES_CHAT_GO=str(go))
        self.wait_chats(1)
        os.killpg(watcher.pid, signal.SIGKILL)  # all that is in its process group
        said = watcher.communicate(timeout=60)[0]
        pid = int(re.search(r"\(pid (\d+)", said).group(1))
        self.spawned.append(pid)
        self.assertFalse(ended(pid))
        self.assertRegex(self.zk("status", "--profile", PROFILE).stdout, rf"working +{named('ZIR-1')}")
        go.touch()
        self.assertTrue(wait_for(lambda: ended(pid)))


class MacPythonTests(ZkAutoCase):
    """/usr/bin/python3 of a Mac without the command line tools is a stub that opens a dialog."""

    def setUp(self):
        super().setUp()
        self.ran, self.tools = self.root / "ran", self.root / "tools"
        self.system = self.root / "system-python3"
        self.system.write_text(f"#!/bin/sh\necho x >> {self.ran}\necho 'Python 3.9.6'\n")
        self.system.chmod(0o755)

    def python(self, xcode_select):
        """The interpreter of the service on a Mac whose `xcode-select` is the shell script given."""
        if xcode_select:
            (self.bin / "xcode-select").write_text(f"#!/bin/sh\n{xcode_select}\n")
            (self.bin / "xcode-select").chmod(0o755)
        zk = mod_for_unit_tests()
        with unittest.mock.patch.object(zk, "SYSTEM_PYTHON", str(self.system)), \
                unittest.mock.patch.object(zk.sys, "platform", "darwin"), \
                unittest.mock.patch.dict(os.environ, {"PATH": str(self.bin)}):
            return zk.unit_python()

    def test_with_the_tools_the_service_runs_on_the_python_of_the_system(self):
        (self.tools / "usr" / "bin").mkdir(parents=True)
        (self.tools / "usr" / "bin" / "python3").touch()
        self.assertEqual(self.python(f'[ "$1" = -p ] && echo {self.tools}'), str(self.system))

    def test_without_them_it_takes_another_one_and_never_runs_the_stub(self):
        for case, script in (("no tools", "echo 'xcode-select: error: unable to get active developer directory' >&2; exit 2"),
                             ("a folder that is gone", f"echo {self.tools}"), ("no xcode-select", None)):
            with self.subTest(case):
                python = self.python(script)
                self.assertNotEqual(python, str(self.system))
                self.assertTrue(os.access(python, os.X_OK))
                self.assertFalse(self.ran.exists())
                (self.bin / "xcode-select").unlink(missing_ok=True)


def started(proc, notify=True, **more):
    """What Hermes gives the model when a command goes to the background, as its transcript keeps it."""
    return json.dumps({"output": "Background process started", "session_id": proc, "pid": 1, "exit_code": 0,
                       "error": None, "notify_on_complete": notify, **more})


class ArmedJobTests(ZkAutoCase):
    """With a one-shot wait of 0 a turn ends while its job runs, and processes.json does not say yet that the
    job will notify the session: Hermes sets that flag after it writes the file."""

    def setUp(self):
        super().setUp()
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.once()  # the first pass only records the end of the feed
        self.board.add_issue("ZIR-1", creator_id=HUMAN)
        self.settle(self.once())
        self.board.issues["ZIR-1"]["status"] = "in_progress"
        (self.sid,), = self.session_rows("SELECT id FROM sessions")
        (self.home / "processes.json").write_text(json.dumps([
            {"session_id": "proc_job", "pid": os.getpid(), "notify_on_complete": False, "watch_patterns": [],
             "heartbeat_seconds": 0, "parent_session_id": self.sid}]))

    def status(self):
        run = self.zk("status", "--profile", PROFILE, "--max-running", "1")
        self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def test_an_armed_job_holds_a_slot_and_its_session_is_not_woken(self):
        self.transcript(self.sid, started("proc_job"))
        self.board.add_issue("ZIR-2")
        self.assertNotIn("stopped half way", self.status())
        for _ in range(2):
            self.assertEqual(self.settle(self.once("--max-running", "1")).pids, [])
            self.five_minutes()
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-1/claim"])

    def test_a_process_that_was_not_armed_leaves_the_session_stopped_half_way(self):
        self.assertIn("stopped half way: waits 5 minutes", self.status())

    def test_a_job_that_processes_json_loses_still_keeps_its_session_from_being_woken(self):
        self.transcript(self.sid, started("proc_job"))
        entry, = json.loads((self.home / "processes.json").read_text())
        (self.home / "processes.json").write_text(json.dumps(
            [{**entry, "host_start_time": start_ticks(os.getpid()), "started_at": time.time()}]))
        self.assertNotIn("stopped half way", self.status())
        (self.home / "processes.json").write_text("[]")  # another Hermes process wrote its own table
        for _ in range(2):
            self.assertNotIn("stopped half way", self.status())
            self.assertEqual(self.settle(self.once("--max-running", "1")).pids, [])
            self.five_minutes()


class HermesAdapterCase(ZkAutoCase):
    def ask(self, verb, **call):
        return subprocess.run([sys.executable, str(HERMES_ADAPTER), verb], capture_output=True, text=True, timeout=60,
                              env=self.env, input=json.dumps({"contract": 1, "profile": PROFILE, **call}))

    def answer(self, verb, **call):
        run = self.ask(verb, **call)
        self.assertEqual(run.returncode, 0, run.stderr)
        return json.loads(run.stdout)


class HermesAdapterTests(HermesAdapterCase):
    """What the bundled adapter answers when it is called on its own."""

    def test_an_unknown_verb_or_contract_exits_2_with_one_line(self):
        for run in (self.ask("dance"), self.ask("describe", contract=2)):
            self.assertEqual((run.returncode, run.stdout, len(run.stderr.splitlines())), (2, "", 1), run.stderr)

    def test_sessions_are_the_live_titled_ones_that_the_call_asks_for(self):
        self.seed_session("s-1", "ZIR-1", started=1000)
        self.seed_session("s-2", "test ZIR-2", started=1000)
        self.seed_session("s-3", "ZIR-3", archived=1)
        self.seed_session("s-4", None)
        self.seed_session("s-5", "ZIR-5 notes")
        (self.home / "processes.json").write_text(json.dumps([
            {"pid": os.getpid(), "notify_on_complete": True, "parent_session_id": "s-2"}]))
        ids = lambda **call: [s["id"] for s in self.answer("sessions", **call)["sessions"]]
        self.assertEqual(ids(prefix="", key_re=r"[A-Z]+-\d+"), ["s-1"])
        self.assertEqual(ids(titles=["ZIR-1", "ZIR-3", "ZIR-9"]), ["s-1"])
        self.assertEqual(self.answer("sessions", prefix="test ", key_re=r"[A-Z]+-\d+")["sessions"], [
            {"id": "s-2", "title": "test ZIR-2", "started": 1000, "cwd": str(self.folder),
             "background": True, "asking": False}])

    def test_a_background_process_counts_while_it_lives_and_not_as_a_zombie(self):
        zombie, gone = (subprocess.Popen(["/bin/sh", "-c", "exit 0"]) for _ in range(2))
        gone.wait()
        self.addCleanup(zombie.wait)
        self.assertTrue(wait_for(lambda: ended(zombie.pid)))
        rows = [("s-live", str(os.getpid()), True), ("s-quiet", os.getpid(), False), ("s-zombie", zombie.pid, True),
                ("s-gone", gone.pid, True), ("s-none", None, True)]
        for sid, *_ in rows:
            self.seed_session(sid, sid)
        (self.home / "processes.json").write_text(json.dumps(
            [{"pid": pid, "notify_on_complete": notify, "parent_session_id": sid} for sid, pid, notify in rows]))
        found = self.answer("sessions", prefix="", key_re="s-.*")["sessions"]
        self.assertEqual([s["id"] for s in found if s["background"]], ["s-live"])

    def test_a_process_that_may_wake_the_session_some_day_is_one_it_cannot_tell(self):
        watch = {"watch_patterns": ["ERROR"]}
        rows = [("s-watch", os.getpid(), watch), ("s-beat", os.getpid(), {"heartbeat_seconds": 60}),
                ("s-both", os.getpid(), watch), ("s-both", os.getpid(), {"notify_on_complete": True}),
                ("s-server", os.getpid(), {"notify_on_complete": False, "watch_patterns": []})]
        for sid in sorted({sid for sid, *_ in rows}):
            self.seed_session(sid, sid)
        (self.home / "processes.json").write_text(json.dumps(
            [{"pid": pid, "parent_session_id": sid, **more} for sid, pid, more in rows]))
        found = self.answer("sessions", prefix="", key_re="s-.*")["sessions"]
        self.assertEqual({s["id"]: s.get("background", "cannot tell") for s in found},
                         {"s-watch": "cannot tell", "s-beat": "cannot tell", "s-both": True, "s-server": False})

    def test_a_process_without_a_flag_counts_when_the_transcript_of_its_session_says_it_was_armed(self):
        gone = subprocess.Popen(["/bin/sh", "-c", "exit 0"])
        gone.wait()
        sids = ("s-armed", "s-task", "s-moved", "s-hint", "s-server", "s-silent", "s-elsewhere", "s-listed",
                "s-quoted", "s-dead")
        for sid in sids:
            self.seed_session(sid, sid)
        owner = {sid: {"parent_session_id": sid} for sid in sids}
        owner["s-task"] = {"parent_session_id": "", "owner_task_id": "s-task"}
        (self.home / "processes.json").write_text(json.dumps(
            [{"session_id": f"proc_{sid}", "pid": gone.pid if sid == "s-dead" else os.getpid(),
              "notify_on_complete": False, **owner[sid]} for sid in sids]))
        for sid in ("s-armed", "s-task", "s-dead"):
            self.transcript(sid, started(f"proc_{sid}"))
        self.transcript("s-moved", json.dumps({"output": "", "status": "yielded_to_background",
                                               "session_id": "proc_s-moved", "notify_on_complete": True}))
        self.transcript("s-hint", started("proc_s-hint") + "\n\n[Tool loop warning: a note after the result]")
        self.transcript("s-silent", started("proc_s-silent", notify=False))
        self.transcript("s-armed", started("proc_s-elsewhere"))  # the row of another session
        # `process_manage list` has every process in one result: the server is beside a job that was armed
        self.transcript("s-listed", json.dumps({"processes": [
            {"session_id": "proc_s-listed", "status": "running"},
            {"session_id": "proc_gone", "notify_on_complete": True}]}))
        self.transcript("s-quoted", started("proc_s-quoted"), role="user")
        found = self.answer("sessions", prefix="", key_re="s-.*")["sessions"]
        self.assertEqual({s["id"] for s in found if s["background"]}, {"s-armed", "s-task", "s-moved", "s-hint"})

    def test_a_turn_that_hermes_opened_itself_and_a_running_subagent_are_background_work(self):
        for sid in ("s-queued", "s-notified", "s-ours", "s-over", "s-parent", "s-crashed", "s-returned"):
            self.seed_session(sid, sid)
        gone = subprocess.Popen(["/bin/sh", "-c", "exit 0"])
        gone.wait()
        con = sqlite3.connect(self.home / "state.db")
        con.execute("CREATE TABLE session_admissions (target_session_id TEXT, status TEXT, payload_json TEXT)")
        con.executemany("INSERT INTO session_admissions VALUES (?, ?, ?)", [
            ("s-queued", "queued", "{}"), ("s-notified", "started", '{"local_automation_v1": {}}'),
            ("s-ours", "started", '{"finite": true}'), ("s-over", "terminal", "{}")])
        con.execute("CREATE TABLE async_delegations (parent_session_id TEXT, state TEXT, owner_pid INTEGER)")
        con.executemany("INSERT INTO async_delegations VALUES (?, ?, ?)", [
            ("s-parent", "running", os.getpid()), ("s-crashed", "running", gone.pid),
            ("s-returned", "completed", os.getpid())])
        con.commit()
        con.close()
        found = self.answer("sessions", prefix="", key_re="s-.*")["sessions"]
        self.assertEqual({s["id"] for s in found if s["background"]}, {"s-queued", "s-notified", "s-parent"})
        self.assertEqual({s["id"] for s in found if s["asking"]}, {"s-ours"})

    def test_without_ps_a_live_process_still_counts(self):
        hermes = mod_for_unit_tests(HERMES_ADAPTER)
        gone = subprocess.Popen(["/bin/sh", "-c", "exit 0"])
        gone.wait()
        for ps in ("raise OSError", "usage"):  # none at all, and one that does not know the options
            answer = unittest.mock.Mock(side_effect=OSError) if ps == "raise OSError" else unittest.mock.Mock(
                return_value=subprocess.CompletedProcess([], 1, "", "ps: unrecognized option: p"))
            with self.subTest(ps=ps), unittest.mock.patch.object(hermes.subprocess, "run", answer):
                self.assertEqual(hermes.running({os.getpid(), gone.pid}), {os.getpid()})

    def test_the_turn_ends_with_hermes_and_not_with_what_it_leaves_running(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        left = self.root / "left"
        self.env["FAKE_HERMES_CHAT_LEAVES"] = str(left)
        run = self.ask("run", key="ZIR-1", title="ZIR-1", session=None, prompt="Go",
                       project={"key": "ZIR", "name": "Zirkular"})
        pid = int(left.read_text())
        self.addCleanup(os.kill, pid, signal.SIGKILL)
        self.assertEqual(json.loads(run.stdout.splitlines()[-1]), {"outcome": "ended"})
        self.assertFalse(ended(pid))

    def test_a_profile_that_never_ran_has_no_sessions(self):
        self.assertEqual(self.answer("sessions", titles=["ZIR-1"]), {"sessions": []})

    def test_hermes_is_the_variable_then_path_then_the_home_folder(self):
        spare = self.fake_user_home / ".local" / "bin" / "hermes"
        spare.parent.mkdir(parents=True)
        shutil.copy2(self.bin / "hermes", spare)
        self.env["ZK_AUTO_HERMES"] = str(self.root / "missing")
        self.assertIn(f"cannot run {self.root / 'missing'}", self.ask("describe").stderr)
        del self.env["ZK_AUTO_HERMES"]
        self.assertEqual(self.answer("describe")["home"], str(self.home))
        (self.bin / "hermes").unlink()
        self.assertEqual(self.answer("describe")["home"], str(self.home))

    def test_the_old_hermes_option_still_reaches_the_detached_turn(self):
        moved = self.root / "elsewhere"
        (self.bin / "hermes").rename(moved)
        self.board.add_issue("ZIR-1")
        self.once("--hermes", str(moved))
        self.wait_chats(1)

    def resume(self, cwd):
        self.seed_session("s-1", "ZIR-1", cwd=cwd)
        run = self.ask("run", key="ZIR-1", title="ZIR-1", session="s-1", prompt="Go on",
                       project={"key": "ZIR", "name": "Zirkular"})
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertNotIn("Traceback", run.stderr)
        return run, [json.loads(line) for line in run.stdout.splitlines()]

    def test_a_title_held_by_a_live_session_is_left_to_it(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("s-live", "ZIR-1", cwd=self.folder)
        run = self.ask("run", key="ZIR-1", title="ZIR-1", session=None, prompt="Go",
                       project={"key": "ZIR", "name": "Zirkular"})
        self.assertEqual(json.loads(run.stdout.splitlines()[-1]), {"outcome": "ended"})
        self.assertEqual(self.session_rows("SELECT id FROM sessions WHERE title IS NOT NULL"), [("s-live",)])
        self.assertIn("could not title session", run.stderr)

    def test_archived_siblings_of_the_title_are_renamed_so_a_resume_lands_in_the_new_session(self):
        # `chat -c ZIR-7` prefers the newest `ZIR-7 #...`, archived too, over `ZIR-7` itself.
        self.add_project("zirkular", "Zirkular", [self.folder])
        for n, (sid, title) in enumerate([("20261101_aaaa0001", "ZIR-7"), ("20261102_bbbb0002", "ZIR-7 #2"),
                                          ("20261103_cccc0003", "ZIR-7 #2 draft"), ("20261104_dddd0004", "ZIR-70 #2"),
                                          ("20261106_ffff0006", "ZIR-70")]):
            self.seed_session(sid, title, started=1000 + n, archived=1)
        project = {"key": "ZIR", "name": "Zirkular"}
        new = self.ask("run", key="ZIR-7", title="ZIR-7", session=None, prompt="Go", project=project)
        sid = json.loads(new.stdout.splitlines()[0])["session"]
        self.assertEqual(dict(self.session_rows("SELECT id, title FROM sessions")), {
            "20261101_aaaa0001": "ZIR-7 (archived aaaa0001)", "20261102_bbbb0002": "ZIR-7 (archived bbbb0002)",
            "20261103_cccc0003": "ZIR-7 (archived cccc0003)", "20261104_dddd0004": "ZIR-70 #2", "20261106_ffff0006": "ZIR-70", sid: "ZIR-7"}, new.stderr)
        self.ask("run", key="ZIR-7", title="ZIR-7", session=sid, prompt="Go on", project=project)
        self.assertEqual(self.chats()[-1]["session"], sid)

    def test_wildcards_in_the_title_match_only_themselves(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("20261101_aaaa0001", "qa_ZIR-7", archived=1)
        self.seed_session("20261102_bbbb0002", "qaXZIR-7 #2", archived=1)
        self.ask("run", key="ZIR-7", title="qa_ZIR-7", session=None, prompt="Go", project={"key": "ZIR", "name": "Zirkular"})
        self.assertEqual(self.session_rows("SELECT title FROM sessions WHERE id = '20261102_bbbb0002'"), [("qaXZIR-7 #2",)])

    def test_a_live_numbered_sibling_keeps_its_title(self):
        self.add_project("zirkular", "Zirkular", [self.folder])
        self.seed_session("20261101_aaaa0001", "ZIR-7", archived=1)
        self.seed_session("20261105_eeee0005", "ZIR-7 #3")
        self.ask("run", key="ZIR-7", title="ZIR-7", session=None, prompt="Go", project={"key": "ZIR", "name": "Zirkular"})
        self.assertEqual(self.session_rows("SELECT title FROM sessions WHERE id = '20261105_eeee0005'"), [("ZIR-7 #3",)])

    def test_a_resume_whose_folder_exists_runs_there_with_the_prompt_as_written(self):
        run, answer = self.resume(self.folder)
        self.assertEqual(answer, [{"session": "s-1", "url": f"hermes://open/s-1?profile={PROFILE}"},
                                  {"outcome": "ended"}])
        chat = self.chats()[0]
        self.assertEqual((chat["workdir"], chat["prompt"]), (str(self.folder), "Go on"))
        argv = next(c["argv"] for c in self.hermes_calls() if c.get("argv", [""])[0] == "chat")
        self.assertEqual(argv[:5], ["chat", "--in", str(self.folder), "-c", "ZIR-1"])

    def test_a_resume_whose_folder_is_gone_makes_it_again_empty_and_says_so(self):
        gone = self.root / "moved-away" / "project"
        run, answer = self.resume(gone)
        self.assertEqual(answer[-1], {"outcome": "ended"})
        self.assertEqual(list(gone.iterdir()), [])
        chat = self.chats()[0]
        self.assertEqual(chat["workdir"], str(gone))
        self.assertTrue(chat["prompt"].endswith("Go on"), chat["prompt"])
        note = chat["prompt"].removesuffix("Go on")
        self.assertIn(str(gone), note)
        self.assertIn("empty", note)
        self.assertIn(f"{gone}, was gone", run.stderr)

    def test_a_resume_whose_folder_cannot_be_made_again_fails_and_names_it(self):
        (self.root / "a-file").write_text("in the way")
        gone = self.root / "a-file" / "project"
        _, answer = self.resume(gone)
        self.assertEqual(answer[-1]["outcome"], "failed")
        self.assertIn(str(gone), answer[-1]["reason"])
        self.assertEqual(self.chats(), [])

    @unittest.skipIf(os.geteuid() == 0, "root can search any folder")
    def test_a_resume_whose_folder_cannot_be_looked_at_fails_and_names_it(self):
        locked = self.root / "locked"
        locked.mkdir()
        gone = locked / "project"
        locked.chmod(0)
        try:  # restored before tearDown removes the root
            _, answer = self.resume(gone)
        finally:
            locked.chmod(0o755)
        self.assertEqual(answer[-1]["outcome"], "failed")
        self.assertIn(str(gone), answer[-1]["reason"])
        self.assertEqual(self.chats(), [])


# Put in front of the template's main: every call it gets goes to toy-calls.jsonl.
RECORD_CALLS = """
def _record(stream, read=json.load):
    call = read(stream)
    with open(STORE.with_name("toy-calls.jsonl"), "a") as f:
        f.write(json.dumps({"verb": sys.argv[1], **call}) + "\\n")
    return call


json.load = _record
"""


def start_ticks(pid):
    """Field 22 of /proc/<pid>/stat, which Hermes writes as `host_start_time` on Linux; None without /proc."""
    try:
        return int(pathlib.Path(f"/proc/{pid}/stat").read_bytes().rsplit(b")", 1)[1].split()[19])
    except FileNotFoundError:
        return None


class JobMemoryTests(HermesAdapterCase):
    """Each Python process on a profile rewrites processes.json from its own table, so a second one drops the
    jobs of the gateway. The adapter remembers the jobs it has seen."""

    def setUp(self):
        super().setUp()
        self.seed_session("s-1", "s-1")
        self.memory = self.home / "cache" / "zk-auto" / "jobs.json"

    def sleeper(self):
        p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
        self.sleepers.append(p)
        return p

    def job(self, process=None, **more):
        """An entry of processes.json as Hermes writes it, for a job that notifies session s-1."""
        pid = (process or self.sleeper()).pid
        return {"session_id": f"proc_{pid}", "pid": pid, "pid_scope": "host", "host_start_time": start_ticks(pid),
                "started_at": time.time(), "parent_session_id": "s-1", "owner_task_id": "s-1",
                "notify_on_complete": True, "watch_patterns": [], "heartbeat_seconds": 0, **more}

    def write(self, *jobs):
        (self.home / "processes.json").write_text(json.dumps(list(jobs)))

    def background(self):
        session, = self.answer("sessions", titles=["s-1"])["sessions"]
        return session.get("background", "cannot tell")

    def seen_then_lost(self, *jobs):
        """What the adapter says once processes.json has lost jobs that a call saw there."""
        self.write(*jobs)
        self.background()
        self.write()
        return self.background()

    def remembered(self):
        return [job["session_id"] for job in json.loads(self.memory.read_text())]

    def test_a_job_seen_once_counts_while_it_runs_also_after_processes_json_loses_it(self):
        self.assertIs(self.seen_then_lost(self.job()), True)
        self.assertIs(self.background(), True)
        (self.home / "processes.json").unlink()
        self.assertIs(self.background(), True)
        (self.home / "processes.json").write_text("{")
        self.assertIs(self.background(), True)

    def test_a_job_that_no_call_saw_does_not_count(self):
        self.write()
        self.assertIs(self.background(), False)

    def test_a_remembered_job_ends_with_its_process_and_is_forgotten(self):
        for reaped in (True, False):  # gone, and a zombie
            with self.subTest(reaped=reaped):
                process = self.sleeper()
                self.assertIs(self.seen_then_lost(self.job(process)), True)
                process.kill()
                if reaped:
                    process.wait()
                else:
                    self.assertTrue(wait_for(lambda: ended(process.pid)))
                self.assertIs(self.background(), False)
                self.assertEqual(self.remembered(), [])

    def test_a_remembered_job_does_not_count_for_another_process_with_its_pid(self):
        job = self.job()
        self.assertIs(self.seen_then_lost(job), True)
        # a PID cannot be made to come round again: the memory is made to name an earlier process
        entry, = json.loads(self.memory.read_text())
        entry["born"][1] -= 1000
        self.memory.write_text(json.dumps([entry]))
        self.assertIs(self.background(), False)
        self.assertEqual(self.remembered(), [])

    def test_a_job_whose_pid_already_was_another_process_when_first_seen_is_not_remembered(self):
        stale = self.job(started_at=time.time() - 3600)
        if stale["host_start_time"] is not None:
            stale["host_start_time"] -= 360000
        self.write(stale)
        self.assertIs(self.background(), True)  # the file is believed, as before
        self.write()
        self.assertIs(self.background(), False)

    def test_a_job_whose_entry_does_not_say_when_it_started_is_not_remembered(self):
        entry = self.job()
        del entry["host_start_time"], entry["started_at"]
        self.assertIs(self.seen_then_lost(entry), False)

    def test_a_process_in_a_sandbox_is_not_remembered(self):
        # its pid is one of the sandbox: the process of this host with that number is another
        self.assertIs(self.seen_then_lost(self.job(pid_scope="sandbox", host_start_time=None)), False)

    def test_a_remembered_job_is_classified_like_one_in_the_file(self):
        quiet = {"notify_on_complete": False}
        for case, more, expected in (("notifies", {}, True),
                                     ("watches", {**quiet, "watch_patterns": ["ERROR"]}, "cannot tell"),
                                     ("beats", {**quiet, "heartbeat_seconds": 60}, "cannot tell"),
                                     ("a server", quiet, False)):
            with self.subTest(case):
                process = self.sleeper()
                self.assertEqual(self.seen_then_lost(self.job(process, **more)), expected)
                process.kill()
                process.wait()

    def test_a_remembered_job_counts_once_the_transcript_says_it_was_armed(self):
        job = self.job(notify_on_complete=False)
        self.assertIs(self.seen_then_lost(job), False)
        self.transcript("s-1", started(job["session_id"]))
        self.assertIs(self.background(), True)

    def test_while_the_file_holds_the_job_its_entry_wins(self):
        job = self.job()
        self.write(job)
        self.assertIs(self.background(), True)
        changed = {**job, "notify_on_complete": False, "watch_patterns": ["ERROR"]}
        self.write(changed)
        self.assertEqual(self.background(), "cannot tell")
        self.write()
        self.assertEqual(self.background(), "cannot tell")

    def test_it_keeps_nothing_that_says_what_the_job_does(self):
        self.write(self.job(command="deploy --key hunter2", cwd="/srv/secret-place", watch_patterns=["sesame"],
                            session_key="telegram:12345"))
        self.background()
        kept = self.memory.read_text()
        for content in ("hunter2", "secret-place", "sesame", "12345"):
            self.assertNotIn(content, kept)

    def test_a_memory_that_cannot_be_used_changes_nothing(self):
        cache = self.home / "cache"
        breaks = {"the folder cannot be made": lambda: cache.write_text(""),
                  "the memory cannot be read or replaced": lambda: self.memory.mkdir(parents=True),
                  "the memory holds something else": lambda: self.memory.write_text('{"pid": 1}'),
                  "the memory is half a file": lambda: self.memory.write_text('[{"pid": '),
                  "its entries are not jobs": lambda: self.memory.write_text('[1, {"pid": "x"}, {"pid": 0}]')}
        for case, break_it in breaks.items():
            with self.subTest(case):
                shutil.rmtree(cache, ignore_errors=True)
                cache.unlink(missing_ok=True)
                if case != "the folder cannot be made":
                    self.memory.parent.mkdir(parents=True)
                    if self.memory.is_dir():
                        self.memory.rmdir()
                if case == "the memory cannot be read or replaced":
                    self.memory.mkdir()
                else:
                    break_it()
                self.write(self.job())
                self.assertIs(self.background(), True)

    def test_a_remembered_job_whose_start_cannot_be_read_does_not_count_and_is_kept(self):
        job = self.job()
        self.assertIs(self.seen_then_lost(job), True)
        hermes = mod_for_unit_tests(HERMES_ADAPTER)
        adapter = hermes.Hermes(PROFILE)
        adapter._home = self.home
        with unittest.mock.patch.object(hermes, "birth", return_value=None):  # its PID may be another's by now
            self.assertEqual(adapter.sessions({"titles": ["s-1"]})["sessions"][0]["background"], False)
        self.assertEqual(self.remembered(), [job["session_id"]])

    def test_a_write_that_fails_half_way_leaves_the_memory_whole(self):
        self.write(self.job())
        self.background()
        before = self.memory.read_text()
        self.write(self.job(), self.job())
        hermes = mod_for_unit_tests(HERMES_ADAPTER)
        adapter = hermes.Hermes(PROFILE)
        adapter._home = self.home

        def full_disk(path, text, *args, **kwargs):
            with open(path, "w") as file:
                file.write(text[:10])
            raise OSError("No space left on device")

        with unittest.mock.patch.object(hermes.Path, "write_text", full_disk):
            self.assertEqual(adapter.sessions({"titles": ["s-1"]})["sessions"][0]["background"], True)
        self.assertEqual(self.memory.read_text(), before)

    def test_a_call_waits_for_the_one_that_writes_and_keeps_what_it_wrote(self):
        first, second = self.job(), self.job()
        self.write(first)
        self.background()
        theirs = self.memory.read_text()
        self.memory.unlink()
        self.write(second)
        with open(self.memory.with_name("jobs.lock"), "w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            call = subprocess.Popen([sys.executable, str(HERMES_ADAPTER), "sessions"], env=self.env, text=True,
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE)
            self.sleepers.append(call)
            call.stdin.write(json.dumps({"contract": 1, "profile": PROFILE, "titles": ["s-1"]}))
            call.stdin.close()
            with self.assertRaises(subprocess.TimeoutExpired):
                call.wait(timeout=2)
            self.memory.write_text(theirs)
        with call.stdout:
            self.assertEqual(call.wait(timeout=60), 0)
        self.assertEqual(set(self.remembered()), {first["session_id"], second["session_id"]})

    def test_the_start_of_a_process_is_the_same_without_proc_in_every_time_zone(self):
        """macOS has no /proc: there `ps` says when a process started. Run here on both."""
        hermes = mod_for_unit_tests(HERMES_ADAPTER)
        process = self.sleeper()
        births = []
        for zone in ("UTC0", "XYZ-7"):
            with unittest.mock.patch.object(hermes, "BOOT_ID", self.root / "no-boot-id"), \
                    unittest.mock.patch.dict(os.environ, {"TZ": zone}):
                births.append(hermes.birth(process.pid))
        self.assertEqual(births[0], births[1])
        boot, start = births[0]
        self.assertEqual(boot, "")
        self.assertLess(abs(start - time.time()), 30)
        self.assertTrue(hermes.is_job_of({"started_at": time.time()}, births[0]))
        for unproven in ({"started_at": time.time() - 3600}, {}):
            self.assertFalse(hermes.is_job_of(unproven, births[0]))
        process.kill()
        process.wait()
        self.assertIsNone(hermes.birth(process.pid))


def template_adapter():
    """The adapter the README gives as a template: these tests run it, so it stays true."""
    return re.search(r'```python\n(#![^\n]*\n"""A harness adapter.*?)```', README.read_text(), re.S).group(1)


class AdapterCase(ZkAutoCase):
    """zk-auto on an adapter that is not Hermes: the README's template, with the functions a test changes."""

    def setUp(self):
        super().setUp()
        (self.bin / "hermes").unlink()
        self.home = self.fake_user_home / ".config" / "zk-auto" / PROFILE
        self.state_dir = self.home / "cache" / "zk-auto"
        self.store = self.fake_user_home / ".toy-harness.json"
        self.cmd = self.root / "toy-adapter"
        self.env["ZK_AUTO_HARNESS_CMD"] = str(self.cmd)
        self.adapter()

    def adapter(self, code=""):
        """Write the template; ``code`` replaces some of its functions."""
        head, main = template_adapter().split('if __name__ == "__main__":')
        # `steer` and `setup` are optional, so the template has none: a test that writes one gets it among the verbs.
        main = main.replace('"where": where}', '"where": where, '
                            '**{verb: globals()[verb] for verb in ("steer", "setup") if verb in globals()}}')
        self.cmd.write_text(head.replace("/usr/bin/env python3", sys.executable, 1) + RECORD_CALLS + code
                            + '\n\nif __name__ == "__main__":' + main)
        self.cmd.chmod(0o755)

    def calls(self, verb):
        return [c for c in complete_records(self.store.with_name("toy-calls.jsonl")) if c["verb"] == verb]

    def toy_session(self, title, **more):
        rows = json.loads(self.store.read_text()) if self.store.exists() else []
        session = {"id": f"toy-{title}", "title": title, "started": 1000 + len(rows), "background": False,
                   "asking": False, **more}
        self.store.write_text(json.dumps([r for r in rows if r["id"] != session["id"]] + [session]))
        return session["id"]

    def held_issue(self, key, **session):
        """An issue in progress that this agent holds, and its session."""
        self.toy_session(key, **session)
        self.board.add_issue(key, status="in_progress", claim={
            "member": ME, "session": f"toy:{key}", "label": "zk-auto", "stale": False})

    def turn_over(self, key, n=1):
        """Wait until every detached run that ``once`` started has ended, then expect the end of ``n`` turns in
        the log of the session ``key``; returns the log.
        ``key`` is the session's name: bare for one from before workspaces."""
        log = self.state_dir / key / "zk-auto.log"
        read = lambda: log.read_text() if log.exists() else ""
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))), f"a turn still runs:\n{read()}")
        self.assertGreaterEqual(read().count(", outcome "), n, f"no end of {key}:\n{read()}")
        return read()

    def comments(self, key):
        return [c["body"]["body"] for c in self.board.calls("POST", f"/{key}/comments")]


class AdapterContractTests(AdapterCase):
    """What an adapter is asked, and what zk-auto does with each answer."""

    def test_a_session_that_cannot_be_prepared_holds_the_issue(self):
        self.adapter("""
def sessions(call):
    if "titles" in call:
        sys.exit("the session store is locked")
    return {"sessions": []}
""")
        self.board.add_issue("ZIR-1")
        self.once()
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned)) and self.comments("ZIR-1")))
        self.assertIn("cannot prepare it", self.comments("ZIR-1")[0])
        self.assertIsNone(self.board.issues["ZIR-1"]["claim"])
        self.assertEqual(self.once().pids, [])

    def test_a_turn_that_asks_ends_the_series_of_failures(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "failed" if "FIRST" not in [s["title"] for s in load()] else "asking"}
""")
        self.board.add_issue("ZIR-1")
        self.once()
        failed = self.state_dir / named("ZIR-1") / "failed.json"
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned)) and failed.exists()))
        failed.write_text(json.dumps({**json.loads(failed.read_text()), "until": time.time() - 1}))
        self.toy_session("FIRST")
        self.once()
        self.turn_over(named("ZIR-1"), 2)
        self.assertFalse(failed.exists())

    def test_a_start_a_wake_and_a_done_issue_go_through_the_verbs(self):
        del self.env["ZK_AUTO_HARNESS_CMD"]
        cmd = ("--harness-cmd", f"{self.cmd} 'an argument'")  # the detached run must get it too
        self.adapter("sys.argv = [sys.argv[0], *sys.argv[2:]]  # drops the argument in front of the verb")
        common = {"contract": 1, "profile": PROFILE}
        self.board.add_issue("ZIR-1", title="Order the tiles")
        self.assertIn("-> a new toy session for Zirkular",
                      self.zk("status", "--profile", PROFILE, *cmd).stdout)
        self.assertEqual(self.calls("where"), [
            {"verb": "where", **common, "project": {"key": "ZIR", "name": "Zirkular"}}])
        self.once(*cmd)
        self.turn_over(named("ZIR-1"))
        self.assertEqual(self.first_claims()[0]["body"]["session"], f"toy:{named('ZIR-1')}")
        self.assertIn({"verb": "sessions", **common, "titles": [named("ZIR-1")]}, self.calls("sessions"))
        start = self.calls("run")[0]
        self.assertIn("Order the tiles", start["prompt"])
        self.assertIn(f"session `toy:{named('ZIR-1')}`", start["prompt"])
        self.assertEqual({k: v for k, v in start.items() if k != "prompt"}, {
            "verb": "run", **common, "key": "ZIR-1", "title": named("ZIR-1"), "session": None,
            "project": {"key": "ZIR", "name": "Zirkular"}})
        session = json.loads(self.store.read_text())[0]
        self.assertIn(f"{session['id']} would work on:", (self.state_dir / named("ZIR-1") / "harness.log").read_text())

        self.board.add_event("ZIR-1", "comment.created", body="The grey ones")
        self.once(*cmd)
        self.turn_over(named("ZIR-1"), 2)
        self.assertEqual(self.calls("run")[1]["session"], session["id"])
        self.assertIn("The grey ones", self.calls("run")[1]["prompt"])

        self.board.issues["ZIR-1"].update(status="done", claim=None)
        self.assertIn("issue is Done; archived session", self.once(*cmd).stdout)
        self.assertEqual(self.calls("archive"), [{"verb": "archive", **common, "title": named("ZIR-1"), "session": {
            "id": session["id"], "title": named("ZIR-1"), "started": session["started"], "cwd": None}}])

    def test_the_claim_gets_the_link_while_the_turn_still_runs(self):
        go = self.root / "go"
        self.adapter(f"""
def turn(call, sid):
    while not Path({str(go)!r}).exists():
        time.sleep(0.05)
    return {{"outcome": "ended"}}
""")
        self.board.add_issue("ZIR-1")
        self.once()
        self.assertTrue(wait_for(lambda: (self.board.issues["ZIR-1"]["claim"] or {}).get("url")))
        self.assertRegex(self.board.issues["ZIR-1"]["claim"]["url"], r"^https://toy\.example/toy-\d+$")
        self.assertNotIn(", outcome ", (self.state_dir / named("ZIR-1") / "zk-auto.log").read_text())
        go.touch()
        self.turn_over(named("ZIR-1"))

    def test_a_turn_that_ended_keeps_the_claim_whatever_else_the_adapter_printed_before(self):
        self.adapter("""
def turn(call, sid):
    print("not a record")
    print(json.dumps({"progress": 0.5}))
    print(json.dumps(["ended"]))
    return {"outcome": "ended"}
""")
        self.board.add_issue("ZIR-1")
        self.once()
        self.assertIn("outcome ended", self.turn_over(named("ZIR-1")))
        self.assertIsNotNone(self.board.issues["ZIR-1"]["claim"])
        self.assertEqual(self.comments("ZIR-1"), [])

    def test_the_outcome_counts_and_not_the_exit_code(self):
        self.adapter("""
def turn(call, sid):
    print(json.dumps({"outcome": "ended"}), flush=True)
    sys.exit(3)
""")
        self.board.add_issue("ZIR-1")
        self.once()
        self.assertIn("exited 3, outcome ended", self.turn_over(named("ZIR-1")))
        self.assertIsNotNone(self.board.issues["ZIR-1"]["claim"])

    def test_a_failed_turn_releases_the_claim_and_says_why(self):
        ways = {
            "ZIR-1": ('return {"outcome": "failed", "reason": "the workspace is locked"}', "the workspace is locked"),
            "ZIR-2": ("os.kill(os.getpid(), 9)", "exited -9 without an outcome"),
            "ZIR-3": ("sys.exit(0)", "exited 0 without an outcome"),
            "ZIR-4": ('print("{\\"outcome\\": \\"en"); sys.exit(0)', "exited 0 without an outcome"),
            "ZIR-5": ('return {"outcome": "perhaps"}', "exited 0 without an outcome"),
            "ZIR-6": ('return {"outcome": "failed"}', "the harness gave no reason"),
        }
        self.adapter("import os\n\n\ndef run(call):\n    print(json.dumps({'session': 's'}), flush=True)\n" + "".join(
            f"    if call['key'] == {key!r}:\n        {code}\n" for key, (code, _) in ways.items()))
        for key in ways:
            self.board.add_issue(key)
        self.once("--max-running", str(len(ways)))
        for key, (_, why) in ways.items():
            with self.subTest(key=key):
                self.assertTrue(wait_for(lambda: self.comments(key)))
                self.assertIn(why, self.comments(key)[0])
                self.assertIn(str(self.state_dir / named(key) / "harness.log"), self.comments(key)[0])
                self.assertIsNone(self.board.issues[key]["claim"])

    def test_a_usage_limit_makes_the_profile_wait(self):
        reset = int(time.time()) + 7200
        for key, answer, until, says in (
                ("ZIR-1", {"resets_at": None}, time.time() + 900, "tries again in 15 min"),
                ("ZIR-2", {"resets_at": reset}, reset + 60, "runs this turn again then")):
            with self.subTest(answer=answer):
                (self.state_dir / "limit.json").unlink(missing_ok=True)
                self.adapter(f"""
def turn(call, sid):
    return {{"outcome": "usage_limit", "reason": "the plan's\\n5-hour limit", **{answer!r}}}
""")
                self.board.add_issue(key)
                self.once("--max-running", "9")
                self.assertTrue(wait_for(lambda: self.comments(key)))
                self.assertIn(says, self.comments(key)[0])
                limit = json.loads((self.state_dir / "limit.json").read_text())
                self.assertAlmostEqual(limit["until"], until, delta=60)
                self.assertEqual(limit["reason"], "the plan's 5-hour limit")
                self.assertIsNotNone(self.board.issues[key]["claim"])
                self.board.issues[key].update(status="done", claim=None)

    def test_events_wait_while_the_session_asks_something_inside_the_harness(self):
        self.adapter("""
def turn(call, sid):
    change(lambda rows: [{**s, "asking": True} for s in rows])
    return {"outcome": "asking"}
""")
        self.board.add_issue("ZIR-1")
        self.once()
        self.turn_over(named("ZIR-1"))
        self.assertIsNotNone(self.board.issues["ZIR-1"]["claim"])
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        self.toy_session("ZIR-4", asking=True)
        self.board.add_issue("ZIR-4", status="in_progress")
        self.toy_session("ZIR-5", asking=True)
        self.board.add_issue("ZIR-5")
        self.board.add_event("ZIR-1", "comment.created", body="The grey ones")
        self.board.add_event("ZIR-4", "comment.created", id="c_1", body="@m_agent and here?", mentions=[ME])
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.once().pids, [])  # they outlive the pass that read them
        status = self.zk("status", "--profile", PROFILE).stdout
        self.assertRegex(status, r"waits: asking inside Toy, 1 event\(s\) pending +zirkular/ZIR-1")
        self.assertIn(f"mention {named('ZIR-4')} (by Alex) waits: asking inside Toy", status)
        self.assertRegex(status, r"waits: asking inside Toy +zirkular/ZIR-5")
        self.store.write_text(self.store.read_text().replace('"asking": true', '"asking": false'))
        self.assertEqual(len(self.once().pids), 3)
        logs = self.turn_over(named("ZIR-1"), 2) + self.turn_over("ZIR-4") + self.turn_over("ZIR-5")
        self.assertEqual(re.findall(r", outcome (\w+)", logs), ["asking"] * 4, logs)  # no turn crashed
        prompts = {c["key"]: c["prompt"] for c in self.calls("run")[1:]}
        self.assertIn("The grey ones", prompts["ZIR-1"])
        self.assertIn("comment c_1", prompts["ZIR-4"])

    ASKS = """
def turn(call, sid):
    return {"outcome": "asking", "reason": "an OK for a protected file"}
"""

    def asked(self, key, **issue):
        """Run the first turn of the issue ``key``, which asks, and return the comments on it."""
        self.adapter(self.ASKS)
        self.board.add_issue(key, **issue)
        self.once("--max-running", "9")
        self.turn_over(named(key))
        return self.comments(key)

    def test_the_comment_of_a_question_names_one_person_and_links_the_session(self):
        self.board.members.append({"id": "u_gone", "name": "Jo", "kind": "human", "revoked_at": 1})
        self.board.owners = [AGENT, OTHER]
        for key, creator, person in (("ZIR-1", HUMAN, HUMAN), ("ZIR-2", AGENT, OTHER), ("ZIR-3", "u_gone", OTHER)):
            with self.subTest(creator=creator):
                [comment] = self.asked(key, creator_id=creator)
                self.assertEqual(re.findall(r"@\{(\w+)\}", comment), [person])
                self.assertIn("an OK for a protected file", comment)
                self.assertRegex(comment, r"\]\(https://toy\.example/toy-\d+\)")
                self.assertNotIn("**Open**", comment)
                self.assertIsNotNone(self.board.issues[key]["claim"])

    def test_a_question_with_no_person_to_ask_mentions_nobody(self):
        [comment] = self.asked("ZIR-1", creator_id=AGENT)
        self.assertNotIn("@", comment)
        self.assertIn("waits for you in Toy", comment)

    def test_a_question_in_a_turn_without_the_claim_gives_no_link(self):
        self.adapter(self.ASKS)
        self.board.add_issue("ZIR-1", status="in_progress", creator_id=HUMAN)
        self.once()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-1", "comment.created", id="c_1", body="@m_agent?", mentions=[ME])
        self.once()
        self.turn_over(named("ZIR-1"))
        [comment] = self.comments("ZIR-1")
        self.assertIn(f"@{{{HUMAN}}}", comment)
        self.assertNotIn("toy.example", comment)
        self.assertNotIn("claim", comment)

    def test_a_comment_about_a_question_that_fails_changes_nothing_else(self):
        self.board.comment_failures = 1
        self.asked("ZIR-1")
        self.assertIsNotNone(self.board.issues["ZIR-1"]["claim"])
        self.assertFalse((self.state_dir / named("ZIR-1") / "failed.json").exists())
        self.assertIn("could not comment", (self.state_dir / named("ZIR-1") / "zk-auto.log").read_text())
        self.assertEqual(len(self.comments("ZIR-1")), 1)

    def test_an_issue_that_waits_for_an_answer_inside_the_harness_leaves_the_slot_to_the_next_one(self):
        self.toy_session("ZIR-1", asking=True)
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        out = self.once("--max-running", "1").stdout
        self.assertEqual([c["path"].split("/")[3] for c in self.first_claims()], ["ZIR-2"])
        self.assertNotIn("waiting for a free slot", out)

    def test_a_session_with_background_work_takes_a_slot_and_a_pass_reads_the_sessions_once(self):
        self.held_issue("ZIR-1", background=True)
        self.held_issue("ZIR-2")
        self.board.add_issue("ZIR-3")
        self.assertIn(f"waiting for a free slot (limit 1): {named('ZIR-3')}", self.once("--max-running", "1").stdout)
        asked = self.calls("sessions")
        self.assertEqual([c["prefix"] for c in asked], [""])  # one call for the whole pass
        for name in ("ZIR-1", named("ZIR-1")):  # sessions from before and after workspaces
            self.assertRegex(name, f"^{asked[0]['key_re']}$")

    def test_the_newest_session_of_a_title_is_the_one_resumed(self):
        self.held_issue("ZIR-1", started=2000)
        self.toy_session("ZIR-1", id="toy-older", started=1000)
        self.once()
        self.board.add_event("ZIR-1", "comment.created", body="Hi")
        self.once()
        self.turn_over("ZIR-1")
        self.assertEqual(self.calls("run")[0]["session"], "toy-ZIR-1")

    def test_the_model_provider_and_effort_go_to_a_new_session_only(self):
        router = self.root / "router"
        router.write_text("""#!/bin/sh\necho '{"model": "big", "provider": "acme", "reasoning": "high"}'\n""")
        router.chmod(0o755)
        self.held_issue("ZIR-2")
        self.once()
        self.board.add_issue("ZIR-1")
        self.board.add_event("ZIR-2", "comment.created", body="Hi")
        self.once("--router", str(router), "--model", "small")
        for name in (named("ZIR-1"), "ZIR-2"):
            self.turn_over(name)
        given = {c["key"]: {k: c[k] for k in ("model", "provider", "reasoning") if k in c} for c in self.calls("run")}
        self.assertEqual(given, {"ZIR-1": {"model": "big", "provider": "acme", "reasoning": "high"}, "ZIR-2": {}})

    def install_toy(self, setup="", declared=True):
        """`install` on a toy adapter that answers ``describe`` with ``declared`` as "setup"."""
        self.adapter(f"""
def describe(call):
    return {{"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": True,
             **({{}} if {declared!r} is None else {{"setup": {declared!r}}})}}

def setup(call):
    {setup or "return {}"}
""")
        return self.zk("install", "--profile", PROFILE, "--harness-cmd", str(self.cmd))

    def service(self):
        return self.fake_user_home / ".config" / "systemd" / "user" / "zk-auto@.service"

    def test_install_calls_setup_only_when_the_adapter_says_it_has_it(self):
        for declared in (None, False):
            with self.subTest(declared=declared):
                run = self.install_toy(declared=declared)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertEqual(self.calls("setup"), [])
        run = self.install_toy()
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(self.calls("setup"), [{"verb": "setup", "contract": 1, "profile": PROFILE}])

    def test_install_prints_what_setup_changed(self):
        quiet = self.install_toy()
        told = self.install_toy('return {"changed": "Toy: turned the wait off"}')
        self.assertEqual(told.returncode, 0, told.stderr)
        self.assertEqual(told.stdout.replace("Toy: turned the wait off\n", "", 1), quiet.stdout)
        self.assertNotEqual(told.stdout, quiet.stdout)

    def test_a_failed_setup_fails_the_install_with_the_reason_and_starts_nothing(self):
        for setup, declared, why in (('sys.exit("the toy config is locked")', True, "the toy config is locked"),
                                     ('return {"changed": 5}', True, "changed must be"),
                                     ("", "yes", "setup must be true or false")):
            with self.subTest(why=why):
                run = self.install_toy(setup, declared)
                self.assertEqual(run.returncode, 1, run.stdout)
                self.assertIn(why, run.stderr)
                self.assertFalse(self.service().exists())

    def test_a_harness_that_is_not_parallel_safe_runs_one_session_at_a_time(self):
        self.adapter("""
def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": False, "can_archive": True}
""")
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        run = self.once("--max-running", "3")
        self.assertEqual(len(run.pids), 1)
        self.assertEqual(run.stdout.count("Toy runs one session at a time"), 1)

    def test_a_mention_waits_while_a_harness_that_is_not_parallel_safe_runs_a_turn(self):
        self.adapter("""
def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": False, "can_archive": True}
""")
        self.board.add_issue("ZIR-2", status="in_progress")
        self.once()  # the first pass only records the end of the feed
        self.board.add_issue("ZIR-1")
        self.board.add_event("ZIR-2", "comment.created", id="c_1", body="@m_agent a question", mentions=[ME])
        self.assertIn(f"mention {named('ZIR-2')} (by", self.zk("status", "--profile", PROFILE).stdout)
        run = self.once()
        self.assertEqual(len(run.pids), 1)
        self.turn_over(named("ZIR-1"))
        self.assertEqual([c["key"] for c in self.calls("run")], ["ZIR-1"])
        self.once()
        self.turn_over(named("ZIR-2"))
        self.assertEqual([c["key"] for c in self.calls("run")], ["ZIR-1", "ZIR-2"])

    def test_a_harness_that_names_its_projects_never_claims_an_issue_of_another(self):
        self.adapter("""
def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": True, "projects": ["ZIR"]}
""")
        self.board.add_issue("ZIR-1")
        self.board.add_issue("OPS-1")
        run = self.once()
        self.turn_over(named("ZIR-1"))
        self.assertEqual([c["path"] for c in self.first_claims()], ["/api/issues/ZIR-1/claim"])
        self.assertEqual([c["key"] for c in self.calls("run")], ["ZIR-1"])
        self.assertIn("Toy does not run projects OPS", run.stdout)
        self.assertEqual(self.board.calls("POST", "/OPS-1/comments"), [])

    def test_a_harness_that_cannot_archive_keeps_its_sessions_and_says_so_once(self):
        self.adapter("""
def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": False}
""")
        self.toy_session("ZIR-1")
        self.board.add_issue("ZIR-1", status="done")
        with open(self.root / "watch.log", "w") as out:
            watch = subprocess.Popen([sys.executable, str(ZK_AUTO), "watch", "--profile", PROFILE, "--interval", "0"],
                                     env=self.env, stdout=out, stderr=out)
            self.sleepers.append(watch)
            self.assertTrue(wait_for(lambda: len(self.calls("sessions")) >= 4))
        self.assertEqual((self.root / "watch.log").read_text().count("Toy cannot archive"), 1)
        self.assertEqual(self.calls("archive"), [])
        self.assertEqual(len(self.calls("describe")), 1)

    def test_an_adapter_without_where_leaves_the_project_name_in_status(self):
        self.adapter("""
def where(call):
    print("no verb where", file=sys.stderr)
    sys.exit(2)
""")
        self.board.add_issue("ZIR-1")
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertRegex(run.stdout, r"(?m)^ +-> Zirkular$")

    def test_a_verb_that_fails_names_the_verb_and_the_adapter_and_claims_nothing(self):
        self.toy_session("ZIR-9")
        self.board.add_issue("ZIR-9", status="done")
        for verb, code, why in (
                ("archive", 'print("no verb archive", file=sys.stderr); sys.exit(2)', "does not know 'archive' (contract 1): no verb archive"),
                ("sessions", 'print("the server is down", file=sys.stderr); sys.exit(1)', "'sessions' exited 1: the server is down"),
                ("sessions", 'print("[]"); sys.exit(0)', "'sessions' gave a bad answer"),
                ("sessions", 'return {"sessions": [{"id": "s"}]}', "'sessions' gave a bad answer"),
                ("describe", 'return {"name": "Toy"}', "'describe' gave a bad answer"),
                ("describe", 'print("contract 1 is too old", file=sys.stderr); sys.exit(2)', "does not know 'describe' (contract 1): contract 1 is too old")):
            with self.subTest(verb=verb, code=code):
                self.adapter(f"\ndef {verb}(call):\n    {code}\n")
                if verb != "archive":  # the last step of a pass: the starts are over by then
                    self.board.add_issue("ZIR-1")
                run = self.zk("once", "--profile", PROFILE)
                self.assertEqual(run.returncode, 1)
                self.assertIn(why, run.stderr)
                self.assertIn(str(self.cmd), run.stderr)
                self.assertNotIn("Traceback", run.stderr)
                self.assertEqual(self.board.calls("POST", "/claim"), [])

    def test_a_describe_that_hangs_is_stopped_with_all_it_started(self):
        pid_file = self.root / "pid"
        self.adapter(f"""
def describe(call):
    import subprocess
    child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    Path({str(pid_file)!r}).write_text(str(child.pid))
    child.wait()
""")
        zk = mod_for_unit_tests()
        with unittest.mock.patch.dict(os.environ, self.env, clear=True), \
                unittest.mock.patch.dict(zk.VERB_TIMEOUT, {"describe": 3}):
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                self.assertEqual(zk.main(["once", "--profile", PROFILE]), 1)
        self.assertIn("'describe' took longer than 3 s", err.getvalue())
        self.assertTrue(wait_for(lambda: ended(pid_file.read_text()), timeout=5))

    def test_the_home_and_the_env_file_of_describe_hold_the_state_and_the_token(self):
        home, env_file = self.root / "toy-home", self.root / "toy.env"
        for given, token_in in (({"home": str(home)}, home / ".env"),
                                ({"home": str(home), "env_file": str(env_file)}, env_file)):
            with self.subTest(given=given):
                shutil.rmtree(home, ignore_errors=True)
                home.mkdir()
                self.adapter(f"""
def describe(call):
    return {{"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": True, **{given!r}}}
""")
                self.env.pop("ZIRKULAR_TOKEN", None)
                self.assertIn(str(token_in), self.zk("once", "--profile", PROFILE).stderr)
                token_in.write_text(f"ZIRKULAR_TOKEN={TOKEN}\n")
                self.once()
                self.assertTrue((home / "cache" / "zk-auto" / "feed.cursor").exists())

    def test_without_a_home_config_and_state_are_under_the_users_config_folder(self):
        del self.env["ZIRKULAR_TOKEN"]
        for env, config in (({}, self.fake_user_home / ".config"),
                            ({"XDG_CONFIG_HOME": str(self.root / "xdg")}, self.root / "xdg")):
            with self.subTest(env=env):
                home = config / "zk-auto" / PROFILE
                home.mkdir(parents=True)
                (home / ".env").write_text(f"ZIRKULAR_TOKEN={TOKEN}\n")
                self.once(env=env)
                self.assertTrue((home / "cache" / "zk-auto" / "feed.cursor").exists())


class FallbackAdapterTests(AdapterCase):
    """The fallback on an adapter that is not Hermes. A new session with a model hits the limit."""

    LIMITED = """
def turn(call, sid):
    return {"outcome": "usage_limit" if call.get("model") else "ended"}
"""

    def sessions_in_store(self):
        return json.loads(self.store.read_text())

    def hit(self, code="", key="ZIR-1", wait=True):
        self.adapter(self.LIMITED + code)
        self.board.add_issue(key)
        run = self.once("--model", "big")
        if wait:
            self.turn_over(named(key))
        return run

    def log_of(self, key="ZIR-1"):
        return (self.state_dir / named(key) / "zk-auto.log").read_text()

    def test_a_harness_that_cannot_archive_gets_a_newer_session_of_the_same_title(self):
        self.hit('''
def describe(call):
    return {"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": False}
''')
        self.assertEqual([(c["session"], c.get("model")) for c in self.calls("run")], [(None, "big"), (None, None)])
        self.assertEqual(self.calls("archive"), [])
        old, new = self.sessions_in_store()
        self.assertEqual((old["title"], new["title"]), (named("ZIR-1"), named("ZIR-1")))
        self.board.add_event("ZIR-1", "comment.created", body="Go on")
        self.once("--model", "big")
        self.turn_over(named("ZIR-1"), 3)
        self.assertEqual(self.calls("run")[2]["session"], new["id"])

    def test_when_the_harness_does_not_archive_there_is_no_second_session_and_the_profile_waits(self):
        self.hit('''
def turn(call, sid):
    return {"outcome": "usage_limit", "resets_at": time.time() + 5 * 86400}


def archive(call):
    return {"archived": False}
''')
        self.assertEqual(len(self.calls("run")), 1)
        limit = json.loads((self.state_dir / "limit.json").read_text())
        self.assertLess(limit["until"], time.time() + 1000)  # the backoff, not the reset in five days
        self.assertEqual(len(self.sessions_in_store()), 1)
        self.assertEqual(json.loads((self.state_dir / "limit.json").read_text())["key"], named("ZIR-1"))
        self.assertTrue((self.state_dir / named("ZIR-1") / "retry.json").exists())
        self.assertEqual(self.comments("ZIR-1"),
                         ["Usage limit reached. zk-auto keeps the claim and tries again in 15 min."])
        self.assertIn("did not archive", self.log_of())

    def test_a_run_that_dies_between_the_archive_and_the_new_session_loses_no_turn(self):
        once = self.root / "died"
        self.hit('''
def run(call):
    import os
    if not call.get("model") and not Path(%r).exists():
        Path(%r).touch()
        os.kill(os.getppid(), 9)
        sys.exit(1)
    sid = call["session"] or f"toy-{time.time_ns()}"
    change(lambda rows: rows + [{"id": sid, "title": call["title"], "started": time.time()}])
    print(json.dumps({"session": sid}), flush=True)
    return turn(call, sid)
''' % (str(once), str(once)), wait=False)
        self.assertTrue(wait_for(lambda: once.exists() and all(map(ended, self.spawned))), self.log_of())
        self.assertEqual(self.sessions_in_store(), [])  # the old one is archived, the new one never came
        self.once("--model", "big")
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))))
        again = self.calls("run")[-1]
        self.assertEqual((again["session"], again.get("model")), (None, None))
        self.assertTrue(again["prompt"].startswith(REPLACES), again["prompt"][:200])
        self.assertEqual(again["prompt"].count(REPLACES), 1)
        self.assertEqual([s["title"] for s in self.sessions_in_store()], [named("ZIR-1")])
        self.assertFalse((self.state_dir / named("ZIR-1") / "retry.json").exists())
        self.assertEqual(len(self.comments("ZIR-1")), 1)

    def gated(self):
        """Start ZIR-1 on a limited turn that ends only once the test touches the returned file."""
        go = self.root / "go"
        self.hit('''
def turn(call, sid):
    while not Path(%r).exists():
        time.sleep(0.05)
    return {"outcome": "usage_limit" if call.get("model") else "ended"}
''' % str(go), wait=False)
        self.assertTrue(wait_for(lambda: self.calls("run")))
        return go

    def test_an_issue_that_left_the_work_during_the_turn_is_not_run_again(self):
        go = self.gated()
        self.board.issues["ZIR-1"].update(status="done", claim=None)  # the server ends a claim with Done
        go.touch()
        self.turn_over(named("ZIR-1"))
        self.assertEqual(len(self.calls("run")), 1)
        self.assertFalse((self.state_dir / named("ZIR-1") / "retry.json").exists())
        self.assertFalse((self.state_dir / "limit.json").exists())
        self.assertEqual(self.comments("ZIR-1"), [])

    def test_a_paused_issue_goes_on_on_the_default_once_it_is_resumed(self):
        go = self.gated()
        self.board.issues["ZIR-1"]["paused_at"] = 1
        go.touch()
        self.turn_over(named("ZIR-1"))
        self.once("--model", "big")
        self.assertEqual(len(self.calls("run")), 1)
        self.board.issues["ZIR-1"]["paused_at"] = None
        self.once("--model", "big")
        self.turn_over(named("ZIR-1"), 2)
        self.assertEqual([(c["session"], c.get("model")) for c in self.calls("run")[1:]], [(None, None)])
        self.assertEqual(len(self.comments("ZIR-1")), 1)

    def test_while_the_profile_waits_the_turn_is_saved_and_not_run_on_the_default(self):
        go = self.gated()
        self.state_dir.mkdir(parents=True, exist_ok=True)
        limit = {"until": time.time() + 600, "reason": "429", "attempt": 1, "key": "zirkular/ZIR-9", "notified": []}
        (self.state_dir / "limit.json").write_text(json.dumps(limit))
        go.touch()
        self.turn_over(named("ZIR-1"))
        self.assertEqual(len(self.calls("run")), 1)
        self.assertTrue((self.state_dir / named("ZIR-1") / "retry.json").exists())
        self.assertEqual(json.loads((self.state_dir / "limit.json").read_text()), limit)


class AdapterInstallTests(AdapterCase):
    """`install --harness-cmd`: the adapter of one profile, in a drop-in of its own."""

    def setUp(self):
        super().setUp()
        del self.env["ZK_AUTO_HARNESS_CMD"]
        (self.bin / "hermes").write_text(FAKE_HERMES.replace("__PYTHON__", sys.executable))
        (self.bin / "hermes").chmod(0o755)
        (self.root / "home").mkdir(exist_ok=True)
        self.dropin = (self.fake_user_home / ".config/systemd/user" / f"zk-auto@{PROFILE}.service.d" / "harness.conf")

    def install(self, *extra, env=None):
        run = self.zk("install", "--profile", PROFILE, *extra, env=env)
        self.assertEqual(run.returncode, 0, run.stderr)
        return run

    def test_it_is_a_drop_in_of_that_profile_and_the_template_has_none(self):
        self.adapter("sys.argv = [sys.argv[0], sys.argv[-1]]  # drops the arguments in front of the verb")
        self.install("--harness-cmd", f"{self.cmd} --folder '100% mine'")
        self.assertEqual(self.dropin.read_text(),
                         f'[Service]\nEnvironment="ZK_AUTO_HARNESS_CMD={self.cmd} --folder \'100%% mine\'"\n')
        self.assertNotIn("HARNESS", (self.dropin.parents[1] / "zk-auto@.service").read_text())

    def test_installing_without_it_goes_back_to_the_default_and_ignores_the_shell_variable(self):
        router = self.root / "router"
        router.write_text("#!/bin/sh\necho '{}'\n")
        router.chmod(0o755)
        self.install("--harness-cmd", str(self.cmd), "--router", str(router))
        self.install("--router", str(router), env={"ZK_AUTO_HARNESS_CMD": str(self.cmd)})
        self.assertFalse(self.dropin.exists())
        self.assertTrue(self.dropin.with_name("router.conf").exists())

    def test_uninstall_removes_it_with_its_folder(self):
        self.install("--harness-cmd", str(self.cmd))
        self.assertEqual(self.zk("uninstall", "--profile", PROFILE).returncode, 0)
        self.assertFalse(self.dropin.parent.exists())

    def test_it_must_be_an_executable_file(self):
        self.cmd.chmod(0o644)
        run = self.zk("install", "--profile", PROFILE, "--harness-cmd", str(self.cmd))
        self.assertEqual(run.returncode, 1)
        self.assertIn("--harness-cmd: ", run.stderr)
        self.assertIn("not an executable file", run.stderr)
        self.assertFalse(self.dropin.exists())

    def test_without_systemctl_the_foreground_command_carries_it(self):
        (self.bin / "systemctl").unlink()
        self.assertIn(f"watch --profile {PROFILE} --harness-cmd {self.cmd}",
                      self.install("--harness-cmd", str(self.cmd)).stdout)


class ProtectedFolderTests(AdapterCase):
    """macOS lets a service write in some folders and not read there, so `install` makes none for them."""

    platform = "darwin"

    def setUp(self):
        super().setUp()
        self.user = self.fake_user_home
        self.agents = self.user / "Library" / "LaunchAgents"
        self.plist = self.agents / f"com.uesteibar.zk-auto.{PROFILE}.plist"

    def install(self, *folders, env=None, tool=ZK_AUTO):
        """`install` with an adapter whose sessions work in ``folders``; with none it does not say."""
        said = f"'folders': {[str(f) for f in folders]!r}" if folders else ""
        self.adapter(f"""
_describe = describe


def describe(call):
    return {{**_describe(call), {said}}}
""")
        run = subprocess.run([sys.executable, "-c", ON_PLATFORM, self.platform, str(tool), "install", "--profile", PROFILE,
                              "--harness-cmd", str(self.cmd)], capture_output=True, text=True, timeout=60,
                             env={**self.env, "PYTHONDONTWRITEBYTECODE": "1", **(env or {})})
        self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def loaded(self):
        store = self.root / "launchd.json"
        return "loaded" in json.loads(store.read_text()).values() if store.exists() else False

    def refused(self, *folders, **more):
        said = self.install(*folders, **more)
        self.assertIn("No service installed", said)
        self.assertFalse(self.plist.exists(), said)
        self.assertFalse(self.loaded())
        return said

    def test_a_project_in_each_protected_place_gets_the_foreground_command(self):
        for folder, place in ((self.user / "Documents" / "acme", "Documents"), (self.user / "Desktop", "Desktop"),
                              (self.user / "Downloads" / "a" / "b", "Downloads"),
                              (self.user / "Library/Mobile Documents/com~apple~CloudDocs/acme", "iCloud Drive"),
                              ("/Volumes/Big Disk/acme", "another disk"),
                              (self.user / "documents" / "acme", "Documents"), ("/volumes/usb/acme", "another disk")):
            with self.subTest(folder=folder):
                said = self.refused(self.user / "code" / "fine", folder)
                self.assertIn(f"{folder}", said)
                self.assertIn(place, said)
                self.assertNotIn("fine", said)
                self.assertIn(f"  {ZK_AUTO} watch --profile {PROFILE} --harness-cmd {self.cmd}\n", said)

    def test_a_link_counts_by_where_it_leads(self):
        real = self.user / "Documents" / "acme"
        real.mkdir(parents=True)
        (self.user / "acme").symlink_to(real)
        said = self.refused(self.user / "acme")
        self.assertIn(str(self.user / "acme"), said)
        self.assertIn(str(real), said)
        (self.user / "code").mkdir()
        (self.user / "Documents" / "code").symlink_to(self.user / "code")
        self.install(self.user / "Documents" / "code")
        self.assertTrue(self.plist.exists())

    def test_folders_next_to_one_and_the_home_itself_are_fine(self):
        for folder in (self.user / "Documents-old", self.user / "code" / "Documents", self.user / "Library" / "acme",
                       self.user, "/VolumesOld/acme"):
            with self.subTest(folder=folder):
                self.install(folder)
                self.assertTrue(self.loaded())

    def test_an_adapter_that_does_not_say_its_folders_gets_a_service(self):
        self.install()
        self.assertTrue(self.loaded())

    def test_the_folders_must_be_full_paths(self):
        for answer in ("['code/acme']", "'/acme'", "[1]"):
            with self.subTest(answer=answer):
                self.adapter(f"_describe = describe\n\n\ndef describe(call):\n    return {{**_describe(call), 'folders': {answer}}}\n")
                run = self.zk("install", "--profile", PROFILE, "--harness-cmd", str(self.cmd))
                self.assertEqual(run.returncode, 1)
                self.assertIn("folders must be", run.stderr)

    def test_the_projects_of_harness_json_count(self):
        folder = self.user / "Documents" / "acme"
        folder.mkdir(parents=True)
        self.home.mkdir(parents=True)
        (self.home / "harness.json").write_text(json.dumps({"projects": {"ZIR": str(folder)}}))
        (self.bin / "pi").write_text(FAKE_PI.replace("__PYTHON__", sys.executable))
        (self.bin / "pi").chmod(0o755)
        run = self.zk("install", "--profile", PROFILE, "--harness", "pi")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn(str(folder), run.stdout)
        self.assertFalse(self.plist.exists())

    def test_zk_auto_itself_in_one_counts_and_the_command_can_be_pasted(self):
        tool = self.user / "Library" / "Mobile Documents" / "zk-auto"
        shutil.copytree(ZK_AUTO.parent, tool, ignore=shutil.ignore_patterns("__pycache__"))
        said = self.refused(tool=tool / "zk-auto")
        self.assertIn(str(tool), said)
        self.assertIn(f"  '{tool / 'zk-auto'}' watch --profile {PROFILE}", said)

    def test_the_service_of_an_earlier_install_is_removed(self):
        self.install(self.user / "code")
        self.assertTrue(self.loaded())
        said = self.refused(self.user / "Documents" / "acme")
        self.assertIn("stopped com.uesteibar.zk-auto", said)
        self.assertIn(f"removed {self.plist}", said)
        self.assertNotIn("removed", self.refused(self.user / "Documents" / "acme"))

    def test_an_earlier_one_goes_also_when_nobody_is_logged_in_on_the_screen(self):
        self.install(self.user / "code")
        (self.root / "launchd.json").unlink()
        self.refused(self.user / "Documents" / "acme", env={"FAKE_LAUNCHD_NO_SESSION": "1"})

    def test_on_linux_none_of_this_changes_anything(self):
        self.platform = "linux"
        plain = self.install()
        self.assertEqual(self.install(self.user / "Documents" / "acme", "/Volumes/Big Disk/acme"), plain)
        self.assertIn(f"enabled and started zk-auto@{PROFILE}.service", plain)


class NamedHarnessTests(ZkAutoCase):
    """`--harness NAME`: one of the bundled adapters, here Pi with a fake `pi`."""

    NAMES = ("hermes", "t3-code", "pi", "claude-code", "codex", "opencode")

    def setUp(self):
        super().setUp()
        (self.bin / "hermes").unlink()
        home = self.fake_user_home / ".config" / "zk-auto" / PROFILE
        home.mkdir(parents=True)
        (home / "harness.json").write_text(json.dumps({"projects": {"ZIR": str(self.folder)}}))
        self.state_dir = home / "cache" / "zk-auto"
        (self.bin / "pi").write_text(FAKE_PI.replace("__PYTHON__", sys.executable))
        (self.bin / "pi").chmod(0o755)
        self.dropin = (self.fake_user_home / ".config/systemd/user" / f"zk-auto@{PROFILE}.service.d" / "harness.conf")

    def refused(self, *args, env=None):
        run = self.zk(*args, "--profile", PROFILE, env=env)
        self.assertEqual(run.returncode, 1, run.stdout + run.stderr)
        return run.stderr

    def test_a_name_runs_the_bundled_adapter_also_in_the_detached_run(self):
        self.board.add_issue("ZIR-1", title="Order the tiles")
        self.once("--harness", "pi")
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))))
        self.assertIn(", outcome ended", (self.state_dir / named("ZIR-1") / "zk-auto.log").read_text())
        self.assertEqual(self.first_claims()[0]["body"]["session"], f"pi:{named('ZIR-1')}")

    def test_the_variable_names_it_and_a_flag_beats_the_other_variable(self):
        self.board.add_issue("ZIR-1")
        for flags, env in (((), {"ZK_AUTO_HARNESS": "pi"}),
                           (("--harness", "pi"), {"ZK_AUTO_HARNESS_CMD": "/no/such/adapter"})):
            run = self.zk("status", "--profile", PROFILE, *flags, env=env)
            self.assertIn(f"Pi in {self.folder}", run.stdout, run.stderr)

    def test_an_unknown_name_lists_the_bundled_ones_and_the_way_to_another(self):
        for command in (("status", "--harness", "claud"), ("install", "--harness", "claud")):
            said = self.refused(*command)
            for name in self.NAMES:
                self.assertIn(name, said)
            self.assertIn("--harness-cmd", said)
            self.assertIn("A template", said)
        self.assertFalse(self.dropin.exists())

    def test_a_name_and_a_command_are_one_too_many(self):
        both = ("--harness", "pi", "--harness-cmd", "/bin/true")
        self.assertIn("--harness-cmd", self.refused("status", *both))
        self.assertIn("--harness-cmd", self.refused("install", *both))
        env = {"ZK_AUTO_HARNESS": "pi", "ZK_AUTO_HARNESS_CMD": "/bin/true"}
        self.assertIn("ZK_AUTO_HARNESS_CMD", self.refused("status", env=env))

    def test_install_writes_the_name_in_the_drop_in_and_uninstall_removes_it(self):
        run = self.zk("install", "--profile", PROFILE, "--harness", "pi")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(self.dropin.read_text(), '[Service]\nEnvironment="ZK_AUTO_HARNESS=pi"\n')
        self.assertEqual(self.zk("uninstall", "--profile", PROFILE).returncode, 0)
        self.assertFalse(self.dropin.parent.exists())

    def test_installing_without_it_goes_back_to_the_default_and_ignores_the_shell_variable(self):
        (self.bin / "hermes").write_text(FAKE_HERMES.replace("__PYTHON__", sys.executable))
        (self.bin / "hermes").chmod(0o755)
        (self.root / "home").mkdir(exist_ok=True)
        self.assertEqual(self.zk("install", "--profile", PROFILE, "--harness", "pi").returncode, 0)
        run = self.zk("install", "--profile", PROFILE, env={"ZK_AUTO_HARNESS": "pi"})
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertFalse(self.dropin.exists())

    def test_without_systemctl_the_foreground_command_carries_the_name(self):
        (self.bin / "systemctl").unlink()
        run = self.zk("install", "--profile", PROFILE, "--harness", "pi")
        self.assertIn(f"watch --profile {PROFILE} --harness pi", run.stdout, run.stderr)


class RunLockTests(AdapterCase):
    """A session runs as long as its `_run` holds its lock, and no longer."""

    def setUp(self):
        super().setUp()
        self.go = self.root / "go"
        self.waits_for_go = f"""
def turn(call, sid):
    go = Path({str(self.go)!r})
    while not go.exists() and go.parent.exists():  # the folder goes with the test
        time.sleep(0.02)
    return {{"outcome": "ended"}}
"""

    def status(self, *extra):
        run = self.zk("status", "--profile", PROFILE, *extra)
        self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def by_hand(self, ref, *extra):
        """`_run` as a person starts it: with no lock to inherit."""
        folder = self.state_dir / ref
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "prompt.md").write_text("Go")
        run = subprocess.Popen([sys.executable, str(ZK_AUTO), "--profile", PROFILE, *extra, "_run", ref],
                               env=self.env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        self.addCleanup(run.stdout.close)
        self.sleepers.append(run)
        return run

    def passes(self, n):
        """``n`` passes of as many processes, at the same moment."""
        runs = [subprocess.Popen([sys.executable, str(ZK_AUTO), "once", "--profile", PROFILE], env=self.env,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) for _ in range(n)]
        said = [run.communicate(timeout=60)[0] for run in runs]
        self.assertEqual([run.returncode for run in runs], [0] * n, said)
        self.spawned += [int(pid) for text in said for pid in re.findall(r"\(pid (\d+)", text)]
        return said

    def test_passes_at_the_same_moment_start_an_issue_once(self):
        self.board.add_issue("ZIR-1")  # its turn is over at once: a late pass must not start it again
        self.passes(6)
        self.assertEqual(len(self.spawned), 1)
        self.turn_over(named("ZIR-1"))
        self.assertEqual(len(self.calls("run")), 1)

    def test_a_slow_pass_does_not_start_what_another_pass_started_and_finished(self):
        looks, over = self.root / "looks", self.root / "over"
        looks.mkdir()
        # A pass asks for the sessions after it read the board. Two that get there together go on one after
        # the other: the second when the turn of the first is over, and its run lock free.
        self.adapter(f"""
_sessions = sessions


def sessions(call):
    if "prefix" in call:
        look = Path({str(looks)!r}) / str(time.time_ns())
        look.touch()
        end = time.time() + 2
        while len(list(look.parent.iterdir())) < 2 and time.time() < end:
            time.sleep(0.02)
        while look != min(look.parent.iterdir()) and not Path({str(over)!r}).exists():
            time.sleep(0.02)
        time.sleep(0.5 if look != min(look.parent.iterdir()) else 0)
    return _sessions(call)


def turn(call, sid):
    Path({str(over)!r}).touch()
    return {{"outcome": "ended"}}
""")
        self.board.add_issue("ZIR-1")
        self.passes(2)
        self.assertEqual(len(self.spawned), 1)

    def test_passes_at_the_same_moment_deliver_a_wake_once(self):
        self.held_issue("ZIR-1")
        self.once()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-1", "comment.created", body="The grey ones")
        self.passes(6)
        self.assertEqual(len(self.spawned), 1)

    def test_a_pass_sees_a_session_as_soon_as_spawn_returns(self):
        zk = mod_for_unit_tests()
        silent = self.root / "silent"  # a `_run` that has not got to its first line yet
        silent.write_text("#!/bin/sh\nexec /bin/sleep 60\n")
        silent.chmod(0o755)
        args = zk.parse(["--profile", PROFILE, "--state-dir", str(self.state_dir), "once"])
        self.state_dir.mkdir(parents=True)
        issue = zk.Issue(FIRST, "ZIR-1", "ZIR-1", "toy:ZIR-1")  # a name from before workspaces
        with unittest.mock.patch.object(zk.sys, "executable", str(silent)):
            pid = zk.spawn(args, issue, "Go")
            self.addCleanup(os.waitpid, pid, 0)
            self.addCleanup(os.kill, pid, signal.SIGKILL)
            self.assertEqual(zk.live_runs(args), {named("ZIR-1")})
            self.assertIsNone(zk.spawn(args, issue, "Go"))

    def test_a_killed_run_is_free_at_once_also_while_its_harness_goes_on(self):
        self.adapter(self.waits_for_go)
        self.board.add_issue("ZIR-1")
        pid = self.once().pids[0]
        self.assertTrue(wait_for(lambda: self.calls("run")))
        self.assertRegex(self.status(), rf"working +{named('ZIR-1')}")
        os.kill(pid, signal.SIGKILL)
        self.assertTrue(wait_for(lambda: ended(pid)))
        self.assertRegex(self.status(), rf"idle \(waits\) +{named('ZIR-1')}")
        self.go.touch()

    def test_what_the_harness_leaves_running_does_not_count_as_the_session(self):
        left = self.root / "left"
        for key, inherits in (("ZIR-1", "stdout=sys.stderr"), ("ZIR-2", "")):  # and one that keeps the adapter's stdout
            with self.subTest(inherits=inherits):
                self.adapter(f"""
import subprocess


def turn(call, sid):
    child = subprocess.Popen(["/bin/sleep", "60"], close_fds=False, start_new_session=True, {inherits})
    with open({str(left)!r}, "a") as f:
        f.write(f"{{child.pid}}\\n")
    return {{"outcome": "ended"}}
""")
                self.board.add_issue(key)
                self.once()
                self.assertTrue(wait_for(left.exists))
                self.assertIn("outcome ended", self.turn_over(named(key)))
                pid = int(left.read_text().splitlines()[-1])
                self.addCleanup(os.kill, pid, signal.SIGKILL)
                self.assertFalse(ended(pid))
                self.assertRegex(self.status(), rf"idle \(waits\) +{named(key)}")

    def test_a_lock_file_that_nobody_holds_means_nothing(self):
        lock = self.run_lock("ZIR-1")
        lock.parent.mkdir(parents=True)
        lock.write_text(str(os.getpid()))
        self.board.add_issue("ZIR-1")
        self.assertEqual(len(self.once().pids), 1)

    def test_a_run_of_another_state_folder_does_not_count(self):
        self.held_issue("ZIR-1")
        self.live_run("ZIR-1")
        self.assertRegex(self.status(), rf"working +{named('ZIR-1')}")
        self.assertRegex(self.status("--state-dir", str(self.root / "other")), rf"idle \(waits\) +{named('ZIR-1')}")

    def test_a_run_started_by_hand_counts_and_a_second_one_is_refused(self):
        self.adapter(self.waits_for_go)
        self.held_issue("ZIR-1")
        first = self.by_hand("ZIR-1")  # the bare key: an issue of the first workspace
        self.assertTrue(wait_for(lambda: self.calls("run")))
        self.assertRegex(self.status(), rf"working +{named('ZIR-1')}")
        second = self.by_hand(named("ZIR-1"))
        self.assertIn(f"a session of {named('ZIR-1')} runs already", second.communicate(timeout=60)[0])
        self.assertEqual(second.returncode, 1)
        self.go.touch()
        self.assertEqual(first.wait(timeout=60), 0)
        self.assertEqual(len(self.calls("run")), 1)
        self.assertRegex(self.status(), rf"stopped half way: waits 5 minutes, until {CLOCK} +{named('ZIR-1')}")

    def test_looking_at_the_locks_never_stops_a_start(self):
        zk = mod_for_unit_tests()
        args = zk.parse(["--profile", PROFILE, "--state-dir", str(self.state_dir), "once"])
        self.state_dir.mkdir(parents=True)
        self.run_lock("ZIR-1").parent.mkdir(parents=True)
        self.run_lock("ZIR-1").touch()
        looks = [subprocess.Popen([sys.executable, "-c", (
            "import importlib.util, sys, time\nfrom importlib.machinery import SourceFileLoader\n"
            f"loader = SourceFileLoader('zk', {str(ZK_AUTO)!r})\n"
            "zk = importlib.util.module_from_spec(importlib.util.spec_from_loader('zk', loader))\nloader.exec_module(zk)\n"
            f"args = zk.parse(['--profile', 'p', '--state-dir', {str(self.state_dir)!r}, 'status'])\n"
            "print('looking', flush=True)\nwhile True: zk.live_runs(args)")], stdout=subprocess.PIPE,
            env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"}) for _ in range(3)]
        self.sleepers += looks
        for look in looks:
            self.addCleanup(look.stdout.close)
            look.stdout.readline()
        for _ in range(300):
            with zk.run_lock(args, named("ZIR-1")) as lock:
                self.assertTrue(lock)


class SteerTests(AdapterCase):
    """What arrives while a turn of an issue runs goes into that turn, when the adapter can do that."""

    def setUp(self):
        super().setUp()
        self.said = self.root / "steer.json"
        self.steers()

    def steers(self, describes=True):
        """An adapter with ``steer``, which answers what ``steer_says`` put there."""
        self.adapter(f"""
def describe(call):
    return {{"name": "Toy", "claim_prefix": "toy", "parallel_safe": True, "can_archive": True, "steers": {describes}}}


def steer(call):
    said = Path({str(self.said)!r})
    answer = json.loads(said.read_text()) if said.exists() else {{"delivered": True}}
    if answer == "fail":
        sys.exit("the harness is away")
    return answer
""")

    def steer_says(self, answer):
        self.said.write_text(json.dumps(answer))

    def working(self, key="ZIR-1", live=True, **session):
        """A held issue whose turn runs: zk-auto's own, unless not ``live``."""
        self.held_issue(key, **session)
        self.once()  # the first pass only records the end of the feed
        return self.live_run(key) if live else None

    def comment(self, key="ZIR-1", body="The grey ones", **more):
        self.board.add_event(key, "comment.created", id="c_1", body=body, **more)

    def pending(self, key="ZIR-1"):
        path = self.state_dir / key / "pending.json"
        return [e["line"] for e in json.loads(path.read_text())] if path.exists() else []

    def over(self, turn):
        turn.kill()
        turn.wait()

    def prompts(self):
        return [c.get("prompt") for c in self.calls("steer")]

    def test_a_comment_goes_into_the_running_turn_once(self):
        self.working()
        self.comment()
        run = self.once()
        [call] = self.calls("steer")
        prompt = call.pop("prompt")
        self.assertEqual(call, {"verb": "steer", "contract": 1, "profile": PROFILE, "title": "ZIR-1",
                                "session": {"id": "toy-ZIR-1", "title": "ZIR-1"}})
        for text in ("ZIR-1", 'Alex commented: "The grey ones"', "read the issue", "`reply_to`", "is not the answer",
                     "stop now"):
            self.assertIn(text, " ".join(prompt.split()))
        self.assertEqual(self.pending(), [])
        self.assertIn("ZIR-1", run.stdout)
        self.once()
        self.assertEqual(len(self.calls("steer")), 1)
        self.assertEqual(self.calls("run"), [])

    def test_what_is_not_delivered_waits_and_goes_out_when_the_turn_ends(self):
        turn = self.working()
        self.steer_says({"delivered": False})
        self.comment()
        self.once()
        self.assertEqual(len(self.pending()), 1)
        self.over(turn)
        self.once()
        self.turn_over("ZIR-1")
        self.assertIn("The grey ones", self.calls("run")[0]["prompt"])
        self.assertEqual(self.pending(), [])

    def test_what_is_on_its_way_is_asked_about_and_not_sent_again(self):
        self.working()
        self.steer_says({"delivered": False, "receipt": {"row": 7}})
        self.comment()
        self.once()
        self.once()
        sent, asked = self.calls("steer")
        self.assertIn("The grey ones", sent["prompt"])
        self.assertEqual((asked["receipt"], "prompt" in asked), ({"row": 7}, False))
        self.assertEqual(len(self.pending()), 1)
        self.board.add_event("ZIR-1", "comment.created", id="c_2", body="And the blue ones")
        self.once()
        second = self.prompts()[-1]
        self.assertIn("And the blue ones", second)
        self.assertNotIn("The grey ones", second)
        self.steer_says({"delivered": True})
        self.assertIn("ZIR-1: 2 event(s) sent into the running turn", self.once().stdout)
        self.assertEqual(self.pending(), [])

    def test_what_was_on_its_way_to_a_turn_that_ended_without_it_is_woken(self):
        turn = self.working()
        self.steer_says({"delivered": False, "receipt": "r1"})
        self.comment()
        self.once()
        self.over(turn)
        self.steer_says({"delivered": False})
        self.once()
        self.turn_over("ZIR-1")
        self.assertEqual(self.calls("steer")[-1]["receipt"], "r1")
        self.assertIn("The grey ones", self.calls("run")[0]["prompt"])

    def test_an_adapter_that_does_not_steer_is_never_asked_to(self):
        self.steers(describes=False)
        self.working()
        self.comment()
        self.once()
        self.assertEqual(self.calls("steer"), [])
        self.assertEqual(len(self.pending()), 1)

    def test_an_idle_session_is_woken_as_before(self):
        self.working(live=False)
        self.comment()
        self.once()
        self.turn_over("ZIR-1")
        self.assertEqual(self.calls("steer"), [])
        self.assertIn("The grey ones", self.calls("run")[0]["prompt"])

    def test_a_turn_the_harness_opened_itself_gets_the_event_instead_of_a_wake(self):
        self.working(live=False, background=True)
        self.comment()
        self.once()
        self.assertEqual(len(self.calls("steer")), 1)
        self.assertEqual((self.calls("run"), self.pending(), self.once().pids), ([], [], []))

    def test_a_turn_the_harness_opened_itself_that_takes_nothing_is_woken_as_before(self):
        self.working(live=False, background=True)
        self.steer_says({"delivered": False})
        self.comment()
        self.once()
        self.turn_over("ZIR-1")
        self.assertIn("The grey ones", self.calls("run")[0]["prompt"])

    def test_nothing_is_sent_into_a_session_that_asks(self):
        self.working(live=False, background=True, asking=True)
        self.comment()
        self.once()
        self.assertEqual((self.calls("steer"), self.calls("run")), ([], []))
        self.assertEqual(len(self.pending()), 1)

    def test_a_turn_of_zk_auto_takes_events_also_when_the_harness_lists_its_session_as_asking(self):
        self.working(asking=True)  # Hermes lists every one-shot turn that runs so: its `steer` looks itself
        self.comment()
        self.once()
        self.assertEqual(len(self.calls("steer")), 1)

    def test_nothing_is_sent_while_the_profile_waits_on_a_usage_limit(self):
        self.working()
        (self.state_dir / "limit.json").write_text(json.dumps({"until": time.time() + 3600, "attempt": 1}))
        self.comment()
        self.once()
        self.assertEqual(self.calls("steer"), [])
        self.assertEqual(len(self.pending()), 1)

    def test_a_pause_goes_into_the_running_turn(self):
        self.working()
        self.board.issues["ZIR-1"]["paused_at"] = 1
        self.board.add_event("ZIR-1", "issue.paused")
        self.once()
        self.assertIn("Alex paused the issue", self.prompts()[0])

    def test_a_turn_that_answers_a_mention_gets_the_next_mention_and_an_answer(self):
        self.board.add_issue("ZIR-4", status="in_progress")
        self.once()
        self.toy_session(named("ZIR-4"))
        self.live_run("ZIR-4")
        self.comment("ZIR-4", body="@m_agent and this?", mentions=[ME])
        self.board.add_event("ZIR-4", "request.answered", id="r_1")
        self.once()
        [prompt] = self.prompts()
        for text in ("mentioned you in comment c_1", "`reply_to` set to c_1", "answered request r_1"):
            self.assertIn(text, prompt)
        self.assertEqual(self.pending(named("ZIR-4")), [])
        self.assertEqual(self.once().pids, [])

    def test_a_send_that_fails_logs_one_line_and_fails_nothing(self):
        self.working()
        self.steer_says("fail")
        self.comment()
        run = self.once()
        [line] = [line for line in run.stdout.splitlines() if "the harness is away" in line]
        self.assertIn("ZIR-1", line)
        self.assertEqual(len(self.pending()), 1)

    def test_status_shows_what_a_pass_would_send_and_sends_nothing(self):
        self.working()
        self.comment()
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertRegex(run.stdout, r'would send into the running turn (zirkular/)?ZIR-1:')
        self.assertIn('Alex commented: "The grey ones"', run.stdout)
        self.assertEqual((self.calls("steer"), self.pending()), ([], []))

    def test_status_shows_what_was_sent_and_not_read_and_asks_nothing(self):
        turn = self.working()
        self.steer_says({"delivered": False, "receipt": "r1"})
        self.comment()
        self.once()
        self.over(turn)
        run = self.zk("status", "--profile", PROFILE)
        self.assertIn("a pass asks whether it arrived", run.stdout)
        self.assertNotIn("would wake", run.stdout)
        self.assertEqual(len(self.calls("steer")), 1)


class BackgroundWorkTests(AdapterCase):
    """What the start prompt says about background work follows what the harness can do."""

    def start_prompt(self, wakes=None):
        code = "" if wakes is None else (
            "_describe = describe\n\n\ndef describe(call):\n"
            f"    return {{**_describe(call), 'background_wakes': {wakes}}}\n")
        self.adapter(code)
        self.board.add_issue("ZIR-1")
        self.once()
        self.turn_over(named("ZIR-1"))
        return self.calls("run")[0]["prompt"]

    def test_a_harness_that_wakes_on_background_work_is_told_to_use_it(self):
        self.assertIn(BACKGROUND_WAKES, self.start_prompt())

    def test_a_harness_that_does_not_is_told_to_finish_inside_the_turn(self):
        prompt = self.start_prompt(wakes=False)
        self.assertIn(BACKGROUND_DOES_NOT_WAKE, prompt)
        self.assertNotIn(BACKGROUND_WAKES, prompt)

    def test_it_must_be_true_or_false(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'background_wakes': 'no'}\n")
        run = self.zk("once", "--profile", PROFILE)
        self.assertEqual(run.returncode, 1)
        self.assertIn("background_wakes", run.stderr)


class NobodyWaitsCase(AdapterCase):
    """Time is not slept: ``five_minutes`` moves the start of each wait in the state files into the past."""

    def later(self, *extra):
        """The pass that sees how things are, and the one 5 minutes after it. Returns the second."""
        self.settle(self.once(*extra))
        self.five_minutes()
        return self.settle(self.once(*extra))

    def status(self, *extra):
        """What ``status`` says. It changes no state file and writes nothing on the board."""
        files = lambda: {p: p.read_text() for p in self.state_dir.rglob("*.json")}
        before, writes = files(), len([r for r in self.board.requests if r["method"] != "GET"])
        run = self.zk("status", "--profile", PROFILE, *extra)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual((files(), len([r for r in self.board.requests if r["method"] != "GET"])), (before, writes))
        return run.stdout

    def prompts(self):
        return [c["prompt"] for c in self.calls("run")]

    def reads(self, key):
        return len(self.board.calls("GET", f"/api/issues/{key}"))


class StoppedTests(NobodyWaitsCase):
    """A session whose turn ended while its issue still says In progress."""

    def setUp(self):
        super().setUp()
        self.once()  # the first pass only records the end of the feed

    def stopped(self, key="ZIR-1", **issue):
        """An issue whose zk-auto turn moved it to In progress and ended."""
        self.board.add_issue(key, creator_id=HUMAN, **issue)
        self.settle(self.once())
        self.board.issues[key]["status"] = "in_progress"

    def session(self, key="ZIR-1", **more):
        rows = json.loads(self.store.read_text())
        for row in rows:
            if row["title"] == named(key):
                row.update(more)
        self.store.write_text(json.dumps(rows))

    def assert_silent(self, *extra):
        """Two waits go by, and nothing starts and nothing is said."""
        turns, said = len(self.calls("run")), len(self.board.calls("POST", "/comments"))
        for _ in range(2):
            self.assertEqual(self.later(*extra).pids, [])
        self.assertEqual((len(self.calls("run")), len(self.board.calls("POST", "/comments"))), (turns, said))

    def test_it_is_woken_once_after_five_minutes(self):
        self.stopped()
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.once().pids, [])
        self.five_minutes()
        run = self.settle(self.once())
        self.assertEqual(len(run.pids), 1, run.stdout)
        self.assertRegex(run.stdout, rf"{named('ZIR-1')}: stopped half way.*pid")
        wake = self.calls("run")[1]
        self.assertEqual(wake["session"], json.loads(self.store.read_text())[0]["id"])
        for words in ("your last turn on Zirkular issue ZIR-1 ended", f"session `toy:{named('ZIR-1')}`", "`in_review`",
                      "`waiting`", "`skill://zirkular/SKILL.md`"):
            self.assertIn(words, wake["prompt"])
        self.assertNotIn("cannot see", wake["prompt"])
        self.assertEqual(self.comments("ZIR-1"), [])
        self.assertEqual(self.once().pids, [])

    def test_the_second_time_a_person_is_told_and_then_it_is_silent(self):
        self.stopped()
        self.later()
        run = self.later()
        self.assertEqual(run.pids, [])
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        self.assertIn(f"@{{{HUMAN}}}", self.comments("ZIR-1")[0])
        self.assertIn("comment", self.comments("ZIR-1")[0])
        self.assertIn("[Open the session](https://toy.example/", self.comments("ZIR-1")[0])
        self.assertNotIn("zk-auto", self.comments("ZIR-1")[0])
        issue = self.board.issues["ZIR-1"]
        self.assertEqual((issue["status"], issue["claim"]["session"]), ("in_progress", f"toy:{named('ZIR-1')}"))
        self.assert_silent()
        reads = self.reads("ZIR-1")
        self.assert_silent()
        self.assertEqual(self.reads("ZIR-1"), reads)  # nothing changed there: the board is not asked again

    def test_a_comment_that_the_board_took_is_not_said_again_when_zk_auto_never_heard_so(self):
        self.stopped()
        self.later()
        path = self.state_dir / named("ZIR-1") / "stopped.json"
        before = path.read_text()
        self.later()
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        path.write_text(before)
        for _ in range(3):
            self.later()
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        self.assertRegex(self.status(), rf"stopped half way: told +{named('ZIR-1')}")

    def test_a_comment_that_the_board_refused_is_tried_again_and_said_once(self):
        self.stopped()
        self.later()
        self.board.comment_failures = 1
        self.later()
        self.later()
        self.assertEqual(len(self.comments("ZIR-1")), 2)  # the refused one and the one that was taken
        self.assert_silent()

    def test_what_the_agent_does_itself_does_not_start_it_again(self):
        self.stopped()
        self.later()
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="Half of it is done")
        self.later()
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="More")
        self.assert_silent()

    def test_a_person_or_a_status_that_left_in_progress_starts_it_from_the_first_time(self):
        def comment(key):
            self.board.add_event(key, "comment.created", body="Go on")
            self.settle(self.once())  # an ordinary wake

        def label(key):
            self.board.add_event(key, "issue.updated", labels={"from": [], "to": ["a"]})

        def seen_in_waiting(key):
            self.board.issues[key]["status"] = "waiting"
            self.settle(self.once())
            self.board.issues[key]["status"] = "in_progress"

        def there_and_back_between_two_passes(key):
            for a, b in (("in_progress", "waiting"), ("waiting", "in_progress")):
                self.board.add_event(key, "issue.updated", actor=ME, status={"from": a, "to": b})

        for n, change in enumerate((comment, label, seen_in_waiting, there_and_back_between_two_passes), 1):
            for told in (False, True):
                key = f"ZIR-{n}{int(told)}"
                with self.subTest(change.__name__, told=told):
                    self.stopped(key)
                    self.later()
                    if told:
                        self.later()
                    self.assertEqual(len(self.comments(key)), int(told))
                    change(key)
                    turns = len(self.calls("run"))
                    self.later()
                    self.assertEqual(len(self.calls("run")), turns + 1)
                    self.assertIn(f"your last turn on Zirkular issue {key} ended", self.prompts()[-1])
                    self.later()
                    self.assertEqual(len(self.comments(key)), 1 + int(told))
                    self.board.issues[key].update(status="done", claim=None)

    def test_a_session_that_waits_for_something_is_left_alone(self):
        self.stopped()
        for why, busy in (("background work", {"background": True}), ("a question in the harness", {"asking": True}),
                          ("it cannot tell", {"background": None})):
            with self.subTest(why):
                self.session(**{"background": False, "asking": False, **busy})
                self.assert_silent()
        self.session(background=False, asking=False)
        self.assertEqual(self.once().pids, [])  # five minutes from now, not from the end of the turn
        self.assertEqual(len(self.later().pids), 1)

    def test_an_open_request_on_any_issue_of_the_session_keeps_it_silent(self):
        self.stopped()
        self.stopped("ZIR-2")
        self.board.ask("ZIR-1", "r_1")
        self.board.add_issue("ZIR-3", status="in_review", claim={**self.board.issues["ZIR-2"]["claim"], "label": "part"},
                             assignee_id=HUMAN)
        self.board.ask("ZIR-3", "r_2")
        self.assert_silent()
        self.assertIn(f"asked something on {named('ZIR-3')}", self.status())
        reads = self.reads("ZIR-1")
        for _ in range(3):
            self.once()
        self.assertEqual(self.reads("ZIR-1"), reads)  # not at every pass: once in five minutes
        for request in (self.board.asked["ZIR-1"][0], self.board.asked["ZIR-3"][0]):
            request["state"] = "withdrawn"
        self.assertEqual(len(self.later().pids), 2)

    def test_a_request_of_another_member_or_another_session_does_not_count(self):
        self.stopped()
        self.board.ask("ZIR-1", "r_1", asker=AGENT)
        self.board.add_issue("ZIR-3", claim={**self.board.issues["ZIR-1"]["claim"], "session": "chat:pm"})
        self.board.ask("ZIR-3", "r_2")
        self.assertEqual(len(self.later().pids), 1)

    def test_an_issue_that_is_not_in_progress_or_not_held_is_left_alone(self):
        for n, change in enumerate(({"paused_at": 1}, {"status": "waiting"}, {"status": "in_review"},
                                    {"status": "backlog"}, {"claim": None}), 1):
            with self.subTest(change=change):
                self.stopped(f"ZIR-{n}")
                self.board.issues[f"ZIR-{n}"].update(change)
                self.assert_silent()

    def test_a_turn_that_did_not_end_normally_is_not_one_that_stopped(self):
        for n, (outcome, limit) in enumerate((("failed", False), ("usage_limit", True), ("asking", False)), 1):
            with self.subTest(outcome):
                self.adapter(f"""
def turn(call, sid):
    return {{"outcome": "{outcome}"}}
""")
                self.stopped(f"ZIR-{n}")
                self.assert_silent()
                self.assertEqual((self.state_dir / "limit.json").exists(), limit)
                (self.state_dir / "limit.json").unlink(missing_ok=True)
                self.board.issues[f"ZIR-{n}"].update(status="done", claim=None)

    def test_nothing_happens_while_the_profile_waits_on_a_usage_limit(self):
        self.stopped()
        limit = self.state_dir / "limit.json"
        limit.write_text(json.dumps({"until": time.time() + 3600, "attempt": 1, "key": "x", "notified": []}))
        self.assert_silent()

    def test_a_killed_run_is_not_one_that_stopped(self):
        go = self.root / "go"
        self.stopped()
        self.adapter(f"""
def turn(call, sid):
    while not Path({str(go)!r}).exists() and Path({str(self.root)!r}).exists():
        time.sleep(0.02)
    return {{"outcome": "ended"}}
""")
        self.board.add_event("ZIR-1", "comment.created", body="Go on")
        pid = self.once().pids[0]
        self.assertTrue(wait_for(lambda: len(self.calls("run")) == 2))
        os.kill(pid, signal.SIGKILL)
        self.assert_silent()
        go.touch()

    def test_a_session_from_before_this_rule_is_left_alone(self):
        self.held_issue("ZIR-1")
        self.assert_silent()

    def test_what_the_agent_did_meanwhile_starts_the_five_minutes_again(self):
        self.stopped()
        self.once()
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="Still at it")  # a turn zk-auto did not start
        self.five_minutes()
        self.assertEqual(self.once().pids, [])
        self.five_minutes()
        self.assertEqual(len(self.once().pids), 1)

    def test_done_and_back_carries_no_old_mark(self):
        self.stopped()
        self.later()
        self.board.issues["ZIR-1"].update(status="done", claim=None)
        self.once()
        self.assertEqual(list(self.state_dir.glob("*/*/stopped.json")), [])
        self.board.issues["ZIR-1"]["status"] = "todo"
        self.settle(self.once())
        self.board.issues["ZIR-1"]["status"] = "in_progress"
        self.assertEqual(len(self.later().pids), 1)
        self.assertEqual(self.comments("ZIR-1"), [])

    def test_the_wake_waits_for_a_free_slot(self):
        self.stopped()
        self.held_issue("ZIR-9", background=True)  # takes the only slot
        self.assertEqual(self.later("--max-running", "1").pids, [])
        self.assertIn("stopped half way: waits for a free slot", self.status("--max-running", "1"))
        self.assertIn(f"waiting for a free slot (limit 1): wake {named('ZIR-1')}",
                      self.once("--max-running", "1").stdout)
        reads = self.reads("ZIR-1")
        self.once("--max-running", "1")
        self.assertEqual(self.reads("ZIR-1"), reads)  # looked at once while it waits
        self.assertEqual(len(self.once("--max-running", "2").pids), 1)

    def test_without_a_free_slot_an_open_request_still_shows(self):
        self.stopped()
        self.held_issue("ZIR-9", background=True)  # takes the only slot
        self.board.ask("ZIR-1", "r_1")
        run = self.later("--max-running", "1")
        self.assertNotIn("free slot", run.stdout)
        self.assertIn(f"asked something on {named('ZIR-1')}", self.status("--max-running", "1"))

    def test_where_zk_auto_cannot_see_background_work_it_says_so(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'background_wakes': False}\n")
        self.stopped()
        self.later()
        self.assertIn("cannot see whether something that you started still runs", self.prompts()[1])
        self.later()
        self.assertIn("cannot see whether something that it started still runs", self.comments("ZIR-1")[0])

    def test_a_project_the_harness_does_not_serve_any_more_is_left_alone(self):
        self.stopped()
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'projects': ['BLD']}\n")
        self.assert_silent()

    def test_an_issue_that_cannot_be_read_does_not_stop_the_pass(self):
        self.stopped()
        self.once()
        self.five_minutes()
        route = self.board.route
        self.board.route = lambda method, path, q, body: (500, {}) if path == "/api/issues/ZIR-1" else route(method, path, q, body)
        self.board.add_issue("ZIR-2")
        run = self.settle(self.once())
        self.assertEqual(len(run.pids), 1, run.stdout)
        self.assertIn("could not read", run.stdout)

    def test_status_says_each_step(self):
        self.stopped()
        self.assertIn("stopped half way: waits 5 minutes", self.status())
        self.once()
        self.assertIn("stopped half way: waits 5 minutes", self.status())
        self.five_minutes()
        self.assertRegex(self.status(), rf"stopped half way: would wake it +{named('ZIR-1')}")
        self.settle(self.once())
        self.once()
        self.five_minutes()
        self.assertIn("stopped half way again: would tell a person", self.status())
        self.once()
        self.later()
        self.assertIn("stopped half way: told", self.status())


class UnclaimedAnswerTests(NobodyWaitsCase):
    """A person answers a request of the agent on an issue that no zk-auto session holds."""

    def setUp(self):
        super().setUp()
        self.once()  # the first pass only records the end of the feed

    def answered(self, key="ZIR-1", status="in_progress", **issue):
        self.board.add_issue(key, status=status, **issue)
        self.board.ask(key, "r_1")
        self.board.answer(key, "r_1", "The grey ones")

    def pending(self, key="ZIR-1"):
        path = self.state_dir / named(key) / "pending.json"
        return json.loads(path.read_text()) if path.exists() else []

    def assert_left(self, why, *extra):
        run = self.later(*extra)
        self.assertEqual(run.pids, [], run.stdout)
        self.assertIn(why, run.stdout)
        self.assertEqual(self.pending(), [])

    def test_it_reaches_the_session_of_the_issue_after_five_minutes_without_a_claim(self):
        self.toy_session(named("ZIR-1"))
        self.answered()
        self.assertEqual(self.once().pids, [])
        self.assertEqual(self.once().pids, [])
        self.five_minutes()
        run = self.settle(self.once())
        self.assertEqual(len(run.pids), 1, run.stdout)
        self.assertRegex(run.stdout, rf"{named('ZIR-1')}: .*answer.*pid")
        call = self.calls("run")[0]
        self.assertEqual(call["session"], f"toy-{named('ZIR-1')}")
        for words in ('answered request r_1: "The grey ones"', "did not claim ZIR-1", f"session `toy:{named('ZIR-1')}`",
                      "`in_progress`", "`skill://zirkular/SKILL.md`"):
            self.assertIn(words, call["prompt"])
        self.assertNotIn("Backlog", call["prompt"])
        self.assertEqual(self.board.calls("POST", "/claim"), [])
        self.assertEqual(self.later().pids, [])

    def test_without_a_session_a_new_one_starts(self):
        self.answered()
        self.assertEqual(len(self.later().pids), 1)
        self.assertIsNone(self.calls("run")[0]["session"])
        self.assertEqual(self.calls("run")[0]["title"], named("ZIR-1"))

    def test_in_backlog_it_arrives_and_is_no_permission_to_start(self):
        self.answered(status="backlog")
        self.assertEqual(len(self.later().pids), 1)
        self.assertIn("ZIR-1 is in Backlog", self.prompts()[0])
        self.assertNotIn("move it to `in_progress`", self.prompts()[0])

    def test_a_chat_that_read_its_own_answer_is_left_alone(self):
        self.answered()
        self.once()
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="Thanks, the grey ones it is")
        self.assert_left("did something there since")

    def test_what_the_agent_did_before_the_answer_does_not_count(self):
        self.board.add_issue("ZIR-1", status="in_progress")
        self.board.ask("ZIR-1", "r_1")
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="I asked")
        self.board.answer("ZIR-1", "r_1")
        self.board.add_event("ZIR-1", "comment.created", actor=AGENT, body="Nice")
        self.assertEqual(len(self.later().pids), 1)

    def test_a_claim_of_this_agent_for_another_session_is_left_alone(self):
        self.answered(claim={**self.claim("ZIR-1"), "session": "chat:somewhere", "label": "PM chat"})
        self.assert_left("holds a claim for another session")

    def test_a_request_that_is_not_answered_any_more_is_left_alone(self):
        for state in ("pending", "withdrawn"):
            with self.subTest(state):
                self.answered()
                self.board.asked["ZIR-1"][-1]["state"] = state
                self.assert_left("no answer")
                self.board.asked.clear()

    def test_an_issue_that_is_over_or_of_someone_else_is_left_alone(self):
        for change in ({"status": "done"}, {"status": "canceled"}, {"assignee_id": HUMAN}):
            with self.subTest(change=change):
                self.answered()
                self.board.issues["ZIR-1"].update(change)
                self.assert_left("the issue is")

    def test_on_a_paused_issue_it_waits_until_it_is_resumed_and_asks_nothing(self):
        self.answered(paused_at=1)
        reads = self.reads("ZIR-1")
        self.assertEqual(self.later().pids, [])
        self.assertIn("waits: the issue is paused", self.status())
        self.assertEqual(self.reads("ZIR-1"), reads)
        self.board.issues["ZIR-1"]["paused_at"] = None
        self.assertEqual(len(self.once().pids), 1)

    def test_an_issue_that_starts_reads_the_answer_itself(self):
        self.answered(status="todo")
        self.assertEqual(len(self.settle(self.once()).pids), 1)
        self.assertIn("nobody had claimed it", self.prompts()[0])
        self.board.issues["ZIR-1"]["status"] = "in_review"
        self.assertEqual(self.later().pids, [])

    def test_a_claim_that_came_with_the_answer_makes_it_an_ordinary_wake(self):
        self.answered()
        self.once()
        self.board.issues["ZIR-1"]["claim"] = {"member": ME, "session": f"toy:{named('ZIR-1')}", "label": "zk-auto",
                                               "stale": False}
        self.assertEqual(len(self.settle(self.once()).pids), 1)
        self.assertIn("something happened on Zirkular issue ZIR-1", self.prompts()[0])
        self.board.issues["ZIR-1"]["status"] = "in_review"
        self.assertEqual(self.later().pids, [])

    def test_a_mention_goes_first_and_does_not_lose_the_answer(self):
        self.answered()
        self.board.add_event("ZIR-1", "comment.created", id="c_1", body="@m_agent see?", mentions=[ME])
        self.assertEqual(len(self.settle(self.once()).pids), 1)
        self.assertIn("is addressed to you", self.prompts()[0])
        self.assertEqual([e["seq"] for e in self.pending()], [2])
        self.assertEqual(len(self.later().pids), 1)  # the mention turn did nothing on the issue
        self.assertIn("answered request r_1", self.prompts()[1])

    def test_it_takes_a_slot_and_on_a_harness_that_runs_one_session_at_a_time_waits_for_one(self):
        go = self.root / "go"
        self.adapter(f"""
_describe = describe


def describe(call):
    return {{**_describe(call), "parallel_safe": False}}


def turn(call, sid):
    while not Path({str(go)!r}).exists() and Path({str(self.root)!r}).exists():
        time.sleep(0.02)
    return {{"outcome": "ended"}}
""")
        one = ("--max-running", "1")
        self.answered("ZIR-1")
        self.answered("ZIR-2")
        self.once(*one)
        self.five_minutes()
        run = self.once(*one)
        self.assertEqual(len(run.pids), 1)
        self.assertIn(f"waiting for a free slot (limit 1): answer {named('ZIR-2')}", run.stdout)
        self.board.add_issue("ZIR-3")
        self.assertTrue(wait_for(lambda: self.calls("run")))
        said = self.status(*one)
        self.assertIn("busy 1/1", said)
        self.assertIn(f"an answer without a claim {named('ZIR-2')} (by Alex): waits for a free slot", said)
        self.assertEqual(self.once(*one).pids, [])  # the turn that runs has no claim, and still counts
        go.touch()
        self.settle(None)
        self.once(*one)
        self.assertTrue(wait_for(lambda: len(self.calls("run")) == 2))
        self.assertIn("answered request r_1", self.prompts()[1])

    def test_during_a_usage_limit_it_waits(self):
        self.answered()
        limit = self.state_dir / "limit.json"
        limit.write_text(json.dumps({"until": time.time() + 3600, "attempt": 1, "key": "x", "notified": []}))
        self.assertEqual(self.later().pids, [])
        self.assertIn("waits: the usage limit", self.status())
        limit.unlink()
        self.assertEqual(len(self.once().pids), 1)

    def test_a_turn_that_hit_a_usage_limit_runs_again_in_a_slot_also_in_backlog(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "usage_limit"}
""")
        self.answered(status="backlog")
        self.later()
        self.adapter()
        self.shift(self.state_dir / "limit.json", "until", 3600)
        self.held_issue("ZIR-9", background=True)
        self.assertEqual(self.once("--max-running", "1").pids, [])
        self.assertEqual(len(self.settle(self.once()).pids), 1)
        self.assertIn("answered request r_1", self.prompts()[1])

    def test_a_turn_that_fails_says_so_on_the_issue(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "failed", "reason": "no such model"}
""")
        self.answered()
        self.later()
        self.assertEqual(len(self.comments("ZIR-1")), 1)
        self.assertIn("could not act on your answer", self.comments("ZIR-1")[0])
        self.assertEqual(self.later().pids, [])

    def test_a_project_the_harness_does_not_serve_is_left_alone(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'projects': ['BLD']}\n")
        self.answered()
        self.assertEqual(self.later().pids, [])

    def test_the_first_run_of_a_watcher_replays_no_old_answer(self):
        shutil.rmtree(self.state_dir)
        self.answered()
        self.assertEqual(self.later().pids, [])

    def test_status_says_what_it_would_do(self):
        self.answered()
        name = f"an answer without a claim {named('ZIR-1')} (by Alex)"
        self.assertIn(f"{name}: waits 5 minutes", self.status())
        self.once()
        self.five_minutes()
        self.assertIn(f"{name}: would wake it", self.status())
        self.board.add_event("ZIR-1", "comment.created", actor=ME, body="Read it")
        self.assertIn(f"{name}: left alone: ", self.status())


class ProjectLimitTests(NobodyWaitsCase):
    """`--max-per-project`: no project takes every slot. The limit of all projects together still holds."""

    FOUR = ("--max-running", "4", "--max-per-project", "1")

    def claimed(self):
        """The issues zk-auto started. The claims of ``held_issue`` have a name without a workspace."""
        return [c["path"].split("/")[3] for c in self.first_claims() if "/" in c["body"]["session"]]

    def test_a_full_project_waits_and_its_slot_goes_to_the_next_issue_of_another(self):
        for rank, key in enumerate(("ZIR-1", "ZIR-2", "BLD-1", "BLD-2")):
            self.board.add_issue(key, rank=f"a{rank}")
        said = self.status(*self.FOUR)
        self.assertIn("busy 0/4 · at most 1 per project", said)
        self.assertRegex(said, rf"would start +{named('ZIR-1')} ")
        self.assertRegex(said, rf"queued \(zirkular/ZIR project limit\) +{named('ZIR-2')} ")
        self.assertRegex(said, rf"would start +{named('BLD-1')} ")
        run = self.once(*self.FOUR)
        self.assertEqual(self.claimed(), ["ZIR-1", "BLD-1"])
        self.assertIn(f"waiting for a free slot (zirkular/ZIR project limit 1): {named('ZIR-2')}\n", run.stdout)
        self.assertIn(f"waiting for a free slot (zirkular/BLD project limit 1): {named('BLD-2')}\n", run.stdout)

    def test_the_same_key_in_two_workspaces_is_two_projects(self):
        self.board.workspaces = [FIRST, "home"]
        self.board.projects = [{"key": "ZIR", "name": "Zirkular", "workspace": slug} for slug in (FIRST, "home")]
        for ref in ("zirkular/ZIR-1", "zirkular/ZIR-2", "home/ZIR-1"):
            self.board.add_issue(ref)
        run = self.once(*self.FOUR)
        self.assertEqual({(c["workspace"], c["path"].split("/")[3]) for c in self.first_claims()},
                         {(FIRST, "ZIR-1"), ("home", "ZIR-1")})
        self.assertIn("(zirkular/ZIR project limit 1): zirkular/ZIR-2\n", run.stdout)

    def test_both_limits_hold_and_status_and_the_log_name_the_one_that_does(self):
        self.held_issue("ZIR-1", background=True)  # takes a slot, in its project too
        for rank, key in enumerate(("BLD-1", "BLD-2", "ZIR-2", "OPS-1")):
            self.board.add_issue(key, rank=f"a{rank}")
        two = ("--max-running", "2", "--max-per-project", "1")
        run = self.once(*two)
        self.assertEqual(self.claimed(), ["BLD-1"])
        # BLD and all projects together are full for BLD-2: the limit of its project is the one it is told.
        for line in (f"(zirkular/BLD project limit 1): {named('BLD-2')}\n",
                     f"(zirkular/ZIR project limit 1): {named('ZIR-2')}\n", f"(global limit 2): {named('OPS-1')}\n"):
            self.assertIn("waiting for a free slot " + line, run.stdout)
        self.settle(run)
        self.toy_session(named("BLD-1"), background=True, started=time.time() + 60)  # the newest counts
        said = self.status(*two)
        self.assertIn("busy 2/2 · at most 1 per project", said)
        self.assertRegex(said, rf"queued \(global limit\) +{named('OPS-1')} ")
        self.assertRegex(said, rf"queued \(zirkular/BLD project limit\) +{named('BLD-2')} ")

    def test_wakes_and_sessions_that_stopped_wait_for_their_project(self):
        self.held_issue("ZIR-9", background=True)
        self.held_issue("ZIR-1")
        self.once()  # the first pass only records the end of the feed
        self.board.add_event("ZIR-1", "comment.created", actor=AGENT, body="Use the second quote")
        self.held_issue("ZIR-3")
        self.board.issues["ZIR-3"]["claim"]["expires_at"] = (time.time() + 80000) * 1000
        (self.state_dir / "ZIR-3").mkdir(parents=True)
        (self.state_dir / "ZIR-3" / "stopped.json").write_text(json.dumps(
            {"workspace": FIRST, "ended": time.time() - 900, "quiet": None}))
        self.assertEqual(self.once(*self.FOUR).pids, [])
        self.five_minutes()
        self.shift(self.state_dir / "ZIR-3" / "stopped.json", "quiet")
        run = self.once(*self.FOUR)
        self.assertEqual(run.pids, [])
        self.assertIn(f"(zirkular/ZIR project limit 1): wake {named('ZIR-1')}, wake {named('ZIR-3')}\n", run.stdout)
        said = self.status(*self.FOUR)
        held = "(zirkular/ZIR project limit)"
        self.assertIn(f"queued wake {held} {named('ZIR-1')}:", said)
        self.assertIn(f"stopped half way: waits for a free slot {held}", said)
        self.assertEqual(len(self.once("--max-running", "4").pids), 2)  # the project's limit alone held them

    def test_a_saved_turn_waits_for_its_project_and_goes_before_a_wake_and_a_start(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "usage_limit"}
""")
        self.once()
        self.board.add_issue("ZIR-1")
        self.settle(self.once())
        self.adapter()
        self.shift(self.state_dir / "limit.json", "until", 3600)
        self.held_issue("ZIR-9", background=True)
        self.board.add_issue("BLD-1")
        run = self.settle(self.once(*self.FOUR))
        self.assertEqual(self.claimed(), ["ZIR-1", "BLD-1"])  # the saved turn does not hold another project
        self.assertIn(f"(zirkular/ZIR project limit 1): retry {named('ZIR-1')}\n", run.stdout)
        self.assertIn(f"retry {named('ZIR-1')}: queued (zirkular/ZIR project limit)", self.status(*self.FOUR))
        self.held_issue("ZIR-9")  # its background work ended, and somebody writes there
        self.board.add_event("ZIR-9", "comment.created", actor=AGENT, body="Hi")
        self.board.add_issue("ZIR-2")
        self.assertEqual(len(self.settle(self.once(*self.FOUR)).pids), 1)
        self.assertEqual(self.calls("run")[-1]["key"], "ZIR-1")
        self.assertEqual(len(self.settle(self.once(*self.FOUR)).pids), 1)
        self.assertEqual(self.calls("run")[-1]["key"], "ZIR-9")

    def test_a_mention_stays_outside_both_limits(self):
        self.once()
        self.held_issue("ZIR-9", background=True)  # the only slot, of its project and of all together
        self.board.add_issue("ZIR-1", status="in_progress")
        self.board.add_event("ZIR-1", "comment.created", id="c_1", body="@m_agent a question", mentions=[ME])
        self.settle(self.once("--max-running", "1", "--max-per-project", "1"))
        self.assertEqual([c["key"] for c in self.calls("run")], ["ZIR-1"])

    def test_status_says_that_an_issue_in_todo_waits_for_its_project_while_a_mention_turn_runs_on_it(self):
        self.held_issue("ZIR-9", background=True)
        self.board.add_issue("ZIR-1")
        self.live_run("ZIR-1")  # it answers a mention: there is no claim
        self.assertRegex(self.status(*self.FOUR), rf"queued \(zirkular/ZIR project limit\) +{named('ZIR-1')} ")

    def test_on_a_serial_harness_nothing_starts_beside_a_mention_turn_on_an_issue_in_todo(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'parallel_safe': False}\n")
        self.board.add_issue("ZIR-1")
        self.board.add_issue("BLD-1", rank="b")
        self.live_run("ZIR-1")
        self.assertEqual(self.once(*self.FOUR).pids, [])

    def test_a_limit_below_one_says_what_to_write(self):
        run = self.zk("install", "--profile", PROFILE, "--max-per-project", "0")
        self.assertEqual(run.returncode, 2)
        self.assertIn("write 1 or more", run.stderr)


class ReplyTests(NobodyWaitsCase):
    """A person's reply wakes a sleeping session when every slot is taken."""

    ONE = ("--max-running", "1")

    def setUp(self):
        super().setUp()
        self.held_issue("ZIR-9", background=True)  # its work in the background holds the only slot
        self.held_issue("ZIR-1")  # it asked a person and ended its turn
        self.once()  # the first pass only records the end of the feed

    def woken(self, *extra):
        """One pass with limit 1: the keys of the issues whose turn it ran."""
        before = len(self.calls("run"))
        self.settle(self.once(*(extra or self.ONE)))
        return [call["key"] for call in self.calls("run")[before:]]

    def turns_that_stay(self):
        """Turns run until the file that this returns is there."""
        go = self.root / "go"
        self.adapter(f"""
def turn(call, sid):
    while not Path({str(go)!r}).exists() and Path({str(self.root)!r}).exists():
        time.sleep(0.02)
    return {{"outcome": "ended"}}
""")
        return go

    def comment(self, key="ZIR-1", actor=HUMAN, **more):
        self.board.add_event(key, "comment.created", actor=actor, **{"body": "The grey ones", **more})

    def test_what_a_person_writes_or_answers_passes_the_limit(self):
        status_change = {"status": {"from": "in_progress", "to": "in_review"}}
        cases = {
            "a comment": [("comment.created", HUMAN, {"body": "The grey ones"})],
            "a reply": [("comment.created", OTHER, {"body": "Yes", "reply_to": "c_1", "reply_to_author": ME})],
            "an answer": [("request.answered", HUMAN, {"id": "r_1", "words": "The grey ones"})],
            "among other events": [("issue.updated", HUMAN, status_change),
                                   ("comment.created", AGENT, {"body": "Noted"}),
                                   ("comment.created", HUMAN, {"body": "Go on"})],
        }
        for name, events in cases.items():
            with self.subTest(name):
                for kind, actor, payload in events:
                    self.board.add_event("ZIR-1", kind, actor=actor, **payload)
                said = self.status(*self.ONE)
                self.assertIn(f"would wake {named('ZIR-1')}:", said)
                self.assertNotIn("queued", said)
                self.assertEqual(self.woken(), ["ZIR-1"])

    def test_everything_else_waits_for_a_slot(self):
        cases = {
            "an agent's comment": ("comment.created", AGENT, {"body": "@me look", "mentions": [ME]}),
            "a status change": ("issue.updated", HUMAN, {"status": {"from": "in_progress", "to": "in_review"}}),
            "a new description": ("issue.text_settled", HUMAN, {"field": "description", "owners": [ME]}),
            "a pause": ("issue.paused", HUMAN, {}),
            "a resume": ("issue.resumed", HUMAN, {}),
        }
        for name, (kind, actor, payload) in cases.items():
            with self.subTest(name):
                self.board.add_event("ZIR-1", kind, actor=actor, **payload)
                self.assertIn(f"queued wake {named('ZIR-1')}:", self.status(*self.ONE))
                run = self.once(*self.ONE)
                self.assertEqual(run.pids, [], run.stdout)
                self.assertEqual(self.board.activity["ZIR-1"]["state"], "queued")
                (self.state_dir / "ZIR-1" / "pending.json").unlink()

    def test_it_passes_the_limit_of_its_project(self):
        self.comment()
        self.assertEqual(self.woken("--max-running", "4", "--max-per-project", "1"), ["ZIR-1"])

    def test_the_woken_session_counts_so_the_others_wait_until_the_count_is_under_the_limit(self):
        go = self.turns_that_stay()
        self.comment()
        self.assertEqual(len(self.once(*self.ONE).pids), 1)
        self.assertEqual(self.board.activity["ZIR-1"]["state"], "working")
        # The turn's own process puts the session's link on the claim: `status` below must not race that write.
        self.assertTrue(wait_for(lambda: any("url" in c["body"] for c in self.board.calls("POST", "/claim"))))
        self.held_issue("ZIR-3")
        self.comment("ZIR-3", actor=AGENT)
        self.board.add_issue("ZIR-2")
        self.assertIn("busy 2/1", self.status(*self.ONE))
        self.assertEqual(self.once(*self.ONE).pids, [])
        self.held_issue("ZIR-9")  # its background work ended: 1 of 1 still runs
        self.assertEqual(self.once(*self.ONE).pids, [])
        go.touch()
        self.settle(None)
        self.assertEqual(self.woken(), ["ZIR-3"])

    def test_it_takes_the_free_slot_before_what_has_to_wait_for_one(self):
        self.held_issue("ZIR-9")  # the slot is free
        self.held_issue("ZIR-2")
        self.comment("ZIR-1", actor=AGENT)  # first by name
        self.comment("ZIR-2")
        self.assertEqual(self.woken(), ["ZIR-2"])

    def test_an_answer_on_an_issue_without_a_claim_passes_the_limit_and_counts(self):
        self.board.add_issue("ZIR-2", status="in_progress")
        self.board.ask("ZIR-2", "r_1")
        self.board.answer("ZIR-2", "r_1")
        limits = ("--max-running", "1", "--max-per-project", "1")
        self.assertEqual(self.woken(*limits), [])  # the agent has 5 minutes to read it itself
        self.five_minutes()
        self.assertIn(f"an answer without a claim {named('ZIR-2')} (by Alex): would wake it", self.status(*limits))
        self.held_issue("ZIR-9")  # the slot is free
        self.comment("ZIR-1", actor=AGENT)
        self.assertEqual(self.woken(*limits), ["ZIR-2"])

    def test_a_saved_turn_waits_behind_a_reply(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "usage_limit"}
""")
        self.board.add_issue("ZIR-2")
        self.settle(self.once("--max-running", "2"))
        self.adapter()
        self.shift(self.state_dir / "limit.json", "until", 3600)
        self.held_issue("ZIR-9")  # the slot is free
        self.comment()
        self.assertEqual(self.woken(), ["ZIR-1"])

    def test_a_saved_turn_of_the_same_issue_still_waits_for_a_slot(self):
        self.adapter("""
def turn(call, sid):
    return {"outcome": "usage_limit"}
""")
        self.comment()
        self.settle(self.once(*self.ONE))  # the reply's own turn hits the limit
        self.adapter()
        self.shift(self.state_dir / "limit.json", "until", 3600)
        self.comment()
        self.assertEqual(self.once(*self.ONE).pids, [])
        self.assertIn(f"retry {named('ZIR-1')}: queued", self.status(*self.ONE))

    def test_it_does_not_pass_a_usage_limit_or_a_session_that_waits_on_an_approval(self):
        self.comment()
        limit = self.state_dir / "limit.json"
        limit.write_text(json.dumps({"until": time.time() + 3600, "attempt": 1}))
        self.assertIn(f"held wake (usage limit) {named('ZIR-1')}:", self.status(*self.ONE))
        self.assertEqual(self.woken(), [])
        limit.unlink()
        self.toy_session("ZIR-1", asking=True)
        self.assertEqual(self.woken(), [])

    def test_on_a_harness_that_runs_one_session_at_a_time_it_waits(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'parallel_safe': False}\n")
        self.comment()
        self.board.add_issue("ZIR-2", status="in_progress")
        self.board.ask("ZIR-2", "r_1")
        self.board.answer("ZIR-2", "r_1")
        self.assertEqual(self.woken(), [])
        self.five_minutes()
        said = self.status(*self.ONE)
        self.assertIn(f"queued wake {named('ZIR-1')}:", said)
        self.assertIn(f"an answer without a claim {named('ZIR-2')} (by Alex): waits for a free slot", said)
        self.assertEqual(self.woken(), [])


class ActivityTests(NobodyWaitsCase):
    """What the board shows of an agent: what runs now, and what waits for a slot."""

    def setUp(self):
        super().setUp()
        self.go = self.root / "go"  # a turn runs until this is there
        self.turns()

    def turns(self, then=""):
        self.adapter(f"""
def turn(call, sid):
    go = Path({str(self.go)!r})
    while not go.exists() and go.parent.exists():  # the folder goes with the test
        time.sleep(0.02)
    {then}
    return {{"outcome": "ended"}}
""")

    def shown(self):
        """{key: (state, reason)} on the board."""
        return {key: (a["state"], a.get("reason")) for key, a in self.board.activity.items()}

    def end_turns(self):
        self.go.touch()
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))), "a turn still runs")

    def test_it_says_what_runs_and_what_waits_for_which_limit_until_that_is_over(self):
        self.held_issue("OPS-1", background=True)  # no turn, but work that holds a slot
        self.held_issue("OPS-2")  # held, and nothing runs
        self.board.add_issue("OPS-3", status="in_review")
        for rank, key in enumerate(("ZIR-1", "ZIR-2", "ZIR-3", "BLD-1")):
            self.board.add_issue(key, rank=f"a{rank}")
        limits = ("--max-running", "3", "--max-per-project", "2")
        self.once(*limits)
        self.assertEqual(self.shown(), {
            "OPS-1": ("working", None), "ZIR-1": ("working", None), "ZIR-2": ("working", None),
            "ZIR-3": ("queued", "Project limit: 2 sessions at once"), "BLD-1": ("queued", "Agent limit: 3 sessions at once")})
        self.assertEqual({a["ttl_secs"] for a in self.board.activity.values()}, {300})
        self.end_turns()  # each clears its own at once, with no pass
        self.assertEqual(sorted(self.shown()), ["BLD-1", "OPS-1", "ZIR-3"])
        self.board.issues["ZIR-3"]["status"] = "canceled"
        self.held_issue("OPS-1")
        self.once(*limits)
        self.end_turns()
        self.assertEqual(self.shown(), {})

    def test_a_limit_of_one_and_a_long_interval(self):
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        self.once("--max-running", "1", "--interval", "600")
        self.assertEqual(self.shown()["ZIR-2"], ("queued", "Agent limit: 1 session at a time"))
        self.assertGreater(self.board.activity["ZIR-1"]["ttl_secs"], 2 * 600)  # one missed pass does not blink

    def test_a_turn_that_leaves_work_in_the_background_goes_on_as_working(self):
        self.turns("change(lambda rows: [{**s, 'background': True} for s in rows])")
        self.board.add_issue("ZIR-1")
        self.once()
        self.end_turns()
        self.assertEqual(self.shown(), {"ZIR-1": ("working", None)})

    def test_a_turn_that_ended_while_a_pass_said_it_runs_is_cleared_by_the_next_pass(self):
        self.board.add_issue("ZIR-1")
        self.once()
        report = self.board.activity["ZIR-1"]
        self.end_turns()
        self.board.activity["ZIR-1"] = report  # it came after the turn had cleared it
        self.board.activity_answer = 500  # and the board is down for a pass
        self.once()
        self.board.activity_answer = None
        self.once()
        self.assertEqual(self.shown(), {})

    def test_what_another_harness_of_the_agent_reports_is_left_alone(self):
        self.board.add_issue("ZIR-1", status="in_progress")
        self.board.activity["ZIR-1"] = {"state": "working"}
        self.once()
        self.assertEqual(self.shown(), {"ZIR-1": ("working", None)})

    def test_a_session_that_asks_and_a_profile_that_waits_on_a_usage_limit_are_not_queued(self):
        self.held_issue("ZIR-1", asking=True)
        self.held_issue("ZIR-2", background=True)
        self.once("--max-running", "1")
        self.board.add_event("ZIR-1", "comment.created", body="The grey ones")
        self.once("--max-running", "1")
        self.assertEqual(self.shown(), {"ZIR-2": ("working", None)})
        self.board.add_issue("ZIR-3")
        (self.state_dir / "limit.json").write_text(json.dumps({"until": time.time() + 3600, "attempt": 1}))
        self.once("--max-running", "1")
        self.assertEqual(self.shown(), {"ZIR-2": ("working", None)})

    def test_a_board_that_takes_no_reports_stops_nothing_and_an_older_one_is_not_even_logged(self):
        self.board.activity_answer = 404
        self.go.touch()
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        run = self.once("--max-running", "1")
        self.assertEqual(len(run.pids), 1)
        said = run.stdout + run.stderr + self.turn_over(named("ZIR-1"))
        self.assertNotIn("could not say", said)
        self.assertEqual(self.comments("ZIR-1"), [])
        self.board.activity_answer = 500
        self.board.issues["ZIR-1"]["status"] = "done"
        run = self.once("--max-running", "1")
        self.assertEqual(run.stdout.count("could not say"), 1)
        self.turn_over(named("ZIR-2"))
        self.assertEqual(self.comments("ZIR-2"), [])

    def test_a_board_that_does_not_answer_holds_a_pass_and_a_turn_for_seconds_only(self):
        self.go.touch()
        self.board.activity_stalls = True
        self.board.add_issue("ZIR-1")
        self.board.add_issue("ZIR-2")
        began = time.monotonic()
        run = self.once("--max-running", "1")
        self.assertIn("could not say what runs and what waits", run.stdout)
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned)), timeout=20), "the turn still holds its lock")
        self.assertLess(time.monotonic() - began, 20)  # an ordinary call waits 30 s

    def test_an_error_whose_body_never_comes_leaves_the_turn_its_own_result(self):
        self.go.touch()
        self.board.activity_answer, self.board.activity_stalls = 404, True
        self.board.add_issue("ZIR-1")
        folder = self.state_dir / named("ZIR-1")
        folder.mkdir(parents=True)
        (folder / "prompt.md").write_text("Go")
        run = self.zk("--profile", PROFILE, "_run", named("ZIR-1"))
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual(len(self.board.calls("DELETE", "/activity")), 1)

    def test_a_state_folder_that_cannot_be_written_is_logged_and_the_pass_goes_on(self):
        self.held_issue("ZIR-1", background=True)
        (self.state_dir / "activity.json.tmp").mkdir(parents=True)
        self.assertIn("could not say what runs and what waits", self.once().stdout)

    def test_status_reports_nothing(self):
        self.held_issue("ZIR-1", background=True)
        self.board.add_issue("ZIR-2")
        self.status("--max-running", "1")
        self.assertEqual(self.shown(), {})


class LimitsFileTests(AdapterCase):
    """`install` keeps the limits for the service, and for who runs `status` by hand."""

    def setUp(self):
        super().setUp()
        self.limits = self.home / "zk-auto-limits.json"

    def install(self, *extra):
        run = self.zk("install", "--profile", PROFILE, "--harness-cmd", str(self.cmd), *extra)
        self.assertEqual(run.returncode, 0, run.stderr)
        return run.stdout

    def busy(self, *extra):
        run = self.zk("status", "--profile", PROFILE, *extra)
        self.assertEqual(run.returncode, 0, run.stderr)
        return re.search(r"busy (.*) · zk-auto claims", run.stdout).group(1)

    def test_every_command_reads_what_install_was_given_and_a_flag_beats_it(self):
        for platform in ("linux", "darwin"):
            with self.subTest(platform):
                self.platform = platform
                self.assertIn("limits: at most 4 sessions at once, at most 1 per project",
                              self.install("--max-running", "4", "--max-per-project", "1"))
                self.assertEqual(self.busy(), "0/4 · at most 1 per project")
                self.assertEqual(self.busy("--max-running", "3"), "0/3 · at most 1 per project")
                self.assertEqual(self.busy("--max-per-project", "2"), "0/4 · at most 2 per project")
                self.assertIn("limits: at most 2 sessions at once, at most 3 per project",
                              self.install("--max-per-project", "3"))  # exactly what it was given
                self.assertEqual(self.busy(), "0/2 · at most 3 per project")
                self.assertRegex(self.install(), r"limits: at most 2 sessions at once\n")
                self.assertFalse(self.limits.exists())
                self.assertEqual(self.busy(), "0/2")

    def test_a_pass_keeps_to_the_limits_of_install(self):
        self.install("--max-running", "4", "--max-per-project", "1")
        for key in ("ZIR-1", "ZIR-2", "BLD-1"):
            self.board.add_issue(key)
        self.once()
        self.assertTrue(wait_for(lambda: all(map(ended, self.spawned))), "a turn still runs")
        self.assertEqual({c["key"] for c in self.calls("run")}, {"ZIR-1", "BLD-1"})

    def test_the_watcher_says_its_limits_when_it_starts(self):
        self.install("--max-running", "4", "--max-per-project", "1")
        said = self.root / "watch.log"
        with said.open("w") as out:
            self.sleepers.append(subprocess.Popen([sys.executable, str(ZK_AUTO), "watch", "--profile", PROFILE],
                                                  env=self.env, stdout=out, stderr=subprocess.STDOUT))
        self.assertTrue(wait_for(lambda: "\n" in said.read_text(), timeout=20), "the watcher says nothing")
        self.assertIn("limit 4, at most 1 per project, profile", said.read_text())

    def test_the_foreground_command_carries_them_and_status_shows_them(self):
        for platform, service in (("linux", "systemctl"), ("darwin", "launchctl")):
            with self.subTest(platform):
                self.platform = platform
                (self.bin / service).unlink()
                said = self.install("--max-running", "4", "--max-per-project", "1")
                self.assertIn(f"watch --profile {PROFILE} --harness-cmd {self.cmd} --max-running 4 --max-per-project 1\n",
                              said)
                self.assertEqual(self.busy(), "0/4 · at most 1 per project")
                self.assertNotIn("--max-", self.install())
                self.assertEqual(self.busy(), "0/2")

    def test_install_says_when_the_harness_runs_one_session_whatever_the_limit(self):
        self.adapter("_describe = describe\n\n\ndef describe(call):\n"
                     "    return {**_describe(call), 'parallel_safe': False}\n")
        self.assertIn("limits: at most 1 session at once (Toy runs one at a time)",
                      self.install("--max-running", "4", "--max-per-project", "1"))
        self.assertIn("limits: at most 0 sessions at once (Toy runs one at a time)", self.install("--max-running", "0"))
        self.assertEqual(self.busy(), "0/0")

    def test_a_file_that_was_broken_by_hand_says_how_to_repair_it(self):
        self.install("--max-running", "4")
        self.limits.write_text('{"max_running": "4"}')
        run = self.zk("status", "--profile", PROFILE)
        self.assertEqual(run.returncode, 1, run.stdout)
        self.assertIn(str(self.limits), run.stderr)
        self.assertIn("run `install` again", run.stderr)


if __name__ == "__main__":
    unittest.main()
