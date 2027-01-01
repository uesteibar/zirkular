"""The mailbox through which `steer` reaches a running turn, and the hook that reads it.

Claude Code and Codex run this file as a hook of the turn; for Pi, the extension in _steer_pi.mjs
runs it. At a tool call it gives the model what came in, and at a later one it marks that as read.
It is run with `python -I`, so it imports nothing of its neighbours.

A folder per session, a file per message: <id>.new (sent), <id>.taken (given to the CLI),
<id>.read (the model answered after it). The turn holds the lock of the folder while it runs.
"""
import fcntl
import json
import os
import sys
import time
from pathlib import Path

BASE_ENV = "ZK_AUTO_MAILBOX"    # the folder with the mailboxes of the sessions of this turn's harness
PYTHON_ENV = "ZK_AUTO_PYTHON"   # the Python that runs the hook
HOOK_ENV = "ZK_AUTO_HOOK"       # this file
# The event at the end of an answer. Nothing goes in there: it would start another request.
END_EVENT = "Stop"
# This one comes for each call of a batch (Codex), maybe before the model saw the first: it proves nothing.
CALL_EVENT = "PostToolUse"
# Claude Code shows the model only a preview of more than 10,000 characters, and Codex cuts at
# about 2,500 tokens.
LIMIT_BYTES = 8000
NEW, TAKEN, READ = ".new", ".taken", ".read"
PENDING, LOST, DONE = "pending", "lost", "read"


class Box:
    def __init__(self, folder):
        self.folder = Path(folder)
        self.lock = None

    def open(self):
        """A turn starts: what an earlier one did not read is not for this one."""
        self.folder.mkdir(parents=True, exist_ok=True)
        self.lock = open(self.folder / "lock", "w")
        fcntl.flock(self.lock, fcntl.LOCK_EX)
        self._drop_unread()

    def close(self):
        self._drop_unread()
        self.lock.close()

    def running(self):
        """Whether a turn holds this box."""
        try:
            with open(self.folder / "lock") as lock:
                fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        except FileNotFoundError:
            return False
        except BlockingIOError:
            return True
        return False

    def put(self, text):
        """The name of the new message, or None when no turn can take ``text``."""
        if not self.running() or len(text.encode()) > LIMIT_BYTES:
            return None
        name = f"{time.time_ns()}-{os.getpid()}"
        draft = self.folder / f"{name}.tmp"
        draft.write_text(text, encoding="utf-8")
        draft.replace(self._file(name, NEW))
        return name

    def state(self, name):
        """DONE, PENDING or LOST. A file only moves forward, so look for it in that order."""
        if (self._file(name, NEW).exists() or self._file(name, TAKEN).exists()) and self.running():
            return PENDING
        if not self._file(name, READ).exists():
            return LOST
        self._file(name, READ).unlink()
        return DONE

    def take(self):
        """The waiting messages, oldest first, as many as fit in one go. "" when there is none."""
        texts, size = [], 0
        for path in sorted(self.folder.glob(f"*{NEW}")):
            taken = path.with_suffix(TAKEN)
            try:
                size += path.stat().st_size
                if size > LIMIT_BYTES:
                    break
                path.rename(taken)
            except FileNotFoundError:  # another hook of the same moment has it
                continue
            texts.append(taken.read_text(encoding="utf-8"))
        return "\n\n".join(texts)

    def confirm(self):
        """The model answered a request that held what was taken."""
        for path in self.folder.glob(f"*{TAKEN}"):
            try:
                path.rename(path.with_suffix(READ))
            except FileNotFoundError:
                continue

    def _file(self, name, suffix):
        return self.folder / f"{name}{suffix}"

    def _drop_unread(self):
        for suffix in (NEW, TAKEN):
            for path in self.folder.glob(f"*{suffix}"):
                path.unlink(missing_ok=True)


def hook(call):
    """What the model gets at this event of the CLI, as the answer of a hook; None for nothing."""
    base, event = os.environ.get(BASE_ENV), call.get("hook_event_name")
    if not base or call.get("agent_id"):  # a subagent has an agent_id, and the news is for its parent
        return None
    box = Box(Path(base) / call["session_id"])
    if event != CALL_EVENT:
        box.confirm()
    text = box.take() if event != END_EVENT else ""
    return {"hookSpecificOutput": {"hookEventName": event, "additionalContext": text}} if text else None


if __name__ == "__main__":
    answer = hook(json.loads(sys.stdin.buffer.read()))
    if answer:
        print(json.dumps(answer))
