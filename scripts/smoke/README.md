# Local full-stack smoke test (spec 13, FE item 5)

This kit runs the whole stack on one machine and walks through the offerwall / points / redemption flow in a real
browser: Keycloak login, offers and clicks, the BitLabs iframe URL, signed BitLabs postbacks, the hold release,
the phone override, a redemption with an idempotency key, cancel, approval by a second admin, a reversal, the admin
guard, i18n and the mobile layout.

It is for a **local** stack only. The scenario changes the local database directly (see "What the scenario changes in
the database") and adds `127.0.0.1` / `::1` to the BitLabs network allowlist. Never point it at a shared or production
environment.

## Files

| File | What it does |
|---|---|
| `init-local-env.sh` | Creates the git-ignored `.env` (from `.env.example`) and `keycloak/import/lottery-users-0.json` with generated local-only passwords and secrets. Never changes an existing value or users file: a `.env` you already have (for example copied from `.env.example`) only gets the missing smoke-test keys appended (and its mode set to 600), with a warning for values the run needs (BitLabs enabled, placeholder passwords). Exits with an error if either file is not git-ignored. |
| `kc-client-secret.sh` | Reads the `lottery-backend` client secret that Keycloak generated on import and writes it to `KEYCLOAK_CREDENTIALS_SECRET` in `.env`. The admin password, token and secret never appear on a command line. |
| `run-backend.sh` | Builds the backend jar from the current sources (incremental) and runs it on the host with the `local` profile against the compose database and Keycloak (Swagger stays off). `JAR=/path/to/app.jar` runs that jar without building. |
| `bitlabs-postback.cjs` | Sends one BitLabs callback signed the way BitLabs signs it (HMAC-SHA1 over the full public URL, spec 7.3). Also usable on its own. |
| `smoke.cjs` | The Playwright scenario. Uses the globally installed `playwright` package (found through `NODE_PATH` or `npm root -g`); no new dependency. |

Nothing in this folder contains a secret. All generated values live in the two git-ignored files above.

## Prerequisites

* Docker with the compose plugin, Java 21, Node.js 20+, `git`.
* `python3`, `openssl` and `curl` (used by `init-local-env.sh` and `kc-client-secret.sh`).
* The `playwright` npm package with Chromium, installed globally: `npm install -g playwright && npx playwright install
  chromium`. Node's `require()` does not look in the global npm folder by itself, so `smoke.cjs` falls back to
  `npm root -g`; if your installation lives elsewhere, run the scenario with `NODE_PATH=/path/to/node_modules`.
* Both repositories checked out next to each other: `lottery-be` and `lottery-fe`.
* Free ports: 5434 (app DB), 8080 (Keycloak), 8088 (backend), 5173 (frontend), 1025/8025 (MailHog).

## Steps

All commands start in the `lottery-be` directory unless stated otherwise.

1. **Create the local configuration** (only once):

   ```bash
   scripts/smoke/init-local-env.sh
   ```

   It creates three Keycloak users: `admin@example.com` and `admin2@example.com` (role `ADMIN`) and
   `smoke-user@example.com` (normal user). Their passwords are in `.env` (`SMOKE_*_PASSWORD`). The realm stores the
   e-mail address as the username, so you always sign in with the e-mail address.

   If you already have a `.env` (for example copied from `.env.example` as in the main README), the script keeps all
   its values and only appends the missing smoke-test keys. It warns about values the scenario needs that it does not
   change: set `BITLABS_ENABLED=true`, a `BITLABS_APP_SECRET` and real local passwords yourself, or move the old `.env`
   away and run the script again for a fully generated one.

   If `quay.io` cannot be reached from your machine, add the identical image from Docker Hub to `.env`:

   ```bash
   echo 'KEYCLOAK_IMAGE=keycloak/keycloak:26.4.7' >> .env
   ```

2. **Start the infrastructure** (database, Keycloak and its database, MailHog):

   ```bash
   docker compose up -d db keycloak-db keycloak mailhog
   ```

   Wait until `http://localhost:8080/realms/lottery/.well-known/openid-configuration` answers. On the first start
   Keycloak imports `keycloak/import/lottery-realm.json`, generates new signing keys and the `lottery-backend` client
   secret, and creates the users from `lottery-users-0.json`. The users file is read only on that first import into
   an empty Keycloak database. To import it again, run `docker compose down -v` first. The file must be readable
   by the container user (uid 1000); `init-local-env.sh` sets mode 644.

3. **Copy the generated client secret into `.env`:**

   ```bash
   scripts/smoke/kc-client-secret.sh
   ```

4. **Start the backend** (always rebuilds the jar first, so it never starts a stale one). Leave it running in its own
   terminal:

   ```bash
   scripts/smoke/run-backend.sh
   ```

   It uses `APP_PUBLIC_API_BASE_URL=http://localhost:8088` from `.env`. The postback signer signs against the same
   value, because the backend verifies the BitLabs hash over `APP_PUBLIC_API_BASE_URL` + the raw request URI.
   `init-local-env.sh` also sets `APP_CONVERSIONS_RELEASE_CRON="*/10 * * * * *"`, so the hold-release job runs every
   10 seconds (ShedLock keeps at least 30 seconds between runs) instead of every 5 minutes.

5. **Build and serve the frontend** in `lottery-fe`, on port 5173 (the only redirect URI of the `lottery-frontend`
   client):

   ```bash
   cd ../lottery-fe
   cp -n .env.example .env.local     # VITE_API_URL=http://localhost:8088, VITE_KEYCLOAK_URL=http://localhost:8080
   npm ci                             # only once
   npm run build
   npx vite preview --port 5173 --strictPort
   ```

6. **Run the scenario** in a third terminal, back in `lottery-be`:

   ```bash
   node scripts/smoke/smoke.cjs                       # output in <os temp dir>/lottery-smoke, e.g. /tmp/lottery-smoke
   SMOKE_OUT=/tmp/smoke node scripts/smoke/smoke.cjs  # or choose the output folder
   ```

   It prints one `PASS` or `FAIL` line per check, writes the same lines to `$SMOKE_OUT/smoke.log`, and saves full-page
   screenshots (`$SMOKE_OUT/NN-name.png`, device scale factor 1). `SMOKE_OUT` defaults to `lottery-smoke` in the
   operating system's temp folder (`os.tmpdir()`). The exit code is 0 only when every check passed. A
   run takes about two minutes. It can run again on the same stack: offers, reward options and transaction ids get a
   new suffix on every run, and the balance checks compare against the balance at the start of the run.

7. **Stop everything:**

   ```bash
   docker compose down        # add -v to also delete the databases (the next start imports the realm again)
   ```

## Sending a single postback by hand

```bash
# the user's pseudonymous uid is in the offerwall iframe URL (or lottery.offerwall_identities.external_uid)
node scripts/smoke/bitlabs-postback.cjs --uid <uid> --tx demo1 --type COMPLETE --usd 1.50 --val 1050 --state COMPLETED
# reversal of that credit
node scripts/smoke/bitlabs-postback.cjs --uid <uid> --tx rdemo1 --ref demo1 --type RECONCILIATION --usd -1.50
# only print the signed URL
node scripts/smoke/bitlabs-postback.cjs --uid <uid> --tx demo2 --usd 1.00 --print
```

The source address must be on the BitLabs network allowlist (`Admin → Networks → BitLabs → Allowed IPs`); the
scenario adds `127.0.0.1` and `::1` there through the admin UI. A correctly signed callback from any other address is
rejected with 403 and logged as `valid signature from non-allowlisted IP`.

## What the scenario checks

* `/actuator/health` and `/api/v1/health` are up; Swagger UI and `/v3/api-docs` answer 404 (off by default); an
  anonymous API call is 401 with the JSON error body and sets no session cookie.
* Normal user: login through the real Keycloak page; the access token has `aud` `lottery-backend`, `auth_time` and
  `azp` `lottery-frontend`; the dashboard loads without errors on the very first login; the CTA text is visible; the
  phone number can be set in the profile.
* The legacy money UI is hidden (no Wallet / Lotteries / Competitions links; those routes redirect).
* The admin pages are forbidden for the normal user: the UI sends them home, the API answers 403 `FORBIDDEN` JSON.
* Admin UI: the BitLabs allowlist edit, a GENERIC network, an offer and a reward option are created through the forms.
* Offers: the offer is listed, a click opens the tracking URL with the click id, and the `clicks` row exists.
* Offerwall: the iframe points to `web.bitlabs.ai` with the pseudonymous 22-character uid (never the user id), which
  matches `offerwall_identities`.
* BitLabs postbacks: a wrong signature is 403; a credit is applied once (the duplicate answers 200, one conversion,
  one ledger transaction, raw log `APPLIED` then `DUPLICATE`); the points page shows them as pending.
* Hold release: after `hold_until` is moved into the past, the job makes the points available.
* Phone override: an admin cannot override their own phone (403 `SELF_ACTION_FORBIDDEN`); the override of the user is
  in the audit log with the admin as actor.
* Redemption: eligible after the time shift; created in the UI with `X-Idempotency-Key`; a retry with the same key
  replays the same redemption (`X-Idempotent-Replayed: true`, still one row); the same key with another body is
  rejected; cancel returns the points; a second redemption is approved by the second admin in the admin UI and the
  user sees the voucher code.
* Reversal: a BitLabs `RECONCILIATION` callback reverses the second credit, the points are clawed back once, and the
  admin conversions list shows it.
* i18n: the language switcher turns the navbar Ukrainian and back.
* Mobile (390 × 844): dashboard, offers, points, redeem and offerwall render without horizontal scrolling; the page
  background covers the whole (long) dashboard instead of repeating with a seam.
* No API call made by the browser answered 5xx.

External pages are stubbed inside the browser (`web.bitlabs.ai`, `tracker.example.com`), so nothing leaves the
machine.

## What the scenario changes in the database

Local database only, through `docker exec lottery-db psql`:

1. `UPDATE lottery.conversions SET hold_until = now() - 1 minute` for the test user's `PENDING` conversions, so the
   hold-release job releases them now instead of after 30 days.
2. `UPDATE lottery.users SET created_at = created_at - 46 days` and the same for the user's `lottery.conversions`, so
   the redemption rules "account older than 45 days" and "half of the points older than 45 days" are met.

## What still needs the real BitLabs dashboard

This kit signs callbacks itself with the secret from `.env`. It cannot prove that the macro names and the
parameter order configured in the BitLabs dashboard (spec 7.3, `TODO(bitlabs)`) produce the same URL and hash. For
that, expose the backend through a public HTTPS tunnel, set `APP_PUBLIC_API_BASE_URL` to the tunnel URL, add the
tunnel's egress address only if BitLabs sends from it (normally BitLabs' own IPs from the seeded allowlist apply), and
run the callback tester in the BitLabs dashboard against
`https://<tunnel>/api/public/postback/bitlabs?uid=[%USER:UID%]&tx=[%TX%]&ref=[%REF%]&type=[%ACTIVITY:TYPE%]&usd=[%VALUE:USD%]&val=[%VALUE:CURRENCY%]&state=[%OFFER:TASK:STATE%]&delay=[%OFFER:DELAY:RECOMMENDED%]&offer_id=[%OFFER:ID%]`.
`GET /api/v1/admin/postbacks` must then show `APPLIED` (go-live checklist item 6).
