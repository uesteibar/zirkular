// `just site-build`: the web build if it is missing or stale, then site/dist/.
import { fileURLToPath } from 'node:url';
import { buildSite } from './lib/build.mjs';
import { ensureWebBuild } from './lib/webbuild.mjs';

try {
  ensureWebBuild(fileURLToPath(new URL('../web/', import.meta.url)));
  await buildSite({ log: console.log, warn: (message) => console.warn(`warning: ${message}`) });
} catch (err) {
  console.error(`site build failed: ${err.message}`);
  process.exit(1);
}
