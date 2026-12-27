import assert from "node:assert/strict";
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { after, describe, test } from "node:test";

const CLI = resolve(import.meta.dirname, "cli.ts");
const TEMPORARY = resolve(import.meta.dirname, "../../target/complexity-test");

mkdirSync(TEMPORARY, { recursive: true });
const made: string[] = [];
after(() => made.forEach((path) => rmSync(path, { recursive: true, force: true })));

const fresh = (under: string): string => {
  const path = mkdtempSync(join(under, "complexity-"));
  made.push(path);
  return path;
};

// No setting of this machine, and nothing a git hook puts in the environment, reaches the repositories.
const ENVIRONMENT = {
  ...Object.fromEntries(Object.entries(process.env).filter(([name]) => !name.startsWith("GIT_"))),
  GIT_CONFIG_GLOBAL: "/dev/null",
  GIT_CONFIG_NOSYSTEM: "1",
  GIT_AUTHOR_NAME: "test",
  GIT_AUTHOR_EMAIL: "test@example.invalid",
  GIT_COMMITTER_NAME: "test",
  GIT_COMMITTER_EMAIL: "test@example.invalid",
  // A folder with no repository of its own must not find the one this file is in.
  GIT_CEILING_DIRECTORIES: `${TEMPORARY}:${tmpdir()}`,
};

/** A Rust function whose cognitive complexity is `ifs`. */
const fn = (name: string, ifs: number) => `fn ${name}() {\n${"    if a {}\n".repeat(ifs)}}\n`;

function repository(files: Record<string, string>) {
  const root = fresh(TEMPORARY);
  const git = (...args: string[]) => execFileSync("git", args, { cwd: root, env: ENVIRONMENT, encoding: "utf8" });
  const write = (path: string, text: string) => {
    mkdirSync(dirname(join(root, path)), { recursive: true });
    writeFileSync(join(root, path), text);
  };
  const commit = () => {
    git("add", "-A");
    git("commit", "-q", "--allow-empty", "-m", "work");
  };
  git("init", "-q", "-b", "main");
  Object.entries(files).forEach(([path, text]) => write(path, text));
  commit();
  git("switch", "-q", "-c", "work");
  return { root, git, write, commit, remove: (path: string) => rmSync(join(root, path)) };
}

function run(cwd: string, ...args: string[]) {
  const { status, stdout, stderr } = spawnSync(process.execPath, [CLI, ...args], { cwd, env: ENVIRONMENT, encoding: "utf8" });
  return { status, stdout, stderr };
}

function json(cwd: string, ...args: string[]) {
  const { status, stdout, stderr } = run(cwd, "--json", ...args);
  assert.equal(stderr, "");
  return { status, ...JSON.parse(stdout) };
}

const failures = (cwd: string, ...args: string[]): string[] =>
  json(cwd, ...args)
    .findings.filter((f: { kind: string }) => f.kind !== "was-over")
    .map((f: { path: string; name: string }) => `${f.path} ${f.name}`)
    .sort();

describe("the command", () => {
  test("passes with nothing changed", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) });
    const { status, stdout } = run(repo.root);
    assert.equal(status, 0);
    assert.match(stdout, /^\*\*Complexity passed\*\*.*`main`/);
  });

  test("counts what is committed, what is not, and what git does not know yet", () => {
    const repo = repository({ "src/a.rs": fn("old", 1) });
    repo.write("src/committed.rs", fn("committed", 16));
    repo.commit();
    repo.write("src/a.rs", fn("old", 17));
    repo.write("src/untracked.rs", fn("untracked", 16));
    assert.equal(run(repo.root).status, 1);
    assert.deepEqual(failures(repo.root), ["src/a.rs old", "src/committed.rs committed", "src/untracked.rs untracked"]);
  });

  test("names what is measured and not committed, until it is", () => {
    const repo = repository({ "src/a.rs": fn("old", 1), "src/b.rs": fn("done", 1) });
    repo.write("src/b.rs", fn("done", 2));
    repo.commit();
    repo.write("src/a.rs", fn("old", 2));
    repo.write("src/new file.rs", fn("fresh", 1));
    repo.write("notes.md", "not measured");
    assert.deepEqual(json(repo.root).uncommitted, ["src/a.rs", "src/new file.rs"]);
    assert.match(run(repo.root).stdout, /\*\*Not committed yet\*\*: `src\/a\.rs`, `src\/new file\.rs`\./);
    repo.commit();
    assert.deepEqual(json(repo.root).uncommitted, []);
    assert.doesNotMatch(run(repo.root).stdout, /Not committed/);
  });

  test("says where, how much, the limit and what it was", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) });
    repo.write("src/a.rs", `\n${fn("old", 21)}`);
    const { stdout } = run(repo.root);
    assert.match(stdout, /^\*\*Complexity failed\*\*: 1 failure/);
    assert.match(stdout, /## Failures[\s\S]*\| `src\/a\.rs:2` \| `old` \| cognitive \| 21 \| 15 \| 20 \| got worse \|/);
    assert.match(stdout, /## Net change[\s\S]*\| `src\/a\.rs` \| 20 \| 21 \| \+1 \|/);
  });

  test("passes a touched function that is not worse, and lists it", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) });
    repo.write("src/a.rs", fn("old", 18));
    const { status, stdout } = run(repo.root);
    assert.equal(status, 0);
    assert.match(stdout, /^\*\*Complexity passed\*\*.*1 over a limit before.*1 simpler.*net cognitive -2/);
    assert.match(stdout, /## Over a limit before, not worse[\s\S]*\| `src\/a\.rs:1` \| `old` \| cognitive \| 18 \| 15 \| 20 \|/);
  });

  test("never fails a deleted file, and counts it in the net change", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) });
    repo.remove("src/a.rs");
    const result = json(repo.root);
    assert.deepEqual([result.status, result.findings], [0, []]);
    assert.deepEqual(result.files, [{ path: "src/a.rs", before: 20, after: 0 }]);
  });

  test("follows a renamed file", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) + fn("other", 3) });
    repo.git("mv", "src/a.rs", "src/b.rs");
    repo.write("src/b.rs", fn("old", 20) + fn("other", 4));
    repo.commit();
    assert.deepEqual([json(repo.root).status, json(repo.root).findings], [0, []]);
  });

  test("reads paths with spaces, quotes and other letters", () => {
    const path = `dir with space/ñandú "q" | 'a'.rs`;
    const repo = repository({ [path]: fn("old", 1) });
    repo.write(path, fn("old", 16));
    repo.write("más/nuevo.rs", fn("fresh", 16));
    assert.deepEqual(failures(repo.root), [`${path} old`, "más/nuevo.rs fresh"]);
    assert.match(run(repo.root).stdout, /ñandú "q" \\\| 'a'\.rs:1/);
  });

  test("names a file the grammar cannot read in full", () => {
    const repo = repository({ "src/a.rs": "" });
    repo.write("src/a.rs", `${fn("fine", 1)}fn broken( {\n`);
    const { status, stdout } = run(repo.root);
    assert.equal(status, 0);
    assert.match(stdout, /^\*\*Complexity passed\*\*.*1 file measured with gaps/);
    assert.match(stdout, /## Measured with gaps[\s\S]*`src\/a\.rs:\d+`/);
    assert.equal(json(repo.root).gaps[0].side, "now");
  });

  test("leaves tests, generated files and other kinds of file alone", () => {
    const repo = repository({ "src/lib.rs": "#[cfg(test)]\nmod support;\nmod real;\n" });
    const over = fn("f", 16);
    const script = `function f() {\n${"  if (a) {}\n".repeat(16)}}\n`;
    repo.write("src/support.rs", over);
    repo.write("src/support/deeper.rs", over);
    repo.write("src/support.rs", `mod deeper;\n${over}`);
    repo.write("tests/law.rs", over);
    repo.write("src/inline.rs", `#[cfg(test)]\nmod tests {\n${over}}\n`);
    repo.write("web/a.test.ts", script);
    repo.write("web/__tests__/a.ts", script);
    repo.write("web/a.d.ts", script);
    repo.write("web/vite.config.ts", script);
    repo.write("web/dist/a.js", script);
    repo.write("web/made.js", `// Generated: do not edit.\n${script}`);
    repo.write("web/marks.js", `/* The marks.\n   Generated: do not edit. */\n${script}`);
    repo.write("prototype/a.js", script);
    repo.write("tool.py", script);
    assert.deepEqual(failures(repo.root), []);
    repo.write("src/real.rs", over);
    repo.write("web/debug/a.ts", script);
    assert.deepEqual(failures(repo.root), ["src/real.rs f", "web/debug/a.ts f"]);
  });

  test("measures only the paths it is given, from where it is run", () => {
    const repo = repository({});
    repo.write("a/one.rs", fn("one", 16));
    repo.write("b/two.rs", fn("two", 16));
    assert.deepEqual(failures(repo.root, "a"), ["a/one.rs one"]);
    assert.deepEqual(failures(join(repo.root, "b"), "two.rs"), ["b/two.rs two"]);
    assert.deepEqual(failures(join(repo.root, "b"), "../a/one.rs", "."), ["a/one.rs one", "b/two.rs two"]);
  });

  test("compares with origin/main when there is one, else main, or what --base names", () => {
    const repo = repository({ "src/a.rs": fn("old", 1) });
    repo.write("src/a.rs", fn("old", 16));
    repo.commit();
    assert.equal(run(repo.root).status, 1);
    repo.git("update-ref", "refs/remotes/origin/main", "HEAD");
    assert.equal(json(repo.root).base.ref, "origin/main");
    assert.equal(run(repo.root).status, 0);
    assert.equal(run(repo.root, "--base", "main").status, 1);
  });

  test("compares with where the branch left the base, not with where the base is now", () => {
    const repo = repository({ "src/a.rs": fn("old", 20) });
    repo.git("switch", "-q", "main");
    repo.write("src/a.rs", fn("old", 1));
    repo.commit();
    repo.git("switch", "-q", "work");
    repo.write("src/b.rs", fn("fine", 1));
    assert.deepEqual(json(repo.root).findings, []);
  });
});

describe("a call that cannot run exits 2 and says what to do", () => {
  const cases: [string, string[], RegExp][] = [
    ["an option it does not have", ["--limit", "99"], /Usage: just complexity/],
    ["--base with nothing after it", ["--base"], /Usage: just complexity/],
    ["a ref that does not exist", ["--base", "nope"], /nope.*git fetch|--base/],
    ["a path that does not exist", ["nope.rs"], /nope\.rs/],
  ];
  for (const [name, args, message] of cases) {
    test(name, () => {
      const { status, stderr } = run(repository({}).root, ...args);
      assert.equal(status, 2);
      assert.match(stderr, message);
    });
  }

  test("outside a repository", () => {
    const { status, stderr } = run(fresh(tmpdir()));
    assert.equal(status, 2);
    assert.match(stderr, /not a git repository.*Run it/is);
  });

  test("with no main to compare with", () => {
    const repo = repository({});
    repo.git("branch", "-q", "-D", "main");
    const { status, stderr } = run(repo.root);
    assert.equal(status, 2);
    assert.match(stderr, /--base/);
  });
});
