# Zirkular for Android

A native app (Kotlin, Jetpack Compose) for a Zirkular server. Its look follows Linear's Android app
in Zirkular's monochrome: a floating bottom pill, a round search button, sheets, chips and pickers.
There is no Material and no dynamic colour. Light and dark follow the system.

## Build and run

The app needs JDK 21 and the Android SDK (`ANDROID_HOME`). `just verify` does not need them.

| Command | What it does |
| --- | --- |
| `just android-build` | Debug APK (`app/build/outputs/apk/debug/`), app id `com.uesteibar.zirkular.debug` |
| `just android-test` | Unit tests and lint |
| `just android-emulator [avd]` | A headless emulator on port 5580, waited for until it has booted |
| `just android-shot <name>` | A screenshot of that emulator into `android/captures/<name>.png` |

Without the signing variables, `./gradlew assembleRelease` builds an unsigned release.

## Connecting

The app opens on Connect when it has no session, after Sign out, and after any 401.

- **Scan:** on the web, the profile's *Connect a phone* shows a QR code holding
  `zirkular://pair?server=<urlencoded base>&code=<code>`. The camera reads it (CameraX and ZXing, without
  Play services). Opening the same link on the phone starts the same flow.
- **Email:** the server address, email and password.
- **Create an account:** offered on the email form when the server says new accounts are open (`GET /api/signup`).
  It asks for a name too, then signs in.

Either way the app gets a device token (`POST /api/devices/pair` or `/api/devices/login`) and sends it
as `Authorization: Bearer zkd_…`. The server address and token are sealed with an AES-GCM key kept in
the Android Keystore and stored in DataStore. Backups are off. Sign out forgets the session on the
phone, then revokes the token (`DELETE /api/devices/current`).

A pairing link opened while signed in asks first: *Connect to <server> as a new device? This signs this
phone out of <current server>.* For another member of the same server it asks *Connect as <member>? This
signs <current member> out of this phone.* If its code is for the member the phone already is, it says
*This phone is already connected* and changes nothing. The server tells whom a code is for only by
redeeming it, so a link to the same server is redeemed first, and the token it gave is revoked if it
goes unused.

Cleartext HTTP is allowed for any host, because Zirkular servers usually run on a private network over
plain HTTP.

## Workspaces

One workspace is open at a time. `SessionRepository` holds which one, with the member's workspaces and the order
they were last used in, and keeps it across restarts. Every API call names it (`?workspace=<slug>`), except the
calls about the account itself (`Credentials.account`): the server answers 404 to a slug the member is not in.

- **Switching** (`ui/workspaces/WorkspaceMenu`): the navigation bar's menu lists the workspaces, then the settings of
  the open one and *Create a workspace*. No page gives up space to say which one is open. A switch keeps the tab and
  opens that workspace's cached replica.
- **Links:** `zirkular://w/<slug>` opens a workspace, and `zirkular://w/<slug>/issue/<KEY>` or
  `…/request/<id>` something in it, as `…/project/<id>` and `…/project/<id>/view/<id>` do. A link without `w/<slug>` is for the open workspace.
- **The other workspaces' numbers** come from `GET /api/me/workspaces` (`WaitingStore`), asked again when the stream
  says one may have changed. A request just answered on this phone is left out at once: the server counts it until
  the time for Undo is over.
- **Indicator:** a dot on the menu button says that another workspace has something new. How much is in the menu, on
  that workspace's row. The same dot stands for the steps of *Get started*; the button's name says which, or both.
- **Settings:** owners rename a workspace, change its address, change roles, remove members and delete it. The
  server's refusals are shown as it words them. The project menu has *Transfer to workspace…* for an owner of two or more.
- **Undoing a delete:** the server can restore a workspace for ten minutes. The one that opens next has the Undo, and so
  has the app when it starts again in that time; the page for someone in no workspace has *Restore <name>*. The
  session holds which one it was (`StoredSession.restorable`), so signing out forgets it.
- **App icon:** a long press lists up to three workspaces, the open one first and then by last use, and *New issue*:
  launchers show four rows (`shortcuts/`).

## Get started

Two versions, and `isSetUp` (`ui/setup/SetUpRules.kt`) says who sees which.

**The first steps** (`ui/setup/`), for a person who sets up a new workspace: a page of its own, from "Who sets up your
workspace?" to "You are set up".

- **The rules** are the web's (`web/src/shell/setup/rules.ts`), tested with the same cases (`android/parity/set-up.json`).
  Everything comes from the board, so the phone and the web show the same step.
- **Kept on the phone** (`KeptSteps`), per server, workspace and person: the way they chose, a valid code with the time it
  was shared, and that the steps are over. Signing out forgets the code.
- **The line** (`LineCode`) renews itself when its code runs out before an agent joined, also after the background.
- **Moves** (`SetUpMoves`): the project opens after the first answer, and the end of the steps opens over it. Never
  while the person reads something, and never on a first look.
- **The menu** has one row for them until the four steps are done. The dot is there only when it is the person's turn.
- **Notifications** (`ui/push/PushCardTurn.kt`): the card waits until they shared or copied the line, or left the page.

**The three steps**, for everybody else: the web's card (`web/src/shell/getStarted.ts`) with the same rules
(`ui/shell/GetStartedRules.kt`, tested with the web's cases), as a group at the top of the pill's menu. While it shows,
the menu button has a dot. *Hide these steps* and the finished state are kept on the phone, per server, member and
workspace. The connect sheet offers the next step once the agent is in, and every list that sets an assignee ends with
*Connect an agent…*.

## Pulse

What happened in the open workspace, in sentences. The server writes every word (`GET /api/pulse`); the phone only
lays them out.

- **The page** (`ui/pulse/`): `Sentence` puts pictures and tappable words in one flowing text. The headline's period,
  members and projects open a list; members and projects take several.
- **The rules** (`pulse/PulseRules.kt`) are the web's (`web/src/views/pulse/`): what a tap picks, what is asked for,
  how a time is said.
- **The data** (`PulseStore`): the last answer and the picks are kept per server, member and workspace, so the page
  opens at once and offline. An answer to an older question never replaces a newer one. The page asks again when the
  workspace changes, at most every 5 seconds. Signing out, or in as another member, removes the answers.
- **An older server** has no Pulse and answers 404: the page says *Pulse needs a newer server.*

## Push

A push says an agent needs you. FCM carries it, sealed for this phone (RFC 8291, `aes128gcm`), so Google sees
nothing readable and opening it needs no network. The server sends through its relay; the phone registers there
and then tells the server the relay endpoint and its public key (`PUT /api/devices/current/push`).

- **Build values.** The public repository holds no Firebase file. Gradle fills `BuildConfig` from
  `~/.config/zirkular/google-services.json` (or the file named by `ZIRKULAR_GOOGLE_SERVICES_JSON`), and each
  `ZIRKULAR_FIREBASE_PROJECT_ID`, `_APPLICATION_ID`, `_API_KEY`, `_SENDER_ID` variable wins over the file.
  `ZIRKULAR_PUSH_RELAY_URL` (an environment variable or a Gradle property) is the relay. A build without all five
  has push off, and the Notifications section says "Push is not available in this build". There is no
  google-services Gradle plugin: `PushHub.initFirebase()` starts Firebase from those values.
- **Keys.** The P-256 key pair and the 16-byte auth secret are made on the phone. The private key is sealed with
  an Android Keystore AES key (`zirkular.push`). Sign-out and a 401 delete them.
- **Registration** runs on turning push on, on `onNewToken`, on app start when the endpoint is missing, and after
  a new pairing.
- **Showing.** One notification per issue (tag = its workspace and key), under one summary. `clear` cancels it. One
  from a workspace that is not open says which. A tap opens `zirkular://w/<slug>/issue/<KEY>` or
  `zirkular://w/<slug>/request/<id>`, and switches to that workspace.
- **Debug builds** have a receiver for trying all this without FCM: `PUSH_TOKEN` sets the token the phone
  registers, `PUSH_DELIVER` takes the sealed `data.p` of a push:
  `adb shell am broadcast -a com.uesteibar.zirkular.debug.PUSH_DELIVER -n com.uesteibar.zirkular.debug/com.uesteibar.zirkular.push.DebugPushReceiver --es p <base64url>`.

## Updates and what is new

- **What is new** (`releases/News.kt`): the APK carries [`changelog.json`](changelog.json). After an update, a card over
  the pill names the first change until it is opened or dismissed, and *What's new* in the menu always opens the list.
  The rules are the web's (`web/src/shell/news.ts`), held to the same cases in `parity/whats-new.json`. What was seen is
  kept per phone, and a sign-in marks all of it as seen.
- **A newer version** (`releases/AppUpdates.kt`): a release build reads `android.json`
  ([docs/deploy.md](../docs/deploy.md#the-android-app)) from GitHub when it comes to the front, at most once in 24 hours.
  A failure counts, and is silent. The request says the app's version and nothing else. *Check for updates* on the
  profile turns it off. A dot on the menu button and a row *Update to X* lead to the sheet.
- **Getting it:** the APK must be an `https` address of this repository's GitHub releases. It is downloaded to
  `cache/updates`, the one folder the file provider shares, and its size and `sha256` are checked before Android's
  installer opens. The system always asks before it installs. Allowing installs in the system settings can end the app,
  so the download is found again after it.
- **Debug builds** never ask GitHub. To try an update, serve an `android.json` and an APK signed alike (build it with
  `-PzkVersion=0.15.0`) from one folder, name it, and start the app again:
  `adb shell am broadcast -a com.uesteibar.zirkular.debug.UPDATES -n com.uesteibar.zirkular.debug/com.uesteibar.zirkular.releases.DebugUpdateReceiver --es address http://localhost:8000/android.json --es running 0.14.0`.

## Theme and components

`ui/theme` holds the tokens and `ui/components` the shared pieces. Screens use these and do not draw
their own. Debug builds have a **Components** page in the menu that shows every component and its
states, in light and dark.

- **Tokens** (`Zk.colors`, `Zk.type`, `ZkDimens`): the web's monochrome palette, and Geist and Geist Mono.
  Sizes were measured against Linear Android:
  - type: rows and menus 16 sp, labels 15 sp, secondary text 13 sp, a picker's title 17 sp, page titles 24 sp
  - dimensions: list rows 50 dp, picker rows 52 dp, the pill 56 dp tall
  - `Modifier.zkFloating` is the soft shadow of everything that floats.
- **Navigation:**
  - `ZkNavBar` places `ZkBottomPill` and `ZkSearchButton`.
  - The pill's menu morphs out of it. It is built from `ZkMenuHeader` and `ZkMenuRow`. As in Linear,
    the rows have no dividers, only one between groups, and the row of the place you are on sits on a grey stadium.
- **Page:**
  - `ZkTopBar` with `ZkIconCluster`, and `ZkPageTitle`
  - `ZkSegmentedTabs`
  - `ZkSectionHeader` and `ZkRow`
  - `ZkEmptyState`, `ZkOfflineState`, `ZkOfflineBanner` and `ZkWriteDisabledNote`
- **Choosing:**
  - `ZkChip` and `ZkChipTray`
  - `ZkPopoverMenu`, anchored to the control that opens it
  - `ZkPickerCard`, a searchable list with a check. `ZkPickerCheckRow` is its row for choosing several
  - `ZkListSheet`, a bottom card with a title and a long list
  - `DueDatePickerCard` (`ui/pickers`), a calendar with `TimeRuler` for an optional time
  - `ZkSheet`, a bottom sheet with a header and a send button
  - `ZkConfirmSheet`, a small card at the bottom that asks one thing
- **Basics:** `ZkText`, `ZkButton`, `ZkIconButton`, `ZkTextField`, `ZkSearchField`, `ZkSpinner`,
  `ZkDivider`, `ZkAvatar`, `ZkMark` and the status glyphs.

### Icons

`ui/icons/ZkIcons.kt` is generated from the web's icon set (Lucide, ISC licence), so both clients draw
the same icons under the same names. After the web set changes, run this from `android/`:

```sh
python3 tools/gen_icons.py
```

Icons that only the phone needs go in `EXTRA` in the script.

The launcher icon's foreground (`res/mipmap-*/ic_launcher_foreground.png`) and the web and desktop app
icons are made from the Figma render by `python3 tools/icon/gen.py`, run from the repository root. The flat
mark is `res/drawable/ic_mark.xml`: `ZkMark`, the splash and the themed launcher icon all draw it.
The radial gradient in `res/drawable/ic_launcher_background.xml` and in `gen.py` must change together, and
`gen.py` needs Python 3.10+ and an opaque render.

The generated shapes keep the web's 1.75 stroke, but the phone draws line icons heavier, as Linear
does: a 2.4 stroke on the 24 box, so 2.0 dp in menu rows and 2.2 dp in the pill and search button.
It is `LINE_STROKE` in `ui/icons/IconBuilder.kt`.

## The replica

`app/src/main/java/.../replica/` is the phone's copy of the server's data: the web's replica
(`web/src/replica/`) in Kotlin. The web is the source of truth for what an event does; `Reducer.kt`
follows `reducer.ts` case by case. Two things differ on purpose: the phone keeps each issue's comments
(`Replica.comments`, to show an issue offline), and `issue.text_settled` is a kind it knows.

### Local store, sync and writes

- **Local store (`ReplicaCache.kt`):** one atomic JSON file per workspace (in `no_backup/replica/`)
  holding the confirmed `Replica` wrapped with its server, member, workspace and `SCHEMA_VERSION`. Any
  mismatch or decode failure drops the file and reloads from `/api/snapshot`. Saves are debounced
  (400 ms) on `Dispatchers.IO` and flushed immediately when the app goes to the background.
- **Sync engine (`SyncStream.kt`, `ReplicaStore.kt`):** starts from cache when present (instant UI,
  even offline), otherwise loads `GET /api/snapshot`, then follows `GET /api/sync?after=<seq>` over
  OkHttp (hand-parsed SSE, batched up to 500 events, exponential backoff 1 s → 15 s reset on open).
  The one stream carries every workspace of the member: `EventRouting.kt` gives the replica the events of
  the open one, and says when a snapshot or the list of workspaces has to be read again.
  A 401 goes through `SessionRepository.onUnauthorized` straight to Connect and wipes the cache.
  An unknown event kind, malformed frame, or reducer failure drops the cache and immediately takes a
  fresh snapshot. Activity lifecycle callbacks in `ZirkularApp` pause the stream in the background
  and resume with `?after=` on return (no foreground service). `catchUp()` wakes a backed-off
  foreground stream or performs a one-shot background catch-up and immediate cache flush for future
  push wakes (ZIR-90).
- **Writes (`api/WriteModels.kt`, `api/ZirkularApi.kt`, `ReplicaWrites.kt`):** REST client for
  issues, comments, links, claims, pause/resume, requests, files, epics, saved views, labels, and projects
  (clearable PATCH fields use `SetTo` so `SetTo(null)` sends an explicit JSON `null`). Writes stage
  optimistic overlays on `ReplicaStore.state.view` until the log passes `confirmedSeq` (or 8 s
  timeout), roll back with the server's message on refusal, and are refused immediately when offline.
- **Offline state (`ZkOfflineBanner`, `ZkWriteDisabledNote`, `ZkReplicaOfflineState`):** driven by
  `ConnectionState`; `Shell` shows the monochrome offline banner at the top whenever offline.
- **Sync debug screen (`src/debug/.../debug/SyncDebugScreen.kt`):** debug builds only, next to
  Components in the pill menu (with a release stub). Shows connection state, `seq`, start source and
  timing, snapshot count, save timing, in-flight overlays, last error, counts per entity, "Drop
  cache", "Simulate offline", "Catch up", and write probes.

`parity/` holds the proof that both reducers agree:

- `seed.py record --bin target/debug/zirkular --out android/parity` starts a server with an empty home
  in a temporary folder on a free port, plays a story with every event kind (invented people only),
  and writes `recorded-log.json` and `recorded-snapshot.json`: what one member's phone gets from
  `/api/sync?after=0` and `/api/snapshot`. It takes about two minutes: a recurring issue's first copy
  comes at the next whole minute, and the server closes a run of text saves after a minute. `seed.py serve --port <port> --events 2000` leaves such a server up, to try the app on.
- `expected.json` is what the web's reducer makes of them: the state after the whole log, the state
  loaded from the snapshot, and a digest of the state after each event. The web's
  `src/replica/parity.test.ts` wrote it and is held to it; the phone's `ParityTest` compares its own
  result to the same file. After a new recording, or a deliberate change to the web's reducer, write
  it again: `cd web && ZK_PARITY_WRITE=1 npx vitest run src/replica/parity.test.ts`.

## Releases

Pushing a tag `android-vX.Y.Z` makes the Android workflow build a signed release and attach it to a
GitHub Release as `zirkular-X.Y.Z.apk`, ready for Obtainium. The newest version is also what the app offers as an update.

First add the version's entry to [`changelog.json`](changelog.json) here
([shape](../docs/deploy.md#builds-and-releases)), and have it in the tagged commit: a tag without one
is refused, and the entry is the notes of the GitHub release.

- `versionName` is `X.Y.Z`.
- `versionCode` is `X*1_000_000 + Y*1_000 + Z`, so it grows with every release while Y and Z stay
  under 1000.

The workflow reads four secrets:
- `ANDROID_KEYSTORE_B64`: the keystore, base64-encoded
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Gradle reads the same values from the environment as `ANDROID_KEYSTORE_PATH`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`.

## Licences

The Geist fonts are under the SIL Open Font License (`app/src/main/assets/licenses/geist-OFL.txt`).
The icons come from Lucide (ISC).
