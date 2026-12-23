// `just site-build` builds the web app when its build is missing or older than its sources.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { ensureWebBuild } from '../lib/webbuild.mjs';

const scratch = fileURLToPath(new URL('../../target/site-test/', import.meta.url));
mkdirSync(scratch, { recursive: true });
const root = mkdtempSync(join(scratch, 'web-'));
after(() => rmSync(root, { recursive: true, force: true }));

const OLD = new Date('2026-01-01'), BUILT = new Date('2026-02-01'), NEW = new Date('2026-03-01');
function file(path, at = OLD) {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, 'x');
  utimesSync(path, at, at);
}
function web({ modules = true, built = true } = {}) {
  const dir = mkdtempSync(join(root, 'case-'));
  for (const f of ['src/styles/app.css', 'src/main.tsx', 'index.html', 'package.json', 'vite.config.ts']) file(join(dir, f));
  if (modules) mkdirSync(join(dir, 'node_modules'));
  if (built) file(join(dir, 'dist/index.html'), BUILT);
  // creating the files touched their folders: age those too
  for (const d of ['src/styles', 'src']) utimesSync(join(dir, d), OLD, OLD);
  return dir;
}
function ensure(dir, { makes = true } = {}) {
  let runs = 0;
  ensureWebBuild(dir, { log: () => {}, run: () => { runs++; if (makes) file(join(dir, 'dist/index.html'), NEW); } });
  return runs;
}

test('a missing build is built', () => {
  assert.equal(ensure(web({ built: false })), 1);
});

test('a build newer than every source is kept', () => {
  assert.equal(ensure(web()), 0);
});

test('a source changed after the build, however deep, builds again', () => {
  const dir = web();
  file(join(dir, 'src/styles/app.css'), NEW);
  assert.equal(ensure(dir), 1);
});

test('a removed source builds again', () => {
  const dir = web();
  rmSync(join(dir, 'src/main.tsx'));
  assert.equal(ensure(dir), 1);
});

test('a changed dependency list builds again', () => {
  const dir = web();
  file(join(dir, 'package.json'), NEW);
  assert.equal(ensure(dir), 1);
});

test('without the web dependencies it says what to run', () => {
  assert.throws(() => ensure(web({ modules: false })), /npm ci` in web/);
});

test('a build that leaves nothing behind is a failure', () => {
  assert.throws(() => ensure(web({ built: false }), { makes: false }), /dist/);
});
