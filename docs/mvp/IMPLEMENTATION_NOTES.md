# Offerwall MVP — implementation notes

Decisions taken while implementing `OFFERWALL_MVP_SPEC.md` (rev 2) where the spec was ambiguous or did not fit the real
code. The API contract is unchanged by every item below.

## BE-1a (spec 13 / BE-1 items 1–5)

* 2026-12-02 — `ForwardedHeadersGuard` (4.3): besides refusing `native` with a blank / `^$` / default internal-proxies
  regex (Boot's and Tomcat's `RemoteIpValve` defaults are both compared), it also refuses
  `server.forward-headers-strategy=framework` (Spring's `ForwardedHeaderFilter` trusts X-Forwarded-* from every client,
  so it can never be safe), and when the strategy is unset it treats a detected cloud platform (Boot auto-enables
  forwarded headers on e.g. Kubernetes) as `native`. Implemented as a `@PostConstruct` component so the context fails
  before the server accepts traffic.
* 2026-12-02 — `docker-compose.yml`: the backend keeps mapping `SPRING_DATASOURCE_USERNAME/PASSWORD` from
  `POSTGRES_USER/POSTGRES_PASSWORD` (they must match the `db` container). The new `SPRING_DATASOURCE_USERNAME/PASSWORD`
  entries in `.env.example` are for running the backend outside compose.
* 2026-12-02 — Realm template (4.7): `lottery-frontend` already has the `basic` default client scope whose
  `auth_time` mapper puts `auth_time` into access tokens (Keycloak 26.4.7), so item 7 needed no change; still to be
  confirmed in the joint smoke test. The service account's empty `credentials: []` was removed too, so the guard test
  can literally reject "any `credentials` array". The audience mapper is added without a fixed `id` (Keycloak assigns
  one). The local admin lives in `keycloak/lottery-users-0.json.example` → copy to the git-ignored
  `keycloak/import/lottery-users-0.json`.
* 2026-12-02 — Not verifiable in this environment: a fresh `docker-compose up` Keycloak import (keys and
  `lottery-backend` secret generated, admin from the users file). Ops must still rotate keys/secret/admin in every
  non-local realm (go-live checklist).
* 2026-12-02 — `RoleSecurityTest` had a second root cause besides the missing `CorsConfig`: Boot's
  `TestTypeExcludeFilter` skips nested classes of test classes during component scanning, so its nested
  `TestController` was never registered (404). Slice tests with nested probe controllers now `@Import` them explicitly.
  `@ControllerSliceTest` exposes `value`/`controllers` as aliases of `@WebMvcTest#controllers`.
* 2026-12-02 — `ClockConfig` and `SecurityProperties` (`app.security`) were pulled forward from BE-1 item 7 / section 10
  because `ReauthGuard` needs them. `ReauthGuard` treats an unparseable `auth_time` like a missing one (fail closed).
* 2026-12-02 — `GlobalExceptionHandler`: the existing `MethodArgumentNotValidException` handler now keys class-level
  `ObjectError`s by object name instead of failing with a `ClassCastException` (field-error message format unchanged).
  For 5xx `ApiException`s the client message is the existing generic text and details go to the ERROR log.
  `HttpRequestMethodNotSupportedException` responses also carry an `Allow` header. Spring Security's URL-rule denials
  (filter level) keep Spring's default empty 401/403 bodies; the JSON `FORBIDDEN`/`UNAUTHORIZED` bodies apply to
  exceptions raised inside handler invocation (method security).
* 2026-12-02 — Legacy freeze (4.1/4.2): `CompetitionService.joinCompetition` calls `WalletService.spendForCompetition`
  for **every** competition, including free ones (fee 0). A literal "always" guard on the paid flag would make free
  competitions unjoinable even with `free-competitions-enabled=true`. Chosen reading: `spendForCompetition` throws
  `FeatureDisabledException("competitions")` unless the paid flag is on **or** the amount is exactly zero (a zero fee
  moves no money; negative or null amounts still require the paid flag). Free entry stays gated by
  `requireEntryEnabled`. In `submitEntry` the competition comes from the loaded entry, so `requireEntryEnabled` runs
  right after the entry lookup (before the entry status checks).
* 2026-12-02 — Test support pulled forward: `support/IntegrationTestBase` (+ `MutableClock`, which follows the system
  clock until pinned/advanced and is reset after each test) is used by `LegacyFreezeIT` and
  `GamificationClaimConcurrencyIT`. The ledger-integrity `@AfterEach` assertion and the verification-code cleanup cron
  property are left as a TODO for the stage that adds the ledger / phone hardening.
* 2026-12-02 — `claimReward` fix (4.6): `persistence/LockTimeouts` and `DbProperties` (`app.db`) were pulled forward
  from BE-1 item 7 because step 3 of 4.6 starts with `LockTimeouts.apply()`. A missing progress row still throws the
  existing `TaskProgressNotFoundException` (404), as before. `GamificationClaimConcurrencyIT` makes the race
  deterministic (the first claim holds its transaction open until `pg_stat_activity` shows the second claim waiting on
  a lock) and proves the shared task row is not locked (user B's claim completes while user A's claim transaction is
  still open; with a `join fetch` lock query it fails with a lock timeout — checked by mutation).
* 2026-12-02 — Status after BE-1a: full suite 128 tests, 7 failing — exactly the pre-existing baseline failures
  (`CompetitionEntryApprovalTest` ×4: seed uses `COMPLETED`; `UserFlowIntegrationTest` ×2 (both packages) and
  `UserProvisioningCacheTest` ×1: no DB on `localhost:5434`). `RoleSecurityTest` is fixed (3/3). Remaining BE-1 work
  (items 6–10): Liquibase 018–027 + entities/repositories/enums, `SchedulingConfig`, `WebPagingConfig`, `PgErrors`,
  `AdminAuditService` + audit-log endpoint, rate-limit infrastructure + `RateLimitProperties` and the other section-10
  properties classes, phone verification hardening / country (4.8, 4.9), ledger core and `PointsController`, and
  their tests (`LedgerSchemaIT`, `LedgerConcurrencyIT`, `PhoneVerificationIT`, `ForwardedHeaderSpoofIT`, ...).

## FE-a (spec 11, 13 / FE items 1–2) — `lottery-fe`

* 2026-12-02 — Admin routes (11.5) need modules to lazy-load, so FE-a adds placeholder pages under
  `src/pages/admin/` (each renders the shared `components/admin/AdminLayout` + `AdminNav` with an empty state). Their
  bodies, `ConversionReviewTable`, `NetworkFormModal` etc. and the admin tests are FE item 3 (stage FE-b).
* 2026-12-02 — `components/ui/Modal`: the old `maxWidth` prop (no callers) is replaced by `size: 'sm'|'md'|'lg'|'xl'`.
  It is a bottom sheet below `sm` and centred above, and only the top-most open modal reacts to Tab/Escape (module-level
  stack), so stacked modals keep their own focus trap. `ProfileEditModal` was moved onto it, because it was a hand-made
  overlay without a focus trap.
* 2026-12-02 — CSP meta (11.2): `frame-src 'self' %VITE_KEYCLOAK_URL% https://web.bitlabs.ai`. Vite substitutes the
  variable at build time. When it is unset, Vite warns and leaves the literal `%VITE_KEYCLOAK_URL%`, which browsers
  ignore as an invalid source. That is harmless today because keycloak-js runs with `checkLoginIframe: false` and no
  silent-SSO iframe. `.env.example` documents that the variable feeds the CSP.
* 2026-12-02 — i18n (11.7): every listed key exists in en/ru/ua. Keys the pages needed beyond the list were added
  under the same namespaces, with the same key set in all three locales: `nav.brand/menu/main`, `navbar.login`,
  `common.close/copy/viewAll/...`, profile form labels, `points.*` progress texts, and a new `dashboard` namespace. The
  locales test checks key-set parity for all 14 top-level namespaces (the 11 listed plus `navbar`, `dashboard` and
  `countries`) and that every ISO code has a ru country name. In ru/ua, "pts" is rendered as "б." (баллы / бали). The brand string is now the translated
  `nav.brand` instead of the hard-coded Navbar text. The existing `LanguageSwitcher` is unchanged and still offers
  EN/UA only.
* 2026-12-02 — Profile (4.8/4.9, 11.6): `PUT /users/me` includes `phoneNumber` only when it differs from the stored
  phone. Re-sending an unchanged phone would otherwise trip `REAUTH_REQUIRED` on every name edit. `REAUTH_REQUIRED`
  shows an inline re-auth block in the modal (`keycloak.login({prompt:'login'})`). A stored country that is not an
  ISO alpha-2 code (legacy free text) is treated as "not set": the select starts empty and the info card shows
  `profile.notSet`.
* 2026-12-02 — Legacy hiding (11.6): besides the listed items, these are also hidden behind
  `VITE_FEATURE_LEGACY_MONEY`: the `ProfileStats` competition-entries row, the competition/deposit items in
  `ReputationBenefits`, and the payment-method item in `VerificationStatus`, because each points to a hidden
  feature. The legacy dashboard was moved unchanged to `pages/LegacyDashboardPage.tsx`. `DashboardPage` renders it
  when the flag is on and the new points dashboard otherwise, so the legacy `/dashboard` API is never called with the
  flag off.
* 2026-12-02 — Redeem (11.6): the order of an option's disabled reason is `insufficient` (available < cost), then
  `capRemaining` (cost > min(remainingDaily, remainingWeekly)), then `notEligible`. Missing eligibility (loading or
  failed) disables the options; the backend re-checks anyway. The idempotency key is created when the confirm modal
  opens (inner component keyed per opening) and replaced after a success. `getMyRedemptions` sends no `sort`
  parameter, as written in 11.4 (the backend default order applies). The "next reward" progress targets the cheapest
  option that costs more than the available balance; with no options it targets `minRedemptionPoints`.
* 2026-12-02 — UX: the progress bars use a native `<progress>` styled with Tailwind pseudo-element variants, which
  avoids inline width styles (CLAUDE.md). The skeletons use Tailwind `motion-safe:animate-pulse` instead of the
  existing `ui/Skeleton`, so loaders respect reduced motion. New keyframes (`fade-in`, `scale-in`, `slide-up`) are
  `@theme` tokens used only through `motion-safe:`.

## FE-b (spec 11.6 admin pages, 12.4, 13 / FE items 3–4) — `lottery-fe`

* 2026-12-02 — Conversion review actions follow the 8.4 table rather than the shorter wording in 11.6:
  `UNDER_REVIEW` → Credit / Reject; `reviewRequired` **and** status `PENDING`/`APPROVED` → Apply reversal / Dismiss.
  A flagged row in any other state shows no action, because the backend would answer 409 `INVALID_CONVERSION_STATE`.
  The queue filter is one select: "Needs review" (default, `needsReview=true`), each status (`status=`), or "All"
  (neither parameter). The two parameters are never combined. The reason column shows `reviewReason`, falling back to
  `reversalReason`.
* 2026-12-02 — Admin forms show the backend detail for `VALIDATION_FAILED` (`getAdminApiErrorMessage` →
  `admin.validationFailedDetail`, "Please check the form fields: {detail}"). The price floor, margin and hold bounds
  and the network-config checks all share that one code, so only the message tells the admin what to fix (11.6
  "server errors (price floor) inline"). Every other code, and every user-facing page, keeps `getApiErrorMessage`.
* 2026-12-02 — Offers, "show `maxRewardPoints` returned by the API after save": the FE cannot compute the maximum
  (server-side `RewardCalculator` with the network margin/currency), so the success toast shows the returned value
  (`admin.offers.savedWithMax`). The table shows reward vs. maximum per row, and the edit form shows the stored
  maximum as a hint under the reward field. The create form says the maximum appears after saving.
* 2026-12-02 — Network form: the TOKEN-without-allowed-IPs message is a non-blocking hint ("client hint, server
  enforces"). The allowed-IP check does block submit: each line must be a literal IPv4 address (regex) or IPv6 address
  (validated by the WHATWG URL parser, no DNS lookup), with an optional `/prefix` (≤ 32 or ≤ 128). Margin is
  edited as a percent (`0.3` is shown as `30`, via `Math.round(f * 10000) / 100`) and sent with
  `Math.round(p * 100) / 10000` (11.1). The form leaves the GENERIC parameter names empty (spec example values are
  placeholders only) and defaults `signatureMode` to `HMAC_SHA256`. A BITLABS network sends `postbackConfig: null`.
* 2026-12-02 — Redemption options: a new option starts with `active = false`, like the column default in 022. The
  edit form shows the stored `minPointsCost` only while face value and currency are unchanged, because the floor is
  computed from them on the server. The implied rate `pointsCost / faceValue` is computed live.
* 2026-12-02 — Redemptions: the phone override only sets `verified: true`. The action appears only when
  `phoneVerified = false` (11.6), with a required reason of ≤ 500 characters. Client max lengths follow the 022 columns
  (voucher 512, reference 255, admin note 1000, rejection reason 500). Revealed voucher codes (`GET
  /admin/redemptions/{id}`) are kept only in page state. The admin status labels use new `admin.redemptions.statuses.*`
  and `admin.conversions.statuses.*` keys (Pending/Approved/…) instead of the user-facing `redemption.status.*` wording
  ("In review"/"Completed").
* 2026-12-02 — i18n: the admin pages needed keys beyond the 11.7 list (`admin.actions/edit/editItem/filterAll/
  noValue/statusActive/statusInactive/validationFailedDetail`, `admin.validation.*`, table and empty-state texts). They
  were added with identical key sets and placeholders in en/ru/ua. `locales.test.ts` now also checks that every quoted
  i18n key literal and every template-key prefix in the non-test sources exists in `en.json`. The check was confirmed
  to fail when a key is missing.
* 2026-12-02 — Build: the new translations pushed the app chunk past Vite's 500 kB advisory limit (496 → 509 kB).
  `vite.config.ts` now puts all `node_modules` into one `vendor` chunk (app chunk 181 kB, vendor 328 kB). Rollup's
  virtual `\0` helper modules go into that chunk too, so the vendor chunk never imports back from the app chunk. A
  first attempt that split React / Keycloak / i18n into separate chunks failed at runtime (`createContext` of
  undefined) and was dropped. The final build was checked in headless Chrome: the app boots and starts the Keycloak
  check-sso redirect.
* 2026-12-02 — Status after FE-b: `npx vitest run` passes 151 tests in 27 files (39 at the original baseline, 111
  after FE-a). `npx tsc -b` and `npx eslint .` are clean, and `npm run build` succeeds. Its only warning is the known
  unset `%VITE_KEYCLOAK_URL%` in `index.html` (FE-a note). Not done here: FE item 5, the joint smoke test against BE-2
  (needs the BE-2 endpoints, Keycloak and a BitLabs tunnel).

## BE-1b (spec 13 / BE-1 items 6–10)

* 2026-12-02 — Changesets 018–025 and 027 are the spec SQL (5.2–5.11) verbatim. 026 (4.9) is generated from a
  name/code table: English and Ukrainian country names plus the lower-case alpha-2 code itself (`'ua'` → `UA`),
  matched on `lower(trim(country))`; everything that is then still not `^[A-Z]{2}$` becomes `NULL`. Its header comment
  avoids quotes and semicolons (Liquibase formatted-SQL splitting).
* 2026-12-02 — `spring.jpa.hibernate.ddl-auto=validate` is set in `IntegrationTestBase` (12.3 recommendation). It
  passes for every entity, legacy tables included, so it stays on.
* 2026-12-02 — `org.postgresql:postgresql` moved from `runtimeOnly` to `implementation`: `persistence/PgErrors` reads
  the constraint name and SQL state from `PSQLException` (4.5).
* 2026-12-02 — `application.yml` gets `app.phone-verification.cleanup-cron`
  (`${APP_PHONE_VERIFICATION_CLEANUP_CRON:0 10 4 * * *}`). 4.8 step 4 names the job but section 10 has no property
  for it; ITs disable it with `-` like the other crons.
* 2026-12-02 — `PostbackSourceAllowlist` (10.3, "reloaded every 60 s and after any network save") reloads lazily: the
  first lookup after the snapshot is 60 s old reloads it, and `reload()` is public for BE-2's network-save hook. There
  is no extra scheduled job. A failed reload keeps the previous snapshot. Entries that are not literal IPs/CIDRs
  (including IPv4 octets > 255) are skipped, so `IpAddressMatcher` never does a DNS lookup.
* 2026-12-02 — Rate limiting: a `USER` policy on an anonymous request keys by the client IP. An unknown policy name in
  `@RateLimited` throws `IllegalStateException` (a programming error; the controller tests catch it). The send
  endpoint has no in-memory bucket, because 4.8 step 4 makes its caps durable; confirm has `@RateLimited("otp-confirm")`.
* 2026-12-02 — Phone verification (4.8):
  * Pre-existing bug fixed: the old confirm incremented `attempts` and then threw inside the same `@Transactional`, so
    the increment was rolled back and wrong guesses were never counted. Confirm now uses
    `noRollbackFor = InvalidVerificationCodeException.class`, so attempt counts and consumption are committed.
  * The phone binding insert uses `INSERT ... ON CONFLICT (phone_e164) WHERE released_at IS NULL DO NOTHING` and then
    re-reads the winner. A unique violation would abort the surrounding PostgreSQL transaction.
  * Sends are serialized per user by the profile row lock, and per number by
    `pg_advisory_xact_lock(hashtextextended('phone-send:'||phone, 0))`, so concurrent sends cannot slip past the
    durable caps.
  * `smsService.sendSms` still runs inside the send transaction (P0 has only the mock and disabled senders). A real
    provider (Q1) should move it to after-commit.
  * The masked phone always uses 5 stars (`+380*****67`), so the mask does not reveal the number's length.
  * Missing users in the verification and override flows now throw the existing `UserNotFoundException` (404).
  * The legacy `PhoneVerificationDto` / `PhoneVerificationRequest` DTOs are kept: the (already failing, DB-less)
    `UserFlowIntegrationTest`s still reference them. The deleted endpoint, services and test are listed in 4.8 step 5.
  * A phone change (`PUT /api/v1/users/me`) goes through `ReauthGuard`. Re-submitting the same number in another
    format only stores the normalized E.164 form and keeps the verification.
* 2026-12-02 — Country (4.9): `UserUpdateRequest.country` accepts blank as well as `^[A-Z]{2}$`. Blank clears the
  country (stored as `NULL`), which matches the old "blank means none" behaviour of the profile form.
* 2026-12-02 — Ledger pre-checks (6.3): `LedgerServiceImpl` rejects a posting that would make PENDING, AVAILABLE or
  RESERVED negative, or DEBT positive, with `InsufficientPointsException`. A posting that touches AVAILABLE or DEBT and
  would leave debt together with a positive AVAILABLE (I4) throws `LedgerInvariantViolationException` (500).
  The builder's own checks (L6 `ACCOUNT_RESTRICTED` / `INSUFFICIENT_POINTS`, L7 `USER_HAS_DEBT`) run first.
* 2026-12-02 — `ForwardedHeaderSpoofIT`: BE-1 has no postback endpoint, so the IT calls a test-only probe under
  `/api/public/test-probe/client-ip` (nested in the IT and `@Import`ed). The probe returns `request.getRemoteAddr()`
  and the allowlist decision. Both required configurations keep `127.0.0.1` (not allowlisted) despite a spoofed
  `X-Forwarded-For: 18.199.243.90`. A third, positive-control context trusts `127\.0\.0\.1` as a proxy and shows the
  forwarded IP is used, which proves the scenarios can fail. TODO(BE-2): replace the probe call with a signed BitLabs
  postback and assert 403 `REJECTED_IP`.
* 2026-12-02 — `LedgerConcurrencyIT` builds the debt-300 state through the real ledger operations (L1, L2, L6, L4 on
  repository-saved conversions and redemptions), because BE-1 has no postback or redemption services yet. It repeats
  the concurrent L2 / L8 race 5 times.
* 2026-12-02 — Status after BE-1b: the full suite runs 282 tests with 7 failures. These are exactly the pre-existing
  baseline failures (`CompetitionEntryApprovalTest` ×4, `UserFlowIntegrationTest` ×2, `UserProvisioningCacheTest` ×1;
  causes as in BE-1a). `VerificationCodeServiceTest` was deleted with its service (4.8 step 5).
  * Boot check: the jar was started against an empty local PostgreSQL on 5434 with only `SPRING_DATASOURCE_PASSWORD`
    set. Liquibase applied 018–027 (14 changesets), `/actuator/health` returned `UP` and `/api/v1/points/balance`
    returned 401.
  * Not verified here: a fresh Keycloak import (no Keycloak run in this environment, unchanged since BE-1a).
