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
    the rows have no dividers, and the row of the place you are on sits on a grey stadium.
- **Page:**
  - `ZkTopBar` with `ZkIconCluster`, and `ZkPageTitle`
  - `ZkSegmentedTabs`
  - `ZkSectionHeader` and `ZkRow`
  - `ZkEmptyState` and `ZkOfflineState`
- **Choosing:**
  - `ZkChip` and `ZkChipTray`
  - `ZkPopoverMenu`, anchored to the control that opens it
  - `ZkPickerCard`, a searchable list with a check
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

The generated shapes keep the web's 1.75 stroke, but the phone draws line icons heavier, as Linear
does: a 2.4 stroke on the 24 box, so 2.0 dp in menu rows and 2.2 dp in the pill and search button.
It is `LINE_STROKE` in `ui/icons/IconBuilder.kt`.

## The replica

`app/src/main/java/.../replica/` is the phone's copy of the server's data: the web's replica
(`web/src/replica/`) in Kotlin. The web is the source of truth for what an event does; `Reducer.kt`
follows `reducer.ts` case by case. Two things differ on purpose: the phone keeps each issue's comments
(`Replica.comments`, to show an issue offline), and `issue.text_settled` is a kind it knows.

`parity/` holds the proof that both reducers agree:

- `seed.py record --bin target/debug/zirkular --out android/parity` starts a server with an empty home
  in a temporary folder on a free port, plays a story with every event kind (invented people only),
  and writes `recorded-log.json` and `recorded-snapshot.json`: what one member's phone gets from
  `/api/sync?after=0` and `/api/snapshot`. It takes about 75 s: the server closes a run of text saves
  after a minute. `seed.py serve --port <port> --events 2000` leaves such a server up, to try the app on.
- `expected.json` is what the web's reducer makes of them: the state after the whole log, the state
  loaded from the snapshot, and a digest of the state after each event. The web's
  `src/replica/parity.test.ts` wrote it and is held to it; the phone's `ParityTest` compares its own
  result to the same file. After a new recording, or a deliberate change to the web's reducer, write
  it again: `cd web && ZK_PARITY_WRITE=1 npx vitest run src/replica/parity.test.ts`.

## Releases

Pushing a tag `android-vX.Y.Z` makes the Android workflow build a signed release and attach it to a
GitHub Release as `zirkular-X.Y.Z.apk`, ready for Obtainium.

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
