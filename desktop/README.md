# Zirkular desktop

A window around a Zirkular server, for macOS (arm64) and Linux (Wayland, webkit2gtk-4.1).
The page comes from the server you choose. The web app is the only interface.

## Install on a Mac

- Download `Zirkular-X.Y.Z-arm64.dmg` from the [latest release](https://github.com/uesteibar/zirkular/releases/latest). Apple silicon only.
- Open it and drag Zirkular to Applications.
- It is signed and notarized, so it opens like any other app.

## Build from source (Linux, or your own Mac build)

- Needs Rust and `just`, and:
  - Linux (Arch): `webkit2gtk-4.1 base-devel openssl`
  - macOS: the Xcode command line tools
- `just desktop-install`
  - Linux: `~/.local/bin/zirkular-desktop`, plus a launcher entry and icon under `~/.local/share`
  - macOS: `/Applications/Zirkular.app`, replacing the one there
- A Mac build from source is signed ad hoc. To use your own identity, set `APPLE_SIGNING_IDENTITY`.
- `just desktop-dev` runs it from source. `just desktop-test` checks it; on Linux, `just desktop-lint-mac` also compiles the Mac-only code.

## Update

- Mac app from a release: it looks for a newer release and says what is new in it.
  - It looks when it starts, and when the window gets the focus an hour or more after the last look.
  - **Update and restart** installs it.
  - **Later** asks again at the next start. Until then, only a newer version is offered.
  - **Zirkular → Check for updates…** looks now, and offers what it finds.
  - It can only update a copy it can write to, so run it from Applications, not from the dmg.
  - If an update fails, get it from [Releases](https://github.com/uesteibar/zirkular/releases).
- Built from source: it has no updater. Quit it, `git pull`, `just desktop-install`.
- The server updates the web app by itself; the desktop app changes only when `desktop/` does.

## Cut a Mac release

- First add the version's entry to [`changelog.json`](changelog.json) here ([shape](../docs/deploy.md#builds-and-releases)), and have it on `main`. A tag without one is refused. The entry is the notes of the GitHub release and of the app's update dialog.
- Tag a commit on `main` and push the tag: `git tag desktop-v1.2.3 && git push origin desktop-v1.2.3`.
- The version comes from the tag.
- The [Desktop workflow](https://github.com/uesteibar/zirkular/actions/workflows/desktop.yml) builds, signs, notarizes and publishes **Zirkular for Mac 1.2.3**.
- This is the only time CI uses a Mac. When GitHub has none free, the job is cancelled before it starts: rerun it (`gh run rerun <run> --failed`).
- Go up: installed apps only take a higher version, and the last release published is "Latest".
- Android releases are never "Latest": the updater reads `releases/latest`.
- Repository secrets it needs:
  - `APPLE_CERTIFICATE` (the Developer ID Application `.p12`, base64), `APPLE_CERTIFICATE_PASSWORD`
  - `APPLE_API_ISSUER`, `APPLE_API_KEY` (the key id), `APPLE_API_KEY_B64` (the `.p8`, base64), for notarization
  - `TAURI_SIGNING_PRIVATE_KEY`, `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`, for updates
- Keep the updater key safe. Installed apps take only updates signed with it; its public half is in `tauri.release.conf.json`.

## The window

- The web app's top bar is the title bar. Drag an empty part of it to move the window; double click to zoom.
- macOS: the window buttons sit in that bar.
- Linux: there is no menu bar over it.

## Server address

- The first start asks for it. `https` is required, except `http` on this machine.
- **Change server…** is:
  - macOS: in the menu bar at the top of the screen, under **Zirkular**
  - Linux: in the account menu (bottom of the sidebar), in **More** in a narrow window, and on the
    sign-in page and the other pages that have no sidebar
- It only opens the address form. The saved server changes when you connect to another.

## Keys

| Action  | Linux    | macOS |
| ------- | -------- | ----- |
| Back    | Alt+Left | ⌘[    |
| Forward |          | ⌘]    |
| Reload  | Ctrl+R   | ⌘R    |
| Quit    | Ctrl+Q   | ⌘Q    |

## With an older server

- Its pages have no top bar for the app, so the window keeps a normal title bar.
- Linux: the menu bar stays, with **Change server…** in it. It shows about a second after the page.

## Notifications

- While the app is open, also minimized, what needs you shows as a system notification: one per issue.
- Each shows the picture of who wrote the newest item, or a clock when an issue's due time has come.
- A click opens the request, or else the issue. Reading it anywhere takes it down.
- On by default. Turn them off on your Profile page: **Notifications on this computer**.
- Nothing shows while the app is closed, and a new start does not repeat what was missed.
- Sign-out, **Change server…** and quit take them all down.
- Linux: needs a notification service (mako, dunst, your desktop's own).
  - Whether a click also brings the window forward is up to the service and the compositor.
- macOS: allow them when asked. Later: System Settings, Notifications, Zirkular.
  - Only the built app can show them, not `just desktop-dev`.

## Where it keeps things

- Linux: `~/.config/com.uesteibar.zirkular.desktop/` (address, window size, notification
  switch) and
  `~/.local/share/com.uesteibar.zirkular.desktop/` (sign-in and site data)
- macOS: under `~/Library`, in folders named `com.uesteibar.zirkular.desktop`
- Delete them to start over.

## Known limits

- **Linux: dropping a file from a file manager does not upload it.** WebKitGTK hands the page
  no file ([bug 323277](https://bugs.webkit.org/show_bug.cgi?id=323277)). Paste it, or use the paperclip.
- Wayland does not let an app place its window: the size comes back, the position does not.
- A second start asks the compositor to focus the running window. Hyprland should, with
  `misc:focus_on_activate = true` (Omarchy's default). Sway does not.
- Downloads go to the Downloads folder without a notice.
- No zoom shortcuts: Tauri's would need the server's page to call into the app.
- The released Mac app is for Apple silicon only.
- No auto-update on Linux. No tray icon or offline use.
