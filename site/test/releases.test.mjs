// Which release each download button points at, at build time and on the page.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { resolveReleases } from '../lib/releases.mjs';

const { pickApps } = createRequire(import.meta.url)('../src/js/releases.js');

const DOWNLOAD = 'https://github.com/uesteibar/zirkular/releases/download';
const release = (tag, names, extra = {}) => ({
  tag_name: tag,
  draft: false,
  prerelease: false,
  assets: names.map((name) => ({ name, browser_download_url: `${DOWNLOAD}/${tag}/${name}` })),
  ...extra,
});

const FALLBACK = {
  android: { version: '0.1.0', url: `${DOWNLOAD}/android-v0.1.0/zirkular-0.1.0.apk` },
  mac: { version: '0.1.0', url: `${DOWNLOAD}/desktop-v0.1.0/Zirkular-0.1.0-arm64.dmg` },
};

test('each app gets its highest version, whatever order the API lists them in', () => {
  const apps = pickApps([
    release('v9.0.0', ['zirkular-server.tar.gz']),
    release('android-v0.9.0', ['zirkular-0.9.0.apk']),
    release('desktop-v0.2.0', ['latest.json', 'Zirkular.app.tar.gz', 'Zirkular-0.2.0-arm64.dmg']),
    release('android-v0.12.0', ['zirkular-0.12.0.apk']),
  ]);
  assert.deepEqual(apps.android, { version: '0.12.0', url: `${DOWNLOAD}/android-v0.12.0/zirkular-0.12.0.apk` });
  assert.deepEqual(apps.mac, { version: '0.2.0', url: `${DOWNLOAD}/desktop-v0.2.0/Zirkular-0.2.0-arm64.dmg` });
});

test('drafts, pre-releases and releases without the download are passed over', () => {
  const apps = pickApps([
    release('android-v3.0.0', ['zirkular-3.0.0.apk'], { draft: true }),
    release('android-v2.0.0', ['zirkular-2.0.0.apk'], { prerelease: true }),
    release('android-v1.0.0', ['notes.txt']),
    release('android-v0.5.0', ['zirkular-0.5.0.apk']),
  ]);
  assert.equal(apps.android.version, '0.5.0');
  assert.equal(apps.mac, undefined);
});

test('a download address outside this repository is never used', () => {
  const foreign = release('android-v1.0.0', ['zirkular-1.0.0.apk']);
  foreign.assets[0].browser_download_url = 'https://example.com/zirkular-1.0.0.apk';
  assert.deepEqual(pickApps([foreign]), {});
});

test('an answer that is not a list of releases picks nothing', () => {
  assert.deepEqual(pickApps({ message: 'API rate limit exceeded' }), {});
  assert.deepEqual(pickApps([null, {}, { tag_name: 'android-v1.0.0' }]), {});
});

test('the build takes the API values and stays quiet', async () => {
  const warnings = [];
  const apps = await resolveReleases({
    fetchImpl: async () => Response.json([
      release('android-v0.12.0', ['zirkular-0.12.0.apk']),
      release('desktop-v0.2.0', ['Zirkular-0.2.0-arm64.dmg']),
    ]),
    fallback: FALLBACK,
    warn: (w) => warnings.push(w),
  });
  assert.equal(apps.android.version, '0.12.0');
  assert.equal(apps.mac.version, '0.2.0');
  assert.deepEqual(warnings, []);
});

for (const [name, fetchImpl] of [
  ['is unreachable', async () => { throw new Error('getaddrinfo ENOTFOUND'); }],
  ['refuses', async () => new Response('{"message":"rate limit"}', { status: 403 })],
  ['answers nonsense', async () => new Response('<html>', { status: 200 })],
]) {
  test(`the build falls back to releases.json and says so when the API ${name}`, async () => {
    const warnings = [];
    const apps = await resolveReleases({ fetchImpl, fallback: FALLBACK, warn: (w) => warnings.push(w) });
    assert.deepEqual(apps, FALLBACK);
    assert.match(warnings.join('\n'), /releases\.json/);
  });
}

test('the build fails when releases.json lacks an app it needs', async () => {
  await assert.rejects(
    resolveReleases({ fetchImpl: async () => Response.json([]), fallback: { android: FALLBACK.android }, warn: () => {} }),
    /releases\.json.*mac/,
  );
});
