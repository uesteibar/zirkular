import type { Env } from "./env";
import { toBase64Url } from "./encoding";

export const DEFAULT_LIMIT_PER_MINUTE = 60;
const WINDOW_MS = 60_000;
const PURGE_ABOVE = 5_000;

interface Window {
  start: number;
  count: number;
}

/**
 * Per-endpoint rate limit. Uses Cloudflare's rate-limiting binding when `env.RATE_LIMITER` is set
 * (its limit lives in the wrangler config). Otherwise a fixed one-minute window in memory,
 * best effort: every isolate counts alone, so the effective limit is the configured one per isolate.
 */
export function createRateLimiter(now: () => number) {
  const windows = new Map<string, Window>();

  return async function allow(env: Env, endpointId: string): Promise<boolean> {
    // The sealed id is a capability: only a hash of it is used as the limiter key.
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(endpointId));
    const key = toBase64Url(new Uint8Array(digest).slice(0, 16));
    if (env.RATE_LIMITER) return (await env.RATE_LIMITER.limit({ key })).success;

    const parsed = Number.parseInt(env.RATE_LIMIT_PER_MINUTE ?? "", 10);
    const limit = parsed > 0 ? parsed : DEFAULT_LIMIT_PER_MINUTE;
    const at = now();
    if (windows.size > PURGE_ABOVE) {
      for (const [id, window] of windows) if (at - window.start >= WINDOW_MS) windows.delete(id);
    }
    let window = windows.get(key);
    if (!window || at - window.start >= WINDOW_MS) {
      window = { start: at, count: 0 };
      windows.set(key, window);
    }
    window.count += 1;
    return window.count <= limit;
  };
}
