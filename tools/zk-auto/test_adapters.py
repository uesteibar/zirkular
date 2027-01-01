#!/usr/bin/env python3
"""Tests of the adapters in adapters/. Each one runs against a fake of its CLI that prints what the
real CLI printed (fixtures/, scrubbed), so a test needs no harness, account or model.

Run: python3 tools/zk-auto/test_adapters.py
"""
import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import unittest
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ADAPTERS = HERE / "adapters"
FIXTURES = HERE / "fixtures"
UUID = "00000000-0000-4000-8000-000000000001"

# A fake CLI: it answers from the rules of replay.json and records what it got. The rule with the
# most words of the command line wins, then the newest.
FAKE_CLI = """#!{python}
import json, os, sys, time
from pathlib import Path
here = Path({here!r})
argv = sys.argv[1:]
rules = [r for r in json.loads((here / "replay.json").read_text()) if all(w in argv for w in r["match"])]
def log(entry):
    with open(here / "calls.jsonl", "a") as f:
        f.write(json.dumps(entry) + "\\n")
if argv[:1] == ["app-server"] and rules:
    if rules[-1]["exit"]:
        sys.exit(rules[-1]["exit"])
    for line in sys.stdin:
        message = json.loads(line)
        log({{"argv": argv, "rpc": message}})
        if "id" in message:
            result = rules[-1]["rpc"].get(message["method"], {{}})
            print(json.dumps({{"id": message["id"], "result": result}}), flush=True)
    sys.exit()
if argv[:2] == ["--run-module", "cProfile"] and (here / "modules").exists():  # Hermes runs a file in its own Python
    log({{"argv": argv, "home": os.environ.get("HERMES_HOME")}})
    sys.path.insert(0, str(here / "modules"))
    import runpy
    sys.argv = argv[4:]
    runpy.run_path(argv[4], run_name="__main__")
    sys.exit()
stdin = "" if sys.stdin.isatty() else sys.stdin.read()
log({{"argv": argv, "cwd": os.getcwd(), "stdin": stdin,
     "env": {{k: v for k, v in os.environ.items() if k.startswith(("BASH_", "CLAUDE_", "ZK_AUTO_"))}}}})
if not rules:
    sys.exit("fake CLI: no rule for " + " ".join(argv))
rule = max(enumerate(rules), key=lambda r: (len(r[1]["match"]), r[0]))[1]
out, err = rule["stdout"], rule["stderr"]
if rule["unique"]:  # each process gets its own session id
    out = out.replace(rule["unique"], rule["unique"] + "-" + str(os.getpid()))
sys.stderr.write(err)
if rule["hold"]:  # the turn goes on, before its last line, until the test makes the file "go"
    lines = out.splitlines(True)
    out = lines.pop()
    sys.stdout.write("".join(lines))
    sys.stdout.flush()
    for _ in range(3000):
        if (here / "go").exists():
            break
        time.sleep(0.01)
sys.stdout.write(out)
sys.exit(rule["exit"])
"""


def complete_records(path):
    """The records of a JSON-lines log that another process appends to. A line with no newline yet is
    still being written: a later read gets it."""
    return [json.loads(line) for line in path.read_bytes().split(b"\n")[:-1]] if path.exists() else []


class CompleteRecordsTests(unittest.TestCase):
    def test_a_line_that_is_still_being_written_waits_for_its_newline(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "fake.log"
            self.assertEqual(complete_records(log), [])
            log.write_text('{"n": 1}\n{"n": "tw')
            self.assertEqual(complete_records(log), [{"n": 1}])
            with log.open("a") as f:
                f.write('o"}')  # whole JSON, but the line has not ended
            self.assertEqual(complete_records(log), [{"n": 1}])
            with log.open("a") as f:
                f.write("\n")
            self.assertEqual(complete_records(log), [{"n": 1}, {"n": "two"}])


class AdapterCase(unittest.TestCase):
    """One profile "acme" whose project ACME is a folder, and a fake CLI first on PATH."""

    NAME = CLI = None

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.user_home, self.bin, self.folder = self.root / "home", self.root / "bin", self.root / "acme-app"
        self.profile_dir = self.user_home / ".config" / "zk-auto" / "acme"
        for folder in (self.bin, self.folder, self.profile_dir):
            folder.mkdir(parents=True)
        self.env = {"HOME": str(self.user_home), "PATH": str(self.bin), "PYTHONDONTWRITEBYTECODE": "1"}
        self.rules = []
        fake = self.bin / self.CLI
        fake.write_text(FAKE_CLI.format(python=sys.executable, here=str(self.root)))
        fake.chmod(0o755)
        self.save_rules()
        self.config()

    # ---- the fake CLI

    def save_rules(self):
        (self.root / "replay.json").write_text(json.dumps(self.rules))

    def replay(self, *match, fixture=None, stdout="", stderr="", exit=0, unique=None, hold=False, rpc=None):
        """Answer command lines that contain ``match``. A ``fixture`` is a recording of this CLI:
        ``NAME.jsonl`` or ``NAME.out`` for stdout, and ``NAME.err`` for stderr."""
        if fixture:
            folder = FIXTURES / self.NAME
            read = lambda *names: "".join((folder / n).read_text() for n in names if (folder / n).exists())
            stdout = read(f"{fixture}.jsonl", f"{fixture}.out", f"{fixture}.json") + stdout
            stderr = read(f"{fixture}.err") + stderr
        self.rules.append({"match": list(match), "stdout": stdout, "stderr": stderr, "exit": exit, "unique": unique,
                           "hold": hold, "rpc": rpc or {}})
        self.save_rules()

    def calls(self, *match):
        calls = complete_records(self.root / "calls.jsonl")
        return [c for c in calls if all(w in c["argv"] for w in match)]

    # ---- the adapter

    def config(self, config=None, **more):
        config = {"projects": {"ACME": str(self.folder)}, **more} if config is None else config
        text = config if isinstance(config, str) else json.dumps(config)
        (self.profile_dir / "harness.json").write_text(text)

    def start_adapter(self, verb, **call):
        process = subprocess.Popen(
            [sys.executable, str(ADAPTERS / self.NAME), verb], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, env=self.env, cwd=self.root, text=True)
        process.stdin.write(json.dumps({"contract": 1, "profile": "acme", **call}))
        process.stdin.close()
        process.stdin = None
        return process

    def adapter(self, verb, **call):
        process = self.start_adapter(verb, **call)
        out, err = process.communicate(timeout=60)
        return subprocess.CompletedProcess(process.args, process.returncode, out, err)

    def answer(self, verb, **call):
        done = self.adapter(verb, **call)
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout.splitlines()[-1])

    def refusal(self, verb="describe", **call):
        """The one line with which the adapter says why it cannot answer."""
        done = self.adapter(verb, **call)
        self.assertEqual((done.returncode, done.stdout), (1, ""), done.stderr)
        self.assertEqual(len(done.stderr.strip().splitlines()), 1, done.stderr)
        return done.stderr.strip()

    def request(self, session=None, key="ACME", **more):
        return {"key": f"{key}-1", "title": f"{key}-1", "session": session, "project": {"key": key, "name": "Acme"},
                "prompt": "Order the tiles", **more}

    def turn(self, session=None, **more):
        """Run one turn. Returns the session records, the outcome and the log."""
        done = self.adapter("run", **self.request(session, **more))
        records = [json.loads(line) for line in done.stdout.splitlines()]
        self.assertTrue(records, done.stderr)
        return records[:-1], records[-1], done.stderr

    def rows(self, **ask):
        ask = ask or {"prefix": "", "key_re": r"[A-Z]+-\d+"}
        return self.answer("sessions", **ask)["sessions"]


class CliAdapterTests:
    """What the four adapters with their own session index share. A subclass names its CLI and its recordings."""

    SID = UUID
    RUN = ()  # words of the command line of a turn
    RESUME = ()  # what a resumed turn has and a new one has not
    BACKGROUND_WAKES = True
    CLAIM_PREFIX = None

    def arrange(self, fixture="ok", **more):
        self.replay(*self.RUN, fixture=fixture, **more)

    def arrange_resume(self):
        self.arrange("resume")

    def arrange_gone(self):
        self.arrange("gone", exit=1)

    def turn_calls(self):
        return self.calls(*self.RUN)

    def started(self):
        """A session that exists, from a first turn."""
        self.arrange()
        records, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        return records[0]["session"]

    def test_describe(self):
        self.assertEqual(self.answer("describe"), {
            "name": self.LABEL, "claim_prefix": self.CLAIM_PREFIX, "parallel_safe": False, "can_archive": True,
            "projects": ["ACME"], "folders": [str(self.folder)], "background_wakes": self.BACKGROUND_WAKES,
            "steers": True})

    def test_parallel_turns_are_the_owners_choice(self):
        self.config(parallel=True)
        self.assertTrue(self.answer("describe")["parallel_safe"])

    def test_a_start_gives_the_prompt_on_stdin_and_names_the_session(self):
        before = time.time()
        self.arrange()
        records, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertEqual(records, [{"session": self.SID}])
        [call] = self.turn_calls()
        self.assertEqual((call["stdin"], call["cwd"]), ("Order the tiles", str(self.folder)))
        self.assertNotIn("Order the tiles", call["argv"])
        for word in self.RESUME:
            self.assertNotIn(word, call["argv"])
        [row] = self.rows()
        self.assertEqual({k: v for k, v in row.items() if k != "started"}, {
            "id": self.SID, "title": "ACME-1", "cwd": str(self.folder), "background": False, "asking": False})
        self.assertTrue(before - 1 <= row["started"] <= time.time())
        self.assertIn(self.SID, log, "the raw stream of the CLI goes to the log")

    def test_sessions_match_exact_titles_or_a_shape(self):
        self.started()
        self.assertEqual(len(self.rows(titles=["ACME-1"])), 1)
        self.assertEqual(self.rows(titles=["ACME-2"]), [])
        self.assertEqual(self.rows(prefix="test/", key_re=r"[A-Z]+-\d+"), [])

    def test_a_resume_goes_on_in_the_folder_of_the_session(self):
        session = self.started()
        other = self.root / "moved"
        other.mkdir()
        self.config({"projects": {"ACME": str(other)}})
        self.arrange_resume()
        records, outcome, log = self.turn(session)
        self.assertEqual((records, outcome), ([{"session": session}], {"outcome": "ended"}), log)
        call = self.turn_calls()[-1]
        self.assertIn(session, call["argv"])
        for word in self.RESUME:
            self.assertIn(word, call["argv"])
        self.assertEqual((call["cwd"], call["stdin"]), (str(self.folder), "Order the tiles"))
        self.assertEqual([r["title"] for r in self.rows()], ["ACME-1"])

    def test_the_extra_arguments_go_on_new_and_resumed_turns(self):
        self.config(args=["--add-dir", "/srv/acme"])
        session = self.started()
        self.arrange_resume()
        self.turn(session)
        for call in self.turn_calls():
            at = call["argv"].index("--add-dir")
            self.assertEqual(call["argv"][at + 1], "/srv/acme")

    def test_the_extra_arguments_come_before_the_model_of_the_issue(self):
        """A CLI takes the last of two flags: the issue's model wins over a default in "args"."""
        self.config(args=["--add-dir", "/srv/acme"])
        self.arrange()
        self.turn(model="acme/big")
        argv = self.turn_calls()[0]["argv"]
        self.assertLess(argv.index("--add-dir"), argv.index("-m" if "-m" in argv else "--model"))

    def test_a_resumed_turn_keeps_the_model_of_the_start(self):
        """zk-auto sends the model with a new session only, and a CLI may resume on its default one."""
        self.config(args=["--add-dir", "/srv/acme"])
        self.arrange()
        records, _, log = self.turn(model="acme/big")
        self.arrange_resume()
        self.turn(records[0]["session"])
        started, resumed = (call["argv"] for call in self.turn_calls())
        flag = "-m" if "-m" in started else "--model"
        self.assertIn(flag, resumed, log)
        self.assertEqual(resumed[resumed.index(flag) + 1], started[started.index(flag) + 1])
        self.assertLess(resumed.index("--add-dir"), resumed.index(flag))

    def test_a_session_that_is_gone_fails_the_turn_and_leaves_the_list(self):
        session = self.started()
        self.arrange_gone()
        records, outcome, log = self.turn(session)
        self.assertEqual((records, outcome["outcome"]), ([], "failed"), log)
        self.assertIn(session, outcome["reason"])
        self.assertIn("no longer exists", outcome["reason"])
        self.assertEqual(self.rows(), [])

    def test_a_project_without_a_folder_fails_without_running_the_cli(self):
        records, outcome, _ = self.turn(key="BLD")
        self.assertEqual((records, outcome["outcome"]), ([], "failed"))
        self.assertIn("BLD", outcome["reason"])
        self.assertIn("harness.json", outcome["reason"])
        self.assertEqual(self.turn_calls(), [])

    def test_where_names_the_folder(self):
        self.assertIn(str(self.folder), self.answer("where", project={"key": "ACME", "name": "Acme"})["text"])
        self.assertIn("BLD", self.answer("where", project={"key": "BLD", "name": "Building"})["text"])

    def test_a_cli_that_dies_without_a_word_fails_the_turn(self):
        self.replay(*self.RUN, stderr="cannot reach the model server\n", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("cannot reach the model server", outcome["reason"])

    def test_the_cli_is_found_where_it_installs_itself_or_where_a_variable_says(self):
        elsewhere = self.root / "opt" / f"my-{self.CLI}"
        elsewhere.parent.mkdir()
        (self.bin / self.CLI).rename(elsewhere)
        self.assertIn(self.VARIABLE, self.refusal())
        self.env[self.VARIABLE] = str(elsewhere)
        self.assertEqual(self.answer("describe")["claim_prefix"], self.CLAIM_PREFIX)
        del self.env[self.VARIABLE]
        usual = self.user_home / ".local" / "bin" / self.CLI
        usual.parent.mkdir(parents=True)
        elsewhere.rename(usual)
        self.assertEqual(self.answer("describe")["claim_prefix"], self.CLAIM_PREFIX)

    def test_a_missing_cli_is_one_clear_line(self):
        (self.bin / self.CLI).unlink()
        line = self.refusal()
        self.assertIn(f"`{self.CLI}`", line)
        self.assertIn(self.VARIABLE, line)

    def test_a_bad_config_is_one_line_that_says_what_to_change(self):
        projects = {"ACME": str(self.folder)}
        for config, words in (
                ("{", "harness.json"),
                ([], '"projects"'),
                ({"projects": {}}, '"projects"'),
                ({"projects": {"ACME": 1}}, "ACME"),
                ({"projects": {"ACME": "acme-app"}}, "full path"),
                ({"projects": {"ACME": str(self.root / "nowhere")}}, "nowhere"),
                ({"projects": projects, "args": "--search"}, '"args"'),
                ({"projects": projects, "parallel": "yes"}, '"parallel"'),
                ({"projects": projects, "arg": []}, '"arg"'),
        ):
            with self.subTest(config=config):
                self.config(config)
                self.assertIn(words, self.refusal())
        (self.profile_dir / "harness.json").unlink()
        line = self.refusal()
        self.assertIn(str(self.profile_dir / "harness.json"), line)
        self.assertIn('{"projects":', line)

    def recording(self, name):
        return (FIXTURES / self.NAME / f"{name}.jsonl").read_text().splitlines(True)

    def spoken(self, tool):
        """What the CLI prints when the Zirkular tool ``tool`` worked. None: it refuses no tool."""

    def test_a_refused_tool_does_not_fail_a_turn_that_spoke_on_the_issue(self):
        if not self.spoken("add_comment"):
            self.skipTest("it refuses no tool")
        refused, stderr = self.recording("refused"), FIXTURES / self.NAME / "refused.err"
        errors = stderr.read_text() if stderr.exists() else ""
        for tool, ends in (("add_comment", "ended"), ("get_issue", "failed")):  # a read leaves the person with nothing
            with self.subTest(tool=tool):
                self.rules = [rule for rule in self.rules if rule["match"] != list(self.RUN)]
                self.replay(*self.RUN, stdout="".join(refused[:1] + self.spoken(tool) + refused[1:]), stderr=errors)
                _, outcome, log = self.turn()
                self.assertEqual(outcome["outcome"], ends, log)
                self.assertIn("refused", log)

    def test_a_usage_limit_that_the_turn_got_over_does_not_run_it_again(self):
        good = self.recording("ok")
        limit = [line for line in self.recording("limit") if any(w in line for w in self.LIMIT_LINES)]
        self.assertTrue(limit)
        self.replay(*self.RUN, stdout="".join(good[:1] + limit + good[1:]))
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)

    def test_two_turns_can_start_together(self):
        self.config(parallel=True)
        self.arrange(unique=self.SID)
        running = [self.start_adapter("run", **{**self.request(), "title": f"ACME-{n}"}) for n in range(1, 9)]
        for process in running:
            out, err = process.communicate(timeout=60)
            self.assertEqual(json.loads(out.splitlines()[-1]), {"outcome": "ended"}, err)
        self.assertEqual(sorted(r["title"] for r in self.rows()), [f"ACME-{n}" for n in range(1, 9)])

    def test_an_unknown_verb_or_contract_is_not_supported(self):
        for verb, more in (("explode", {}), ("describe", {"contract": 2})):
            done = self.adapter(verb, **more)
            self.assertEqual((done.returncode, done.stdout), (2, ""), done.stderr)
            self.assertEqual(len(done.stderr.strip().splitlines()), 1, "it says why in one line")


class HookedSteerTests:
    """`steer` for a CLI that reads a mailbox from inside its turn. A subclass says what its CLI runs at a
    tool call (``TOOL``) and at the end of an answer (``END``), as the command line of the turn declares
    it. ``given`` runs that, and returns what the model gets from it."""

    TOOL, END = "PostToolBatch", "Stop"
    NEXT_TOOL_CONFIRMS = True  # the event of a tool call comes once for each request to the model

    def running(self):
        """A turn that goes on until ``finish``."""
        self.arrange(hold=True)
        process = self.start_adapter("run", **self.request())
        self.addCleanup(self.finish, process)
        self.sid = json.loads(process.stdout.readline())["session"]
        return process

    def finish(self, process):
        """Let the turn end, and return its outcome."""
        (self.root / "go").touch()
        if process.returncode is None:
            self.ended = process.communicate(timeout=60)
        return json.loads(self.ended[0].splitlines()[-1])

    def steer(self, **what):
        return self.answer("steer", session={"id": self.sid, "title": "ACME-1"}, title="ACME-1", **what)

    def send(self, text):
        """``text`` is on its way: returns the receipt."""
        answer = self.steer(prompt=text)
        self.assertEqual((answer["delivered"], "receipt" in answer), (False, True), answer)
        return answer["receipt"]

    def given(self, event, **more):
        call = self.turn_calls()[-1]
        done = subprocess.run(
            self.reader(call["argv"], event), capture_output=True, text=True, timeout=30, env={**self.env, **call["env"]},
            input=json.dumps({"session_id": self.sid, "hook_event_name": event, **more}))
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout)["hookSpecificOutput"]["additionalContext"] if done.stdout else None

    def test_text_sent_into_a_turn_is_delivered_once_the_model_answered_after_it(self):
        process = self.running()
        receipt = self.send("Ana replied")
        self.assertEqual(self.given(self.TOOL), "Ana replied")
        self.assertEqual(self.steer(receipt=receipt), {"delivered": False, "receipt": receipt}, "taken is not read")
        self.assertIsNone(self.given(self.END))
        self.assertEqual(self.finish(process), {"outcome": "ended"})
        self.assertEqual(self.steer(receipt=receipt), {"delivered": True})

    def test_a_turn_that_ends_before_the_model_read_the_text_gives_it_back(self):
        process = self.running()
        taken = self.send("Ana replied")
        self.given(self.TOOL)
        never_taken = self.send("Ben paused the issue")
        self.finish(process)
        for receipt in (taken, never_taken):
            self.assertEqual(self.steer(receipt=receipt), {"delivered": False})

    def test_a_later_tool_call_confirms_only_where_it_proves_a_new_request(self):
        """Codex runs its hook for each call of a batch, so the next one may come before the request."""
        process = self.running()
        receipt = self.send("Ana replied")
        self.given(self.TOOL)
        self.given(self.TOOL)
        self.finish(process)
        self.assertEqual(self.steer(receipt=receipt), {"delivered": self.NEXT_TOOL_CONFIRMS})

    def test_nothing_goes_into_a_session_with_no_turn(self):
        self.sid = self.started()
        self.assertEqual(self.steer(prompt="Ana replied"), {"delivered": False})

    def test_a_text_too_long_for_the_context_waits_for_the_end_of_the_turn(self):
        self.running()
        self.assertEqual(self.steer(prompt="x" * 9000), {"delivered": False})

    def test_what_does_not_fit_at_one_tool_call_goes_in_at_the_next(self):
        self.running()
        self.send("a" * 5000)
        self.send("b" * 5000)
        self.assertEqual([self.given(self.TOOL), self.given(self.TOOL)], ["a" * 5000, "b" * 5000])


class SubagentSteerTests:
    def test_a_subagent_gets_nothing(self):
        self.running()
        self.send("Ana replied")
        self.assertIsNone(self.given(self.TOOL, agent_id="a1"))
        self.assertEqual(self.given(self.TOOL), "Ana replied")


class ClaudeCodeTests(HookedSteerTests, SubagentSteerTests, CliAdapterTests, AdapterCase):
    NAME, CLI, LABEL, CLAIM_PREFIX = "claude-code", "claude", "Claude Code", "claude-code"
    VARIABLE, RUN, RESUME = "ZK_AUTO_CLAUDE_CODE", ("-p",), ("--resume",)
    LIMIT_LINES = ('"rejected"',)

    def reader(self, argv, event):
        """The command of the plugin that the turn loads."""
        plugin = Path(argv[argv.index("--plugin-dir") + 1])
        [group] = json.loads((plugin / "hooks" / "hooks.json").read_text())["hooks"][event]
        return ["/bin/sh", "-c", group["hooks"][0]["command"]]

    def spoken(self, tool):
        call = {"type": "tool_use", "id": "toolu_1", "name": f"mcp__zirkular__{tool}"}
        result = {"type": "tool_result", "tool_use_id": "toolu_1", "content": "{}"}
        return [json.dumps({"type": role, "message": {"role": role, "content": [block]}}) + "\n"
                for role, block in (("assistant", call), ("user", result))]

    def test_a_new_session_has_the_title_and_streams_json(self):
        self.started()
        [call] = self.turn_calls()
        argv = call["argv"]
        self.assertEqual(argv[argv.index("--name") + 1], "ACME-1")
        self.assertEqual(argv[argv.index("--output-format") + 1], "stream-json")

    def test_model_and_effort_are_claudes_flags_and_the_rest_is_said(self):
        self.arrange()
        _, _, log = self.turn(model="haiku", provider="acme", reasoning="high")
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual((argv[argv.index("--model") + 1], argv[argv.index("--effort") + 1]), ("haiku", "high"))
        self.assertNotIn("acme", argv)
        self.assertIn("provider acme", log)
        _, _, log = self.turn(reasoning="ludicrous")
        self.assertNotIn("ludicrous", self.turn_calls()[1]["argv"])
        self.assertIn("ludicrous", log)

    def test_a_refused_zirkular_tool_fails_the_turn_and_says_what_to_change(self):
        self.arrange("refused")
        records, outcome, log = self.turn()
        self.assertEqual((records, outcome["outcome"]), ([{"session": UUID}], "failed"), log)
        self.assertIn("mcp__zirkular__get_workspace", outcome["reason"])
        self.assertIn("--allowedTools=mcp__zirkular", outcome["reason"])

    def test_another_refused_tool_is_only_said(self):
        refused = (FIXTURES / self.NAME / "refused.jsonl").read_text()
        self.replay("-p", stdout=refused.replace("mcp__zirkular__get_workspace", "Write"))
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertIn("zk-auto: Claude Code refused Write", log)

    def test_a_model_it_cannot_use_fails_with_its_words(self):
        self.arrange("badmodel", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("issue with the selected model", outcome["reason"])

    def test_a_usage_limit_waits_until_its_reset(self):
        self.arrange("limit", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual((outcome["outcome"], outcome["resets_at"]), ("usage_limit", 1798258460), log)
        self.assertIn("5-hour limit", outcome["reason"])

    def test_a_usage_limit_without_a_reset_time(self):
        lines = (FIXTURES / self.NAME / "limit.jsonl").read_text().splitlines(True)
        self.replay("-p", stdout="".join(x for x in lines if "rate_limit_event" not in x).split(" · resets")[0]
                    + '"}]}}\n' + lines[-1].replace("resets 5:14am (Etc/UTC)", "").replace("· ", ""), exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertNotIn("resets_at", outcome)

    def test_background_work_may_run_for_two_hours_unless_the_owner_says_otherwise(self):
        self.started()
        self.env["CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS"] = "0"
        self.turn()
        first, second = [c["env"] for c in self.turn_calls()]
        self.assertEqual(first["CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS"], "7200000")
        self.assertEqual(second["CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS"], "0")

    def test_archive_forgets_the_session(self):
        session = self.started()
        self.assertEqual(self.answer("archive", session={"id": session, "title": "ACME-1"}, title="ACME-1"),
                         {"archived": True})
        self.assertEqual(self.rows(), [])


class CodexTests(HookedSteerTests, SubagentSteerTests, CliAdapterTests, AdapterCase):
    NAME, CLI, LABEL, CLAIM_PREFIX = "codex", "codex", "Codex", "codex"
    VARIABLE, RUN, RESUME = "ZK_AUTO_CODEX", ("exec",), ("resume",)
    LIMIT_LINES = ('"type":"error","message":"You',)  # `turn.failed` ends the turn: this one can be a retry

    def spoken(self, tool):
        item = {"type": "mcp_tool_call", "server": "zirkular", "tool": tool, "error": None, "status": "completed"}
        return [json.dumps({"type": "item.completed", "item": item}) + "\n"]

    BACKGROUND_WAKES = False
    TOOL, NEXT_TOOL_CONFIRMS = "PostToolUse", False

    def reader(self, argv, event):
        """The command of the hook that the turn gets with -c."""
        [flag] = [word for word in argv if word.startswith(f"hooks.{event}=")]
        return ["/bin/sh", "-c", json.loads(re.search(r'command=(".*")\}\]', flag).group(1))]

    def test_codex_is_told_to_trust_these_hooks_for_this_run(self):
        """Codex skips a hook nobody trusted, and trusts one by the hash that `hooks/list` gives."""
        self.started()
        [flag] = [word for word in self.turn_calls()[0]["argv"] if word.startswith("hooks.state=")]
        self.assertEqual(flag, 'hooks.state={"/<session-flags>/config.toml:post_tool_use:0:0"={trusted_hash="sha256:aa"},'
                               '"/<session-flags>/config.toml:stop:0:0"={trusted_hash="sha256:bb"}}')

    def setUp(self):
        super().setUp()
        self.replay("app-server", rpc={"hooks/list": json.loads((FIXTURES / "codex" / "hooks.json").read_text())})

    def names(self):
        return [c["rpc"]["params"] for c in self.calls("app-server") if c["rpc"]["method"] == "thread/name/set"]

    def test_a_new_session_gets_the_title_through_the_app_server(self):
        session = self.started()
        self.assertEqual(self.names(), [{"threadId": session, "name": "ACME-1"}])
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual((argv[argv.index("-C") + 1], argv[-1]), (str(self.folder), "-"))
        self.arrange_resume()
        self.turn(session)
        self.assertEqual(len(self.names()), 1, "a resumed session has its name")

    def test_a_title_that_cannot_be_set_does_not_fail_the_turn(self):
        self.replay("app-server", exit=1)
        self.arrange()
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertEqual(len(self.rows()), 1)
        self.assertIn("title", log)

    def test_model_provider_and_effort_are_config_of_codex(self):
        self.arrange()
        self.turn(model="gpt-acme", provider="acme", reasoning="high")
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual(argv[argv.index("-m") + 1], "gpt-acme")
        self.assertIn('model_provider="acme"', argv)
        self.assertIn('model_reasoning_effort="high"', argv)

    def test_a_refused_zirkular_tool_fails_the_turn_and_says_what_to_change(self):
        self.arrange("refused")
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("delete_issue", outcome["reason"])
        self.assertIn('default_tools_approval_mode = "approve"', outcome["reason"])

    def test_a_refused_tool_of_another_server_is_only_said(self):
        refused = (FIXTURES / self.NAME / "refused.jsonl").read_text()
        self.replay("exec", stdout=refused.replace('"zirkular"', '"acme-crm"'))
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertIn("zk-auto: Codex refused acme-crm delete_issue", log)

    def test_a_refused_command_is_only_said(self):
        self.arrange("refused-command")
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertIn("zk-auto: Codex refused the command /usr/bin/bash -lc 'touch acme.txt'", log)

    def test_a_usage_limit_without_a_reset_time(self):
        self.arrange("limit", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertNotIn("resets_at", outcome)
        self.assertIn("usage limit", outcome["reason"])

    def test_a_usage_limit_that_resets_later_today_or_tomorrow(self):
        self.arrange("limit-reset", exit=1)
        _, outcome, log = self.turn()
        at = datetime.fromtimestamp(outcome["resets_at"])
        self.assertEqual((outcome["outcome"], at.hour, at.minute), ("usage_limit", 5, 15), log)
        self.assertTrue(time.time() - 120 < outcome["resets_at"] <= time.time() + 24 * 3600)

    def test_a_usage_limit_that_names_the_day(self):
        text = (FIXTURES / self.NAME / "limit-reset.jsonl").read_text()
        self.replay("exec", stdout=text.replace("5:15 AM", "Jan 1st, 2099 3:33 PM"), exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["resets_at"], datetime(2099, 1, 1, 15, 33).timestamp(), log)

    def test_archive_runs_codex_archive(self):
        session = self.started()
        self.replay("archive", stdout=f"Archived session {session}.\n")
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": True})
        self.assertEqual(self.calls("archive")[0]["argv"], ["archive", session])
        self.assertEqual(self.rows(), [])

    def test_a_session_codex_cannot_archive_any_more_is_forgotten(self):
        session = self.started()
        self.replay("archive", stderr="Error: failed to archive session\n", exit=1)
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": True})
        self.assertEqual(self.rows(), [])

    def test_an_archive_that_could_not_run_is_tried_again(self):
        session = self.started()
        self.replay("archive", stderr="Error: permission denied\n", exit=1)
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": False})
        self.assertEqual(len(self.rows()), 1)


class OpenCodeTests(CliAdapterTests, AdapterCase):
    NAME, CLI, LABEL, CLAIM_PREFIX = "opencode", "opencode", "OpenCode", "opencode"
    VARIABLE, RUN, RESUME, SID = "ZK_AUTO_OPENCODE", ("run",), ("--session",), "ses_acme00000000000000000001"
    LIMIT_LINES = ('"type":"error"',)

    MESSAGE = "msg_acme0000000000000000000002"

    def server(self, status="steer-status", active="steer-active", inbox="steer-inbox", messages="steer-messages-unanswered",
               form='{"data":[]}', permission='{"data":[]}'):
        """The background service of OpenCode, with the session in it."""
        of = f"/api/session/{self.SID}"
        self.rules.clear()
        self.replay("service", "status", fixture=status)
        for path, answer in (("/api/session/active", active), (f"{of}/inbox", inbox), (f"{of}/message?limit=200", messages)):
            self.replay("api", "get", path, **({"stdout": answer} if "{" in answer else {"fixture": answer}))
        self.replay("api", "get", f"{of}/form", stdout=form)
        self.replay("api", "get", f"{of}/permission", stdout=permission)
        self.replay("api", "post", f"{of}/prompt", fixture="steer-prompt")
        self.replay("api", "delete", f"{of}/inbox/{self.MESSAGE}")

    def steer(self, **what):
        return self.answer("steer", session={"id": self.SID, "title": "ACME-1"}, title="ACME-1", **what)

    def test_a_text_goes_to_the_running_session_as_a_steer_that_starts_no_turn(self):
        self.server()
        self.assertEqual(self.steer(prompt="Ana replied"), {"delivered": False, "receipt": self.MESSAGE})
        [post] = self.calls("api", "post")
        self.assertEqual(json.loads(post["argv"][post["argv"].index("--data") + 1]),
                         {"text": "Ana replied", "delivery": "steer", "resume": False})

    def test_delivered_only_once_the_model_answered_after_the_message(self):
        taken = '{"data":[]}'
        self.server(inbox=taken)
        self.assertEqual(self.steer(receipt=self.MESSAGE), {"delivered": False, "receipt": self.MESSAGE})
        self.server(inbox=taken, messages="steer-messages")
        self.assertEqual(self.steer(receipt=self.MESSAGE), {"delivered": True})
        self.assertEqual(self.calls("api", "post"), [], "a receipt is never sent again")

    def test_a_turn_that_ended_before_it_read_the_text_takes_it_out_of_the_inbox(self):
        """Else the next prompt of the session would carry it a second time."""
        self.server(active='{"data":{}}')
        self.assertEqual(self.steer(receipt=self.MESSAGE), {"delivered": False})
        self.assertEqual(len(self.calls("api", "delete")), 1)

    def test_nothing_is_sent_to_a_session_that_cannot_take_it(self):
        self.server(status="steer-status-stopped")  # `api` would start a service
        self.assertEqual(self.steer(prompt="Ana replied"), {"delivered": False})
        self.assertEqual(self.calls("api"), [])
        for name, server in (("no running turn", {"active": '{"data":{}}'}),
                             ("a form waits for a person", {"form": '{"data":[{"id":"frm_1"}]}'}),
                             ("a permission waits for a person", {"permission": '{"data":[{"id":"per_1"}]}'})):
            with self.subTest(name):
                self.server(**server)
                self.assertEqual(self.steer(prompt="Ana replied"), {"delivered": False})
                self.assertEqual(self.calls("api", "post"), [])

    def spoken(self, tool):
        """As in ok.jsonl, where the `execute` tool made the call."""
        [call] = [line for line in self.recording("ok") if "zirkular.get_workspace" in line]
        return [call.replace("zirkular.get_workspace", f"zirkular.{tool}")]


    def setUp(self):
        super().setUp()
        self.replay("api", "get", fixture="session")

    def arrange_resume(self):
        self.arrange("resume")

    def arrange_gone(self):
        self.replay("api", "get", f"/api/session/{self.SID}", fixture="nosession", exit=1)

    def test_a_new_session_has_the_title_and_streams_json(self):
        self.started()
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual((argv[argv.index("--title") + 1], argv[argv.index("--format") + 1]), ("ACME-1", "json"))

    def test_a_resume_asks_first_because_run_would_create_an_unknown_session(self):
        session = self.started()
        self.arrange_gone()
        self.turn(session)
        self.assertEqual(len(self.turn_calls()), 1, "no turn on a session that is not there")

    def test_a_server_that_cannot_say_fails_the_turn_and_keeps_the_session(self):
        session = self.started()
        self.replay("api", "get", f"/api/session/{self.SID}", stderr="connection refused\n", exit=1)
        _, outcome, log = self.turn(session)
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("connection refused", outcome["reason"])
        self.assertEqual(len(self.rows()), 1)

    def test_model_and_variant_are_one_flag(self):
        self.arrange()
        self.turn(model="big", provider="acme", reasoning="high")
        self.turn(model="acme/big")
        first, second = [c["argv"] for c in self.turn_calls()]
        self.assertEqual(first[first.index("--model") + 1], "acme/big#high")
        self.assertEqual(second[second.index("--model") + 1], "acme/big")
        _, _, log = self.turn(model="big", reasoning="high")
        self.assertNotIn("--model", self.turn_calls()[2]["argv"])
        self.assertIn("provider/model", log)

    def test_a_refused_zirkular_tool_fails_the_turn_and_says_what_to_change(self):
        self.arrange("refused")
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("zirkular_get_workspace", outcome["reason"])
        self.assertIn('"action": "zirkular*"', outcome["reason"])

    def test_another_refused_permission_is_only_said(self):
        err = (FIXTURES / self.NAME / "refused.err").read_text().replace("zirkular_get_workspace", "external_directory")
        self.arrange("ok", stderr=err)
        _, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        self.assertIn("zk-auto: OpenCode refused external_directory", log)

    def test_a_model_it_cannot_use_fails_with_its_words(self):
        self.arrange("badmodel", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("Model unavailable", outcome["reason"])

    def test_a_usage_limit_waits_until_its_reset(self):
        before = time.time()
        self.arrange("limit", exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertTrue(before + 3967 - 2 <= outcome["resets_at"] <= time.time() + 3967 + 2)

    def test_a_usage_limit_without_a_reset_time(self):
        text = (FIXTURES / self.NAME / "limit.jsonl").read_text()
        self.replay("run", stdout=text.replace(',"retryAfterMs":3967000', ""), exit=1)
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertNotIn("resets_at", outcome)

    def test_archive_goes_through_the_api(self):
        session = self.started()
        self.replay("api", "patch")
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": True})
        argv = self.calls("api", "patch")[0]["argv"]
        self.assertEqual(argv[:4], ["api", "patch", f"/api/session/{session}", "--data"])
        self.assertEqual(json.loads(argv[4]), {"archived": True})
        self.assertEqual(self.rows(), [])

    def test_an_archive_that_could_not_run_is_tried_again(self):
        session = self.started()
        self.replay("api", "patch", stderr="connection refused\n", exit=1)
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": False})
        self.assertEqual(len(self.rows()), 1)


# Runs the extension of the turn as Pi does at the end of one message of the model, and prints what it sends.
PI_DRIVER = """
const {default: extension} = await import(process.argv[1]);
const event = JSON.parse(await new Promise((done) => {
  let text = ""; process.stdin.on("data", (more) => text += more).on("end", () => done(text));
}));
const handlers = {};
extension({
  on: (name, handler) => handlers[name] = handler,
  sendUserMessage: (text, options) => {
    if (options.deliverAs !== "steer") throw new Error("only a steer goes into the running turn");
    console.log(JSON.stringify({hookSpecificOutput: {additionalContext: text}}));
  },
});
await handlers.turn_end({message: {role: "assistant", stopReason: event.stopReason ?? "stop"},
                         toolResults: event.hook_event_name === "Stop" ? [] : [{}]},
                        {sessionManager: {getSessionId: () => event.session_id}});
"""


def node_program():
    """The node program itself, not a shim that needs the HOME of the user; None without node."""
    found = shutil.which("node")
    return subprocess.run([found, "-p", "process.execPath"], capture_output=True, text=True).stdout.strip() if found else None


class PiTests(HookedSteerTests, CliAdapterTests, AdapterCase):
    NAME, CLI, LABEL, CLAIM_PREFIX = "pi", "pi", "Pi", "pi"
    VARIABLE, RUN, RESUME = "ZK_AUTO_PI", ("-p",), ("--session",)
    LIMIT_LINES = ('"stopReason":"error"',)
    BACKGROUND_WAKES = False
    TOOL = "turn_end"
    node = node_program()

    def reader(self, argv, event):
        """The extension of the turn, run by node. Without node these tests are skipped."""
        if not self.node:
            self.skipTest("node is not installed")
        extension = argv[argv.index("-e") + 1]
        return [self.node, "--input-type=module", "-e", PI_DRIVER, extension]

    def test_a_call_of_the_model_that_failed_confirms_nothing(self):
        self.running()
        receipt = self.send("Ana replied")
        self.given(self.TOOL)
        self.given(self.END, stopReason="error")
        self.assertEqual(self.steer(receipt=receipt), {"delivered": False, "receipt": receipt})

    def test_a_new_session_has_the_title_and_streams_json(self):
        self.started()
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual((argv[argv.index("--name") + 1], argv[argv.index("--mode") + 1]), ("ACME-1", "json"))

    def test_model_provider_and_thinking_are_pis_flags(self):
        self.arrange()
        self.turn(model="big", provider="acme", reasoning="high")
        argv = self.turn_calls()[0]["argv"]
        self.assertEqual([argv[argv.index(f) + 1] for f in ("--model", "--provider", "--thinking")],
                         ["big", "acme", "high"])
        _, _, log = self.turn(reasoning="ludicrous")
        self.assertNotIn("--thinking", self.turn_calls()[1]["argv"])
        self.assertIn("ludicrous", log)

    def test_the_adapter_does_not_trust_the_folder_by_itself(self):
        self.started()
        self.assertNotIn("--approve", self.turn_calls()[0]["argv"])

    def test_a_model_it_cannot_use_exits_0_and_still_fails(self):
        self.arrange("badmodel")
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "failed", log)
        self.assertIn("issue with the selected model", outcome["reason"])

    def test_a_usage_limit_exits_0_and_waits_until_its_reset(self):
        before = time.time()
        self.arrange("limit")
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        wait = (5 * 24 + 10) * 3600
        self.assertTrue(before + wait - 2 <= outcome["resets_at"] <= time.time() + wait + 2)
        self.assertIn("Acme usage limit reached", outcome["reason"])

    def test_a_usage_limit_without_a_reset_time(self):
        text = (FIXTURES / self.NAME / "limit.jsonl").read_text()
        self.replay("-p", stdout=text.replace(", resets in 5d 10h", ""))
        _, outcome, log = self.turn()
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertNotIn("resets_at", outcome)

    def test_archive_forgets_the_session(self):
        session = self.started()
        self.assertEqual(self.answer("archive", session={"id": session}, title="ACME-1"), {"archived": True})
        self.assertEqual(self.rows(), [])


class T3CodeTests(AdapterCase):
    """T3 Code keeps its own threads, so this adapter has no index: it asks `t3`."""

    NAME, CLI = "t3-code", "t3"
    THREAD = f"mcp:{UUID}"

    def setUp(self):
        super().setUp()
        self.release("0.1.18")

    def release(self, version):
        self.replay("thread", "--help", fixture=f"help-{version}")
        self.replay("thread", "start", "--help", fixture=f"starthelp-{version}")
        self.replay("thread", "list", fixture=f"list-{version}")
        self.replay("thread", "show", fixture="show")

    def thread(self, **changes):
        """The recorded thread of `t3 thread show` with ``changes``."""
        data = json.loads((FIXTURES / self.NAME / "show.json").read_text())
        data["thread"].update(changes)
        self.replay("thread", "show", stdout=json.dumps(data))

    def listed(self, version="0.1.18", **changes):
        row = json.loads((FIXTURES / self.NAME / f"list-{version}.json").read_text())[0]
        self.replay("thread", "list", stdout=json.dumps([{**row, **changes}]))

    def test_describe(self):
        self.assertEqual(self.answer("describe"), {
            "name": "T3 Code", "claim_prefix": "t3", "parallel_safe": False, "can_archive": True,
            "projects": ["ACME"], "folders": [str(self.folder)], "background_wakes": True})

    def test_a_release_that_cannot_settle_cannot_archive(self):
        self.release("0.1.9")
        self.assertFalse(self.answer("describe")["can_archive"])

    def test_a_start_names_the_thread_and_links_it(self):
        self.replay("thread", "start", fixture="start")
        records, outcome, log = self.turn()
        self.assertEqual(outcome, {"outcome": "ended"}, log)
        [record] = records
        self.assertEqual(record["session"], self.THREAD)
        self.assertTrue(record["url"].startswith("https://app.t3.codes/threads/"))
        [call] = self.calls("thread", "start", "--wait")
        self.assertEqual(call["argv"][-2:], [str(self.folder), "-"])
        self.assertEqual(call["argv"][call["argv"].index("--title") + 1], "ACME-1")
        self.assertTrue(call["stdin"].startswith("Order the tiles"))
        self.assertNotIn("Order the tiles", call["argv"])

    def test_a_resume_sends_to_the_thread(self):
        self.config(args=["--fresh"])
        self.replay("thread", "send", fixture="start")
        records, outcome, log = self.turn(self.THREAD)
        self.assertEqual((records[0]["session"], outcome), (self.THREAD, {"outcome": "ended"}), log)
        [call] = self.calls("thread", "send")
        self.assertEqual(call["argv"], ["thread", "send", "--wait", "--fresh", self.THREAD, "-"])

    def test_a_thread_that_is_gone_fails_the_turn(self):
        self.replay("thread", "show", self.THREAD, fixture="nothread-show", exit=1)
        records, outcome, log = self.turn(self.THREAD)
        self.assertEqual((records, outcome["outcome"]), ([], "failed"), log)
        self.assertIn("no longer exists", outcome["reason"])
        self.assertEqual(self.calls("thread", "send"), [])

    def test_a_model_goes_with_its_provider_and_the_effort_where_t3_has_options(self):
        self.replay("thread", "start", fixture="start")
        self.config(provider="codex")
        self.turn(model="gpt-acme", reasoning="low")
        self.turn(model="big", provider="claudeAgent", reasoning="high")
        first, second = [c["argv"] for c in self.calls("thread", "start", "--wait")]
        self.assertEqual([first[first.index(f) + 1] for f in ("--provider", "--model", "--option")],
                         ["codex", "gpt-acme", "reasoningEffort=low"])
        self.assertEqual(second[second.index("--option") + 1], "effort=high")
        self.release("0.1.9")
        _, _, log = self.turn(model="gpt-acme", reasoning="low")
        self.assertNotIn("--option", self.calls("thread", "start", "--wait")[2]["argv"])
        self.assertIn("effort low", log)

    def test_a_model_without_a_provider_is_said_and_left(self):
        self.replay("thread", "start", fixture="start")
        _, _, log = self.turn(model="gpt-acme")
        self.assertNotIn("--model", self.calls("thread", "start", "--wait")[0]["argv"])
        self.assertIn("provider", log)

    def test_a_failure_fails_with_the_words_of_t3(self):
        self.thread(status="failed")
        self.replay("thread", "start", fixture="badmodel", exit=1)
        records, outcome, log = self.turn()
        self.assertEqual((records, outcome["outcome"]), ([], "failed"), log)
        self.assertIn("not advertised by provider codex", outcome["reason"])

    def test_a_usage_limit_waits_until_its_reset(self):
        self.replay("thread", "send", fixture="limit", exit=1)
        _, outcome, log = self.turn(self.THREAD)
        at = datetime.fromtimestamp(outcome["resets_at"])
        self.assertEqual((outcome["outcome"], at.hour, at.minute), ("usage_limit", 5, 28), log)

    def test_a_usage_limit_without_a_reset_time(self):
        err = (FIXTURES / self.NAME / "limit.err").read_text()
        self.replay("thread", "send", stderr=err.replace("try again at 5:28 AM", "try again later"), exit=1)
        _, outcome, log = self.turn(self.THREAD)
        self.assertEqual(outcome["outcome"], "usage_limit", log)
        self.assertNotIn("resets_at", outcome)

    def test_a_thread_that_waits_for_an_approval_or_an_answer_asks(self):
        """T3 refuses no tool in a headless turn: it asks in its app."""
        self.thread(status="running", pendingRequestCount=1)
        self.replay("thread", "send", stderr="the thread waits for a person\n", exit=1)
        _, outcome, log = self.turn(self.THREAD)
        self.assertEqual(outcome, {"outcome": "asking"}, log)

    def test_a_lost_connection_to_a_busy_thread_ends_the_turn(self):
        self.thread(status="running")
        self.replay("thread", "send", stderr="connection lost\n", exit=1)
        _, outcome, log = self.turn(self.THREAD)
        self.assertEqual(outcome, {"outcome": "ended"}, log)

    def test_sessions_come_from_t3(self):
        self.listed(status="running", title="ACME-1")
        [row] = self.rows()
        self.assertEqual((row["id"], row["title"], row["cwd"], row["background"], row["asking"]),
                         (self.THREAD, "ACME-1", str(self.folder), True, False))
        self.assertEqual(self.rows(titles=["ACME-2"]), [])
        self.listed(status="completed", waitingForInput=True)
        self.assertEqual([(r["background"], r["asking"]) for r in self.rows()], [(False, True)])
        self.listed(status="completed", pendingBackgroundTasks=[{"awaited": True}])
        self.assertEqual([r["background"] for r in self.rows()], [True])

    def test_a_release_that_does_not_list_questions_is_asked_per_busy_thread(self):
        self.release("0.1.9")
        self.listed("0.1.9", status="running")
        self.thread(status="running", pendingRequestCount=1)
        self.assertEqual([(r["background"], r["asking"]) for r in self.rows()], [(False, True)])

    def test_archive_settles_the_thread_and_leaves_it_out(self):
        self.replay("thread", "settle", stdout="Settled.\n")
        self.assertEqual(self.answer("archive", session={"id": self.THREAD}, title="ACME-1"), {"archived": True})
        self.assertEqual(self.calls("thread", "settle")[0]["argv"], ["thread", "settle", self.THREAD])
        self.listed(settled=True)
        self.assertEqual(self.rows(), [])

    def test_a_thread_that_t3_settled_by_itself_stays(self):
        self.listed(settled=True)
        self.assertEqual(len(self.rows()), 1)

    def test_where_names_the_folder(self):
        self.assertIn(str(self.folder), self.answer("where", project={"key": "ACME", "name": "Acme"})["text"])

    def test_an_unmapped_project_fails_without_a_thread(self):
        _, outcome, _ = self.turn(key="BLD")
        self.assertEqual(outcome["outcome"], "failed")
        self.assertIn("BLD", outcome["reason"])
        self.assertEqual(self.calls("thread", "start", "--wait"), [])

    def test_a_missing_cli_or_a_bad_config_is_one_clear_line(self):
        self.config({"projects": {}})
        self.assertIn('"projects"', self.refusal())
        self.config(provider=1)
        self.assertIn('"provider"', self.refusal())
        self.config()
        (self.bin / "t3").unlink()
        self.assertIn("ZK_AUTO_T3_CODE", self.refusal())

    def test_the_old_config_file_is_not_read(self):
        (self.profile_dir / "harness.json").rename(self.profile_dir / "t3.json")
        line = self.refusal()
        self.assertIn("rename", line)
        self.assertIn("harness.json", line)


# The parts of Hermes that the helper of `steer` imports. gateway.json says how its gateway behaves.
FAKE_HERMES_MODULES = {
    "hermes_constants.py": """
import os
from pathlib import Path


def get_hermes_home():
    return Path(os.environ["HERMES_HOME"])
""",
    "hermes_cli/__init__.py": "",
    "hermes_cli/gateway_runtime.py": """
import json
from pathlib import Path
from types import SimpleNamespace

GATEWAY = Path(__file__).resolve().parents[2] / "gateway.json"


def discover_gateway_endpoint(home):
    state = json.loads(GATEWAY.read_text())["state"]
    return SimpleNamespace(state=state, endpoint="the-endpoint" if state == "ready" else None)
""",
    "hermes_cli/gateway_client.py": """
import contextlib, json, os, sqlite3
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class Client:
    async def rpc(self, method, **params):
        with open(ROOT / "rpc.jsonl", "a") as f:
            f.write(json.dumps({"method": method, **params}) + "\\n")
        gateway = json.loads((ROOT / "gateway.json").read_text())
        if method == "session.resume":
            return {"running": True, "execution_generation": 7, "prompts": [], **gateway.get("session", {})}
        if gateway["status"] == "lost":
            raise ConnectionError("the gateway hung up")
        if "row" in gateway:  # what the turn writes when its model reads the text
            con = sqlite3.connect(Path(os.environ["HERMES_HOME"]) / "state.db")
            with con:
                con.execute("INSERT INTO messages (role, content) VALUES ('user', ?)",
                            (gateway["row"].replace("TEXT", params["text"]),))
            con.close()
        return {"status": gateway["status"]}


@contextlib.asynccontextmanager
async def connect_gateway(endpoint):
    assert endpoint == "the-endpoint"  # never one that it would have to start
    yield Client()
""",
}
MARKED = "[a message from the user]\nTEXT\n[/a message from the user]"  # how a steer is written down


class HermesTests(AdapterCase):
    """Hermes has no list of sessions: the adapter reads the profile's state.db, also for the turns that
    a one-shot client left open in the gateway (`session_admissions`, Hermes' private schema)."""

    NAME, CLI = "hermes", "hermes"
    SID = "20260101_000000_abc123"
    DETACHED = "Input required; detached."

    def setUp(self):
        super().setUp()
        self.hermes_home = self.root / "hermes-home"
        self.hermes_home.mkdir()
        self.replay("profile", "show", stdout=f"Path:    {self.hermes_home}\n")
        self.sql("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT, started_at REAL, cwd TEXT, "
                 "archived INTEGER DEFAULT 0)")
        self.session(self.SID, "acme/ACME-1")

    def sql(self, statement, *values):
        con = sqlite3.connect(self.hermes_home / "state.db")
        with con:
            con.execute(statement, values)
        con.close()

    def session(self, sid, title):
        self.sql("INSERT INTO sessions VALUES (?, ?, 1000, ?, 0)", sid, title, str(self.folder))

    def admission(self, status, sid=SID, **payload):
        self.sql("CREATE TABLE IF NOT EXISTS session_admissions (target_session_id TEXT, status TEXT, "
                 "payload_json TEXT)")
        self.sql("INSERT INTO session_admissions VALUES (?, ?, ?)", sid, status, json.dumps(payload))

    # ---- steer

    def turn_runs(self, gateway_status="redirected", row="TEXT", state="ready", **session):
        """A turn runs in the session, and a fake gateway that serves it. It writes ``row`` to the
        transcript when it takes a text; None means that nothing has read it yet."""
        for name, code in FAKE_HERMES_MODULES.items():
            path = self.root / "modules" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(code)
        gateway = {"status": gateway_status, "state": state, "session": session, **({} if row is None else {"row": row})}
        (self.root / "gateway.json").write_text(json.dumps(gateway))
        self.sql("CREATE TABLE messages (id INTEGER PRIMARY KEY, role TEXT, content TEXT)")
        self.sql("INSERT INTO messages (role, content) VALUES ('user', 'New: the grey ones')")  # an older one
        self.sql("CREATE TABLE session_admissions (seq INTEGER PRIMARY KEY, admission_id TEXT, "
                 "target_session_id TEXT, status TEXT, payload_json TEXT)")
        self.sql("INSERT INTO session_admissions VALUES (1, 'a1', ?, 'started', '{}')", self.SID)

    def steer(self, **what):
        done = self.adapter("steer", session={"id": self.SID, "title": "acme/ACME-1"}, title="acme/ACME-1",
                            **(what or {"prompt": "New: the grey ones\n"}))
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout.splitlines()[-1]), done.stderr

    def rpc(self):
        return complete_records(self.root / "rpc.jsonl")

    def turn_ends(self):
        self.sql("UPDATE session_admissions SET status = 'terminal'")

    def test_it_says_that_it_can_steer(self):
        self.assertIs(self.answer("describe")["steers"], True)

    def test_a_text_that_the_turn_wrote_down_is_delivered(self):
        for n, (status, row) in enumerate((("redirected", "TEXT"), ("redirected", MARKED), ("queued", MARKED))):
            with self.subTest(status=status, row=row):
                if n:
                    self.sql("DROP TABLE messages")
                    self.sql("DROP TABLE session_admissions")
                (self.root / "rpc.jsonl").unlink(missing_ok=True)
                self.turn_runs(status, row)
                answer, log = self.steer()
                self.assertEqual(answer, {"delivered": True}, log)
                self.assertEqual(self.rpc(), [
                    {"method": "session.resume", "session_id": self.SID, "omit_messages": True},
                    {"method": "session.redirect", "session_id": self.SID, "text": "New: the grey ones",
                     "execution_generation": 7}])
        self.assertEqual(self.calls("--run-module")[0]["home"], str(self.hermes_home))

    def test_a_text_that_nothing_read_yet_is_on_its_way_until_the_transcript_has_it(self):
        self.turn_runs(row=None)
        answer, log = self.steer()
        self.assertEqual(answer["delivered"], False, log)
        receipt = answer["receipt"]
        self.assertEqual(self.steer(receipt=receipt)[0], answer)
        self.sql("INSERT INTO messages (role, content) VALUES ('user', ?)", MARKED.replace("TEXT", "New: the grey ones"))
        self.turn_ends()
        self.assertEqual(self.steer(receipt=receipt)[0], {"delivered": True})
        self.assertEqual(len(self.calls("--run-module")), 1)

    def test_a_text_that_the_turn_ended_without_is_not_delivered(self):
        self.turn_runs(row=None)
        answer, _ = self.steer()
        self.turn_ends()
        self.assertEqual(self.steer(receipt=answer["receipt"])[0], {"delivered": False})

    def test_a_send_that_broke_off_is_on_its_way(self):
        self.turn_runs("lost")
        answer, log = self.steer()
        self.assertEqual((answer["delivered"], "receipt" in answer), (False, True), log)

    def test_without_a_running_turn_the_gateway_is_not_asked(self):
        self.turn_runs()
        self.turn_ends()
        self.assertEqual(self.steer()[0], {"delivered": False})
        self.assertEqual(self.calls("--run-module"), [])

    def test_what_takes_no_text_gets_none_and_says_why_in_one_line(self):
        for n, (why, how) in enumerate((
                ("asking", {"prompts": [{"kind": "approval"}]}), ("asking", {"open_requests": [{"id": "r1"}]}),
                ("asking", {"pending_connection": {"id": "c1"}}), ("idle", {"running": False}),
                ("no-gateway", {"state": "stopped"}), ("rejected", {"gateway_status": "rejected", "row": None}))):
            with self.subTest(why=why, how=how):
                if n:
                    self.sql("DROP TABLE messages")
                    self.sql("DROP TABLE session_admissions")
                (self.root / "rpc.jsonl").unlink(missing_ok=True)
                self.turn_runs(**how)
                answer, log = self.steer()
                self.assertEqual(answer, {"delivered": False})
                self.assertEqual([why in line for line in log.splitlines()], [True], log)
                self.assertEqual(sum(c["method"] == "session.redirect" for c in self.rpc()), why == "rejected")

    def test_a_hermes_that_cannot_run_a_file_delivers_nothing(self):
        self.turn_runs()
        for path in sorted((self.root / "modules").rglob("*"), reverse=True):
            path.rmdir() if path.is_dir() else path.unlink()
        (self.root / "modules").rmdir()
        self.replay("--run-module", stderr="hermes: error: unknown argument --run-module\n", exit=2)
        answer, log = self.steer()
        self.assertEqual(answer, {"delivered": False})
        self.assertIn("unknown argument --run-module", log)

    def chat(self, exit, **result):
        self.replay("chat", stdout=json.dumps({"type": "result", **result}) + "\n", exit=exit)
        _, outcome, log = self.turn(self.SID)
        return outcome, log

    def test_sessions_ask_while_a_one_shot_turn_is_open(self):
        for n, (status, finite, asking) in enumerate((
                ("started", True, True), ("queued", True, True), ("terminal", True, False),
                ("unknown", True, False), ("started", False, False), ("queued", None, False))):
            with self.subTest(status=status, finite=finite):
                sid, title = f"s{n}", f"ACME-{n}"
                self.session(sid, title)
                self.admission(status, sid, **({} if finite is None else {"finite": finite}))
                [row] = self.rows(titles=[title])
                self.assertEqual(row["asking"], asking)

    def test_a_database_without_the_ledger_asks_nothing(self):
        self.assertEqual([r["asking"] for r in self.rows(titles=["acme/ACME-1"])], [False])

    def test_a_turn_that_leaves_a_question_open_asks_with_the_words_of_hermes(self):
        self.admission("started", finite=True)
        outcome, log = self.chat(3, error=self.DETACHED)
        self.assertEqual(outcome, {"outcome": "asking", "reason": self.DETACHED}, log)

    def test_exit_3_with_no_open_turn_fails_and_says_how_to_recover(self):
        self.admission("terminal", finite=True)
        said = "Your message was not sent. Run `hermes sessions discard`."
        outcome, log = self.chat(3, error=said)
        self.assertEqual(outcome, {"outcome": "failed", "reason": said}, log)
        outcome, log = self.chat(3)
        self.assertEqual(outcome, {"outcome": "failed", "reason": "exit 3"}, log)

    def test_another_exit_code_fails_as_before_and_a_usage_limit_comes_first(self):
        self.admission("started", finite=True)
        outcome, log = self.chat(1, error="boom")
        self.assertEqual(outcome, {"outcome": "failed", "reason": "exit 1"}, log)
        outcome, log = self.chat(3, error="HTTP 429: rate limit")
        self.assertEqual(outcome["outcome"], "usage_limit", log)


if __name__ == "__main__":
    unittest.main()
