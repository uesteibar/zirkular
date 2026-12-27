// The two HTML pages of the site: the landing page, and the page inside the product window.
// Every sentence comes from copy.json; the page's scripts read what they need back from this markup.
import { readFileSync } from 'node:fs';

const ICONS = {
  down: 'M12 5v14M6 13l6 6 6-6',
  right: 'M5 12h14M13 6l6 6-6 6',
  out: 'M7 17 17 7M8.5 7H17v8.5',
  download: 'M12 4v11M7.5 10.5 12 15l4.5-4.5M5 19.5h14',
  copy: 'M10.5 9h8A1.5 1.5 0 0 1 20 10.5v8a1.5 1.5 0 0 1-1.5 1.5h-8A1.5 1.5 0 0 1 9 18.5v-8A1.5 1.5 0 0 1 10.5 9zM5 15V5.5A1.5 1.5 0 0 1 6.5 4H15',
  ok: 'M5 12.5 9.5 17 19 7.5',
  cloud: 'M7.5 18.5a4.25 4.25 0 0 1-.7-8.44 5.5 5.5 0 0 1 10.63-.9A4.7 4.7 0 0 1 17 18.5z',
  board: 'M5.5 3.5h13a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2zM8 7.5v7M12 7.5v4M16 7.5v9',
  pulse: 'M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36a.25.25 0 0 1-.48 0L9.24 2.18a.25.25 0 0 0-.48 0l-2.35 8.36A2 2 0 0 1 4.49 12H2',
  inbox: 'M22 12h-6l-2 3h-4l-2-3H2M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11',
};
// GitHub's mark, from Simple Icons (CC0).
const GITHUB = readFileSync(new URL('./github-mark.path', import.meta.url), 'utf8').trim();

const ENTITIES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' };
export const esc = (value) => String(value).replace(/[&<>"]/g, (c) => ENTITIES[c]);
const json = (value) => JSON.stringify(value).replace(/</g, '\\u003c');
const icon = (name, cls = 'i') => `<svg class="${cls}" viewBox="0 0 24 24" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`;
const stylesheet = (href) => `<link rel="stylesheet" href="${esc(href)}">`;
const script = (src) => `<script src="${esc(src)}"></script>`;
const data = (id, value) => `<script type="application/json" id="${id}">${json(value)}</script>`;
const meta = (key, name, content) => `<meta ${key}="${name}" content="${esc(content)}">`;

// The headline's first line, and the whole of it: the page's title and its link preview follow it.
const firstLine = (h) => `${h.board} ${h.and} ${h.inbox} ${h.audience}`;

function head(copy, urls, origin) {
  const title = `${copy.name} · ${firstLine(copy.headline)}`;
  const description = `${firstLine(copy.headline)} ${copy.headline.rest}`;
  const image = origin ? origin + urls.og : '';
  return [
    '<meta charset="utf-8">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    `<title>${esc(title)}</title>`,
    meta('name', 'description', description),
    origin && `<link rel="canonical" href="${esc(origin)}/">`,
    meta('property', 'og:type', 'website'),
    meta('property', 'og:site_name', copy.name),
    meta('property', 'og:title', title),
    meta('property', 'og:description', description),
    origin && meta('property', 'og:url', `${origin}/`),
    // A share picture needs an absolute address, so it needs the site's host.
    image && meta('property', 'og:image', image),
    image && meta('property', 'og:image:width', '1200'),
    image && meta('property', 'og:image:height', '630'),
    image && meta('property', 'og:image:alt', description),
    meta('name', 'twitter:card', image ? 'summary_large_image' : 'summary'),
    meta('name', 'twitter:title', title),
    meta('name', 'twitter:description', description),
    image && meta('name', 'twitter:image', image),
    `<link rel="icon" type="image/png" href="${esc(urls.favicon)}">`,
    `<link rel="apple-touch-icon" href="${esc(urls.appleIcon)}">`,
    ...urls.css.map(stylesheet),
  ].filter(Boolean).join('\n');
}

function nav(copy) {
  const links = copy.nav.map((l) => `<a${l.href === '#try' ? ' class="nl-try"' : ''} href="${esc(l.href)}">${esc(l.label)}</a>`);
  return `<header class="nav">
  <div class="wrap nav-in">
    <div class="brand"><a href="#top">${esc(copy.name)}</a></div>
    <nav class="nav-links" aria-label="${esc(copy.labels.mainNav)}">
      ${links.join('\n      ')}
    </nav>
  </div>
</header>`;
}

// The requests the mock starts with (app/mock.js REQS): the number on "decision inbox" until the window tells it.
const WAITING = 3;

// The two names in the headline open their page in the window. They are buttons only once a script enables them
// (js/hero.js): until then the headline is a sentence.
function headline(h) {
  const word = (view, text, badge = '') => `<button class="hw" type="button" data-open="${view}" disabled><span class="hw-t" aria-hidden="true">${icon(view)}${badge}</span>${esc(text)}</button>`;
  return `<h1><span class="h1-a"><span class="h1-l">${word('board', h.board)} ${esc(h.and)} ${word('inbox', h.inbox, `<b class="hw-n" id="hwN">${WAITING}</b>`)}</span> <span class="h1-l">${esc(h.audience)}</span></span> <span class="h1-b">${esc(h.rest)}</span></h1>`;
}

function hero(copy, urls) {
  const { primary, secondary } = copy.cta;
  return `<section class="hero">
    <canvas class="field" id="field" aria-hidden="true"></canvas>
    <div class="wrap hero-copy">
      <div class="hero-a" id="heroA">
        <div class="hero-mark">
          <canvas class="summit" id="summit" aria-hidden="true"></canvas>
          <span class="hero-z" id="heroZ" data-icon="${esc(urls.icon640)}" data-label="${esc(copy.labels.mark)}"></span>
        </div>
        ${headline(copy.headline)}
      </div>
      <div class="hero-b" id="heroB">
        <p class="sub sub-long">${esc(copy.sub)}</p>
        <p class="sub sub-short">${esc(copy.subShort)}</p>
        <div class="cta">
          <a class="btn" href="${esc(primary.href)}"><span>${esc(primary.label)}</span> ${icon('down')}</a>
          <a class="quiet" href="${esc(secondary.href)}"><span>${esc(secondary.label)}</span> ${icon('right')}</a>
        </div>
        <a class="oss" href="${esc(copy.oss.href)}">
          <svg class="gh" viewBox="0 0 24 24" aria-hidden="true"><path d="${GITHUB}"/></svg>
          <span><b>${esc(copy.oss.label)}</b><i aria-hidden="true">·</i><span>${esc(copy.oss.license)}</span></span>
          ${icon('out')}
        </a>
      </div>
    </div>
  </section>`;
}

function demo(copy, urls) {
  const tabs = copy.features.map((f, i) => `<button class="feat${i ? '' : ' on'}" type="button" data-view="${esc(f.view)}" aria-pressed="${!i}">
          <span class="feat-h">${icon(f.view)}<span class="feat-t">${esc(f.title)}</span></span>
          <span class="feat-d">${esc(f.text)}</span>
        </button>`);
  return `<section class="try" id="try" aria-label="${esc(copy.labels.demo)}">
    <div class="wrap">
      <div class="duo" id="duo">
        <div class="board-host" id="board" data-src="${esc(`${urls.app}&slim=1`)}" data-frame-title="${esc(copy.labels.demoFrame)}" data-title="${esc(copy.name)}"></div>
        <div class="ph" id="ph" data-src="${esc(`${urls.app}&pane=inbox&auto=0`)}" data-frame-title="${esc(copy.labels.phoneFrame)}"></div>
      </div>
      <div class="feats" id="feats" role="group" aria-label="${esc(copy.labels.demoPages)}">
        ${tabs.join('\n        ')}
      </div>
      <p class="feat-now" id="featNow" aria-live="polite"></p>
      <p class="note"><span>${esc(copy.demo.note)}</span> <span class="hint-phone">${esc(copy.demo.phoneHint)}</span></p>
    </div>
  </section>`;
}

function useWith(copy) {
  const names = copy.useWith.agents.map((a, i) => `<b data-a="${i}" data-mark="${esc(a.logo)}">${esc(a.name)}</b>`);
  return `<section class="with" aria-labelledby="withTitle">
    <div class="wrap">
      <div class="rule" aria-hidden="true"></div>
      <div class="with-stage" id="withStage">
        <div class="with-tiles" id="withTiles" aria-hidden="true"></div>
        <p class="with-s" id="withTitle"><span>${esc(copy.useWith.title)}</span> <span id="withList">${names.join(', ')},</span> <span>${esc(copy.useWith.any)}</span></p>
        <p class="with-how">${esc(copy.useWith.how)}</p>
      </div>
    </div>
  </section>`;
}

function selfHost(copy) {
  const { selfhost: s, cloud, labels } = copy;
  const lines = s.code.map((line) => `<span class="ln">${esc(line)}</span>`).join('\n');
  return `<section class="host" id="self-host" aria-labelledby="hostTitle">
    <div class="wrap">
      <div class="rule" aria-hidden="true"></div>
      <div class="selfhost">
        <div class="sh-text">
          <h2 id="hostTitle">${esc(s.title)}</h2>
          <p>${esc(s.sub)}</p>
          <p class="sh-needs">${esc(s.needs)}</p>
          <p class="sh-early">${esc(s.early)}</p>
          <a class="quiet" href="${esc(s.docs.href)}"><span>${esc(s.docs.label)}</span> ${icon('out')}</a>
        </div>
        <div class="code">
          <button class="copy" id="copyBtn" type="button" data-copied="${esc(s.copied)}" data-failed="${esc(s.copyFailed)}" hidden>
            ${icon('copy', 'i ic-copy')}
            ${icon('ok', 'i ic-ok')}
            <span class="copy-l" aria-live="polite">${esc(s.copy)}</span>
          </button>
          <!-- Cloudflare may rewrite what looks like an email address: not the commands. -->
          <!--email_off--><pre tabindex="0" aria-label="${esc(labels.commands)}"><code id="code">${lines}</code></pre><!--/email_off-->
        </div>
      </div>

      <div class="cloud">
        ${icon('cloud', 'i i-lg')}
        <div class="cloud-t">
          <h3><span class="cloud-lead">${esc(cloud.lead)}</span><span>${esc(cloud.title)}</span></h3>
          <p>${esc(cloud.sub)}</p>
        </div>
        <span class="soon">${esc(cloud.badge)}</span>
      </div>
    </div>
  </section>`;
}

// An app with a release gets its link and version from it; releases.js refreshes both on the page.
function appItem(app, release) {
  const href = release ? release.url : app.href;
  const version = release ? app.meta.replace('{version}', release.version) : app.meta;
  return `<li class="app app-${app.id}" data-app="${app.id}"${release ? ` data-release="${app.id}"` : ''}>
          <div class="scene sc-${app.id}" aria-hidden="true"></div>
          <div class="app-b">
            <div class="app-n">
              <h3>${esc(app.title)}</h3>
              <p class="meta"${release ? ` data-meta="${esc(app.meta)}"` : ''}>${esc(version)}</p>
            </div>
            <a class="app-cta" href="${esc(href)}"><span>${esc(app.cta)}</span> ${icon(release ? 'download' : 'out')}</a>
          </div>
        </li>`;
}

function getApps(copy, urls, releases) {
  return `<section class="get" id="get" aria-labelledby="getTitle">
    <div class="wrap">
      <div class="rule" aria-hidden="true"></div>
      <header class="sec-h">
        <h2 id="getTitle">${esc(copy.get.title)}</h2>
        <p>${esc(copy.get.sub)}</p>
      </header>

      <ul class="apps" id="apps" data-icon="${esc(urls.icon160)}">
        ${copy.get.apps.map((app) => appItem(app, releases[app.id])).join('\n        ')}
      </ul>
    </div>
  </section>`;
}

function footer(copy) {
  const links = copy.footer.links.map((l) => `<li><a href="${esc(l.href)}">${esc(l.label)}</a></li>`);
  return `<footer class="foot">
  <div class="wrap">
    <div class="rule" aria-hidden="true"></div>
    <div class="wm" id="wm">
      <canvas id="wmField" aria-hidden="true"></canvas>
      <div class="wm-t" aria-hidden="true">${esc(copy.name)}</div>
    </div>
    <div class="foot-row">
      <p>${esc(copy.footer.line)}</p>
      <ul>
        ${links.join('\n        ')}
      </ul>
    </div>
  </div>
</footer>`;
}

export function renderPage({ copy, releases, urls, origin }) {
  return `<!doctype html>
<html lang="en">
<head>
${head(copy, urls, origin)}
<!-- Without scripts nothing picks a tab, so on a phone all three descriptions show. The headline's names are then
     plain words, and there is no phone to fill. -->
<noscript><style>.feat-d{display:block}.feat-now{display:none}.hw{cursor:auto}.hw-t,.ph{display:none}.duo{padding:0}</style></noscript>
</head>
<body>

${nav(copy)}

<main id="top">

  ${hero(copy, urls)}

  ${demo(copy, urls)}

  ${useWith(copy)}

  ${selfHost(copy)}

  ${getApps(copy, urls, releases)}

</main>

${footer(copy)}

${data('zkNotes', copy.get.notes)}
${urls.js.map(script).join('\n')}
</body>
</html>
`;
}

export function renderAppPage({ urls, avatars }) {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>Zirkular (mock)</title>
${urls.css.map(stylesheet).join('\n')}
</head>
<body>
<div id="root"></div>
${data('zkAvatars', avatars)}
${urls.js.map(script).join('\n')}
</body>
</html>
`;
}
