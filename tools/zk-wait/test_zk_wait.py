#!/usr/bin/env python3
"""Tests for zk-wait against a fake HTTP server (stdlib unittest)."""

import copy
import importlib.util
import json
import os
import pathlib
import shlex
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse
from importlib.machinery import SourceFileLoader
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ZK_WAIT = pathlib.Path(__file__).resolve().with_name("zk-wait")
# A run that must wake exits on the event, so a long limit costs nothing; it only keeps a loaded
# machine from reaching the timeout before the test has produced the event.
WAKE_WAIT = 30
FIRST = "zirkular"  # the workspace of a ref that names none


def split_ref(ref):
    """("home", "T-1") of "home/T-1"; a bare key is in the first workspace."""
    slug, _, key = ref.rpartition("/")
    return slug or FIRST, key


class FakeZirkular:
    def __init__(self, port=0):
        self.after_claims = None  # runs once, between a read of the claims and the next read
        self.lock = threading.RLock()
        self.port = port
        self.me_id = "m_tenex"
        self.token = "zkt_test_secret_token"
        self.members = [
            {
                "id": self.me_id,
                "kind": "agent",
                "name": "Tenex",
                "short": "Tenex",
                "avatar": "orbit",
                "email": None,
                "role": None,
                "created_at": 1,
                "revoked_at": None,
            },
            {
                "id": "u_unai",
                "kind": "human",
                "name": "Unai Esteibar",
                "short": "Unai",
                "avatar": "UE",
                "email": "unai@example.test",
                "role": "Admin",
                "created_at": 1,
                "revoked_at": None,
            },
            {
                "id": "u_ane",
                "kind": "human",
                "name": "Ane Goikoetxea",
                "short": "Ane",
                "avatar": "AG",
                "email": "ane@example.test",
                "role": "Member",
                "created_at": 1,
                "revoked_at": None,
            },
        ]
        self.workspaces = [FIRST]
        self.feed = []
        self.claims = {}  # (workspace slug, key) -> claim
        self.seq = 0
        self.now = 1_000_000
        self.forced_error = None
        self.request_log = []
        self.httpd = None
        self.thread = None

    def _add_event(self, actor, kind, ref, payload):
        slug, issue_key = split_ref(ref)
        with self.lock:
            self.seq += 1
            self.now += 1000
            event = {
                "seq": self.seq,
                "at": self.now,
                "actor": actor,
                "kind": kind,
                "issue_key": issue_key,
                "workspace": slug,
                "payload": copy.deepcopy(payload),
            }
            self.feed.append(event)
            return copy.deepcopy(event)

    def claim(self, key, session, member=None):
        with self.lock:
            self.claims[split_ref(key)] = {"member": member or self.me_id, "session": session}
            return key

    def unclaim(self, key):
        with self.lock:
            self.claims.pop(split_ref(key), None)

    def claimed_issues(self):
        with self.lock:
            return [
                {
                    "key": key,
                    "workspace": slug,
                    "claim": {
                        "member": claim.get("member", self.me_id),
                        "session": claim["session"],
                        "label": None,
                        "url": None,
                        "expires_at": self.now + 100_000,
                        "renewed_at": self.now,
                        "stale": False,
                    },
                }
                for (slug, key), claim in sorted(self.claims.items())
            ]

    def move_to_done(self, key, actor="u_unai"):
        with self.lock:
            self.claims.pop(split_ref(key), None)
        self._add_event(
            actor,
            "issue.released",
            key,
            {"member": self.me_id, "reason": "done"},
        )
        return self.set_status(key, "done", actor=actor)

    def comment(self, key, actor, body, mentions=None):
        return self._add_event(
            actor,
            "comment.created",
            key,
            {"id": "c_%d" % (self.seq + 1), "body": body, "mentions": mentions or []},
        )

    def pause(self, key, actor="u_unai"):
        return self._add_event(actor, "issue.paused", key, {})

    def resume(self, key, actor="u_unai"):
        return self._add_event(actor, "issue.resumed", key, {})

    def set_status(self, key, status, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.updated",
            key,
            {"status": {"from": "todo", "to": status}},
        )

    def assign(self, key, assignee_id, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.updated",
            key,
            {"assignee": {"from": None, "to": assignee_id}},
        )

    def edit_text(self, key, field, before, after, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.updated",
            key,
            {field: {"from": before, "to": after}},
        )

    def settled(self, key, field, owners, mentions=None, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.text_settled",
            key,
            {
                "field": field,
                "through": self.seq,
                "mentions": mentions or [],
                "owners": owners,
            },
        )

    def create_issue_assigned(self, key, assignee_id, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.created",
            key,
            {"assignee_id": assignee_id, "title": "Issue " + key},
        )

    def release(self, key, member=None, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.released",
            key,
            {"member": member or self.me_id, "reason": "released"},
        )

    def delete_issue(self, key, actor="u_unai"):
        return self._add_event(
            actor,
            "issue.deleted",
            key,
            {"key": key, "title": "Issue " + key, "project_id": "p1"},
        )

    def answer_request(self, key, actor, request_id, payload):
        event_payload = {"id": request_id}
        event_payload.update(payload)
        return self._add_event(actor, "request.answered", key, event_payload)

    def _feed_page(self, after, limit):
        with self.lock:
            events = [e for e in self.feed if e["seq"] > after]
            page = events[:limit]
            if page and len(page) >= limit:
                nxt = page[-1]["seq"]
            else:
                nxt = max(after, self.seq)
            return {"events": copy.deepcopy(page), "next": nxt}

    @property
    def base_url(self):
        port = self.httpd.server_address[1] if self.httpd is not None else self.port
        return "http://127.0.0.1:%d" % port

    def start(self):
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, fmt, *args):
                return

            def _send(self, status, payload):
                raw = json.dumps(payload).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                parsed = urllib.parse.urlparse(self.path)
                query = urllib.parse.parse_qs(parsed.query)
                with fake.lock:
                    fake.request_log.append(self.path)
                    if fake.forced_error is not None:
                        status, payload = fake.forced_error
                        self._send(status, payload)
                        return
                    auth = self.headers.get("Authorization", "")
                    if auth != "Bearer " + fake.token:
                        self._send(
                            401,
                            {"error": {"code": "unauthenticated", "message": "not signed in"}},
                        )
                        return
                    if parsed.path == "/api/me":
                        mine = [{"id": "w_" + slug, "slug": slug, "name": slug.title(), "role": "member", "owners": []}
                                for slug in fake.workspaces]
                        self._send(200, {**fake.members[0], "workspaces": mine})
                        return
                    if parsed.path == "/api/members":
                        self._send(200, copy.deepcopy(fake.members))
                        return
                    if parsed.path == "/api/me/events":
                        after = int((query.get("after") or ["0"])[0])
                        limit = int((query.get("limit") or ["100"])[0])
                        self._send(200, fake._feed_page(after, limit))
                        return
                    if parsed.path == "/api/issues":
                        if (query.get("claimed") or ["false"])[0] != "true":
                            self._send(200, [])
                            return
                        claimed = copy.deepcopy(fake.claimed_issues())
                        then, fake.after_claims = fake.after_claims, None
                        if then:
                            then()
                        self._send(200, claimed)
                        return
                    self._send(
                        404,
                        {"error": {"code": "not_found", "message": "no such endpoint"}},
                    )

        self.httpd = ThreadingHTTPServer(("127.0.0.1", self.port), Handler)
        if self.port == 0:
            self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(
            target=lambda: self.httpd.serve_forever(poll_interval=0.02), daemon=True
        )
        self.thread.start()
        return self

    def stop(self):
        if self.httpd is not None:
            self.httpd.shutdown()
            self.httpd.server_close()
            self.httpd = None
        if self.thread is not None:
            self.thread.join(timeout=2)
            self.thread = None

    def __enter__(self):
        return self.start()

    def __exit__(self, exc_type, exc, tb):
        self.stop()


def wait_until(predicate, timeout=WAKE_WAIT):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(0.01)
    return predicate()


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


def zk_wait_module():
    """The zk-wait script as a module, for tests that call its functions in-process."""
    loader = SourceFileLoader("zk_wait_under_test", str(ZK_WAIT))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


def cursor_value(path):
    try:
        with open(path, "r", encoding="utf-8") as handle:
            return int(handle.read())
    except (OSError, ValueError):
        return None


class ZkWaitCase(unittest.TestCase):
    """A temporary folder, and zk-wait run against the fake."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)

    def cursor_path(self, name="s1"):
        return os.path.join(self.tmp.name, "zk-wait", name + ".cursor")

    def spawn(self, server, session="s1", cursor=None, timeout=WAKE_WAIT, interval=0.05,
              extra_args=None, env_override=None):
        cursor = cursor or self.cursor_path(session)
        env = os.environ.copy()
        env["ZIRKULAR_URL"] = server.base_url
        env["ZIRKULAR_TOKEN"] = server.token
        if env_override:
            env.update(env_override)
        cmd = [
            str(ZK_WAIT),
            "--url",
            server.base_url,
            "--session",
            session,
            "--interval",
            str(interval),
            "--timeout",
            str(timeout),
            "--cursor-file",
            cursor,
        ]
        if extra_args:
            cmd.extend(extra_args)
        return subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            env=env,
        )

    def assert_read_all_without_waking(self, proc, server, cursor, message):
        """zk-wait saves its cursor after it read events that do not wake it: once the cursor
        is the server's seq, it saw every event and went on waiting."""
        self.assertTrue(wait_until(lambda: cursor_value(cursor) == server.seq), "it never read the events")
        self.assertIsNone(proc.poll(), message)

    def finish(self, proc, timeout=WAKE_WAIT):
        out, err = proc.communicate(timeout=timeout)
        return proc.returncode, out, err



class ZkWaitTests(ZkWaitCase):
    def test_executable(self):
        self.assertTrue(os.access(ZK_WAIT, os.X_OK))

    def test_first_run_skips_history_then_comment_wakes_and_next_run_waits(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.comment("ZIR-1", "u_unai", "old history")
            cursor = self.cursor_path()

            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            with open(cursor, "r", encoding="utf-8") as handle:
                self.assertEqual(int(handle.read()), 1)
            server.comment("ZIR-1", "u_unai", "looks good, but too long")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-1 · Unai commented: "looks good, but too long"',
                    "next: act, then run zk-wait again",
                ],
            )
            with open(cursor, "r", encoding="utf-8") as handle:
                self.assertEqual(int(handle.read()), server.seq)
            self.assertEqual(os.stat(cursor).st_mode & 0o777, 0o600)
            self.assertEqual(os.stat(os.path.dirname(cursor)).st_mode & 0o777, 0o700)

            proc2 = self.spawn(server, cursor=cursor, timeout=0.3)
            code2, out2, err2 = self.finish(proc2)
            self.assertEqual(code2, 2, err2)
            self.assertEqual(out2, "")

            proc3 = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            server.pause("ZIR-1", "u_unai")
            code3, out3, err3 = self.finish(proc3)
            self.assertEqual(code3, 0, err3)
            self.assertEqual(
                out3.strip().splitlines(),
                [
                    "ZIR-1 · paused by Unai",
                    "next: act, then run zk-wait again",
                ],
            )

    def test_pause_resume_status_release_and_delete_digests(self):
        scenarios = [
            ("pause", lambda s: s.pause("ZIR-1", "u_unai"),
             "ZIR-1 · paused by Unai"),
            ("resume", lambda s: s.resume("ZIR-1", "u_unai"),
             "ZIR-1 · resumed by Unai"),
            ("status", lambda s: s.set_status("ZIR-1", "backlog", "u_unai"),
             "ZIR-1 · moved to Backlog by Unai"),
            ("waiting", lambda s: s.set_status("ZIR-1", "waiting", "u_unai"),
             "ZIR-1 · moved to Waiting by Unai"),
            ("release", lambda s: s.release("ZIR-1", actor="u_unai"),
             "ZIR-1 · claim released by Unai"),
            ("delete", lambda s: s.delete_issue("ZIR-1", "u_unai"),
             "ZIR-1 · deleted by Unai"),
        ]
        for name, trigger, expected in scenarios:
            with self.subTest(name=name):
                with FakeZirkular() as server:
                    server.claim("ZIR-1", name)
                    cursor = self.cursor_path(name)
                    proc = self.spawn(server, session=name, cursor=cursor, timeout=WAKE_WAIT)
                    self.assertTrue(wait_until(lambda p=cursor: os.path.exists(p)))
                    trigger(server)
                    code, out, err = self.finish(proc)
                    self.assertEqual(code, 0, err)
                    self.assertEqual(
                        out.strip().splitlines(),
                        [expected, "next: act, then run zk-wait again"],
                    )

    def test_answers_read_as_what_the_person_typed(self):
        cases = [
            ({"values": {"b": {"type": "multi", "options": ["1", "2"], "labels": ["A", "B"]}}}, "picked A, B"),
            ({"values": {"b": {"type": "range", "min": 10, "max": 30, "unit": "s"}}}, "10–30 s"),
            ({"values": {"b": {"type": "range", "min": 10, "max": 30, "unit": "€", "unit_first": True}}}, "€10–30"),
            ({"values": {"b": {"type": "number", "value": 45, "unit": "s"}}}, "45 s"),
            ({"values": {"b": {"type": "approval", "approved": False, "note": "too risky"}}}, "rejected — too risky"),
            ({"values": {"b": {"type": "draft", "approved": True, "changed": True}}}, "approved with edits"),
            ({"values": {"b": {"type": "free_text", "text": "Use the second"}}}, '"Use the second"'),
            ({"words": "Neither, ship Friday"}, '"Neither, ship Friday"'),
        ]
        zk_wait = zk_wait_module()
        for payload, said in cases:
            with self.subTest(said):
                self.assertEqual(zk_wait.answer_text(payload), said)

    def test_request_answer_mention_and_assignment_digests(self):
        with FakeZirkular() as server:
            server.claim("ZIR-4", "req")
            cursor = self.cursor_path("req")
            proc = self.spawn(server, session="req", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.answer_request(
                "ZIR-4", "u_unai", "r_12", {"values": {"s": {"type": "choice", "option": "1", "label": "Waiting"}}}
            )
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-4 · request r_12 answered: picked Waiting',
                    "next: act, then run zk-wait again",
                ],
            )

        with FakeZirkular() as server:
            server.claim("ZIR-5", "mention")
            cursor = self.cursor_path("mention")
            proc = self.spawn(server, session="mention", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment(
                "ZIR-5", "u_ane", "ping @tenex", mentions=[server.me_id]
            )
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-5 · Ane commented: "ping @tenex"',
                    "next: act, then run zk-wait again",
                ],
            )

        with FakeZirkular() as server:
            server.claim("ZIR-2", "assign")
            cursor = self.cursor_path("assign")
            proc = self.spawn(server, session="assign", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.assign("ZIR-2", server.me_id, "u_unai")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    "ZIR-2 · assigned to you by Unai",
                    "next: act, then run zk-wait again",
                ],
            )

        with FakeZirkular() as server:
            server.claim("ZIR-3", "created")
            cursor = self.cursor_path("created")
            proc = self.spawn(server, session="created", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.create_issue_assigned("ZIR-3", server.me_id, "u_unai")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    "ZIR-3 · assigned to you by Unai",
                    "next: act, then run zk-wait again",
                ],
            )

    def test_events_caused_by_member_never_wake(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.claim("ZIR-9", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment("ZIR-1", server.me_id, "my own note")
            server.set_status("ZIR-1", "in_progress", server.me_id)
            server.release("ZIR-1", member=server.me_id, actor=server.me_id)
            server.create_issue_assigned("ZIR-9", server.me_id, server.me_id)
            server.comment("ZIR-1", "u_unai", "now")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ['ZIR-1 · Unai commented: "now"', "next: act, then run zk-wait again"],
            )

    def test_text_saved_while_typing_never_wakes_and_the_next_comment_wakes_once(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            text = ""
            for letter in "Hello":
                server.edit_text("ZIR-1", "description", text, text + letter)
                text += letter
            server.edit_text("ZIR-1", "title", "Old", "New")
            self.assert_read_all_without_waking(proc, server, cursor, "a save woke it")
            server.comment("ZIR-1", "u_unai", "done typing")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ['ZIR-1 · Unai commented: "done typing"', "next: act, then run zk-wait again"],
            )

    def test_a_settled_edit_of_an_issue_that_is_mine_wakes_once_per_run(self):
        with FakeZirkular() as server:
            server.claim("ZIR-9", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.edit_text("ZIR-9", "description", "", "Hel")
            server.edit_text("ZIR-9", "description", "Hel", "Hello")
            self.assert_read_all_without_waking(proc, server, cursor, "the saves woke it")
            server.settled("ZIR-9", "description", owners=[server.me_id])
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ["ZIR-9 · Unai edited the description", "next: act, then run zk-wait again"],
            )

    def test_a_settled_title_says_title(self):
        with FakeZirkular() as server:
            server.claim("ZIR-9", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.settled("ZIR-9", "title", owners=[server.me_id])
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ["ZIR-9 · Unai edited the title", "next: act, then run zk-wait again"],
            )

    def test_my_own_settled_edit_and_one_that_only_mentions_me_never_wake(self):
        with FakeZirkular() as server:
            server.claim("ZIR-9", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.settled("ZIR-9", "description", owners=[server.me_id], actor=server.me_id)
            server.settled("ZIR-9", "description", owners=["u_other"], mentions=[server.me_id])
            self.assert_read_all_without_waking(proc, server, cursor, "it woke when it should not")
            server.comment("ZIR-9", "u_unai", "now")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ['ZIR-9 · Unai commented: "now"', "next: act, then run zk-wait again"],
            )

    def test_digest_is_capped_at_20_lines_newest_last(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            for i in range(25):
                server.comment("ZIR-1", "u_unai", "comment %d" % i)
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            lines = out.strip().splitlines()
            self.assertEqual(len(lines), 21)
            self.assertEqual(lines[-1], "next: act, then run zk-wait again")
            self.assertIn("comment 5", lines[0])
            self.assertIn("comment 24", lines[-2])
            self.assertEqual([line for line in lines if line.startswith("ZIR-1 ·")], lines[:-1])

    def test_timeout_and_default_cursor_location_and_permissions(self):
        with FakeZirkular() as server:
            home = os.path.join(self.tmp.name, "home")
            os.makedirs(home)
            env = os.environ.copy()
            env["HOME"] = home
            env["ZIRKULAR_URL"] = server.base_url
            env["ZIRKULAR_TOKEN"] = server.token
            cmd = [
                str(ZK_WAIT),
                "--session",
                "s1",
                "--interval",
                "0.05",
                "--timeout",
                "0.3",
            ]
            proc = subprocess.Popen(
                cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=env
            )
            out, err = proc.communicate(timeout=WAKE_WAIT)
            self.assertEqual(proc.returncode, 2, err)
            self.assertEqual(out, "")
            cursor = os.path.join(home, ".cache", "zk-wait", "s1.cursor")
            self.assertTrue(os.path.exists(cursor))
            self.assertEqual(os.stat(cursor).st_mode & 0o777, 0o600)
            self.assertEqual(os.stat(os.path.dirname(cursor)).st_mode & 0o777, 0o700)

    def test_401_exits_3_and_never_prints_token(self):
        with FakeZirkular() as server:
            cursor = self.cursor_path()
            secret = "zkt_wrong_secret_should_not_appear"
            proc = self.spawn(
                server,
                cursor=cursor,
                timeout=2,
                env_override={"ZIRKULAR_TOKEN": secret},
            )
            code, out, err = self.finish(proc)
            self.assertEqual(code, 3)
            self.assertIn("token rejected", err)
            self.assertNotIn(secret, out + err)
            self.assertNotIn(server.token, out + err)

    def test_other_4xx_exits_4_with_server_message(self):
        with FakeZirkular() as server:
            server.forced_error = (
                403,
                {"error": {"code": "forbidden", "message": "nope from server"}},
            )
            secret = server.token
            proc = self.spawn(server, cursor=self.cursor_path(), timeout=2)
            code, out, err = self.finish(proc)
            self.assertEqual(code, 4)
            self.assertIn("nope from server", err)
            self.assertNotIn(secret, out + err)

    def test_token_env_option_and_env_url(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "envs")
            cursor = self.cursor_path("envs")
            env = os.environ.copy()
            env["ZIRKULAR_URL"] = server.base_url
            env["ZIRKULAR_TOKEN"] = ""
            env["MY_AGENT_TOKEN"] = server.token
            cmd = [
                str(ZK_WAIT),
                "--token-env",
                "MY_AGENT_TOKEN",
                "--session",
                "envs",
                "--interval",
                "0.05",
                "--timeout",
                str(WAKE_WAIT),
                "--cursor-file",
                cursor,
            ]
            proc = subprocess.Popen(
                cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=env
            )
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.pause("ZIR-1", "u_unai")
            out, err = proc.communicate(timeout=WAKE_WAIT)
            self.assertEqual(proc.returncode, 0, err)
            self.assertIn("ZIR-1 · paused by Unai", out)

    def test_network_error_retries_until_server_starts(self):
        probe = socket.socket()
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
        probe.close()
        server = FakeZirkular(port=port)
        server.claim("ZIR-1", "s1")
        cursor = self.cursor_path()
        env = os.environ.copy()
        env["ZIRKULAR_URL"] = server.base_url
        env["ZIRKULAR_TOKEN"] = server.token
        cmd = [
            str(ZK_WAIT),
            "--url",
            server.base_url,
            "--session",
            "s1",
            "--interval",
            "0.05",
            "--timeout",
            str(WAKE_WAIT),
            "--cursor-file",
            cursor,
        ]
        proc = subprocess.Popen(
            cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=env
        )
        try:
            time.sleep(0.15)
            self.assertIsNone(proc.poll())
            server.start()
            self.assertTrue(wait_until(lambda: os.path.exists(cursor), timeout=WAKE_WAIT))
            server.pause("ZIR-1", "u_unai")
            out, err = proc.communicate(timeout=WAKE_WAIT)
            self.assertEqual(proc.returncode, 0, err)
            self.assertIn("ZIR-1 · paused by Unai", out)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=2)
            server.stop()


    def test_only_events_on_issues_claimed_by_the_session_wake(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.claim("ZIR-2", "another-session")
            cursor = self.cursor_path()
            proc = self.spawn(server, session="s1", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment("ZIR-2", "u_unai", "for another session")
            server.release("ZIR-2", actor="u_unai")
            self.assert_read_all_without_waking(proc, server, cursor, "another session's issue woke it")
            server.comment("ZIR-1", "u_unai", "for this session")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-1 · Unai commented: "for this session"',
                    "next: act, then run zk-wait again",
                ],
            )

    def test_issue_option_narrows_and_repeats_but_still_requires_the_session_claim(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.claim("ZIR-2", "s1")
            cursor = self.cursor_path("single-issue")
            proc = self.spawn(
                server,
                session="s1",
                cursor=cursor,
                timeout=WAKE_WAIT,
                extra_args=["--issue", "ZIR-1"],
            )
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment("ZIR-2", "u_unai", "held but not selected")
            self.assert_read_all_without_waking(proc, server, cursor, "--issue did not narrow the gate")
            server.comment("ZIR-1", "u_unai", "selected")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-1 · Unai commented: "selected"',
                    "next: act, then run zk-wait again",
                ],
            )

        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.claim("ZIR-2", "s1")
            server.claim("ZIR-3", "another-session")
            cursor = self.cursor_path("repeat-issue")
            proc = self.spawn(
                server,
                session="s1",
                cursor=cursor,
                timeout=WAKE_WAIT,
                extra_args=["--issue", "ZIR-1", "--issue", "ZIR-3"],
            )
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment("ZIR-2", "u_unai", "held but not selected")
            server.comment("ZIR-3", "u_unai", "selected but not held")
            self.assert_read_all_without_waking(proc, server, cursor, "a non-matching key woke it")
            server.comment("ZIR-1", "u_unai", "selected and held")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-1 · Unai commented: "selected and held"',
                    "next: act, then run zk-wait again",
                ],
            )

    def test_move_to_done_wakes_though_the_claim_is_gone_from_the_list(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            cursor = self.cursor_path("done")
            sidecar = cursor + ".claims"
            proc = self.spawn(server, session="s1", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            self.assertTrue(wait_until(lambda: os.path.exists(sidecar)))
            with open(sidecar, "r", encoding="utf-8") as handle:
                self.assertEqual(json.load(handle), ["zirkular/ZIR-1"])
            server.move_to_done("ZIR-1")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    "ZIR-1 · claim released by Unai",
                    "ZIR-1 · moved to Done by Unai",
                    "next: act, then run zk-wait again",
                ],
            )
            with open(sidecar, "r", encoding="utf-8") as handle:
                self.assertEqual(json.load(handle), [])

    def test_restart_filters_the_feed_with_the_sidecar_claims(self):
        with FakeZirkular() as server:
            cursor = self.cursor_path("restart")
            os.makedirs(os.path.dirname(cursor), exist_ok=True)
            with open(cursor, "w", encoding="utf-8") as handle:
                handle.write("0\n")
            sidecar = cursor + ".claims"
            with open(sidecar, "w", encoding="utf-8") as handle:
                json.dump(["ZIR-1"], handle)
            server.comment("ZIR-1", "u_unai", "held before the restart")
            server.comment("ZIR-2", "u_unai", "never held by the session")
            proc = self.spawn(server, session="restart", cursor=cursor, timeout=WAKE_WAIT)
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                [
                    'ZIR-1 · Unai commented: "held before the restart"',
                    "next: act, then run zk-wait again",
                ],
            )

    def test_unclaimed_assignment_does_not_wake_a_session(self):
        with FakeZirkular() as server:
            server.claim("ZIR-5", "unclaimed")
            cursor = self.cursor_path("unclaimed")
            proc = self.spawn(server, session="unclaimed", cursor=cursor, timeout=WAKE_WAIT)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.assign("ZIR-1", server.me_id, "u_unai")
            server.create_issue_assigned("ZIR-2", server.me_id, "u_unai")
            server.comment("ZIR-5", "u_unai", "now")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(
                out.strip().splitlines(),
                ['ZIR-5 · Unai commented: "now"', "next: act, then run zk-wait again"],
            )

    def test_missing_or_corrupt_sidecar_does_not_crash(self):
        cases = [
            ("missing", None),
            ("garbage", "{not json"),
            ("wrong-shape", '{"ZIR-1": true}'),
        ]
        for name, content in cases:
            with self.subTest(name=name), FakeZirkular() as server:
                server.claim("ZIR-1", "s1")
                cursor = self.cursor_path("sidecar-" + name)
                os.makedirs(os.path.dirname(cursor), exist_ok=True)
                with open(cursor, "w", encoding="utf-8") as handle:
                    handle.write("0\n")
                sidecar = cursor + ".claims"
                if content is not None:
                    with open(sidecar, "w", encoding="utf-8") as handle:
                        handle.write(content)
                server.comment("ZIR-1", "u_unai", "still works")
                proc = self.spawn(server, session="s1", cursor=cursor, timeout=WAKE_WAIT)
                code, out, err = self.finish(proc)
                self.assertEqual(code, 0, err)
                self.assertEqual(
                    out.strip().splitlines(),
                    [
                        'ZIR-1 · Unai commented: "still works"',
                        "next: act, then run zk-wait again",
                    ],
                )
                with open(sidecar, "r", encoding="utf-8") as handle:
                    self.assertEqual(json.load(handle), ["zirkular/ZIR-1"])


    def two_workspaces(self, server):
        server.workspaces = [FIRST, "home"]

    def test_the_same_key_in_two_workspaces_is_reported_with_each_workspace(self):
        with FakeZirkular() as server:
            self.two_workspaces(server)
            server.claim("zirkular/T-1", "s1")
            server.claim("home/T-1", "s1")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor, interval=0.3)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            with server.lock:  # both land in one poll
                server.comment("zirkular/T-1", "u_unai", "at work")
                server.comment("home/T-1", "u_ane", "at home")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(out.strip().splitlines(), [
                'T-1 in workspace zirkular · Unai commented: "at work"',
                'T-1 in workspace home · Ane commented: "at home"',
                "next: act, then run zk-wait again",
            ])

    def test_a_claim_in_one_workspace_never_wakes_for_the_same_key_in_another(self):
        with FakeZirkular() as server:
            self.two_workspaces(server)
            server.claim("zirkular/T-1", "s1")
            server.claim("home/T-1", "another-session")
            cursor = self.cursor_path()
            proc = self.spawn(server, cursor=cursor)
            self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
            server.comment("home/T-1", "u_unai", "for another session")
            server.release("home/T-1")
            self.assert_read_all_without_waking(proc, server, cursor, "the other workspace's T-1 woke it")
            server.unclaim("zirkular/T-1")
            server.release("zirkular/T-1")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(out.strip().splitlines(), [
                "T-1 in workspace zirkular · claim released by Unai",
                "next: act, then run zk-wait again",
            ])

    def test_issue_option_takes_a_key_of_any_workspace_or_one_of_a_workspace(self):
        for given, expected in (("home/T-1", ["home"]), ("T-1", ["zirkular", "home"])):
            with self.subTest(given), FakeZirkular() as server:
                self.two_workspaces(server)
                for ref in ("zirkular/T-1", "home/T-1", "home/T-2"):
                    server.claim(ref, "s1")
                cursor = self.cursor_path(given.replace("/", "-"))
                proc = self.spawn(server, cursor=cursor, interval=0.3, extra_args=["--issue", given])
                self.assertTrue(wait_until(lambda: os.path.exists(cursor)))
                with server.lock:
                    server.pause("home/T-2")
                    server.pause("zirkular/T-1")
                    server.pause("home/T-1")
                code, out, err = self.finish(proc)
                self.assertEqual(code, 0, err)
                self.assertEqual(out.strip().splitlines()[:-1],
                                 [f"T-1 in workspace {slug} · paused by Unai" for slug in expected])

    def test_claims_saved_before_workspaces_still_wake_on_their_release(self):
        with FakeZirkular() as server:
            cursor = self.cursor_path()
            os.makedirs(os.path.dirname(cursor))
            pathlib.Path(cursor).write_text("0\n")
            pathlib.Path(cursor + ".claims").write_text('["T-1"]\n')
            server.release("T-1")
            code, out, err = self.finish(self.spawn(server, cursor=cursor))
            self.assertEqual(code, 0, err)
            self.assertIn("T-1 · claim released by Unai", out)

    def test_a_session_with_a_workspace_in_it_keeps_one_cursor_file_in_the_cache(self):
        with FakeZirkular() as server:
            home = os.path.join(self.tmp.name, "home")
            os.makedirs(home)
            env = {**os.environ, "HOME": home, "ZIRKULAR_URL": server.base_url, "ZIRKULAR_TOKEN": server.token}
            cmd = [str(ZK_WAIT), "--session", "hermes:home/T-1", "--interval", "0.05", "--timeout", "0.3"]
            proc = subprocess.run(cmd, capture_output=True, text=True, env=env, timeout=WAKE_WAIT)
            self.assertEqual(proc.returncode, 2, proc.stderr)
            files = os.listdir(os.path.join(home, ".cache", "zk-wait"))
            self.assertIn("hermes:home%2FT-1.cursor", files)


# A delivery command of one's own: keeps what it got, and fails while the file "refuse" exists.
DELIVER = """import json, os, sys
log, refuse, session = sys.argv[1], sys.argv[2], sys.argv[3]
digest, refused = sys.stdin.read(), os.path.exists(refuse)
with open(log, "a") as out:
    out.write(json.dumps({"session": session, "digest": digest.splitlines(), "ok": not refused}) + "\\n")
if refused:
    sys.exit("the session is busy")
"""
KEEPS_WATCHING = "next: act. zk-wait keeps watching, so do not start it again"
ENDED = "next: act. zk-wait has ended: the session holds no claim any more"


class DeliveryCase(ZkWaitCase):
    def setUp(self):
        super().setUp()
        root = pathlib.Path(self.tmp.name)
        self.log, self.refuse = root / "delivered.jsonl", root / "refuse"
        (root / "deliver.py").write_text(DELIVER)
        self.command = shlex.join([sys.executable, str(root / "deliver.py"), str(self.log), str(self.refuse)])

    def watch(self, server, **more):
        more.setdefault("extra_args", ["--harness-cmd", self.command, "--to", "chat-7"])
        proc = self.spawn(server, **more)
        self.addCleanup(self.kill, proc)
        return proc

    def kill(self, proc):
        if proc.poll() is None:
            proc.kill()
        proc.communicate()

    def attempts(self):
        return complete_records(self.log)

    def delivered(self, count):
        """The first ``count`` digests that arrived."""
        self.assertTrue(wait_until(lambda: len([a for a in self.attempts() if a["ok"]]) >= count), self.attempts())
        return [a["digest"] for a in self.attempts() if a["ok"]]

    def read_to_the_end(self, server):
        """Until one whole poll saw the server as it is now. The first cursor is saved before the claims are
        read, so the cursor alone does not say so: two more reads of the claims do."""
        seen = claim_reads(server)
        self.assertTrue(wait_until(lambda: claim_reads(server) >= seen + 2
                                   and cursor_value(self.cursor_path()) == server.seq), "it never read the events")


def claim_reads(server):
    return sum("claimed=true" in path for path in server.request_log)


class DeliveryTests(DeliveryCase):
    def test_a_digest_goes_to_the_session_and_it_keeps_watching(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.comment("ZIR-1", "u_unai", "first")
            self.assertEqual(self.delivered(1), [['ZIR-1 · Unai commented: "first"', KEEPS_WATCHING]])
            self.assertEqual(self.attempts()[0]["session"], "chat-7")
            self.read_to_the_end(server)
            server.comment("ZIR-1", "u_unai", "second")
            self.assertEqual(self.delivered(2)[1], ['ZIR-1 · Unai commented: "second"', KEEPS_WATCHING])
            self.assertIsNone(proc.poll())

    def test_a_failed_delivery_keeps_the_cursor_and_loses_no_event(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            before = cursor_value(self.cursor_path())
            self.refuse.touch()
            server.comment("ZIR-1", "u_unai", "first")
            self.assertTrue(wait_until(lambda: len(self.attempts()) >= 2), "it did not try again")
            self.assertEqual(cursor_value(self.cursor_path()), before)
            server.comment("ZIR-1", "u_unai", "second")
            self.refuse.unlink()
            self.assertEqual(self.delivered(1)[0], [
                'ZIR-1 · Unai commented: "first"', 'ZIR-1 · Unai commented: "second"', KEEPS_WATCHING])
            self.read_to_the_end(server)
            self.kill(proc)

    def test_a_failed_delivery_says_why_on_stderr(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            self.refuse.touch()
            proc = self.watch(server, timeout=3)
            self.assertTrue(wait_until(lambda: os.path.exists(self.cursor_path())))
            server.comment("ZIR-1", "u_unai", "hello")
            code, out, err = self.finish(proc)
            self.assertEqual(code, 2, err)
            self.assertIn("the session is busy", err)
            self.assertEqual(out, "")

    def test_a_release_is_delivered_and_ends_it(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.unclaim("ZIR-1")
            server.release("ZIR-1")
            code, _, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(self.delivered(1), [["ZIR-1 · claim released by Unai", ENDED]])

    def test_a_release_between_the_read_of_claims_and_of_the_feed_ends_it(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.after_claims = lambda: (server.unclaim("ZIR-1"), server.release("ZIR-1"))
            code, _, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertEqual(self.delivered(1), [["ZIR-1 · claim released by Unai", ENDED]])

    def test_the_sessions_own_release_ends_it_without_a_digest(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.unclaim("ZIR-1")
            server.release("ZIR-1", actor=server.me_id)
            code, _, err = self.finish(proc)
            self.assertEqual(code, 0, err)
            self.assertIn("holds no claim", err)
            self.assertEqual(self.attempts(), [])
            # The next run must not believe that the session still holds one.
            proc = self.watch(server, timeout=0.3)
            self.assertEqual(self.finish(proc)[0], 2)

    def test_one_of_two_claims_released_goes_on(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            server.claim("ZIR-2", "s1")
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.unclaim("ZIR-2")
            server.release("ZIR-2")
            self.assertEqual(self.delivered(1), [["ZIR-2 · claim released by Unai", KEEPS_WATCHING]])
            self.assertIsNone(proc.poll())

    def test_before_the_first_claim_it_waits(self):
        with FakeZirkular() as server:
            proc = self.watch(server)
            self.read_to_the_end(server)
            server.comment("ZIR-2", "u_unai", "not mine")
            self.assert_read_all_without_waking(proc, server, self.cursor_path(), "it ended with no claim yet")
            server.claim("ZIR-1", "s1")
            server.comment("ZIR-1", "u_unai", "mine")
            self.assertEqual(self.delivered(1)[0][0], 'ZIR-1 · Unai commented: "mine"')

    def test_stdout_of_the_command_is_the_stdout_of_zk_wait(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = self.watch(server, extra_args=["--harness-cmd", "sh -c cat", "--to", "chat-7"])
            self.read_to_the_end(server)
            server.unclaim("ZIR-1")
            server.release("ZIR-1")
            code, out, err = self.finish(proc)
            self.assertEqual((code, out.splitlines()), (0, ["ZIR-1 · claim released by Unai", ENDED]), err)

    def test_options_that_do_not_fit_are_refused_with_the_way_out(self):
        with FakeZirkular() as server:
            for options, words in (
                    (["--to", "chat-7"], "--harness"),
                    (["--harness", "codex"], "--to"),
                    (["--harness", "codex", "--harness-cmd", "true", "--to", "x"], "--harness-cmd"),
                    (["--harness", "claude-code", "--to", "x"], "background"),
                    (["--harness", "hermes", "--to", "x"], "background"),
                    (["--harness", "pi", "--to", "x"], "adapters/pi.ts"),
                    (["--harness", "codec", "--to", "x"], "codex, opencode, t3-code"),
                    (["--harness-cmd", "/no/such/command", "--to", "x"], "/no/such/command")):
                with self.subTest(options=options):
                    code, out, err = self.finish(self.spawn(server, extra_args=options, timeout=1))
                    self.assertEqual((code, out), (1, ""), err)
                    self.assertIn(words, err)
            self.assertEqual(server.request_log, [])


# One program that plays codex, opencode and t3: it records each call and answers with what the real
# one printed (codex-cli 0.174.0, OpenCode 2.4.4, T3 Code 0.1.9), by the mode in the file next to it.
FAKE_CLI = r'''import json, os, sys
here = os.path.dirname(os.path.abspath(__file__))
args = sys.argv[1:]
stdin = sys.stdin.read() if args[-1:] == ["-"] else ""
with open(os.path.join(here, "calls.jsonl"), "a") as out:
    out.write(json.dumps({"args": args, "stdin": stdin}) + "\n")
mode = open(os.path.join(here, "mode")).read()
thread = "00000000-0000-7000-8000-00000000ac3e"


def fail(*lines):
    sys.stderr.write("\n".join(lines) + "\n")
    sys.exit(1)


if args[:3] == ["app-server", "daemon", "version"]:
    if mode == "no daemon":
        fail("Error: failed to connect to /home/acme/.codex/app-server-control/app-server-control.sock", "",
             "Caused by:", "    No such file or directory (os error 2)")
    print(json.dumps({"status": "running", "backend": "pid", "managedCodexVersion": "0.174.0"}))
elif args[:1] == ["queue"]:
    if mode == "unknown session":
        fail("Error: failed to queue session message: thread/queue/add failed: failed to read thread: "
             "invalid thread-store request: no rollout found for thread id " + thread + " (code -32603)")
    print("Queued message 00000000-0000-7000-8000-00000000ac3f for thread " + thread + ".")
    if mode == "cannot resume":
        sys.stderr.write("Warning: message was queued, but could not resume thread " + thread +
                         ": start a local daemon or specify a server with --remote\n")
elif args[:2] == ["api", "post"]:
    if mode == "unknown session":
        print(json.dumps({"_tag": "SessionNotFoundError", "sessionID": "ses_nope",
                          "message": "Session not found: ses_nope"}))
        fail("", "HTTP 404 Not Found")
    print(json.dumps({"data": {"id": "msg_acme", "sessionID": "ses_acme", "type": "user",
                               "payload": {"text": "note"}, "delivery": "steer"}}))
elif args[:2] == ["thread", "send"]:
    if mode == "unknown session":
        fail("Thread " + args[2] + " was not found.")
    print("Sent.")
else:
    fail("unexpected arguments: " + " ".join(args))
'''
ADAPTERS = ZK_WAIT.with_name("adapters")
DIGEST = 'ZIR-1 · Unai commented: "first"\nnext: act. zk-wait keeps watching, so do not start it again\n'
CODEX_CHECK = ["app-server", "daemon", "version"]


class BundledAdapterTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = pathlib.Path(tmp.name)
        cli = self.root / "cli"
        cli.write_text("#!%s\n%s" % (sys.executable, FAKE_CLI))
        cli.chmod(0o755)
        self.env = {**os.environ, "ZK_WAIT_CODEX": str(cli), "ZK_WAIT_OPENCODE": str(cli),
                    "ZK_WAIT_T3_CODE": str(cli)}

    def deliver(self, harness, mode="ok", session="ses_acme", **env):
        (self.root / "mode").write_text(mode)
        calls = self.root / "calls.jsonl"
        calls.unlink(missing_ok=True)
        done = subprocess.run([sys.executable, str(ADAPTERS / harness), session], input=DIGEST,
                              capture_output=True, text=True, env={**self.env, **env}, timeout=WAKE_WAIT)
        made = [json.loads(line) for line in calls.read_text().splitlines()] if calls.exists() else []
        return done.returncode, done.stderr, made

    def test_codex_queues_the_digest_and_resumes_the_thread(self):
        code, err, made = self.deliver("codex")
        self.assertEqual(code, 0, err)
        self.assertEqual([call["args"] for call in made], [
            CODEX_CHECK, ["queue", "--thread", "ses_acme", "--message", DIGEST, "--resume"]])

    def test_codex_queues_nothing_without_a_daemon(self):
        code, err, made = self.deliver("codex", "no daemon")
        self.assertNotEqual(code, 0)
        self.assertIn("codex app-server daemon start", err)
        self.assertEqual([call["args"] for call in made], [CODEX_CHECK])

    def test_codex_fails_when_the_thread_cannot_be_resumed(self):
        code, err, _ = self.deliver("codex", "cannot resume")
        self.assertNotEqual(code, 0)
        self.assertIn("could not resume", err)

    def test_opencode_prompts_the_session_on_its_server(self):
        code, err, made = self.deliver("opencode")
        self.assertEqual(code, 0, err)
        self.assertEqual(len(made), 1)
        self.assertEqual(made[0]["args"][:4], ["api", "post", "/api/session/ses_acme/prompt", "-d"])
        self.assertEqual(json.loads(made[0]["args"][4]), {"text": DIGEST})

    def test_t3_code_sends_the_digest_to_the_thread(self):
        code, err, made = self.deliver("t3-code")
        self.assertEqual(code, 0, err)
        self.assertEqual(made, [{"args": ["thread", "send", "ses_acme", "-"], "stdin": DIGEST}])

    def test_a_session_the_harness_does_not_know_is_a_failure_that_says_so(self):
        for harness, words in (("codex", "no rollout found"), ("opencode", "Session not found"),
                               ("t3-code", "was not found")):
            with self.subTest(harness=harness):
                code, err, _ = self.deliver(harness, "unknown session")
                self.assertNotEqual(code, 0)
                self.assertIn(words, err.strip().splitlines()[-1])

    def test_a_harness_that_is_not_installed_names_the_variable(self):
        for harness, variable in (("codex", "ZK_WAIT_CODEX"), ("opencode", "ZK_WAIT_OPENCODE"),
                                  ("t3-code", "ZK_WAIT_T3_CODE")):
            with self.subTest(harness=harness):
                code, err, _ = self.deliver(harness, **{variable: "/no/such/program"})
                self.assertNotEqual(code, 0)
                self.assertIn(variable, err.strip().splitlines()[-1])

    def test_zk_wait_delivers_through_a_bundled_adapter(self):
        (self.root / "mode").write_text("ok")
        case = DeliveryCase("run")
        case.setUp()
        self.addCleanup(case.doCleanups)
        with FakeZirkular() as server:
            server.claim("ZIR-1", "s1")
            proc = case.spawn(server, extra_args=["--harness", "t3-code", "--to", "chat-7"],
                              env_override={"ZK_WAIT_T3_CODE": self.env["ZK_WAIT_T3_CODE"]})
            case.read_to_the_end(server)
            server.unclaim("ZIR-1")
            server.release("ZIR-1")
            code, _, err = case.finish(proc)
            self.assertEqual(code, 0, err)
        sent = json.loads((self.root / "calls.jsonl").read_text())
        self.assertEqual(sent["args"], ["thread", "send", "chat-7", "-"])
        self.assertEqual(sent["stdin"].splitlines()[0], "ZIR-1 · claim released by Unai")


# Stands in for Pi: loads the extension, starts a session, and runs the commands it reads on stdin.
FAKE_PI = r'''import { createInterface } from "node:readline";
import { pathToFileURL } from "node:url";

const say = (line) => console.log(JSON.stringify(line));
const handlers = {}, commands = {};
const { default: extension } = await import(pathToFileURL(process.argv[2]).href);
extension({
  on: (name, handler) => { handlers[name] = handler; },
  registerCommand: (name, command) => { commands[name] = command; },
  sendUserMessage: (text, options) => say({ sent: text.split("\n"), options }),
});
const ctx = {
  hasUI: process.argv[3] === "tui",
  sessionManager: { getSessionId: () => "pi-1" },
  ui: { notify: (message, level) => say({ notify: message, level }) },
};
await handlers.session_start({ reason: "startup" }, ctx);
say({ started: true });
for await (const line of createInterface({ input: process.stdin })) {
  if (line.startsWith("/zk-wait")) await commands["zk-wait"].handler(line.slice(9), ctx);
}
await handlers.session_shutdown({ reason: "quit" }, ctx);
'''


# The claim session of the fake Pi session, in the form the Zirkular skill asks for.
PI_CLAIM = "pi:pi-1"


class PiExtensionTests(unittest.TestCase):
    """adapters/pi.ts, run by Node against the fake server."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = pathlib.Path(tmp.name)
        (self.home / "pi.mjs").write_text(FAKE_PI)

    def start(self, server, mode="tui", url=True):
        env = {k: v for k, v in os.environ.items() if not k.startswith("ZIRKULAR_")}
        env.update(HOME=str(self.home), ZIRKULAR_TOKEN=server.token, **({"ZIRKULAR_URL": server.base_url} if url else {}))
        proc = subprocess.Popen(
            ["node", "--experimental-strip-types", "--no-warnings", str(self.home / "pi.mjs"),
             str(ADAPTERS / "pi.ts"), mode],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=env)
        said = []
        reader = threading.Thread(target=lambda: said.extend(map(json.loads, proc.stdout)), daemon=True)
        reader.start()
        self.addCleanup(self.stop, proc, reader)
        self.assertTrue(wait_until(lambda: {"started": True} in said or proc.poll() is not None))
        self.assertIsNone(proc.poll(), "the extension did not load")
        return proc, said

    def stop(self, proc, reader):
        # End the session first, so the extension stops its zk-wait: killing Node would leave it running.
        if proc.poll() is None:
            proc.stdin.close()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
        proc.wait()
        reader.join(timeout=5)
        for pipe in (proc.stdin, proc.stdout, proc.stderr):
            pipe.close()

    def command(self, proc, line):
        proc.stdin.write(line + "\n")
        proc.stdin.flush()

    def quit(self, proc):
        """Closing stdin shuts the session down: Node only exits if the extension left nothing running."""
        proc.stdin.close()
        self.assertEqual(proc.wait(timeout=WAKE_WAIT), 0)

    def cursor(self, session=PI_CLAIM):
        return self.home / ".cache" / "zk-wait" / (session + ".cursor")

    def read_to_the_end(self, server, session=PI_CLAIM):
        self.assertTrue(wait_until(lambda: cursor_value(self.cursor(session)) == server.seq), "it never read them")

    def sent(self, said, count):
        self.assertTrue(wait_until(lambda: len([line for line in said if "sent" in line]) >= count), said)
        return [line for line in said if "sent" in line]

    def test_it_watches_the_pi_session_from_the_start_and_stops_with_it(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", PI_CLAIM)
            proc, _ = self.start(server)
            self.read_to_the_end(server)
            self.quit(proc)

    def test_a_digest_becomes_a_message_of_the_live_session_and_it_watches_on(self):
        with FakeZirkular() as server:
            server.claim("ZIR-1", "lark")
            proc, said = self.start(server)
            self.command(proc, "/zk-wait lark --interval 0.05")
            self.read_to_the_end(server, "lark")
            server.comment("ZIR-1", "u_unai", "first")
            self.assertEqual(self.sent(said, 1)[0], {
                "sent": ['ZIR-1 · Unai commented: "first"', KEEPS_WATCHING], "options": {"deliverAs": "steer"}})
            server.unclaim("ZIR-1")
            server.release("ZIR-1")
            self.assertEqual(self.sent(said, 2)[1]["sent"], ["ZIR-1 · claim released by Unai", ENDED])
            server.claim("ZIR-2", "lark")
            self.assertTrue(wait_until(lambda: "ZIR-2" in (self.cursor("lark").with_suffix(".cursor.claims")
                                                           .read_text())), "it did not start again")
            self.read_to_the_end(server, "lark")
            server.comment("ZIR-2", "u_unai", "next")
            self.assertEqual(self.sent(said, 3)[2]["sent"][0], 'ZIR-2 · Unai commented: "next"')
            self.quit(proc)

    def test_without_a_screen_it_starts_nothing(self):
        with FakeZirkular() as server:
            proc, _ = self.start(server, mode="print")
            self.quit(proc)
            self.assertEqual(server.request_log, [])

    def test_without_a_server_address_it_waits_for_the_command_and_says_what_is_missing(self):
        with FakeZirkular() as server:
            proc, said = self.start(server, url=False)
            self.command(proc, "/zk-wait")
            self.assertTrue(wait_until(lambda: any(line.get("level") == "error" for line in said)), said)
            self.assertIn("ZIRKULAR_URL", [line for line in said if line.get("level") == "error"][0]["notify"])
            self.quit(proc)
            self.assertEqual(server.request_log, [])


if __name__ == "__main__":
    unittest.main()
