import type { Env, RateLimitBinding } from "../src/env";

export const ORIGIN = "https://relay.example.test";
export const PROJECT_ID = "zirkular-test";
export const FCM_TOKEN = "fcm-token-AAA:APA91bExampleRegistrationToken";
export const START = Date.UTC(2026, 11, 21, 12, 0, 0);

const encoder = new TextEncoder();

export function b64url(bytes: ArrayBuffer | Uint8Array): string {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let binary = "";
  for (const byte of view) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
}

export function fromB64url(text: string): Uint8Array<ArrayBuffer> {
  const padded = text.replaceAll("-", "+").replaceAll("_", "/").padEnd(Math.ceil(text.length / 4) * 4, "=");
  return Uint8Array.from(atob(padded), (c) => c.charCodeAt(0));
}

function pem(label: string, der: ArrayBuffer): string {
  const body = btoa(String.fromCharCode(...new Uint8Array(der))).match(/.{1,64}/g)!.join("\n");
  return `-----BEGIN ${label}-----\n${body}\n-----END ${label}-----\n`;
}

export interface TestEnv {
  env: Env;
  sealKey: string;
  serviceAccountPublicKey: CryptoKey;
}

// RSA key generation is slow, so every test shares one service-account key.
let sharedKey: Promise<{ pair: CryptoKeyPair; pkcs8: ArrayBuffer }> | undefined;
function serviceAccountKey() {
  sharedKey ??= (async () => {
    const pair = (await crypto.subtle.generateKey(
      { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
      true,
      ["sign", "verify"],
    )) as CryptoKeyPair;
    return { pair, pkcs8: await crypto.subtle.exportKey("pkcs8", pair.privateKey) };
  })();
  return sharedKey;
}

export async function makeEnv(overrides: Partial<Env> = {}): Promise<TestEnv> {
  const sealKey = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))));
  const { pair, pkcs8 } = await serviceAccountKey();
  const serviceAccount = {
    type: "service_account",
    project_id: PROJECT_ID,
    client_email: `relay@${PROJECT_ID}.iam.gserviceaccount.test`,
    private_key: pem("PRIVATE KEY", pkcs8),
  };
  return {
    sealKey,
    serviceAccountPublicKey: pair.publicKey,
    env: {
      RELAY_ORIGIN: ORIGIN,
      SEAL_KEY: sealKey,
      FCM_SERVICE_ACCOUNT: JSON.stringify(serviceAccount),
      ...overrides,
    },
  };
}

export interface FcmCall {
  url: string;
  authorization: string | null;
  body: {
    message: {
      token: string;
      data: { p: string };
      android: { priority: string; collapse_key?: string; ttl: string };
    };
  };
}

export interface OauthCall {
  claims: Record<string, unknown>;
  signatureValid: boolean;
}

export type FcmReply = () => Response;

/** A fake Google: the OAuth token endpoint and FCM HTTP v1. Nothing here leaves the process. */
export class FakeGoogle {
  oauthCalls: OauthCall[] = [];
  fcmCalls: FcmCall[] = [];
  fcmReply: FcmReply = () => new Response(JSON.stringify({ name: "projects/p/messages/1" }), { status: 200 });
  /** Set to make the OAuth token endpoint refuse. */
  oauthReply?: FcmReply;
  expiresIn = 3600;

  constructor(private readonly publicKey: CryptoKey) {}

  fetch = async (url: string, init: RequestInit = {}): Promise<Response> => {
    const target = new URL(url);
    if (target.origin === "https://oauth2.googleapis.com" && target.pathname === "/token") {
      return this.oauth(init);
    }
    if (target.origin === "https://fcm.googleapis.com") {
      const headers = new Headers(init.headers);
      this.fcmCalls.push({
        url,
        authorization: headers.get("authorization"),
        body: JSON.parse(String(init.body)),
      });
      return this.fcmReply();
    }
    throw new Error(`unexpected network call to ${url}`);
  };

  private async oauth(init: RequestInit): Promise<Response> {
    if (this.oauthReply) return this.oauthReply();
    const form = new URLSearchParams(String(init.body));
    if (form.get("grant_type") !== "urn:ietf:params:oauth:grant-type:jwt-bearer") {
      return new Response("bad grant", { status: 400 });
    }
    const [header, payload, signature] = form.get("assertion")!.split(".");
    const signatureValid = await crypto.subtle.verify(
      "RSASSA-PKCS1-v1_5",
      this.publicKey,
      fromB64url(signature),
      encoder.encode(`${header}.${payload}`),
    );
    this.oauthCalls.push({ claims: JSON.parse(new TextDecoder().decode(fromB64url(payload))), signatureValid });
    return new Response(JSON.stringify({ access_token: `access-${this.oauthCalls.length}`, expires_in: this.expiresIn }), {
      status: 200,
    });
  }
}

export function fcmError(status: number, errorCode: string, fieldViolations?: string[], message = "x", detailCode = errorCode): FcmReply {
  const details: object[] = [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: detailCode }];
  if (fieldViolations) {
    details.push({
      "@type": "type.googleapis.com/google.rpc.BadRequest",
      fieldViolations: fieldViolations.map((field) => ({ field, description: "invalid" })),
    });
  }
  return () => new Response(JSON.stringify({ error: { code: status, status: errorCode, message, details } }), { status });
}

export interface VapidOptions {
  aud?: string;
  exp?: number;
  /** Seconds since epoch the JWT claims; defaults to one hour after START. */
  now?: number;
  alg?: string;
}

/** A fresh VAPID key pair and a function that signs a JWT with it, as a server would. */
export async function vapidHeader(options: VapidOptions = {}, signerKey?: CryptoKeyPair, advertisedKey?: CryptoKeyPair) {
  const signer =
    signerKey ?? ((await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"])) as CryptoKeyPair);
  const advertised = advertisedKey ?? signer;
  const now = options.now ?? Math.floor(START / 1000);
  const header = b64url(encoder.encode(JSON.stringify({ typ: "JWT", alg: options.alg ?? "ES256" })));
  const payload = b64url(encoder.encode(JSON.stringify({ aud: options.aud ?? ORIGIN, exp: options.exp ?? now + 12 * 3600, sub: "mailto:ops@example.test" })));
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signer.privateKey, encoder.encode(`${header}.${payload}`));
  const k = b64url(await crypto.subtle.exportKey("raw", advertised.publicKey));
  return `vapid t=${header}.${payload}.${b64url(signature)}, k=${k}`;
}

export interface PushOptions {
  body?: Uint8Array<ArrayBuffer> | string;
  headers?: Record<string, string>;
  authorization?: string | null;
}

export async function pushRequest(endpoint: string, options: PushOptions = {}): Promise<Request> {
  const headers = new Headers({ TTL: "86400", Urgency: "high", Topic: "ZIR-12", "Content-Encoding": "aes128gcm" });
  const authorization = options.authorization === undefined ? await vapidHeader() : options.authorization;
  if (authorization !== null) headers.set("Authorization", authorization);
  for (const [name, value] of Object.entries(options.headers ?? {})) headers.set(name, value);
  const body = options.body === undefined ? crypto.getRandomValues(new Uint8Array(120)) : options.body;
  return new Request(endpoint, { method: "POST", headers, body });
}

export function registerRequest(body: unknown): Request {
  return new Request(`${ORIGIN}/register`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

export function fakeBinding(allow: () => boolean): RateLimitBinding & { keys: string[] } {
  const keys: string[] = [];
  return {
    keys,
    async limit({ key }) {
      keys.push(key);
      return { success: allow() };
    },
  };
}
