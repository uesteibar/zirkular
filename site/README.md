# The public site

The landing page of Zirkular: plain HTML, CSS and JavaScript, built with Node 22 and nothing else from
npm. The build takes the app's stylesheet and the Geist fonts from `web/`, so run `npm ci` there once.

```sh
just site-build    # writes site/dist/, building the web app first when its build is missing or old
just site-deploy   # builds, then deploys site/dist/ to a Cloudflare Worker and checks the page answers
```

## Layout

- `src/copy.json`: every sentence of the page. The build writes it into the HTML; scripts read it from there.
- `src/page.mjs`: the page, and the page of the product window.
- `src/css/`, `src/js/`, `src/img/`: the page's own styles, scripts and pictures.
- `src/robots.txt`: the crawler rules the site adds. The build copies it as `robots.txt`, unhashed.
- `src/app/`: the mock app in the product window. It writes the real app's markup with mock data.
- `lib/`: the build, the drift check and the releases.
- `releases.json`: the download links used when the GitHub API does not answer at build time.
- `test/`: `node --test site/test/*.test.mjs`.

The mock app has no stylesheet of its own beyond `src/app/mock.css`: it is styled by the web app's
current build. The **drift check** is part of the build and fails when the mock writes a class that the
app's stylesheet no longer defines. Fix the mock to write what the app writes now. Its own classes start
with `zk-`. The check compares classes only: a class that stays and changes its rules, or markup that
the app moves around, passes. Look at the window after changes to the app's layout.

## The phone

- Beside the window stands the mock app as a phone: `/app/?pane=inbox&auto=0`, the same workspace on its Inbox.
- It answers decisions by itself until the visitor touches it (`src/js/phone.js`, `window.__phone.state()`).

## Deploy settings

Neither file is in the repo.

- `~/.config/zirkular/deploy.env`: `ZIRKULAR_SITE_HOST=<hostname, no scheme>`
- `~/.config/zirkular/cloudflare-workers.env`: `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`

The deploy uses the relay's wrangler (`npm ci` in `relay/`), or the one in `WRANGLER_BIN`. The Worker is
`zirkular-site`. When `ZIRKULAR_SITE_HOST` is set at build time the page gets its canonical and Open
Graph addresses; without it they are left out, so `just site-build` alone needs no setting.

## Refreshing what is copied

**`releases.json`.** The build and the page ask the GitHub API for the newest `android-v*` and
`desktop-v*` releases, so this file only matters when the API does not answer. After a release, put the
new version and asset address in `releases.json`.

**`src/app/icons.js`** is a snapshot of the icons as the running app draws them. To refresh it, open the
app, find an element with the icon, and copy its `<svg>`'s `viewBox` and inner markup into `vb` and `b`
under the icon's name. `s` is `true` for a stroked icon and `false` for a filled one.

**`src/img/og.png`** (1200x630) is a capture of the hero, used for link previews. Capture it again when
the hero changes.
