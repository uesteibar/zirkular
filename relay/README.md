# Zirkular push relay

A small Cloudflare Worker that makes an Android phone look like any Web Push endpoint. The wire contract is section 3 of the ZIR-90 push design; this is its implementation.

## What it does

- The phone sends its FCM registration token to `POST /register` and gets back `{"endpoint":"<relay origin>/p/<sealed>"}`. The token is sealed inside that URL.
- A Zirkular server treats the URL as a Web Push endpoint. It sends a normal RFC 8291 (`aes128gcm`) message with RFC 8292 VAPID headers to `POST /p/<sealed>`.
- The Worker unseals the token, checks the request and forwards the encrypted body to FCM (HTTP v1) as `data.p`, base64url. The app decrypts it with its own keys.
- Answers: `201` sent, `400` malformed VAPID, `404` unknown or tampered endpoint, `413` body over 3000 bytes, `429` rate limited, `410` the device is gone (FCM `UNREGISTERED` or invalid token, so the server deletes the subscription), `502` any other FCM failure (the server retries it). The `502` body is `{"error":{"code":"upstream","message":...,"fcm":{"stage":"send"|"oauth"|"network","status":<HTTP status>,"code":"PERMISSION_DENIED","detail":"SENDER_ID_MISMATCH"}}}`: `status`, `code` and `detail` appear only when FCM or Google gave them, and never the token, the payload or FCM's own message text.
- `GET /` answers one line of plain text. Every other route answers `404`.

## Trust model

- The relay only ever sees ciphertext. It has no key to the message.
- It stores nothing: no KV, no D1, no logs of tokens, bodies or sealed ids. `wrangler.toml` turns Workers Logs off because it would record request paths.
- The sealed URL is the capability: whoever holds it can push to that one device, and only the sealing key can open it. The VAPID check is a sanity check on the request, not authentication.
- It can see which endpoint is called, when, and the body size. It sees the FCM token while forwarding it.
- Losing or changing `SEAL_KEY` invalidates every endpoint the relay handed out. Phones register again.

## Run your own relay

A self-hoster with their own Android build needs their own relay, because FCM tokens only work with the Firebase project the app was built for.

- Create a Firebase project, add the Android app and use its `google-services.json` in the build.
- Create a service-account key for the project (Project settings, Service accounts, Generate new private key). It needs the Firebase Cloud Messaging API.
- Deploy this Worker on a hostname you control, set its two secrets and build the app with `ZIRKULAR_PUSH_RELAY_URL` set to the relay origin.
- With the repo's scripts: put `ZIRKULAR_PUSH_RELAY_HOST=<hostname>` in `~/.config/zirkular/deploy.env`, `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` in `~/.config/zirkular/cloudflare-workers.env`, and the Firebase key in `~/.config/zirkular/fcm-service-account.json`. Then `cd relay && npm ci`, `just relay-deploy` and `just relay-secrets`.
- `just relay-secrets` generates `SEAL_KEY` once into `~/.config/zirkular/relay-seal.key` (mode 600). Keep a backup of it.
- Without the scripts: `wrangler deploy` with your own custom domain, `--var RELAY_ORIGIN:https://<hostname>`, then `wrangler secret put SEAL_KEY` and `wrangler secret put FCM_SERVICE_ACCOUNT`.

## Configuration

- `RELAY_ORIGIN` (var): the relay's own origin, such as `https://relay.example.com`. It is the base of every endpoint and the `aud` a VAPID JWT must carry. Never hard-coded.
- `SEAL_KEY` (secret): 32 random bytes, base64 (`openssl rand -base64 32`).
- `FCM_SERVICE_ACCOUNT` (secret): the Firebase service-account JSON. The project id comes from it.
- `RATE_LIMITER` (binding, `wrangler.toml`): Cloudflare's rate limiter, 60 requests per 60 seconds per endpoint. Its limit lives in the config, not in the env.
- `RATE_LIMIT_PER_MINUTE` (var, optional): the limit of the fallback used when there is no `RATE_LIMITER` binding. Default 60. It is a fixed window in memory, per isolate, so it is best effort.
- `FCM_BASE_URL`, `OAUTH_TOKEN_URL` (vars, optional): replace the Google URLs. For local runs against a fake only.

## Develop

- `npm ci`, then `npm run typecheck` and `npm test` (from `relay/`), or `just relay-test` from the repo root, which also runs the deploy-script tests.
- Tests inject the network, so they never call Google.
- `wrangler dev` reads secrets and vars from `relay/.dev.vars` (git-ignored). Use a free port, and `RELAY_ORIGIN=http://127.0.0.1:<port>` with the same port.
