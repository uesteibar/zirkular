// The site takes the app's stylesheet (and the fonts) from the web build, so that build comes first.
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';

const SOURCES = ['src', 'public', 'index.html', 'package.json', 'package-lock.json', 'vite.config.ts'];
const MARKER = 'dist/index.html';

function newest(path) {
  if (!existsSync(path)) return 0;
  const stat = statSync(path);
  if (!stat.isDirectory()) return stat.mtimeMs;
  return Math.max(stat.mtimeMs, ...readdirSync(path).map((name) => newest(join(path, name))));
}

const npmBuild = (dir) => execFileSync('npm', ['run', 'build'], { cwd: dir, stdio: 'inherit' });

export function ensureWebBuild(webDir, { log = console.log, run = npmBuild } = {}) {
  if (!existsSync(join(webDir, 'node_modules'))) {
    throw new Error('the web app\'s dependencies are missing: run `npm ci` in web/');
  }
  const marker = join(webDir, MARKER);
  const built = existsSync(marker) ? statSync(marker).mtimeMs : 0;
  if (built && SOURCES.every((s) => newest(join(webDir, s)) <= built)) return;
  log(built ? 'the web build is older than its sources: building it' : 'there is no web build: building it');
  run(webDir);
  if (!existsSync(marker)) throw new Error(`the web build did not write web/${MARKER}`);
}
