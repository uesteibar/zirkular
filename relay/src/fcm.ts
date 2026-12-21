import { ConfigError, type Env } from "./env";
import { fromBase64, toBase64Url } from "./encoding";

export const FCM_BASE_URL = "https://fcm.googleapis.com";
export const OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
export const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const ASSERTION_LIFETIME_SECONDS = 3600;
const EXPIRY_MARGIN_MS = 60_000;

export type Fetch = (url: string, init?: RequestInit) => Promise<Response>;

export interface FcmMessage {
  token: string;
  /** The Web Push body, base64url. */
  payload: string;
  high: boolean;
  collapseKey?: string;
  ttlSeconds: number;
}

/** `sent`; `gone` when the token will never work again (FCM said UNREGISTERED or the token invalid); `failed` otherwise. */
export type SendResult = "sent" | "gone" | "failed";

interface ServiceAccount {
  projectId: string;
  clientEmail: string;
  key: CryptoKey;
}

async function loadServiceAccount(json: string): Promise<ServiceAccount> {
  try {
    const parsed = JSON.parse(json ?? "") as { project_id?: string; client_email?: string; private_key?: string };
    if (!parsed.project_id || !parsed.client_email || !parsed.private_key) throw new Error("incomplete");
    const der = fromBase64(parsed.private_key.replace(/-----[A-Z ]+-----/g, "").replace(/\s+/g, ""));
    if (!der) throw new Error("key");
    const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
    return { projectId: parsed.project_id, clientEmail: parsed.client_email, key };
  } catch {
    throw new ConfigError("FCM_SERVICE_ACCOUNT must be the Firebase service-account JSON (project_id, client_email, private_key)");
  }
}

/** True when FCM's error body says the registration token itself is bad, as opposed to the request. */
function isDeadToken(status: number, body: unknown): boolean {
  const error = (body as { error?: { status?: string; message?: string; details?: Array<Record<string, unknown>> } } | null)?.error;
  if (!error) return false;
  const details = Array.isArray(error.details) ? error.details : [];
  const codes = details.map((d) => d.errorCode);
  if (codes.includes("UNREGISTERED")) return true;
  const invalid = codes.includes("INVALID_ARGUMENT") || error.status === "INVALID_ARGUMENT";
  if (!invalid || status !== 400) return false;
  const violations = details.flatMap((d) => (Array.isArray(d.fieldViolations) ? (d.fieldViolations as Array<{ field?: string }>) : []));
  return violations.some((v) => v.field?.includes("token")) || /registration token/i.test(error.message ?? "");
}

export function createFcm(deps: { fetch: Fetch; now: () => number }) {
  let account: { json: string; loaded: Promise<ServiceAccount> } | undefined;
  let access: { token: string; expiresAt: number } | undefined;
  let refreshing: Promise<string | null> | undefined;

  function serviceAccount(env: Env): Promise<ServiceAccount> {
    if (!account || account.json !== env.FCM_SERVICE_ACCOUNT) {
      const loaded = loadServiceAccount(env.FCM_SERVICE_ACCOUNT);
      loaded.catch(() => (account = undefined));
      account = { json: env.FCM_SERVICE_ACCOUNT, loaded };
    }
    return account.loaded;
  }

  async function exchange(env: Env, sa: ServiceAccount): Promise<string | null> {
    const url = env.OAUTH_TOKEN_URL ?? OAUTH_TOKEN_URL;
    const issuedAt = Math.floor(deps.now() / 1000);
    const encode = (value: object) => toBase64Url(new TextEncoder().encode(JSON.stringify(value)));
    const unsigned = `${encode({ alg: "RS256", typ: "JWT" })}.${encode({
      iss: sa.clientEmail,
      scope: FCM_SCOPE,
      aud: url,
      iat: issuedAt,
      exp: issuedAt + ASSERTION_LIFETIME_SECONDS,
    })}`;
    const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", sa.key, new TextEncoder().encode(unsigned));
    const response = await deps.fetch(url, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
        assertion: `${unsigned}.${toBase64Url(new Uint8Array(signature))}`,
      }),
    });
    if (!response.ok) return null;
    const body = (await response.json()) as { access_token?: string; expires_in?: number };
    if (!body.access_token || typeof body.expires_in !== "number") return null;
    access = { token: body.access_token, expiresAt: deps.now() + body.expires_in * 1000 - EXPIRY_MARGIN_MS };
    return body.access_token;
  }

  /** The cached access token, or a fresh one. Requests that arrive together share one exchange. */
  async function accessToken(env: Env, sa: ServiceAccount): Promise<string | null> {
    if (access && deps.now() < access.expiresAt) return access.token;
    refreshing ??= exchange(env, sa).finally(() => (refreshing = undefined));
    return refreshing;
  }

  async function send(env: Env, message: FcmMessage): Promise<SendResult> {
    const sa = await serviceAccount(env);
    try {
      const token = await accessToken(env, sa);
      if (!token) return "failed";
      const android: Record<string, string> = { priority: message.high ? "HIGH" : "NORMAL" };
      if (message.collapseKey) android.collapse_key = message.collapseKey;
      android.ttl = `${message.ttlSeconds}s`;
      const response = await deps.fetch(`${env.FCM_BASE_URL ?? FCM_BASE_URL}/v1/projects/${sa.projectId}/messages:send`, {
        method: "POST",
        headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
        body: JSON.stringify({ message: { token: message.token, data: { p: message.payload }, android } }),
      });
      if (response.ok) return "sent";
      if (response.status === 401) access = undefined;
      const body: unknown = await response.json().catch(() => null);
      return isDeadToken(response.status, body) ? "gone" : "failed";
    } catch {
      return "failed";
    }
  }

  return { send };
}
