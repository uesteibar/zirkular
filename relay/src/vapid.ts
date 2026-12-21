import { fromBase64Url } from "./encoding";

export const MAX_EXP_AHEAD_SECONDS = 24 * 3600;
const P256_POINT_BYTES = 65;
const P256_SIGNATURE_BYTES = 64;

export type VapidResult = { ok: true } | { ok: false; reason: string };

const refuse = (reason: string): VapidResult => ({ ok: false, reason });

function decodeJson(part: string): Record<string, unknown> | null {
  const bytes = fromBase64Url(part);
  if (!bytes) return null;
  try {
    const value: unknown = JSON.parse(new TextDecoder().decode(bytes));
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

/**
 * RFC 8292 sanity check: `Authorization: vapid t=<ES256 JWT>, k=<public key>`.
 * The JWT must be signed by `k`, name this relay as `aud` and expire within the next 24 hours.
 * This does not authenticate the sender: the sealed endpoint is the capability.
 */
export async function checkVapid(header: string | null, expected: { aud: string; nowSeconds: number }): Promise<VapidResult> {
  const scheme = header?.match(/^vapid\s+(.*)$/is);
  if (!scheme) return refuse('Authorization must be "vapid t=<jwt>, k=<base64url public key>" (RFC 8292)');

  const params = new Map<string, string>();
  for (const part of scheme[1].split(",")) {
    const at = part.indexOf("=");
    if (at > 0) params.set(part.slice(0, at).trim(), part.slice(at + 1).trim());
  }
  const jwt = params.get("t");
  const k = params.get("k");
  if (!jwt || !k) return refuse("the vapid Authorization needs both t=<jwt> and k=<public key>");

  const parts = jwt.split(".");
  if (parts.length !== 3) return refuse("the VAPID JWT must have three dot-separated parts");
  const [headerPart, payloadPart, signaturePart] = parts;
  const jwtHeader = decodeJson(headerPart);
  const claims = decodeJson(payloadPart);
  const signature = fromBase64Url(signaturePart);
  const point = fromBase64Url(k);
  if (!jwtHeader || !claims || !signature || !point) return refuse("the VAPID JWT and key must be base64url");
  if (jwtHeader.alg !== "ES256") return refuse("the VAPID JWT must be signed with ES256");
  if (point.length !== P256_POINT_BYTES || point[0] !== 4 || signature.length !== P256_SIGNATURE_BYTES) {
    return refuse("k must be an uncompressed P-256 public key and the signature a raw ES256 signature");
  }

  let key: CryptoKey;
  try {
    key = await crypto.subtle.importKey("raw", point, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
  } catch {
    return refuse("k is not a valid P-256 public key");
  }
  const signed = new TextEncoder().encode(`${headerPart}.${payloadPart}`);
  if (!(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, signature, signed))) {
    return refuse("the VAPID JWT is not signed by the key in k");
  }

  if (claims.aud !== expected.aud) return refuse(`the VAPID aud must be the relay origin, ${expected.aud}`);
  const exp = claims.exp;
  if (typeof exp !== "number" || !Number.isFinite(exp)) return refuse("the VAPID JWT needs a numeric exp");
  if (exp <= expected.nowSeconds) return refuse("the VAPID JWT has expired");
  if (exp > expected.nowSeconds + MAX_EXP_AHEAD_SECONDS) return refuse("the VAPID exp must be at most 24 hours ahead");
  return { ok: true };
}
