// Writes the site: site/src plus the web build's stylesheet and fonts, every file but the two pages
// under a name that carries its content.
import { createHash } from 'node:crypto';
import { mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { renderAppPage, renderPage } from '../src/page.mjs';
import { checkDrift } from './drift.mjs';
import { resolveReleases } from './releases.mjs';

const at = (path) => fileURLToPath(new URL(`../../${path}`, import.meta.url));
const HOST = /^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$/;
const PAGE_CSS = ['base.css', 'board.css', 'style.css'];
const PAGE_JS = ['zmark.js', 'board.js', 'logos.js', 'field.js', 'hero.js', 'phone.js', 'releases.js'];
const APP_JS = ['icons.js', 'mock.js'];
const HEADERS = `/
  Cache-Control: no-cache
/app/
  Cache-Control: no-cache
/assets/*
  Cache-Control: public, max-age=31536000, immutable
`;

const digest = (bytes) => createHash('sha256').update(bytes).digest('hex').slice(0, 8);

function source(path, why = '') {
  try {
    return readFileSync(path);
  } catch {
    throw new Error(`missing file: ${path}${why}`);
  }
}

function appStylesheet(webDist) {
  const assets = join(webDist, 'assets');
  let found = [];
  try {
    found = readdirSync(assets).filter((name) => /^index-.*\.css$/.test(name));
  } catch { /* said below */ }
  if (found.length !== 1) {
    throw new Error(`${assets} holds ${found.length} files named index-*.css, not one: run \`npm run build\` in web/`);
  }
  return readFileSync(join(assets, found[0]), 'utf8');
}

// url(...) of a stylesheet, every one but data: and #fragments, replaced by what `to` returns.
const rewriteUrls = (css, to) => css.replace(/url\(\s*(["']?)(?!data:|#)([^"')]+)\1\s*\)/g, (_, q, url) => `url(${to(url)})`);

export async function buildSite({
  outDir = at('site/dist'),
  webDist = at('web/dist'),
  env = process.env,
  fetchImpl,
  log = () => {},
  warn = console.warn,
} = {}) {
  const host = env.ZIRKULAR_SITE_HOST ?? '';
  if (host && !HOST.test(host)) throw new Error('ZIRKULAR_SITE_HOST must be a bare hostname, without a scheme or a path');

  rmSync(outDir, { recursive: true, force: true });
  mkdirSync(join(outDir, 'assets'), { recursive: true });
  mkdirSync(join(outDir, 'app'));
  const emit = (name, bytes) => {
    const dot = name.lastIndexOf('.');
    const file = `${name.slice(0, dot)}.${digest(bytes)}${name.slice(dot)}`;
    writeFileSync(join(outDir, 'assets', file), bytes);
    return `/assets/${file}`;
  };
  const src = (path) => source(at(`site/src/${path}`));
  const emitSrc = (path) => emit(basename(path), src(path));

  const appCss = appStylesheet(webDist);
  const mock = Object.fromEntries(APP_JS.map((name) => [name, src(`app/${name}`).toString()]));
  const drift = await checkDrift({ sources: mock, css: appCss, webDir: new URL('../../web/', import.meta.url) });
  if (drift.missing.length) {
    throw new Error(`drift: the app stylesheet does not define ${drift.missing.length} class(es) the mock app writes:\n` +
      drift.missing.map((name) => `  ${name}  (site/src/app/${drift.where[name]})`).join('\n'));
  }
  log(`drift check: ${drift.checked} classes of the mock app, all in the app's stylesheet`);

  const releases = await resolveReleases({ fetchImpl, warn, fallback: JSON.parse(source(at('site/releases.json'))) });

  // The app's fonts keep their names, so the page and the window share one copy of each.
  const appCssUrl = emit('app.css', Buffer.from(rewriteUrls(appCss, (url) => {
    const bytes = source(join(webDist, url), ' (named by the web build\'s stylesheet)');
    return emit(basename(url).replace(/-[\w-]{8}(\.\w+)$/, '$1'), bytes);
  })));
  const pageFont = (url) => {
    const [, family, weight] = url.match(/^fonts\/(geist|geist-mono)-(\d{3})\.woff2$/);
    const name = `${family}-latin-${weight}-normal.woff2`;
    return emit(name, source(at(`web/node_modules/@fontsource/${family}/files/${name}`), ': run `npm ci` in web/'));
  };
  const pageCss = emit('site.css', Buffer.from(rewriteUrls(PAGE_CSS.map((name) => src(`css/${name}`)).join(''), pageFont)));

  const avatars = Object.fromEntries(readdirSync(at('site/src/img/avatars'))
    .filter((name) => name.endsWith('.svg'))
    .map((name) => [name.slice(0, -4), emitSrc(`img/avatars/${name}`)]));

  const appPage = renderAppPage({
    avatars,
    urls: { css: [appCssUrl, emitSrc('app/mock.css')], js: APP_JS.map((name) => emitSrc(`app/${name}`)) },
  });
  writeFileSync(join(outDir, 'app/index.html'), appPage);

  const page = renderPage({
    copy: JSON.parse(src('copy.json')),
    releases,
    origin: host ? `https://${host}` : '',
    urls: {
      css: [pageCss],
      js: PAGE_JS.map((name) => emitSrc(`js/${name}`)),
      app: `/app/?v=${digest(appPage)}`,
      favicon: emitSrc('img/favicon.png'),
      appleIcon: emitSrc('img/apple-touch-icon.png'),
      og: emitSrc('img/og.png'),
      icon160: emitSrc('img/render-160.webp'),
      icon640: emitSrc('img/render-640.webp'),
    },
  });
  // The deploy script waits until the live page carries this mark, so an older deploy does not pass its check.
  writeFileSync(join(outDir, 'index.html'), page.replace('</head>', `<meta name="zirkular-build" content="${digest(page)}">\n</head>`));
  writeFileSync(join(outDir, '_headers'), HEADERS);
  writeFileSync(join(outDir, 'GEIST-LICENSE.txt'), source(at('site/GEIST-LICENSE.txt')));
  writeFileSync(join(outDir, 'robots.txt'), src('robots.txt'));
  log(`site written to ${outDir}`);
}
