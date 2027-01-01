"""What the adapters in this folder share: their config, their index of sessions, the CLI they run
and the adapter contract of zk-auto (tools/zk-auto/README.md, "Harness adapters").

An adapter is a CLI (claude, codex, opencode, pi) with no list of sessions zk-auto can read, so the
adapter keeps its own: what it started, in which folder, and under which title.
"""
import datetime
import fcntl
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

import _mailbox

CONTRACT = 1
CONFIG = "harness.json"
SERVER = "zirkular"  # the name the README gives the MCP server: a refusal of its tools fails the turn
SPEAKING_TOOLS = ("add_comment", "ask_human", "move_issue", "update_issue")  # what a person sees on the issue
ENDED, ASKING, LIMIT, FAILED = "ended", "asking", "usage_limit", "failed"
USUAL_FOLDERS = ("~/.local/bin", "~/.local/share/mise/shims", "~/.npm-global/bin", "~/.bun/bin")
DRAIN_SECONDS = 10  # a background process of the harness can keep its pipes open after it
ANSI = re.compile(r"\x1b\[[0-9;]*m")


class AdapterError(Exception):
    """The adapter cannot do what was asked: the text says why, in one line."""


def say(text):
    print(f"zk-auto: {text}", file=sys.stderr, flush=True)


# ---- config

def profile_dir(profile):
    return Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "zk-auto" / profile


def example(profile):
    return f'{profile_dir(profile) / CONFIG} must be like {{"projects": {{"ACME": "/full/path/of/the/repository"}}}}'


def load_config(profile, extra=(), old=None):
    """The checked ``harness.json`` of a profile. ``extra`` are the keys of this harness, strings
    each; ``old`` is the name this file had before."""
    path = profile_dir(profile) / CONFIG
    try:
        config = json.loads(path.read_text())
    except FileNotFoundError:
        if old and (path.parent / old).exists():
            raise AdapterError(f"{path.parent / old} is not read any more: rename it to {CONFIG}")
        raise AdapterError(f"no config: {example(profile)}")
    except (OSError, ValueError) as error:
        raise AdapterError(f"cannot read {path}: {error}")
    projects = config.get("projects") if isinstance(config, dict) else None
    if not isinstance(projects, dict) or not projects:
        raise AdapterError(f'{path} has no "projects": {example(profile)}')
    unknown = set(config) - {"projects", "args", "parallel", *extra}
    if unknown:
        raise AdapterError(f'{path}: unknown key "{sorted(unknown)[0]}". The keys are '
                           + ", ".join(("projects", "args", "parallel", *extra)))
    folders = {}
    for key, folder in projects.items():
        full = os.path.expanduser(folder) if isinstance(folder, str) else ""
        if not os.path.isabs(full):
            raise AdapterError(f"{path}: give project {key} the full path of its folder, not {json.dumps(folder)}")
        if not os.path.isdir(full):
            raise AdapterError(f"{path}: the folder of project {key} does not exist: {full}")
        folders[key] = full
    args = config.get("args", [])
    if not isinstance(args, list) or not all(isinstance(a, str) for a in args):
        raise AdapterError(f'{path}: "args" must be a list of strings, like ["--add-dir", "/a/folder"]')
    parallel = config.get("parallel", False)
    if not isinstance(parallel, bool):
        raise AdapterError(f'{path}: "parallel" must be true or false')
    for key in extra:
        if not isinstance(config.get(key, ""), str):
            raise AdapterError(f'{path}: "{key}" must be a string')
    return {**config, "projects": folders, "args": args, "parallel": parallel, "path": str(path)}


# ---- the CLI

def find_cli(name, variable, folders=()):
    """The path of the harness CLI: what ``$variable`` says, else PATH, else the usual folders.
    zk-auto runs as a service, whose PATH has less than the owner's shell."""
    override = os.environ.get(variable)
    if override:
        if not os.access(os.path.expanduser(override), os.X_OK):
            raise AdapterError(f"${variable} is {override}, which is not a program")
        return os.path.expanduser(override)
    usual = os.pathsep.join(os.path.expanduser(f) for f in (*folders, *USUAL_FOLDERS))
    found = shutil.which(name) or shutil.which(name, path=usual)
    if not found:
        raise AdapterError(f"cannot find the `{name}` program: install it, or set ${variable} to its full path")
    return found


def child_env(cli, extra=None):
    """The environment of the harness. Its folder goes first on PATH: an npm CLI needs the node next to it."""
    env = {**(extra or {}), **os.environ}
    env["PATH"] = os.pathsep.join([os.path.dirname(cli), env.get("PATH", os.defpath)])
    return env


def capture(cli, args, cwd=None, timeout=50):
    """Run a short command of the CLI. Returns its exit code, stdout and stderr without colours."""
    try:
        done = subprocess.run([cli, *args], cwd=cwd, env=child_env(cli), stdin=subprocess.DEVNULL,
                              capture_output=True, text=True, errors="replace", timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise AdapterError(f"`{os.path.basename(cli)} {args[0]}` did not work: {error}")
    return done.returncode, done.stdout, ANSI.sub("", done.stderr)


def stream(cli, args, prompt, cwd, on_stdout, on_stderr, env=None):
    """Run one turn: ``prompt`` on stdin, each line of the output to its callback, and all of it to
    the log. Returns the exit code."""
    try:
        process = subprocess.Popen([cli, *args], cwd=cwd, env=child_env(cli, env), stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    except OSError as error:
        raise AdapterError(f"cannot run {cli}: {error}")
    log, lock = sys.stderr.buffer, threading.Lock()

    def feed():
        try:
            process.stdin.write(prompt.encode())
            process.stdin.close()
        except OSError:
            pass  # it ended before it read the prompt; its output says why

    def read(pipe, on_line):
        for raw in pipe:
            with lock:
                log.write(raw)
                log.flush()
                try:
                    on_line(ANSI.sub("", raw.decode(errors="replace")).rstrip("\r\n"))
                except Exception as error:  # the pipe must be read to its end, or the CLI blocks
                    say(f"could not read a line of {os.path.basename(cli)}: {error}")

    threading.Thread(target=feed, daemon=True).start()
    readers = [threading.Thread(target=read, args=(pipe, on_line), daemon=True)
               for pipe, on_line in ((process.stdout, on_stdout), (process.stderr, on_stderr))]
    for reader in readers:
        reader.start()
    code = process.wait()
    deadline = time.monotonic() + DRAIN_SECONDS
    for reader in readers:
        reader.join(max(0, deadline - time.monotonic()))
    return code


# ---- the index of sessions

class Index:
    """The sessions this adapter started, in the profile folder: {id: {title, started, cwd, model_args}}."""

    def __init__(self, profile, harness):
        self.path = profile_dir(profile) / f"sessions-{harness}.json"

    def read(self):
        try:
            return json.loads(self.path.read_text())
        except FileNotFoundError:
            return {}
        except (OSError, ValueError) as error:
            raise AdapterError(f"cannot read {self.path}: {error}. Move it away to start with an empty list")

    def change(self, edit):
        """Read, edit and write under a lock: two turns can start together."""
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with open(self.path.with_suffix(".lock"), "a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            rows = self.read()
            edit(rows)
            temporary = self.path.with_suffix(".tmp")
            temporary.write_text(json.dumps(rows, indent=1) + "\n")
            os.replace(temporary, self.path)

    def add(self, sid, title, cwd, model_args=()):
        row = {"title": title, "started": time.time(), "cwd": cwd, "model_args": list(model_args)}
        self.change(lambda rows: rows.setdefault(sid, row))

    def drop(self, sid):
        self.change(lambda rows: rows.pop(sid, None))


def wanted(title, call):
    """Whether the sessions request asks for this title: one of ``titles``, or ``prefix`` then ``key_re``."""
    if "titles" in call:
        return title in call["titles"]
    return re.fullmatch(re.escape(call["prefix"]) + "(?:" + call["key_re"] + ")", title) is not None


# ---- usage limits

MONTHS = {m: i for i, m in enumerate("jan feb mar apr may jun jul aug sep oct nov dec".split(), 1)}
CLOCK = r"(?P<hour>\d{1,2})(?::(?P<minute>\d\d))?\s*(?P<half>[ap]m)"
RESET_AT = re.compile(r"(?:try again at|resets)\s+(?:(?P<month>[a-z]{3})[a-z]*\.? (?P<day>\d{1,2})[a-z]{0,2},?"
                      r" (?:(?P<year>\d{4}),? )?)?(?:at )?" + CLOCK, re.I)
RESET_IN = re.compile(r"(?:resets|try again) in((?:\s*\d+\s*(?:d|h|m|s)[a-z]*)+)", re.I)
UNITS = {"d": 86400, "h": 3600, "m": 60, "s": 1}
LIMIT_WORDS = re.compile(r"usage limit|hit your [\w-]+ limit|^429\b", re.I)


def is_limit(text):
    return LIMIT_WORDS.search(text) is not None


def reset_time(text, now=None):
    """When the limit in a harness message ends, in epoch seconds; None when it does not say. A
    clock time is local, as the CLIs print it, and without a day it is the next one."""
    now = now or time.time()
    wait = RESET_IN.search(text)
    if wait:
        return int(now + sum(int(n) * UNITS[u.lower()]
                             for n, u in re.findall(r"(\d+)\s*([dhms])", wait.group(1), re.I)))
    at = RESET_AT.search(text)
    if not at:
        return None
    today = datetime.datetime.fromtimestamp(now)
    hour = int(at["hour"]) % 12 + (12 if at["half"].lower() == "pm" else 0)
    try:
        moment = today.replace(hour=hour, minute=int(at["minute"] or 0), second=0, microsecond=0)
        if at["month"]:
            moment = moment.replace(month=MONTHS[at["month"].lower()], day=int(at["day"]),
                                    year=int(at["year"] or today.year))
            if not at["year"] and moment < today - datetime.timedelta(days=1):
                moment = moment.replace(year=today.year + 1)
        elif moment < today - datetime.timedelta(minutes=2):  # the limit of this minute is not tomorrow's
            moment += datetime.timedelta(days=1)
    except (KeyError, ValueError):
        return None
    return int(moment.timestamp())


# ---- one turn

class Turn:
    """What one turn of a CLI has said so far. A harness gives ``args`` and reads its own lines."""

    def __init__(self, adapter, request):
        self.adapter, self.request = adapter, request
        self.sid, self.resumed = None, bool(request.get("session"))
        self.cli = self.cwd = None
        self.model_args = []
        self.done, self.gone, self.error, self.usage, self.denied = False, None, None, None, None
        self.last_stderr = ""
        self.refusals = set()
        self.spoke = False

    def started(self, sid):
        """The harness said which session this is: remember it and tell zk-auto at once."""
        if self.sid or not sid:
            return
        self.sid = sid
        if not self.resumed:
            self.adapter.index.add(sid, self.request["title"], self.cwd, self.model_args)
        self.adapter.session_started(sid)  # before zk-auto knows the id, so that `steer` finds it ready
        print(json.dumps({"session": sid}), flush=True)

    def refused(self, tool, zirkular):
        """The harness refused a tool. Only a Zirkular one can fail the turn (see ``outcome``)."""
        if tool in self.refusals:
            return
        self.refusals.add(tool)
        say(f"{self.adapter.label} refused {tool}")
        if zirkular:
            self.denied = self.denied or tool

    def used(self, tool):
        """A Zirkular tool worked; ``tool`` is its bare name."""
        self.spoke = self.spoke or tool in SPEAKING_TOOLS

    def finished(self):
        """The harness ended the turn well: what went wrong before, it got over (a retry, paid overage)."""
        self.done, self.error, self.usage = True, None, None

    def limit(self, reason, resets_at=None):
        previous = (self.usage or {}).get("resets_at")
        self.usage = {"outcome": LIMIT, "reason": reason}
        if resets_at or previous or reset_time(reason):
            self.usage["resets_at"] = int(resets_at or previous or reset_time(reason))

    def failed_with(self, message):
        """The harness ended the turn with an error of its own."""
        if is_limit(message):
            self.limit(message)
        else:
            self.error = message

    def outcome(self, code):
        if self.usage:
            return self.usage
        # A session that could still speak on the issue lost one tool, maybe on purpose: that is no failure.
        if self.denied and not self.spoke:
            reason = f"{self.adapter.label} refused {self.denied}. {self.adapter.permission_help}"
        elif self.error:
            reason = self.error
        elif not self.done:
            reason = f"{self.adapter.label} exited {code} without a result: {self.last_stderr or 'no output'}"
        else:
            return {"outcome": ENDED}
        return {"outcome": FAILED, "reason": reason}


# ---- the adapter

class Adapter:
    """One harness CLI behind the contract. A subclass sets these and reads the output of its CLI."""

    name = label = claim_prefix = cli_name = variable = permission_help = None
    folders = ()
    can_archive, background_wakes = True, True
    steers = False  # a subclass that has `steer` says True
    turn_class = Turn

    def __init__(self, profile):
        self.profile = profile
        self.index = Index(profile, self.name)

    # What a harness writes.

    def args(self, turn, model_args, config_args):
        """The command line of one turn, without the program. The prompt goes on stdin."""
        raise NotImplementedError

    def model_args(self, request):
        """The flags for the model, provider and reasoning of an issue; says what it cannot use."""
        raise NotImplementedError

    def read(self, turn, record):
        """One JSON record of stdout."""
        raise NotImplementedError

    def read_stderr(self, turn, line):
        pass

    def before_resume(self, turn, sid):
        """A check before a resumed turn: raises, or sets ``turn.gone``."""

    def session_started(self, sid):
        """The CLI said which session the turn runs in."""

    def after_turn(self, turn):
        pass

    def env(self):
        return {}

    def archive_session(self, cli, sid):
        """Archive in the harness. Returns whether the session can leave the list."""
        return True

    # The verbs.

    def config(self):
        return load_config(self.profile)

    def cli(self):
        return find_cli(self.cli_name, self.variable, self.folders)

    def describe(self, _call):
        config = self.config()
        self.cli()
        return {"name": self.label, "claim_prefix": self.claim_prefix, "parallel_safe": config["parallel"],
                "can_archive": self.can_archive, "projects": sorted(config["projects"]),
                "folders": sorted(set(config["projects"].values())),
                "background_wakes": self.background_wakes, **({"steers": True} if self.steers else {})}

    def sessions(self, call):
        return {"sessions": [{"id": sid, **{k: row[k] for k in ("title", "started", "cwd")},
                              "background": False, "asking": False}
                             for sid, row in self.index.read().items() if wanted(row["title"], call)]}

    def archive(self, call):
        sid = call["session"]["id"]
        if not self.archive_session(self.cli(), sid):
            return {"archived": False}
        self.index.drop(sid)
        return {"archived": True}

    def where(self, call):
        config = self.config()
        key = call["project"]["key"]
        folder = config["projects"].get(key)
        return {"text": f"{self.label} in {folder}" if folder
                else f"nowhere: project {key} is not in {config['path']}"}

    def run(self, request):
        try:
            outcome = self.turn(request)
        except AdapterError as error:
            outcome = {"outcome": FAILED, "reason": str(error)}
        print(json.dumps(outcome), flush=True)

    def turn(self, request):
        config, cli = self.config(), self.cli()
        turn = self.turn_class(self, request)
        sid = request.get("session")
        key = request["project"]["key"]
        row = self.index.read().get(sid, {}) if sid else {}
        turn.cwd = row.get("cwd") or config["projects"].get(key)
        if not turn.cwd:
            raise AdapterError(f"project {key} has no folder: add it to \"projects\" in {config['path']}")
        if not os.path.isdir(turn.cwd):
            raise AdapterError(f"the folder of this session does not exist: {turn.cwd}")
        turn.cli = cli
        # zk-auto sends the model with a new session only, and a CLI may resume on its default one.
        turn.model_args = row.get("model_args", []) if sid else self.model_args(request)
        if sid:
            self.before_resume(turn, sid)
        if not turn.gone:
            code = stream(cli, self.args(turn, turn.model_args, config["args"]), request["prompt"],
                          turn.cwd, lambda line: self.line(turn, line), lambda line: self.stderr_line(turn, line),
                          self.env())
        if turn.gone:
            self.index.drop(sid)
            return {"outcome": FAILED, "reason": f"{self.label} session {sid} no longer exists: {turn.gone}"}
        self.after_turn(turn)
        return turn.outcome(code)

    def line(self, turn, line):
        try:
            record = json.loads(line)
        except ValueError:
            return
        if isinstance(record, dict):
            self.read(turn, record)

    def stderr_line(self, turn, line):
        if line.strip():
            turn.last_stderr = line.strip()
        self.read_stderr(turn, line)


class HookedAdapter(Adapter):
    """A CLI that takes a hook, or an extension, with the command line of its turn. The hook reads a
    mailbox that `steer` writes (see _mailbox.py). A subclass puts it in ``args``."""

    steers = True
    box = None  # the mailbox of the turn that runs here

    def mailboxes(self):
        return profile_dir(self.profile) / "steer" / self.name

    def mailbox(self, sid):
        return _mailbox.Box(self.mailboxes() / sid)

    def turn(self, request):
        # Set here, not in env(): what this process inherits (a turn that runs zk-auto) must lose.
        os.environ.update({_mailbox.BASE_ENV: str(self.mailboxes()),
                           _mailbox.PYTHON_ENV: sys.executable, _mailbox.HOOK_ENV: _mailbox.__file__})
        try:
            return super().turn(request)
        finally:
            if self.box:
                self.box.close()

    def session_started(self, sid):
        self.box = self.mailbox(sid)
        self.box.open()

    def steer(self, call):
        box = self.mailbox(call["session"]["id"])
        name = call.get("receipt") or box.put(call["prompt"])
        state = box.state(name) if name else _mailbox.LOST
        if state == _mailbox.PENDING:
            return {"delivered": False, "receipt": name}
        return {"delivered": state == _mailbox.DONE}


def main(build):
    """Answer the verb of the command line with the adapter that ``build(profile)`` returns."""
    verbs = ("describe", "sessions", "run", "archive", "where", *(["steer"] if getattr(build, "steers", False) else []))
    verb = sys.argv[1] if len(sys.argv) > 1 else ""
    if verb not in verbs:
        say(f"this adapter has no verb {verb!r}; it has {', '.join(verbs)}")
        sys.exit(2)
    call = json.load(sys.stdin)
    if call.get("contract") != CONTRACT:
        say(f"contract {call.get('contract')} is unknown; this adapter speaks {CONTRACT}")
        sys.exit(2)
    try:
        answer = getattr(build(call["profile"]), verb)(call)
    except AdapterError as error:
        sys.exit(str(error))
    if answer is not None:
        print(json.dumps(answer))
