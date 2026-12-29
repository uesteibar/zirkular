# Deploy

The scripts in `deploy/` run Zirkular as systemd user units on one host, with two environments: `prod` (port 7790) and `pre` (port 7791, volatile data), plus one preview instance per PR (ports 7800 to 7899). They listen on `127.0.0.1`; put your own HTTPS route in front.

## Commands

- `just ship` is the only way to prod: a clean `main` equal to `origin/main`, a green CI `verify` run for it, the binary that run published, a rehearsal on pre, then prod with a database backup. It needs `gh` (signed in) and `jq`, and runs no tests and no build on the host. See [The CI check](#the-ci-check), and [Without GitHub](#without-github) for the way out when GitHub is down.
- One ship, rollback, `deploy-pre` or `pre-reset` runs at a time on the host, whatever checkout it starts from (a `flock` on `~/.local/share/zirkular-ship.lock`, or `$ZK_SHIP_LOCK` set in the environment, not in `deploy.env`). A `just ship` that finds the lock held (by a ship, a rollback, a `deploy-pre` or a `pre-reset`) waits, naming the holder's pid, sha and start time, then runs its guards: it refuses if `origin/main` moved, and does nothing if prod already runs the build of `HEAD`. The other three do not wait: they refuse at once, change nothing and name the holder. A killed holder frees the lock, except while a deploy or a pre reset it had started is still running. The previews do not take this lock, and neither does `just build`, `deploy/deploy.sh` or `deploy/pre-reset.sh` run by hand.
- `just deploy-pre` builds the current checkout and deploys it to pre. It holds the lock from before the build until the deploy ends, so a rollback refuses also while it is only building. Pre is the release rehearsal inside `just ship`; use a preview for work in progress.
- `just rollback [prod|pre]` swaps back to the previous binary, restarts and reports the SHA now running. It refuses, and changes nothing, when the previous binary is from before workspaces (schema 28 or older) and the database has two or more of them, deleted ones included: that binary would show everything in them to everyone. Fix forward then: repair it on `main` and ship again. It does not wait for the ship lock: while anything else holds it, it refuses at once and names the holder.
- `just pre-reset` replaces the pre database and its files (`issue-files` and `attachments`) with a copy of prod. It drops sessions, signed-in phones (devices) and pre data, and keeps pre-only members and agent tokens. Every `just ship` runs it.

Every deploy keeps the old binary as `bin/zirkular.prev`, polls `/api/health` for the new build's SHA (about 20 s) and rolls back by itself on failure. `GET /api/version` and `GET /api/health` need no login; the SHA is also at the foot of the sidebar.

## The CI check

`just ship` compiles nothing: it deploys the binary CI published for the commit, the same bytes as everybody else's. So it first asks GitHub (`gh run list`) for the run `main`'s push made for that commit. CI runs the parts of `just verify` there, with `PROPTEST_CASES=256`, and then publishes the build ([Builds and releases](#builds-and-releases)).

- It ships only when no run failed and at least one succeeded. A pull request's run does not count, green or red: only the run of `main` publishes.
- A run that is queued or in progress is waited for, at most 30 minutes (`ZK_CI_WAIT`, seconds). Right after a push it waits up to a minute for GitHub to list the run (`ZK_CI_APPEAR_WAIT`). The ship holds the lock meanwhile: to roll back, kill the waiting ship first.
- It refuses when a run failed or was cancelled, when `gh` cannot answer, and when the checkout changed during the wait. A commit whose publish failed counts as red. Re-run the failed jobs (`gh run rerun <run id> --failed`, the refusal gives the id), then `just ship` again.
- CI skips a commit that changes only `android/`, `desktop/`, `relay/` or `site/`. Such a commit ships the build of the newest earlier commit that has a run, if nothing outside those folders differs since. When prod already runs that build, there is nothing to ship.

### The download

From the `server-builds` release it takes `<commit>.json` and the `linux-x86_64` binary that file names, into a folder of its own that is removed when the ship ends. It refuses, before pre or prod is touched, when the `sha256` of the download or the `unpacked_sha256` of the binary is not the one in the file, or when `zirkular version` does not print the commit's sha. Pre and prod get that one file. `server-builds` keeps the newest 20 builds of `main`: an older commit cannot be shipped.

A rehearsal of the scripts (`ZK_SHIP_TARGET=test ZK_SHIP_SKIP_GUARDS=1 deploy/ship.sh`) asks GitHub nothing: it builds the checkout and deploys that. Prod never skips the guards.

### Without GitHub

There is no local fallback: when GitHub does not answer, `just ship` refuses. If prod cannot wait, deploy a build of your own by hand, on a clean `main` at the commit you want:

```sh
just build
just pre-reset
deploy/deploy.sh pre     # check pre before going on
deploy/deploy.sh prod    # backup, health check and rollback as in a ship
```

This skips the guards and the CI check, and `deploy/deploy.sh` does not take the ship lock. It deploys `target/release/zirkular`, whatever built it last.

## Builds and releases

CI publishes the server as a static Linux binary (x86-64 and arm64) and as a Docker image of both, `ghcr.io/uesteibar/zirkular`. The image holds the same binary as the download. `deploy/publish.sh` does the publishing.

| Channel | Published | Image tags | Channel file |
| --- | --- | --- | --- |
| `main` | every commit on `main` that CI passed | `main`, `main-<sha>` | `main.json` |
| `release` | every tag `server-v1.2.3` | `1.2.3`, `1.2`, `latest` | `release.json` |

A channel file is at `https://github.com/uesteibar/zirkular/releases/download/server-builds/<channel>.json`:

```json
{ "channel": "main", "version": "main-0a83b0e9", "build": 812, "sha": "0a83b0e9", "commit": "<40 hex>",
  "built_at": "2026-01-01T12:00:00Z", "image": "ghcr.io/uesteibar/zirkular@sha256:...",
  "binaries": {
    "linux-x86_64": { "url": "...", "sha256": "...", "size": 123, "unpacked_sha256": "..." },
    "linux-aarch64": { "url": "...", "sha256": "...", "size": 123, "unpacked_sha256": "..." } } }
```

- `url` is the gzipped binary; `sha256` and `size` are of that file, `unpacked_sha256` of the binary inside. A release also has `notes`, the address of its GitHub Release, and `releases`, the newest entries of `changelog.json` up to it (at most ten, and 32 kB; a server refuses a channel file over 64 kB). `build` is the number of commits, so a higher one is newer; `GET /api/version` of a running server answers the same `version`, `channel`, `sha` and `build`.
- `server-builds` is one prerelease that stays. It holds both channel files, `android.json` (the newest Android app, below) and, for the newest 20 builds of `main`, `zirkular-main-<build>-<commit>-linux-<x86_64|aarch64>.gz` and `<commit>.json`, the channel file of exactly that commit.
- A channel never goes back: a run that finishes after a newer one publishes its commit and leaves `main.json` and the image tag `main` where they are. So does an older version tagged later, with `release.json` and `latest`.
- A channel file is replaced by removing and uploading it, so for a moment it can answer 404: a reader tries again.

Write the release's entry first. `changelog.json` at the root is what the server's releases bring, newest first; the apps have `android/changelog.json` and `desktop/changelog.json`. Only the changes worth telling get a line, and `"fixes": true` stands for the rest:

```json
{ "releases": [
  { "version": "0.3.0", "date": "2026-12-28", "fixes": true,
    "changes": [{ "title": "Repeats in words", "text": "Write “every Friday” and the issue repeats." }] } ] }
```

The server has its list built in (`GET /api/changelog`, MCP `get_changelog`), and the entry of a release is the notes of its GitHub Release. `tools/changelog.sh check <file>` says what is wrong with a file; `tools/changelog.sh notes <file> <version>` shows the notes.

To release, tag a commit of `main` that CI passed, and push the tag: `git tag server-v1.2.3 <commit> && git push origin server-v1.2.3`. The workflow (`server-release.yml`) refuses a tag of another shape, a version with no entry in `changelog.json`, a commit that is not on `main` and one without a green CI run (a commit that only changes what CI skips is judged by the one before it). It makes the GitHub Release `server-v1.2.3` with both binaries and `SHA256SUMS`. No release of the server is "Latest": that belongs to the Mac app, whose updater reads `releases/latest`.

### The Android app

A tag `android-v1.2.3` makes the GitHub Release with the signed APK ([android/README.md](../android/README.md#releases)), and `deploy/publish.sh android` then replaces `server-builds/android.json`, which the app reads to offer the update:

```json
{ "version": "0.15.0", "url": "https://github.com/uesteibar/zirkular/releases/download/android-v0.15.0/zirkular-0.15.0.apk",
  "sha256": "...", "size": 123, "releases": [ /* its entry and the ones before it, at most ten */ ] }
```

An older version tagged later leaves it as it is. Nothing of the server's builds is touched, and pruning them leaves it there.

### A server from the binary

This is for a server installed from a published build. The scripts of `deploy/` above are another thing: they build and ship from a checkout.

```sh
curl -fsSL https://raw.githubusercontent.com/uesteibar/zirkular/main/install.sh | sh
~/.local/bin/zirkular init
~/.local/bin/zirkular user create --email you@acme.test --name "Your Name"
```

[`install.sh`](../install.sh) takes `--channel main` and `--dir <folder>` (after `sh -s --`), checks the download's `sha256`, and installs the binary only. To run it as a user service, copy this to `~/.config/systemd/user/zirkular.service`:

```ini
[Unit]
Description=Zirkular
After=network-online.target

[Service]
# Local settings such as ZIRKULAR_PUBLIC_URL, one NAME=value per line.
EnvironmentFile=-%h/.config/zirkular/zirkular.env
ExecStart=%h/.local/bin/zirkular serve --port 7780
Restart=always
RestartSec=2

[Install]
WantedBy=default.target
```

```sh
systemctl --user daemon-reload && systemctl --user enable --now zirkular
loginctl enable-linger    # keep it running after you sign out
```

### Updating

```
$ zirkular update
✓ Updated 0.2.0 → 0.3.0
  release channel · healthy on port 7780
```

Nothing updates itself. `zirkular update` is run by hand, by the user who owns the binary:

- It takes the channel its binary came from. `--channel main` or `--channel release` switches; a build from source has none, so it needs one of the two. A switch to a channel whose newest build is older is refused: that binary may not know the database's schema.
- `zirkular update --check` only says whether there is a newer build (`--json` for scripts).
- It downloads over HTTPS from GitHub, checks both checksums and runs the new binary once before it replaces the old one, which stays beside it as `zirkular.prev`.
- It restarts every systemd unit, user or system, whose main process is a `zirkular serve` of this binary, and waits for `/api/health` to answer with the new build. A server with no unit is left running: restart it by hand.
- A system unit needs `sudo zirkular update`, with the binary's full path when `sudo` does not find it.
- In the container image it changes nothing: use `docker compose pull && docker compose up -d`.

**The line in the web app.** A server from the `release` channel says when a newer release is out: "Update to 0.3.0" above the account row (on a phone, in the More menu), with the command to run. `GET /api/update` also carries `releases`, what each release after the running one brings, when `release.json` lists them.

- What it asks: one plain GET of `release.json` from GitHub, shortly after the start and then once a day, with `Zirkular/<its version>` as the user agent. Nothing else is sent, and a failed check is only logged at debug level.
- Who sees it: the owners of the server's first (oldest) workspace. "Hide this version" hides it on that device until the next release.
- `ZIRKULAR_UPDATE_CHECK=0` in the environment of `serve` turns it off: the server then never makes the call.
- A server from main or built from source never asks.

**Rollback.** The old binary goes back and the units restart again, with exit 1, when a unit stops or restarts itself, when its server answers but is not healthy after 30 s, or when it is still not listening after 10 minutes. The long limit is for a big database, which is copied and migrated before the server listens. An update that is interrupted (Ctrl-C, a lost SSH session) while it waits does not roll back.

**After a failed update** the old version runs, and the message names the unit's log. A later `zirkular update` tries the newest build again. The new build may have migrated the database first: the old one ignores the newer schema and runs. To undo that migration too, stop the server and put back the copy made before it ([Data](#data)). After an interrupted update, `mv zirkular.prev zirkular` beside the binary and restart the unit.

### Docker

[`compose.yaml`](../compose.yaml) is the example to copy. The data is in the volume at `/data`, the server runs as user 65532, and the port is published on `127.0.0.1` only: put your own HTTPS route in front and set `ZIRKULAR_PUBLIC_URL` to its address. The image starts with `serve --init`, so an empty volume gets a new database; without `--init`, `serve` refuses a missing one. Make the first account with `docker compose exec zirkular zirkular user create --email you@acme.test --name "Your Name"` and type the password. The image sets `ZIRKULAR_CONTAINER=1`.

A local build has no git history, so say which commit it is: `docker build -t zirkular --build-arg ZIRKULAR_BUILD_SHA="$(git rev-parse HEAD)" .`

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
- In the Docker setup the home is `/data` in the volume (`zirkular_data` with the example), and the image has no shell. After `docker compose down`: `docker run --rm --user 65532:65532 -v zirkular_data:/data alpine sh -c 'cd /data && cp backups/<copy> zirkular.db && rm -f zirkular.db-wal zirkular.db-shm'`, then set the older image in `compose.yaml` and `docker compose up -d`.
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
