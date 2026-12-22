#!/usr/bin/env python3
"""Seed a throwaway Zirkular server with every event kind, and record what one member's phone would get.

Two commands:

  seed.py record --bin target/debug/zirkular --out android/parity
      Starts a server on a free port with an empty home in a temporary folder, plays the story below,
      waits for the server to close the run of text saves (about 70 s), and writes
      `recorded-log.json` (the viewer's `/api/sync?after=0`) and `recorded-snapshot.json`
      (the viewer's `/api/snapshot`). Then it stops the server and removes the folder.

  seed.py serve --bin target/debug/zirkular --port 7795 [--bind 127.0.0.1] [--events 2000]
      The same story on a server that stays up until Ctrl-C, grown to about `--events` events:
      a store of the size of a real one, to try the app on. Prints the viewer's login.

Everyone here is invented. Nothing reads or writes a server this script did not start.
Python standard library only.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

# Ports of servers that hold real data. This script never starts one there.
RESERVED_PORTS = {7790, 7791}
TEMP_PREFIX = "zk-parity-"
PASSWORD = "parity-fixture"
SETTLE_WAIT_S = int(os.environ.get("ZK_SETTLE_WAIT_S", "70"))
READY_TIMEOUT_S = 20
STREAM_IDLE_S = 2.0
# A copy comes within a second of its period; the story's rule has its first period within this many seconds.
COPY_LEAD_S = 5
COPY_WAIT_S = 90

ADA = {"name": "Ada Stone", "email": "ada@example.test"}
BO = {"name": "Bo Reyes", "email": "bo@example.test"}

# A 1x1 PNG, as a data URI: a member's picture. The same bytes as `avatar_image::fixtures::PNG_URI`.
PIXEL = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
# The story plays in the first workspace, which a fresh home gets on init.
WORKSPACE = "zirkular"


class Refused(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(f"{status}: {message}")
        self.status = status
        self.message = message


class Client:
    """One member's way in: a session cookie (a person) or a bearer token (an agent)."""

    def __init__(self, base: str, cookie: str | None = None, token: str | None = None):
        self.base = base
        self.cookie = cookie
        self.token = token
        self.id = ""

    def path(self, path: str) -> str:
        """The path in the story's workspace: since workspaces, every call names one."""
        separator = "&" if "?" in path else "?"
        return f"{path}{separator}workspace={WORKSPACE}"

    def call(self, method: str, path: str, body=None, raw: bytes | None = None, content_type: str = "application/json"):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        if data is None and method in ("POST", "PATCH"):
            data = b"{}"
        req = urllib.request.Request(self.base + self.path(path), data=data, method=method)
        req.add_header("Content-Type", content_type)
        if self.cookie:
            req.add_header("Cookie", self.cookie)
        if self.token:
            req.add_header("Authorization", f"Bearer {self.token}")
        try:
            with urllib.request.urlopen(req, timeout=30) as res:
                text = res.read().decode()
                set_cookie = res.headers.get("Set-Cookie")
                return (json.loads(text) if text else None), set_cookie
        except urllib.error.HTTPError as e:
            text = e.read().decode()
            try:
                message = json.loads(text)["error"]["message"]
            except (ValueError, KeyError, TypeError):
                message = text
            raise Refused(e.code, f"{method} {path}: {message}") from None

    def get(self, path):
        return self.call("GET", path)[0]

    def post(self, path, body=None):
        return self.call("POST", path, body)[0]

    def patch(self, path, body):
        return self.call("PATCH", path, body)[0]

    def delete(self, path):
        return self.call("DELETE", path)[0]

    def upload(self, key: str, name: str, content: bytes, content_type: str):
        path = f"/api/issues/{key}/files?name={urllib.parse.quote(name)}"
        return self.call("POST", path, raw=content, content_type=content_type)[0]["file"]


def login(base: str, email: str, password: str) -> Client:
    _, set_cookie = Client(base).call("POST", "/api/login", {"email": email, "password": password})
    client = Client(base, cookie=set_cookie.split(";")[0])
    client.id = client.get("/api/me")["id"]
    return client


def join_human(base: str, inviter: Client, person: dict) -> Client:
    code = inviter.post("/api/invites")["code"]
    Client(base).post(f"/api/invites/{code}/accept", {**person, "password": PASSWORD})
    return login(base, person["email"], PASSWORD)


def connect_agent(base: str, human: Client, name: str, avatar: str) -> Client:
    code = human.post("/api/connect-codes")["code"]
    made = Client(base).post("/api/connect", {"code": code, "name": name, "avatar": avatar})
    agent = Client(base, token=made["token"])
    agent.id = made["member"]["id"]
    return agent


def comment(who: Client, key: str, body: str, reply_to: str | None = None, attachments: list[str] | None = None) -> str:
    payload = {"body": body}
    if reply_to:
        payload["reply_to"] = reply_to
    if attachments:
        payload["attachments"] = attachments
    events = who.post(f"/api/issues/{key}/comments", payload)["events"]
    return next(e["payload"]["id"] for e in events if e["kind"] == "comment.created")


def issue(who: Client, project: str, title: str, **more) -> str:
    return who.post("/api/issues", {"project_id": project, "title": title, **more})["issue"]["key"]


def ask(agent: Client, key: str, to: str, title: str, blocks: list, app: dict | None = None) -> str:
    body = {"to": to, "title": title, "blocks": blocks}
    if app:
        body["app"] = app
    return agent.post(f"/api/issues/{key}/requests", body)["request"]["id"]


def next_minute_cron() -> str:
    """A daily cron rule, in UTC, whose first period is the next whole minute at least COPY_LEAD_S away."""
    at = (int(time.time()) // 60 + 1) * 60
    if at - time.time() < COPY_LEAD_S:
        at += 60
    t = time.gmtime(at)
    return f"{t.tm_min} {t.tm_hour} * * *"


def first_copy(who: Client, recurrence: str) -> str:
    """The key of the recurrence's first copy, once the server has made it."""
    deadline = time.time() + COPY_WAIT_S
    while time.time() < deadline:
        copies = who.get(f"/api/recurrences/{recurrence}")["copies"]
        if copies:
            return copies[0]["key"]
        time.sleep(0.2)
    sys.exit(f"no copy of {recurrence} came in {COPY_WAIT_S} s")


def options(*labels: str) -> list:
    return [{"label": label} for label in labels]


def story(base: str, ada: Client, operator: list) -> None:
    """Every event kind at least once, as people and agents would write them. Ada is the viewer."""
    bo = join_human(base, ada, BO)
    forge = connect_agent(base, ada, "Forge", "orbit")
    quill = connect_agent(base, ada, "Quill", "stack")
    drift = connect_agent(base, bo, "Drift", "grid")

    # Members: a profile changes, a picture comes and goes, an agent is revoked.
    ada.patch(f"/api/members/{ada.id}", {"avatar_image": PIXEL})
    bo.patch(f"/api/members/{bo.id}", {"avatar_image": PIXEL})
    bo.patch(f"/api/members/{bo.id}", {"avatar_image": None})
    quill.patch(f"/api/members/{quill.id}", {"name": "Quill II", "short": "Q2", "avatar": "star"})
    ada.post(f"/api/members/{drift.id}/revoke")
    # Only the operator of the server ends an account.
    subprocess.run([*operator, "end-account", drift.id], check=True, stdout=subprocess.DEVNULL)

    # Projects, epics, labels.
    orbit = ada.post("/api/projects", {"key": "ORB", "name": "Orbit"})["project"]["id"]
    ada.patch(f"/api/projects/{orbit}", {"name": "Orbit station"})
    ada.patch(f"/api/projects/{orbit}", {"icon": "rocket"})
    ada.patch(f"/api/projects/{orbit}", {"icon": "flask-conical"})
    ada.patch(f"/api/projects/{orbit}", {"icon": ""})
    ada.patch(f"/api/projects/{orbit}", {"icon": "rocket"})
    ada.patch(f"/api/projects/{orbit}", {"agent_access": "selected", "agents": [forge.id]})
    ada.patch(f"/api/projects/{orbit}", {"invite": [quill.id]})
    ada.patch(f"/api/projects/{orbit}", {"remove": [quill.id]})
    ada.patch(f"/api/projects/{orbit}", {"agent_access": "all"})

    hull = ada.post(f"/api/projects/{orbit}/epics", {"name": "Hull", "description": "Everything outside."})["epic"]["id"]
    power = ada.post(f"/api/projects/{orbit}/epics", {"name": "Power"})["epic"]["id"]
    ada.patch(f"/api/epics/{power}", {"name": "Power and light", "description": "Cells, cables, lamps."})
    ada.patch(f"/api/epics/{power}", {"archived": True})
    ada.patch(f"/api/epics/{power}", {"archived": False})
    spare = ada.post(f"/api/projects/{orbit}/epics", {"name": "Spare"})["epic"]["id"]
    ada.delete(f"/api/epics/{spare}")
    ada.post(f"/api/epics/{spare}/restore")
    ada.delete(f"/api/epics/{spare}")
    for label in ("bug", "safety", "nice-to-have"):
        ada.post("/api/labels", {"name": label})

    # Issues: created with and without everything, then every field changes.
    airlock = issue(ada, orbit, "Seal the airlock", description="The inner door leaks.", status="todo", epic_id=hull, labels=["bug", "safety"], complexity="mid")
    panels = issue(ada, orbit, "Mount the solar panels", status="backlog", epic_id=power)
    cables = issue(bo, orbit, "Route the cables", description=f"After {panels}. See also {airlock} and NOPE-1x.", assignee_id=bo.id, status="todo")
    lamps = issue(ada, orbit, "Fit the lamps", assignee_id=forge.id, status="todo", complexity="trivial")
    paint = issue(bo, orbit, "Paint the hull")
    drill = issue(ada, orbit, "Run the fire drill", labels=["safety"], due_date="2031-05-01", due_time="08:00", due_tz="Europe/Madrid")

    ada.patch(f"/api/issues/{airlock}", {"title": "Seal the inner airlock"})
    ada.patch(f"/api/issues/{airlock}", {"description": f"The inner door leaks. Blocks {panels}."})
    ada.patch(f"/api/issues/{airlock}", {"description": f"The inner door leaks. Blocks {panels} and {cables}."})
    ada.patch(f"/api/issues/{airlock}", {"description": f"The inner door leaks. Blocks {cables}."})
    ada.patch(f"/api/issues/{airlock}", {"assignee_id": ada.id, "due_date": "2031-03-14", "complexity": "deep"})
    ada.patch(f"/api/issues/{airlock}", {"labels": ["bug"], "epic_id": None})
    ada.patch(f"/api/issues/{airlock}", {"epic_id": hull, "due_date": None, "complexity": None})
    ada.patch(f"/api/issues/{airlock}", {"pull_requests": {"add": ["https://code.example.test/orbit/pull/7", "https://code.example.test/orbit/pull/8"]}})
    ada.patch(f"/api/issues/{airlock}", {"pull_requests": {"remove": ["https://code.example.test/orbit/pull/7"]}})
    ada.patch(f"/api/issues/{airlock}", {"status": "in_progress"})
    bo.patch(f"/api/issues/{paint}", {"assignee_id": bo.id, "status": "todo"})
    bo.patch(f"/api/issues/{paint}", {"assignee_id": None})

    # A due time: each part of it moved alone, the time taken away, and one set again and left.
    ada.patch(f"/api/issues/{panels}", {"due_date": "2031-04-02", "due_time": "15:00", "due_tz": "Europe/Madrid"})
    ada.patch(f"/api/issues/{panels}", {"due_time": "23:30"})
    ada.patch(f"/api/issues/{panels}", {"due_tz": "America/New_York"})
    ada.patch(f"/api/issues/{panels}", {"due_date": "2031-04-03"})
    ada.patch(f"/api/issues/{panels}", {"due_time": None})
    ada.patch(f"/api/issues/{panels}", {"due_time": "09:15", "due_tz": "Pacific/Auckland"})
    ada.patch(f"/api/issues/{paint}", {"due_date": "2031-06-07", "due_time": "12:00", "due_tz": "Europe/Madrid"})
    ada.patch(f"/api/issues/{paint}", {"due_date": None})

    # Moves: the board's order, with and without a new status, and into Waiting with its note.
    ada.post(f"/api/issues/{drill}/move", {"status": "todo", "before": cables})
    ada.post(f"/api/issues/{drill}/move", {"after": cables})
    ada.post(f"/api/issues/{panels}/move", {"status": "todo"})
    bo.post(f"/api/issues/{cables}/move", {"status": "waiting", "note": f"Waiting for {airlock}, from Ada."})
    bo.post(f"/api/issues/{cables}/move", {"status": "in_progress"})

    # Links: every relation, one taken away again.
    ada.patch(f"/api/issues/{airlock}", {"add_links": [{"relation": "blocks", "key": cables}]})
    ada.patch(f"/api/issues/{panels}", {"add_links": [{"relation": "blocked_by", "key": airlock}]})
    ada.patch(f"/api/issues/{lamps}", {"add_links": [{"relation": "parent", "key": panels}]})
    ada.patch(f"/api/issues/{panels}", {"add_links": [{"relation": "sub_issue", "key": cables}]})
    ada.patch(f"/api/issues/{paint}", {"add_links": [{"relation": "relates", "key": drill}]})
    ada.patch(f"/api/issues/{paint}", {"remove_links": [{"relation": "relates", "key": drill}]})
    twin = issue(bo, orbit, "Seal the airlock door")
    bo.patch(f"/api/issues/{twin}", {"add_links": [{"relation": "duplicate_of", "key": airlock}], "status": "canceled"})

    # Comments: mentions of people and of issues, replies, and one with a file.
    first = comment(ada, airlock, f"@{{{bo.id}}} can you look? It holds up {cables}.")
    second = comment(bo, airlock, "Looking now.", reply_to=first)
    comment(forge, airlock, f"I can take {lamps} meanwhile. @{{{ada.id}}}", reply_to=second)
    comment(ada, airlock, "Emoji and scripts: \U0001F680 día, Größe, 日本語.")

    # Files: on the issue, taken by a comment, removed, restored.
    plan = ada.upload(airlock, "plan.txt", b"door, seal, test\n", "text/plain")
    photo = ada.upload(airlock, "seal.txt", b"a photo would go here\n", "text/plain")
    comment(ada, airlock, "The plan is attached.", attachments=[plan["id"]])
    ada.delete(f"/api/files/{photo['id']}")
    ada.post(f"/api/files/{photo['id']}/restore")
    extra = bo.upload(cables, "lengths.csv", b"run,metres\n1,12\n", "text/csv")
    bo.delete(f"/api/files/{extra['id']}")

    # Claims: an agent takes its issue, renews, a person releases it; another ends by closing.
    forge.post(f"/api/issues/{lamps}/claim", {"session": "s-1", "label": "forge@bench", "url": "https://sessions.example.test/s-1", "ttl_secs": 600})
    forge.post(f"/api/issues/{lamps}/claim", {"session": "s-1", "ttl_secs": 900})
    ada.delete(f"/api/issues/{lamps}/claim")
    forge.post(f"/api/issues/{lamps}/claim", {"session": "s-2"})
    forge.post(f"/api/issues/{lamps}/move", {"status": "in_progress"})

    # Pause and resume.
    ada.post(f"/api/issues/{lamps}/pause")
    ada.post(f"/api/issues/{lamps}/resume")
    ada.post(f"/api/issues/{lamps}/pause")

    # Requests: every kind of answer block the story can make without pictures.
    pick = ask(forge, lamps, ada.id, "Which lamps?", [
        {"type": "text", "text": "Two kinds fit the rail."},
        {"type": "choice", "id": "kind", "label": "Kind", "options": options("Warm", "Cold")},
        {"type": "number", "id": "count", "label": "How many", "unit": "lamps", "min": 1, "max": 12, "step": 1, "suggested": 6},
    ], app={"domain": "shop.example.test", "name": "Lamp shop"})
    ada.post(f"/api/requests/{pick}/answer", {"values": {"kind": {"type": "choice", "option": "2"}, "count": {"type": "number", "value": 8}}})
    ada.post(f"/api/requests/{pick}/reopen")
    ada.post(f"/api/requests/{pick}/answer", {"values": {"kind": {"type": "choice", "option": "1"}, "count": {"type": "number", "value": 6}}})

    several = ask(forge, lamps, ada.id, "Where do they go?", [
        {"type": "multi", "id": "rooms", "label": "Rooms", "options": options("Lab", "Galley", "Dock"), "min": 1, "max": 2},
        {"type": "range", "id": "budget", "label": "Budget", "unit": "€", "min": 0, "max": 500, "step": 50, "suggested": [100, 200]},
        {"type": "free_text", "id": "why", "label": "Why", "placeholder": "A line is enough"},
    ])
    ada.post(f"/api/requests/{several}/answer", {"values": {
        "rooms": {"type": "multi", "options": ["1", "3"]},
        "budget": {"type": "range", "min": 100, "max": 250},
        "why": {"type": "free_text", "text": "The dock is dark."},
    }})

    go = ask(forge, lamps, ada.id, "Order them?", [{"type": "approval", "label": "Order six warm lamps"}])
    ada.post(f"/api/requests/{go}/answer", {"values": {"approval": {"type": "approval", "approved": False, "note": "Wait for the budget."}}})

    letter = ask(forge, lamps, ada.id, "Send this to the supplier?", [
        {"type": "draft", "label": "Send", "text": "Hello, six warm lamps please.", "meta": [{"label": "To", "value": "orders@shop.example.test"}]},
    ])
    ada.post(f"/api/requests/{letter}/answer", {"values": {"draft": {"type": "draft", "approved": True, "text": "Hello, eight warm lamps please."}}})

    words = ask(forge, lamps, ada.id, "Rail or hooks?", [{"type": "choice", "options": options("Rail", "Hooks")}])
    ada.post(f"/api/requests/{words}/answer", {"words": "Neither: magnets."})

    elsewhere = ask(forge, lamps, bo.id, "Dim them at night?", [{"type": "choice", "options": options("Yes", "No")}])
    forge.post(f"/api/requests/{elsewhere}/resolve", {"outcome": "answered_elsewhere", "answer": {"values": {"choice": {"type": "choice", "option": "1"}}}, "note": "in the stand-up"})
    dropped = ask(forge, lamps, ada.id, "Blue ones too?", [{"type": "free_text"}])
    forge.post(f"/api/requests/{dropped}/resolve", {"outcome": "withdrawn", "note": "No longer needed."})
    silent = ask(forge, lamps, ada.id, "Spare bulbs?", [{"type": "approval"}])
    forge.post(f"/api/requests/{silent}/resolve", {"outcome": "withdrawn"})
    ask(forge, lamps, ada.id, "Which switch?", [{"type": "choice", "id": "switch", "options": options("Toggle", "Dial", "None")}])

    # The Inbox's marks: only the viewer's stream carries them.
    rows = ada.get("/api/me/inbox")["rows"]
    if rows:
        seq = max(r.get("seq", 0) for r in rows)
        ada.post("/api/me/inbox/marks", {"marks": [{"issue_key": rows[0]["issue_key"], "read_through": seq, "archived_through": 0}]})

    # Push settings: private like the marks, so also only in the viewer's stream.
    ada.patch("/api/me/notifications", {"replies": False, "quiet": {"enabled": True, "from": "22:00", "to": "07:00", "tz": "Europe/Madrid"}})

    # Recurring issues: every field of one changes, and it pauses and resumes. An agent makes one from an existing
    # issue, which is deleted and restored. A third is deleted for good. The last one's first period is the next
    # minute, so the server makes its first copy within a minute, with recurrence_id and occurrence_at, and the
    # copy closes. Its next period is a day away, long after the recording ends.
    rounds = ada.post(f"/api/projects/{orbit}/recurrences", {
        "text": "every weekday at 9", "tz": "Europe/Madrid", "title": "Walk the hull", "description": "Look for dents.",
        "labels": ["safety"], "assignee_id": bo.id, "epic_id": hull, "complexity": "trivial",
    })["recurrence"]["id"]
    ada.patch(f"/api/recurrences/{rounds}", {"title": "Walk the outer hull", "labels": ["safety", "bug"], "complexity": "mid"})
    ada.patch(f"/api/recurrences/{rounds}", {"description": "", "assignee_id": None, "epic_id": None, "complexity": None})
    ada.patch(f"/api/recurrences/{rounds}", {"text": "30 8 * * 1,4", "tz": "Atlantic/Canary"})
    ada.patch(f"/api/recurrences/{rounds}", {"paused": True})
    ada.patch(f"/api/recurrences/{rounds}", {"paused": False})
    bins = issue(ada, orbit, "Empty the bins", status="todo", assignee_id=forge.id)
    weekly = forge.post(f"/api/projects/{orbit}/recurrences", {"text": "every friday at 18:00", "from_issue": bins})["recurrence"]["id"]
    ada.delete(f"/api/recurrences/{weekly}")
    ada.post(f"/api/recurrences/{weekly}/restore")
    spares = ada.post(f"/api/projects/{orbit}/recurrences", {"text": "every month on the 1st", "title": "Count the spares"})["recurrence"]["id"]
    ada.delete(f"/api/recurrences/{spares}")
    logbook = ada.post(f"/api/projects/{orbit}/recurrences", {"text": next_minute_cron(), "tz": "UTC", "title": "Read the logbook", "assignee_id": ada.id})["recurrence"]["id"]
    ada.patch(f"/api/issues/{first_copy(ada, logbook)}", {"status": "done"})

    # Deletes and restores: an issue with everything on it, and a whole project.
    ada.delete(f"/api/issues/{airlock}")
    ada.post(f"/api/issues/{airlock}/restore")
    ada.delete(f"/api/issues/{drill}")
    gone = issue(bo, orbit, "Count the screws")
    bo.delete(f"/api/issues/{gone}")

    dock = ada.post("/api/projects", {"key": "DOCK", "name": "Dock"})["project"]["id"]
    ramp = ada.post(f"/api/projects/{dock}/epics", {"name": "Ramp"})["epic"]["id"]
    bay = issue(ada, dock, "Clear the bay", epic_id=ramp, status="todo", assignee_id=forge.id)
    crane = issue(ada, dock, "Service the crane", description=f"Needs {bay} first.")
    ada.patch(f"/api/issues/{crane}", {"add_links": [{"relation": "blocked_by", "key": bay}]})
    comment(bo, bay, f"Half done. {crane} can start.")
    ada.upload(bay, "bay.txt", b"empty\n", "text/plain")
    ask(forge, bay, ada.id, "Move the crates?", [{"type": "approval"}])
    forge.post(f"/api/issues/{bay}/claim", {"session": "s-3"})
    ada.delete(f"/api/projects/{dock}")
    ada.post(f"/api/projects/{dock}/restore")

    # To another project: an issue with a time and its sub-issue go, get another time there, come back as they
    # left, and go for good.
    hatch = issue(ada, orbit, "Grease the hatch", due_date="2031-07-08", due_time="15:00", due_tz="America/New_York")
    hinge = issue(bo, orbit, "Oil the hinge", parent=hatch, due_date="2031-07-07", due_time="09:30", due_tz="Europe/Madrid")
    comment(bo, hinge, "The left one squeaks.")
    there = ada.post(f"/api/issues/{hatch}/move", {"project": dock})["issue"]["key"]
    ada.patch(f"/api/issues/{there}", {"due_time": "16:45", "due_tz": "Europe/Madrid"})
    ada.post(f"/api/issues/{hatch}/restore")
    ada.post(f"/api/issues/{hatch}/move", {"project": dock})

    scrap = ada.post("/api/projects", {"key": "SCRAP", "name": "Scrap"})["project"]["id"]
    issue(ada, scrap, "Sort the scrap")
    ada.delete(f"/api/projects/{scrap}")

    # The viewer's own project (only its owner sees it), with an agent let in and out.
    own = next(p["id"] for p in ada.get("/api/projects") if p.get("owner_id") == ada.id)
    note = issue(ada, own, "Call the supplier", description="Private.")
    ada.patch(f"/api/projects/{own}", {"invite": [forge.id]})
    ada.patch(f"/api/issues/{note}", {"assignee_id": forge.id})
    ada.patch(f"/api/projects/{own}", {"invite": [quill.id]})
    ada.patch(f"/api/projects/{own}", {"remove": [quill.id]})
    # Bo's own project: none of it may reach the viewer.
    theirs = next(p["id"] for p in bo.get("/api/projects") if p.get("owner_id") == bo.id)
    issue(bo, theirs, "Not for Ada")

    # Closing: done ends a claim, and a parent closes its sub-issues.
    forge.post(f"/api/issues/{lamps}/move", {"status": "in_review"})
    ada.post(f"/api/issues/{lamps}/resume")
    forge.post(f"/api/issues/{lamps}/move", {"status": "done"})
    ada.patch(f"/api/issues/{panels}", {"status": "done", "close_sub_issues": True})


def grow(base: str, ada: Client, target: int) -> None:
    """More of the ordinary work, until the log holds about `target` events."""
    seq = ada.get("/api/snapshot")["seq"]
    bulk = ada.post("/api/projects", {"key": "BULK", "name": "Bulk"})["project"]["id"]
    statuses = ["backlog", "todo", "in_progress", "in_review", "done"]
    n = 0
    while seq < target:
        n += 1
        key = issue(ada, bulk, f"Task {n}", description=f"Step {n} of the long list.", status=statuses[n % len(statuses)], labels=["bug"] if n % 3 == 0 else [])
        comment(ada, key, f"Note {n}.")
        if n % 2 == 0:
            comment(ada, key, f"Second note {n}.")
        if n % 4 == 0:
            ada.patch(f"/api/issues/{key}", {"title": f"Task {n}, renamed"})
        seq = ada.get("/api/snapshot")["seq"] if n % 20 == 0 else seq + 3


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def start_server(binary: str, home: str, port: int, bind: str, log_path: str) -> subprocess.Popen:
    if port in RESERVED_PORTS:
        sys.exit(f"port {port} belongs to a server with real data: refused")
    subprocess.run([binary, "--home", home, "init"], check=True, stdout=subprocess.DEVNULL)
    subprocess.run(
        [binary, "--home", home, "user", "create", "--email", ADA["email"], "--name", ADA["name"], "--role", "Admin"],
        input=PASSWORD + "\n", text=True, check=True, stdout=subprocess.DEVNULL,
    )
    log = open(log_path, "w")
    server = subprocess.Popen([binary, "--home", home, "serve", "--port", str(port), "--bind", bind], stdout=log, stderr=subprocess.STDOUT)
    deadline = time.time() + READY_TIMEOUT_S
    while time.time() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.5):
                return server
        except OSError:
            time.sleep(0.2)
    server.terminate()
    sys.exit("the server did not come up")


def read_stream(ada: Client) -> list:
    """The whole of `/api/sync?after=0` for the viewer: read until the stream goes quiet."""
    req = urllib.request.Request(ada.base + ada.path("/api/sync?after=0"))
    req.add_header("Cookie", ada.cookie)
    events = []
    res = urllib.request.urlopen(req, timeout=30)
    res.fp.raw._sock.settimeout(STREAM_IDLE_S)
    try:
        for line in res:
            text = line.decode().rstrip("\n")
            if text.startswith("data:"):
                events.append(json.loads(text[len("data:"):].strip()))
    except (TimeoutError, socket.timeout):
        pass
    finally:
        res.close()
    return events


def write_json(path: str, value) -> None:
    with open(path, "w") as f:
        json.dump(value, f, indent=1, ensure_ascii=False, sort_keys=True)
        f.write("\n")


def remove_home(home: str) -> None:
    """Only ever a folder this script made in the temporary directory."""
    real = os.path.realpath(home)
    if os.path.basename(real).startswith(TEMP_PREFIX) and os.path.dirname(real) == os.path.realpath(tempfile.gettempdir()):
        shutil.rmtree(real)
    else:
        sys.exit(f"not removing {home}: not a folder of this script")


def record(args) -> None:
    home = tempfile.mkdtemp(prefix=TEMP_PREFIX)
    port = free_port()
    server = start_server(args.bin, home, port, "127.0.0.1", os.path.join(home, "server.log"))
    try:
        base = f"http://127.0.0.1:{port}"
        ada = login(base, ADA["email"], PASSWORD)
        story(base, ada, [args.bin, "--home", home])
        print(f"story played; waiting {SETTLE_WAIT_S} s for the server to close the text saves", flush=True)
        time.sleep(SETTLE_WAIT_S)
        events = read_stream(ada)
        snapshot = ada.get("/api/snapshot")
        if events[-1]["seq"] != snapshot["seq"]:
            sys.exit(f"the log ends at {events[-1]['seq']} and the snapshot at {snapshot['seq']}: record again")
        os.makedirs(args.out, exist_ok=True)
        write_json(os.path.join(args.out, "recorded-log.json"), events)
        write_json(os.path.join(args.out, "recorded-snapshot.json"), snapshot)
        kinds = sorted({e["kind"] for e in events})
        print(f"{len(events)} events, {len(kinds)} kinds, seq {snapshot['seq']}")
        print("\n".join(kinds))
    finally:
        server.terminate()
        server.wait(timeout=10)
        remove_home(home)


def serve(args) -> None:
    home = tempfile.mkdtemp(prefix=TEMP_PREFIX)
    log_path = args.log or os.path.join(home, "server.log")
    server = start_server(args.bin, home, args.port, args.bind, log_path)

    def stop(*_):
        # Only asks: the cleanup below runs once the wait it interrupts has let go of the server.
        raise KeyboardInterrupt

    signal.signal(signal.SIGINT, stop)
    signal.signal(signal.SIGTERM, stop)
    try:
        base = f"http://127.0.0.1:{args.port}"
        ada = login(base, ADA["email"], PASSWORD)
        story(base, ada, [args.bin, "--home", home])
        if args.events:
            grow(base, ada, args.events)
        print(f"ready: {base} home {home} log {log_path} login {ADA['email']} / {PASSWORD} seq {ada.get('/api/snapshot')['seq']}", flush=True)
        server.wait()
    except KeyboardInterrupt:
        print("stopped", flush=True)
    finally:
        server.terminate()
        server.wait(timeout=10)
        remove_home(home)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    rec = commands.add_parser("record")
    rec.add_argument("--bin", required=True)
    rec.add_argument("--out", required=True)
    rec.set_defaults(run=record)
    srv = commands.add_parser("serve")
    srv.add_argument("--bin", required=True)
    srv.add_argument("--port", type=int, required=True)
    srv.add_argument("--bind", default="127.0.0.1")
    srv.add_argument("--events", type=int, default=0)
    srv.add_argument("--log")
    srv.set_defaults(run=serve)
    args = parser.parse_args()
    args.run(args)


if __name__ == "__main__":
    main()
