// The releases the built page links to: GitHub's, or releases.json when the API does not answer.
import { createRequire } from 'node:module';

const { API, APPS, pickApps } = createRequire(import.meta.url)('../src/js/releases.js');
const TIMEOUT_MS = 10_000;

async function ask(fetchImpl, warn) {
  try {
    const res = await fetchImpl(API, {
      headers: { accept: 'application/vnd.github+json', 'user-agent': 'site-build' },
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return pickApps(await res.json());
  } catch (err) {
    warn(`the GitHub releases API did not answer (${err.message}): using site/releases.json`);
    return null;
  }
}

export async function resolveReleases({ fetchImpl = fetch, fallback, warn }) {
  const found = await ask(fetchImpl, warn);
  return Object.fromEntries(Object.keys(APPS).map((id) => {
    if (found?.[id]) return [id, found[id]];
    const stored = fallback?.[id];
    if (!stored?.version || !stored?.url) throw new Error(`releases.json has no version and url for "${id}"`);
    if (found) warn(`the GitHub releases API lists no download for "${id}": using site/releases.json`);
    return [id, stored];
  }));
}
