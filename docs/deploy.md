# Deploy

The scripts in `deploy/` run Zirkular as systemd user units on one host, with two environments: `prod` (port 7790) and `pre` (port 7791, volatile data), plus one preview instance per PR (ports 7800 to 7899). They listen on `127.0.0.1`; put your own HTTPS route in front.

## Commands

- `just ship` is the only way to prod: a clean `main` equal to `origin/main`, a green CI `verify` run for its tree, a rehearsal on pre, then prod with a database backup. It needs `gh`, signed in, and runs no tests on the host. See [The CI check](#the-ci-check).
- One ship, rollback, `deploy-pre` or `pre-reset` runs at a time on the host, whatever checkout it starts from (a `flock` on `~/.local/share/zirkular-ship.lock`, or `$ZK_SHIP_LOCK` set in the environment, not in `deploy.env`). A `just ship` that finds the lock held (by a ship, a rollback, a `deploy-pre` or a `pre-reset`) waits, naming the holder's pid, sha and start time, then runs its guards: it refuses if `origin/main` moved, and does nothing if prod already runs `HEAD`. The other three do not wait: they refuse at once, change nothing and name the holder. A killed holder frees the lock, except while a deploy or a pre reset it had started is still running. The previews do not take this lock, and neither does `just build`, `deploy/deploy.sh` or `deploy/pre-reset.sh` run by hand.
- `just deploy-pre` builds the current checkout and deploys it to pre. It holds the lock from before the build until the deploy ends, so a rollback refuses also while it is only building. Pre is the release rehearsal inside `just ship`; use a preview for work in progress.
- `just rollback [prod|pre]` swaps back to the previous binary, restarts and reports the SHA now running. It refuses, and changes nothing, when the previous binary is from before workspaces (schema 28 or older) and the database has two or more of them, deleted ones included: that binary would show everything in them to everyone. Fix forward then: repair it on `main` and ship again. It does not wait for the ship lock: while anything else holds it, it refuses at once and names the holder.
- `just pre-reset` replaces the pre database and its files (`issue-files` and `attachments`) with a copy of prod. It drops sessions, signed-in phones (devices) and pre data, and keeps pre-only members and agent tokens. Every `just ship` runs it.

Every deploy keeps the old binary as `bin/zirkular.prev`, polls `/api/health` for the new build's SHA (about 20 s) and rolls back by itself on failure. `GET /api/version` and `GET /api/health` need no login; the SHA is also at the foot of the sidebar.

## The CI check

`just ship` asks GitHub (`gh run list`) for the CI runs of the commit it ships. CI runs the parts of `just verify` there, with `PROPTEST_CASES=256`: on a push to `main` and on a pull request.

- It ships only when no run failed and at least one succeeded.
- While the commit's own run is not done (or not listed yet), the pull request it came from can prove it, and then nothing is waited for. All of this must hold: the PR was merged into `main` from a branch of this repository, its head has the same git tree as the commit, `main` had nothing that head lacked, and CI passed that head by the rule above. The message names the PR. Any doubt, a red or unfinished PR run included, leaves the commit's own run to decide. A red run of the commit is refused whatever the PR says.
- A run that is queued or in progress is waited for, at most 30 minutes (`ZK_CI_WAIT`, seconds). Right after a push it waits up to a minute for GitHub to list the run (`ZK_CI_APPEAR_WAIT`). The ship holds the lock meanwhile: to roll back, kill the waiting ship first.
- It refuses when a run failed or was cancelled, when `gh` cannot answer, and when the checkout changed during the wait. To retry a flaky run, re-run it on GitHub, then `just ship` again.
- CI skips a commit that changes only `android/`, `desktop/`, `relay/` or `site/`. Such a commit ships on the newest earlier run of `main`, if nothing outside those folders differs since.
- A rehearsal of the scripts with `ZK_SHIP_SKIP_GUARDS=1` skips this check with the other guards. Prod never skips it.

## Local settings

Settings for your host stay outside the repo:

- `~/.config/zirkular/deploy.env`: `ZK_ROUTE_CMD`, an optional command that runs after a prod or pre deploy to publish the port (a reverse proxy or tunnel route), with `$name` and `$port` set. The three preview commands are in [Previews](#previews).
- `~/.config/zirkular/zirkular.env` and `zirkular-pre.env`: environment for each service, for example `ZIRKULAR_PUBLIC_URL=https://zirkular.example.com`.

### Open sign-up

People come in by invite. `ZIRKULAR_OPEN_SIGNUP=1` in the service's environment file lets anyone who reaches the address make an account; any other value, or none, keeps it closed. It is read when the service starts, so restart it after a change. `GET /api/signup` says which one it is (`{"open": true}`), with no account.

- Whoever signs up gets a workspace of their own and sees no other. They get in to one of yours only with an invite.
- Emails are not verified in this version: anyone can sign up with an address that is not theirs, and an account with an address is no proof of who has it.
- Signing up with a taken email answers that it exists, as accepting an invite does. Login never says so.
- The server does not limit how many accounts an address makes. On the open internet, limit `POST /api/signup` in the reverse proxy.

## Data

- Release builds keep data in `~/.local/share/zirkular` (`--home` or `$ZIRKULAR_HOME` wins). Debug builds default to `./.zirkular-dev`, so development never touches prod data.
- Files are not in the database. The files of issues are under `<home>/issue-files/<xx>/<sha256>` (`xx` is the first two hex characters), and the pictures and demos of requests are under `<home>/attachments`; the database only holds their names, sizes and types. A file the database no longer refers to is removed by the server after the 10-minute restore window, on start and then hourly. The size limit per file is `ZIRKULAR_MAX_ATTACHMENT_BYTES` (default 50 MB; set it in the unit's environment file, and mind that a reverse proxy in front must allow the same body size on `/api/issues/*/files` and `/api/attachments`).
- Before a build migrates an existing database, it copies it to `<home>/backups/zirkular-schema<old>-<UTC time>.db` and logs the name. Only its owner can read it, the newest 5 are kept, and no other file in that folder is touched. When the copy cannot be made, the server does not start and nothing is migrated. A new database and an up to date one are not copied. Every command that opens the database does this, `init` in a deploy included.
- To go back to the version that wrote a copy: stop the server, copy it over `<home>/zirkular.db`, remove `zirkular.db-wal` and `zirkular.db-shm`, and start the older binary or image (the newer one would migrate it again). What was written since the copy is lost. The copy holds the database only, so a file removed since then is missing afterwards.
- Prod backups go to `~/.local/share/zirkular-backups` (the last 30). Each backup is `<time>.db` and, beside it, `<time>.issue-files/` and `<time>.attachments/` with the files of each folder, made with hard links (a file is never rewritten, and the sweep only unlinks the original, so the backup stays whole; it falls back to a copy across filesystems). Retention removes a database backup and its two folders together.
- To restore a backup: stop the service, copy `<time>.db` to `<home>/zirkular.db` (remove `zirkular.db-wal` and `-shm`), replace `<home>/issue-files` with a copy of `<time>.issue-files` and `<home>/attachments` with a copy of `<time>.attachments`, start the service. Restoring only the database leaves file rows without bytes (the page shows a broken image), and restoring only the files is harmless but wasteful: the sweep removes what the database does not name.

## Previews

Every PR can have its own running instance: its own copy of prod data, its own port, its own URL. Pre stays as the rehearsal inside `just ship`, so branches stop fighting over it.

- `just preview [<pr-number|branch>]` builds, creates or redeploys the instance and prints its URL, sha, port and data directory.
  - With an argument it builds that PR head (`refs/pull/<n>/head` on `origin`) or that branch's tip (the local branch if there is one, else `origin`) in a clean checkout of its own. Your checkout is not touched.
  - Without one it builds the current checkout as it is, uncommitted changes included, like `just deploy-pre`. The instance is named after the open PR of the current branch, else after the branch.
  - Running it again redeploys the same instance: same port, same URL, data kept. A source that did not change is not rebuilt.
  - `--fresh` recopies the data from prod.
- `just previews` lists every instance: key, branch, sha, port, running or stopped, PR state (`open`, `merged`, `closed`, `none`, or `?` when `gh` fails), size on disk and URL.
- `just preview-rm <key|pr-number>...` stops an instance and removes its route, data, binary and build checkout. Running it twice is fine. It refuses anything that is not a preview (`prod`, `pre`, `test`).
- `just previews-prune [--dry-run]` removes the instances whose PR is merged or closed. It is best effort and never fails; `just ship` runs it at the end, and a failure there only prints a warning. An instance whose PR state is unknown (`?`) is kept.

Keys: `pr-<n>` when the branch has an open PR, else `br-<slug>` (the branch name in lowercase, `[a-z0-9-]`, at most 24 characters). The instance is `zirkular-<key>` and the unit is `zirkular-preview@<key>.service`, from the tracked template `deploy/zirkular-preview@.service` (`MemoryMax=256M`, `TasksMax=64`). Units are enabled, so previews come back after a reboot. A branch that gets its PR later becomes a new instance (`pr-<n>`); remove the old `br-` one.

At most `ZK_PREVIEW_MAX` instances exist (default 8). Creating one more refuses with exit 1 and names the merged or closed ones `just previews-prune` would drop. Redeploying an existing one is always allowed.

### Layout

Everything lives under `~/.local/share/zirkular-previews/`, apart from the unit template in `~/.config/systemd/user/`:

```
.target/            cargo target dir shared by every preview
.lock               one preview, removal or prune at a time (builds included)
<key>/home/         ZIRKULAR_HOME of the instance
<key>/bin/          zirkular and zirkular.prev
<key>/src/          detached git worktree, for builds from an argument
<key>/meta.env      branch, sha, commit, port, url, created, updated
<key>/unit.env      ZIRKULAR_HOME, ZIRKULAR_PORT, ZIRKULAR_PUBLIC_URL for the unit
```

### Data

The first deploy copies prod with `sqlite3 <prod db> ".backup ..."` (a consistent snapshot while prod runs; prod is only read), then deletes `sessions`, `tokens`, `codes` and `devices`. Both files folders are copied too, as real copies and not links, so the preview's own sweep can never delete a prod file (`--fresh` replaces them whole). A prod session, agent token or phone must not work on another origin. Humans keep their password, so you sign in with your normal login. Redeploys keep the data. The new binary migrates the copy on start, which is the point of a preview.

### Port

The lowest port in 7800..7899 that nothing listens on and no other preview owns, kept for the life of the instance. Instances bind `127.0.0.1` only.

### Builds

Sources are per instance; the cargo target dir is shared (`CARGO_TARGET_DIR`), so dependencies compile once. Web dependencies are reinstalled only when `package-lock.json` changes. Builds are serialised with a lock; when it is held you see what is running. The binary is deployed like `deploy/deploy.sh`: the old one is kept as `bin/zirkular.prev`, `/api/health` is polled for the new sha, and a failed check rolls back by itself. A first deploy that fails is removed.

### Settings

In `~/.config/zirkular/deploy.env`, run with `eval`, with `$name` (`zirkular-<key>`) and `$port` in scope. Nothing about your hosts goes in the repo.

```sh
# after a deploy: publish the port
ZK_PREVIEW_ROUTE_CMD='myproxy add "$name" "$port"'
# on removal ($name only)
ZK_PREVIEW_UNROUTE_CMD='myproxy rm "$name"'
# print the public URL of $name; the instance gets it as ZIRKULAR_PUBLIC_URL
ZK_PREVIEW_URL_CMD='echo "https://$name.example.com"'
ZK_PREVIEW_MAX=8
```

Without `ZK_PREVIEW_ROUTE_CMD` the instance still runs, and `just preview` prints `http://127.0.0.1:<port>`. A failing route command makes `just preview` exit 1 once the instance is healthy; the instance stays up on its port. A failing unroute command only warns.

### Test agents

Previews do not get agents. To connect one by hand, use that instance's home:

```sh
ZIRKULAR_HOME=~/.local/share/zirkular-previews/<key>/home zirkular connect-code
# the agent then connects to the preview URL with that code
```

### Cleanup rule

An instance lives until its PR is merged or closed. `just previews-prune` (also run by `just ship`) removes those; `just preview-rm` removes any other by hand. Hand-made routes that were not created by `just preview` are never touched.
