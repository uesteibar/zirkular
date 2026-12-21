/** Cloudflare's rate-limiting binding (`ratelimits` in wrangler config). */
export interface RateLimitBinding {
  limit(options: { key: string }): Promise<{ success: boolean }>;
}

export interface Env {
  /** The relay's own origin, for example `https://relay.example.com`. Endpoints and the VAPID `aud` come from it. */
  RELAY_ORIGIN: string;
  /** Secret: 32 random bytes, base64. Seals FCM tokens into endpoint URLs. */
  SEAL_KEY: string;
  /** Secret: the Firebase service-account JSON. */
  FCM_SERVICE_ACCOUNT: string;
  /** Requests per minute per endpoint for the in-memory limit, used when there is no `RATE_LIMITER` binding. Default 60. */
  RATE_LIMIT_PER_MINUTE?: string;
  /** Cloudflare's rate-limiting binding. It wins over the in-memory limit when present. */
  RATE_LIMITER?: RateLimitBinding;
  /** Development only: replaces https://fcm.googleapis.com. */
  FCM_BASE_URL?: string;
  /** Development only: replaces https://oauth2.googleapis.com/token. */
  OAUTH_TOKEN_URL?: string;
}

/** The deployment is wrong (a missing or malformed secret), not the request. */
export class ConfigError extends Error {}
