import { ConfigError, type Env } from "./env";
import { toBase64Url } from "./encoding";
import { createFcm, type Fetch } from "./fcm";
import { createRateLimiter } from "./ratelimit";
import { importSealKey, seal, unseal } from "./seal";
import { checkVapid } from "./vapid";

export const MAX_PUSH_BODY_BYTES = 3000;
export const MAX_REGISTER_BODY_BYTES = 4096;
const DEFAULT_TTL_SECONDS = 86400;
const MAX_TTL_SECONDS = 2_419_200; // FCM keeps a message at most 4 weeks
const TOPIC = /^[A-Za-z0-9_-]{1,32}$/;
const PUSH_PATH = /^\/p\/([A-Za-z0-9_-]+)$/;
const DESCRIPTION = "Zirkular push relay: forwards encrypted Web Push messages to Android through FCM. It stores nothing.\n";

export interface RelayDeps {
  fetch?: Fetch;
  now?: () => number;
}

function reply(status: number, code: string, message: string, headers: Record<string, string> = {}, extra: object = {}): Response {
  return Response.json({ error: { code, message, ...extra } }, { status, headers });
}

const notFound = () => reply(404, "not_found", "No such route.");

/** The body, or null when it is longer than `limit` bytes. Stops reading as soon as it is. */
async function readBody(request: Request, limit: number): Promise<Uint8Array<ArrayBuffer> | null> {
  const declared = Number(request.headers.get("content-length"));
  if (Number.isFinite(declared) && declared > limit) return null;
  const chunks: Uint8Array[] = [];
  let total = 0;
  if (request.body) {
    const reader = request.body.getReader();
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.length;
      if (total > limit) {
        await reader.cancel();
        return null;
      }
      chunks.push(value);
    }
  }
  const body = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.length;
  }
  return body;
}

export function createRelay(deps: RelayDeps = {}) {
  const doFetch: Fetch = deps.fetch ?? ((url, init) => fetch(url, init));
  const now = deps.now ?? Date.now;
  const fcm = createFcm({ fetch: doFetch, now });
  const allow = createRateLimiter(now);
  let sealKey: { secret: string; key: Promise<CryptoKey> } | undefined;

  function key(env: Env): Promise<CryptoKey> {
    if (!sealKey || sealKey.secret !== env.SEAL_KEY) {
      const imported = importSealKey(env.SEAL_KEY);
      imported.catch(() => (sealKey = undefined));
      sealKey = { secret: env.SEAL_KEY, key: imported };
    }
    return sealKey.key;
  }

  function origin(env: Env): string {
    try {
      return new URL(env.RELAY_ORIGIN).origin;
    } catch {
      throw new ConfigError("RELAY_ORIGIN must be the relay's own origin, for example https://relay.example.com");
    }
  }

  async function register(request: Request, env: Env): Promise<Response> {
    const body = await readBody(request, MAX_REGISTER_BODY_BYTES);
    if (!body) return reply(413, "too_large", `The register body is limited to ${MAX_REGISTER_BODY_BYTES} bytes.`);
    let token: unknown;
    try {
      token = (JSON.parse(new TextDecoder().decode(body)) as { token?: unknown }).token;
    } catch {
      token = undefined;
    }
    if (typeof token !== "string" || token === "") {
      return reply(400, "bad_request", 'Send JSON like {"token":"<FCM registration token>"}.');
    }
    return Response.json({ endpoint: `${origin(env)}/p/${await seal(await key(env), token)}` });
  }

  async function push(request: Request, env: Env, sealed: string): Promise<Response> {
    const token = await unseal(await key(env), sealed);
    if (token === null) return notFound();

    const body = await readBody(request, MAX_PUSH_BODY_BYTES);
    if (!body) return reply(413, "too_large", `A push body is limited to ${MAX_PUSH_BODY_BYTES} bytes.`);
    if (body.length === 0) return reply(400, "bad_request", "A push needs an encrypted aes128gcm body (RFC 8291).");

    const vapid = await checkVapid(request.headers.get("authorization"), {
      aud: origin(env),
      nowSeconds: Math.floor(now() / 1000),
    });
    if (!vapid.ok) return reply(400, "bad_vapid", `Malformed VAPID: ${vapid.reason}.`);

    const ttl = request.headers.get("ttl");
    if (ttl !== null && !/^\d{1,10}$/.test(ttl)) return reply(400, "bad_request", "TTL must be a whole number of seconds.");
    const topic = request.headers.get("topic") || undefined;
    if (topic !== undefined && !TOPIC.test(topic)) {
      return reply(400, "bad_request", "Topic must be 1 to 32 characters of the base64url alphabet.");
    }

    if (!(await allow(env, sealed))) {
      return reply(429, "rate_limited", "This endpoint is receiving too many pushes. Retry later.", { "retry-after": "60" });
    }

    const result = await fcm.send(env, {
      token,
      payload: toBase64Url(body),
      high: request.headers.get("urgency")?.toLowerCase() === "high",
      collapseKey: topic,
      ttlSeconds: Math.min(ttl === null ? DEFAULT_TTL_SECONDS : Number(ttl), MAX_TTL_SECONDS),
    });
    if (result === "sent") return new Response(null, { status: 201 });
    if (result === "gone") return reply(410, "gone", "The device behind this endpoint is no longer registered. Delete the subscription.");
    const { fcm: why } = result;
    const cause = why.status === undefined ? "" : ` (${why.status}${why.code ? ` ${why.code}` : ""})`;
    return reply(502, "upstream", `FCM did not accept the message${cause}. Retry later.`, {}, { fcm: why });
  }

  return async function handle(request: Request, env: Env): Promise<Response> {
    const { pathname } = new URL(request.url);
    try {
      if (request.method === "GET" && pathname === "/") {
        return new Response(DESCRIPTION, { headers: { "content-type": "text/plain; charset=utf-8" } });
      }
      if (request.method === "POST" && pathname === "/register") return await register(request, env);
      const sealed = request.method === "POST" ? PUSH_PATH.exec(pathname)?.[1] : undefined;
      if (sealed) return await push(request, env, sealed);
      return notFound();
    } catch (error) {
      if (error instanceof ConfigError) return reply(500, "misconfigured", error.message);
      return reply(502, "upstream", "The relay failed while handling the request.");
    }
  };
}
