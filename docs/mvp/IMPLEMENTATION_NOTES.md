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
