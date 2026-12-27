---
name: open-pr
description: Use when opening or updating a pull request in this repository. What the body needs, and how to show UI changes with screenshots or a recording.
---

# Open a PR

A PR that changes what someone sees shows it. That is the default; skipping it is fine when it is
on purpose and the PR says so.

## 1. Leave the code simpler

Did code change, even one line? Run this before anything else, so the pictures show the final code:

```sh
just complexity
```

- **It failed:** follow [boyscout](../boyscout/SKILL.md), commit, then run it again.
- **It passed, with functions "over a limit before":** boyscout too, to leave one of them simpler.
- Its first line goes in the body under `## Checks`, as it was printed. A small change can fail, so do not
  judge by its size. If it does not run, write that there.

## 2. Does it need visuals?

Judge by what a person sees, not by which files changed.

- **Yes:** layout, style, copy, icons, motion, a new state or flow, in the web app or the Android app
  (its widget and notifications too). A server change that shows up on screen counts.
- **No:** nothing on screen changes. Write `No visuals: <why>` under `## Visuals`, for example
  `No visuals: server only, no screen changes`.
- **Skipped on purpose:** the person you work for said so, or you could not capture it. Same line, with
  the real reason: `No visuals: skipped, <why>`. Do not skip only because capturing takes time.

## 3. Capture

Show each screen that changed, on each app that changed.

- **Before and after** for a change to something that exists. Only after for something new. Take
  "before" from `main`, with the same data and the same window size.
- **A recording** (mp4 or gif, a few seconds) for motion, drag, or a flow with several steps.
- **Web:** desktop (1440 px wide), and phone (390 px wide) when the phone layout changes too.
- **Demo data only.** The repository is public: no real boards, names, tokens or addresses.

The scratch kit makes them on demo data, in `target/pr/`, which git ignores:

```sh
just scratch shot ZIR-15 issue --before   # both widths, of your branch and of origin/main
just scratch android up                   # an emulator with the app, signed in
just scratch android link ZIR-15 && just scratch android shot issue
just scratch down
```

`just scratch` alone lists the rest: `--click`, `--as`, `--dark`, `android tap`. The seed sets no due dates;
add what your screen needs through the app or the REST API. For a recording or a longer flow, write a script on
the same parts: [tools/scratch/README.md](../../../tools/scratch/README.md).

Look at every file before you attach it: it shows the change, and nothing private.

## 4. Write the body

Start from `.github/pull_request_template.md`; `gh pr create --body` and `--body-file` do not add it for
you. Save it as `target/pr/body.md`, keep its headings, and replace every `<!-- comment -->` with your text.
Point at the captures by file name:

```md
## Visuals

| Before | After |
| --- | --- |
| ![Daily, titles cut](./daily-before.png) | ![Daily, full titles](./daily-after.png) |
```

## 5. Open it

```sh
gh pr create --title "..." --body-file target/pr/body.md \
  --attach target/pr/daily-before.png --attach target/pr/daily-after.png
```

`--attach` uploads each file and rewrites its path in the body. It needs `gh` 2.99 or later and write
access to the repository. The limit is 10 MB per file. For a PR that is already open:
`gh pr edit <number> --body-file ... --attach ...`.

**From a fork** (no write access), use one of these:

- Open the PR, then drag the files into its description in the browser.
- Push the files to a separate branch of your fork, and link them as
  `https://raw.githubusercontent.com/<you>/zirkular/<commit sha>/<file>`. Keep them out of the PR's branch.

Then read the PR once (`gh pr view --web`, or `gh pr view --json body`): no local path is left in the
body, and `## Visuals` has pictures, a recording or a `No visuals:` line.
