import { execSync } from 'node:child_process'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// `just dev` points ZIRKULAR_API at the server it started.
const api = process.env.ZIRKULAR_API ?? 'http://127.0.0.1:7780'

/** Names this build of the web: the cached replica is only good for the bundle that wrote it. */
function buildId() {
  try {
    const git = (args: string) => execSync(`git ${args}`, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
    return git('rev-parse --short HEAD') + (git('status --porcelain') ? `-dirty-${Date.now()}` : '')
  } catch {
    return `t${Date.now()}`
  }
}

export default defineConfig({
  define: { __BUILD_ID__: JSON.stringify(buildId()) },
  plugins: [react()],
  server: { proxy: { '/api': api } },
  test: { environment: 'node', setupFiles: ['./src/testSetup.ts'] },
})
