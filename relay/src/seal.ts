import { ConfigError } from "./env";
import { fromBase64, fromBase64Url, toBase64Url } from "./encoding";

const NONCE_BYTES = 12;
const KEY_BYTES = 32;
const TAG_BYTES = 16;

export async function importSealKey(base64: string): Promise<CryptoKey> {
  const raw = fromBase64(base64 ?? "");
  if (!raw || raw.length !== KEY_BYTES) {
    throw new ConfigError("SEAL_KEY must be 32 random bytes, base64 encoded (openssl rand -base64 32)");
  }
  return crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["encrypt", "decrypt"]);
}

/** base64url(nonce ‖ AES-256-GCM(token)). */
export async function seal(key: CryptoKey, token: string): Promise<string> {
  const nonce = crypto.getRandomValues(new Uint8Array(NONCE_BYTES));
  const encrypted = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, key, new TextEncoder().encode(token)));
  const sealed = new Uint8Array(nonce.length + encrypted.length);
  sealed.set(nonce);
  sealed.set(encrypted, nonce.length);
  return toBase64Url(sealed);
}

/** The FCM token inside a sealed endpoint id, or null when it was not sealed by this key. */
export async function unseal(key: CryptoKey, sealed: string): Promise<string | null> {
  const bytes = fromBase64Url(sealed);
  if (!bytes || bytes.length <= NONCE_BYTES + TAG_BYTES) return null;
  try {
    const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv: bytes.slice(0, NONCE_BYTES) }, key, bytes.slice(NONCE_BYTES));
    return new TextDecoder().decode(plain);
  } catch {
    return null;
  }
}
