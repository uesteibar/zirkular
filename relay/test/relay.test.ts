import { afterEach, describe, expect, it, vi } from "vitest";
import { createRelay } from "../src/relay";
import type { Env } from "../src/env";
import {
  FCM_TOKEN,
  FakeGoogle,
  ORIGIN,
  PROJECT_ID,
  START,
  b64url,
  fakeBinding,
  fcmError,
  fromB64url,
  makeEnv,
  pushRequest,
  registerRequest,
  vapidHeader,
} from "./helpers";

// RFC 8291 appendix A: the aes128gcm body for "When I grow up, I want to be a watermelon".
const RFC8291_BODY =
  "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN";

async function setup(overrides: Partial<Env> = {}) {
  const { env, serviceAccountPublicKey } = await makeEnv(overrides);
  const google = new FakeGoogle(serviceAccountPublicKey);
  let now = START;
  const relay = createRelay({ fetch: google.fetch, now: () => now });
  return {
    env,
    google,
    advance: (ms: number) => (now += ms),
    call: (request: Request) => relay(request, env),
    async register(token = FCM_TOKEN): Promise<string> {
      const response = await relay(registerRequest({ token }), env);
      expect(response.status).toBe(200);
      return ((await response.json()) as { endpoint: string }).endpoint;
    },
  };
}

describe("routes", () => {
  it("describes itself on GET / and answers 404 everywhere else", async () => {
    const { call, env } = await setup();
    const root = await call(new Request(`${ORIGIN}/`));
    expect(root.status).toBe(200);
    expect(root.headers.get("content-type")).toContain("text/plain");
    const text = await root.text();
    expect(text.trim().split("\n")).toHaveLength(1);
    expect(text).not.toContain(env.SEAL_KEY);

    for (const [method, path] of [
      ["GET", "/nope"],
      ["GET", "/register"],
      ["POST", "/"],
      ["GET", "/p/abc"],
      ["POST", "/p/"],
    ]) {
      expect((await call(new Request(`${ORIGIN}${path}`, { method }))).status, `${method} ${path}`).toBe(404);
    }
  });
});

describe("register and send", () => {
  it("round trips: the sealed endpoint forwards the ciphertext to FCM", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    expect(endpoint.startsWith(`${ORIGIN}/p/`)).toBe(true);
    expect(endpoint).not.toContain(FCM_TOKEN);
    expect(await register()).not.toBe(endpoint);

    const ciphertext = crypto.getRandomValues(new Uint8Array(200));
    const response = await call(await pushRequest(endpoint, { body: ciphertext }));
    expect(response.status).toBe(201);

    expect(google.fcmCalls).toHaveLength(1);
    const [fcm] = google.fcmCalls;
    expect(fcm.url).toBe(`https://fcm.googleapis.com/v1/projects/${PROJECT_ID}/messages:send`);
    expect(fcm.authorization).toBe("Bearer access-1");
    expect(fcm.body).toEqual({
      message: {
        token: FCM_TOKEN,
        data: { p: b64url(ciphertext) },
        android: { priority: "HIGH", collapse_key: "ZIR-12", ttl: "86400s" },
      },
    });
  });

  it("maps Urgency, Topic and TTL onto the FCM message", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    await call(await pushRequest(endpoint, { headers: { Urgency: "normal", Topic: "ZIR-7", TTL: "60" } }));
    await call(await pushRequest(endpoint, { headers: { Topic: "" } }));
    expect(google.fcmCalls.map((c) => c.body.message.android)).toEqual([
      { priority: "NORMAL", collapse_key: "ZIR-7", ttl: "60s" },
      { priority: "HIGH", ttl: "86400s" },
    ]);
  });

  it("passes an RFC 8291 body through byte for byte", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    const body = fromB64url(RFC8291_BODY);
    expect((await call(await pushRequest(endpoint, { body }))).status).toBe(201);
    expect(google.fcmCalls[0].body.message.data.p).toBe(RFC8291_BODY);
    expect(fromB64url(google.fcmCalls[0].body.message.data.p)).toEqual(body);
  });

  it.each([
    ["missing", {}],
    ["not a string", { token: 7 }],
    ["empty", { token: "" }],
    ["not JSON", "token=abc"],
  ])("register refuses a %s token with 400", async (_name, body) => {
    const { call } = await setup();
    expect((await call(registerRequest(body))).status).toBe(400);
  });

  it("register refuses a body over 4096 bytes with 413", async () => {
    const { call } = await setup();
    expect((await call(registerRequest({ token: "x".repeat(4100) }))).status).toBe(413);
  });
});

describe("the seal", () => {
  it("answers 404 for a tampered, foreign or garbled endpoint, and never calls FCM", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    const sealed = endpoint.slice(`${ORIGIN}/p/`.length);
    const flipped = sealed.slice(0, -2) + (sealed.at(-2) === "A" ? "B" : "A") + sealed.at(-1);

    const foreign = await setup();
    const foreignEndpoint = await foreign.register();

    for (const target of [
      `${ORIGIN}/p/${flipped}`,
      `${ORIGIN}/p/${sealed.slice(0, 10)}`,
      `${ORIGIN}/p/not*base64`,
      `${ORIGIN}/p/${"A".repeat(40)}`,
      foreignEndpoint,
    ]) {
      expect((await call(await pushRequest(target))).status, target).toBe(404);
    }
    expect(google.fcmCalls).toHaveLength(0);
  });
});

describe("VAPID", () => {
  const nowSeconds = Math.floor(START / 1000);

  it.each([
    ["no Authorization header", async () => null],
    ["another scheme", async () => "Bearer abc"],
    ["a JWT that is not three parts", async () => "vapid t=abc.def, k=AAAA"],
    ["no k", async () => (await vapidHeader()).replace(/, k=.*/, "")],
    ["a signature by another key", async () => vapidHeader({}, undefined, await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]) as CryptoKeyPair)],
    ["an expired JWT", async () => vapidHeader({ exp: nowSeconds - 1 })],
    ["an exp more than 24 h ahead", async () => vapidHeader({ exp: nowSeconds + 24 * 3600 + 60 })],
    ["another audience", async () => vapidHeader({ aud: "https://elsewhere.example.test" })],
    ["a relay origin with a path", async () => vapidHeader({ aud: `${ORIGIN}/p` })],
    ["another algorithm", async () => vapidHeader({ alg: "none" })],
  ])("answers 400 for %s", async (_name, make) => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    const response = await call(await pushRequest(endpoint, { authorization: await make() }));
    expect(response.status).toBe(400);
    expect(google.fcmCalls).toHaveLength(0);
  });

  it("accepts an exp exactly 24 h ahead", async () => {
    const { call, register } = await setup();
    const endpoint = await register();
    const authorization = await vapidHeader({ exp: nowSeconds + 24 * 3600 });
    expect((await call(await pushRequest(endpoint, { authorization }))).status).toBe(201);
  });

  it("takes the audience from RELAY_ORIGIN, not from a constant", async () => {
    const other = "https://push.selfhost.example.test";
    const { call, register } = await setup({ RELAY_ORIGIN: `${other}/` });
    const endpoint = await register();
    expect(endpoint.startsWith(`${other}/p/`)).toBe(true);
    const good = await call(await pushRequest(endpoint, { authorization: await vapidHeader({ aud: other }) }));
    expect(good.status).toBe(201);
    const bad = await call(await pushRequest(endpoint, { authorization: await vapidHeader({ aud: ORIGIN }) }));
    expect(bad.status).toBe(400);
  });
});

describe("limits", () => {
  it("answers 413 above 3000 bytes, by the body or by Content-Length, and takes exactly 3000", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    expect((await call(await pushRequest(endpoint, { body: new Uint8Array(3073) }))).status).toBe(413);
    const lying = await pushRequest(endpoint, { body: new Uint8Array(10), headers: { "Content-Length": "3073" } });
    expect((await call(lying)).status).toBe(413);
    expect(google.fcmCalls).toHaveLength(0);
    expect((await call(await pushRequest(endpoint, { body: new Uint8Array(3000) }))).status).toBe(201);
  });

  it("answers 400 for an empty body", async () => {
    const { call, register } = await setup();
    const endpoint = await register();
    expect((await call(await pushRequest(endpoint, { body: new Uint8Array(0) }))).status).toBe(400);
  });

  it("limits each endpoint to the configured count per minute, then lets it through again", async () => {
    const { call, register, google, advance } = await setup({ RATE_LIMIT_PER_MINUTE: "3" });
    const busy = await register();
    const quiet = await register("another-token");
    for (let i = 0; i < 3; i++) expect((await call(await pushRequest(busy))).status).toBe(201);
    const limited = await call(await pushRequest(busy));
    expect(limited.status).toBe(429);
    expect(limited.headers.get("retry-after")).toBe("60");
    expect(google.fcmCalls).toHaveLength(3);
    expect((await call(await pushRequest(quiet))).status).toBe(201);

    advance(61_000);
    expect((await call(await pushRequest(busy))).status).toBe(201);
  });

  it("defaults to 60 per minute", async () => {
    const { call, register } = await setup();
    const endpoint = await register();
    for (let i = 0; i < 60; i++) expect((await call(await pushRequest(endpoint))).status).toBe(201);
    expect((await call(await pushRequest(endpoint))).status).toBe(429);
  });

  it("uses Cloudflare's rate-limiting binding when there is one", async () => {
    const binding = fakeBinding(() => false);
    const { call, register, google } = await setup({ RATE_LIMITER: binding });
    const endpoint = await register();
    expect((await call(await pushRequest(endpoint))).status).toBe(429);
    expect(binding.keys).toHaveLength(1);
    expect(endpoint).not.toContain(binding.keys[0]);
    expect(google.fcmCalls).toHaveLength(0);
  });
});

describe("FCM answers", () => {
  it.each([
    ["UNREGISTERED", fcmError(404, "UNREGISTERED"), 410],
    ["INVALID_ARGUMENT on the token", fcmError(400, "INVALID_ARGUMENT", ["message.token"]), 410],
    ["INVALID_ARGUMENT saying the registration token is invalid", fcmError(400, "INVALID_ARGUMENT", undefined, "The registration token is not a valid FCM registration token"), 410],
    ["INVALID_ARGUMENT on something else", fcmError(400, "INVALID_ARGUMENT", ["message.data"]), 502],
    ["an internal error", fcmError(500, "INTERNAL"), 502],
    ["a quota error", fcmError(429, "QUOTA_EXCEEDED"), 502],
    ["a reply that is not JSON", () => new Response("<html>", { status: 502 }), 502],
  ])("maps %s to %i", async (_name, reply, expected) => {
    const { call, register, google } = await setup();
    google.fcmReply = reply;
    const endpoint = await register();
    expect((await call(await pushRequest(endpoint))).status).toBe(expected);
  });

  it.each([
    ["a missing role", fcmError(403, "PERMISSION_DENIED", undefined, "Caller lacks cloudmessaging.messages.create", "SENDER_ID_MISMATCH"), { stage: "send", status: 403, code: "PERMISSION_DENIED", detail: "SENDER_ID_MISMATCH" }],
    ["a quota error", fcmError(429, "RESOURCE_EXHAUSTED", undefined, "x", "QUOTA_EXCEEDED"), { stage: "send", status: 429, code: "RESOURCE_EXHAUSTED", detail: "QUOTA_EXCEEDED" }],
    ["an internal error", fcmError(500, "INTERNAL"), { stage: "send", status: 500, code: "INTERNAL", detail: "INTERNAL" }],
    ["a reply that is not JSON", () => new Response("<html>", { status: 502 }), { stage: "send", status: 502 }],
    ["codes with odd characters", fcmError(403, "PERMISSION DENIED\n<b>", undefined, "x", "x".repeat(65)), { stage: "send", status: 403 }],
  ])("tells the server why FCM refused: %s", async (_name, reply, fcm) => {
    const { call, register, google } = await setup();
    google.fcmReply = reply;
    const response = await call(await pushRequest(await register()));
    const text = await response.text();
    expect(response.status).toBe(502);
    expect(JSON.parse(text).error).toMatchObject({ code: "upstream", fcm });
    expect(JSON.parse(text).error.fcm).toEqual(fcm);
    expect(text).not.toContain(FCM_TOKEN);
    expect(text).not.toContain("Caller lacks");
  });

  it("says in the message which refusal it was", async () => {
    const { call, register, google } = await setup();
    google.fcmReply = fcmError(403, "PERMISSION_DENIED");
    const body = await (await call(await pushRequest(await register()))).json();
    expect(body.error.message).toBe("FCM did not accept the message (403 PERMISSION_DENIED). Retry later.");
  });

  it("names the network stage when the fetch to FCM throws", async () => {
    const { call, register, google } = await setup();
    google.fcmReply = () => {
      throw new Error("connection reset by 10.0.0.1");
    };
    const response = await call(await pushRequest(await register()));
    const text = await response.text();
    expect(response.status).toBe(502);
    expect(JSON.parse(text).error.fcm).toEqual({ stage: "network" });
    expect(text).not.toContain("10.0.0.1");
  });

  it("answers 502 when Google refuses the service account, and asks again next time", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    google.oauthReply = () =>
      new Response(JSON.stringify({ error: "invalid_grant", error_description: "Invalid JWT Signature for key abc" }), { status: 400 });
    const refused = await call(await pushRequest(endpoint));
    const text = await refused.text();
    expect(refused.status).toBe(502);
    expect(JSON.parse(text).error.fcm).toEqual({ stage: "oauth", status: 400, code: "invalid_grant" });
    expect(text).not.toContain("Invalid JWT");
    google.oauthReply = undefined;
    expect((await call(await pushRequest(endpoint))).status).toBe(201);
    expect(google.oauthCalls).toHaveLength(1);
    expect(google.fcmCalls).toHaveLength(1);
  });

  it("forgets the access token when FCM answers 401, and asks again next time", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    google.fcmReply = () => new Response("{}", { status: 401 });
    expect((await call(await pushRequest(endpoint))).status).toBe(502);
    google.fcmReply = () => new Response("{}", { status: 200 });
    expect((await call(await pushRequest(endpoint))).status).toBe(201);
    expect(google.oauthCalls).toHaveLength(2);
  });
});

describe("OAuth access token", () => {
  it("signs an RS256 assertion for the messaging scope with the service account", async () => {
    const { call, register, google, env } = await setup();
    await call(await pushRequest(await register()));
    expect(google.oauthCalls).toHaveLength(1);
    const [oauth] = google.oauthCalls;
    expect(oauth.signatureValid).toBe(true);
    expect(oauth.claims).toMatchObject({
      iss: JSON.parse(env.FCM_SERVICE_ACCOUNT).client_email,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: "https://oauth2.googleapis.com/token",
    });
  });

  it("reuses the token until a minute before it expires", async () => {
    const { call, register, google, advance } = await setup();
    const endpoint = await register();
    await call(await pushRequest(endpoint));
    advance(3_539_000);
    await call(await pushRequest(endpoint));
    expect(google.oauthCalls).toHaveLength(1);
    expect(google.fcmCalls.map((c) => c.authorization)).toEqual(["Bearer access-1", "Bearer access-1"]);

    advance(2_000);
    await call(await pushRequest(endpoint));
    expect(google.oauthCalls).toHaveLength(2);
    expect(google.fcmCalls[2].authorization).toBe("Bearer access-2");
  });

  it("asks Google once for requests that arrive together", async () => {
    const { call, register, google } = await setup();
    const endpoint = await register();
    const responses = await Promise.all([1, 2, 3].map(async () => call(await pushRequest(endpoint))));
    expect(responses.map((r) => r.status)).toEqual([201, 201, 201]);
    expect(google.oauthCalls).toHaveLength(1);
  });
});

describe("privacy", () => {
  afterEach(() => vi.restoreAllMocks());

  it("writes nothing to the console, on success or failure", async () => {
    const spies = (["log", "info", "warn", "error", "debug"] as const).map((level) => vi.spyOn(console, level));
    const { call, register, google } = await setup();
    const endpoint = await register();
    await call(await pushRequest(endpoint));
    google.fcmReply = fcmError(404, "UNREGISTERED");
    await call(await pushRequest(endpoint));
    await call(await pushRequest(endpoint, { authorization: null }));
    await call(await pushRequest(`${endpoint}x`));
    for (const spy of spies) expect(spy).not.toHaveBeenCalled();
  });
});
