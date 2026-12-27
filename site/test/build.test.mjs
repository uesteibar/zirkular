// What `site/dist/` must be, built from the repository as it is. Needs the web app built (`just site-build`).
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { buildSite } from '../lib/build.mjs';

const scratch = fileURLToPath(new URL('../../target/site-test/', import.meta.url));
const webDist = fileURLToPath(new URL('../../web/dist/', import.meta.url));
mkdirSync(scratch, { recursive: true });
const root = mkdtempSync(join(scratch, 'build-'));
after(() => rmSync(root, { recursive: true, force: true }));

const HOST = 'site.example.test';
const offline = () => Promise.reject(new Error('offline'));
const build = (name, options = {}) =>
  buildSite({ outDir: join(root, name), env: {}, fetchImpl: offline, warn: () => {}, ...options }).then(() => join(root, name));

let out, html, appHtml;
const read = (path, dir = out) => readFileSync(join(dir, path), 'utf8');
const json = (page, id) => JSON.parse(page.match(new RegExp(`id="${id}">(.*?)</script>`))[1]);
const attrs = (page, name) => Array.from(page.matchAll(new RegExp(`\\s${name}="([^"]*)"`, 'g')), (m) => m[1]);

// Every address a browser fetches to show the site: not the links a visitor may follow.
function loads() {
  const tags = (page) => [
    ...Array.from(page.matchAll(/<link rel="(?:stylesheet|icon|apple-touch-icon)"[^>]*href="([^"]*)"/g), (m) => m[1]),
    ...Array.from(page.matchAll(/<(?:script|img|iframe)[^>]*\ssrc="([^"]*)"/g), (m) => m[1]),
  ];
  const fromData = [...attrs(html, 'data-icon'), ...attrs(html, 'data-src'), ...Object.values(json(appHtml, 'zkAvatars'))];
  const styles = [...tags(html), ...tags(appHtml)].filter((u) => u.endsWith('.css'));
  const fromCss = styles.flatMap((u) => Array.from(read(u.slice(1)).matchAll(/url\(\s*["']?(?!data:|#)([^"')]+)/g), (m) => m[1]));
  return [...new Set([...tags(html), ...tags(appHtml), ...fromData, ...fromCss])];
}

before(async () => {
  out = await build('plain');
  html = read('index.html');
  appHtml = read('app/index.html');
});

test('everything the pages load is on the site, under a name that carries its content', () => {
  const all = loads();
  assert.ok(all.length > 30, `only ${all.length} addresses found`);
  for (const url of all) {
    assert.match(url, /^\//, `${url} is loaded from elsewhere`);
    const [path, query] = url.slice(1).split('?v=');
    const file = path.endsWith('/') ? `${path}index.html` : path;
    assert.ok(existsSync(join(out, file)), `${url} is not in the output`);
    const hash = createHash('sha256').update(readFileSync(join(out, file))).digest('hex').slice(0, 8);
    // the two frames add what they show after the version
    assert.equal(query?.split('&')[0] ?? path.match(/\.([0-9a-f]{8})\.\w+$/)?.[1], hash, `${url} does not carry its content`);
  }
});

const HEADLINE = 'Task tracker and decision inbox for humans and their agents';
const WHOLE = `${HEADLINE} that doesn’t try to be a harness.`;
// What a reader gets with no script: the markup's text, without scripts and without what is only decoration.
const readable = (markup) => markup
  .replace(/<(script|svg)[\s\S]*?<\/\1>/g, '')
  .replace(/<(\w+)[^>]*\saria-hidden="true"[^>]*>(?:<b[^>]*>[^<]*<\/b>)?<\/\1>/g, '')
  .replace(/<[^>]+>/g, '')
  .replace(/\s+/g, ' ')
  .trim();
const headline = () => html.match(/<h1[^>]*>([\s\S]*?)<\/h1>/)[1];
const headlineButtons = () => headline().match(/<button[^>]*>/g) ?? [];

test('the two names in the headline are buttons, each for a page the window has', () => {
  const targets = headlineButtons().map((b) => b.match(/\sdata-open="([^"]*)"/)?.[1]);
  assert.deepEqual(targets, ['board', 'inbox']);
  for (const view of targets) assert.ok(attrs(html, 'data-view').includes(view), `no tab for ${view}`);
  assert.deepEqual(attrs(html, 'data-view'), ['board', 'inbox', 'pulse']);
});

test('a phone on the Inbox stands beside the window', () => {
  const frames = attrs(html, 'data-src');
  assert.equal(frames.length, 2);
  assert.match(frames[1], /^\/app\/\?v=[0-9a-f]{8}&amp;pane=inbox&amp;auto=0$/);
  assert.equal(attrs(html, 'data-frame-title').length, 2);
});

test('without scripts the headline is one sentence with no live control, and the text is all there', () => {
  assert.equal(readable(headline()), WHOLE);
  // a script enables them: until then they are no control
  for (const button of headlineButtons()) assert.match(button, /\sdisabled\b/);
  const text = readable(html);
  for (const sentence of [
    'When one needs a decision, it lands in your inbox.',
    'When an agent needs a decision, it lands in your inbox.',
    'The same Zirkular, hosted for you.',
    'The phone and the window are the same workspace.',
  ]) assert.ok(text.includes(sentence), sentence);
});

test('the link preview follows the headline', () => {
  assert.ok(html.includes(`<title>Zirkular · ${HEADLINE}</title>`));
  assert.ok(html.includes(`<meta name="description" content="${WHOLE}">`));
});

test('the copy says no sentence twice', () => {
  const copy = JSON.parse(readFileSync(new URL('../src/copy.json', import.meta.url)));
  // subShort is the same paragraph on a narrow screen: only one of the two shows
  const { subShort, ...rest } = copy;
  const strings = (value) => (typeof value === 'string' ? [value] : Object.values(value).flatMap(strings));
  const sentences = strings(rest).flatMap((s) => s.match(/[^.!?]+[.!?](?=\s|$)/g) ?? []).map((s) => s.trim());
  assert.deepEqual(sentences.filter((s, i) => sentences.indexOf(s) !== i), []);
});

test('the pages are revalidated on every load, the hashed files are kept', () => {
  const rules = read('_headers').trim().split(/\n(?=\/)/).map((block) => {
    const [path, ...headers] = block.split('\n');
    return { path, headers: headers.join('\n') };
  });
  const headersOf = (url) => rules.filter((r) => (r.path.endsWith('*') ? url.startsWith(r.path.slice(0, -1)) : url === r.path));
  for (const page of ['/', '/app/']) {
    assert.deepEqual(headersOf(page).map((r) => r.headers.trim()), ['Cache-Control: no-cache'], page);
  }
  for (const file of readdirSync(join(out, 'assets'))) {
    assert.match(headersOf(`/assets/${file}`).map((r) => r.headers).join(), /^\s*Cache-Control: public, max-age=31536000, immutable$/, file);
  }
});

test('with the API silent the buttons carry the releases of releases.json', () => {
  const stored = JSON.parse(readFileSync(new URL('../releases.json', import.meta.url)));
  for (const { version, url } of Object.values(stored)) {
    assert.ok(attrs(html, 'href').includes(url));
    assert.ok(html.includes(`· v${version}</p>`));
  }
});

test('a host gives the page its own address and a share picture', async () => {
  const hosted = read('index.html', await build('hosted', { env: { ZIRKULAR_SITE_HOST: HOST } }));
  assert.ok(hosted.includes(`<link rel="canonical" href="https://${HOST}/">`));
  const picture = hosted.match(/property="og:image" content="([^"]*)"/)[1];
  assert.match(picture, new RegExp(`^https://${HOST}/assets/og\\.[0-9a-f]{8}\\.png$`));
  const png = readFileSync(join(root, 'hosted', new URL(picture).pathname));
  assert.deepEqual([png.readUInt32BE(16), png.readUInt32BE(20)], [1200, 630]);
});

test('robots.txt lets the AI crawlers in', () => {
  const robots = read('robots.txt');
  const agents = Array.from(robots.matchAll(/^User-agent: (\S+)$/gm), (m) => m[1]);
  assert.ok(agents.includes('ClaudeBot'));
  assert.ok(agents.includes('GPTBot'));
  assert.match(robots, /^Allow: \/$/m);
});

test('without a host the page names no address of its own', () => {
  assert.doesNotMatch(html, /rel="canonical"|og:url|og:image|twitter:image/);
});

// deploy/site-deploy.sh waits until the live page carries the mark of the build it just deployed.
test('the page carries a mark that changes when the page does', async () => {
  const mark = (page) => page.match(/<meta name="zirkular-build" content="([0-9a-f]{8})">/)?.[1];
  assert.ok(mark(html), 'no build mark');
  assert.equal(mark(read('index.html', await build('again'))), mark(html));
  const moved = read('index.html', await build('moved', { env: { ZIRKULAR_SITE_HOST: HOST } }));
  assert.notEqual(mark(moved), mark(html));
});

test('a host that is not a bare name stops the build', async () => {
  await assert.rejects(build('bad-host', { env: { ZIRKULAR_SITE_HOST: 'https://site.example.test/' } }), /ZIRKULAR_SITE_HOST/);
});

test('a web build without its stylesheet stops the build and says so', async () => {
  const empty = join(root, 'empty-web');
  mkdirSync(join(empty, 'assets'), { recursive: true });
  await assert.rejects(build('no-css', { webDist: empty }), /index-\*\.css.*npm run build/s);
});

test('a font the stylesheet names and the web build lacks stops the build', async () => {
  const broken = join(root, 'broken-web');
  cpSync(webDist, broken, { recursive: true });
  const font = readdirSync(join(broken, 'assets')).find((f) => f.endsWith('.woff2'));
  rmSync(join(broken, 'assets', font));
  await assert.rejects(build('no-font', { webDist: broken }), new RegExp(font));
});

test('a class the stylesheet lost stops the build', async () => {
  const drifted = join(root, 'drifted-web');
  cpSync(webDist, drifted, { recursive: true });
  const css = join(drifted, 'assets', readdirSync(join(drifted, 'assets')).find((f) => /^index-.*\.css$/.test(f)));
  const { writeFileSync } = await import('node:fs');
  writeFileSync(css, readFileSync(css, 'utf8').replace(/\.ib-item(?![\w-])/g, '.ib-item-renamed'));
  await assert.rejects(build('drifted', { webDist: drifted }), /does not define[\s\S]*\bib-item\b/);
});
