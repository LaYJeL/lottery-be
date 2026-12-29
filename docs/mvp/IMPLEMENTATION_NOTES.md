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

## FE-fix (review findings on FE-a/FE-b) — `lottery-fe`

* 2026-12-03 — No contract change: the review found the FE matching the implemented BE (paths, methods, fields,
  enums, paging), so no FE type or service was changed to follow the BE.
* 2026-12-03 — Network failure and idempotency (8.1, 11.6): Chrome and Edge reject a dropped connection with
  `TypeError('Failed to fetch')`, and `authenticatedFetch` turned that into the maintenance page, which unmounted
  `RedeemConfirmModal` and lost its key. A request that carries `X-Idempotency-Key` (today only
  `POST /redemptions`) now rethrows without maintenance mode, so the modal shows its inline error and the retry
  reuses the key. Other requests keep the legacy behaviour, and 503 still triggers maintenance on every request, as
  2.12 and 11.4 require. `newIdempotencyKey` falls back to a `crypto.getRandomValues` UUID v4 when
  `crypto.randomUUID` is missing (insecure context such as plain http on a LAN host).
* 2026-12-03 — Admin queues (redemptions, conversions): when an action empties the last page after page 0, the
  refresh returns `content: []` with a lower `totalPages`. `hooks/usePageClamp` then moves to the last page and shows a
  loader rather than the empty state. Decision buttons are disabled while the list reloads. `useApiQuery` is
  unchanged and still keeps the previous data, so other pages do not flash a skeleton on paging. After a refresh
  removes the row button that opened a dialog, focus moves to the page heading: the `PageHeader` `h1` has
  `tabIndex=-1` and `data-focus-fallback`. `Modal` uses the same fallback when the opener is already disconnected on
  close. It saves body `overflow` once per modal stack, so stacked modals may close in any order.
* 2026-12-03 — Network form bounds: the server range (`app.points.min-margin`/`max-margin`, `min-hold-days`, max 180)
  is config, and no endpoint exposes it. The form shows the documented defaults (20–50 %, 7–180 days) as field
  hints. The client checks stay looser (0 to under 100 %, 1–180 days), and the server decides with
  `VALIDATION_FAILED`.
* 2026-12-03 — Smaller fixes:
  * `LanguageSwitcher` takes `variant: 'floating' | 'inline'` (Tailwind classes) instead of the `style` override the
    Navbar passed.
  * The points dashboard shows an `ErrorState` with retry when `GET /users/me` fails.
  * Secondary dates and ids use `text-slate-400` for 4.5:1 contrast.
  * The new forms' placeholders come from i18n: `profile.phonePlaceholder`, `profile.codePlaceholder`,
    `admin.urlPlaceholder`, `admin.offers.countriesPlaceholder`, `admin.networks.signatureParamPlaceholder`, plus
    `admin.networks.marginHint` and `holdDaysHint`, in en/ru/ua.
* 2026-12-03 — Not changed: `/status` (`HomePage`) still shows the legacy hard-coded hero copy ("BIG WIN LOTTERY").
  11.5 lists `/status` as unchanged and the page has no nav link, so neutral i18n copy is left for a follow-up. The
  hard-coded placeholders in the legacy wallet, competition and task modals are also untouched (legacy code).
* 2026-12-03 — Status after FE-fix: `npx vitest run` passes 162 tests in 28 files. `npx tsc -b` and `npx eslint .` are
  clean, and `npm run build` succeeds with only the known `%VITE_KEYCLOAK_URL%` warning. FE item 5 (joint smoke test
  against the BE with Keycloak and a BitLabs tunnel) is still not done.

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

## BE-2a (spec 13 / BE-2 items 1–4)

* 2026-12-02 — Network admin (9.2): a duplicate `secretRef` is rejected with 400 `VALIDATION_FAILED` (the spec says
  only "rejected"); a duplicate `code` is 409 `NETWORK_ALREADY_EXISTS`. Both are checked before the insert and mapped
  from `uk_advertiser_networks_*` on a race. `platformMargin` and `maxPayoutPerConversion` are normalized to scale 4
  (`HALF_UP`) before the bounds checks; `maxPayoutPerConversion` must also fit `DECIMAL(19,4)`.
  * Extra GENERIC config rules (to keep the adapter unambiguous): with a `statusParam`, `approvedValues` must not be
    empty; status values are 1–64 characters and the three lists are pairwise disjoint (case-insensitive); `null`
    lists are stored as empty lists.
  * `PostbackSourceAllowlist.reload()` runs after commit (transaction synchronization), or immediately when no
    transaction is active, so a rolled-back save never changes the allowlist.
  * `stats` is one grouped query over conversions with `created_at` in the last 90 days (`Clock`), rate scale 4.
* 2026-12-02 — Offers and clicks: optional offer fields default as documented on `CreateOfferRequest`
  (`maxConversionsPerClick` 1, `active` true, `sortOrder` 0). The admin list shows `maxRewardPoints = 0` when the
  network's currency was later removed from `app.points.points-per-unit` (instead of failing the whole page). The click
  id comes from `Click`'s `@PrePersist` (Hibernate calls it before the assigned-id check); `GenericPostbackIT` covers
  it through the real click endpoint.
* 2026-12-02 — `@RateLimited` is already on the new controllers (offers/providers `read`, click `click`, offerwall URL
  `offerwall`, postback `postback`), as listed in 9.2/10.3. Item 7 of BE-2 (the remaining annotations) stays in BE-2b.
* 2026-12-02 — Offerwall identity (7.4): the insert is `ON CONFLICT DO NOTHING` **without** a conflict target. With
  `ON CONFLICT (user_id, network_id)` a collision on `uk_offerwall_identities_uid` would abort the transaction and the
  spec's "retry once" could not run. The follow-up `SELECT` decides: the user's row (own or a concurrent winner) is
  returned; no row means a uid collision, and the insert is retried once with a new value.
  * The provider id is the constant `bitlabs`. It is listed only when `app.offerwall.bitlabs.enabled`, a non-blank
    app token, and a network with `network-code` that is `BITLABS` and `active` all hold; otherwise
    `GET /offerwall/{provider}` is 404 `OFFERWALL_UNAVAILABLE`.
* 2026-12-02 — Strict query parsing (7.2): percent-decoding is lenient (a `%` that does not start a valid `%XX` escape
  stays literal), and the "unreplaced macro" rule is checked on the raw **and** the decoded value, because e.g.
  `[%ACTIVITY:TYPE%]` contains the valid escape `%AC`.
* 2026-12-02 — BitLabs adapter (7.3):
  * A CREDIT without `uid` is `INVALID_REQUEST` (the table makes `uid` required for CREDIT). A present but malformed
    uid (not `^[A-Za-z0-9]{22}$`) resolves to `UNKNOWN_USER`, like an unknown one.
  * `payoutCurrency` is always `USD` for BitLabs (the amount is the `usd` parameter), not `network.payoutCurrency`.
  * `raw_type` keeps the `type` value as received (≤ 32 characters); kinds are decided on the upper-cased value.
* 2026-12-02 — GENERIC adapter (7.5): an approval with payout `0` is `IGNORE` ("zero payout", as for BitLabs K2); an
  approval with a negative payout is `INVALID_REQUEST` (`ck_conversions_payout`). With HMAC, a signature parameter
  inside the signed part counts as a duplicate (the final one is outside it). A missing or unknown status (when a
  `statusParam` is configured) is `IGNORE` ("unknown status", WARN). A GENERIC network without `postback_config`
  (impossible through the admin API) fails signature verification (403).
* 2026-12-02 — Raw log (7.6 step 7): rows for outcomes decided before parsing (steps 3, 4, 6, 8, 9) are inserted with
  their final status (no `RECEIVED` row plus update). `signature_valid` is stored as `NULL` when it was not computed
  (steps 3, 4, 6); the full/sampled rule treats it as `false`, as specified. `postback.rejected` also counts
  `reason=method` and `reason=config_error`. `IGNORE`/`NEEDS_REVIEW` rows keep `event_kind` and `provider_event_key`
  but `conversion_ref = NULL` (they belong to no conversion). A `DUPLICATE` row records the existing conversion id.
  `error_message` of an `APPLIED` row is `NULL` except for "reconciliation amount mismatch" and "reinstatement while
  quarantined".
* 2026-12-02 — Apply transaction (7.6.1): the advisory-lock keys are built in Java (`networkId + ":" + ref`,
  `"offer-user:" + offerId + ":" + userId`) and passed to `hashtextextended(?, 0)`: the same text as the SQL
  concatenation. When several review triggers apply, the first one in the spec's order is stored. A credit whose
  earlier events net to ≤ 0 becomes `REVERSED` without `review_required` even if some earlier event did not match,
  because `ck_conversions_review` allows the flag only on `PENDING`/`APPROVED` (logged as ERROR).
  `PostbackService.handle` never throws: any unexpected failure is `INTERNAL_ERROR` (500).
* 2026-12-02 — State resolver (7.6.2):
  * Step 5 on a `REVERSED` conversion: the same CHECK forbids the flag, so the resolver logs ERROR and continues with
    the matching events only.
  * A reinstatement (L5) also clears `approved_at`, `release_attempts`, `next_release_attempt_at` and
    `last_release_error` (the row keeps only current-cycle values; the history and the ledger keep the past). A
    quarantined reinstatement (`UNDER_REVIEW`) keeps the reversal fields until the admin decision (BE-2b).
  * `resolve(...)` has an overload with `(note, triggeringEventId)` for the admin review actions of BE-2b.
* 2026-12-02 — Tests:
  * `BitLabsPostbackIT` releases a conversion with a test helper that mirrors one item of the hold-release job (lock,
    re-check, L2, `APPROVED`, history), marked `TODO(BE-2b)`. The assertion "a flagged conversion is not released by
    the job" needs the job and is left to BE-2b.
  * `GenericPostbackIT` creates networks with random codes and secret refs through the admin API and registers their
    secrets in `NetworksProperties.secrets` at runtime, so it shares the cached IT context.
  * The `REJECTED_IP` sampled-row test advances the clock by 3 h to get a fresh per-minute sampling budget.
  * `ForwardedHeaderSpoofIT` now also sends a correctly signed BitLabs postback from `127.0.0.1` with spoofed
    forwarding headers and asserts 403 `REJECTED_IP` with `signature_valid = true` (its context gets a BitLabs secret
    and `public-base-url=http://localhost`). The probe checks stay.
* 2026-12-02 — Status after BE-2a: the full suite runs 558 tests with 7 failures, exactly the pre-existing baseline
  (`CompetitionEntryApprovalTest` ×4, `UserFlowIntegrationTest` ×2, `UserProvisioningCacheTest` ×1). New ITs:
  `OfferwallIdentityIT`, `BitLabsPostbackIT` (incl. 20 parallel identical callbacks → one conversion, one L1),
  `ConversionEventOrderingIT` (concurrent CREDIT/REVERSAL ×20) and `GenericPostbackIT`; the ledger integrity check
  is clean after each test. Still open for BE-2b: hold release and re-match jobs, `GET /points/conversions`, admin
  conversions/review/postbacks, idempotency and redemption, the remaining `@RateLimited` annotations.

## BE-2b (spec 13 / BE-2 items 5–8)

* 2026-12-02 — JPA auditing (`created_at` / `modified_at` of every `Auditable` entity) now takes its time from the
  application `Clock` (`DateTimeProvider` bean in `JpaAuditingConfig`). Without it, the redemption caps / matured-credit
  windows and the 90-day network stats would compare DB timestamps from the system clock with `Instant.now(clock)`,
  which breaks with the ITs' `MutableClock`. Production behaviour is unchanged (the `Clock` bean is the system UTC
  clock). Slices that import `JpaAuditingConfig` without `ClockConfig` (`TransactionRepositoryTest`'s
  `@DataJpaTest`) fall back to `Clock.systemUTC()`.
* 2026-12-02 — Hold release (7.8): the keyset query binds `lastHoldUntil` / `lastId` as text cast to
  `timestamptz` / `uuid`, so the first page can start at `'-infinity'` exactly as written. A failure while recording
  a failed attempt is logged and the item is retried on the next run; nothing is thrown out of `releaseDue`. Release
  ledger description: "Hold released"; history reason: "hold released".
* 2026-12-02 — Re-match (7.6.3): references are processed one transaction each (`LockTimeouts` → advisory lock →
  `resolve`); a failing reference is logged and counted, never thrown. The gauge `postback.unmatched_events` is a
  `MultiGauge` tagged `network=<code>`, refreshed at the end of every sweep.
* 2026-12-02 — Admin review (8.4) `CREDIT` resets the release bookkeeping (`release_attempts`,
  `next_release_attempt_at`, `last_release_error`, `approved_at`) like a reinstatement and clears `review_reason`
  unless the events still mismatch. When the net of the events is ≤ 0, `reversal_reason` is the admin note.
  `APPLY_REVERSAL` stores the admin note as `reversal_reason` (the resolver's `note` argument).
* 2026-12-03 — Idempotency (8.1): `created_at` / `expires_at` come from the application `Clock` (not SQL `now()`), so
  TTL and in-progress staleness follow the ITs' `MutableClock`. The claim is "delete the expired row → `INSERT … ON
  CONFLICT DO NOTHING` → read the existing row"; when the conflicting row disappears between the insert and the read
  (released or purged concurrently) the claim is retried once, and a second miss answers 409
  `IDEMPOTENCY_IN_PROGRESS`. A response body that cannot be stored or replayed (or a missing SHA-256 provider) raises
  the new `IdempotencyStoreException` (500 `INTERNAL_ERROR`). Key format is validated in code (8–128 of
  `[A-Za-z0-9_-]`, 400 `IDEMPOTENCY_KEY_REQUIRED`); re-auth is checked before the key, so a stale token neither
  validates nor consumes it.
* 2026-12-03 — Eligibility (8.2 step 4): `GET /redemptions/eligibility` lists all failing rules in rule order, with
  `HAS_DEBT` right after `ACCOUNT_RESTRICTED`. On create, debt is not a separate eligibility step: the L6 builder
  refuses it on the locked DEBT balance and maps it to 403 `ACCOUNT_RESTRICTED` (as 8.2 says for L6). The daily/weekly
  cap windows are rolling: `created_at >= now − 24 h` / `now − 7 d` over `PENDING` + `APPROVED` redemptions.
* 2026-12-03 — Admin redemptions (8.3, 9.2): the approve/reject responses return the voucher masked like the list
  (`****` + last 4); the full code is only returned by `GET /admin/redemptions/{id}`, which writes a `VOUCHER_VIEW`
  audit row (before/after `null`) when a code exists. `AdminRedemptionDto.userPhone` is the stored E.164 phone in full
  (admin-only). The approve re-check of the user (account status, phone) reads the same `AdminUserStatsQuery` data the
  list shows. `voucherCode` / `fulfillmentReference` are trimmed; blank counts as absent.
* 2026-12-03 — Redemption options (9.2): the admin list is ordered `sortOrder, pointsCost, code`; `minPointsCost` is 0
  when the option's face currency is no longer in `app.redemption.face-value-points-per-unit` (the list still loads,
  saving such an option fails with 400). Optional fields default to `active = false` (an option is published
  explicitly) and `sortOrder = 0`. Validation order: field formats → face-value floor (400 `VALIDATION_FAILED`,
  message "points cost below the face-value floor: at least N …") → `BELOW_MIN_REDEMPTION` → duplicate code (409).
* 2026-12-03 — Tests: the re-match IT lives in `HoldReleaseJobIT` (same job family); the admin postbacks IT inserts an
  isolated network and its `postback_events` rows by JDBC so it does not depend on rows left by other ITs. Spec 12.2's
  re-auth / missing-key cases run in `RedemptionControllerGuardTest` (slice with the real `RedemptionService`,
  `ReauthGuard` and `IdempotencyService`, persistence mocked). `OpenApiDocsIT` boots with `SWAGGER_ENABLED=true` and
  asserts `/v3/api-docs` lists every endpoint of 9.2 and Swagger UI is served (the default-off case stays in
  `SecurityHardeningIT`).
* 2026-12-03 — `@RateLimited` (10.3) verified on every listed endpoint: offers list, offerwall providers, points
  balance/ledger/conversions, redemption options/eligibility/list → `read`; click → `click`; offerwall URL →
  `offerwall`; redemption create/cancel → `redemption` (one shared bucket, covered by
  `RedemptionControllerRateLimitTest`); phone confirm → `otp-confirm`; postback → `postback`. Admin endpoints are not
  rate limited (10.3 lists none).
* 2026-12-03 — BE-2b status: BE-2 items 5–8 done. Exit criteria met: `BitLabsPostbackIT`, `ConversionEventOrderingIT`,
  `GenericPostbackIT`, `ConversionReviewIT`, `HoldReleaseJobIT`, `RedemptionFlowIT` green, ledger integrity asserted
  after every IT (`IntegrationTestBase`); `OpenApiDocsIT` shows all new endpoints with `SWAGGER_ENABLED=true`. Full
  suite (`./gradlew test`): 726 tests, 7 failures, all pre-existing baseline (`CompetitionEntryApprovalTest` ×4,
  `UserFlowIntegrationTest` ×2 in both packages, `UserProvisioningCacheTest` ×1).

## BE review fix (review findings after BE-2b)

* 2026-12-03 — `PostbackSourceAllowlist` (10.3) now refreshes in the background: a per-instance
  `@Scheduled(fixedDelay = 60 s, initialDelay = 0)` job (no ShedLock, every instance needs its own snapshot) plus the
  existing after-commit `reload()` on network saves. The request path only reads the snapshot. As a fallback (first
  request before the first refresh, or a stalled scheduler: Boot's default scheduler has one thread shared with the
  other jobs) a request that sees a snapshot older than 2 × 60 s runs **one** non-blocking reload (`tryLock` plus a
  re-check); concurrent requests keep using the current snapshot and never queue. This replaces the BE-1b "reloads
  lazily" note.
* 2026-12-03 — Minimum CIDR prefix for `allowedIps`: new properties `app.networks.min-allowed-ipv4-prefix` (16) and
  `app.networks.min-allowed-ipv6-prefix` (32), not listed in section 10 (additive). An entry written in IPv6 notation
  (anything with `:`, IPv4-mapped forms included) is held to the IPv6 minimum. A broader entry is rejected at network
  save with 400 `VALIDATION_FAILED` ("allowedIps entry '…' is too broad …"), so `0.0.0.0/0` can no longer satisfy the
  TOKEN allowlist rule, and `PostbackSourceAllowlist` skips such entries (WARN), so they can never bypass the
  `postback` bucket. The per-network check (7.6 step 5) still matches stored entries as written; no stored entry is
  that broad (027 seeds a /29 and three single addresses). `IpAllowlist.parseEntry` is now the only entry parser
  (admin validation, per-network check, rate-limit bypass); it trims surrounding whitespace.
* 2026-12-03 — Filter-level 401/403 (no or invalid JWT, the `/api/v1/admin/**` URL rule) now return the `ErrorResponse`
  JSON (`UNAUTHORIZED` "Authentication required" / `FORBIDDEN` "Access denied", same texts as
  `GlobalExceptionHandler`) through `security/JsonSecurityErrorHandler`, registered both in `exceptionHandling` and in
  `oauth2ResourceServer`. Spring's bearer-token handlers still set the status and the RFC 6750 `WWW-Authenticate`
  header. This supersedes the BE-1a note that URL-rule denials keep Spring's empty bodies.
* 2026-12-03 — Generic JDK exceptions (AGENTS.md 3.3): `InternalInvariantException` (500 `INTERNAL_ERROR`, generic
  client message) for programming errors (unknown rate-limit policy, missing HMAC algorithm, impossible postback kind,
  admin audit without actor, missing/duplicate postback adapter, `UNKNOWN_NETWORK` raw-log status) and
  `OfferwallIdentityConflictException` (409 `CONCURRENT_UPDATE`) when both uid attempts collide. Neither is in the 9.3
  table (additive, both through the `ApiException` handler). `ForwardedHeadersGuard` keeps `IllegalStateException`,
  because 4.3 prescribes it.
* 2026-12-03 — Redemption options: a face value whose price floor does not fit a `long` (17 integer digits × rate) is
  400 `VALIDATION_FAILED` ("faceValue is too large …") instead of an `ArithmeticException` (500). The admin list shows
  `minPointsCost = 0` with a WARN for a stored option whose floor stopped fitting (like the missing-currency case).
* 2026-12-03 — `config/PublicBaseUrlGuard` checks `app.networks.public-base-url` on `ApplicationReadyEvent`: when
  BitLabs is in use (offerwall enabled, or a secret configured under the BitLabs network code) outside the `local`
  profile and the URL is not `https` or points to a loopback host, it logs ERROR. It never blocks startup: the ITs run
  with `http://localhost` and no profile on purpose, and there is no production profile name to key a hard failure
  on. `NetworksProperties` is now `@Validated` (absolute http(s) URL, prefix bounds 0–32 / 0–128), and `.env.example`
  marks `APP_PUBLIC_API_BASE_URL` as required in deployed environments.
* 2026-12-03 — `spring.jpa.open-in-view=false`. Three legacy read paths depended on the request-scoped session and
  failed with `LazyInitializationException` without it, all fixed: `GET /users/me` (profile and checklist fetched with
  `UserRepository.findWithProfileAndChecklistById`, an entity graph), `GET /competitions/my-entries` (the
  `CompetitionService` read methods are now `@Transactional(readOnly = true)`), and `GET /wallet/transactions`
  (`TransactionRepository.findByWalletId` fetches the payment method with an entity graph; the wallet read methods
  stay non-transactional because `getOrCreateWallet` relies on the insert running in its own transaction for its race
  handling). `OpenInViewDisabledIT` smoke-tests the user and admin read endpoints. Not covered by a test:
  `PUT /users/me/email` and `DELETE /users/me` (Keycloak calls) and the legacy admin entry approve/reject.
  Pre-existing and not fixed (out of scope): `GET /api/v1/admin/competitions` answers 500 against the seeded database
  (`No enum constant CompetitionStatus.COMPLETED`, the same root cause as the `CompetitionEntryApprovalTest`
  failures).
* 2026-12-03 — Phone verification (4.8): `SmsService.isEnabled()` (default `true`, `DisabledSmsService` `false`) is
  checked first, so 403 `FEATURE_DISABLED` comes before any lock, cap or binding check and has no side effects. The SMS
  is sent from an `afterCommit` synchronization (directly when no transaction is active). A provider failure after
  commit reaches the caller while the code row stays, so it counts toward the durable caps. Confirm compares codes
  with `MessageDigest.isEqual`. This supersedes the BE-1b note that `sendSms` runs inside the send transaction.
* 2026-12-03 — Re-match (7.6.3): the `postback.unmatched_events` query is now bounded to `[now − 90 d, now − 7 d)`, the
  same lookback as the reversal sweep, and new changeset `028-index-conversion-events-received-at` adds
  `idx_conversion_events_received_at` for both queries (the spec's 018–027 are unchanged). `conversion_events` is
  append-only and has no `conversion_id` column, so the review's partial index / matched marker does not apply. An
  unmatched event drops out of the gauge after 90 days, so the alert must be handled within about 83 days.
* 2026-12-03 — Known MVP limitation: rate-limit buckets (10.3) live in per-instance Caffeine caches. With N instances
  the effective limits are N × the configured ones, and a bucket that is idle for 10 minutes is evicted (reset). The
  OTP send caps are durable in the database and unaffected. Before scaling out, move the buckets to a shared bucket4j
  `ProxyManager` (PostgreSQL or Redis).
* 2026-12-03 — `ConversionLedgerOps.postClawback`: the review's NPE path is not reachable with `LedgerServiceImpl` (a
  replayed key throws `DuplicateLedgerTransactionException` before the leg builder runs, 6.6 step 3), but the split is
  now checked and a ledger that returns without running the builder raises `LedgerInvariantViolationException`
  instead of an NPE.
* 2026-12-03 — Status after the BE review fix: full suite (`./gradlew test --rerun-tasks`): 763 tests, 7 failures, all
  pre-existing baseline (`CompetitionEntryApprovalTest` ×4: seed uses `COMPLETED`; `UserFlowIntegrationTest` ×2 in
  both packages and `UserProvisioningCacheTest` ×1: no database on `localhost:5434`). New or extended tests:
  `SecurityErrorResponseTest`, `SecurityHardeningIT` (JSON 401/403), `PostbackSourceAllowlistTest` (background refresh,
  single non-blocking reload under concurrency, broad entries skipped), `NetworkAdminServiceTest` (`0.0.0.0/0`, `::/0`,
  `/8`, boundary prefixes), `PublicBaseUrlGuardTest`, `OpenInViewDisabledIT`, `UserVerificationServiceTest`
  (feature flag first, after-commit send, wrong-length code), `RedemptionOptionServiceTest` (17-digit face value),
  `ConversionLedgerOpsTest` (clawback replay), `HoldReleaseJobIT` (unmatched gauge lookback),
  `GlobalExceptionHandlerTest` and `OfferwallIdentityServiceTest` (new exceptions). Still not verified here (no
  Keycloak / browser in this environment): a fresh realm import with real tokens (`aud`, `auth_time`), Swagger UI in a
  browser, and the joint BE+FE smoke test.

## Code review fix (2026-12-03)

* 2026-12-03 — F2 (`lottery-fe`, redeem dialog): Escape, a backdrop click and the X button could close
  `RedeemConfirmModal` while the redemption POST was still running. A late success still reached the page through
  `onSuccess`, but a late failure set its error on unmounted content, so the user saw nothing (a silent failure).
  `Modal` now has a `closeDisabled` prop that ignores all three and disables the X button. `RedeemConfirmModal`
  keeps `isSubmitting` in its wrapper and sets `closeDisabled` while the request is in flight, so the error is
  shown and the same idempotency key is still there for a retry (spec 8.1, 11.6). This also stops a second option
  from being opened mid-request, which the first request's success would have closed. Tests: `Modal.test.tsx`
  (closeDisabled) and `RedeemConfirmModal.test.tsx` (cannot be dismissed while in flight, failure still shown).
  `CancelRedemptionModal` and the admin decision modals follow the same pattern and can adopt `closeDisabled` too.
  They were outside this finding's scope and are unchanged.
* 2026-12-03 — B1 (`lottery-be`, admin CREDIT of a reinstated conversion): the spec contradicts itself. 8.4 says
  CREDIT keeps the original `hold_until`. The L5 row of 6.4, which names the admin path at `cycle > 0`, and the
  resolver path (7.6.2 step 8) say `hold_until = now + hold`. Decision: L5 wins for `cycle > 0`, and the 8.4
  wording is read as cycle 0 only. `ConversionReviewService.credit` now sets
  `hold_until = max(hold_until, now + HoldPeriods.holdDays(network.holdDays, null, max-hold-days))` when
  `cycle > 0`, so a reinstatement held while the network was quarantined no longer skips the hold when an admin
  credits it after the cycle-0 hold has run out. Cycle 0 is unchanged. Tests: `ConversionReviewIT`
  (`credit_shouldStartFreshHold_…`), `ConversionReviewServiceTest` (fresh hold, later hold kept).
* 2026-12-03 — B2 (`lottery-be`, admin phone override): deviation from 4.8 step 6. `verified = false` now releases
  **all** active `phone_verifications` of the user (`released_at`, `released_by`), not only the binding of the
  current profile phone. It does so also when the profile has no phone. Bindings still survive a phone change
  (step 3). Before, an old number stayed bound for good: a later owner of a recycled number got 409
  `PHONE_ALREADY_IN_USE` and no admin action could free it. The audit after-snapshot gains `releasedPhones` (masked,
  oldest binding first, omitted from the other snapshots). Trade-off: un-verifying a user frees all their numbers.
  For fraud, suspend the account instead. Tests: `PhoneVerificationIT`
  (`adminOverrideFalse_shouldReleaseOldNumbersToo_…`), `PhoneVerificationBindingServiceTest`.
* 2026-12-03 — B3 (`lottery-be`, redemption approve): the `REDEMPTION_APPROVE` audit row no longer uses
  `adminNote` as its `reason`. `admin_audit_log.reason` is `VARCHAR(500)`, the note may have 1000 characters, and a
  longer note failed the whole approval with a 500. The note stays in the after-snapshot (`adminNote`). The DTO
  limit (1000) is unchanged. Tests: `RedemptionFlowIT` (1000-character note), `RedemptionAdminServiceTest`.
* 2026-12-03 — B5 (`lottery-be`, idempotency reclaim): deviation from the 8.1 step 1 SQL. The reclaim of a stale
  `IN_PROGRESS` claim also sets a **new id** (`UPDATE … SET id = :newId, created_at = …`), and `complete`/`release`
  keep matching on the id, so the claim id acts as the claim's generation. A request that only stalled past
  `in-progress-timeout` and fails later can no longer delete the claim its retry holds, which used to make the
  retry roll back with a spurious 409. If the stalled request reaches `complete` instead, it now gets 0 rows and
  rolls back. No schema change, and no foreign key references `idempotency_keys.id`. Duplicate effects were not
  possible before either. Tests: `RedemptionFlowIT` (`reclaimedClaim_shouldSurviveLateRelease…`; the existing
  reclaim test now looks the row up by key), `IdempotencyServiceTest`.
* 2026-12-03 — B7 (`lottery-be`, `PUT /users/me`): `UserProvisioningService.updateProfile` takes the profile row
  lock (`LockTimeouts.apply()`, then `findByUserIdForUpdate`) before reading anything when the request carries a
  phone number, the same order OTP confirm and the admin override use. Before, a confirm of the old number that
  committed between the unlocked read and the flush left `phone_verified = true` next to the new number (the
  reset to false equalled the stale snapshot and was never written). Requests without a phone take no lock.
  Tests: `PhoneVerificationIT` (`updateProfile_shouldResetFlag_whenConfirmOfOldNumberCommitsDuringPhoneChange`
  holds the profile lock in a raw JDBC transaction and commits once the update waits), `UserProfilePhoneUpdateTest`.
* 2026-12-03 — B8 (`lottery-be`): `updateProfile`, `markPhoneVerified`, `markPhoneUnverified`, `updateEmailLocal`
  and `deactivateUser` throw `UserNotFoundException` (404 `USER_NOT_FOUND`) instead of
  `IllegalStateException("User not found")`, which the generic handler answered with 400. `createUserSafe` keeps
  its `IllegalStateException("User creation failed")`: that is not a not-found case and was outside the finding.
  Test: `UserProvisioningLogicTest`.
* 2026-12-03 — B9 (`lottery-be`, payout cap): deviation from the literal 7.6.1 step 2.4 comparison.
  `max_payout_per_conversion` is in the network's payout currency, so a postback paying in another currency is now
  compared through the configured points rates (`payout × rate(currency) > cap × rate(network currency)`). A payout
  currency without a rate is still left to the "currency not configured" review. A missing rate for the network's
  own currency counts as above the cap (WARN). Same-currency postbacks compare as before. The missing click after
  the row lock (not reachable: clicks are never deleted) now throws `InternalInvariantException`. Test:
  `ConversionServiceTest` (19 EUR above a 20 USD cap, 30 PLN below it, missing network rate).
* 2026-12-03 — B12 (`lottery-be`, admin offers): an `ArithmeticException` from `RewardCalculator` (payout × points
  rate beyond a `long`, possible only with a very large configured rate) is 400 `VALIDATION_FAILED` ("payout is too
  large for the configured points rate …") instead of 500. The admin list shows `maxRewardPoints = 0` with a WARN
  for a stored offer that stopped converting. Test: `OfferAdminServiceTest`.
* 2026-12-03 — BE status after the code review fix: full suite (`./gradlew test`): 780 tests, 7 failures. All 7 are
  the known baseline (`CompetitionEntryApprovalTest` ×4, `UserFlowIntegrationTest` ×2, `UserProvisioningCacheTest`
  ×1). No Liquibase changeset was needed. The phone override audit snapshot change got a targeted re-run afterwards
  (`PhoneVerificationBindingServiceTest`, `PhoneVerificationIT`: green).
* 2026-12-03 — Found by the re-review of the fixes above (pre-existing): `UserOnboarding` had no `@DynamicUpdate`, so a
  profile save without a phone that flipped another checklist flag rewrote the whole `user_onboardings` row, including
  a stale `phone_verified`. A confirm or admin override that committed in between was undone (an override to false
  could leave the flag true with no active binding). `UserOnboarding` now has `@DynamicUpdate`, like `UserProfile`.
  Test: `PhoneVerificationIT.onboardingUpdate_shouldKeepConcurrentPhoneFlag_whenOtherChecklistFlagChanges` (failed
  before, passes now). Full suite after this change: 782 tests, the same 7 baseline failures.

## Legacy test fixes (2026-12-03)

The 7 backend tests that already failed before the MVP (spec 2.14 baseline) now pass. None of their assertions was
removed or loosened. Draw, winner and random logic is untouched, and the legacy competition features stay frozen
behind `app.features.legacy.*` (all `false` by default, still covered by `LegacyFreezeIT`).

* 2026-12-03 — `CompetitionEntryApprovalTest` ×4 and `GET /api/v1/admin/competitions` (500 against the seeded
  database). Root cause: the legacy seed changesets `013-seed-competitions-v2` and `016-seed-additional-competitions`
  insert 5 past competitions (end time in 2025) with `status = 'COMPLETED'`. `CompetitionStatus` has never had that
  value: the enum (`DRAFT, ACTIVE, ENDED, CANCELLED`) and both seed files came in the same commit (`f20a5d5`), and
  `competitions.status` is a plain `VARCHAR(50)` with no check constraint, so nothing caught the mismatch. Hibernate
  then throws `No enum constant CompetitionStatus.COMPLETED` on every query that loads such a row: the admin list
  (`findAll`) and the test's `competitionRepository.deleteAll()` in `@BeforeEach`.
  * Decision: a data fix, not a new enum constant. New changeset `029-map-legacy-competition-status`
    (`UPDATE lottery.competitions SET status = 'ENDED' WHERE status = 'COMPLETED'`). Reasons: no code ever wrote or
    read `COMPLETED` for a competition (it appears only in the seed YAML); the frontend's `CompetitionStatus` type is
    also `'DRAFT' | 'ACTIVE' | 'ENDED' | 'CANCELLED'`, so a new constant would reach the FE as an unknown value;
    `ENDED` already means "over", which is what the seeds meant; and the seed changesets themselves must not be
    edited (they are applied already, and editing them would change their checksums). No draw or winner logic reads
    this column. The changeset has no rollback, because rows that were `COMPLETED` cannot be told apart from `ENDED`
    ones afterwards.
  * Second cause, hidden behind the first: since the MVP's legacy freeze (4.1), `joinCompetition` throws 403
    `FEATURE_DISABLED` for a paid competition while `app.features.legacy.paid-competitions-enabled` is `false`. The
    test builds a competition with entry fee 10 to exercise the legacy approval workflow, so it now sets
    `@TestPropertySource(properties = "app.features.legacy.paid-competitions-enabled=true")` for its own context
    only. The wallet stays mocked there, so no money moves. The production default is unchanged.
  * Regression test: `LegacyCompetitionStatusIT` (on `IntegrationTestBase`): after all migrations every stored
    competition status is a `CompetitionStatus` name, and `GET /api/v1/admin/competitions` answers 200 with the seeded
    "Winter Photography 2025" as `ENDED`. Both tests failed before 029 and pass with it.
* 2026-12-03 — `UserFlowIntegrationTest` (both packages) and `UserProvisioningCacheTest`. Root cause: they were the
  only `@SpringBootTest`s without Testcontainers, so they used the `application.yml` datasource
  (`localhost:5434`) and failed with "connection refused" when nothing listened there. If a local PostgreSQL did
  listen there, they ran Liquibase and wrote users into it. All three now extend `IntegrationTestBase` (own
  PostgreSQL container, real security filter chain, crons and rate limits off).
  * The two user-flow tests also called endpoints that 4.8 step 5 deleted (`/api/v1/users/me/phone/otp|verify`),
    so with a database alone they would have failed with 404. They now use the current
    `/api/v1/users/me/verification/phone/send|confirm` with the `VerificationConfirmRequest` body, and run with
    `@ActiveProfiles("local")`, so the real `MockSmsService` is active (outside `local` the send fails closed with
    403 `FEATURE_DISABLED`). They still read the OTP from `lottery.verification_codes`, as local development does.
  * Instead of `addFilters = false` plus a static mock of `CurrentUser`, the requests carry `userJwt(userId)`.
    The token has `auth_time`, which `ReauthGuard` needs for the phone change (4.8 step 7). The pre-created user's
    `keycloakSub` is therefore the user id, which the JWT subject must match (the same id rule as provisioning).
  * `@Transactional` was removed from both tests (`IntegrationTestBase` asks for fresh random users instead), so
    every request commits as in production. The `integration` test no longer wipes `users` and
    `verification_codes` in `@BeforeEach`. It picks its own user's code instead of `findAll().get(0)`, and reloads
    the user with `findWithProfileAndChecklistById`, because profile and checklist are lazy outside a transaction.
    The asserted states are unchanged: NEW before, phone stored as E.164 and still NEW after the profile update,
    `phone_verified = true` and BASIC after confirming. The root-package test still asserts `firstName`,
    `phoneNumber` and `verificationLevel` over `GET /users/me`.
  * `UserProvisioningCacheTest` keeps its mocked `UserRepository` and its assertions (one repository lookup for
    two calls, cache entry present). Only its context moved onto the Testcontainers base.
  * The legacy `PhoneVerificationDto` and `PhoneVerificationRequest` DTOs are now unused (the BE-1b note kept them
    only for these tests). They were left in place to keep this change to tests and one changeset; they can be
    deleted.
* 2026-12-03 — Status after the legacy test fixes: full suite (`./gradlew test --rerun-tasks`, run in a separate
  worktree with `SPRING_DATASOURCE_URL` pointed at a closed port, so that any test still using the
  `application.yml` datasource would fail instead of writing to a local database): 784 tests, 0 failures (782 + the 2
  new `LegacyCompetitionStatusIT` tests). The spec 2.14 baseline of 7 failures is gone.

## Joint smoke test (2026-12-04)

* 2026-12-04 — Spec 13 FE item 5 was run for real in a cloud container: docker compose (PostgreSQL, Keycloak 26.4.7
  importing the realm template, Keycloak DB), the backend on the `local` profile, the frontend on the Vite dev server,
  and Playwright driving a real Chromium. Final run: **81/81 checks passed**. Verified: actuator and API health,
  Swagger and OpenAPI docs off by default (404), login through the real Keycloak page, access token `aud` contains
  `lottery-backend` and carries `auth_time`, dashboard, admin pages forbidden for a normal user (UI and 403 JSON),
  legacy money UI hidden, admin creates a network, an offer and a redemption option in the admin UI, offers list and a
  click (click row and redirect URL), offerwall iframe URL with the pseudonymous uid, BitLabs postbacks signed with
  HMAC-SHA1 over the full public URL (credit, duplicate credited once, PENDING on the points page), hold expiry and
  release to AVAILABLE, admin phone override, redemption with an idempotency key and a same-key retry, cancel, a second
  redemption approved by a different admin, the voucher shown to the user, a RECONCILIATION reversal (clawback from
  available, no debt) and its duplicate (no-op), admin conversions and postbacks lists, the en/ua language switch, and
  no horizontal scroll and no background seam at a 390 px mobile width. No API 5xx was seen during the UI run.
* Bugs found and fixed (each with a test): concurrent first requests after login could fail with a duplicate key on
  `users_pkey` (HTTP 500 on the first dashboard load), now a race-safe find-or-create; every anonymous request to a
  protected URL created an HTTP session (JSESSIONID on the 401), now the filter chain is stateless; the example local
  admin could never sign in because the realm uses the e-mail as the username; docker-compose now takes
  `KEYCLOAK_IMAGE` so the identical Docker Hub image works where quay.io is unreachable. Frontend: unlayered global CSS
  overrode Tailwind utilities (white text on the white "Browse offers" button), breakpoint-only grids overflowed on
  phones, and the page background had a seam on long pages.
* The repeatable kit is `scripts/smoke/` (runbook, postback signer, local env and client-secret helpers, Playwright
  scenario). It writes generated local-only secrets to the git-ignored `.env` and users file. Still not covered: the
  real BitLabs dashboard callback tester through a public HTTPS tunnel (see the runbook's last section), which needs
  the owner's BitLabs account.

## Review fixes for the smoke-test branch (2026-12-04)

A code review of `claude/project-thread-dijchy` (both repositories) reported 15 findings. Each one was checked against
the code first. 13 were confirmed and fixed (bugs with a failing test first), 1 was partly confirmed and fixed, and 1
was deferred. No draw, winner or random logic was touched, and no Liquibase changeset was needed.

* 2026-12-04 — Finding 1 (pre-existing, fixed): on every `users_by_sub` cache miss (10 min) `syncUserData` copied
  `given_name`, `family_name`, `email` and `email_verified` from the token over the stored values. The access token
  keeps the claims of the login, and a profile edit in the app never changes the names in Keycloak, so
  `PUT /api/v1/users/me` (names) and `updateEmailLocal` (new address, unverified) were silently undone. The sync now
  only fills profile values that are blank locally, and applies the token's `email_verified` only when the token's
  `email` is the stored address (case-insensitive). A Keycloak confirmation of the new address still arrives, because
  the next token carries that address as verified. When it fills a value it also updates the onboarding presence flags
  (`syncFromProfile`). No schema change: the alternative "sync when the claim changed since the last sync" would need
  the last synced claims stored. Trade-off: a name or e-mail changed directly in the Keycloak account console no longer
  reaches a profile that already has a value (the app's profile is authoritative once it is filled). Tests:
  `UserProvisioningTokenSyncIT` (PUT profile, local e-mail change, cache evicted, `GET /users/me` with the old token
  keeps all three values and `emailVerified = false`; it failed with `firstName` back to "Kc" before), and 4 new cases
  in `UserProvisioningLogicTest`.
* 2026-12-04 — Finding 2 (pre-existing, deferred): confirmed that `GamificationEventListener.handleTaskAction` is the
  only `@Async` in `src/main` and nothing has `@EnableAsync`, so it runs synchronously, in the provisioning filter on
  a cache miss. Enabling async is not clearly safe. `WalletService.spendForCompetition` and
  `BankSimulationService.processPendingTransactions` publish `TaskActionEvent` inside their transactions, and today
  `processAction` joins those transactions. With `@EnableAsync` it would run on another thread before the publisher
  commits, so progress would count for an entry or deposit that rolls back. Every future `@Async` would also start
  running on Spring's default executor. The proper change is
  `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)` plus `@Async` on a bounded, named
  executor, with tests that wait for the asynchronous progress update. That is a design change in the frozen legacy
  gamification module, so it is left for a separate decision. A comment on the listener points here. The cost today
  is small: with no active LOGIN task (all seeded LOGIN tasks are inactive) `processAction` returns after one query.
* 2026-12-04 — Finding 3 (partly confirmed, fixed): concurrent first requests now all succeed, and each publishes
  `TaskActionEvent(LOGIN)`. When an active LOGIN task exists (none is seeded active, but an admin can create one),
  all but one of them hit `uk_user_task_progress`, and the listener logged ERROR with a stack trace. LOGIN is meant to
  fire on every cache miss for existing users too (it is the daily login signal, also published by `GET /users/me`,
  and `processAction` counts it at most once per day). So "publish only from the request that created the user" would
  stop counting daily logins. Instead, the listener treats that unique violation as a lost race: DEBUG for LOGIN (the
  winning event counted the login), WARN without a stack trace for other action types (that event was not counted).
  Any other error is still logged as ERROR with the stack trace. Test: `GamificationEventListenerTest` (3 cases; the 2
  race cases failed before).
* 2026-12-04 — Finding 4 (confirmed, fixed): the retry path threw `IllegalStateException("User creation failed")` and
  logged "provisioned by a concurrent request" before knowing whether the retry found anyone. A real conflict was
  reproduced: a row with id = sub but another `keycloak_sub` makes the insert fail on `users_pkey`, and the retry still
  finds no user. The "concurrent request" line is now logged only after the retry found the user, and it names the
  violated constraint. Otherwise an ERROR names the constraint and `InternalInvariantException` is thrown (500
  `INTERNAL_ERROR`). Because provisioning runs in a filter, outside handler invocation, `GlobalExceptionHandler` never
  saw exceptions from there. `UserProvisioningFilter` now hands an `ApiException` from `ensureUserExists` to MVC's
  `handlerExceptionResolver`, so the client gets the usual `ErrorResponse` JSON instead of the container's error
  page. Tests: `UserProvisioningRaceIT.ensureUserExists_shouldAnswer500ErrorResponse_whenRowWithTheSameIdBelongsToAnotherSubject`
  (the `IllegalStateException` escaped the filter before) and 2 cases in `UserProvisioningLogicTest` (lost race: INFO
  with the constraint; conflict: domain exception, ERROR with the constraint, no LOGIN event).
* 2026-12-04 — Finding 5 (confirmed, fixed): `require('playwright')` does not search the global npm folder. It only
  worked in the smoke container because `NODE_PATH` was set there; without it, it failed with `MODULE_NOT_FOUND`
  (reproduced). `smoke.cjs` now falls back to `npm root -g` and otherwise exits 2 with install and `NODE_PATH`
  instructions; the README says the same. Checked without `NODE_PATH` (loads through the fallback) and with an empty
  npm prefix (clear message, exit 2).
* 2026-12-04 — Finding 6 (confirmed, fixed): with an existing `.env` (the main README says to copy `.env.example`),
  `init-local-env.sh` left it unchanged, and the users generator then died with `KeyError: SMOKE_ADMIN_USERNAME`. The
  script now appends the smoke-test keys that are missing (generated values) and never changes existing values. It
  warns about values the run needs (`BITLABS_ENABLED`, `BITLABS_APP_SECRET`, `.env.example` placeholder passwords),
  and warns when newly appended smoke passwords cannot match an existing users file. Checked in throw-away git repos:
  fresh run, re-run, `.env` copied from `.env.example`, existing users file.
* 2026-12-04 — Finding 7 (confirmed, fixed): `awaitBackendWaitingOnLock` returned as soon as any backend waited on any
  lock, so the commit could come before our insert reached the uncommitted row, and the test could pass without the
  retry path. It now waits until `pg_blocking_pids` of some backend contains the pid of the test's own uncommitted
  connection. `GamificationClaimConcurrencyIT` has the same loose helper; it predates this branch and was left as is.
* 2026-12-04 — Finding 8 (confirmed, fixed): the last line `git check-ignore … && git check-ignore … && echo` made the
  script exit 1 without any message when a file was not ignored. It now names the files that are not ignored (or the
  missing git checkout), says that they hold secrets, and exits 1. Checked with the users file removed from
  `.gitignore`.
* 2026-12-04 — Finding 9 (confirmed, fixed): the default `SMOKE_OUT` was the agent sandbox path `/tmp/claude-0/smoke`.
  It is now `path.join(os.tmpdir(), 'lottery-smoke')`, documented in the script header and the README.
* 2026-12-04 — Finding 10 (confirmed, fixed): `run-backend.sh` started any existing `build/libs/*-SNAPSHOT.jar`. A dry
  invocation picked up a jar from earlier in the day that did not contain the current sources. Without `JAR=…` it now
  always runs `./gradlew bootJar` (incremental) and starts the newest jar. The missing-`.env` message points to
  `init-local-env.sh`.
* 2026-12-04 — Finding 11 (confirmed, fixed): on the "sign in again" path, `redeemInUi` recursed without removing its
  `request` listener, and it did so for every re-auth with no limit (an exception also left the listener attached). The
  listener is now removed in `finally`, and the re-auth retry is capped (`MAX_REAUTH = 1`, then the step fails with a
  clear error). Checked with a stub page: one re-auth then success, endless re-auth (rejected after 1), 0 listeners
  left in both cases.
* 2026-12-04 — Finding 12 (confirmed, fixed): the two `LegacyCompetitionStatusIT` methods are now
  `migrations_shouldLeaveOnlyStatusesKnownToTheEnum_whenLegacySeedsStoredCompleted` and
  `adminCompetitionList_shouldShowSeededPastCompetitionAsEnded_whenItWasSeededAsCompleted` (AGENTS.md 3.9).
* 2026-12-04 — Finding 13 (confirmed, fixed): the README prerequisites now list `python3`, `openssl`, `curl` and `git`.
  Both helper scripts also check for their tools up front.
* 2026-12-04 — Finding 14 (confirmed, fixed, `lottery-fe`): the responsive-grid guard read only `*.tsx`, and its string
  pattern stopped at a newline. It now reads `.ts` and `.tsx` (tests and `.d.ts` excluded), lets template literals span
  lines (quoted strings still end at the line), and reports offenders with their real `src/` path (the glob keys of
  files in `src/styles` are `../x.ts`, which the old `replace('../../', 'src/')` printed wrongly). Two new self-checks
  failed before. A temporary multi-line offender in `src/styles/classes.ts` made the guard fail as expected. No
  existing source was an offender.
* 2026-12-04 — Finding 15 (confirmed, fixed): `kc-client-secret.sh` passed the Keycloak admin password and the bearer
  token as curl arguments, and the client secret as a Python argument, so all three were visible in `ps`. Now the
  password goes to curl on stdin (`--data-urlencode password@-`), the `Authorization` header on stdin (`-H @-`), and
  the secret to Python through its environment. The same issue existed in `init-local-env.sh`, which passed generated
  passwords to `sed` as arguments. That script now builds `.env` line by line with shell builtins. Checked against a
  fake Keycloak on localhost: a password with `& = + "` and a space arrived exactly, and the secret was written to the
  env file.
* 2026-12-04 — Status after the review fixes: full backend suite (`./gradlew test --console=plain`): 799 tests in 90
  classes, 0 failures (11 new: 6 in `UserProvisioningLogicTest`, 3 in `GamificationEventListenerTest`, 1 in
  `UserProvisioningTokenSyncIT`, 1 in `UserProvisioningRaceIT`). Frontend: `npx vitest run` 171 tests passed (2 new
  guard self-checks), `npx tsc -b`, `npx eslint .` and `npm run build` clean. All smoke scripts pass `bash -n` /
  `node --check`. The full Playwright scenario was not re-run (no stack in this session); the changed parts were run
  on their own as described above.
* 2026-12-04 — Re-review follow-up: a lost `uk_user_task_progress` insert is logged as benign (DEBUG for LOGIN, WARN
  otherwise) only when no transaction is active. Inside a publisher's transaction (the legacy wallet and bank paths)
  PostgreSQL has already aborted that transaction, so the publisher's whole operation rolls back at commit; that case
  stays ERROR with the stack trace. Test: `GamificationEventListenerTest.handleTaskAction_shouldLogErrorWithStackTrace_
  whenProgressRowRaceHappensInsidePublisherTransaction`. `init-local-env.sh` now also sets mode 600 on an existing `.env`
  after appending generated secrets to it.

## Owner-requested review of the stage-1 launch PRs (2026-12-05)

Review of `lottery-be` PR #2 and `lottery-fe` PR #2, plus a security pass over the stage-1 money paths (BitLabs
postback verification, conversion apply, points ledger, redemption, JWT audience). No draw, winner, random, ledger or
postback logic was changed, and no Liquibase changeset was needed.

* 2026-12-05 — Fixed: `UserProvisioningFilter` handed only `ApiException` to `GlobalExceptionHandler`. Any other
  provisioning failure (no database connection, a non-unique integrity violation, a lock failure) reached the
  container and answered with its default `/error` body instead of `ErrorResponse` (spec 9.3). Every
  `RuntimeException` now goes to the resolver, which renders it as 500 `INTERNAL_ERROR` without the message. Test:
  `UserProvisioningFilterTest` (the infrastructure case failed before).
* 2026-12-05 — Refuted with a test: the hypothesis that `createUser`'s `save()` (a `merge()`, because the id is
  assigned) copies the empty new user over a row that a concurrent first request committed between our lookup and our
  insert. `UserProvisioningRaceIT.ensureUserExists_shouldKeepTheCommittedUser_whenConcurrentFirstRequestCommitsBetween
  LookupAndInsert` passes unchanged: the insert fails on `users_pkey`, the retry reads the committed row, and the
  committed profile stays as it was. Provisioning creates no wallet (it is created on first wallet use).
* 2026-12-05 — Left as review comments, not changed: the documented trade-off that Keycloak-side e-mail or name changes
  do not reach a filled profile; the deferred gamification race inside publisher transactions (legacy paid/free
  competitions only, both off by default); blank names from `PUT /users/me` refilled from the token.
* 2026-12-05 — Status: full backend suite 803 tests, 0 failures (3 new). Frontend unchanged by the review:
  `npx vitest run` 171 passed, `npx tsc -b`, `npx eslint .` and `npm run build` clean.

## Stage 2: levels, daily streak, first steps (2026-12-22)

New code in `service/gamification/` (`BonusPolicy`, `BonusService`, `StreakService`, `GamificationOverviewService`), next
to the legacy reputation classes, which are unchanged. No draw, winner, random or ledger logic was changed; the ledger
still posts exactly `conversions.reward_points`.

* 2026-12-22 — Rules, all in `app.gamification` (`application.yml`): levels by points earned: Bronze from 0 (no bonus),
  Silver from 5,000 (+3%), Gold from 25,000 (+5%). Check-in streak: from 7 days in a row +1%, from 30 days +2%. The two
  add up and are capped by `max-bonus-rate` (10%). The numbers are a starting proposal, not a requirement of the spec.
* 2026-12-22 — Who pays: the platform margin. With the lowest margin the config allows (20%) and the cap (10%) the user
  gets at most 88% of the payout. The application refuses to start when `(1 - min-margin) * (1 + max-bonus-rate) >= 1`.
* 2026-12-22 — "Points earned" is the sum of `reward_points` of `PENDING` and `APPROVED` conversions. A reversal lowers it
  and with it the level; spending points does not. The legacy `account_level` (reputation) is not used: reputation comes
  from self-reported tasks and log-ins, so a bonus paid in points could be farmed.
* 2026-12-22 — A check-in pays nothing by itself, for the same reason. It only raises the bonus on rewards that a partner
  has paid for.
* 2026-12-22 — The bonus is fixed when the conversion is created, from the level before that conversion. `bonus_rate`,
  `bonus_points`, `level_at_credit` and `streak_at_credit` are stored on the conversion (changeset 030). An admin CREDIT
  of an `UNDER_REVIEW` conversion applies the stored rate, and a reversal takes the whole `reward_points` back, bonus
  included. The spec's caps count the payout and the number of conversions, so the bonus does not affect them.
* 2026-12-22 — `POST /api/v1/gamification/check-in` takes no `X-Idempotency-Key`: it moves no points, and one atomic upsert
  (`INSERT … ON CONFLICT … WHERE last_check_in_on < today`) makes it idempotent per day, also for concurrent requests.
* 2026-12-22 — A check-in day ends at midnight in one zone for everyone, `APP_GAMIFICATION_ZONE` (default
  `Europe/Kyiv`). CLAUDE.md 3.13 asks for the user's zone, but the user's zone is not stored anywhere, and a zone sent by the
  client could be changed to check in twice.
* 2026-12-22 — Kill switch: `APP_GAMIFICATION_BONUSES_ENABLED=false` stops the bonus on new conversions. Levels and
  streaks stay visible, stored bonuses stay valid.
* 2026-12-22 — `scripts/smoke/smoke.cjs` reads the expected bonus from `GET /gamification/me`, because the second credit of
  the scenario is already paid at the Silver rate. It also checks in once from the dashboard.
* 2026-12-22 — Status: full backend suite 856 tests in 98 classes (53 new). One failed on the first run:
  `RedemptionFlowIT.create_shouldReturn403CapExceeded_whenDailyCapWouldBeExceeded` expected balances without the level bonus.
  Its expectation was adjusted and the class passed (14 of 14); the full suite was not repeated. Full-stack smoke scenario: 85
  of 85 checks (81 before, 4 new). Frontend: 190 tests, `npx tsc -b`, `npx eslint .` and `npm run build` clean.

## Stage 3: CPX Research and SMS codes (2026-12-22)

No draw, winner, random or ledger logic was changed. The money path of a CPX postback is the same `ConversionService` that
BitLabs postbacks go through; new are only the adapter (`CpxResearchPostbackAdapter`) and the URL builder.

### CPX Research

* 2026-12-22 — **Not verified against a real account.** The iframe parameters come from the public documentation
  (<https://www.cpx-research.com/main/en/doc.php>). The postback format is described only inside the publisher portal,
  which needs a login. It was reconstructed from about ten independent open-source integrations and
  <https://cashoutguard.com/guides/offerwall-postback-parameters>, which agree with each other. The go-live steps below
  exist because of this.
* 2026-12-22 — Postback: GET, `status` 1 = completed, 2 = canceled, `hash = md5({trans_id}-{app secure hash})`. A cancellation
  carries the same `trans_id` and always takes back the whole reward, whatever amount it names.
* 2026-12-22 — The hash covers only `trans_id`, not the user, status or amount. An IP allowlist is therefore mandatory for
  `CPX_RESEARCH` networks: the admin API rejects an empty list, and the adapter rejects every postback without one.
* 2026-12-22 — The iframe URL, which the user can read, carries `md5({ext_user_id}-{app secure hash})`: the same formula.
  To keep that hash from being replayed as a postback, `ext_user_id` is sent as `lp-<uid>` and a `trans_id` that starts
  with `lp-` is rejected.
* 2026-12-22 — No e-mail or name is sent to CPX, only the pseudonymous uid. CPX then asks the user for an e-mail itself.
* 2026-12-22 — `GET /offerwall/providers` can now return two providers, BitLabs first. A provider appears only when its
  keys are set and its network is active.

Go-live steps:

1. Create the app in the CPX publisher portal and set `CPX_APP_ID` and `CPX_SECURE_HASH`. Leave `CPX_ENABLED=false`:
   postbacks are already accepted, but no user sees the survey wall yet.
2. Paste the "Postback URL template" from Admin → Networks → CPX Research into the portal's postback settings. Compare
   there: the placeholder names, the two status values, the hash formula and the source IPs with the allowlist (seeded:
   188.40.3.73, 157.90.97.92, 2a01:4f8:d0a:30ff::2).
3. Set the portal's currency factor to 700 points per 1 USD. That is what the 30% margin credits before the level bonus
   (1 USD = 1,000 points); with another factor the survey wall promises a different reward than the user gets.
4. Send the portal's test postback and check the row in `lottery.postback_events`.
5. Set `CPX_ENABLED=true` and complete one survey. The network is seeded in QUARANTINE, so the credit waits in the
   admin's review queue; compare its points with what the survey wall showed.
6. Set the network to ACTIVE.

### SMS codes

* 2026-12-22 — Provider: **TurboSMS** (<https://turbosms.ua/en/api.html>). It is Ukrainian, bills in hryvnias, starts
  at 1.26 UAH per SMS and has no monthly minimum. International gateways charge about 0.15–0.20 USD per SMS to Ukraine. Its
  Viber channel needs a contract with a monthly minimum and is not used.
* 2026-12-22 — `SMS_PROVIDER=turbosms` switches it on in any profile. With `none` nothing changes: mock in the `local`
  profile, `FEATURE_DISABLED` elsewhere. The application refuses to start with `turbosms` and no token or sender.
* 2026-12-22 — The code is stored and committed first and the SMS is sent after that, outside the transaction (CLAUDE.md
  3.16). A failed send answers 502 `SMS_DELIVERY_FAILED` and still counts towards the send caps. 502 and not 503, because
  the frontend shows the maintenance page for 503.
* 2026-12-22 — One retry, only when no complete answer arrived. It carries the same `sequence_id` (the id of the code), which
  TurboSMS deduplicates for 30 days, so the user is not sent, and we do not pay for, a second SMS.
* 2026-12-22 — Codes go only to `+380` numbers (400 `PHONE_COUNTRY_NOT_SUPPORTED`), so that bots cannot run up a bill
  for expensive foreign SMS. More countries: `APP_PHONE_VERIFICATION_CALLING_CODES=380,48`. The admin override still
  works for every number.
* 2026-12-22 — All users together get at most 500 codes in 24 hours (`APP_PHONE_VERIFICATION_MAX_TOTAL_SENDS_PER_DAY`), then
  429 and an ERROR in the log. The caps per user and per number do not stop somebody who registers many accounts. At
  1.26 UAH per SMS the bill stays under about 630 UAH a day.
* 2026-12-22 — The text has 55 characters. One SMS holds 70 when the text is Cyrillic; a longer one costs twice as much.

Go-live steps: register at TurboSMS, get a sender name approved, top up the balance, create an API token, set `SMS_PROVIDER`,
`TURBOSMS_TOKEN` and `TURBOSMS_SENDER`, then verify one real number. "Accepted" means that TurboSMS took the message;
delivery reports are not read.

Status 2026-12-22: full backend suite 913 tests (57 new). Two failed on the first run: both `UserFlowIntegrationTest` classes
used a British and an American phone number, which the new country rule refuses. The numbers were changed to Ukrainian ones
and both classes passed; the full suite was not repeated. Full-stack smoke scenario 85 of 85 with both providers and
TurboSMS switched on. CPX Research and TurboSMS themselves were replaced by local stubs.

Code review 2026-12-22, all four findings fixed before the merge:

* A calling-code list such as `380,` or `+380` switched the country rule off or refused everybody; now the application does
  not start with it.
* There was no limit on SMS for all users together (see above).
* The CPX network was seeded ACTIVE although its postback format is unverified; now QUARANTINE.
* An answer from TurboSMS that stopped in the middle blocked the request thread for good: the read timeout of Spring's
  `JdkClientHttpRequestFactory` covers only the response headers. `SimpleClientHttpRequestFactory` applies it to the body too.

After these fixes the full backend suite passed: 922 of 922.

## Product name: Bonusota (2026-12-29)

* 2026-12-29 — The owner chose **Bonusota** instead of LuckyPlay (spec Q8 asked whether that name reads as gambling; there is
  also a slots app called Lucky Play Casino). Changed: page title, header, welcome page, SMS text, the login service's display
  name, mail sender name and mail texts.
* 2026-12-29 — The registration page promised "start winning today" and spoke about competitions and withdrawals. Both are
  switched off, so it now speaks about points, gift cards and the phone number that a redemption needs.
* Not changed, because users do not see them: repository, package, database, realm and theme names, the old mock-ups in
  `design/`, and the text of the spec. `no-reply@lottery.com` in the realm template is a local placeholder; set a real
  address when the domain is bought.
* A Keycloak that already has the `lottery` realm does not import the template again. Set the name there by hand: Realm
  settings → General → Display name, and Realm settings → Email → From display name.
* The TurboSMS sender name has to be registered as `Bonusota` (8 of the 11 allowed characters).
