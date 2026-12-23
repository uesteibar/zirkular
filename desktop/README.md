# Zirkular desktop

A window around a Zirkular server, for macOS (arm64) and Linux (Wayland, webkit2gtk-4.1).
The page comes from the server you choose. The web app is the only interface.

## Build and install

- Needs Rust and `just`, and:
  - Linux (Arch): `webkit2gtk-4.1 base-devel openssl`
  - macOS: the Xcode command line tools
- `just desktop-install`
  - Linux: `~/.local/bin/zirkular-desktop`, plus a launcher entry and icon under `~/.local/share`
  - macOS: `/Applications/Zirkular.app`, replacing the one there
- macOS signing is ad hoc. To use your own identity, set `APPLE_SIGNING_IDENTITY`.
- `just desktop-dev` runs it from source. `just desktop-test` checks it.

## Download the Mac app instead

- Needs a GitHub login. Open the latest green run of the [Desktop workflow](https://github.com/uesteibar/zirkular/actions/workflows/desktop.yml?query=branch%3Amain) and download **Zirkular-macos** at the bottom. GitHub keeps it for 90 days.
- Unzip until you get `Zirkular.app`, and move it to `/Applications`.
- The app is not notarized by Apple, so macOS blocks a downloaded copy. To allow it, run
  `xattr -dr com.apple.quarantine /Applications/Zirkular.app` once, then open it.

## Update

- Quit the app, `git pull`, `just desktop-install`. With the download: quit it and replace the app.
- The server updates the web app by itself; reinstall only when `desktop/` changes.

## Server address

- The first start asks for it. `https` is required, except `http` on this machine.
- Change it from the menu: **Zirkular → Change server…**
  - Linux: the menu bar at the top of the window
  - macOS: the menu bar at the top of the screen
- The same menu has Back (Alt+Left), Reload (Ctrl+R) and Quit (Ctrl+Q); macOS uses ⌘.

## Notifications

- While the app is open, also minimized, what needs you shows as a system notification: one per issue.
- Each shows the picture of who wrote the newest item.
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
- No auto-update, tray icon or offline use.
