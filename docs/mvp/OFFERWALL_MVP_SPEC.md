# Offerwall MVP ("Quick P0") — Implementation Spec

Status: READY FOR IMPLEMENTATION (rev 2, after security + contract review) · Date: 2026-12-02 · Branch: `claude/project-thread-dijchy` (both repos) · Do not commit/push without owner approval.

This document is the single contract between the **backend** (`/home/user/lottery-be`) and **frontend** (`/home/user/lottery-fe`) engineers. Field names, enum values, paths, status codes and error codes in this document are normative. If something is ambiguous, follow the most literal reading and record the question in section 15 instead of improvising a different contract. Section 16 lists every review issue and where it is resolved.

Both engineers must also follow the repository rules in `lottery-be/AGENTS.md` (= `CLAUDE.md`) and `lottery-fe/CLAUDE.md`. Where this spec deliberately deviates from those rules, the deviation is called out explicitly with **[DEVIATION]**.

---

## 0. TL;DR

* The platform stops paying for visits and stops paid lotteries/deposits/withdrawals. Revenue = **confirmed conversions** reported by offerwall/affiliate networks via **S2S postbacks**.
* Users earn integer **points**. Points land in **PENDING** for a per-network **hold period** (>= the network's *typical* reversal window; BitLabs: 30 days, extended by BitLabs' per-offer recommended delay), then move to **AVAILABLE**, and can be redeemed for gift cards/vouchers through a **manual, admin-approved redemption**. Reversals can still arrive after release ("can technically occur anytime"), so the residual risk is managed by a debt policy, redemption eligibility rules, per-user caps and reversal-rate monitoring.
* The platform keeps a **margin** per network (default 30%, allowed 20–50%) between what the network pays and what the user receives.
* All point movements go through a **double-entry, append-only ledger**. Balances are read **under the lock** and legs are computed from the locked values; every provider event is stored durably in `conversion_events` and the conversion state is derived from the net of those events.
* First concrete provider: **BitLabs** (iframe offerwall + HMAC-SHA1 signed GET callbacks, pseudonymous per-network user id). Direct affiliate offers use a configurable **GENERIC** postback adapter (TOKEN or HMAC_SHA256; no unsigned mode).
* **Blocking security prerequisites (BE-1 + ops):** the committed Keycloak realm export leaks signing keys, a client secret and an admin password (2.1) — sanitize the file and rotate keys/secrets in every non-local realm before any of this goes live; X-Forwarded-For is not trusted unless proxies are configured explicitly (4.3); phone verification is bound to the number and unique per account (4.8).

---

## 1. Scope

### 1.1 In scope (P0)

1. Freeze legacy money features behind config flags (deposits, withdrawals, payment methods, simulated bank job, paid and free competition entry, currency rewards from tasks). Existing balances frozen, not migrated.
2. Move secrets in `application.yml` to env vars with no real defaults; sanitize `keycloak/import/lottery-realm.json` into a structure-only template and document key/secret rotation (4.7).
3. Enable method security (`@PreAuthorize` is currently NOT enforced — see 2.3) **and** a URL rule for `/api/v1/admin/**`; JWT audience check; Swagger off by default.
4. Safe client-IP resolution (no implicit trust of X-Forwarded-For) (4.3).
5. Phone verification hardening: OTP bound to the E.164 number, one active account per number, durable send caps, no OTP/phone in logs, mock SMS only in the `local` profile, audited admin override (4.8).
6. Profile country stored as ISO-3166 alpha-2 (4.9).
7. Domain + schema: `AdvertiserNetwork`, `Offer`, `Click`, `OfferwallIdentity`, `Conversion`, `ConversionEvent`, `ConversionStatusHistory`, `PostbackEvent`, points ledger (`PointsAccount`, `PointsTransaction`, `PointsLedgerEntry`), `RedemptionOption`, `RedemptionRequest`, `IdempotencyKey`, `AdminAuditLog`, `PhoneVerification`, ShedLock table.
8. Offer list + click endpoint (records a Click, returns redirect URL with `{click_id}` substituted).
9. Offerwall endpoint returning the BitLabs iframe URL for the current user (pseudonymous `uid`).
10. S2S postback endpoint `GET|POST /api/public/postback/{networkCode}` with signature verification (constant-time), IP allowlist, per-network kill switch (`postback_mode`), durable event dedup, serialized processing per conversion, bounded raw log, approve + reversal + reinstatement handling, payout sanity cap.
11. Conversions with hold; scheduled hold-release job (ShedLock, keyset pagination, retry backoff); admin conversion review queue (`UNDER_REVIEW` / `review_required`).
12. Manual redemption with `X-Idempotency-Key`, recent re-authentication, phone gate, eligibility rules (account age, matured points), per-user caps, min threshold, admin approve/reject (no self-approval), user cancel; option pricing validated against face value.
13. Rate limiting (bucket4j) on click, offerwall URL, redemption, OTP confirm and postback endpoints (+ new read endpoints), `429` + `Retry-After`.
14. Admin audit log for every money-relevant admin change.
15. Fix the double-credit race in `GamificationService.claimReward` (confirmed, see 4.6).
16. Frontend: hide lotteries/competitions/deposit/withdraw and all legacy money displays; Offers, Offerwall, Points, Redeem pages; minimal admin pages (networks, offers, redemptions, redemption options, conversion review queue); accessible `Modal`; i18n en/ru/ua; tests.

### 1.2 Explicitly out of scope

* Free sweepstakes / prize draws of any kind (after legal review). Competitions stay frozen.
* Any cash-out (bank, card, crypto, PayPal). Redemption = gift cards/vouchers delivered manually by an admin.
* Automated gift-card APIs (Tremendous, Tango, etc.), automated fulfilment.
* Migration/conversion of legacy wallet balances into points. Legacy tables are left untouched (read-only).
* Real SMS provider integration (P1). Until then phone verification in non-local environments is done by an admin through the audited override (4.8, Q1).
* Email notifications (including "redemption requested/approved" emails) — no email infrastructure exists; P1 (Q11).
* Second-approver (four-eyes) flow for large redemptions — P1 (Q12). P0 forbids self-approval only.
* Multi-instance rate limiting (buckets are in-memory per instance; OTP send caps are durable in the DB).
* BitLabs stateful offer callbacks (must stay OFF; intermediate states are ignored defensively, 7.3), Magic Receipts, ban callbacks, BitLabs S2S user API.
* Automatic handling of partial reconciliations (amount ≠ original payout) — routed to admin review (7.6.2).
* Reinstatement for GENERIC networks (an "approved" after "rejected" for the same txn is a duplicate) — P1.
* More than one offerwall provider (adapter interface allows adding more later).
* Fraud scoring / device fingerprinting / VPN detection / GeoIP database beyond: hold period, eligibility rules, caps, manual redemption review, phone gate, IP hashing on clicks, optional edge-provided country header, rate limits.
* Referral program, leaderboards, push notifications.
* Data-retention jobs, table partitioning, GDPR export/anonymisation tooling (retention plan in 5.12; nothing is built).
* EU market specifics (VAT, consumer law). Ukraine is the test market.
* Admin UI for raw postback logs and the audit log (backend read endpoints are in scope; FE pages are P1). The conversion review queue page **is** in scope (11.6).

---

## 2. Current-state findings that affect this work (verified by reading the code)

| # | Finding | Where | Impact / action in this spec |
|---|---|---|---|
| 2.1 | **Committed key material and secrets.** `keycloak/import/lottery-realm.json` contains the active realm RSA signing **private key** (`components."org.keycloak.keys.KeyProvider"` → `rsa-generated`, priority 100, ~line 1873), the HS512 HMAC key (~1893) and the AES key (~1856), the `lottery-backend` client secret (line 763; its service account holds `realm-management/manage-users`), and a human `admin` user with password `admin123` (lines ~494–510). `docker-compose.yml` imports it with `--import-realm`. Anyone with repo access can mint a JWT with `realm_access.roles=[ADMIN]` that the backend accepts in any environment seeded from this file. `application.yml` also defaults `KEYCLOAK_CREDENTIALS_SECRET` to the same secret and the DB password to `lottery_password`. | realm export, `application.yml` | **Blocking.** BE-1 sanitizes the export into a structure-only template and removes yml defaults (4.3, 4.7). Ops rotates realm keys, the client secret and the admin user in every non-local realm before go-live (13, go-live checklist). Backend adds an audience check (4.4). |
| 2.2 | `UserProvisioningFilter` logs the whole `Authentication` (JWT claims incl. email) at INFO on every request | `security/UserProvisioningFilter.java` | BE-1: log at DEBUG, log only `userId`/request URI, never the token. |
| 2.3 | **No `@EnableMethodSecurity` anywhere** → every `@PreAuthorize("hasRole('ADMIN')")` is ignored → `/api/v1/admin/**` is reachable by any authenticated user | `config/SecurityConfig.java` | BE-1: add `@EnableMethodSecurity` **and** a URL rule `/api/v1/admin/** → hasRole('ADMIN')` plus a convention test (4.4). CRITICAL. |
| 2.4 | `GlobalExceptionHandler.handleRuntimeException` would turn `AccessDeniedException` (and several framework exceptions) into a 500 | `exception/GlobalExceptionHandler.java` | BE-1: explicit handlers (9.3). |
| 2.5 | `BankSimulationService` credits wallet balances every 30 s for any `PROCESSING` deposit — no real payment | `service/BankSimulationService.java` | BE-1: bean only created when flag is on (default off). |
| 2.6 | `GamificationService.claimReward` reads progress without lock/version → concurrent claims can double-credit reputation and `profile.balance` | `service/GamificationService.java` | BE-1 fix (4.6). |
| 2.7 | Two parallel "balances": `user_profiles.balance` (credited by task currency rewards) and `wallets.balance` | models | Both frozen. Points are a new, separate ledger. |
| 2.8 | `@Async` on `GamificationEventListener` has no effect (no `@EnableAsync`) | `event/GamificationEventListener.java` | Not changed in P0 (noted). Do not rely on async events for points. |
| 2.9 | FE calls endpoints that do not exist on BE: `/api/v1/lotteries/**`, `/api/v1/dashboard/**` | `lottery-fe/src/api/lotteryService.ts`, `dashboardService.ts` | FE stops calling them when legacy is off (11.6). |
| 2.10 | Page JSON: BE uses `@EnableSpringDataWebSupport(pageSerializationMode = VIA_DTO)` → `{"content":[...],"page":{"size","number","totalElements","totalPages"}}`; FE `Page<T>` type assumes flat fields. The explicit annotation registers a `PageableHandlerMethodArgumentResolver`, so Boot's `SpringDataWebAutoConfiguration` backs off and `spring.data.web.pageable.max-page-size` is **ignored** (effective max 2000; checked in Boot 3.3.4). | `LotteryApplication.java`, `lottery-fe/src/types/wallet.ts` | New FE type `PagedResponse<T>` (11.3). BE-1 adds `WebPagingConfig` with a `PageableHandlerMethodArgumentResolverCustomizer` (max 100) (4.5). |
| 2.11 | CORS allowed headers do not include `X-Idempotency-Key`; no exposed headers | `application.yml`, `CorsConfig` | BE-1 adds them (4.4). |
| 2.12 | FE `authenticatedFetch` throws `Error(statusText)` and discards `ErrorResponse`; it triggers app-wide maintenance mode on **any 503** | `lottery-fe/src/api/client.ts` | FE adds `ApiError` (11.4). **No new endpoint may return 503.** |
| 2.13 | Liquibase: last changeset `017-fix-account-level-tiers.sql` (no `015`, and `017` has no formatted-SQL header). New files continue at `018`. | `db/changelog` | 5.1 |
| 2.14 | Baseline tests (results in `build/test-results`, run 2026-12-02 20:14 UTC): 41 run, 10 failed — `RoleSecurityTest` ×3 (`CorsConfig` bean missing in slice), `CompetitionEntryApprovalTest` ×4 (seed uses `COMPLETED`, not in `CompetitionStatus`), `UserFlowIntegrationTest` ×2 (expects a DB on `localhost:5434`), `UserProvisioningCacheTest` ×1. Docker/Testcontainers works (`LotteryApplicationTests` passes). | `src/test` | BE-1 fixes `RoleSecurityTest`. Nobody may increase the failure count. |
| 2.15 | FE `tsconfig.app.json` has `erasableSyntaxOnly: true` and `verbatimModuleSyntax: true` | `lottery-fe` | **No TS `enum`s, no constructor parameter properties**, use `import type`. Use string-literal unions / `as const` objects (existing pattern). |
| 2.16 | **Phone verification is bypassable and leaks secrets.** (a) `verification_codes` does not store the phone: request an OTP to your own phone, change `profile.phone`, confirm the old code → the new number is marked verified. (b) `user_profiles.phone` is not unique → one SIM verifies unlimited accounts. (c) No rate limit on send/confirm; codes regenerate without limit (brute force, SMS pumping later). (d) `MockSmsService` and `MockSmsNotificationService` log phone + OTP at INFO and are the only `SmsService` beans, also in production → real users can never verify. (e) Duplicate endpoint pair `/api/v1/users/me/phone/otp|verify` (`PhoneVerificationController` → `VerificationCodeService` → `SmsNotificationService`); the FE uses only `/api/v1/users/me/verification/phone/send|confirm`. | `UserVerificationService`, `PhoneVerificationController`, `VerificationCodeService`, `MockSms*` | BE-1 hardening (4.8); existing `phone_verified` flags are reset by migration 025. |
| 2.17 | Keycloak realm: `bruteForceProtected: false`; public client `lottery-frontend` has `directAccessGrantsEnabled: true` (password grant → scripted credential stuffing against `/token`). Voucher codes are delivered into the account, so account takeover = theft. | realm export | 4.7 (template + ops), re-auth on redemption (8.2). |
| 2.18 | `server.forward-headers-strategy: native` (planned in rev 1) with Tomcat's default `internal-proxies` regex trusts every private/loopback/CGNAT hop → X-Forwarded-For spoofable behind docker bridges, SNAT load balancers, k8s services. | Boot/Tomcat defaults | Default strategy `none`; explicit proxy regex + startup guard (4.3). |
| 2.19 | Profile country is stored as the **localized display name** (`ProfileEditModal.tsx:200` uses `value={name}`; `UserUpdateRequest.country` unvalidated; `user_profiles.country VARCHAR(20)`). Copying it into a `VARCHAR(2)` click column → 500; ISO-coded offer geo never matches. `ru.json` has no `countries` map (falls back to `en`). | FE profile modal, BE DTO | ISO alpha-2 contract + data migration (4.9). |
| 2.20 | Boot 3.3.4 `WebMvcTypeExcludeFilter` includes `WebMvcConfigurer` and `HandlerInterceptor` beans in every `@WebMvcTest` slice. | test slices | Interceptor is not a component; `WebMvcConfig` registers it only when the registry bean exists; shared `@ControllerSliceTest` (10.3, 12.2). |
| 2.21 | `/swagger-ui/**` and `/v3/api-docs/**` are public in every environment. | `SecurityConfig` | springdoc disabled unless `SWAGGER_ENABLED=true` (4.3). |
| 2.22 | Legacy money UI outside the wallet page: `ProfileHeader.tsx:53` shows `$wallet.balance` (and `ProfilePage` fetches the wallet), `ProfileStats.tsx:17,29` shows tickets purchased and `$totalWinnings`, admin `TaskFormModal.tsx:148` edits `rewardCurrency`; `WelcomePage` copy advertises lotteries/prizes. `TaskCard` shows `+{task.rewardPoints}` (reputation), easily confused with redeemable points. | `lottery-fe` | Hidden/relabelled (11.6). |

---

## 3. Glossary and units

* **Point**: integer unit (`BIGINT` / Java `long` / JSON number). **1,000 points = 1.00 USD of redemption face value.** Points are never shown as money to users and have no cash value.
* **Payout**: what the network pays the platform for a conversion, `DECIMAL(19,4)` in the network's `payout_currency`, normalized with `setScale(4, RoundingMode.HALF_UP)` **before** anything is computed or stored.
* **Margin**: fraction of the payout the platform keeps, `DECIMAL(5,4)`, e.g. `0.3000`.
* **Reward points** for a conversion: `floor(payout × pointsPerUnit[currency] × (1 − margin))`.
* **Hold**: `hold_until = received_at + max(network.hold_days, min(provider_recommended_delay_days, app.conversions.max-hold-days))`. The hold covers the *typical* reversal window only; it is not a guarantee.
* **Debt**: points a user owes after a reversal that happened after release and exceeded the AVAILABLE balance.
* **Conversion event**: one durable provider event (credit, reversal, reinstatement) or admin decision for one conversion reference; the conversion state is derived from the net of its events (7.6.2).
* **Review**: a conversion in status `UNDER_REVIEW` (credit recorded, no points posted) or with `review_required = true` (credited, frozen: never released or changed automatically until an admin acts).

**[DEVIATION] money scale.** AGENTS.md 3.10 asks for `DECIMAL(19,2)`. Network payouts are routinely sub-cent (survey payouts like `0.0125 USD`), so `payout_amount`/`offers.payout`/`max_payout_per_conversion` use `DECIMAL(19,4)`. These are *network-reported revenue figures*, not user balances; user balances are integer points. Redemption face values (`face_value`) use `DECIMAL(19,2)` per the rules. Any arithmetic uses `BigDecimal` with explicit `RoundingMode`; comparisons use `compareTo`.

---

## 4. Legacy freeze, secrets, security hardening (BE-1)

### 4.1 Config flags

New `@ConfigurationProperties(prefix = "app.features.legacy")` class `config/LegacyFeatureProperties` (all `boolean`, all default `false`). **All new `*Properties` classes in this spec follow the existing pattern of `CorsConfig`/`GameBalanceConfig`: `@Configuration @ConfigurationProperties(prefix = ...)` with Lombok `@Getter @Setter`** (no `@EnableConfigurationProperties` scanning).

| Property | Env var | Default | Guards |
|---|---|---|---|
| `app.features.legacy.deposits-enabled` | `FEATURE_LEGACY_DEPOSITS` | `false` | `WalletService.deposit` |
| `app.features.legacy.withdrawals-enabled` | `FEATURE_LEGACY_WITHDRAWALS` | `false` | `WalletService.withdraw` |
| `app.features.legacy.payment-methods-enabled` | `FEATURE_LEGACY_PAYMENT_METHODS` | `false` | `WalletService.addPaymentMethod` |
| `app.features.legacy.bank-simulation-enabled` | `FEATURE_LEGACY_BANK_SIMULATION` | `false` | `BankSimulationService` bean existence |
| `app.features.legacy.paid-competitions-enabled` | `FEATURE_LEGACY_PAID_COMPETITIONS` | `false` | `CompetitionService.joinCompetition` and `submitEntry` when the competition's `entryFee > 0`; `WalletService.spendForCompetition` (always) |
| `app.features.legacy.free-competitions-enabled` | `FEATURE_LEGACY_FREE_COMPETITIONS` | `false` | `CompetitionService.joinCompetition` and `submitEntry` when the competition's `entryFee == 0` |
| `app.features.legacy.task-currency-rewards-enabled` | `FEATURE_LEGACY_TASK_CURRENCY_REWARDS` | `false` | currency part of `GamificationService.claimReward` (reputation still awarded) |

### 4.2 Exact code changes

| File | Change |
|---|---|
| `service/BankSimulationService.java` | Add `@ConditionalOnProperty(prefix = "app.features.legacy", name = "bank-simulation-enabled", havingValue = "true")`. No other change. |
| `service/WalletService.java` | First statement of `deposit`, `withdraw`, `addPaymentMethod`: `if (!legacy.isXxxEnabled()) throw new FeatureDisabledException("deposits")` (resp. `"withdrawals"`, `"payment-methods"`). First statement of `spendForCompetition` (public, moves money; defence in depth): `if (!legacy.isPaidCompetitionsEnabled()) throw new FeatureDisabledException("competitions")`. Read endpoints (`getWalletSummary`, `getTransactions`, `getPaymentMethods`) unchanged. Also replace `jakarta.transaction.Transactional` with Spring's `org.springframework.transaction.annotation.Transactional` (consistency; not behavioural for these methods). |
| `service/CompetitionService.java` | Private helper `requireEntryEnabled(Competition c)`: `boolean paid = c.getEntryFee() != null && c.getEntryFee().compareTo(ZERO) > 0; if (!(paid ? legacy.isPaidCompetitionsEnabled() : legacy.isFreeCompetitionsEnabled())) throw new FeatureDisabledException("competitions")`. Called in `joinCompetition` and `submitEntry` right after the competition is loaded. Admin methods unchanged. |
| `service/GamificationService.java` | See 4.6. |
| `controller/WalletController.java`, `CompetitionController.java` | No change (the service throws; handler maps to 403 `FEATURE_DISABLED`). |
| Legacy data | **No data migration.** `wallets`, `transactions`, `payment_methods`, `user_profiles.balance/total_winnings`, competitions untouched. Existing `PROCESSING` transactions stay `PROCESSING` forever (bank job is off). |

`FeatureDisabledException` → HTTP **403**, `error = "FEATURE_DISABLED"`, message `"Feature disabled: <name>"`.

### 4.3 Secrets → env vars, client IP, Swagger (`application.yml`)

Rules: secrets get an **empty** default (`${VAR:}`) so the app/tests still start; non-secret local defaults (localhost URLs, usernames) are allowed. Components that need a secret fail closed when it is blank (network secret → postback `CONFIG_ERROR` 500; IP pepper → IP hash not stored + WARN once; BitLabs token → offerwall `404 OFFERWALL_UNAVAILABLE`).

**Client IP.** By default the app does **not** trust `X-Forwarded-*` at all (`remoteAddr` = TCP peer). Behind a reverse proxy, ops sets `SERVER_FORWARD_HEADERS_STRATEGY=native` **and** `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to a regex matching **only** the proxy/ingress addresses (e.g. `10\.0\.3\.17|10\.0\.3\.18`). The edge proxy must **overwrite** `X-Forwarded-For` with the TCP peer address (nginx: `proxy_set_header X-Forwarded-For $remote_addr;`, never `$proxy_add_x_forwarded_for`), and no hop between the edge and the app may pass a client-supplied value. `config/ForwardedHeadersGuard` (an `ApplicationRunner`/`@PostConstruct` bean) refuses to start (throws `IllegalStateException`) when the strategy is `native` and `server.tomcat.remoteip.internal-proxies` is blank, `^$`, or equal to Tomcat's default private-range regex. Postback IP allowlists, rate-limit IP keys and `clicks.ip_hash` all rely on this.

Target `src/main/resources/application.yml` (full file; keys not listed here are removed):

```yaml
server:
  port: ${SERVER_PORT:8088}
  # Default: X-Forwarded-* is NOT trusted (remoteAddr = TCP peer). See 4.3 "Client IP". ForwardedHeadersGuard enforces
  # an explicit proxy regex whenever the strategy is native.
  forward-headers-strategy: ${SERVER_FORWARD_HEADERS_STRATEGY:none}
  tomcat:
    remoteip:
      internal-proxies: ${SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES:^$}    # never-matching default
    # Defensive: BitLabs may send unreplaced/raw macro characters; never reject a callback at Tomcat level.
    relaxed-query-chars: ['[', ']', '|', '{', '}']

logging:
  level:
    com.game.lottery: ${LOG_LEVEL_APP:INFO}

spring:
  application:
    name: lottery-service
  datasource:
    url: ${SPRING_DATASOURCE_URL:jdbc:postgresql://localhost:5434/lottery_db}
    username: ${SPRING_DATASOURCE_USERNAME:lottery_user}
    password: ${SPRING_DATASOURCE_PASSWORD:}
    driver-class-name: org.postgresql.Driver
  liquibase:
    enabled: true
    change-log: classpath:db/changelog/db.changelog-master.yml
    liquibase-schema: public
    default-schema: lottery
    # Separate migration-owner credentials are set ONLY as env vars in deployed environments (SPRING_LIQUIBASE_USER /
    # SPRING_LIQUIBASE_PASSWORD, relaxed binding) — never here, so Testcontainers ITs keep using the main DataSource (13).
  jpa:
    hibernate:
      ddl-auto: none
    properties:
      hibernate:
        default_schema: lottery
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI:http://localhost:8080/realms/lottery}
          audiences: ${JWT_AUDIENCES:lottery-backend}      # requires the audience mapper from 4.7

springdoc:
  api-docs:
    enabled: ${SWAGGER_ENABLED:false}
  swagger-ui:
    enabled: ${SWAGGER_ENABLED:false}

management:
  endpoints:
    web:
      exposure:
        include: health,info
  endpoint:
    health:
      show-details: never

keycloak:
  auth-server-url: ${KEYCLOAK_AUTH_SERVER_URL:http://localhost:8080}
  realm: ${KEYCLOAK_REALM:lottery}
  resource: ${KEYCLOAK_RESOURCE:lottery-backend}
  credentials:
    secret: ${KEYCLOAK_CREDENTIALS_SECRET:}

app:
  cors:
    allowed-origins:
      - ${CORS_ALLOWED_ORIGIN:http://localhost:5173}
    allowed-methods: [GET, POST, PUT, DELETE, OPTIONS]
    allowed-headers: [Authorization, Content-Type, X-Requested-With, X-Idempotency-Key]
    exposed-headers: [Retry-After, X-Idempotent-Replayed, Location]
    allow-credentials: true

  security:
    reauth-max-age: PT5M          # max age of the token's auth_time for POST /redemptions and phone changes (8.2, 4.8)

  features:
    legacy:
      deposits-enabled: ${FEATURE_LEGACY_DEPOSITS:false}
      withdrawals-enabled: ${FEATURE_LEGACY_WITHDRAWALS:false}
      payment-methods-enabled: ${FEATURE_LEGACY_PAYMENT_METHODS:false}
      bank-simulation-enabled: ${FEATURE_LEGACY_BANK_SIMULATION:false}
      paid-competitions-enabled: ${FEATURE_LEGACY_PAID_COMPETITIONS:false}
      free-competitions-enabled: ${FEATURE_LEGACY_FREE_COMPETITIONS:false}
      task-currency-rewards-enabled: ${FEATURE_LEGACY_TASK_CURRENCY_REWARDS:false}

  db:
    lock-timeout: 5s              # SET LOCAL lock_timeout in every locking transaction (6.5)

  points:
    points-per-unit:          # points per 1.00 unit of payout currency BEFORE margin
      USD: 1000
      EUR: 1080               # manual FX, review monthly (Q6)
    min-margin: 0.20
    max-margin: 0.50
    min-hold-days: 7

  networks:
    public-base-url: ${APP_PUBLIC_API_BASE_URL:http://localhost:8088}   # scheme+host(+port) EXACTLY as registered at the network
    secrets:
      bitlabs: ${BITLABS_APP_SECRET:}
      # further networks: env APP_NETWORKS_SECRETS_<SECRETREF> binds to key <secretref> (lowercase); restart required

  postback:
    raw-log:
      full-max-chars: 2048        # raw_query cap for fully logged requests
      sampled-max-chars: 1024     # raw_query cap for sampled rows (rejected/unauthenticated traffic)
      sampled-per-minute: 10      # per network

  offerwall:
    bitlabs:
      enabled: ${BITLABS_ENABLED:false}
      network-code: bitlabs
      base-url: https://web.bitlabs.ai/
      app-token: ${BITLABS_APP_TOKEN:}
      theme: DARK
      display-mode: ${BITLABS_DISPLAY_MODE:}        # optional, e.g. "surveys,offers"
      iframe-hash-enabled: false                    # TODO(bitlabs): scheme not documented, see 7.4

  clicks:
    ip-hash-pepper: ${APP_CLICKS_IP_HASH_PEPPER:}
    attribution-window-days: 30
    geo-country-header: ${APP_CLICKS_GEO_COUNTRY_HEADER:}   # e.g. CF-IPCountry; only if the edge overwrites it (9.2)

  conversions:
    release-cron: ${APP_CONVERSIONS_RELEASE_CRON:0 */5 * * * *}
    release-batch-size: 200
    release-max-batches-per-run: 10
    max-release-attempts: 5
    max-hold-days: 180
    rematch-cron: ${APP_CONVERSIONS_REMATCH_CRON:0 45 3 * * *}

  redemption:
    min-points: ${APP_REDEMPTION_MIN_POINTS:5000}
    require-phone-verification: ${APP_REDEMPTION_REQUIRE_PHONE:true}
    min-account-age-days: 45
    matured-credit-age-days: 45
    min-matured-credit-share: 0.50
    max-points-per-day: 50000
    max-points-per-week: 100000
    face-value-points-per-unit:   # points per 1.00 unit of face currency (option price floor, 9.2)
      USD: 1000
      EUR: 1080
      UAH: 25                     # manual FX (~41.5 UAH/USD rounded against us), review monthly (Q6)
    price-tolerance: 0.05

  phone-verification:
    max-sends-per-hour: 3         # per user AND per phone number (durable, counted in verification_codes)
    max-sends-per-day: 10
    local-trunk-country-code: "380"   # "0XXXXXXXXX" -> "+380XXXXXXXXX" during E.164 normalization
    code-retention: P7D

  idempotency:
    ttl: PT24H
    in-progress-timeout: PT2M
    cleanup-cron: 0 17 * * * *

  ledger:
    integrity-check-cron: ${APP_LEDGER_INTEGRITY_CRON:0 30 3 * * *}

  rate-limit:
    enabled: ${APP_RATE_LIMIT_ENABLED:true}
    policies:
      click:       { capacity: 30,  refill-period: PT1M, key: USER }
      offerwall:   { capacity: 30,  refill-period: PT1M, key: USER }
      redemption:  { capacity: 10,  refill-period: PT1M, key: USER }
      otp-confirm: { capacity: 10,  refill-period: PT1H, key: USER }
      postback:    { capacity: 600, refill-period: PT1M, key: IP, skip-allowlisted-sources: true }
      read:        { capacity: 100, refill-period: PT1M, key: USER }

# Game balance configuration (unchanged)
game:
  balance:
    leveling-exponent: 1.5
    base-xp: 100
    max-level: 99
    verification-code-expiry-minutes: 5
    max-verification-attempts: 3
```

`spring.data.web.pageable.max-page-size` is intentionally absent (it has no effect, 2.10); the limit lives in `WebPagingConfig`.

`.env.example` additions (placeholders only): `SPRING_PROFILES_ACTIVE=local`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `KEYCLOAK_CREDENTIALS_SECRET=` (copy from the local Keycloak admin console after import), `APP_PUBLIC_API_BASE_URL`, `BITLABS_ENABLED`, `BITLABS_APP_TOKEN`, `BITLABS_APP_SECRET`, `APP_CLICKS_IP_HASH_PEPPER`, `LOG_LEVEL_APP`, `SWAGGER_ENABLED=true`, `SERVER_FORWARD_HEADERS_STRATEGY=none`. `docker-compose.yml` backend service: pass the same vars through and set `SPRING_PROFILES_ACTIVE=local` and `SWAGGER_ENABLED=true` (local only). Running outside compose: `SPRING_PROFILES_ACTIVE=local ./gradlew bootRun`.

### 4.4 Security config changes

`config/SecurityConfig.java`:

* Add `@EnableMethodSecurity` on the class.
* `authorizeHttpRequests`, in this order: `permitAll` for `"/api/public/**", "/api/v1/health", "/actuator/health", "/actuator/health/**", "/swagger-ui/**", "/v3/api-docs/**"` (springdoc is disabled outside local, so these 404 in prod); **`.requestMatchers("/api/v1/admin/**").hasRole("ADMIN")`**; `anyRequest().authenticated()`. Admin controllers additionally keep class-level `@PreAuthorize("hasRole('ADMIN')")` (two independent layers).
* CORS: also `configuration.setExposedHeaders(corsConfig.getExposedHeaders())`.
* JWT audience: Boot's `spring.security.oauth2.resourceserver.jwt.audiences` (exists in 3.3.4; no custom `JwtDecoder` bean exists today, so the auto-configured decoder applies it). Tokens without `aud` containing `lottery-backend` (e.g. `admin-cli`, `account` client tokens) are rejected with 401. The realm template adds the audience mapper (4.7).

`config/CorsConfig.java`: add `private List<String> exposedHeaders = List.of("Retry-After", "X-Idempotent-Replayed", "Location");` and add `"X-Idempotency-Key"` to the default `allowedHeaders`.

`security/UserProvisioningFilter.java`: replace the three INFO logs with one `log.debug("Provisioned userId={} uri={}", userId, request.getRequestURI())`; never log the `Authentication`/token.

`security/ReauthGuard` (new): `void requireRecentAuth(Jwt jwt)` — reads the `auth_time` claim (`jwt.getClaimAsInstant("auth_time")`); missing or older than `app.security.reauth-max-age` relative to `Instant.now(clock)` → `ReauthRequiredException` (403 `REAUTH_REQUIRED`). Fail closed: if Keycloak does not put `auth_time` into access tokens, redemption is impossible (caught by the smoke test, 13).

Fix `test/.../security/RoleSecurityTest.java`: annotate with the new shared `@ControllerSliceTest` (12.2), which imports `SecurityConfig` and `CorsConfig` (root cause of its 3 failures). With `@EnableMethodSecurity` it must now pass all 3 cases. `UserControllerTest` moves to `@ControllerSliceTest` too.

New `test/.../security/AdminControllerSecurityConventionTest` (plain JUnit, no Spring context): scans `com.game.lottery.controller` with `ClassPathScanningCandidateComponentProvider` for `@RestController` classes whose class-level `@RequestMapping` path starts with `/api/v1/admin` and asserts each has class-level `@PreAuthorize("hasRole('ADMIN')")`; also asserts no controller outside that prefix has a method path starting with `/api/v1/admin`.

Build (`build.gradle.kts`) additions:

```kotlin
implementation("org.springframework.boot:spring-boot-starter-actuator")
implementation("net.javacrumbs.shedlock:shedlock-spring:6.10.0")                 // 6.x = Spring Boot 3.3 line
implementation("net.javacrumbs.shedlock:shedlock-provider-jdbc-template:6.10.0")
implementation("com.bucket4j:bucket4j_jdk17-core:8.14.0")
```

(Checked on Maven Central 2026-12-02: ShedLock README compatibility table — 6.x supports Spring Boot 3.5/3.4/3.3, 7.x needs Boot ≥ 3.4. 6.10.0 was published 2025-08-20; 6.11.0 is only days old, so don't use it yet. bucket4j `bucket4j_jdk17-core` 8.14.0 was published 2024-08-18; the API used below exists since 8.x.)

### 4.5 New common infrastructure (BE-1)

* `config/ClockConfig` — `@Bean Clock clock() { return Clock.systemUTC(); }`. **All new code obtains "now" via `Instant.now(clock)`** (testable hold release).
* `config/SchedulingConfig` — `@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")` + `@Bean LockProvider lockProvider(DataSource ds)`:
  `new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder().withJdbcTemplate(new JdbcTemplate(ds)).withTableName("lottery.shedlock").usingDbTime().build())`. `@EnableScheduling` stays on `LotteryApplication`.
* **Job pattern (mandatory for every new scheduled job):** a thin `@Component` with `@Scheduled(cron = ...) @SchedulerLock(...)` whose only statement delegates to a service method taking `Instant now` (e.g. `ConversionHoldReleaseService.releaseDue(Instant now)`). Tests call the service, never the job (ShedLock's `lockAtLeastFor` would silently skip repeated calls). All crons are properties so ITs can disable them with Spring's disabled value `-`.
* `config/WebPagingConfig` — `@Bean PageableHandlerMethodArgumentResolverCustomizer pageableCustomizer() { return r -> { r.setMaxPageSize(100); r.setFallbackPageable(PageRequest.of(0, 20)); }; }` (Spring Data's `SpringDataWebConfiguration` applies customizer beans; `@EnableSpringDataWebSupport(VIA_DTO)` stays on `LotteryApplication`).
* `config/ForwardedHeadersGuard` — 4.3.
* `persistence/LockTimeouts` — `void apply()` runs `SET LOCAL lock_timeout = '<app.db.lock-timeout in ms>ms'` via `JdbcTemplate` on the current transaction's connection; `@Transactional(propagation = MANDATORY)`.
* `persistence/PgErrors` — `Optional<String> constraintName(Throwable)` and `Optional<String> sqlState(Throwable)` (unwraps to `org.postgresql.util.PSQLException`, reads `getServerErrorMessage().getConstraint()` / `getSQLState()`); used by every place that maps integrity errors (7.6, 8.2).
* `service/audit/AdminAuditService` — `void record(AdminAuditAction action, String entityType, UUID entityId, Object before, Object after, String reason)`, `@Transactional(propagation = MANDATORY)` (always in the same transaction as the admin change), serializes snapshots with the app `ObjectMapper`. Snapshots must never contain voucher codes, secrets or OTPs (use dedicated snapshot records, not entities).

### 4.6 `GamificationService.claimReward` double-credit fix (confirmed)

**Root cause.** `claimReward` loads `UserTaskProgress` without a lock (`findByUserIdAndTaskId`) and `UserTaskProgress`/`UserProfile` have no `@Version`. Two concurrent `POST /api/v1/tasks/{id}/claim` (double click, retry) can both observe `COMPLETED`; the second transaction reads the profile after the first commits and adds `rewardPoints` again (and `rewardCurrency` to `profile.balance`). Independent concurrent claims also lose updates on `reputation`.

**Fix (minimal):**

1. `UserTaskProgressRepository` — lock query **without** `join fetch` (a fetch join would make Postgres lock the shared `tasks` row too and serialize every user's claim of the same task):
   ```java
   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("select p from UserTaskProgress p where p.user.id = :userId and p.task.id = :taskId")
   Optional<UserTaskProgress> findByUserIdAndTaskIdForUpdate(@Param("userId") UUID userId, @Param("taskId") UUID taskId);
   ```
   The task is loaded afterwards via the lazy association (plain SELECT, no lock).
2. New `repository/UserProfileRepository extends JpaRepository<UserProfile, UUID>` with
   ```java
   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("select p from UserProfile p where p.userId = :userId")
   Optional<UserProfile> findByUserIdForUpdate(@Param("userId") UUID userId);
   ```
3. `claimReward`: `LockTimeouts.apply()` → lock progress (above) → if status != `COMPLETED` throw `TaskNotClaimableException` → set `CLAIMED` → lock profile via `findByUserIdForUpdate` (throw `UserNotFoundException` if absent) → reputation/level update as today → currency part only `if (legacy.isTaskCurrencyRewardsEnabled())` → save. Lock order is always progress row, then profile row.
4. Lost updates elsewhere (`processAction`, `syncUserData` save `UserTaskProgress`/`UserProfile` without a lock): add `@org.hibernate.annotations.DynamicUpdate` to both entities so each save writes only changed columns (a profile sync no longer overwrites `reputation`; a progress counter update no longer overwrites `status`). **No `@Version`** on these legacy entities: `syncUserData` runs on many parallel requests at first login and would start failing with optimistic-lock errors.
5. Tests: unit test (mocks) asserting the `ForUpdate` methods are used and currency is skipped when the flag is off; Testcontainers test: two threads claim the same completed task concurrently → exactly one succeeds, reputation increases exactly once; a second test: two **different** users claim the same task concurrently → both succeed without waiting on each other (proves the `tasks` row is not locked).

### 4.7 Keycloak realm hardening (BE-1 template + ops)

**Template (BE-1, committed).** `keycloak/import/lottery-realm.json` becomes a structure-only template:

1. Delete every `components."org.keycloak.keys.KeyProvider"` entry (`rsa-generated`, `rsa-enc-generated` if present, `hmac-generated-hs512`, `aes-generated`). Keycloak generates fresh keys on import.
2. Delete `clients[clientId=lottery-backend].secret` (Keycloak generates one on import; local developers copy it from the admin console into `KEYCLOAK_CREDENTIALS_SECRET`). Verify on a fresh `docker-compose up` that the client gets a secret.
3. Delete the human `admin` user (and any user with `credentials`). Keep `service-account-lottery-backend` (no credentials; it carries the `realm-management` role mappings `UserManagementService` needs).
4. Set `bruteForceProtected: true`, `failureFactor: 5`, `waitIncrementSeconds: 60`, `maxFailureWaitSeconds: 900`, `permanentLockout: false`.
5. `clients[clientId=lottery-frontend].directAccessGrantsEnabled: false` (no password grant from the public client).
6. Add an `oidc-audience-mapper` protocol mapper to `lottery-frontend` (`included.client.audience = lottery-backend`, `access.token.claim = true`) so access tokens carry `aud: lottery-backend` (4.4).
7. Ensure access tokens carry `auth_time` (Keycloak ≥ 25: the default `basic` client scope adds it; if the realm predates it, add the `basic` scope to `lottery-frontend`'s default scopes). Verify in the smoke test.
8. Local admin user: new git-ignored `keycloak/import/lottery-users-0.json` (Keycloak imports `<realm>-users-<n>.json` next to `<realm>-realm.json`); commit `keycloak/lottery-users-0.json.example` with a placeholder password `CHANGE_ME_LOCAL_ONLY`, `temporary: true`, and the `ADMIN` realm role. Add the path to `.gitignore`.
9. New unit test `RealmTemplateSecretsTest` (reads the JSON with Jackson): fails if it finds any `KeyProvider` component, any `privateKey`/`secret`/`certificate` key with a non-empty value, any `credentials` array, or `bruteForceProtected != true`, or `lottery-frontend.directAccessGrantsEnabled == true`.

The keys remain in git history; treat them as **compromised everywhere**. Rewriting history is optional once every realm is rotated.

**Ops (blocking, every non-local realm ever imported from this file):** add new `rsa-generated` (higher priority), `hmac-generated-hs512` and `aes-generated` providers, then **delete the old providers** (all tokens/sessions become invalid; users log in again) and confirm the `kid` at `/realms/lottery/protocol/openid-connect/certs` changed; regenerate the `lottery-backend` client secret and update `KEYCLOAK_CREDENTIALS_SECRET`; delete the `admin` user (or reset its password and remove `ADMIN`) and review all `ADMIN` role members; apply template items 4–7 in the admin console; "Sign out all active sessions".

### 4.8 Phone verification hardening (BE-1)

Goal: `phone_verified` means "this account controls this E.164 number, and no other active account does".

1. **Normalization** — `util/PhoneNumbers.toE164(String raw, String localTrunkCountryCode): Optional<String>`: strip spaces, `-`, `(`, `)`, `.`; leading `00` → `+`; `^0\d{9}$` → `"+" + localTrunkCountryCode + raw.substring(1)`; result must match `^\+[1-9]\d{7,14}$`, else empty. The profile update stores the normalized value when the user changes the phone; an unnormalizable phone → 400 `VALIDATION_FAILED`.
2. **OTP bound to the number** — migration 025 adds `verification_codes.phone_e164` and `consumed_at`. `initiatePhoneVerification`: normalize `profile.phone` (empty → 400 `VALIDATION_FAILED`); if an active `phone_verifications` row for that number belongs to another user → 409 `PHONE_ALREADY_IN_USE` (checked before sending, saves SMS cost); send caps (step 4); mark previous unconsumed codes of the user `consumed_at = now()` (supersede; **no delete** — rows are the durable send counter); insert the new code with `phone_e164`. `confirmPhoneVerification`: latest unconsumed, unexpired code of the user; attempts as today; **require `normalize(profile.phone) == code.phone_e164`** (else consume the code and 400 `VERIFICATION_CODE_INVALID` — the phone changed after sending); wrong/expired/exhausted code → 400 `VERIFICATION_CODE_INVALID`.
3. **One account per number** — on successful confirm, in one transaction: insert `phone_verifications(phone_e164, user_id, method='OTP')` unless an active row for `(phone, same user)` exists; a unique violation on `ux_phone_verifications_active_phone` (another user) → 409 `PHONE_ALREADY_IN_USE`; then `markPhoneVerified`. Bindings are **not** released when a user changes their phone (prevents freeing a number for a second, debt-evading account); only an admin can release one (step 6). A user may hold several bindings.
4. **Durable send caps** — before sending, count `verification_codes` rows with `type = PHONE_VERIFY` created in the last hour / 24 h for the user **and** separately for `phone_e164`; ≥ `max-sends-per-hour` or ≥ `max-sends-per-day` → `RateLimitExceededException(retryAfter = seconds until the oldest counted row leaves the window)` → 429 `RATE_LIMITED`. (`verification_codes.created_at` is a legacy `TIMESTAMP` written from `LocalDateTime.now()`; compare in that type.) Confirm is additionally limited by the in-memory `otp-confirm` bucket (10/h per user). With ≤ 10 sends/day × 3 attempts, brute force of a 6-digit code is infeasible. A daily ShedLock job (`verificationCodeCleanup`, delegate `VerificationCodeCleanupService.purge(now)`) deletes rows older than `code-retention`.
5. **No secrets in logs; fail closed in production** — `MockSmsService` gets `@Profile("local")`, logs `"Mock SMS to {}"` with the phone masked (`+380*****67`: keep `+`, first 3 and last 2 digits) and **never the message/code** (locally, read the code from `lottery.verification_codes`). New `DisabledSmsService implements SmsService` with `@Profile("!local")` throws `FeatureDisabledException("sms")` (403 `FEATURE_DISABLED`), so `/verification/phone/send` fails closed in non-local environments until a real provider exists (Q1). Delete the duplicate path: `PhoneVerificationController`, `VerificationCodeService` (+ `VerificationCodeServiceTest`), `notification/SmsNotificationService`, `notification/MockSmsNotificationService` (grep-verified: used only by the duplicate endpoint).
6. **Admin override** (the P0 way to verify real users while SMS is disabled) — `PUT /api/v1/admin/users/{userId}/phone-verification` `{ "verified": true|false, "reason": "string (required, ≤ 500)" }` → 200 `AdminPhoneVerificationDto`. `verified=true`: normalize the user's current profile phone (empty → 400 `VALIDATION_FAILED`), insert `phone_verifications(method='ADMIN', verified_by=admin)` (409 `PHONE_ALREADY_IN_USE` if bound to another user), set `phone_verified = true`. `verified=false`: set the flag false and release (`released_at`, `released_by`) the user's active binding for that number. Admin acting on themselves → 403 `SELF_ACTION_FORBIDDEN`. Audit `PHONE_VERIFICATION_OVERRIDE` (before/after flag, masked phone, reason). Ops procedure: verify by calling the number from the admin's phone, then use the override.
7. **Re-auth for phone changes** — when `PUT /api/v1/users/me` changes the phone, `ReauthGuard.requireRecentAuth(jwt)` (403 `REAUTH_REQUIRED`).
8. Migration 025 resets every existing `user_onboardings.phone_verified = TRUE` to `FALSE` (all were obtained through the bypassable mock flow).

### 4.9 Country as ISO-3166 alpha-2 (BE-1 + FE)

* BE: `UserUpdateRequest.country` gets `@Pattern(regexp = "^[A-Z]{2}$")` (null/blank allowed → stored as null). Migration 026 maps existing values to codes (generated once from the `countries` maps in `lottery-fe/src/locales/en.json` and `ua.json`, committed as a static `VALUES` list: `UPDATE lottery.user_profiles p SET country = v.code FROM (VALUES ('afghanistan','AF'), ('афганістан','AF'), ...) v(name, code) WHERE lower(trim(p.country)) = v.name;` then `UPDATE lottery.user_profiles SET country = NULL WHERE country IS NOT NULL AND country !~ '^[A-Z]{2}$';`).
* Defensive everywhere the profile country is used (offer filter, clicks): use it only if it matches `^[A-Z]{2}$`, otherwise treat as null.
* FE: `ProfileEditModal` uses `value={code}` and shows `t('countries.' + code)`; profile display renders `t('countries.' + code, { defaultValue: code })`; add the `countries` map to `ru.json` (copy of the 194 codes with Russian names; until translated, i18next falls back to `en`).

---

## 5. Data model

All new tables live in schema `lottery`. All timestamps are `TIMESTAMPTZ` mapped to `java.time.Instant`. All PKs are `UUID` generated in Java (`@GeneratedValue(strategy = GenerationType.UUID)` or `UUID.randomUUID()`), except fixed seed rows. Entities that are user/admin editable extend `model/Auditable` (columns `created_at`, `modified_at`, `created_by`, `modified_by`). Append-only entities do not extend `Auditable` and are annotated `@org.hibernate.annotations.Immutable`; their tables get the `forbid_mutation` trigger from 019.

Postgres arrays (`TEXT[]`) map to `List<String>` with `@JdbcTypeCode(SqlTypes.ARRAY)`; JSONB maps with `@JdbcTypeCode(SqlTypes.JSON)` (Hibernate 6.5, Spring Boot 3.3).

### 5.1 Liquibase files

Author id for all new changesets: `offerwall-mvp`. Every file starts with `--liquibase formatted sql`. Function/trigger bodies need `splitStatements:false` (like `001-2-functions`). Append to `db/changelog/db.changelog-master.yml`, after the `017` include, in this order:

```yaml
  - include:
      file: db/changelog/changeset/018-create-shedlock.sql
  - include:
      file: db/changelog/changeset/019-create-points-ledger.sql
  - include:
      file: db/changelog/changeset/020-create-networks-offers-clicks.sql
  - include:
      file: db/changelog/changeset/021-create-conversions-and-events.sql
  - include:
      file: db/changelog/changeset/022-create-redemptions.sql
  - include:
      file: db/changelog/changeset/023-create-idempotency-keys.sql
  - include:
      file: db/changelog/changeset/024-create-admin-audit-log.sql
  - include:
      file: db/changelog/changeset/025-harden-phone-verification.sql
  - include:
      file: db/changelog/changeset/026-normalize-profile-country.sql
  - include:
      file: db/changelog/changeset/027-seed-bitlabs-network.sql
```

**All schema changes (018–027) and all JPA entities/repositories/enums are delivered in BE-1**, so BE-2 never edits migrations in parallel.

### 5.2 `018-create-shedlock.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:018-create-shedlock
CREATE TABLE IF NOT EXISTS lottery.shedlock (
    name       VARCHAR(64)  NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
```

**[DEVIATION]** `TIMESTAMP` (not `TIMESTAMPTZ`) is ShedLock's documented Postgres DDL; with `usingDbTime()` it stores UTC.

### 5.3 `019-create-points-ledger.sql`

```sql
--liquibase formatted sql

--changeset offerwall-mvp:019-1-points-ledger-tables
CREATE TABLE lottery.points_accounts (
    id          UUID PRIMARY KEY,
    user_id     UUID NULL REFERENCES lottery.users(id),
    type        VARCHAR(32) NOT NULL,
    balance     BIGINT NOT NULL DEFAULT 0,
    version     BIGINT NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    modified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_points_accounts_type CHECK (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED','USER_DEBT',
                                                     'SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT')),
    CONSTRAINT ck_points_accounts_owner CHECK (
        (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED','USER_DEBT') AND user_id IS NOT NULL)
        OR (type IN ('SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT') AND user_id IS NULL)),
    CONSTRAINT ck_points_accounts_balance_sign CHECK (
        (type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED') AND balance >= 0)
        OR (type = 'USER_DEBT' AND balance <= 0)
        OR (type IN ('SYSTEM_ISSUANCE','SYSTEM_REDEMPTION_PAYOUT') AND balance = 0)),
    CONSTRAINT uk_points_accounts_user_type UNIQUE (user_id, type)
);
CREATE UNIQUE INDEX ux_points_accounts_system_type ON lottery.points_accounts(type) WHERE user_id IS NULL;

CREATE TABLE lottery.points_transactions (
    id              UUID PRIMARY KEY,
    type            VARCHAR(40) NOT NULL,
    reference_type  VARCHAR(32) NOT NULL,
    reference_id    UUID NOT NULL,
    idempotency_key VARCHAR(160) NOT NULL,
    description     VARCHAR(255),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      UUID NULL,
    CONSTRAINT uk_points_transactions_idem UNIQUE (idempotency_key),
    CONSTRAINT ck_points_transactions_type CHECK (type IN ('CONVERSION_PENDING_CREDIT','CONVERSION_RELEASE',
        'CONVERSION_REVERSAL_PENDING','CONVERSION_REVERSAL_CLAWBACK','CONVERSION_REINSTATE_CREDIT',
        'REDEMPTION_RESERVE','REDEMPTION_FULFILL','REDEMPTION_RELEASE')),
    CONSTRAINT ck_points_transactions_ref CHECK (reference_type IN ('CONVERSION','REDEMPTION'))
);
CREATE INDEX idx_points_transactions_reference ON lottery.points_transactions(reference_type, reference_id);

CREATE TABLE lottery.points_ledger_entries (
    id             UUID PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES lottery.points_transactions(id),
    account_id     UUID NOT NULL REFERENCES lottery.points_accounts(id),
    amount         BIGINT NOT NULL,
    balance_after  BIGINT NULL,          -- set for user accounts, NULL for system accounts
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_points_entries_amount_nonzero CHECK (amount <> 0),
    CONSTRAINT uk_points_entries_txn_account UNIQUE (transaction_id, account_id)
);
CREATE INDEX idx_points_entries_account_created ON lottery.points_ledger_entries(account_id, created_at DESC);

--changeset offerwall-mvp:019-2-points-ledger-triggers splitStatements:false
CREATE OR REPLACE FUNCTION lottery.forbid_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Table % is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER tr_points_entries_immutable BEFORE UPDATE OR DELETE ON lottery.points_ledger_entries
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
CREATE TRIGGER tr_points_transactions_immutable BEFORE UPDATE OR DELETE ON lottery.points_transactions
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();

CREATE OR REPLACE FUNCTION lottery.check_points_txn_balanced() RETURNS trigger AS $$
DECLARE
    s BIGINT;
    c INT;
BEGIN
    SELECT COALESCE(SUM(amount), 0), COUNT(*) INTO s, c
      FROM lottery.points_ledger_entries WHERE transaction_id = NEW.transaction_id;
    IF s <> 0 OR c < 2 THEN
        RAISE EXCEPTION 'Unbalanced points transaction % (sum=%, entries=%)', NEW.transaction_id, s, c;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER tr_points_entries_balanced
    AFTER INSERT ON lottery.points_ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION lottery.check_points_txn_balanced();

--changeset offerwall-mvp:019-3-seed-system-accounts
INSERT INTO lottery.points_accounts (id, user_id, type, balance) VALUES
    ('00000000-0000-0000-0000-000000000001', NULL, 'SYSTEM_ISSUANCE', 0),
    ('00000000-0000-0000-0000-000000000002', NULL, 'SYSTEM_REDEMPTION_PAYOUT', 0);
```

Test note: ledger tables cannot be cleaned with `DELETE` (trigger). Tests use fresh random users per test, or `TRUNCATE ... CASCADE` (row triggers do not fire on TRUNCATE).

### 5.4 `020-create-networks-offers-clicks.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:020-create-networks-offers-clicks
CREATE TABLE lottery.advertiser_networks (
    id                        UUID PRIMARY KEY,
    code                      VARCHAR(32)   NOT NULL,
    name                      VARCHAR(120)  NOT NULL,
    adapter_type              VARCHAR(16)   NOT NULL,
    secret_ref                VARCHAR(32)   NOT NULL,
    allowed_ips               TEXT[]        NOT NULL DEFAULT '{}',
    payout_currency           VARCHAR(3)    NOT NULL DEFAULT 'USD',
    platform_margin           DECIMAL(5,4)  NOT NULL,
    hold_days                 INT           NOT NULL,
    max_payout_per_conversion DECIMAL(19,4) NOT NULL,
    postback_mode             VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',   -- kill switch (7.6)
    active                    BOOLEAN       NOT NULL DEFAULT TRUE,       -- exposure to users only
    postback_config           JSONB         NULL,
    version                   BIGINT        NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                UUID,
    modified_by               UUID,
    CONSTRAINT uk_advertiser_networks_code UNIQUE (code),
    CONSTRAINT uk_advertiser_networks_secret_ref UNIQUE (secret_ref),
    CONSTRAINT ck_networks_code CHECK (code ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_secret_ref CHECK (secret_ref ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_adapter CHECK (adapter_type IN ('BITLABS','GENERIC')),
    CONSTRAINT ck_networks_currency CHECK (payout_currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_networks_margin CHECK (platform_margin >= 0 AND platform_margin < 1),
    CONSTRAINT ck_networks_hold CHECK (hold_days BETWEEN 1 AND 180),
    CONSTRAINT ck_networks_max_payout CHECK (max_payout_per_conversion > 0),
    CONSTRAINT ck_networks_postback_mode CHECK (postback_mode IN ('ACTIVE','QUARANTINE','DISABLED'))
);

CREATE TABLE lottery.offers (
    id                        UUID PRIMARY KEY,
    network_id                UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    external_id               VARCHAR(128)  NOT NULL,
    title                     VARCHAR(255)  NOT NULL,
    description               TEXT          NULL,
    image_url                 VARCHAR(500)  NULL,
    tracking_url_template     VARCHAR(2048) NOT NULL,
    payout                    DECIMAL(19,4) NOT NULL,
    reward_points             BIGINT        NOT NULL,
    max_conversions_per_click INT           NOT NULL DEFAULT 1,
    max_conversions_per_user  INT           NULL,                       -- NULL = unlimited
    country_codes             TEXT[]        NOT NULL DEFAULT '{}',      -- empty = all countries
    active                    BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order                INT           NOT NULL DEFAULT 0,
    version                   BIGINT        NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                UUID,
    modified_by               UUID,
    CONSTRAINT uk_offers_network_external UNIQUE (network_id, external_id),
    CONSTRAINT ck_offers_payout CHECK (payout > 0),
    CONSTRAINT ck_offers_reward CHECK (reward_points > 0),
    CONSTRAINT ck_offers_caps CHECK (max_conversions_per_click BETWEEN 1 AND 100
                                     AND (max_conversions_per_user IS NULL OR max_conversions_per_user >= 1)),
    CONSTRAINT ck_offers_tracking CHECK (tracking_url_template LIKE 'https://%'
                                         AND position('{click_id}' IN tracking_url_template) > 0)
);
CREATE INDEX idx_offers_active_sort ON lottery.offers(active, sort_order);
CREATE INDEX idx_offers_network ON lottery.offers(network_id);

CREATE TABLE lottery.clicks (
    click_id             UUID PRIMARY KEY,            -- the value substituted into {click_id}
    user_id              UUID NOT NULL REFERENCES lottery.users(id),
    offer_id             UUID NOT NULL REFERENCES lottery.offers(id),
    network_id           UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    ip_hash              VARCHAR(64)  NULL,           -- hex HMAC-SHA256(pepper, ip); NULL if pepper not configured
    user_agent           VARCHAR(512) NULL,
    profile_country_code VARCHAR(2)   NULL,           -- user profile at click time, only if ^[A-Z]{2}$
    ip_country_code      VARCHAR(2)   NULL,           -- from app.clicks.geo-country-header, only if ^[A-Z]{2}$
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_clicks_user_created ON lottery.clicks(user_id, created_at DESC);
CREATE INDEX idx_clicks_offer_created ON lottery.clicks(offer_id, created_at DESC);

CREATE TABLE lottery.offerwall_identities (
    id           UUID PRIMARY KEY,
    user_id      UUID        NOT NULL REFERENCES lottery.users(id),
    network_id   UUID        NOT NULL REFERENCES lottery.advertiser_networks(id),
    external_uid VARCHAR(32) NOT NULL,                -- random 128-bit, base62, 22 chars; sent to the provider as uid
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    unlinked_at  TIMESTAMPTZ NULL,                    -- set on anonymisation (P1); callbacks then resolve to UNKNOWN_USER
    CONSTRAINT uk_offerwall_identities_user UNIQUE (user_id, network_id),
    CONSTRAINT uk_offerwall_identities_uid UNIQUE (network_id, external_uid),
    CONSTRAINT ck_offerwall_identities_uid CHECK (external_uid ~ '^[A-Za-z0-9]{22}$')
);
```

`postback_config` JSON shape (GENERIC adapter only; `NULL` for BITLABS) — Java record `model/GenericPostbackConfig`:

```json
{
  "clickIdParam": "click_id",
  "txnIdParam": "txn_id",
  "payoutParam": "payout",
  "currencyParam": null,
  "statusParam": "status",
  "approvedValues": ["approved", "1"],
  "pendingValues": ["pending", "0"],
  "reversedValues": ["rejected", "declined", "reversed", "-1"],
  "signatureMode": "HMAC_SHA256",
  "signatureParam": "sig",
  "redactParams": []
}
```

Required: `clickIdParam`, `txnIdParam`, `signatureMode` (`TOKEN` | `HMAC_SHA256`; there is **no** unsigned mode), `signatureParam`. All `*Param` names match `^[A-Za-z0-9_]{1,64}$` and are pairwise distinct. If `statusParam` is null every postback is an approval. Status matching is case-insensitive. `redactParams`: extra parameter names whose values are replaced by `***` before the raw query is stored or logged (the TOKEN `signatureParam` is always redacted). `TOKEN` requires a non-empty `allowedIps`; `HMAC_SHA256` is the default in the admin form.

### 5.5 `021-create-conversions-and-events.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:021-1-conversions-and-events
CREATE TABLE lottery.postback_events (              -- raw diagnostic log; NOT used for dedup (may be purged, 5.12)
    id                 UUID PRIMARY KEY,
    network_id         UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    received_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    remote_ip          VARCHAR(45)   NOT NULL,
    http_method        VARCHAR(8)    NOT NULL,
    raw_query          VARCHAR(2048) NULL,      -- redacted (7.6 step 7), truncated to the raw-log caps
    sampled            BOOLEAN       NOT NULL DEFAULT FALSE,   -- true = truncated row for rejected traffic
    user_agent         VARCHAR(512)  NULL,
    signature_valid    BOOLEAN       NULL,
    ip_allowed         BOOLEAN       NULL,
    event_kind         VARCHAR(16)   NULL,
    provider_event_key VARCHAR(160)  NULL,
    conversion_ref     VARCHAR(128)  NULL,
    processing_status  VARCHAR(32)   NOT NULL,
    error_message      VARCHAR(1000) NULL,
    conversion_id      UUID          NULL,      -- informational, no FK (raw log is purged independently)
    processed_at       TIMESTAMPTZ   NULL,
    CONSTRAINT ck_postback_events_kind CHECK (event_kind IS NULL OR event_kind IN
        ('CREDIT','REVERSAL','REINSTATEMENT','IGNORE','NEEDS_REVIEW')),
    CONSTRAINT ck_postback_events_status CHECK (processing_status IN ('RECEIVED','APPLIED','DUPLICATE','IGNORED',
        'NEEDS_REVIEW','UNKNOWN_USER','UNKNOWN_CLICK','UNMATCHED','REJECTED_IP','REJECTED_SIGNATURE','REJECTED_DISABLED',
        'INVALID_REQUEST','CONFIG_ERROR','INTERNAL_ERROR'))
);
CREATE INDEX idx_postback_events_received ON lottery.postback_events(received_at DESC);
CREATE INDEX idx_postback_events_status ON lottery.postback_events(processing_status, received_at DESC);
CREATE INDEX idx_postback_events_network ON lottery.postback_events(network_id, received_at DESC);

CREATE TABLE lottery.conversions (
    id                      UUID PRIMARY KEY,
    network_id              UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    user_id                 UUID NOT NULL REFERENCES lottery.users(id),
    offer_id                UUID NULL REFERENCES lottery.offers(id),
    click_id                UUID NULL REFERENCES lottery.clicks(click_id),
    external_txn_id         VARCHAR(128)  NOT NULL,     -- the conversion reference (BitLabs tx / GENERIC txn)
    external_offer_id       VARCHAR(128)  NULL,
    offer_name              VARCHAR(255)  NULL,         -- GENERIC: offer.title snapshot; BITLABS: NULL (not requested, 7.3)
    payout_amount           DECIMAL(19,4) NOT NULL,
    payout_currency         VARCHAR(3)    NOT NULL,
    margin_applied          DECIMAL(5,4)  NOT NULL,
    reward_points           BIGINT        NOT NULL,
    status                  VARCHAR(16)   NOT NULL,
    cycle                   INT           NOT NULL DEFAULT 0,
    hold_until              TIMESTAMPTZ   NOT NULL,
    approved_at             TIMESTAMPTZ   NULL,
    reversed_at             TIMESTAMPTZ   NULL,
    reversal_reason         VARCHAR(255)  NULL,
    clawback_points         BIGINT        NOT NULL DEFAULT 0,
    debt_points             BIGINT        NOT NULL DEFAULT 0,
    review_required         BOOLEAN       NOT NULL DEFAULT FALSE,   -- credited but frozen until an admin acts
    review_reason           VARCHAR(255)  NULL,
    review_dismissed_at     TIMESTAMPTZ   NULL,
    release_attempts        INT           NOT NULL DEFAULT 0,
    next_release_attempt_at TIMESTAMPTZ   NULL,
    last_release_error      VARCHAR(500)  NULL,
    version                 BIGINT        NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at             TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by              UUID,
    modified_by             UUID,
    CONSTRAINT uk_conversions_network_txn UNIQUE (network_id, external_txn_id),
    CONSTRAINT ck_conversions_status CHECK (status IN ('PENDING','APPROVED','REVERSED','UNDER_REVIEW','REJECTED')),
    CONSTRAINT ck_conversions_points CHECK (reward_points >= 0),
    CONSTRAINT ck_conversions_payout CHECK (payout_amount >= 0),
    CONSTRAINT ck_conversions_clawback CHECK (clawback_points >= 0 AND debt_points >= 0),
    CONSTRAINT ck_conversions_review CHECK (NOT review_required OR status IN ('PENDING','APPROVED'))
);
CREATE INDEX idx_conversions_release ON lottery.conversions(hold_until, id) WHERE status = 'PENDING' AND review_required = FALSE;
CREATE INDEX idx_conversions_user_created ON lottery.conversions(user_id, created_at DESC);
CREATE INDEX idx_conversions_network_status ON lottery.conversions(network_id, status);
CREATE INDEX idx_conversions_click ON lottery.conversions(click_id) WHERE click_id IS NOT NULL;
CREATE INDEX idx_conversions_user_offer ON lottery.conversions(user_id, offer_id) WHERE offer_id IS NOT NULL;
CREATE INDEX idx_conversions_review_queue ON lottery.conversions(created_at) WHERE status = 'UNDER_REVIEW' OR review_required;

-- Durable, append-only provider/admin events per conversion reference. Dedup + ordering source of truth (7.6.2).
CREATE TABLE lottery.conversion_events (
    id                 UUID PRIMARY KEY,
    network_id         UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    provider_event_key VARCHAR(160)  NOT NULL,   -- "<KIND>:<provider tx>" or "ADMIN:<uuid>"
    conversion_ref     VARCHAR(128)  NOT NULL,   -- = conversions.external_txn_id this event belongs to
    kind               VARCHAR(16)   NOT NULL,
    source             VARCHAR(16)   NOT NULL,
    signed_amount      DECIMAL(19,4) NULL,       -- as reported (scale 4); NULL if the provider sent none
    raw_type           VARCHAR(32)   NULL,       -- provider type/status value, informational
    postback_event_id  UUID          NULL,       -- informational, no FK
    created_by         UUID          NULL,       -- admin for source = ADMIN
    received_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uk_conversion_events_key UNIQUE (network_id, provider_event_key),
    CONSTRAINT ck_conversion_events_kind CHECK (kind IN ('CREDIT','REVERSAL','REINSTATEMENT')),
    CONSTRAINT ck_conversion_events_source CHECK (source IN ('POSTBACK','ADMIN'))
);
CREATE INDEX idx_conversion_events_ref ON lottery.conversion_events(network_id, conversion_ref, received_at, id);

CREATE TABLE lottery.conversion_status_history (
    id                    UUID PRIMARY KEY,
    conversion_id         UUID         NOT NULL REFERENCES lottery.conversions(id),
    from_status           VARCHAR(16)  NULL,
    to_status             VARCHAR(16)  NOT NULL,
    review_required       BOOLEAN      NOT NULL,
    cycle                 INT          NOT NULL,
    reason                VARCHAR(255) NULL,
    conversion_event_id   UUID         NULL,
    points_transaction_id UUID         NULL,
    actor_id              UUID         NULL,       -- NULL = system
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_conversion_status_history_conv ON lottery.conversion_status_history(conversion_id, created_at);

--changeset offerwall-mvp:021-2-conversion-events-immutable splitStatements:false
CREATE TRIGGER tr_conversion_events_immutable BEFORE UPDATE OR DELETE ON lottery.conversion_events
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
CREATE TRIGGER tr_conversion_status_history_immutable BEFORE UPDATE OR DELETE ON lottery.conversion_status_history
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
```

Every change of `conversions.status`, `cycle` or `review_required` inserts one `conversion_status_history` row in the same transaction (`ConversionHistoryRecorder`). The conversion row keeps only the current values (e.g. `reversed_at`/`reversal_reason` are cleared on reinstatement); the history table and the ledger keep the past.

### 5.6 `022-create-redemptions.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:022-create-redemptions
CREATE TABLE lottery.redemption_options (
    id            UUID PRIMARY KEY,
    code          VARCHAR(64)   NOT NULL,
    title         VARCHAR(255)  NOT NULL,
    description   TEXT          NULL,
    points_cost   BIGINT        NOT NULL,
    face_value    DECIMAL(19,2) NOT NULL,
    face_currency VARCHAR(3)    NOT NULL,
    image_url     VARCHAR(500)  NULL,
    active        BOOLEAN       NOT NULL DEFAULT FALSE,
    sort_order    INT           NOT NULL DEFAULT 0,
    version       BIGINT        NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by    UUID,
    modified_by   UUID,
    CONSTRAINT uk_redemption_options_code UNIQUE (code),
    CONSTRAINT ck_redemption_options_code CHECK (code ~ '^[A-Z0-9_]{2,64}$'),
    CONSTRAINT ck_redemption_options_cost CHECK (points_cost > 0),
    CONSTRAINT ck_redemption_options_face CHECK (face_value > 0),
    CONSTRAINT ck_redemption_options_currency CHECK (face_currency ~ '^[A-Z]{3}$')
);

CREATE TABLE lottery.redemption_requests (
    id                    UUID PRIMARY KEY,
    user_id               UUID          NOT NULL REFERENCES lottery.users(id),
    option_id             UUID          NOT NULL REFERENCES lottery.redemption_options(id),
    points_cost           BIGINT        NOT NULL,      -- snapshot
    face_value            DECIMAL(19,2) NOT NULL,      -- snapshot
    face_currency         VARCHAR(3)    NOT NULL,      -- snapshot
    status                VARCHAR(16)   NOT NULL,
    voucher_code          VARCHAR(512)  NULL,          -- sensitive: never logged, masked in lists (9.2)
    fulfillment_reference VARCHAR(255)  NULL,
    rejection_reason      VARCHAR(500)  NULL,
    admin_note            VARCHAR(1000) NULL,
    decided_by            UUID          NULL,
    decided_at            TIMESTAMPTZ   NULL,
    reserve_txn_id        UUID          NULL REFERENCES lottery.points_transactions(id),
    settle_txn_id         UUID          NULL REFERENCES lottery.points_transactions(id),
    version               BIGINT        NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by            UUID,
    modified_by           UUID,
    CONSTRAINT ck_redemption_requests_status CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    CONSTRAINT ck_redemption_requests_cost CHECK (points_cost > 0),
    CONSTRAINT ck_redemption_requests_not_self CHECK (decided_by IS NULL OR decided_by <> user_id)
);
CREATE UNIQUE INDEX ux_redemptions_one_pending_per_user ON lottery.redemption_requests(user_id) WHERE status = 'PENDING';
CREATE INDEX idx_redemptions_user_created ON lottery.redemption_requests(user_id, created_at DESC);
CREATE INDEX idx_redemptions_status_created ON lottery.redemption_requests(status, created_at);
```

No seed options (prices are a business decision); admins create them (FE admin page, 11.6). Option changes are kept in `admin_audit_log` (before/after).

### 5.7 `023-create-idempotency-keys.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:023-create-idempotency-keys
CREATE TABLE lottery.idempotency_keys (
    id                  UUID PRIMARY KEY,
    user_id             UUID         NOT NULL REFERENCES lottery.users(id),
    scope               VARCHAR(64)  NOT NULL,      -- e.g. 'REDEMPTION_CREATE'
    idem_key            VARCHAR(128) NOT NULL,
    request_fingerprint VARCHAR(64)  NOT NULL,      -- hex SHA-256 of canonical request
    status              VARCHAR(16)  NOT NULL,
    response_status     INT          NULL,
    response_body       TEXT         NULL,          -- JSON of the response DTO
    response_location   VARCHAR(255) NULL,          -- Location header to replay
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_idempotency_keys UNIQUE (user_id, scope, idem_key),
    CONSTRAINT ck_idempotency_status CHECK (status IN ('IN_PROGRESS','COMPLETED'))
);
CREATE INDEX idx_idempotency_keys_expires ON lottery.idempotency_keys(expires_at);
```

### 5.8 `024-create-admin-audit-log.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:024-1-create-admin-audit-log
CREATE TABLE lottery.admin_audit_log (
    id           UUID PRIMARY KEY,
    actor_id     UUID         NOT NULL,
    action       VARCHAR(64)  NOT NULL,
    entity_type  VARCHAR(40)  NOT NULL,      -- NETWORK | OFFER | REDEMPTION_OPTION | REDEMPTION | CONVERSION | USER
    entity_id    UUID         NULL,
    before_state JSONB        NULL,
    after_state  JSONB        NULL,
    reason       VARCHAR(500) NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_admin_audit_entity ON lottery.admin_audit_log(entity_type, entity_id, created_at DESC);
CREATE INDEX idx_admin_audit_created ON lottery.admin_audit_log(created_at DESC);

--changeset offerwall-mvp:024-2-admin-audit-log-immutable splitStatements:false
CREATE TRIGGER tr_admin_audit_log_immutable BEFORE UPDATE OR DELETE ON lottery.admin_audit_log
    FOR EACH ROW EXECUTE FUNCTION lottery.forbid_mutation();
```

Written by `AdminAuditService` (4.5) for: network create/update (incl. `platform_margin`, `hold_days`, `secret_ref`, `allowed_ips`, `postback_config`, `postback_mode`, `max_payout_per_conversion`), offer create/update (payout, reward, caps), redemption option create/update, redemption approve/reject, full voucher view, conversion review, phone verification override.

### 5.9 `025-harden-phone-verification.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:025-harden-phone-verification
ALTER TABLE lottery.verification_codes ADD COLUMN phone_e164 VARCHAR(16) NULL;
ALTER TABLE lottery.verification_codes ADD COLUMN consumed_at TIMESTAMPTZ NULL;
CREATE INDEX idx_verification_codes_user_type_created ON lottery.verification_codes(user_id, type, created_at);
CREATE INDEX idx_verification_codes_phone_created ON lottery.verification_codes(phone_e164, created_at);

CREATE TABLE lottery.phone_verifications (
    id          UUID PRIMARY KEY,
    phone_e164  VARCHAR(16)  NOT NULL,
    user_id     UUID         NOT NULL REFERENCES lottery.users(id),
    method      VARCHAR(16)  NOT NULL,
    verified_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    verified_by UUID         NULL,           -- admin for method = ADMIN
    released_at TIMESTAMPTZ  NULL,
    released_by UUID         NULL,
    CONSTRAINT ck_phone_verifications_e164 CHECK (phone_e164 ~ '^\+[1-9][0-9]{7,14}$'),
    CONSTRAINT ck_phone_verifications_method CHECK (method IN ('OTP','ADMIN'))
);
CREATE UNIQUE INDEX ux_phone_verifications_active_phone ON lottery.phone_verifications(phone_e164) WHERE released_at IS NULL;
CREATE INDEX idx_phone_verifications_user ON lottery.phone_verifications(user_id);

-- All existing verifications came from the bypassable mock flow (2.16).
UPDATE lottery.user_onboardings SET phone_verified = FALSE WHERE phone_verified = TRUE;
```

### 5.10 `026-normalize-profile-country.sql`

See 4.9 (static `VALUES` mapping generated from the FE `countries` maps, then NULL for anything that is not `^[A-Z]{2}$`). One changeset `offerwall-mvp:026-normalize-profile-country`.

### 5.11 `027-seed-bitlabs-network.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:027-seed-bitlabs-network
INSERT INTO lottery.advertiser_networks
    (id, code, name, adapter_type, secret_ref, allowed_ips, payout_currency, platform_margin, hold_days,
     max_payout_per_conversion, postback_mode, active, postback_config)
VALUES
    (gen_random_uuid(), 'bitlabs', 'BitLabs', 'BITLABS', 'bitlabs',
     '{20.76.54.40/29,18.199.243.90,18.157.62.114,18.193.24.206}', 'USD', 0.3000, 30, 20.0000, 'ACTIVE', TRUE, NULL);
```

(IPs and the 30-day window come from the BitLabs docs, see 7.3. `max_payout_per_conversion = 20 USD` is a starting cap; anything above goes to review — tune from data, Q13.)

### 5.12 Retention plan (documented, not built in P0)

| Table | Retention | Notes |
|---|---|---|
| `points_*`, `conversions`, `conversion_events`, `conversion_status_history`, `redemption_requests`, `admin_audit_log`, `phone_verifications` | ≥ 7 years | financial/audit (AGENTS 3.17); dedup and state derivation depend only on these |
| `postback_events` | 180 days (sampled rows: 30 days) | raw diagnostics only; P1 batch delete by `received_at` (indexed), monthly partitioning if volume requires |
| `clicks` | 2 years | attribution disputes |
| `verification_codes` | 7 days (`code-retention`) | durable send counter only |
| `idempotency_keys` | TTL 24 h | cleanup job |

### 5.13 Java enums (`enums/`, stored with `@Enumerated(EnumType.STRING)`)

```
PointsAccountType        USER_PENDING, USER_AVAILABLE, USER_REDEEM_RESERVED, USER_DEBT, SYSTEM_ISSUANCE, SYSTEM_REDEMPTION_PAYOUT
PointsTransactionType    CONVERSION_PENDING_CREDIT, CONVERSION_RELEASE, CONVERSION_REVERSAL_PENDING, CONVERSION_REVERSAL_CLAWBACK,
                         CONVERSION_REINSTATE_CREDIT, REDEMPTION_RESERVE, REDEMPTION_FULFILL, REDEMPTION_RELEASE
LedgerReferenceType      CONVERSION, REDEMPTION
ConversionStatus         PENDING, APPROVED, REVERSED, UNDER_REVIEW, REJECTED
ConversionEventKind      CREDIT, REVERSAL, REINSTATEMENT
ConversionEventSource    POSTBACK, ADMIN
ConversionReviewAction   CREDIT, REJECT, APPLY_REVERSAL, DISMISS
NetworkAdapterType       BITLABS, GENERIC
NetworkPostbackMode      ACTIVE, QUARANTINE, DISABLED
GenericSignatureMode     TOKEN, HMAC_SHA256
PostbackEventKind        CREDIT, REVERSAL, REINSTATEMENT, IGNORE, NEEDS_REVIEW
PostbackProcessingStatus RECEIVED, APPLIED, DUPLICATE, IGNORED, NEEDS_REVIEW, UNKNOWN_USER, UNKNOWN_CLICK, UNMATCHED,
                         REJECTED_IP, REJECTED_SIGNATURE, REJECTED_DISABLED, INVALID_REQUEST, CONFIG_ERROR, INTERNAL_ERROR
RedemptionStatus         PENDING, APPROVED, REJECTED, CANCELLED
RedemptionBlockReason    PHONE_NOT_VERIFIED, ACCOUNT_RESTRICTED, HAS_DEBT, PENDING_EXISTS, ACCOUNT_TOO_NEW,
                         INSUFFICIENT_MATURED_POINTS, CAP_REACHED
IdempotencyStatus        IN_PROGRESS, COMPLETED
PhoneVerificationMethod  OTP, ADMIN
AdminAuditAction         NETWORK_CREATE, NETWORK_UPDATE, OFFER_CREATE, OFFER_UPDATE, REDEMPTION_OPTION_CREATE,
                         REDEMPTION_OPTION_UPDATE, REDEMPTION_APPROVE, REDEMPTION_REJECT, VOUCHER_VIEW, CONVERSION_REVIEW,
                         PHONE_VERIFICATION_OVERRIDE
```

---

## 6. Points ledger design

### 6.1 Accounts

| Account type | Owner | Normal sign | Meaning |
|---|---|---|---|
| `USER_PENDING` | user | `>= 0` | Credited points still in hold |
| `USER_AVAILABLE` | user | `>= 0` | Spendable points |
| `USER_REDEEM_RESERVED` | user | `>= 0` | Points locked by a `PENDING` redemption |
| `USER_DEBT` | user | `<= 0` | `abs(balance)` = points owed after a post-release reversal |
| `SYSTEM_ISSUANCE` | system (`...0001`) | derived, `<= 0` | Source of all issued points; reversals return here |
| `SYSTEM_REDEMPTION_PAYOUT` | system (`...0002`) | derived, `>= 0` | Sink for points consumed by fulfilled redemptions |

System account ids are constants in `service/ledger/SystemAccounts`:
`ISSUANCE_ID = UUID.fromString("00000000-0000-0000-0000-000000000001")`, `REDEMPTION_PAYOUT_ID = ...0002`.

**Balance maintenance.** `points_accounts.balance` is maintained (cached) **only for user accounts**, updated in the same DB transaction as the entries, under a `PESSIMISTIC_WRITE` lock. System accounts are **never locked or updated** (avoids a global hot row); their `balance` column stays `0` (DB CHECK) and their real balance is `SUM(points_ledger_entries.amount)` for that account. Entries on system accounts have `balance_after = NULL`.

User accounts are created lazily by `PointsAccountService.ensureUserAccounts(userId)` with a native upsert (one statement per type, or one multi-row insert):

```sql
INSERT INTO lottery.points_accounts (id, user_id, type, balance, version, created_at, modified_at)
VALUES (:id, :userId, :type, 0, 0, now(), now())
ON CONFLICT (user_id, type) DO NOTHING
```

`PointsAccount` is mapped `@Immutable` for JPA (read models only). Balances are changed **exclusively** by `LedgerService` through JDBC statements (6.6), so a stale managed entity can never be written back and every computation uses values read under the row lock.

### 6.2 Sign convention and invariants

* Every entry has a signed `amount` (positive = account balance increases). Every `points_transactions` row has **≥ 2 entries summing to 0**, at most one entry per account (legs on the same account are merged before insert; zero legs are dropped).
* I1 — per transaction `SUM(amount) = 0` (enforced in `LedgerService` and by the deferred constraint trigger); no transaction without entries.
* I2 — global `SUM(amount) over all entries = 0`; `SUM` over `SYSTEM_ISSUANCE` entries `<= 0`, over `SYSTEM_REDEMPTION_PAYOUT` entries `>= 0`.
* I3 — for every user account `balance = SUM(entries.amount)`.
* I4 — `USER_PENDING`, `USER_AVAILABLE`, `USER_REDEEM_RESERVED` ≥ 0; `USER_DEBT` ≤ 0 (DB CHECK + service check); debt > 0 ⇒ available = 0.
* I5 — entries and transactions are append-only (DB triggers + `@Immutable`).
* I6 — each business step posts at most once: `points_transactions.idempotency_key` is unique and deterministic.
* I7 — business ↔ ledger consistency: per user `USER_PENDING.balance = Σ reward_points` of that user's `PENDING` conversions; each conversion with P > 0 has exactly the ledger transactions its status implies for its current `cycle` (table below); `USER_REDEEM_RESERVED.balance = Σ points_cost` of the user's `PENDING` redemptions; each redemption has exactly the transactions its status implies, with amount R.

| Conversion status (P > 0) | credit `c{cycle}` | release `c{cycle}` | reversal `c{cycle}` |
|---|---|---|---|
| `PENDING` | yes | no | no |
| `APPROVED` | yes | yes | no |
| `REVERSED` | no (reversed before credit) — or yes together with a reversal | – | yes if credited |
| `UNDER_REVIEW`, `REJECTED` | no | no | no |

| Redemption status | reserve | fulfill | release |
|---|---|---|---|
| `PENDING` | yes | no | no |
| `APPROVED` | yes | yes | no |
| `REJECTED`, `CANCELLED` | yes | no | yes |

`LedgerIntegrityChecker` (BE-1) runs these SQL checks; it is used by **every IT's teardown** (12.3) and by a nightly ShedLock job (`app.ledger.integrity-check-cron`, lock name `ledgerIntegrityCheck`, delegate `LedgerIntegrityChecker.run()` returning a list of violations), which logs `ERROR` with the offending ids and increments `ledger.integrity.violations`. Each query must return zero rows:

```sql
-- I1: unbalanced or single-entry transactions
SELECT transaction_id FROM lottery.points_ledger_entries GROUP BY transaction_id HAVING SUM(amount) <> 0 OR COUNT(*) < 2;
-- I1: transactions without entries
SELECT t.id FROM lottery.points_transactions t
LEFT JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id WHERE e.id IS NULL;
-- I2: system account signs and global sum
SELECT a.type, SUM(e.amount) FROM lottery.points_ledger_entries e JOIN lottery.points_accounts a ON a.id = e.account_id
WHERE a.user_id IS NULL GROUP BY a.type
HAVING (a.type = 'SYSTEM_ISSUANCE' AND SUM(e.amount) > 0) OR (a.type = 'SYSTEM_REDEMPTION_PAYOUT' AND SUM(e.amount) < 0);
SELECT SUM(amount) FROM lottery.points_ledger_entries HAVING COALESCE(SUM(amount), 0) <> 0;
-- I3: cached balances
SELECT a.id FROM lottery.points_accounts a
LEFT JOIN (SELECT account_id, SUM(amount) s FROM lottery.points_ledger_entries GROUP BY account_id) e ON e.account_id = a.id
WHERE a.user_id IS NOT NULL AND a.balance <> COALESCE(e.s, 0);
-- I4: debt implies empty AVAILABLE
SELECT d.user_id FROM lottery.points_accounts d
JOIN lottery.points_accounts av ON av.user_id = d.user_id AND av.type = 'USER_AVAILABLE'
WHERE d.type = 'USER_DEBT' AND d.balance < 0 AND av.balance > 0;
-- I7a: PENDING balance = sum of PENDING conversions
SELECT a.user_id FROM lottery.points_accounts a
LEFT JOIN (SELECT user_id, SUM(reward_points) s FROM lottery.conversions WHERE status = 'PENDING' GROUP BY user_id) p
       ON p.user_id = a.user_id
WHERE a.type = 'USER_PENDING' AND a.balance <> COALESCE(p.s, 0);
SELECT DISTINCT c.user_id FROM lottery.conversions c
WHERE c.status = 'PENDING' AND c.reward_points > 0
  AND NOT EXISTS (SELECT 1 FROM lottery.points_accounts a WHERE a.user_id = c.user_id AND a.type = 'USER_PENDING');
-- I7b: conversion status <-> ledger transactions of the current cycle
SELECT c.id, c.status FROM lottery.conversions c
CROSS JOIN LATERAL (
    SELECT bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':credit')   AS has_credit,
           bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':release')  AS has_release,
           bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':reversal') AS has_reversal
    FROM lottery.points_transactions t
    WHERE t.reference_type = 'CONVERSION' AND t.reference_id = c.id) x
WHERE c.reward_points > 0 AND NOT (CASE c.status
    WHEN 'PENDING'  THEN COALESCE(x.has_credit, FALSE) AND NOT COALESCE(x.has_release, FALSE) AND NOT COALESCE(x.has_reversal, FALSE)
    WHEN 'APPROVED' THEN COALESCE(x.has_credit, FALSE) AND COALESCE(x.has_release, FALSE) AND NOT COALESCE(x.has_reversal, FALSE)
    WHEN 'REVERSED' THEN NOT COALESCE(x.has_credit, FALSE) OR COALESCE(x.has_reversal, FALSE)
    ELSE NOT COALESCE(x.has_credit, FALSE)
END);
-- I7c: credit amount = reward_points
SELECT c.id FROM lottery.conversions c
JOIN lottery.points_transactions t ON t.reference_type = 'CONVERSION' AND t.reference_id = c.id
     AND t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':credit'
JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id
JOIN lottery.points_accounts a ON a.id = e.account_id AND a.type = 'USER_PENDING'
WHERE e.amount <> c.reward_points;
-- I7d: redemption status <-> transactions, amounts, reserved balance
SELECT r.id, r.status FROM lottery.redemption_requests r
CROSS JOIN LATERAL (
    SELECT bool_or(t.idempotency_key = 'red:' || r.id || ':reserve') AS has_reserve,
           bool_or(t.idempotency_key = 'red:' || r.id || ':fulfill') AS has_fulfill,
           bool_or(t.idempotency_key = 'red:' || r.id || ':release') AS has_release
    FROM lottery.points_transactions t
    WHERE t.reference_type = 'REDEMPTION' AND t.reference_id = r.id) x
WHERE NOT (CASE r.status
    WHEN 'PENDING'  THEN COALESCE(x.has_reserve, FALSE) AND NOT COALESCE(x.has_fulfill, FALSE) AND NOT COALESCE(x.has_release, FALSE)
    WHEN 'APPROVED' THEN COALESCE(x.has_reserve, FALSE) AND COALESCE(x.has_fulfill, FALSE) AND NOT COALESCE(x.has_release, FALSE)
    ELSE COALESCE(x.has_reserve, FALSE) AND COALESCE(x.has_release, FALSE) AND NOT COALESCE(x.has_fulfill, FALSE)
END);
SELECT r.id FROM lottery.redemption_requests r
JOIN lottery.points_transactions t ON t.reference_type = 'REDEMPTION' AND t.reference_id = r.id
JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id
JOIN lottery.points_accounts a ON a.id = e.account_id AND a.type = 'USER_REDEEM_RESERVED'
WHERE abs(e.amount) <> r.points_cost;
SELECT a.user_id FROM lottery.points_accounts a
LEFT JOIN (SELECT user_id, SUM(points_cost) s FROM lottery.redemption_requests WHERE status = 'PENDING' GROUP BY user_id) p
       ON p.user_id = a.user_id
WHERE a.type = 'USER_REDEEM_RESERVED' AND a.balance <> COALESCE(p.s, 0);
```

A balanced ledger alone does not prove there was no double credit; I7b/I7c tie every credit to exactly one conversion cycle, and `uk_conversions_network_txn` + `uk_conversion_events_key` + the per-click cap (7.6) tie conversions to provider events.

### 6.3 Idempotency keys of ledger transactions

| Flow | `idempotency_key` |
|---|---|
| Pending credit | `conv:{conversionId}:c{cycle}:credit` |
| Hold release | `conv:{conversionId}:c{cycle}:release` |
| Reversal (pending or clawback) | `conv:{conversionId}:c{cycle}:reversal` |
| Reinstatement credit | `conv:{conversionId}:c{cycle}:credit` (with the incremented cycle) |
| Redemption reserve | `red:{redemptionId}:reserve` |
| Redemption fulfil | `red:{redemptionId}:fulfill` |
| Redemption release (reject/cancel) | `red:{redemptionId}:release` |

### 6.4 Exact entries per flow (P = conversion `reward_points`, R = redemption `points_cost`, D = current debt = `abs(USER_DEBT.balance)`)

All balance-dependent amounts (`s`, `a`, `d`, the availability and debt checks) are computed **inside the leg builder from the balances `LedgerService` has just read under the row lock** (6.6). Callers never compute legs from earlier reads.

**Debt-settlement rule:** every credit into `USER_AVAILABLE` (release, redemption release) first settles debt: `s = min(amount, D)`, debit-side unchanged, `USER_DEBT += s`, `USER_AVAILABLE += amount − s` (`LegMath.settleDebt(amount, locked)`).

| # | Trigger | Transaction type | Entries | Conversion / redemption state change |
|---|---|---|---|---|
| L1 | Credit accepted at cycle 0: postback CREDIT with net > 0 and no review trigger (7.6.1), or admin `CREDIT` on an `UNDER_REVIEW` conversion with `cycle = 0` | `CONVERSION_PENDING_CREDIT` | `SYSTEM_ISSUANCE −P`, `USER_PENDING +P` | → `PENDING` (`hold_until` per 3) |
| L2 | Hold release (`ConversionHoldReleaseService`), `hold_until <= now`, `review_required = false` | `CONVERSION_RELEASE` | `USER_PENDING −P`, `USER_DEBT +s`, `USER_AVAILABLE +(P−s)` (omit zero legs) | `PENDING → APPROVED`, `approved_at = now` |
| L3 | Resolver target "reversed" while `PENDING` (postback reversal or admin `APPLY_REVERSAL`) | `CONVERSION_REVERSAL_PENDING` | `USER_PENDING −P`, `SYSTEM_ISSUANCE +P` | `PENDING → REVERSED`, `reversed_at`, `reversal_reason` |
| L4 | Resolver target "reversed" while `APPROVED` | `CONVERSION_REVERSAL_CLAWBACK` | `a = min(P, AVAILABLE)`, `d = P − a`: `USER_AVAILABLE −a`, `USER_DEBT −d`, `SYSTEM_ISSUANCE +P` (omit zero legs) | `APPROVED → REVERSED`, `clawback_points = a`, `debt_points = d`; if `d > 0` log WARN `"user debt created"` + metric `points.debt.created` |
| L5 | Resolver target "credited" while `REVERSED` (network not quarantined), or admin `CREDIT` on an `UNDER_REVIEW` conversion with `cycle > 0` | `CONVERSION_REINSTATE_CREDIT` | `SYSTEM_ISSUANCE −P`, `USER_PENDING +P` | `cycle += 1` (resolver path; the admin path already incremented it when entering review), `→ PENDING`, `hold_until = now + hold`, clear `reversed_at`/`reversal_reason`, `clawback_points = debt_points = 0` (history in `conversion_status_history` + ledger) |
| L6 | User creates redemption | `REDEMPTION_RESERVE` | builder: `D > 0` → `AccountRestrictedException`; `AVAILABLE < R` → `InsufficientPointsException`; legs `USER_AVAILABLE −R`, `USER_REDEEM_RESERVED +R` | new redemption `PENDING` |
| L7 | Admin approves | `REDEMPTION_FULFILL` | builder: `D > 0` → `UserHasDebtException`; legs `USER_REDEEM_RESERVED −R`, `SYSTEM_REDEMPTION_PAYOUT +R` | `PENDING → APPROVED` |
| L8 | Admin rejects / user cancels | `REDEMPTION_RELEASE` | `USER_REDEEM_RESERVED −R`, `USER_DEBT +s`, `USER_AVAILABLE +(R−s)` | `PENDING → REJECTED` / `CANCELLED` |

If P = 0 (payout too small after margin) no ledger transaction is posted for L1/L2/L3/L4/L5; the conversion still moves through its states (I7 holds trivially). Reversals are always for the **full** P of the current cycle; a reconciliation whose amount does not match the original payout is not applied automatically but flags the conversion for review (7.6.2).

Debt policy summary: clawback takes from `AVAILABLE` first, the remainder becomes debt (`USER_DEBT`), never from `PENDING` or `REDEEM_RESERVED`. While `D > 0`: new redemptions are refused (`403 ACCOUNT_RESTRICTED`) and admin approval of an existing pending redemption is refused (`409 USER_HAS_DEBT`; the admin should reject it, which settles debt via L8). Bad debt is a tracked KPI (14).

### 6.5 Locking strategy

* `LedgerService.post(...)` is `@Transactional(propagation = Propagation.MANDATORY)` — callers own the transaction.
* Every locking transaction starts with `LockTimeouts.apply()` (`SET LOCAL lock_timeout = '5000ms'`) so no request waits on a lock past BitLabs' 30 s timeout. A lock timeout (SQLState `55P03`, surfaced as `PessimisticLockingFailureException`/`CannotAcquireLockException`) maps to postback `INTERNAL_ERROR` 500 (provider retries) and to REST 409 `CONCURRENT_UPDATE`.
* Lock order inside any transaction (each step optional, never reversed):
  1. postback/review flows only: `pg_advisory_xact_lock(hashtextextended(:networkId || ':' || :conversionRef, 0))` — serializes every event for one conversion reference (7.6);
  2. GENERIC credit only: `pg_advisory_xact_lock(hashtextextended('offer-user:' || :offerId || ':' || :userId, 0))` when the offer has `max_conversions_per_user`, then the `clicks` row (`SELECT ... FOR UPDATE`);
  3. the business row (`conversions` or `redemption_requests`) via `PESSIMISTIC_WRITE` — never both kinds in one transaction;
  4. **all four** user account rows of the (single) user, inside `LedgerService`, in one JDBC statement **sorted by `id`**: `SELECT id, type, balance FROM lottery.points_accounts WHERE user_id = :userId ORDER BY id FOR UPDATE`;
  5. system accounts are never locked.
* Locking all four accounts (instead of only the touched ones) is cheap and guarantees that debt/availability checks (approve, reserve, settle, clawback) read locked, fresh values — e.g. a concurrent clawback cannot create debt between an approval's debt check and its posting.
* This ordering makes postback credits, reversals, admin review, hold release and redemptions deadlock-free with respect to each other.
* `@Version` exists on `Conversion`, `RedemptionRequest`, `AdvertiserNetwork`, `Offer`, `RedemptionOption` as a second line of defence (`points_accounts.version` is incremented by the JDBC update). `ObjectOptimisticLockingFailureException` → REST 409 `CONCURRENT_UPDATE`, postback 500.

### 6.6 `LedgerService` contract (BE-1)

```java
package com.game.lottery.service.ledger;

public record LedgerLeg(UUID accountId, long amount) {}

public record PostingSpec(
        UUID userId,                 // the single user whose accounts are locked
        PointsTransactionType type,
        LedgerReferenceType referenceType,
        UUID referenceId,
        String idempotencyKey,
        String description,          // nullable, <= 255, e.g. offer title / option title
        UUID createdBy) {}           // nullable (system)

/** Fresh balances read under FOR UPDATE; debt is abs(USER_DEBT.balance) >= 0. */
public record LockedBalances(PointsAccountService.UserAccounts ids,
                             long pending, long available, long reserved, long debt) {}

public interface LedgerService {
    /**
     * 1. pointsAccountService.ensureUserAccounts(spec.userId())
     * 2. lock all 4 user accounts (6.5 step 4) via JdbcTemplate and build LockedBalances from the returned rows
     * 3. SELECT 1 FROM points_transactions WHERE idempotency_key = ? → present ⇒ DuplicateLedgerTransactionException
     * 4. legs = legBuilder.apply(locked) — the builder may throw a domain exception (InsufficientPointsException,
     *    AccountRestrictedException, UserHasDebtException) to abort; an empty list means "nothing to post" ⇒ Optional.empty()
     * 5. merge same-account legs, drop zero legs; validate ≥ 2 legs, Σ = 0, user legs only on spec.userId's accounts,
     *    other legs only on SystemAccounts ids; pre-check I4 against the locked values ⇒ InsufficientPointsException
     * 6. per user leg: UPDATE lottery.points_accounts SET balance = balance + :d, version = version + 1, modified_at = now()
     *    WHERE id = :id RETURNING balance   (the DB CHECK is the backstop)
     * 7. insert points_transactions + points_ledger_entries (balance_after from RETURNING; NULL for system legs)
     * Returns the transaction id. Throws LedgerInvariantViolationException (500) for unbalanced/foreign-account postings.
     */
    Optional<UUID> post(PostingSpec spec, Function<LockedBalances, List<LedgerLeg>> legBuilder);
}

public interface PointsAccountService {
    UserAccounts ensureUserAccounts(UUID userId);                 // upsert, returns ids of the 4 user accounts
    record UserAccounts(UUID pending, UUID available, UUID reserved, UUID debt) {}
}

public interface RewardCalculator {
    /** payout is first normalized: payout.setScale(4, RoundingMode.HALF_UP).
     *  floor(payout × pointsPerUnit[currency] × (1 − margin)); 0 for payout <= 0.
     *  Throws CurrencyNotConfiguredException when currency is missing in app.points.points-per-unit
     *  (the postback flow turns this into an UNDER_REVIEW conversion, never a 500). */
    long rewardPoints(BigDecimal payout, String currency, BigDecimal margin);
}
```

Computation in `RewardCalculator`: `payout.setScale(4, HALF_UP).multiply(BigDecimal.valueOf(ppu)).multiply(BigDecimal.ONE.subtract(margin)).setScale(0, RoundingMode.FLOOR).longValueExact()`. Payouts reaching it are bounded by the parse rules (≤ 9 integer digits) and `max_payout_per_conversion`, so `longValueExact` cannot overflow; an `ArithmeticException` is still mapped to `INVALID_REQUEST`, never 500.

Higher-level flows (`ConversionLedgerOps`, `RedemptionLedgerOps`) provide the leg builders exactly as table 6.4 (using `LegMath.settleDebt` / `LegMath.clawback`) and call `post`. Audit log on every successful post (INFO, MDC keys `userId`, `transactionId`, `conversionId`/`redemptionId`): type, legs with `balance_after`.

### 6.7 Reading balances

* User balance: `SELECT type, balance FROM points_accounts WHERE user_id = :userId` (readOnly, no lock). Missing rows = 0. API maps `USER_DEBT` to a positive `debt`.
* User history: entries on the user's own accounts only, joined with their transaction:
  ```java
  @Query(value = "select e from PointsLedgerEntry e join fetch e.transaction t join fetch e.account a where a.userId = :userId",
         countQuery = "select count(e) from PointsLedgerEntry e join e.account a where a.userId = :userId")
  Page<PointsLedgerEntry> findUserEntries(@Param("userId") UUID userId, Pageable pageable);   // sort whitelist: createdAt
  ```
* **DEBT rows in the API**: the ledger stores debt as a negative balance (a debt increase is a negative amount). `LedgerEntryMapper` maps entries on `USER_DEBT` to `amount = −entry.amount` and `balanceAfter = abs(entry.balanceAfter)`, so for `accountType = "DEBT"` a positive amount means "owed points increased" and `balanceAfter` equals the positive `PointsBalanceDto.debt`. FE colours DEBT rows inversely (11.6).
* System balances (admin/reporting only): `SUM(amount)` per system account.

---

## 7. Postback protocol

### 7.1 Endpoint

`GET|POST /api/public/postback/{networkCode}` — public (no JWT), rate limit policy `postback` (per IP; requests from any IP on a known network's allowlist bypass the bucket, 10.3), `Content-Type` of response `text/plain`. Implemented by `controller/PostbackController`, which validates `networkCode` against `^[a-z0-9]{2,32}$` (else 404 `NOT_FOUND` **before any DB access**), builds a `PostbackRequest` and delegates to `PostbackService.handle(...)`, then returns `adapter.toResponse(outcome)` (or the default mapping in 7.7 when the network is unknown).

* `PostbackRequest.verificationUrl` = `app.networks.public-base-url` (no trailing slash) + `request.getRequestURI()` (raw, undecoded) + (`request.getQueryString()` != null ? `"?" + request.getQueryString()` : `""`). **Never decode or re-encode** before verification.
* `remoteIp` = `request.getRemoteAddr()` (TCP peer unless proxies are configured explicitly, 4.3).
* **The request body is never read or stored.** Parameters come only from the raw query string (7.2). POST is accepted for GENERIC networks whose senders use POST with query parameters; BITLABS accepts GET only.

### 7.2 Adapter interface

```java
package com.game.lottery.service.postback.adapter;

public record PostbackRequest(
        String networkCode,
        String httpMethod,
        String verificationUrl,
        String rawQuery,                 // request.getQueryString(), may be null; never decoded here
        String remoteIp,
        String userAgent) {}

public record ParsedPostback(
        PostbackEventKind kind,          // CREDIT | REVERSAL | REINSTATEMENT | IGNORE | NEEDS_REVIEW
        String providerEventKey,         // "<KIND>:<provider tx>"; unique per network per distinct provider event
        String conversionRef,            // CREDIT: the new conversion's key; REVERSAL/REINSTATEMENT: key of the original
        String userRef,                  // BITLABS: offerwall external uid; GENERIC: null
        UUID clickId,                    // GENERIC: click id; BITLABS: null
        BigDecimal payoutAmount,         // signed as received, already setScale(4, HALF_UP); null if absent
        String payoutCurrency,           // null => network.payoutCurrency
        BigDecimal networkRewardValue,   // provider's user-currency value (BITLABS "val"), informational
        Integer recommendedHoldDays,     // BITLABS "delay" (TODO(bitlabs) unit), null if absent
        String externalOfferId,
        String rawType,                  // provider type/status value
        String reason) {}                // set when kind is IGNORE or NEEDS_REVIEW

public enum PostbackOutcome {
    APPLIED, DUPLICATE, IGNORED, NEEDS_REVIEW, UNKNOWN_USER, UNKNOWN_CLICK, UNMATCHED,
    REJECTED_IP, REJECTED_SIGNATURE, REJECTED_DISABLED, INVALID_REQUEST, UNKNOWN_NETWORK, CONFIG_ERROR, INTERNAL_ERROR
}

public interface PostbackAdapter {
    NetworkAdapterType type();
    boolean supportsMethod(String httpMethod);                         // BITLABS: GET only; GENERIC: GET, POST
    /** Constant-time comparison only (MessageDigest.isEqual on byte arrays). Never log the secret. */
    boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret);
    /** Query string to persist/log: secret-bearing params replaced by "***" (GENERIC TOKEN signatureParam + redactParams). */
    String redactedQuery(PostbackRequest request, AdvertiserNetwork network);
    /** Parses ONLY the signed part of the URL (see below). Throws InvalidPostbackException(reason). */
    ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network);
    /** Maps the outcome to what the provider expects (status code + plain-text body). */
    ResponseEntity<String> toResponse(PostbackOutcome outcome);
}
```

`InvalidPostbackException` is a plain `RuntimeException` in `service/postback/adapter` (BE-2); it does **not** extend `ApiException` and never reaches `GlobalExceptionHandler`.

`PostbackAdapterRegistry` maps `NetworkAdapterType → PostbackAdapter` (Spring injects `List<PostbackAdapter>`). `NetworkSecretResolver.resolve(secretRef)` returns `Optional<String>` from `NetworksProperties.secrets` (blank = empty).

`service/postback/HmacUtils`: `hmacHex(String algorithm /* "HmacSHA1" | "HmacSHA256" */, String secret, String data)` using `javax.crypto.Mac`, UTF-8, lowercase hex via `HexFormat.of()`; `constantTimeEqualsHex(String expected, String provided)` = `MessageDigest.isEqual(expected.getBytes(US_ASCII), provided.toLowerCase(Locale.ROOT).getBytes(US_ASCII))`.

**Strict query parsing (`service/postback/QueryParams`).** `parse(String signedQuery)` splits on `&`, then on the first `=`, URL-decodes name and value with UTF-8 (`+` → space), and returns a multimap. Rules applied by both adapters:

1. Only the **signed** part is parsed: BITLABS = the query string before the final `&hash=`; GENERIC HMAC = the query string before the final `&<signatureParam>=`; GENERIC TOKEN = the whole query string (the token param is removed after verification).
2. Any **security-relevant** parameter that occurs more than once → `InvalidPostbackException("duplicate parameter <name>")`. BITLABS: `uid, tx, ref, type, usd, val, state, delay`. GENERIC: every configured `*Param` (click, txn, payout, currency, status, signature).
3. A value that is empty or an unreplaced macro (`^\[%.*%\]$`) counts as **absent**.
4. Unknown parameters are ignored.

### 7.3 BitLabs adapter (`BitLabsPostbackAdapter`, type `BITLABS`)

Sources (read 2026-12-02):
* Callbacks intro (GET, 30 s timeout, retries until HTTP 200: 1,4,9,16,25,60,120,300,300,300 s; IP list): https://developer.bitlabs.ai/docs/callbacks
* Hashing (HEX HMAC-SHA1 of the full URL with `&hash=...` removed, keyed with the App Secret; do not decode/re-encode): https://developer.bitlabs.ai/docs/securing-callbacks-through-hashing
* Callback parameters (macros): https://developer.bitlabs.ai/docs/callback-parameters
* Reward & reconciliation callbacks (TYPE `COMPLETE`/`RECONCILIATION`, use `REF`, do not detect reconciliations by sign): https://developer.bitlabs.ai/docs/general-reward-callbacks
* Survey callbacks (`COMPLETE`, `START_BONUS`, `SCREENOUT`, `RECONCILIATION`; reconciliation tx has an `r` prefix and differs from the original; may be re-inverted; "95% of reconciliations occur in the first 30 days"): https://developer.bitlabs.ai/docs/survey-callbacks
* Offer callbacks (stateless mode: reconciliation tx prefixed `or`, linked by `ref`; "no reconciliation will be sent more than 30 days after the COMPLETED state" in the vast majority of cases): https://developer.bitlabs.ai/docs/offer-callbacks
* Implementation/callback settings: https://developer.bitlabs.ai/docs/implementation-settings
* Currency settings (base multiplier × user reward share; hide decimals rounds down): https://developer.bitlabs.ai/docs/currency-settings

**Callback URL to configure in the BitLabs dashboard** (TODO(bitlabs): confirm macro spelling — in particular `[%USER:UID%]` vs `[%UID%]`, `[%OFFER:TASK:STATE%]` and `[%OFFER:DELAY:RECOMMENDED%]` incl. its unit — with the dashboard's callback tester; names below are from the "Callback parameters" page and the review). No free-text macro is requested (offer names are advertiser-controlled and may contain unencoded `&`/`=`); `offer_id` is last:

```
https://<APP_PUBLIC_API_BASE_URL host>/api/public/postback/bitlabs?uid=[%USER:UID%]&tx=[%TX%]&ref=[%REF%]&type=[%ACTIVITY:TYPE%]&usd=[%VALUE:USD%]&val=[%VALUE:CURRENCY%]&state=[%OFFER:TASK:STATE%]&delay=[%OFFER:DELAY:RECOMMENDED%]&offer_id=[%OFFER:ID%]
```

BitLabs appends `&hash=<hex>` at the end.

**Dashboard settings checklist (ops, before go-live):** callback hashing ON; stateful offer callbacks **OFF**; "Send $0 Rewarded Callbacks" **OFF**; "Rewarded Qualification" **OFF** (not paid by BitLabs); Currency: Base Currency Multiplier = `1000` (= `app.points.points-per-unit.USD`), User Reward Share = `1 − platform_margin` (70% for 0.30), Hide Decimals ON — so the number BitLabs shows in the iframe equals what we credit. `[%VALUE:USD%]` is the publisher payout, so applying our margin to `usd` does not take the margin twice.

**Signature:** `idx = verificationUrl.lastIndexOf("&hash=")`; if `idx < 0` → invalid. `signed = verificationUrl.substring(0, idx)`, `provided = verificationUrl.substring(idx + 6)`; `provided` must match `^[0-9a-fA-F]{40}$` exactly (anything appended after the digest → invalid) → `constantTimeEqualsHex(hmacHex("HmacSHA1", secret, signed), provided)`.
Unit-test vector from the docs: URL `https://publisher.com/complete?uid=8cc877ee-af19-488d-b28d-216fb866b996&val=500`, secret `JLOIAUNMHFli7ZJOQVEzm98rzqnm9` → `dbcd6bb8ca677344592842a52b4fca9bec36cd4b` (verified locally).

**Parse rules** (only from the query part of `signed`, 7.2):

| Param | Required | Rule |
|---|---|---|
| `tx` | yes | non-blank, ≤ 128 chars |
| `uid` | for CREDIT | the offerwall external uid (`^[A-Za-z0-9]{22}$`); resolved via `offerwall_identities` in 7.6 (no match → `UNKNOWN_USER`, not INVALID) |
| `type` | no | upper-cased; blank ⇒ treated as "no type" (offer callbacks may not carry a survey type) |
| `usd` | yes | must match `^-?\d{1,9}(\.\d{1,8})?$` (no exponent, bounded) else INVALID; `new BigDecimal(v).setScale(4, HALF_UP)` |
| `val` | no | parsed if numeric, informational only |
| `ref` | for reconciliations | see kind table |
| `state` | no | upper-cased |
| `delay` | no | non-negative integer ≤ 3650, else ignored (WARN); interpreted as days (TODO(bitlabs): confirm unit) |
| `offer_id` | no | truncated to 128 |

Kind mapping (first matching row wins; "ref present" means non-blank and ≠ `tx`):

| # | Condition | Kind | Notes |
|---|---|---|---|
| K1 | `state` present and ≠ `COMPLETED` | `IGNORE` | log ERROR `"bitlabs non-completed state"` + metric `postback.bitlabs.non_completed_state` (stateful callbacks must be OFF; never credit intermediate states) |
| K2 | `usd == 0` | `IGNORE` | reason `"zero payout"` |
| K3 | `type = RECONCILIATION`, ref present, `usd < 0` | `REVERSAL` | `conversionRef = ref` |
| K4 | `type = RECONCILIATION`, ref present, `usd > 0` | `REINSTATEMENT` | `conversionRef = ref`. TODO(bitlabs): confirm a re-inverting reconciliation's `ref` points to the original COMPLETE tx |
| K5 | `type = RECONCILIATION`, ref absent | `NEEDS_REVIEW` | cannot be matched |
| K6 | `usd < 0` (any other or blank type), ref present | `REVERSAL` | WARN `"negative non-reconciliation callback treated as reversal"` (covers `r`/`or`-prefixed stateless reconciliations without a type) |
| K7 | `usd < 0`, ref absent | `NEEDS_REVIEW` | **never IGNORE a negative amount** |
| K8 | `usd > 0`, type blank, ref present, `tx` starts with `r` or `or` | `REINSTATEMENT` | `conversionRef = ref` (stateless re-inversion without type) |
| K9 | `usd > 0`, `type ∈ {COMPLETE, START_BONUS, SCREENOUT}` or blank | `CREDIT` | `conversionRef = tx` |
| K10 | anything else (`usd > 0`, unsupported type) | `IGNORE` | WARN `"unsupported type <type>"` |

* `providerEventKey = kind + ":" + tx` (e.g. `CREDIT:abc123`, `REVERSAL:rabc123`). One conversion per `tx` (`uk_conversions_network_txn`), so a second CREDIT with the same `tx` and a different `type` is a `DUPLICATE`; log WARN `"bitlabs duplicate tx with different type"` when `raw_type` differs (TODO(bitlabs): confirm with support that every COMPLETE/START_BONUS/SCREENOUT callback carries its own `tx`).
* User-facing points are computed by us from `usd` (7.6), never from `val`; if `abs(computed − val) > 1` log WARN `"bitlabs currency mismatch"` (dashboard misconfiguration).
* `NEEDS_REVIEW` → HTTP 200 (BitLabs stops retrying), raw row kept in full, log ERROR + metric `postback.needs_review` (alert > 0). Ops resolves it by finding the original conversion and using the admin review action `APPLY_REVERSAL` (9.2).

**IP allowlist** (seeded): `20.76.54.40/29`, `18.199.243.90`, `18.157.62.114`, `18.193.24.206` (from the Callbacks page).

**Response mapping (`toResponse`):** see 7.7. BitLabs only cares about 200 vs non-200; non-200 means "retry". Body is plain text.

### 7.4 BitLabs offerwall URL (`BitLabsOfferwallUrlBuilder`)

Source: https://developer.bitlabs.ai/docs/iframeweb-integration — `https://web.bitlabs.ai/?uid={UID}&token={TOKEN}`; `uid` max 255 chars, must not contain `% $ * & #`; optional `theme` (`LIGHT|DARK`), `display_mode` (`surveys`, `offers`, `gaming`, `magic_receipts`, `cashback`, `all`, comma-combinable), `username`, `hash` ("hmac sha1 hash from the URL ... to validate the set parameter settings").

**Pseudonymous uid.** `uid` is **not** the internal user UUID (= Keycloak `sub`). `OfferwallIdentityService.getOrCreate(userId, networkId)` returns the user's `offerwall_identities.external_uid`, creating it on first use: 16 bytes from `SecureRandom`, base62-encoded, left-padded with `0` to 22 chars; `INSERT ... ON CONFLICT (user_id, network_id) DO NOTHING` then `SELECT` (race-safe; on the astronomically unlikely `uk_offerwall_identities_uid` collision, retry once with a new value). The postback CREDIT path resolves `uid` back through this table (7.6).

Build: `UriComponentsBuilder.fromHttpUrl(baseUrl).queryParam("uid", externalUid).queryParam("token", appToken)` + `theme` + optional `display_mode`, `.encode().toUriString()`. Do not send `username`/email (privacy). BitLabs is a data processor for these pseudonymous ids and the profiler answers users give inside the iframe: go-live requires the BitLabs DPA and privacy-policy wording (13, Q8).

TODO(bitlabs) — iframe `hash`: the docs name the parameter but the "#hashing" section is not published; key and signed string are unconfirmed. Implementation: if `iframe-hash-enabled=true`, append `&hash=` + `hmacHex("HmacSHA1", BITLABS_APP_SECRET, urlWithoutHash)`; default `false`. Enable as soon as BitLabs confirms the scheme (until then, anyone who learns a user's external uid could open the wall as that user; the uid is random and unrelated to the account id, which limits this).

### 7.5 GENERIC adapter (`GenericPostbackAdapter`, type `GENERIC`)

For direct affiliate offers. Configured per network via `postback_config` (5.4). There is no unsigned mode; the IP allowlist is defence in depth only.

* Signature:
  * `HMAC_SHA256` (preferred): `idx = verificationUrl.lastIndexOf("&" + signatureParam + "=")` (or `"?" + signatureParam + "="` if it is the only param); `signed = verificationUrl.substring(0, idx)`; everything after the marker must match `^[0-9a-fA-F]{64}$` exactly (the signature must be the **last** parameter; trailing parameters → invalid); compare `hmacHex("HmacSHA256", secret, signed)` constant-time.
  * `TOKEN`: requires non-empty `allowedIps` (enforced at network save); exactly one `signatureParam` value; `MessageDigest.isEqual(value.getBytes(UTF_8), secret.getBytes(UTF_8))`. The token value is redacted from everything persisted or logged.
* Parse (7.2 rules): `clickId = UUID(param[clickIdParam])` (unparsable → kind `CREDIT` with `clickId = null` → outcome `UNKNOWN_CLICK`), `txn = param[txnIdParam]` (required, ≤ 128), `payout = param[payoutParam]` if configured and present (same numeric regex as BitLabs `usd`, `setScale(4, HALF_UP)`), `currency = param[currencyParam]` if configured (`^[A-Z]{3}$`).
* Status: `statusParam == null` → approved. Else (case-insensitive) in `approvedValues` → `CREDIT` (`conversionRef = txn`); in `reversedValues` → `REVERSAL` (`conversionRef = txn`); in `pendingValues` → `IGNORE` (`reason = "network pending"`; we credit only network-approved conversions); otherwise `IGNORE` (WARN).
* `providerEventKey = kind + ":" + txn`. Consequence: GENERIC reinstatement ("approved" again after "rejected") is a duplicate and not supported in P0.

### 7.6 Processing algorithm (`PostbackService.handle`)

MDC for the whole call: `networkCode`, `postbackEventId` (once a row exists), later `userId`, `conversionId`.

1. **Code** — validated by the controller (7.1); invalid → 404, no DB access, metric `postback.rejected{reason=bad_code}`.
2. **Network** — `findByCode(networkCode)`; absent → `UNKNOWN_NETWORK`, 404, **no row**, metric `postback.rejected{reason=unknown_network}`.
3. **Kill switch** — `postback_mode = DISABLED` → `REJECTED_DISABLED`, 403, sampled row only (`sampled = true` regardless of IP). (`active = false` does **not** stop postbacks: `active` controls exposure to users, not revenue already earned.)
4. **Method** — `!adapter.supportsMethod(method)` → `INVALID_REQUEST`, 400.
5. **IP** — `ipAllowed = allowedIps.isEmpty() || any IpAddressMatcher matches remoteIp`.
6. **Secret + signature** — `NetworkSecretResolver.resolve(secretRef)`; empty → `CONFIG_ERROR` (log ERROR), 500. Else `signatureValid = adapter.verifySignature(...)` — computed even when the IP is not allowed (to detect provider IP changes).
7. **Raw log** — `PostbackEventLogger` in `REQUIRES_NEW` (committed even if later steps fail), always with `adapter.redactedQuery(...)`. The same rule decides the row for outcomes already decided in steps 3, 4 and 6 (`signatureValid = false` when it was not computed):
   * **full row** (raw query truncated to `full-max-chars`) iff `signatureValid || (ipAllowed && !allowedIps.isEmpty())`;
   * otherwise a **sampled row** (`sampled = true`, truncated to `sampled-max-chars`) if the per-network in-memory sampler allows (≤ `sampled-per-minute`), else no row; the metric `postback.rejected{reason=...}` is always incremented.
   * Log INFO without the query string.
8. **IP decision** — `!ipAllowed` → `REJECTED_IP` (`ip_allowed=false`), 403; if `signatureValid` additionally log **ERROR** `"valid signature from non-allowlisted IP {}"` + metric `postback.valid_signature_bad_ip` (provider changed IPs → update the allowlist).
9. **Signature decision** — `!signatureValid` → `REJECTED_SIGNATURE` (`signature_valid=false`, log WARN), 403.
10. **Parse** — `InvalidPostbackException` → `INVALID_REQUEST`, 400. Kind `IGNORE` → `IGNORED`, 200. Kind `NEEDS_REVIEW` → `NEEDS_REVIEW`, 200 (log ERROR, metric).
11. **Apply** in one transaction (`TransactionTemplate`, REQUIRED), see 7.6.1 / 7.6.2. Finally set the event row `processing_status = APPLIED` (or the specific outcome), `conversion_id`, `event_kind`, `provider_event_key`, `conversion_ref`, `processed_at` in the same transaction.
12. **Exception → outcome** (`PgErrors`, never a broad `catch (DataIntegrityViolationException)` → DUPLICATE):

    | Exception | Outcome |
    |---|---|
    | SQLState `23505` with constraint `uk_conversion_events_key` or `uk_conversions_network_txn` | `DUPLICATE`, 200 |
    | SQLState `23505` on `uk_points_transactions_idem`, or `DuplicateLedgerTransactionException` | `INTERNAL_ERROR`, 500 — ledger and conversion state diverged (I7): log ERROR + metric `ledger.idempotency_collision` (pages on-call) |
    | any other `DataIntegrityViolationException` (CHECK e.g. `ck_points_accounts_balance_sign`, FK, deferred `Unbalanced points transaction`) | `INTERNAL_ERROR`, 500 + ERROR + metric `postback.integrity_error` (provider retries; nothing is acknowledged and lost) |
    | lock timeout / `PessimisticLockingFailureException` / `ObjectOptimisticLockingFailureException` | `INTERNAL_ERROR`, 500 (retried) |
    | `CurrencyNotConfiguredException`, `ArithmeticException` during computation | handled inside 7.6.1 (review / `INVALID_REQUEST`), never 500 |
    | anything else | `INTERNAL_ERROR`, 500 (log ERROR with stack) |

13. **Non-applied outcomes** are written to the event row (if one exists) with `PostbackEventLogger.updateStatus(eventId, status, message, ...)` in `REQUIRES_NEW` after the business transaction has rolled back / not run.

Account status: conversions are recorded for `BLOCKED`/`DELETED` users too (we were paid); redemption requires `ACTIVE` (8.2).

#### 7.6.1 Apply transaction

Every apply transaction starts with `LockTimeouts.apply()` and then `SELECT pg_advisory_xact_lock(hashtextextended(:networkId || ':' || :conversionRef, 0))`. All events for one conversion reference (credit, reversal, reinstatement, admin review) are therefore processed strictly one at a time, and each sees everything committed before it.

1. **Dedup** — `conversion_events` row with `(network_id, provider_event_key)` exists → `DUPLICATE`, 200.
2. **CREDIT**
   1. Resolve user: BITLABS → `offerwall_identities` by `(network_id, external_uid = userRef)` with `unlinked_at IS NULL` → `user_id`; absent → `UNKNOWN_USER`, 200 (ERROR log + metric `postback.unknown_user`; nothing inserted). GENERIC → `clickId == null` → `UNKNOWN_CLICK`; else read the click (plain SELECT; absent → `UNKNOWN_CLICK`), take the offer-user advisory lock if its offer has `max_conversions_per_user` (6.5), then lock the click `SELECT ... FROM clicks WHERE click_id = ? FOR UPDATE`; **`click.network_id != network.id` → `UNKNOWN_CLICK`** (`error_message = "click belongs to another network"`); click older than `attribution-window-days` → WARN (still credited, Q10).
   2. A conversion with `(network_id, conversionRef)` exists → `DUPLICATE`, 200.
   3. Payout: parsed payout (scale 4), else (GENERIC) `offer.payout`; currency: parsed, else `network.payoutCurrency`.
   4. Review triggers — any of these makes the new conversion `UNDER_REVIEW` (no ledger posting) with `review_reason`:
      * `network.postback_mode = QUARANTINE` (`"network quarantined"`);
      * `payout > network.max_payout_per_conversion` (`"payout above network cap"`);
      * currency not in `app.points.points-per-unit` (`"currency not configured"`; `reward_points = 0` until the admin credits it);
      * GENERIC: count of the click's conversions with `status NOT IN ('REVERSED','REJECTED')` ≥ `offer.max_conversions_per_click` (`"click conversion cap reached"`);
      * GENERIC: `offer.max_conversions_per_user` set and the user's count for that offer (same status filter) ≥ the cap (`"user offer cap reached"`).
   5. `points = rewardCalculator.rewardPoints(payout, currency, network.platformMargin)` (skipped when the currency is missing); GENERIC with offer: `points = min(points, offer.rewardPoints)`.
   6. `hold_until = now + max(network.hold_days, min(recommendedHoldDays ?: 0, app.conversions.max-hold-days))` days.
   7. Insert the `CREDIT` conversion event (`source = POSTBACK`, `signed_amount = payout`, `raw_type`).
   8. If a review trigger fired → insert conversion `UNDER_REVIEW` (cycle 0, `margin_applied`, `hold_until`, `offer_name` = GENERIC offer title) + history row. Done (`APPLIED`).
   9. Else compute from **earlier** events of this reference (reconciliations that arrived before the credit): `net = 1 + Σ matching(e) (REINSTATEMENT +1, REVERSAL −1)` (`matching` as in 7.6.2 with this conversion's payout). `net <= 0` → insert conversion `REVERSED` (`reversal_reason = "reversed before credit"`), no ledger. Else insert `PENDING`, `ensureUserAccounts`, post L1 (if `points > 0`). If any earlier event is non-matching → also set `review_required = true` (`"reconciliation amount mismatch"`). History row. `APPLIED`.
3. **REVERSAL / REINSTATEMENT** — insert the conversion event (`source = POSTBACK`, `signed_amount` = parsed payout, `raw_type`), then `ConversionStateResolver.resolve(network, conversionRef)` (7.6.2). Resolver result `UNMATCHED` (no conversion yet) → outcome `UNMATCHED`, 200: the event stays durable and is applied when the credit arrives (step 2.9) or by the nightly re-match (7.6.3). Any other result → `APPLIED`.

#### 7.6.2 `ConversionStateResolver.resolve(network, conversionRef, now, actor)`

Runs inside the apply transaction, after the advisory lock and after the new event is inserted:

1. `c` = conversion for `(network_id, external_txn_id = conversionRef)` `FOR UPDATE`; absent → return `UNMATCHED`.
2. `events` = all `conversion_events` for `(network_id, conversion_ref)` ordered by `received_at, id`.
3. `matching(e)` := `e.kind = CREDIT` or `e.source = ADMIN` or `e.signed_amount IS NULL` or `|abs(e.signed_amount) − c.payout_amount| <= 0.0001`.
4. `c.status ∈ {UNDER_REVIEW, REJECTED}` → return `NO_CHANGE` (events stay recorded; the admin decision evaluates them).
5. Non-matching events with `received_at > coalesce(c.review_dismissed_at, -infinity)` and `!c.review_required` → set `review_required = true`, `review_reason = "reconciliation amount mismatch"`, history row, log ERROR + metric `conversion.review_flagged`; return `NEEDS_REVIEW`. (Partial reconciliations are never applied automatically; the frozen conversion is also excluded from hold release.)
6. `c.review_required` → return `NO_CHANGE` (frozen until an admin acts).
7. `net = Σ over matching events (CREDIT +1, REINSTATEMENT +1, REVERSAL −1)`; target = `net > 0 ? CREDITED : REVERSED`.
8. Transitions:
   * `PENDING` / `APPROVED` and target `REVERSED` → L3 / L4; `status = REVERSED`, `reversed_at = now`, `reversal_reason` (`"network reversal"` or the admin note); history.
   * `REVERSED` and target `CREDITED` → if `network.postback_mode = QUARANTINE`: `cycle += 1`, `status = UNDER_REVIEW` (`"reinstatement while quarantined"`), history; else `cycle += 1`, L5, `status = PENDING`, `hold_until = now + hold` (rule 7.6.1 step 6 with no recommended delay), clear reversal fields, history.
   * otherwise → `NO_CHANGE`.

Examples (all covered by `ConversionStateResolverTest`): `C` → PENDING; `C,R` → REVERSED; `R,C` → REVERSED without ledger; `C,I,R` (reinstatement overtakes its reversal) → stays credited; `R,I,C` → PENDING; `C,R,I,R` → REVERSED; `C,R(−1 of 2 USD)` → frozen for review.

In `QUARANTINE`, reversals still apply (they only remove points); anything that would add points to a user goes to `UNDER_REVIEW`.

#### 7.6.3 Re-match sweep

Nightly ShedLock job `conversionRematch` (`app.conversions.rematch-cron`, delegate `ConversionRematchService.run(now)`): for each distinct `(network_id, conversion_ref)` with REVERSAL/REINSTATEMENT events received in the last 90 days whose conversion exists, run 7.6.1's advisory lock + `resolve(...)` in its own transaction (normally `NO_CHANGE`; it repairs anything a crash or bug left behind). Gauge `postback.unmatched_events` = events older than 7 days without a conversion (alert > 0 per network; they usually indicate a lost credit).

### 7.7 Response codes

| Outcome | HTTP | Body | Rationale |
|---|---|---|---|
| `APPLIED`, `DUPLICATE`, `IGNORED` | 200 | `OK` | stop retries |
| `UNKNOWN_USER`, `UNKNOWN_CLICK`, `UNMATCHED`, `NEEDS_REVIEW` | 200 | `OK` | retrying cannot help; investigate from logs/metrics/review queue |
| `INVALID_REQUEST` | 400 | `INVALID` | retries give time to fix a template mistake; harmless (idempotent) |
| `REJECTED_IP`, `REJECTED_SIGNATURE`, `REJECTED_DISABLED` | 403 | `FORBIDDEN` | |
| `UNKNOWN_NETWORK` (and bad code) | 404 | `NOT_FOUND` | |
| `CONFIG_ERROR`, `INTERNAL_ERROR` | 500 | `ERROR` | provider retries after we fix config/bug |
| rate limited | 429 | ErrorResponse JSON + `Retry-After` | only for sources not on any allowlist (10.3) |

Both adapters use this table in P0 (the adapter method exists so that a future provider with different expectations can override it).

### 7.8 Hold-release job

```java
@Component class ConversionHoldReleaseJob {          // thin wrapper (4.5 job pattern)
    @Scheduled(cron = "${app.conversions.release-cron}")
    @SchedulerLock(name = "conversionHoldRelease", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() { holdReleaseService.releaseDue(Instant.now(clock)); }
}
// service/conversion/ConversionHoldReleaseService
public ReleaseRunResult releaseDue(Instant now)
```

* **Keyset pagination within a run** (failing items never block the head of the queue): start with `lastHoldUntil = '-infinity'`, `lastId = 00000000-0000-0000-0000-000000000000`; loop up to `release-max-batches-per-run`:
  ```sql
  SELECT id, hold_until FROM lottery.conversions
  WHERE status = 'PENDING' AND review_required = FALSE AND hold_until <= :now
    AND (next_release_attempt_at IS NULL OR next_release_attempt_at <= :now)
    AND (hold_until, id) > (:lastHoldUntil, :lastId)
  ORDER BY hold_until, id
  LIMIT :batchSize
  ```
  advance `(lastHoldUntil, lastId)` to the last row; stop when fewer than `batchSize` rows.
* Per id, own transaction (`TransactionTemplate`): `LockTimeouts.apply()` → lock conversion (`PESSIMISTIC_WRITE`) → re-check `PENDING`, `!review_required` and `holdUntil <= now` → post L2 (if `rewardPoints > 0`) → `APPROVED`, `approvedAt = now`, `release_attempts = 0`, history row.
* Per-item failure (rolled back) → separate `REQUIRES_NEW` transaction: `release_attempts += 1`, `next_release_attempt_at = now + min(5 min × 2^(attempts−1), 6 h)`, `last_release_error` (exception class + message, ≤ 500); when `release_attempts >= max-release-attempts` → `review_required = true`, `review_reason = "release failed <n> times"`, history row, log ERROR + metric `points.release.needs_review`. Never thrown out of the job. Idempotent by state check + ledger idempotency key.
* Metrics (Micrometer, via actuator): counters `points.release.success`, `points.release.failure`, `points.release.needs_review`; gauges `points.release.last_run_epoch_seconds` and `points.release.overdue` (count of `PENDING`, `review_required = false`, `hold_until < now − 1 h`) — alert when overdue > 0.

---

## 8. Redemption

### 8.1 Idempotency (`service/idempotency/IdempotencyService`)

Header `X-Idempotency-Key`: required on `POST /api/v1/redemptions`; 8–128 chars, `^[A-Za-z0-9_-]+$` (FE sends a UUID v4). The header is declared `@RequestHeader(value = "X-Idempotency-Key", required = false)` and validated **in `IdempotencyService`** (no Bean Validation annotations on the parameter); missing/invalid → 400 `IDEMPOTENCY_KEY_REQUIRED`.

Algorithm for scope `REDEMPTION_CREATE`, fingerprint = hex SHA-256 of `optionId.toString()`:

1. `claim(userId, scope, key, fingerprint)` in `REQUIRES_NEW` (via `TransactionTemplate`):
   `DELETE ... WHERE user_id=? AND scope=? AND idem_key=? AND expires_at < now()` then
   `INSERT ... (status='IN_PROGRESS', expires_at = now + app.idempotency.ttl) ON CONFLICT (user_id, scope, idem_key) DO NOTHING`.
   * inserted → proceed;
   * not inserted → load row: fingerprint differs → 422 `IDEMPOTENCY_KEY_REUSED`; `COMPLETED` → **replay**: return stored `response_status` + deserialized body + stored `Location` (`response_location`) with header `X-Idempotent-Replayed: true`; `IN_PROGRESS` and `created_at >= now − in-progress-timeout` → 409 `IDEMPOTENCY_IN_PROGRESS`; `IN_PROGRESS` and older (the original request crashed after its claim committed) → **reclaim**: `UPDATE lottery.idempotency_keys SET created_at = now(), expires_at = now() + :ttl WHERE id = :id AND status = 'IN_PROGRESS' AND created_at < now() - :inProgressTimeout` → 1 row: proceed (WARN `"idempotency key reclaimed"`), 0 rows: 409 `IDEMPOTENCY_IN_PROGRESS`. (The one-PENDING-per-user unique index remains the backstop against a double reservation.)
2. Business operation + `complete(claimId, status, bodyJson, location)` in **one** transaction (`complete` is `@Transactional(propagation = MANDATORY)`; the orchestrator runs both inside a `TransactionTemplate`).
3. On any exception from step 2: `release(claimId)` (`REQUIRES_NEW` delete) and rethrow — the client may retry with the same key after fixing the cause.
4. `IdempotencyCleanupJob` (thin wrapper, `@SchedulerLock(name = "idempotencyCleanup")`) → `IdempotencyService.purgeExpired(now)` deletes rows with `expires_at < now`.

### 8.2 Create (`RedemptionService.create(userId, jwt, CreateRedemptionRequest, idemKey)`)

0. **Before** the idempotency claim: `ReauthGuard.requireRecentAuth(jwt)` → 403 `REAUTH_REQUIRED` (a stale token never consumes a key).
1. Idempotency claim (8.1). Then, inside step 2 of 8.1, starting with `LockTimeouts.apply()`:
2. Load option; absent → 404 `REDEMPTION_OPTION_NOT_FOUND`; inactive → 400 `REDEMPTION_OPTION_INACTIVE`.
3. `cost = option.pointsCost`; `cost < app.redemption.min-points` → 400 `BELOW_MIN_REDEMPTION` (defensive; also enforced on option save).
4. Eligibility (`RedemptionEligibilityService.evaluate(userId, now)`, shared with `GET /api/v1/redemptions/eligibility`), mapped to the first failing rule in this order:
   * `accountStatus != ACTIVE` → 403 `ACCOUNT_RESTRICTED`;
   * `require-phone-verification` and `!phone_verified` → 403 `PHONE_NOT_VERIFIED`;
   * account age (`users.created_at`) < `min-account-age-days` → 403 `REDEMPTION_NOT_ELIGIBLE` (message includes the date it becomes eligible);
   * matured share: `lifetime = Σ reward_points` of the user's conversions with `status IN ('PENDING','APPROVED')`; `matured` = same sum over those with `created_at <= now − matured-credit-age-days`; `lifetime > 0 && matured < lifetime × min-matured-credit-share` → 403 `REDEMPTION_NOT_ELIGIBLE`;
   * a `PENDING` redemption exists → 409 `REDEMPTION_LIMIT_EXCEEDED`;
   * caps: `Σ points_cost` of the user's redemptions with `status IN ('PENDING','APPROVED')` created in the last 24 h (resp. 7 days) `+ cost > max-points-per-day` (resp. `max-points-per-week`) → 403 `REDEMPTION_CAP_EXCEEDED`.
5. Insert redemption (`PENDING`, snapshots), then `ledger.post(PostingSpec(userId, REDEMPTION_RESERVE, ...), L6 builder)` — the builder checks `debt > 0` → 403 `ACCOUNT_RESTRICTED` and `available < cost` → 400 `INSUFFICIENT_POINTS` against **locked** balances; set `reserve_txn_id`. A unique violation on `ux_redemptions_one_pending_per_user` (concurrent create) → 409 `REDEMPTION_LIMIT_EXCEEDED` (checked via `PgErrors` constraint name).
6. Return `RedemptionDto` with **201**, `Location: /api/v1/redemptions/{id}` (stored for replay). Log INFO `redemption requested userId redemptionId pointsCost`.

### 8.3 Admin decisions and user cancel

Common to approve and reject: `LockTimeouts.apply()`; lock redemption; **`CurrentUser.get().equals(redemption.userId)` → 403 `SELF_ACTION_FORBIDDEN`** (no admin decides their own redemption; DB CHECK `ck_redemption_requests_not_self` is the backstop); status must be `PENDING` (else 409 `INVALID_REDEMPTION_STATE`); set `decided_by`, `decided_at`; audit (`REDEMPTION_APPROVE` / `REDEMPTION_REJECT`, snapshot without voucher code).

* Approve `PUT /api/v1/admin/redemptions/{id}/approve` `{voucherCode?, fulfillmentReference?, adminNote?}` — at least one of `voucherCode`/`fulfillmentReference` non-blank (400 `VALIDATION_FAILED` otherwise). After the redemption lock, **re-check the user**: `accountStatus == ACTIVE` and (if `require-phone-verification`) `phone_verified` — else 409 `USER_NOT_ELIGIBLE` (message says which; the admin should reject). Then post L7 with the builder checking `debt > 0` → 409 `USER_HAS_DEBT` on the locked DEBT balance; set `APPROVED`, `settle_txn_id`, fields. Log INFO (never the voucher code).
* Reject `PUT /api/v1/admin/redemptions/{id}/reject` `{reason}` (required, ≤ 500) — post L8; `REJECTED`, `rejection_reason`.
* User cancel `POST /api/v1/redemptions/{id}/cancel` — own redemption (else 404 `REDEMPTION_NOT_FOUND`), `PENDING` only (else 409 `INVALID_REDEMPTION_STATE`); post L8; `CANCELLED`, `decided_at = now`, `decided_by` stays `NULL`.

Voucher codes are stored as plain text in P0 (see Q4); never logged; returned in full only to the owning user when `APPROVED` and to admins via `GET /api/v1/admin/redemptions/{id}` (audited as `VOUCHER_VIEW`); masked in admin lists (9.2).

### 8.4 Admin conversion review (`ConversionReviewService`)

`PUT /api/v1/admin/conversions/{id}/review` `{ "action": "CREDIT" | "REJECT" | "APPLY_REVERSAL" | "DISMISS", "note": "string (required, ≤ 500)" }`. Transaction: `LockTimeouts.apply()` → advisory lock for `(network_id, external_txn_id)` (6.5) → lock conversion → `CurrentUser.get().equals(conversion.userId)` → 403 `SELF_ACTION_FORBIDDEN` → dispatch; audit `CONVERSION_REVIEW` (before/after status, flag, action, note).

| Current state | Action | Effect |
|---|---|---|
| `UNDER_REVIEW` | `CREDIT` | Recompute `reward_points` with the snapshot `margin_applied` (currency still not configured → 400 `VALIDATION_FAILED`; GENERIC capped by `offer.reward_points`). Evaluate the reference's events (7.6.2 steps 3, 7): `net > 0` → post L1 (`cycle = 0`) or L5 (`cycle > 0`), `status = PENDING` (keep the original `hold_until`; the reversal window runs from the provider event); `net <= 0` → `status = REVERSED` without ledger. Non-matching events → also `review_required = true`. |
| `UNDER_REVIEW` | `REJECT` | `status = REJECTED` (terminal, no ledger). |
| `PENDING`/`APPROVED` with `review_required` | `APPLY_REVERSAL` | Insert a `conversion_events` row (`source = ADMIN`, `kind = REVERSAL`, `provider_event_key = "ADMIN:" + UUID`, `signed_amount = −payout_amount`, `created_by`); `review_required = false`, `review_dismissed_at = now`; run the resolver → L3/L4. |
| `PENDING`/`APPROVED` with `review_required` | `DISMISS` | `review_required = false`, `review_dismissed_at = now`, `release_attempts = 0`, `next_release_attempt_at = NULL`; run the resolver (applies any matching events that arrived while frozen). |
| anything else | any | 409 `INVALID_CONVERSION_STATE` |

Each effect writes a `conversion_status_history` row with `actor_id`.

---

## 9. REST API contract

Conventions (existing): prefix `/api/v1`; JWT required except `/api/public/**`; admin endpoints under `/api/v1/admin/**`, protected by the URL rule **and** class-level `@PreAuthorize("hasRole('ADMIN')")` (4.4); Jackson ISO-8601 for `Instant` (e.g. `"2026-12-02T20:11:38.123456Z"`); BigDecimal as JSON numbers; points as JSON integers; nullable fields are present with `null` (not omitted); errors use `ErrorResponse`.

### 9.1 Shared shapes

```json
// ErrorResponse (existing; timestamp is LocalDateTime without zone — FE must not parse it)
{ "timestamp": "2026-12-02T22:11:38.123", "status": 400, "error": "INSUFFICIENT_POINTS",
  "message": "Not enough available points", "path": "/api/v1/redemptions" }

// Page<T> (VIA_DTO)
{ "content": [ ... ], "page": { "size": 20, "number": 0, "totalElements": 57, "totalPages": 3 } }
```

Paged endpoints accept `page` (0-based), `size` (default 20; values above 100 are clamped to 100 by `WebPagingConfig`), and — only where a whitelist is listed below — `sort` (`field,asc|desc`). Each controller validates `pageable.getSort()` against its whitelist with `util/SortWhitelist.validate(pageable, Set<String>)`; any other property → 400 `INVALID_PARAMETER` (`InvalidParameterException`). Endpoints without a whitelist ignore `sort` and use the fixed order given. (Needed because JPQL `@Query` methods throw `InvalidDataAccessApiUsageException`, not `PropertyReferenceException`, and native queries would put the raw property into SQL.)

### 9.2 Endpoints

#### User — offers, offerwall

| Method | Path | Rate limit | Request | Success | Errors |
|---|---|---|---|---|---|
| GET | `/api/v1/offers` | read | `?page&size` (fixed order `sort_order ASC, created_at DESC`; `sort` ignored) | 200 `Page<OfferDto>` | — |
| POST | `/api/v1/offers/{offerId}/click` | click | no body | 201 `OfferClickResponse` | 404 `OFFER_NOT_FOUND`, 400 `OFFER_NOT_AVAILABLE` (inactive offer/network, profile-country mismatch, or IP-country mismatch), 400 `INVALID_PARAMETER` (bad UUID) |
| GET | `/api/v1/offerwall/providers` | read | — | 200 `OfferwallProviderDto[]` (empty when none enabled) | — |
| GET | `/api/v1/offerwall/{provider}` | offerwall | — | 200 `OfferwallUrlResponse` | 404 `OFFERWALL_UNAVAILABLE` (unknown/disabled/no token) |

Offer list query (native, JOIN to networks, no N+1; repository called with `PageRequest.of(page, size)` without a Sort):

```sql
SELECT o.* FROM lottery.offers o JOIN lottery.advertiser_networks n ON n.id = o.network_id
WHERE o.active AND n.active
  AND (cardinality(o.country_codes) = 0 OR CAST(:country AS text) = ANY(o.country_codes))
ORDER BY o.sort_order ASC, o.created_at DESC
-- countQuery: SELECT count(*) FROM lottery.offers o JOIN lottery.advertiser_networks n ON n.id = o.network_id WHERE <same filter>
```

`:country` = the profile country if it matches `^[A-Z]{2}$`, else `null` (then only offers with empty `country_codes` match; `CAST` avoids Postgres' "could not determine data type of parameter" for a null bind). The profile country is a **filter/display hint only** (users can edit it).

```json
// OfferDto (never contains tracking URL or payout)
{ "id": "uuid", "networkCode": "admitad", "title": "string", "description": "string|null",
  "imageUrl": "string|null", "rewardPoints": 1500, "countryCodes": ["UA"] }

// OfferClickResponse
{ "clickId": "uuid", "redirectUrl": "https://track.example.com/c?sub=3f2c...-uuid" }

// OfferwallProviderDto
{ "provider": "bitlabs", "name": "BitLabs" }

// OfferwallUrlResponse  (uid = the user's pseudonymous offerwall id, 7.4)
{ "provider": "bitlabs", "url": "https://web.bitlabs.ai/?uid=4fK9...22chars&token=<appToken>&theme=DARK" }
```

Click creation: re-check offer/network active and profile-country eligibility; if `app.clicks.geo-country-header` is configured and the request carries a value matching `^[A-Z]{2}$`, store it as `ip_country_code` and, when the offer has `country_codes`, require it to be in the list (else 400 `OFFER_NOT_AVAILABLE`, log INFO `geo mismatch`). `clickId = UUID.randomUUID()`, `redirectUrl = template.replace("{click_id}", URLEncoder.encode(clickId.toString(), UTF_8))`, store `ip_hash = hmacHex("HmacSHA256", pepper, remoteIp)` (null if pepper blank), `user_agent` (truncate 512), `profile_country_code` (only if ISO). Log INFO `click created userId offerId clickId`.

#### User — points

| Method | Path | Rate limit | Success |
|---|---|---|---|
| GET | `/api/v1/points/balance` | read | 200 `PointsBalanceDto` |
| GET | `/api/v1/points/ledger` | read | 200 `Page<LedgerEntryDto>` (sort whitelist `createdAt`; default `createdAt,desc`) |
| GET | `/api/v1/points/conversions` | read | 200 `Page<ConversionDto>` (sort whitelist `createdAt`; default `createdAt,desc`) |

```json
// PointsBalanceDto
{ "pending": 2100, "available": 5600, "reserved": 0, "debt": 0, "minRedemptionPoints": 5000 }

// LedgerEntryDto (only entries on the caller's own accounts; DEBT rows sign-mapped, 6.7)
{ "id": "uuid", "transactionId": "uuid", "transactionType": "CONVERSION_RELEASE",
  "accountType": "AVAILABLE",            // PENDING | AVAILABLE | REDEEM_RESERVED | DEBT
  "amount": 700, "balanceAfter": 5600,   // DEBT: amount > 0 = owed increased; balanceAfter = owed (>= 0)
  "referenceType": "CONVERSION",         // CONVERSION | REDEMPTION
  "referenceId": "uuid", "description": "string|null", "createdAt": "2026-12-02T20:11:38Z" }

// ConversionDto (no payout, no margin)
{ "id": "uuid", "networkCode": "bitlabs", "networkName": "BitLabs", "offerTitle": "string|null",
  "rewardPoints": 700,
  "status": "PENDING",                   // PENDING | APPROVED | REVERSED | UNDER_REVIEW | REJECTED
  "underReview": false,                  // true when status = UNDER_REVIEW or review_required
  "holdUntil": "2027-01-01T20:11:38Z", "createdAt": "2026-12-02T20:11:38Z",
  "approvedAt": null, "reversedAt": null }
```

`offerTitle` = `offer.title` if linked, else `conversion.offer_name` (null for BitLabs; FE shows the network name).

#### User — redemption

| Method | Path | Rate limit | Request | Success | Errors |
|---|---|---|---|---|---|
| GET | `/api/v1/redemption-options` | read | — | 200 `RedemptionOptionDto[]` (active only, order `sortOrder, pointsCost`) | — |
| GET | `/api/v1/redemptions/eligibility` | read | — | 200 `RedemptionEligibilityDto` | — |
| POST | `/api/v1/redemptions` | redemption | header `X-Idempotency-Key`; body `CreateRedemptionRequest` | 201 `RedemptionDto` (+`Location`); replay: stored status + `Location` + `X-Idempotent-Replayed: true` | 403 `REAUTH_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`, 400 `VALIDATION_FAILED`, 404 `REDEMPTION_OPTION_NOT_FOUND`, 400 `REDEMPTION_OPTION_INACTIVE`, 400 `BELOW_MIN_REDEMPTION`, 400 `INSUFFICIENT_POINTS`, 403 `PHONE_NOT_VERIFIED`, 403 `ACCOUNT_RESTRICTED`, 403 `REDEMPTION_NOT_ELIGIBLE`, 403 `REDEMPTION_CAP_EXCEEDED`, 409 `REDEMPTION_LIMIT_EXCEEDED`, 409 `IDEMPOTENCY_IN_PROGRESS`, 409 `CONCURRENT_UPDATE`, 422 `IDEMPOTENCY_KEY_REUSED`, 429 `RATE_LIMITED` |
| GET | `/api/v1/redemptions` | read | `?page&size` (sort whitelist `createdAt`; default `createdAt,desc`) | 200 `Page<RedemptionDto>` | — |
| POST | `/api/v1/redemptions/{id}/cancel` | redemption | — | 200 `RedemptionDto` | 404 `REDEMPTION_NOT_FOUND`, 409 `INVALID_REDEMPTION_STATE` |

```json
// RedemptionOptionDto
{ "id": "uuid", "code": "GIFT_CARD_UAH_500", "title": "string", "description": "string|null",
  "pointsCost": 13000, "faceValue": 500.00, "faceCurrency": "UAH", "imageUrl": "string|null" }

// RedemptionEligibilityDto (same rules as 8.2 step 4, evaluated without locks; per-option affordability is checked by FE)
{ "eligible": false,
  "reasons": ["PHONE_NOT_VERIFIED", "ACCOUNT_TOO_NEW"],   // RedemptionBlockReason[], empty when eligible
  "eligibleFrom": "2027-01-16T10:00:00Z",                 // set only for ACCOUNT_TOO_NEW, else null
  "remainingDailyPoints": 50000, "remainingWeeklyPoints": 100000, "minRedemptionPoints": 5000 }

// CreateRedemptionRequest
{ "optionId": "uuid" }                    // @NotNull

// RedemptionDto
{ "id": "uuid", "optionId": "uuid", "optionCode": "GIFT_CARD_UAH_500", "optionTitle": "string",
  "pointsCost": 13000, "faceValue": 500.00, "faceCurrency": "UAH",
  "status": "PENDING",                    // PENDING | APPROVED | REJECTED | CANCELLED
  "voucherCode": null,                    // non-null only when APPROVED and set by admin
  "fulfillmentReference": null,           // non-null only when APPROVED and set by admin
  "rejectionReason": null,                // non-null only when REJECTED
  "createdAt": "2026-12-02T20:11:38Z", "decidedAt": null }
```

`RedemptionBlockReason` ↔ error code: `PHONE_NOT_VERIFIED` ↔ `PHONE_NOT_VERIFIED`, `ACCOUNT_RESTRICTED`/`HAS_DEBT` ↔ `ACCOUNT_RESTRICTED`, `PENDING_EXISTS` ↔ `REDEMPTION_LIMIT_EXCEEDED`, `ACCOUNT_TOO_NEW`/`INSUFFICIENT_MATURED_POINTS` ↔ `REDEMPTION_NOT_ELIGIBLE`, `CAP_REACHED` (remaining daily or weekly < `minRedemptionPoints`) ↔ `REDEMPTION_CAP_EXCEEDED`.

#### User — profile (behaviour change only)

| Method | Path | Change |
|---|---|---|
| PUT | `/api/v1/users/me` | `country` must be ISO alpha-2 or null (400 `VALIDATION_FAILED`); a phone change is normalized to E.164 (400 `VALIDATION_FAILED` if impossible) and requires recent auth (403 `REAUTH_REQUIRED`) |
| POST | `/api/v1/users/me/verification/phone/send` | 400 `VALIDATION_FAILED` (no/invalid phone), 409 `PHONE_ALREADY_IN_USE`, 429 `RATE_LIMITED` (+`Retry-After`), 403 `FEATURE_DISABLED` outside the `local` profile |
| POST | `/api/v1/users/me/verification/phone/confirm` | 400 `VERIFICATION_CODE_INVALID`, 409 `PHONE_ALREADY_IN_USE`, 429 `RATE_LIMITED` (policy `otp-confirm`) |
| POST | `/api/v1/users/me/phone/otp`, `/api/v1/users/me/phone/verify` | **removed** (404) |

#### Admin (`hasRole('ADMIN')`; 401 without JWT, 403 for non-admin)

| Method | Path | Request | Success | Errors |
|---|---|---|---|---|
| GET | `/api/v1/admin/networks` | — | 200 `AdminNetworkDto[]` (order by code) | |
| POST | `/api/v1/admin/networks` | `CreateNetworkRequest` | 201 `AdminNetworkDto` | 400 `VALIDATION_FAILED`, 409 `NETWORK_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/networks/{id}` | `UpdateNetworkRequest` | 200 `AdminNetworkDto` | 404 `NETWORK_NOT_FOUND`, 400 `VALIDATION_FAILED`, 409 `CONCURRENT_UPDATE` |
| GET | `/api/v1/admin/offers` | `?networkId&page&size` (sort whitelist `createdAt, sortOrder`; default `createdAt,desc`) | 200 `Page<AdminOfferDto>` | |
| POST | `/api/v1/admin/offers` | `CreateOfferRequest` | 201 `AdminOfferDto` | 404 `NETWORK_NOT_FOUND`, 400 `NETWORK_NOT_SUPPORTED` (non-GENERIC network), 400 `VALIDATION_FAILED`, 409 `OFFER_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/offers/{id}` | `UpdateOfferRequest` | 200 `AdminOfferDto` | 404 `OFFER_NOT_FOUND`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/redemption-options` | — | 200 `AdminRedemptionOptionDto[]` (all) | |
| POST | `/api/v1/admin/redemption-options` | `UpsertRedemptionOptionRequest` | 201 `AdminRedemptionOptionDto` | 400 `VALIDATION_FAILED` (incl. price below floor), 400 `BELOW_MIN_REDEMPTION`, 409 `REDEMPTION_OPTION_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/redemption-options/{id}` | `UpsertRedemptionOptionRequest` (code immutable: must equal existing) | 200 | 404 `REDEMPTION_OPTION_NOT_FOUND`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/redemptions` | `?status&page&size` (sort whitelist `createdAt`; default `createdAt,asc`) | 200 `Page<AdminRedemptionDto>` (`voucherCode` masked) | |
| GET | `/api/v1/admin/redemptions/{id}` | — | 200 `AdminRedemptionDto` (full `voucherCode`; audited `VOUCHER_VIEW` when non-null) | 404 `REDEMPTION_NOT_FOUND` |
| PUT | `/api/v1/admin/redemptions/{id}/approve` | `ApproveRedemptionRequest` | 200 `AdminRedemptionDto` | 404, 403 `SELF_ACTION_FORBIDDEN`, 409 `INVALID_REDEMPTION_STATE`, 409 `USER_HAS_DEBT`, 409 `USER_NOT_ELIGIBLE`, 400 `VALIDATION_FAILED` |
| PUT | `/api/v1/admin/redemptions/{id}/reject` | `RejectRedemptionRequest` | 200 `AdminRedemptionDto` | 404, 403 `SELF_ACTION_FORBIDDEN`, 409 `INVALID_REDEMPTION_STATE` |
| PUT | `/api/v1/admin/users/{userId}/phone-verification` | `PhoneVerificationOverrideRequest` | 200 `AdminPhoneVerificationDto` | 404 `USER_NOT_FOUND`, 403 `SELF_ACTION_FORBIDDEN`, 409 `PHONE_ALREADY_IN_USE`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/conversions` | `?status&userId&networkId&needsReview&page&size` (sort whitelist `createdAt`; default `createdAt,desc`; `needsReview=true` ⇒ `status = UNDER_REVIEW OR review_required`) | 200 `Page<AdminConversionDto>` | |
| PUT | `/api/v1/admin/conversions/{id}/review` | `ReviewConversionRequest` | 200 `AdminConversionDto` | 404 `CONVERSION_NOT_FOUND`, 403 `SELF_ACTION_FORBIDDEN`, 409 `INVALID_CONVERSION_STATE`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/postbacks` | `?status&networkCode&page&size` (sort whitelist `receivedAt`; default `receivedAt,desc`) | 200 `Page<PostbackEventDto>` | |
| GET | `/api/v1/admin/audit-log` | `?entityType&entityId&page&size` (fixed order `created_at DESC`) | 200 `Page<AdminAuditLogDto>` | |

```json
// AdminNetworkDto
{ "id": "uuid", "code": "bitlabs", "name": "BitLabs", "adapterType": "BITLABS",     // BITLABS | GENERIC
  "secretRef": "bitlabs", "secretConfigured": true,
  "allowedIps": ["20.76.54.40/29", "18.199.243.90"], "payoutCurrency": "USD",
  "platformMargin": 0.3, "holdDays": 30, "maxPayoutPerConversion": 20.0,
  "postbackMode": "ACTIVE",                                                        // ACTIVE | QUARANTINE | DISABLED
  "active": true,
  "postbackConfig": null,                                                          // GenericPostbackConfig | null
  "postbackUrl": "https://api.example.com/api/public/postback/bitlabs",
  "postbackUrlExample": null,                                                      // GENERIC only, see below
  "stats": { "conversions90d": 412, "reversed90d": 9, "reversalRate90d": 0.0218 },
  "createdAt": "...", "modifiedAt": "..." }

// CreateNetworkRequest
{ "code": "admitad", "name": "Admitad", "adapterType": "GENERIC", "secretRef": "admitad",
  "allowedIps": [], "payoutCurrency": "USD", "platformMargin": 0.3, "holdDays": 7,
  "maxPayoutPerConversion": 50.0, "postbackMode": "ACTIVE", "active": true,
  "postbackConfig": { ...GenericPostbackConfig... } }

// UpdateNetworkRequest — same as Create without "code" and "adapterType" (both immutable)
```

`stats` comes from one grouped query over `conversions` created in the last 90 days for all listed networks (`count(*)`, `count(*) FILTER (WHERE status = 'REVERSED')`; rate = reversed / count, 0 when count = 0). `postbackUrlExample` (GENERIC) is built from `postbackConfig`: `{postbackUrl}?{clickIdParam}={CLICK_ID}&{txnIdParam}={TXN_ID}[&{payoutParam}={PAYOUT}][&{currencyParam}={CURRENCY}][&{statusParam}={STATUS}]&{signatureParam}=` followed by `<APP_NETWORKS_SECRETS_{SECRETREF}>` (TOKEN) or `<hex HMAC-SHA256 of everything before this parameter>` (HMAC_SHA256); `{CLICK_ID}` etc. are placeholders the admin replaces with the network's own macro syntax.

Network validation (all in `NetworkAdminService`, `InvalidRequestException` → 400 `VALIDATION_FAILED` unless noted): `code`/`secretRef` `^[a-z0-9]{2,32}$`; `secretRef` not used by another network; `name` 1–120; `payoutCurrency` must be a key of `app.points.points-per-unit`; `platformMargin` and `maxPayoutPerConversion` are normalized with `setScale(4, HALF_UP)` **before** validation; margin within `[min-margin, max-margin]`; `maxPayoutPerConversion > 0`; `holdDays` within `[min-hold-days, 180]`; each `allowedIps` entry is a **literal** IPv4/IPv6 address or CIDR (regex check first — `IpAddressMatcher` alone would resolve hostnames — then `new IpAddressMatcher(entry)`); GENERIC requires `postbackConfig` (validated as in 5.4), BITLABS requires it null; `signatureMode = TOKEN` requires non-empty `allowedIps`. Margin/hold/cap changes apply to future conversions only (snapshotted on the conversion). Every create/update writes `admin_audit_log` (`NETWORK_CREATE`/`NETWORK_UPDATE`, before/after incl. `postbackMode`).

```json
// AdminOfferDto
{ "id": "uuid", "networkId": "uuid", "networkCode": "admitad", "externalId": "string",
  "title": "string", "description": "string|null", "imageUrl": "string|null",
  "trackingUrlTemplate": "https://.../?subid={click_id}", "payout": 2.5, "payoutCurrency": "USD",
  "rewardPoints": 1750, "maxRewardPoints": 1750, "maxConversionsPerClick": 1, "maxConversionsPerUser": null,
  "countryCodes": ["UA"], "active": true, "sortOrder": 0, "createdAt": "...", "modifiedAt": "..." }

// CreateOfferRequest
{ "networkId": "uuid", "externalId": "string", "title": "string", "description": "string|null",
  "imageUrl": "string|null", "trackingUrlTemplate": "string", "payout": 2.5, "rewardPoints": 1750,
  "maxConversionsPerClick": 1, "maxConversionsPerUser": null,
  "countryCodes": ["UA"], "active": true, "sortOrder": 0 }

// UpdateOfferRequest — same as Create without "networkId" and "externalId"
```

Offer validation: `trackingUrlTemplate` starts with `https://`, contains `{click_id}`, ≤ 2048; `payout` normalized `setScale(4, HALF_UP)`, `> 0`; `rewardPoints >= 1` and `<= maxRewardPoints` where `maxRewardPoints = rewardCalculator.rewardPoints(payout, network.payoutCurrency, network.platformMargin)`; `maxConversionsPerClick` 1–100 (default 1); `maxConversionsPerUser` null or ≥ 1; `countryCodes` each `^[A-Z]{2}$`; `imageUrl` null or `https://...` ≤ 500. Audited (`OFFER_CREATE`/`OFFER_UPDATE`).

```json
// AdminRedemptionOptionDto = RedemptionOptionDto + { "active": true, "sortOrder": 0,
//     "minPointsCost": 11875, "impliedPointsPerUnit": 26.0, "createdAt": "...", "modifiedAt": "..." }

// UpsertRedemptionOptionRequest
{ "code": "GIFT_CARD_UAH_500", "title": "string", "description": "string|null", "pointsCost": 13000,
  "faceValue": 500.00, "faceCurrency": "UAH", "imageUrl": "string|null", "active": true, "sortOrder": 0 }
```

Option pricing validation: `faceCurrency` must be a key of `app.redemption.face-value-points-per-unit` (else 400 `VALIDATION_FAILED`); `faceValue` normalized `setScale(2, HALF_UP)`; `minPointsCost = ceil(faceValue × rate × (1 − price-tolerance))`; `pointsCost < minPointsCost` → 400 `VALIDATION_FAILED` ("points cost below the face-value floor"); `pointsCost < min-points` → 400 `BELOW_MIN_REDEMPTION`. `impliedPointsPerUnit = pointsCost / faceValue` (scale 2, HALF_UP) is returned so the admin form can show it. Example: 500 UAH × 25 × 0.95 = 11,875 → a typo of 1,300 is rejected. Audited (`REDEMPTION_OPTION_CREATE`/`UPDATE`) — the audit log is the option change history.

```json
// AdminRedemptionDto = RedemptionDto + {
  "userId": "uuid", "userEmail": "string|null", "userPhone": "string|null", "phoneVerified": true,
  "adminNote": "string|null", "decidedBy": "uuid|null",
  "userStats": { "accountCreatedAt": "...", "approvedConversions": 12, "reversedConversions": 1,
                 "underReviewConversions": 0, "pendingPoints": 2100, "availablePoints": 5600, "debtPoints": 0,
                 "lifetimeCreditedPoints": 21000, "pointsReleasedLast7Days": 3500 } }
// In GET /admin/redemptions (list) voucherCode is masked: "****" + last 4 chars (or "****" if length <= 4), null stays null.
```

`userStats` definitions: counts by conversion status; `lifetimeCreditedPoints = Σ reward_points` over conversions with `status IN ('PENDING','APPROVED')`; `pointsReleasedLast7Days = Σ reward_points` over `APPROVED` conversions with `approved_at >= now − 7 days` (FE highlights it when > 0: "points released recently"); balances from `points_accounts` (`debtPoints` positive). **Batch loading for the list (no N+1):** for the page's distinct `userId`s run exactly three queries — (1) one aggregate over `conversions WHERE user_id IN (:ids) GROUP BY user_id` with `count(*) FILTER (WHERE status = ...)` and `SUM(reward_points) FILTER (...)`; (2) `points_accounts WHERE user_id IN (:ids)`; (3) users with profile + onboarding (`join fetch`) — and the redemption page query fetches the option with `join fetch`.

```json
// ApproveRedemptionRequest
{ "voucherCode": "string|null", "fulfillmentReference": "string|null", "adminNote": "string|null" }
// RejectRedemptionRequest
{ "reason": "string" }

// PhoneVerificationOverrideRequest
{ "verified": true, "reason": "string" }          // reason required, <= 500
// AdminPhoneVerificationDto
{ "userId": "uuid", "phone": "+380*****67", "phoneVerified": true }

// AdminConversionDto
{ "id": "uuid", "networkCode": "bitlabs", "userId": "uuid", "offerId": "uuid|null", "clickId": "uuid|null",
  "externalTxnId": "string", "offerName": "string|null", "payoutAmount": 1.0, "payoutCurrency": "USD",
  "marginApplied": 0.3, "rewardPoints": 700, "status": "PENDING", "cycle": 0, "holdUntil": "...",
  "reviewRequired": false, "reviewReason": "string|null", "releaseAttempts": 0,
  "createdAt": "...", "approvedAt": null, "reversedAt": null, "reversalReason": null,
  "clawbackPoints": 0, "debtPoints": 0 }

// ReviewConversionRequest
{ "action": "CREDIT", "note": "string" }        // CREDIT | REJECT | APPLY_REVERSAL | DISMISS (8.4); note required, <= 500

// PostbackEventDto (rawQuery is already redacted)
{ "id": "uuid", "networkCode": "bitlabs", "receivedAt": "...", "remoteIp": "18.199.243.90", "httpMethod": "GET",
  "rawQuery": "string|null", "sampled": false, "signatureValid": true, "ipAllowed": true, "eventKind": "CREDIT",
  "providerEventKey": "string|null", "conversionRef": "string|null",
  "processingStatus": "APPLIED", "errorMessage": "string|null", "conversionId": "uuid|null", "processedAt": "..." }

// AdminAuditLogDto
{ "id": "uuid", "actorId": "uuid", "action": "NETWORK_UPDATE", "entityType": "NETWORK", "entityId": "uuid|null",
  "before": { }, "after": { }, "reason": "string|null", "createdAt": "..." }
```

#### Public

| Method | Path | Notes |
|---|---|---|
| GET, POST | `/api/public/postback/{networkCode}` | section 7 |

#### Legacy (behaviour change only)

| Method | Path | New behaviour with default flags |
|---|---|---|
| POST | `/api/v1/wallet/deposit`, `/api/v1/wallet/withdraw`, `/api/v1/wallet/payment-methods` | 403 `FEATURE_DISABLED` |
| POST | `/api/v1/competitions/{id}/join`, `/api/v1/competitions/{id}/submit` | 403 `FEATURE_DISABLED` |
| POST | `/api/v1/tasks/{taskId}/claim` | reputation only; no currency credit; race fixed |

### 9.3 Error handling (`exception/`)

New base class:

```java
public abstract class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String errorCode;
    protected ApiException(HttpStatus status, String errorCode, String message) { super(message); ... }
    // getters
}
```

One handler `@ExceptionHandler(ApiException.class)` builds `ErrorResponse(status, error = errorCode, message, path)`; `RateLimitExceededException` additionally sets `Retry-After`. Existing exceptions/handlers stay unchanged.

| Exception (new, extends `ApiException`) | HTTP | `error` |
|---|---|---|
| `FeatureDisabledException` | 403 | `FEATURE_DISABLED` |
| `InvalidRequestException(String message)` — cross-field/business validation (network config, offer limits, option price floor, approve needs code or reference, margin/hold bounds, phone normalization) | 400 | `VALIDATION_FAILED` |
| `InvalidParameterException` — sort property not whitelisted, malformed query parameter | 400 | `INVALID_PARAMETER` |
| `OfferNotFoundException` | 404 | `OFFER_NOT_FOUND` |
| `OfferNotAvailableException` | 400 | `OFFER_NOT_AVAILABLE` |
| `OfferAlreadyExistsException` | 409 | `OFFER_ALREADY_EXISTS` |
| `NetworkNotFoundException` | 404 | `NETWORK_NOT_FOUND` |
| `NetworkAlreadyExistsException` | 409 | `NETWORK_ALREADY_EXISTS` |
| `NetworkNotSupportedException` | 400 | `NETWORK_NOT_SUPPORTED` |
| `OfferwallUnavailableException` | 404 | `OFFERWALL_UNAVAILABLE` |
| `ConversionNotFoundException` | 404 | `CONVERSION_NOT_FOUND` |
| `InvalidConversionStateException` | 409 | `INVALID_CONVERSION_STATE` |
| `InsufficientPointsException` | 400 | `INSUFFICIENT_POINTS` |
| `BelowMinRedemptionException` | 400 | `BELOW_MIN_REDEMPTION` |
| `RedemptionOptionNotFoundException` | 404 | `REDEMPTION_OPTION_NOT_FOUND` |
| `RedemptionOptionInactiveException` | 400 | `REDEMPTION_OPTION_INACTIVE` |
| `RedemptionOptionAlreadyExistsException` | 409 | `REDEMPTION_OPTION_ALREADY_EXISTS` |
| `RedemptionNotFoundException` | 404 | `REDEMPTION_NOT_FOUND` |
| `InvalidRedemptionStateException` | 409 | `INVALID_REDEMPTION_STATE` |
| `RedemptionLimitExceededException` | 409 | `REDEMPTION_LIMIT_EXCEEDED` |
| `RedemptionNotEligibleException(String message, Instant eligibleFrom)` | 403 | `REDEMPTION_NOT_ELIGIBLE` |
| `RedemptionCapExceededException` | 403 | `REDEMPTION_CAP_EXCEEDED` |
| `UserHasDebtException` | 409 | `USER_HAS_DEBT` |
| `UserNotEligibleException` | 409 | `USER_NOT_ELIGIBLE` |
| `SelfActionForbiddenException` | 403 | `SELF_ACTION_FORBIDDEN` |
| `PhoneNotVerifiedException` | 403 | `PHONE_NOT_VERIFIED` |
| `PhoneAlreadyInUseException` | 409 | `PHONE_ALREADY_IN_USE` |
| `InvalidVerificationCodeException` | 400 | `VERIFICATION_CODE_INVALID` |
| `AccountRestrictedException` | 403 | `ACCOUNT_RESTRICTED` |
| `ReauthRequiredException` | 403 | `REAUTH_REQUIRED` |
| `IdempotencyKeyRequiredException` | 400 | `IDEMPOTENCY_KEY_REQUIRED` |
| `IdempotencyKeyReusedException` | 422 | `IDEMPOTENCY_KEY_REUSED` |
| `IdempotencyRequestInProgressException` | 409 | `IDEMPOTENCY_IN_PROGRESS` |
| `RateLimitExceededException(long retryAfterSeconds)` | 429 | `RATE_LIMITED` |
| `LedgerInvariantViolationException` | 500 | `INTERNAL_ERROR` (message generic to client, details logged) |
| `DuplicateLedgerTransactionException` | 500 | `INTERNAL_ERROR` (state check passed but the ledger already has the key ⇒ divergence; ERROR + metric `ledger.idempotency_collision`) |
| `CurrencyNotConfiguredException` | 500 | `INTERNAL_ERROR` (only reachable from admin paths; postbacks turn it into review) |

`InvalidPostbackException` is not an `ApiException` (7.2).

Additional handlers in `GlobalExceptionHandler` (Spring picks the most specific exception type, so these win over the existing generic `RuntimeException` handler; `AuthenticationException` mostly occurs in filters and is listed for completeness):

| Exception | HTTP | `error` |
|---|---|---|
| `org.springframework.security.access.AccessDeniedException` | 403 | `FORBIDDEN` |
| `org.springframework.security.core.AuthenticationException` | 401 | `UNAUTHORIZED` |
| `MethodArgumentTypeMismatchException`, `MissingServletRequestParameterException`, `HttpMessageNotReadableException`, `org.springframework.data.mapping.PropertyReferenceException` | 400 | `INVALID_PARAMETER` |
| `MethodArgumentNotValidException` (existing) | 400 | change `error` to `VALIDATION_FAILED` (message format unchanged) |
| `org.springframework.web.method.annotation.HandlerMethodValidationException`, `jakarta.validation.ConstraintViolationException` | 400 | `VALIDATION_FAILED` |
| `MissingRequestHeaderException` | 400 | `IDEMPOTENCY_KEY_REQUIRED` if the header is `X-Idempotency-Key`, else `INVALID_PARAMETER` |
| `org.springframework.web.servlet.resource.NoResourceFoundException` | 404 | `NOT_FOUND` |
| `HttpRequestMethodNotSupportedException` | 405 | `METHOD_NOT_ALLOWED` |
| `HttpMediaTypeNotSupportedException` | 415 | `UNSUPPORTED_MEDIA_TYPE` |
| `PessimisticLockingFailureException` (incl. `CannotAcquireLockException`), `ObjectOptimisticLockingFailureException` | 409 | `CONCURRENT_UPDATE` |

---

## 10. Backend package / class list

Legend: **N** new, **M** modified, **D** deleted. Package root `com.game.lottery`.

### BE-1

| Path | N/M/D | Notes |
|---|---|---|
| `build.gradle.kts` | M | actuator, shedlock ×2, bucket4j (4.4) |
| `src/main/resources/application.yml` | M | 4.3 |
| `.env.example`, `docker-compose.yml`, `.gitignore` | M | new env vars, `SPRING_PROFILES_ACTIVE=local`, `SWAGGER_ENABLED=true` (local), ignore `keycloak/import/lottery-users-0.json` |
| `keycloak/import/lottery-realm.json` | M | sanitized template (4.7) |
| `keycloak/lottery-users-0.json.example` | N | local admin placeholder (4.7) |
| `config/SecurityConfig` | M | `@EnableMethodSecurity`, admin URL rule, matchers, exposed headers |
| `config/CorsConfig` | M | exposedHeaders, idempotency header |
| `config/LegacyFeatureProperties`, `PointsProperties`, `NetworksProperties`, `PostbackProperties`, `OfferwallProperties`, `ClicksProperties`, `ConversionsProperties`, `RedemptionProperties`, `PhoneVerificationProperties`, `IdempotencyProperties`, `SecurityProperties` (`app.security`), `DbProperties` (`app.db`), `RateLimitProperties` | N | `@Configuration @ConfigurationProperties` pattern (4.1). `RateLimitProperties`: `boolean enabled`, `Map<String, Policy> policies`; `Policy(long capacity, Duration refillPeriod, KeyType key, boolean skipAllowlistedSources)`; `KeyType {USER, IP}`. `RedemptionProperties.faceValuePointsPerUnit: Map<String, Long>` |
| `config/ClockConfig`, `SchedulingConfig`, `WebPagingConfig`, `ForwardedHeadersGuard` | N | 4.3, 4.5 |
| `persistence/LockTimeouts`, `persistence/PgErrors` | N | 4.5 |
| `security/UserProvisioningFilter` | M | logging |
| `security/ReauthGuard` | N | 4.4 |
| `service/BankSimulationService` | M | conditional bean |
| `service/WalletService` | M | flags incl. `spendForCompetition` |
| `service/CompetitionService` | M | `requireEntryEnabled` |
| `service/GamificationService` | M | 4.6 |
| `model/UserProfile`, `model/UserTaskProgress` | M | `@DynamicUpdate` (4.6) |
| `repository/UserTaskProgressRepository` | M | lock query without join fetch |
| `repository/UserProfileRepository` | N | lock query |
| `util/PhoneNumbers` | N | 4.8 |
| `service/UserVerificationService`, `MockSmsService`, `UserProvisioningService` (phone/country update), `dto/UserUpdateRequest` (`@Pattern` on country), `controller/UserVerificationController` (`@RateLimited("otp-confirm")` on confirm), `controller/UserController` (`@AuthenticationPrincipal Jwt` for re-auth on phone change) | M | 4.8, 4.9 |
| `service/DisabledSmsService`, `service/phone/PhoneVerificationBindingService`, `service/phone/VerificationCodeCleanupService` + `VerificationCodeCleanupJob` | N | 4.8 |
| `controller/PhoneVerificationController`, `service/VerificationCodeService`, `service/notification/SmsNotificationService`, `service/notification/MockSmsNotificationService`, `test/.../VerificationCodeServiceTest` | D | duplicate OTP path (4.8) |
| `controller/AdminUserController` | N | `PUT /api/v1/admin/users/{userId}/phone-verification` |
| `service/audit/AdminAuditService`, `controller/AdminAuditLogController`, `dto/admin/AdminAuditLogDto`, `mapper/AdminAuditLogMapper` | N | 4.5, 9.2 |
| `enums/*` (5.13) | N | 17 enums |
| `model/AdvertiserNetwork`, `Offer`, `Click`, `OfferwallIdentity`, `Conversion`, `ConversionEvent` (`@Immutable`), `ConversionStatusHistory` (`@Immutable`), `PostbackEvent`, `PointsAccount` (`@Immutable`, JDBC-written), `PointsTransaction` (`@Immutable`), `PointsLedgerEntry` (`@Immutable`), `RedemptionOption`, `RedemptionRequest`, `IdempotencyKey`, `AdminAuditLog` (`@Immutable`), `PhoneVerification`, `GenericPostbackConfig` (record) | N | |
| `repository/AdvertiserNetworkRepository`, `OfferRepository`, `ClickRepository`, `OfferwallIdentityRepository`, `ConversionRepository`, `ConversionEventRepository`, `ConversionStatusHistoryRepository`, `PostbackEventRepository`, `PointsAccountRepository`, `PointsTransactionRepository`, `PointsLedgerEntryRepository`, `RedemptionOptionRepository`, `RedemptionRequestRepository`, `IdempotencyKeyRepository`, `AdminAuditLogRepository`, `PhoneVerificationRepository` | N | |
| `db/changelog/changeset/018…027`, `db.changelog-master.yml` | N/M | section 5 |
| `service/ledger/SystemAccounts`, `LedgerLeg`, `PostingSpec`, `LockedBalances`, `LegMath`, `LedgerService` (+`impl`, JDBC), `PointsAccountService`, `RewardCalculator`, `ConversionLedgerOps`, `RedemptionLedgerOps`, `PointsQueryService`, `LedgerIntegrityChecker`, `LedgerIntegrityJob` | N | section 6 |
| `dto/points/PointsBalanceDto`, `LedgerEntryDto` (records) | N | |
| `mapper/LedgerEntryMapper` | N | MapStruct, maps account type `USER_X → X`, DEBT sign mapping (6.7) |
| `controller/PointsController` | N | `GET /api/v1/points/balance`, `GET /api/v1/points/ledger` |
| `util/SortWhitelist` | N | 9.1 |
| `exception/ApiException` + all exceptions in 9.3, `GlobalExceptionHandler` | N/M | |
| `security/ratelimit/RateLimited` (annotation `String value()` = policy), `RateLimiterRegistry`, `RateLimitInterceptor` (**not** a `@Component`), `PostbackSourceAllowlist`, `config/WebMvcConfig` | N | 10.3 (built in BE-1 so BE-2 only annotates) |
| `test/.../support/ControllerSliceTest` (meta-annotation), `test/.../support/MutableClock`, `test/.../support/IntegrationTestBase` | N | 12.2, 12.3 |

### BE-2

| Path | N/M | Notes |
|---|---|---|
| `service/network/NetworkSecretResolver`, `NetworkAdminService`, `NetworkStatsQuery` | N | |
| `service/offer/OfferService`, `OfferAdminService`, `ClickService`, `TrackingUrlBuilder` | N | |
| `service/offerwall/OfferwallService`, `OfferwallIdentityService`, `BitLabsOfferwallUrlBuilder` | N | |
| `service/postback/PostbackService`, `PostbackEventLogger`, `PostbackRawLogSampler`, `HmacUtils`, `QueryParams`, `IpAllowlist` | N | |
| `service/postback/adapter/PostbackAdapter`, `PostbackRequest`, `ParsedPostback`, `PostbackOutcome`, `InvalidPostbackException`, `PostbackAdapterRegistry`, `BitLabsPostbackAdapter`, `GenericPostbackAdapter` | N | |
| `service/conversion/ConversionService` (credit / event apply), `ConversionStateResolver`, `ConversionHistoryRecorder`, `ConversionReviewService`, `ConversionHoldReleaseService` + `ConversionHoldReleaseJob`, `ConversionRematchService` + `ConversionRematchJob`, `ConversionQueryService` | N | |
| `service/redemption/RedemptionService`, `RedemptionEligibilityService`, `RedemptionAdminService`, `RedemptionOptionService`, `AdminUserStatsQuery` | N | |
| `service/idempotency/IdempotencyService`, `IdempotencyCleanupJob` | N | |
| `dto/offer/*`, `dto/offerwall/*`, `dto/points/ConversionDto`, `dto/redemption/*`, `dto/admin/*` (records, names exactly as in 9.2) | N | |
| `mapper/OfferMapper`, `NetworkMapper`, `ConversionMapper`, `RedemptionMapper`, `RedemptionOptionMapper`, `PostbackEventMapper` | N | MapStruct |
| `controller/OfferController`, `OfferwallController`, `RedemptionController` (also serves `/api/v1/redemption-options` and `/api/v1/redemptions/eligibility`), `PostbackController`, `AdminNetworkController`, `AdminOfferController`, `AdminRedemptionController`, `AdminRedemptionOptionController`, `AdminConversionController` (conversions, review, postbacks) | N | |
| `controller/PointsController` | M | add `GET /api/v1/points/conversions` |

### 10.3 Rate limiting design

* `@RateLimited("click")` on controller methods. `RateLimitInterceptor implements HandlerInterceptor` reads the annotation from the `HandlerMethod`. It is **not** a Spring bean: `WebMvcConfig` (`WebMvcConfigurer`) takes `ObjectProvider<RateLimiterRegistry>` and registers `new RateLimitInterceptor(registry)` for `/api/**` only when a registry bean exists. `@WebMvcTest` slices include `WebMvcConfigurer` beans but not the `@Component` registry, so slices start without rate limiting; rate-limit controller tests import `RateLimiterRegistry`, `RateLimitProperties` (and mock `PostbackSourceAllowlist`) explicitly.
* Key: `policy + ":" + (KeyType.USER ? CurrentUser.get() (fallback IP) : request.getRemoteAddr())`. IPs are only trustworthy with the proxy configuration of 4.3.
* `RateLimiterRegistry`: Caffeine `Cache<String, Bucket>` (`maximumSize 100_000`, `expireAfterAccess 10 min`); bucket = `Bucket.builder().addLimit(limit -> limit.capacity(c).refillGreedy(c, period)).build()`.
* `bucket.tryConsumeAndReturnRemaining(1)`; when not consumed → increment `ratelimit.rejected{policy}` and throw `RateLimitExceededException(ceil(nanosToWaitForRefill / 1e9))` → 429 JSON + `Retry-After`.
* `skip-allowlisted-sources` (postback): `PostbackSourceAllowlist` holds the union of all networks' `allowed_ips` as `IpAddressMatcher`s, reloaded every 60 s (and after any network save); a request from such an IP bypasses the bucket, so a provider's retry burst after an outage is never throttled. Only unknown sources are limited.
* `app.rate-limit.enabled=false` disables (tests). Per-instance only (documented limitation; OTP send caps are durable, 4.8).
* Annotate: offers list / offerwall providers / points GETs / redemption GETs / options / eligibility → `read`; click → `click`; offerwall URL → `offerwall`; redemption create/cancel → `redemption`; phone confirm → `otp-confirm`; postback → `postback`.

---

## 11. Frontend

### 11.1 Constraints

* React 19, TS strict, `erasableSyntaxOnly` (**no `enum`, no parameter properties**), `verbatimModuleSyntax` (`import type`).
* New code uses **Tailwind classes** (no new inline style objects), `t()` for every user-facing string, components < 200 lines, `useCallback` for handlers passed down, loading + error states everywhere, no `alert()`/`window.confirm()` in new code (use `Modal`), no `console.*`.
* Reuse `components/ui` (`Button`, `Card`, `Modal`, `Input`, `Select`, `Badge`, `Skeleton`, `LoadingSpinner`, `ToastContainer` + `useToast`).
* **`Modal` accessibility (FE infra task, before any new modal):** on open, move focus to the first focusable element inside the dialog (or the dialog itself with `tabIndex={-1}`); trap `Tab`/`Shift+Tab` inside; `Escape` closes; on close, restore focus to the element that was focused before opening; `role="dialog"`, `aria-modal="true"`, and `aria-labelledby` pointing at the title with a per-instance id from `useId()`. Covered by `components/ui/__tests__/Modal.test.tsx`.
* Points are integers: format with `Intl.NumberFormat(locale)`. Locale = map of **`i18n.resolvedLanguage`** (not `i18n.language`, which can be `en-US`): `en → en-US`, `ru → ru-RU`, `ua → uk-UA`, anything else → `en-US`. Dates with `Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' })` in the browser's time zone. `faceValue` with `Intl.NumberFormat(locale, { style: 'currency', currency: faceCurrency })`.
* Money-like inputs in admin forms: percent → fraction as `Math.round(percent * 100) / 10000` (avoids `14.1 / 100 = 0.14100000000000001`); payouts sent as typed numbers (the BE normalizes scale, 9.2).

### 11.2 Feature flag

`src/config/features.ts`:

```ts
export const features = {
    legacyMoney: import.meta.env.VITE_FEATURE_LEGACY_MONEY === 'true',
} as const;
```

Default (unset) = `false` → lotteries, competitions, wallet deposit/withdraw/payment methods, dashboard draws/tickets and all other legacy money displays (11.6) are hidden and their routes redirect. Add `VITE_FEATURE_LEGACY_MONEY=false` to `lottery-fe/.env.example`.

**CSP:** add to `index.html` `<meta http-equiv="Content-Security-Policy" content="frame-src 'self' %VITE_KEYCLOAK_URL% https://web.bitlabs.ai">` (Vite replaces `%VITE_…%` in `index.html`; Keycloak's login-status/silent-SSO iframes need its origin). Only `frame-src` is set in P0 so nothing else breaks.

### 11.3 Types (must match 9.2 exactly)

`src/types/common.ts`

```ts
export interface PageMeta { size: number; number: number; totalElements: number; totalPages: number; }
export interface PagedResponse<T> { content: T[]; page: PageMeta; }
export interface ErrorResponse { timestamp: string; status: number; error: string; message: string; path: string; }
```

`src/types/offers.ts`

```ts
export interface OfferDto { id: string; networkCode: string; title: string; description: string | null;
    imageUrl: string | null; rewardPoints: number; countryCodes: string[]; }
export interface OfferClickResponse { clickId: string; redirectUrl: string; }
export interface OfferwallProviderDto { provider: string; name: string; }
export interface OfferwallUrlResponse { provider: string; url: string; }
```

`src/types/points.ts`

```ts
export type PointsAccountType = 'PENDING' | 'AVAILABLE' | 'REDEEM_RESERVED' | 'DEBT';
export type LedgerTransactionType =
    | 'CONVERSION_PENDING_CREDIT' | 'CONVERSION_RELEASE' | 'CONVERSION_REVERSAL_PENDING'
    | 'CONVERSION_REVERSAL_CLAWBACK' | 'CONVERSION_REINSTATE_CREDIT'
    | 'REDEMPTION_RESERVE' | 'REDEMPTION_FULFILL' | 'REDEMPTION_RELEASE';
export type LedgerReferenceType = 'CONVERSION' | 'REDEMPTION';
export type ConversionStatus = 'PENDING' | 'APPROVED' | 'REVERSED' | 'UNDER_REVIEW' | 'REJECTED';
export interface PointsBalanceDto { pending: number; available: number; reserved: number; debt: number; minRedemptionPoints: number; }
export interface LedgerEntryDto { id: string; transactionId: string; transactionType: LedgerTransactionType;
    accountType: PointsAccountType; amount: number; balanceAfter: number; referenceType: LedgerReferenceType;
    referenceId: string; description: string | null; createdAt: string; }
export interface ConversionDto { id: string; networkCode: string; networkName: string; offerTitle: string | null;
    rewardPoints: number; status: ConversionStatus; underReview: boolean; holdUntil: string; createdAt: string;
    approvedAt: string | null; reversedAt: string | null; }
```

`src/types/redemption.ts`

```ts
export type RedemptionStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';
export type RedemptionBlockReason = 'PHONE_NOT_VERIFIED' | 'ACCOUNT_RESTRICTED' | 'HAS_DEBT' | 'PENDING_EXISTS'
    | 'ACCOUNT_TOO_NEW' | 'INSUFFICIENT_MATURED_POINTS' | 'CAP_REACHED';
export interface RedemptionOptionDto { id: string; code: string; title: string; description: string | null;
    pointsCost: number; faceValue: number; faceCurrency: string; imageUrl: string | null; }
export interface RedemptionEligibilityDto { eligible: boolean; reasons: RedemptionBlockReason[]; eligibleFrom: string | null;
    remainingDailyPoints: number; remainingWeeklyPoints: number; minRedemptionPoints: number; }
export interface CreateRedemptionRequest { optionId: string; }
export interface RedemptionDto { id: string; optionId: string; optionCode: string; optionTitle: string;
    pointsCost: number; faceValue: number; faceCurrency: string; status: RedemptionStatus;
    voucherCode: string | null; fulfillmentReference: string | null; rejectionReason: string | null;
    createdAt: string; decidedAt: string | null; }
```

`src/types/admin.ts`

```ts
export type NetworkAdapterType = 'BITLABS' | 'GENERIC';
export type NetworkPostbackMode = 'ACTIVE' | 'QUARANTINE' | 'DISABLED';
export type GenericSignatureMode = 'TOKEN' | 'HMAC_SHA256';
export interface GenericPostbackConfig { clickIdParam: string; txnIdParam: string; payoutParam: string | null;
    currencyParam: string | null; statusParam: string | null; approvedValues: string[]; pendingValues: string[];
    reversedValues: string[]; signatureMode: GenericSignatureMode; signatureParam: string; redactParams: string[]; }
export interface NetworkStatsDto { conversions90d: number; reversed90d: number; reversalRate90d: number; }
export interface AdminNetworkDto { id: string; code: string; name: string; adapterType: NetworkAdapterType;
    secretRef: string; secretConfigured: boolean; allowedIps: string[]; payoutCurrency: string;
    platformMargin: number; holdDays: number; maxPayoutPerConversion: number; postbackMode: NetworkPostbackMode;
    active: boolean; postbackConfig: GenericPostbackConfig | null; postbackUrl: string; postbackUrlExample: string | null;
    stats: NetworkStatsDto; createdAt: string; modifiedAt: string; }
export interface CreateNetworkRequest { code: string; name: string; adapterType: NetworkAdapterType; secretRef: string;
    allowedIps: string[]; payoutCurrency: string; platformMargin: number; holdDays: number; maxPayoutPerConversion: number;
    postbackMode: NetworkPostbackMode; active: boolean; postbackConfig: GenericPostbackConfig | null; }
export type UpdateNetworkRequest = Omit<CreateNetworkRequest, 'code' | 'adapterType'>;
export interface AdminOfferDto { id: string; networkId: string; networkCode: string; externalId: string; title: string;
    description: string | null; imageUrl: string | null; trackingUrlTemplate: string; payout: number;
    payoutCurrency: string; rewardPoints: number; maxRewardPoints: number; maxConversionsPerClick: number;
    maxConversionsPerUser: number | null; countryCodes: string[]; active: boolean; sortOrder: number;
    createdAt: string; modifiedAt: string; }
export interface CreateOfferRequest { networkId: string; externalId: string; title: string; description: string | null;
    imageUrl: string | null; trackingUrlTemplate: string; payout: number; rewardPoints: number;
    maxConversionsPerClick: number; maxConversionsPerUser: number | null;
    countryCodes: string[]; active: boolean; sortOrder: number; }
export type UpdateOfferRequest = Omit<CreateOfferRequest, 'networkId' | 'externalId'>;
export interface AdminRedemptionOptionDto extends RedemptionOptionDto { active: boolean; sortOrder: number;
    minPointsCost: number; impliedPointsPerUnit: number; createdAt: string; modifiedAt: string; }
export interface UpsertRedemptionOptionRequest { code: string; title: string; description: string | null;
    pointsCost: number; faceValue: number; faceCurrency: string; imageUrl: string | null; active: boolean; sortOrder: number; }
export interface AdminUserStats { accountCreatedAt: string; approvedConversions: number; reversedConversions: number;
    underReviewConversions: number; pendingPoints: number; availablePoints: number; debtPoints: number;
    lifetimeCreditedPoints: number; pointsReleasedLast7Days: number; }
export interface AdminRedemptionDto extends RedemptionDto { userId: string; userEmail: string | null;
    userPhone: string | null; phoneVerified: boolean; adminNote: string | null; decidedBy: string | null;
    userStats: AdminUserStats; }
export interface ApproveRedemptionRequest { voucherCode: string | null; fulfillmentReference: string | null; adminNote: string | null; }
export interface RejectRedemptionRequest { reason: string; }
export interface PhoneVerificationOverrideRequest { verified: boolean; reason: string; }
export interface AdminPhoneVerificationDto { userId: string; phone: string; phoneVerified: boolean; }
export type ConversionReviewAction = 'CREDIT' | 'REJECT' | 'APPLY_REVERSAL' | 'DISMISS';
export interface AdminConversionDto { id: string; networkCode: string; userId: string; offerId: string | null;
    clickId: string | null; externalTxnId: string; offerName: string | null; payoutAmount: number; payoutCurrency: string;
    marginApplied: number; rewardPoints: number; status: ConversionStatus; cycle: number; holdUntil: string;
    reviewRequired: boolean; reviewReason: string | null; releaseAttempts: number; createdAt: string;
    approvedAt: string | null; reversedAt: string | null; reversalReason: string | null;
    clawbackPoints: number; debtPoints: number; }
export interface ReviewConversionRequest { action: ConversionReviewAction; note: string; }
```

(`admin.ts` imports `RedemptionOptionDto`/`RedemptionDto`/`ConversionStatus` with `import type`.)

### 11.4 API layer

`src/api/client.ts` (modify, backwards compatible):

```ts
export class ApiError extends Error {
    readonly status: number;
    readonly code: string | null;
    readonly retryAfterSeconds: number | null;
    constructor(status: number, code: string | null, message: string, retryAfterSeconds: number | null) {
        super(message);
        this.name = 'ApiError';
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
```

* In `authenticatedFetch`, keep the 503 → `maintenanceEvent.trigger()` behaviour; for any other `!response.ok` read the body once, try `JSON.parse` as `ErrorResponse`, and `throw new ApiError(response.status, body?.error ?? null, body?.message ?? response.statusText, parseRetryAfter(response.headers.get('Retry-After')))`.
* Add `export async function apiRequest<T>(endpoint: string, options?: RequestInit): Promise<T>` → `authenticatedFetch` + `response.status === 204 ? undefined as T : response.json()`.
* `src/utils/apiErrorMessage.ts`: `getApiErrorMessage(err: unknown, t: TFunction): string` → `ApiError` with `code` and `i18n.exists('errors.codes.' + code)` → translated; `RATE_LIMITED` → `retryAfterSeconds != null ? t('errors.codes.RATE_LIMITED', { seconds }) : t('errors.codes.RATE_LIMITED_GENERIC')`; else `t('errors.unexpected')`.
* `src/utils/reauth.ts`: `isRecentAuth(maxAgeSeconds = 300): boolean` (from `keycloak.tokenParsed?.auth_time`; missing → false) and `requestReauth(): void` → `keycloak.login({ prompt: 'login', redirectUri: window.location.href })`.
* `src/utils/idempotency.ts`: `export const newIdempotencyKey = (): string => crypto.randomUUID();`
* `src/utils/format.ts`: `formatPoints(n, lang)`, `formatDateTime(iso, lang)`, `formatMoney(value, currency, lang)`.
* `src/utils/safeUrl.ts`: `isHttpsUrl(value: string): boolean` (`new URL(value).protocol === 'https:'`, false on parse error).

Services (all use `apiRequest`):

```ts
// src/api/offerService.ts
listOffers(page = 0, size = 20): Promise<PagedResponse<OfferDto>>                 // GET /api/v1/offers?page&size
clickOffer(offerId: string): Promise<OfferClickResponse>                           // POST /api/v1/offers/{id}/click
// src/api/offerwallService.ts
getProviders(): Promise<OfferwallProviderDto[]>                                    // GET /api/v1/offerwall/providers
getOfferwallUrl(provider: string): Promise<OfferwallUrlResponse>                   // GET /api/v1/offerwall/{provider}
// src/api/pointsService.ts
getBalance(): Promise<PointsBalanceDto>
getLedger(page = 0, size = 20): Promise<PagedResponse<LedgerEntryDto>>             // sort=createdAt,desc
getConversions(page = 0, size = 20): Promise<PagedResponse<ConversionDto>>         // sort=createdAt,desc
// src/api/redemptionService.ts
getOptions(): Promise<RedemptionOptionDto[]>
getEligibility(): Promise<RedemptionEligibilityDto>                                 // GET /api/v1/redemptions/eligibility
createRedemption(req: CreateRedemptionRequest, idempotencyKey: string): Promise<RedemptionDto>   // header X-Idempotency-Key
getMyRedemptions(page = 0, size = 20): Promise<PagedResponse<RedemptionDto>>
cancelRedemption(id: string): Promise<RedemptionDto>
// src/api/adminNetworkService.ts
list(): Promise<AdminNetworkDto[]>; create(req: CreateNetworkRequest): Promise<AdminNetworkDto>; update(id: string, req: UpdateNetworkRequest): Promise<AdminNetworkDto>
// src/api/adminOfferService.ts
list(params: { networkId?: string; page?: number; size?: number }): Promise<PagedResponse<AdminOfferDto>>
create(req: CreateOfferRequest): Promise<AdminOfferDto>; update(id: string, req: UpdateOfferRequest): Promise<AdminOfferDto>
// src/api/adminRedemptionService.ts
list(params: { status?: RedemptionStatus; page?: number; size?: number }): Promise<PagedResponse<AdminRedemptionDto>>
get(id: string): Promise<AdminRedemptionDto>                                       // full voucher code (audited)
approve(id: string, req: ApproveRedemptionRequest): Promise<AdminRedemptionDto>    // PUT
reject(id: string, req: RejectRedemptionRequest): Promise<AdminRedemptionDto>      // PUT
// src/api/adminRedemptionOptionService.ts
list(): Promise<AdminRedemptionOptionDto[]>; create(req: UpsertRedemptionOptionRequest): Promise<AdminRedemptionOptionDto>
update(id: string, req: UpsertRedemptionOptionRequest): Promise<AdminRedemptionOptionDto>
// src/api/adminConversionService.ts
list(params: { status?: ConversionStatus; needsReview?: boolean; page?: number; size?: number }): Promise<PagedResponse<AdminConversionDto>>
review(id: string, req: ReviewConversionRequest): Promise<AdminConversionDto>      // PUT
// src/api/adminUserService.ts
setPhoneVerification(userId: string, req: PhoneVerificationOverrideRequest): Promise<AdminPhoneVerificationDto>   // PUT
```

### 11.5 Routes (`App.tsx`)

All protected routes keep the existing pattern (`keycloak.authenticated ? <ErrorBoundary>...</ErrorBoundary> : <Navigate to="/" />`). Admin pages are `React.lazy` + `Suspense` (fallback `LoadingSpinner`) and wrapped in a new `components/AdminRoute.tsx` (`useAuth().isAdmin` else `<Navigate to="/" replace />`). The FE guard is cosmetic; the BE enforces admin access (4.4).

| Path | Element | Notes |
|---|---|---|
| `/` | `DashboardPage` (modified) | |
| `/offers` | `OffersPage` | new |
| `/offerwall` | `OfferwallPage` | new |
| `/points` | `PointsPage` | new |
| `/redeem` | `RedeemPage` | new |
| `/tasks`, `/profile`, `/status`, `/login` | unchanged (profile/tasks get the legacy-hiding edits in 11.6) | |
| `/wallet` | `legacyMoney ? WalletPage : <Navigate to="/points" replace />` | |
| `/lotteries`, `/competitions`, `/competitions/:id` | `legacyMoney ? (existing) : <Navigate to="/offers" replace />` | |
| `/admin` | `<Navigate to="/admin/redemptions" replace />` | admin |
| `/admin/networks` | `AdminNetworksPage` | admin |
| `/admin/offers` | `AdminOffersPage` | admin |
| `/admin/redemptions` | `AdminRedemptionsPage` | admin |
| `/admin/redemption-options` | `AdminRedemptionOptionsPage` | admin |
| `/admin/conversions` | `AdminConversionsPage` | admin (review queue) |

### 11.6 Pages and components

Navigation (`components/Navbar.tsx`, modify): links (i18n `nav.*`): Home `/`, Offers `/offers`, Offerwall `/offerwall` (only if `getProviders()` returns ≥ 1; fetch once on mount, hide on error), Tasks `/tasks`, Points `/points`, Redeem `/redeem`, Profile `/profile`, Admin `/admin` (only `isAdmin`). Lotteries/Competitions/Wallet links only when `features.legacyMoney`. Convert the touched parts to Tailwind; the logout/login buttons use `t('navbar.logout')` (existing key).

| Page / component | Behaviour |
|---|---|
| `pages/OffersPage.tsx` + `components/offers/OfferCard.tsx`, `OfferList.tsx` | Paged grid (20/page, `components/common/Pagination.tsx`). Card: image (with `alt`), title, description, `t('offers.reward', { points })`, button `t('offers.start')`. **Click flow (popup-safe):** synchronously `const popup = window.open('about:blank', '_blank')` in the click handler, then `await offerService.clickOffer(id)`; on success, **only if `isHttpsUrl(redirectUrl)`**: `popup.opener = null; popup.location.href = redirectUrl`; a non-https URL → `popup?.close()` + toast `t('offers.invalidLink')`; on API error `popup?.close()` + toast `getApiErrorMessage`. If `popup` is null (blocked) open a **`Modal`** (not a toast — `useToast` takes only a string) with `t('offers.popupBlocked')` and an anchor `<a href={redirectUrl} target="_blank" rel="noopener noreferrer">{t('offers.openLink')}</a>` (same https check). Disable the button while pending. Empty state `t('offers.empty')`. |
| `pages/OfferwallPage.tsx` + `components/offerwall/OfferwallFrame.tsx` | Calls `getProviders()`, uses the first provider (P0: `bitlabs`), then `getOfferwallUrl(provider)`. Renders the iframe only if `isHttpsUrl(url)` (else the unavailable state): `<iframe src={url} title={t('offerwall.iframeTitle')} className="w-full h-[80vh] rounded-xl border-0 bg-white" allow="clipboard-write" sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox" referrerPolicy="no-referrer" />` (**no `allow-top-navigation`** — the third-party page cannot navigate the app; BitLabs opens offers in new tabs). Above it show `t('offerwall.pendingInfo')` and `t('points.noCashValue')`. Loading skeleton; `OFFERWALL_UNAVAILABLE` → friendly empty state. Do not cache the URL across users. |
| `pages/PointsPage.tsx` + `components/points/PointsBalanceCard.tsx`, `DebtNotice.tsx`, `ConversionList.tsx`, `LedgerHistory.tsx` | Balance card: three tiles Pending / Available / Reserved (+ hint "available after hold") and `t('points.noCashValue')`. `debt > 0` → `DebtNotice` (warning). Tabs (buttons with `aria-pressed`): Activity (conversions; status `Badge`: PENDING=warning with `t('points.availableOn', { date })` — or `t('points.underReview')` when `underReview` — APPROVED=success, REVERSED=error, UNDER_REVIEW=neutral "In review", REJECTED=error) and History (ledger entries: `t('points.txType.' + transactionType)`, account badge `t('points.account.' + accountType)`, signed amount, `balanceAfter`, description, date). Amount colour: green for positive / red for negative, **inverted for `accountType === 'DEBT'`** (positive = owed increased = red); `balanceAfter` for DEBT is the owed amount (6.7). Both paged. Button "Redeem" → `/redeem`. |
| `pages/RedeemPage.tsx` + `components/redemption/RedemptionOptionCard.tsx`, `RedeemConfirmModal.tsx`, `MyRedemptionsList.tsx`, `RedemptionBlockedNotice.tsx` | Loads balance, options, **`getEligibility()`**, my redemptions. `RedemptionBlockedNotice` lists `t('redemption.reasons.' + reason, { date })` for every reason (with a link to `/profile` for `PHONE_NOT_VERIFIED`; `eligibleFrom` formatted for `ACCOUNT_TOO_NEW`). Option card disabled when `!eligible`, `available < pointsCost`, or `pointsCost > min(remainingDailyPoints, remainingWeeklyPoints)` (reason text `redemption.reasons.insufficient` / `redemption.reasons.capRemaining`). Confirm modal shows cost and remaining balance. **Re-auth:** when the modal opens and `!isRecentAuth()`, show `t('redemption.reauthText')` with a button `t('redemption.reauthButton')` → `requestReauth()` instead of the submit button; an API `REAUTH_REQUIRED` error shows the same block. **Idempotency:** generate `newIdempotencyKey()` when the modal opens (stored in state); reuse it for every retry of that submission; reset after success or when the modal closes. Submit disabled while pending. On success: toast, refresh balance, eligibility + list. Errors via `getApiErrorMessage` inline in the modal (`role="alert"`). My redemptions: status badge, cost, face value, date; `APPROVED` shows voucher code (monospace, copy button with `aria-label`) and/or reference; `REJECTED` shows reason; `PENDING` has "Cancel" (confirmation via `Modal`). |
| `pages/DashboardPage.tsx` (modify) | When `!legacyMoney`: do not call `dashboardService` (endpoints don't exist); stats row = Available points, Pending points, Reputation (from `/users/me`, labelled `t('tasks.reputation')`); replace `UpcomingDraws`/`RecentActivity` with a "Recent points activity" card (`pointsService.getLedger(0, 5)`); `QuickActions` (modify) buttons Offers / Offerwall / Tasks with i18n. Legacy layout unchanged when the flag is on. |
| `pages/ProfilePage.tsx`, `components/profile/ProfileHeader.tsx`, `ProfileStats.tsx`, `ProfileEditModal.tsx` (modify) | When `!legacyMoney`: no `walletService.getWalletDetails()` call, no wallet balance in `ProfileHeader`, no "tickets purchased" / "total winnings" rows in `ProfileStats`. Country select uses ISO codes (`value={code}`, label `t('countries.' + code)`); profile display shows `t('countries.' + code, { defaultValue: code })` (4.9). Saving a changed phone that fails with `REAUTH_REQUIRED` shows `t('profile.reauthRequired')` + a button calling `requestReauth()`. Phone verification errors (`PHONE_ALREADY_IN_USE`, `VERIFICATION_CODE_INVALID`, `RATE_LIMITED`, `FEATURE_DISABLED`) are shown inline via `getApiErrorMessage` (no `alert`). |
| `components/tasks/TaskCard.tsx`, `TaskFormModal.tsx` (modify) | `TaskCard` labels the reward as reputation: `t('tasks.reputationReward', { points: task.rewardPoints })` (not to be confused with redeemable points). `TaskFormModal` hides the `rewardCurrency` field when `!legacyMoney`. |
| `pages/WelcomePage.tsx` | No code change; the `welcome.*` values in en/ru/ua are rewritten without lottery/prize wording (11.7). |
| `components/admin/AdminNav.tsx` | Tab links: Redemptions, Conversions (review), Redemption options, Networks, Offers. |
| `pages/admin/AdminRedemptionsPage.tsx` + `components/admin/RedemptionReviewTable.tsx`, `ApproveRedemptionModal.tsx`, `RejectRedemptionModal.tsx`, `PhoneOverrideModal.tsx` | Status filter (default PENDING, oldest first). Row: date, user email/phone (+verified badge), option, cost, user stats (approved/reversed/under-review conversions, reversal rate = reversed / (approved + reversed), debt highlighted red, `pointsReleasedLast7Days > 0` highlighted "released recently"). Voucher codes in the list are masked; "Show code" calls `get(id)`. When `phoneVerified = false`: action "Verify phone" → `PhoneOverrideModal` (reason required) → `adminUserService.setPhoneVerification`. Approve modal: voucher code, fulfilment reference, note; client validation "at least one of code/reference". Reject modal: reason (required). Errors `USER_HAS_DEBT`, `USER_NOT_ELIGIBLE`, `SELF_ACTION_FORBIDDEN`, `INVALID_REDEMPTION_STATE` shown inline. Refresh list after action. |
| `pages/admin/AdminConversionsPage.tsx` + `components/admin/ConversionReviewTable.tsx`, `ReviewConversionModal.tsx` | Default filter `needsReview=true`, paged. Row: date, network, user id, payout + currency, points, status, `reviewReason`, release attempts. Actions by state: `UNDER_REVIEW` → Credit / Reject; `reviewRequired` → Apply reversal / Dismiss. Modal requires a note. Errors inline (`INVALID_CONVERSION_STATE`, `SELF_ACTION_FORBIDDEN`). |
| `pages/admin/AdminRedemptionOptionsPage.tsx` + `components/admin/RedemptionOptionFormModal.tsx` | Table (incl. implied points per unit) + create/edit modal (code immutable on edit; `pointsCost`, `faceValue`, `faceCurrency`, `active`, `sortOrder`). The form shows the implied rate `pointsCost / faceValue` live; server errors (price floor) inline. |
| `pages/admin/AdminNetworksPage.tsx` + `components/admin/NetworkTable.tsx`, `NetworkFormModal.tsx` | Table: code, name, adapter, margin %, hold days, max payout, postback mode (badge: ACTIVE green / QUARANTINE yellow / DISABLED red), active, 90-day reversal rate, `secretConfigured` badge (red "secret missing" when false), postback URL with copy button and — for GENERIC — `postbackUrlExample` with copy button. Form: create/edit (code/adapter immutable on edit), allowed IPs as one-per-line textarea (client check: IP or CIDR literal), margin as percent input (11.1 conversion), max payout, postback mode select, GENERIC config sub-form (params, value lists comma-separated, signature mode select `HMAC_SHA256` (default) / `TOKEN`, `redactParams`; TOKEN requires at least one allowed IP — client hint, server enforces). |
| `pages/admin/AdminOffersPage.tsx` + `components/admin/OfferTable.tsx`, `OfferFormModal.tsx` | Network filter (GENERIC networks only), paged table, create/edit modal incl. `maxConversionsPerClick` (default 1) and `maxConversionsPerUser` (empty = unlimited); show `maxRewardPoints` returned by the API after save; client checks: `https://`, contains `{click_id}`, rewardPoints ≥ 1; server errors inline. |
| `components/common/Pagination.tsx` | Prev/next + "page x of y", buttons with `aria-label`, works with `PageMeta`. |
| `components/AdminRoute.tsx` | guard (above) |

Hidden when `!legacyMoney`: Lotteries & Competitions nav/routes, Wallet nav/route (→ Points), `BalanceCard` deposit/withdraw (route redirected), `PaymentMethodsList`, dashboard balance/tickets/competitions/draws, `QuickActions` lottery/competition buttons, `ProfileHeader` wallet balance (and the wallet fetch in `ProfilePage`), `ProfileStats` tickets purchased / total winnings, admin `TaskFormModal` `rewardCurrency` field.

### 11.7 i18n

Add the following namespaces to `src/locales/en.json`, `ru.json`, `ua.json` with **identical key sets** (a test enforces parity for these namespaces). `welcome` already exists: replace its values in all three locales (same keys, no lottery/prize wording, so `WelcomePage` needs no code change). Also add the `countries` map to `ru.json` (4.9). English values below are normative for `en`; `ru`/`ua` are translated by the FE engineer.

```json
{
  "nav": { "home": "Home", "offers": "Offers", "offerwall": "Surveys & Tasks", "tasks": "Tasks", "points": "Points",
    "redeem": "Redeem", "profile": "Profile", "admin": "Admin", "lotteries": "Lotteries",
    "competitions": "Competitions", "wallet": "Wallet" },
  "common": { "loading": "Loading...", "retry": "Retry", "cancel": "Cancel", "save": "Save", "close": "Close",
    "confirm": "Confirm", "copy": "Copy", "copied": "Copied", "previous": "Previous", "next": "Next",
    "pageOf": "Page {{page}} of {{total}}", "empty": "Nothing here yet", "points": "{{count}} pts" },
  "errors": {
    "unexpected": "Something went wrong. Please try again.",
    "loadFailed": "Failed to load data.",
    "codes": { "FEATURE_DISABLED": "This feature is currently unavailable.", "OFFER_NOT_FOUND": "This offer no longer exists.",
      "OFFER_NOT_AVAILABLE": "This offer is not available for you.",
      "OFFERWALL_UNAVAILABLE": "Surveys are temporarily unavailable.",
      "INSUFFICIENT_POINTS": "You don't have enough available points.",
      "BELOW_MIN_REDEMPTION": "This reward is below the minimum redemption amount.",
      "REDEMPTION_OPTION_NOT_FOUND": "This reward no longer exists.",
      "REDEMPTION_OPTION_INACTIVE": "This reward is currently unavailable.",
      "REDEMPTION_NOT_FOUND": "Redemption not found.",
      "INVALID_REDEMPTION_STATE": "This redemption can no longer be changed.",
      "REDEMPTION_LIMIT_EXCEEDED": "You already have a redemption in progress.",
      "USER_HAS_DEBT": "The user has outstanding debt; reject this request.",
      "PHONE_NOT_VERIFIED": "Please verify your phone number first.",
      "ACCOUNT_RESTRICTED": "Your account can't redeem rewards right now. Contact support.",
      "IDEMPOTENCY_KEY_REQUIRED": "Request could not be processed. Please try again.",
      "IDEMPOTENCY_KEY_REUSED": "Request conflict. Please reopen the form and try again.",
      "IDEMPOTENCY_IN_PROGRESS": "Your previous request is still being processed.",
      "RATE_LIMITED": "Too many requests. Try again in {{seconds}} s.",
      "VALIDATION_FAILED": "Please check the form fields.", "INVALID_PARAMETER": "Invalid request.",
      "FORBIDDEN": "You don't have access to this action.",
      "NETWORK_ALREADY_EXISTS": "A network with this code already exists.", "NETWORK_NOT_FOUND": "Network not found.",
      "NETWORK_NOT_SUPPORTED": "Offers can only be added to GENERIC networks.",
      "OFFER_ALREADY_EXISTS": "An offer with this external id already exists for the network.",
      "REDEMPTION_OPTION_ALREADY_EXISTS": "A reward with this code already exists.",
      "REAUTH_REQUIRED": "Please sign in again to continue.",
      "REDEMPTION_NOT_ELIGIBLE": "You can't redeem rewards yet.",
      "REDEMPTION_CAP_EXCEEDED": "You've reached the redemption limit for now.",
      "SELF_ACTION_FORBIDDEN": "You can't decide on your own request.",
      "USER_NOT_ELIGIBLE": "The user is not eligible (blocked or phone not verified); reject this request.",
      "INVALID_CONVERSION_STATE": "This conversion can't be changed this way.",
      "CONVERSION_NOT_FOUND": "Conversion not found.",
      "PHONE_ALREADY_IN_USE": "This phone number is already used by another account.",
      "VERIFICATION_CODE_INVALID": "The code is invalid or expired. Request a new one.",
      "CONCURRENT_UPDATE": "This item was changed at the same time. Please try again.",
      "METHOD_NOT_ALLOWED": "Invalid request.", "UNSUPPORTED_MEDIA_TYPE": "Invalid request.",
      "NOT_FOUND": "Not found.", "USER_NOT_FOUND": "User not found.",
      "RATE_LIMITED_GENERIC": "Too many requests. Please try again later." }
  },
  "offers": { "title": "Offers", "subtitle": "Complete partner offers to earn points", "reward": "+{{points}} pts",
    "start": "Start", "opening": "Opening...", "empty": "No offers available right now",
    "popupBlocked": "Your browser blocked the new tab. Open the offer:", "openLink": "Open offer",
    "pendingInfo": "Points appear as pending after the partner confirms your action.",
    "invalidLink": "This offer link is invalid. Please try another offer." },
  "offerwall": { "title": "Surveys & Tasks", "subtitle": "Answer surveys and complete tasks to earn points",
    "iframeTitle": "Offerwall",
    "pendingInfo": "Rewards are credited as pending and become available after the hold period.",
    "unavailable": "Surveys are temporarily unavailable." },
  "points": {
    "title": "Points",
    "subtitle": "Your points balance and activity",
    "pending": "Pending",
    "available": "Available",
    "reserved": "Reserved",
    "pendingHint": "Available after the hold period",
    "debtTitle": "Points owed",
    "debtText": "A reward was reversed after it became available. {{points}} pts will be deducted from future rewards.",
    "tabActivity": "Activity",
    "tabHistory": "History",
    "redeemCta": "Redeem points",
    "availableOn": "Available on {{date}}",
    "status": { "PENDING": "Pending", "APPROVED": "Available", "REVERSED": "Reversed", "UNDER_REVIEW": "In review",
      "REJECTED": "Rejected" },
    "account": { "PENDING": "Pending", "AVAILABLE": "Available", "REDEEM_RESERVED": "Reserved", "DEBT": "Owed" },
    "txType": { "CONVERSION_PENDING_CREDIT": "Reward pending", "CONVERSION_RELEASE": "Reward available",
      "CONVERSION_REVERSAL_PENDING": "Pending reward reversed", "CONVERSION_REVERSAL_CLAWBACK": "Reward reversed",
      "CONVERSION_REINSTATE_CREDIT": "Reward reinstated", "REDEMPTION_RESERVE": "Redemption requested",
      "REDEMPTION_FULFILL": "Redemption completed", "REDEMPTION_RELEASE": "Redemption returned" },
    "recentActivity": "Recent points activity",
    "empty": "No activity yet",
    "underReview": "Under review",
    "noCashValue": "Points have no cash value and can only be exchanged for rewards in this app."
  },
  "redemption": {
    "title": "Redeem",
    "subtitle": "Exchange available points for gift cards",
    "cost": "{{points}} pts",
    "faceValue": "Value: {{value}}",
    "redeem": "Redeem",
    "confirmTitle": "Confirm redemption",
    "confirmText": "Redeem {{title}} for {{points}} pts?",
    "remaining": "Remaining after redemption: {{points}} pts",
    "submitting": "Submitting...",
    "success": "Request submitted. We'll review it shortly.",
    "reasons": { "PHONE_NOT_VERIFIED": "Verify your phone number to redeem",
      "ACCOUNT_RESTRICTED": "Your account can't redeem rewards right now",
      "HAS_DEBT": "Points owed must be settled first", "PENDING_EXISTS": "You already have a request in progress",
      "ACCOUNT_TOO_NEW": "Redemptions open on {{date}}",
      "INSUFFICIENT_MATURED_POINTS": "Most of your points are still recent. Keep earning and try again later.",
      "CAP_REACHED": "You've reached the redemption limit for now", "insufficient": "Not enough available points",
      "capRemaining": "Exceeds your remaining redemption limit" },
    "blockedTitle": "You can't redeem yet",
    "reauthTitle": "Confirm it's you",
    "reauthText": "For your security, please sign in again before redeeming.",
    "reauthButton": "Sign in again",
    "goToProfile": "Go to profile",
    "myTitle": "My redemptions",
    "voucherCode": "Voucher code",
    "reference": "Reference",
    "rejectionReason": "Reason",
    "cancel": "Cancel request",
    "cancelConfirm": "Cancel this request? Points will be returned to your available balance.",
    "status": { "PENDING": "In review", "APPROVED": "Completed", "REJECTED": "Rejected", "CANCELLED": "Cancelled" },
    "noOptions": "No rewards available right now"
  },
  "admin": {
    "title": "Admin",
    "tabs": { "redemptions": "Redemptions", "conversions": "Review queue", "options": "Reward options", "networks": "Networks",
      "offers": "Offers" },
    "redemptions": { "filterStatus": "Status", "user": "User", "option": "Reward", "cost": "Cost", "created": "Created",
      "stats": "Conversions: {{approved}} approved / {{reversed}} reversed", "debt": "Debt: {{points}} pts",
      "approve": "Approve", "reject": "Reject", "voucherCode": "Voucher code", "reference": "Fulfilment reference",
      "note": "Internal note", "reason": "Rejection reason",
      "codeOrReferenceRequired": "Enter a voucher code or a reference", "approved": "Redemption approved",
      "rejected": "Redemption rejected", "verifyPhone": "Verify phone", "verifyPhoneTitle": "Mark phone as verified",
      "verifyPhoneReason": "How was the number verified?", "phoneVerified": "Phone marked as verified",
      "showCode": "Show code", "releasedRecently": "Released in last 7 days: {{points}} pts",
      "reversalRate": "Reversal rate: {{rate}}", "underReview": "In review: {{count}}" },
    "conversions": { "title": "Review queue", "network": "Network", "user": "User", "payout": "Payout", "points": "Points",
      "status": "Status", "reason": "Reason", "attempts": "Release attempts", "credit": "Credit", "reject": "Reject",
      "applyReversal": "Apply reversal", "dismiss": "Dismiss", "note": "Note (required)",
      "reviewed": "Conversion updated", "empty": "Nothing to review" },
    "options": { "create": "New reward", "edit": "Edit reward", "code": "Code", "titleField": "Title",
      "description": "Description", "pointsCost": "Points cost", "faceValue": "Face value", "faceCurrency": "Currency",
      "imageUrl": "Image URL", "active": "Active", "sortOrder": "Sort order", "saved": "Reward saved",
      "impliedRate": "Implied rate: {{rate}} pts per unit", "minPointsCost": "Minimum: {{points}} pts" },
    "networks": {
      "create": "New network",
      "edit": "Edit network",
      "code": "Code",
      "name": "Name",
      "adapterType": "Adapter",
      "secretRef": "Secret reference",
      "secretMissing": "Secret missing",
      "secretOk": "Secret configured",
      "allowedIps": "Allowed IPs / CIDRs (one per line)",
      "payoutCurrency": "Payout currency",
      "margin": "Platform margin (%)",
      "holdDays": "Hold (days)",
      "active": "Active",
      "postbackUrl": "Postback URL",
      "genericConfig": "Postback parameters",
      "clickIdParam": "Click id param",
      "txnIdParam": "Transaction id param",
      "payoutParam": "Payout param",
      "currencyParam": "Currency param",
      "statusParam": "Status param",
      "approvedValues": "Approved values",
      "pendingValues": "Pending values",
      "reversedValues": "Reversed values",
      "signatureMode": "Signature mode",
      "signatureParam": "Signature param",
      "saved": "Network saved",
      "maxPayout": "Max payout per conversion",
      "postbackMode": "Postback mode",
      "modes": { "ACTIVE": "Active", "QUARANTINE": "Quarantine (review all credits)", "DISABLED": "Disabled (reject postbacks)" },
      "postbackUrlExample": "Postback URL template",
      "redactParams": "Redacted params (comma-separated)",
      "reversalRate": "Reversal rate (90 days)",
      "tokenNeedsIps": "TOKEN mode requires at least one allowed IP",
      "ipInvalid": "Enter IP addresses or CIDR ranges only"
    },
    "offers": { "create": "New offer", "edit": "Edit offer", "network": "Network", "externalId": "External id",
      "titleField": "Title", "description": "Description", "imageUrl": "Image URL",
      "trackingUrl": "Tracking URL template (must contain {click_id})", "payout": "Payout",
      "rewardPoints": "Reward points", "maxRewardPoints": "Max allowed: {{points}} pts",
      "countryCodes": "Countries (comma-separated, empty = all)", "active": "Active", "sortOrder": "Sort order",
      "saved": "Offer saved", "maxConversionsPerClick": "Max conversions per click",
      "maxConversionsPerUser": "Max conversions per user (empty = unlimited)" }
  },
  "tasks": { "reputation": "Reputation", "reputationReward": "+{{points}} rep" },
  "profile": { "reauthRequired": "Please sign in again to change your phone number.", "reauthButton": "Sign in again" },
  "welcome": {
    "title": "Welcome to LuckyPlay",
    "subtitle": "Complete surveys, partner offers and tasks to earn points, then exchange them for gift cards.",
    "cta": "Get Started",
    "features": {
      "lottery": { "title": "Surveys & Offers", "description": "Answer surveys and complete partner offers to earn points." },
      "competitions": { "title": "Gift Cards", "description": "Exchange available points for gift cards and vouchers." },
      "reputation": { "title": "Build Reputation",
        "description": "Complete tasks to improve your account reputation and unlock more offers." }
    },
    "whyChooseUs": {
      "title": "Why LuckyPlay?",
      "secure": { "title": "Secure & Verified", "description": "Phone verification and manual review protect every redemption." },
      "reputationSystem": { "title": "Reputation System", "description": "Earn reputation by completing tasks and unlock more offers." },
      "payments": { "title": "Transparent Points",
        "description": "See pending and available points and every movement in your history. Points have no cash value." }
    }
  }
}
```

### 11.8 What FE can build before BE is ready

Everything: types and services follow this contract; tests mock the service modules (pattern of `pages/__tests__/HomePage.test.tsx`).

---

## 12. Test plan

### 12.1 Backend unit tests (JUnit 5 + Mockito, naming `method_shouldX_whenY`)

| Class | Key cases |
|---|---|
| `RewardCalculatorTest` | 1.00 USD, 0.30 → 700; 0.0125 USD → 8 (floor); 0 / negative → 0; EUR uses 1080; unknown currency → exception; payout `0.00005` normalized to scale 4 before computing (stored payout and points agree); no floating point |
| `LedgerServiceImplTest` | builder receives the balances returned by the locking query (not cached entity values); builder exception aborts with nothing written; empty legs → `Optional.empty()`; rejects < 2 legs, sum ≠ 0, legs on another user's or unknown accounts; merges same-account legs, drops zero legs; locks all 4 accounts ordered by id; `InsufficientPointsException` when AVAILABLE would go negative; `balanceAfter` from `RETURNING`; duplicate idempotency key → `DuplicateLedgerTransactionException` |
| `LegMathTest`, `ConversionLedgerOpsTest` | exact legs for L1–L5 incl. debt settlement (`D=300, P=700 → DEBT +300, AVAILABLE +400`) and clawback split (`AVAILABLE=200, P=700 → −200 / DEBT −500`); P=0 posts nothing |
| `RedemptionLedgerOpsTest` | L6–L8 legs, L6 refuses debt/insufficient on locked values, L7 refuses debt, L8 with debt settlement |
| `ConversionStateResolverTest` | orderings `C`, `C,R`, `R,C`, `C,I,R`, `R,I,C`, `C,R,I,R` (7.6.2 examples); amount mismatch → `review_required` and no ledger; mismatch received before `review_dismissed_at` ignored; QUARANTINE: reversal applies, reinstatement → `UNDER_REVIEW` with `cycle + 1`; `UNDER_REVIEW`/`REJECTED` → no change; ADMIN events always match; every transition writes a history row |
| `BitLabsPostbackAdapterTest` | doc vector `dbcd6bb8...`; tampered param → false; missing `&hash=` → false; anything after the 40-hex digest → false; uppercase hex accepted; params parsed only from the signed part; duplicate `uid`/`tx`/`usd`/`type`/`ref`/`state` → `InvalidPostbackException`; unreplaced macro `[%REF%]` → absent; `usd` with exponent / > 9 integer digits → invalid; kind table K1–K10 incl. negative COMPLETE with ref → REVERSAL, negative without ref → NEEDS_REVIEW, `state=PENDING` → IGNORE, blank type + `r` tx + ref + positive → REINSTATEMENT; `providerEventKey` format; `delay` parsing; POST unsupported |
| `GenericPostbackAdapterTest` | HMAC_SHA256 over URL without signature; trailing param after signature → false; TOKEN ok/ko (constant-time path); `redactedQuery` replaces the token and `redactParams` values with `***`; status mapping approved/pending/reversed/unknown; bad click UUID → CREDIT with `clickId = null`; duplicate security params → invalid |
| `PostbackServiceTest` | each outcome in 7.7 (mock adapter/repos); bad code / unknown network → no DB write; DISABLED → 403 + sampled row; rejected IP with invalid signature → sampled row only; rejected IP with valid signature → full row + ERROR + metric; inactive (`active=false`) network still processed; exception mapping: `23505` on `uk_conversion_events_key` / `uk_conversions_network_txn` → DUPLICATE 200; `23505` on `uk_points_transactions_idem` → 500 + `ledger.idempotency_collision`; CHECK violation (`ck_points_accounts_balance_sign`) → 500; lock timeout → 500 |
| `ConversionServiceTest` | duplicate credit → DUPLICATE; click of another network → UNKNOWN_CLICK; click cap reached → `UNDER_REVIEW`; user/offer cap → `UNDER_REVIEW`; payout above network cap → `UNDER_REVIEW`; unknown currency → `UNDER_REVIEW` with 0 points (no 500); QUARANTINE → `UNDER_REVIEW`; GENERIC points capped by `offer.rewardPoints`; `hold_until` uses `max(hold_days, delay)` capped at 180; BitLabs uid resolved via `offerwall_identities`, unknown/unlinked → UNKNOWN_USER; reversal before credit → credit creates `REVERSED` without ledger |
| `ConversionReviewServiceTest` | every action × state of 8.4 (incl. 409 for invalid combos); self-review → 403; CREDIT with prior reversal → `REVERSED` without ledger; audit row written |
| `ConversionHoldReleaseServiceTest` | only due, non-flagged PENDING released; keyset pagination continues past failing items (200+ failing items at the head do not block later ones); failure increments attempts and sets backoff; after `max-release-attempts` → `review_required`; status re-check under lock; overdue gauge |
| `RedemptionServiceTest` | every error code in 8.2 in rule order; re-auth checked before the idempotency claim; eligibility: account age, matured share, daily/weekly caps; happy path posts L6; approve/reject/cancel transitions; approve/reject by the redemption owner → `SelfActionForbiddenException`; approve when user blocked / phone unverified → `UserNotEligibleException`; approve with debt → `UserHasDebtException` from the builder; cancel leaves `decided_by` null; voucher code never logged (log capture) |
| `RedemptionEligibilityServiceTest` | reasons list and `eligibleFrom`, remaining caps |
| `RedemptionOptionServiceTest` | price floor (500 UAH: 11,875 ok, 1,300 rejected), unknown face currency rejected, `impliedPointsPerUnit`, audit row |
| `IdempotencyServiceTest` | new key proceeds; completed replay returns stored body + `Location` + replay flag; different fingerprint → 422; fresh in-progress → 409; stale in-progress (> timeout) reclaimed; failure releases key; expired key reclaimed; key format validated in code |
| `UserVerificationServiceTest` (M), `PhoneNumbersTest`, `PhoneVerificationBindingServiceTest` | E.164 normalization (`0671234567` → `+380671234567`, `00380…`, garbage → empty); code stores `phone_e164`; confirm after phone change → `VERIFICATION_CODE_INVALID`; number bound to another user → 409 at send and at confirm; same user re-verifying is idempotent; send caps per user and per phone → 429 with Retry-After; previous codes superseded, not deleted; log capture: no OTP and no unmasked phone in any log line; admin override sets/releases binding, self → 403, audit row |
| `OfferServiceTest`, `ClickServiceTest` | geo filter; inactive network hidden; non-ISO profile country (`"Ukraine"`) → treated as null (no 500, `profile_country_code` null); geo header mismatch → `OFFER_NOT_AVAILABLE`; `{click_id}` substitution + encoding; ip hash null when pepper blank |
| `BitLabsOfferwallUrlBuilderTest`, `OfferwallIdentityServiceTest` | URL contains external uid (22 base62 chars, not the user UUID), token, theme, optional display_mode; 404 when disabled/no token; identity reused on second call; concurrent creation yields one row |
| `NetworkAdminServiceTest`, `OfferAdminServiceTest` | validation rules in 9.2: margin bounds after scale normalization (`0.14100000000000001` → `0.1410` accepted), hold floor, hostnames in `allowedIps` rejected, CIDR parse, TOKEN without IPs rejected, duplicate `secretRef` rejected, GENERIC config, max reward, caps; audit rows |
| `RateLimiterRegistryTest` | capacity exhausted → exception with Retry-After ≥ 1; separate keys independent; allowlisted postback source bypasses the bucket; metric incremented |
| `ForwardedHeadersGuardTest` | native + default/blank/`^$` proxies → startup failure; native + explicit regex → ok; none → ok |
| `RealmTemplateSecretsTest` | 4.7 item 9 |
| `AdminControllerSecurityConventionTest` | 4.4 |
| `WalletServiceTest` (M), `CompetitionServiceTest` (M) | flags off → `FeatureDisabledException` (incl. `spendForCompetition`, `submitEntry` for paid and free); flags on → old behaviour |
| `GamificationServiceTest` (M) | uses `ForUpdate` methods; currency skipped when flag off; non-COMPLETED → exception |

### 12.2 Controller tests

Shared meta-annotation `test/.../support/ControllerSliceTest` = `@WebMvcTest` + `@Import({SecurityConfig.class, CorsConfig.class})` + `@TestPropertySource(properties = "app.rate-limit.enabled=false")`. Each test still declares its own `@MockBean`s (`UserProvisioningService`, services, `JwtDecoder` if needed) and uses `SecurityMockMvcRequestPostProcessors.jwt()`. Because `RateLimitInterceptor` is not a bean and `WebMvcConfig` skips it without a `RateLimiterRegistry` (10.3), slices start without rate-limit infrastructure. Rate-limit tests add `@Import({RateLimiterRegistry.class, RateLimitProperties.class})` + `@MockBean PostbackSourceAllowlist` and enable the property. `RoleSecurityTest` and `UserControllerTest` move to `@ControllerSliceTest`.

* Every admin controller: 401 without token, 403 with `ROLE_USER`, 200/201 with `ROLE_ADMIN` (proves method security and the URL rule).
* Validation: bad UUID path → 400 `INVALID_PARAMETER`; invalid bodies → 400 `VALIDATION_FAILED`; missing `X-Idempotency-Key` → 400 `IDEMPOTENCY_KEY_REQUIRED`; unknown sort property → 400 `INVALID_PARAMETER`; `size=500` clamped to 100 (`@Import(WebPagingConfig.class)`).
* Framework errors: wrong method → 405 `METHOD_NOT_ALLOWED`; wrong content type → 415 `UNSUPPORTED_MEDIA_TYPE`; unmapped path → 404 `NOT_FOUND`.
* `POST /api/v1/redemptions` with a JWT whose `auth_time` is older than 5 min (or missing) → 403 `REAUTH_REQUIRED`.
* `PostbackController`: no JWT needed; bad `networkCode` (`"A-B"`, 33 chars) → 404 without touching the service; status/body per outcome.
* Rate limiting: N+1st call → 429 with `Retry-After` header and `error = RATE_LIMITED`.
* Wallet/competition legacy endpoints → 403 `FEATURE_DISABLED`.
* `RoleSecurityTest` (fixed) and `UserControllerTest` green.

### 12.3 Integration tests (Testcontainers, Docker available)

`IntegrationTestBase`: `@SpringBootTest @AutoConfigureMockMvc @Import(TestcontainersConfiguration.class)`, properties `app.rate-limit.enabled=false`, `app.networks.secrets.bitlabs=test-secret`, `app.networks.public-base-url=http://localhost`, `app.clicks.ip-hash-pepper=pepper`, and **all crons disabled**: `app.conversions.release-cron=-`, `app.conversions.rematch-cron=-`, `app.idempotency.cleanup-cron=-`, `app.ledger.integrity-check-cron=-` (plus the verification-code cleanup cron). The `Clock` bean is replaced by a `MutableClock` (`@TestConfiguration` + `@Primary`), **reset in `@AfterEach`** (the context is cached across classes). `@AfterEach` also asserts `ledgerIntegrityChecker.run()` is empty. Jobs are exercised by calling the services (`holdReleaseService.releaseDue(clock.instant())`), never the `@SchedulerLock` wrappers.

* Users: authenticated calls via `jwt().jwt(j -> j.subject(<uuid>).claim("auth_time", clock.instant().getEpochSecond()))` (subject must be a UUID — `UserProvisioningService` uses it as the user id); admin calls add `.authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))` with a **different** subject than the redemption/conversion owner.
* ITs that exercise postbacks or redemptions must **not** be annotated `@Transactional` (the flows use `REQUIRES_NEW` and real commits; use fresh random users per test instead of cleanup).
* Postback source IP: migration 027 seeds the BitLabs allowlist, so **every** BitLabs happy-path request uses `.with(r -> { r.setRemoteAddr("18.199.243.90"); return r; })`; the negative IP test sends from MockMvc's default `127.0.0.1`.
* The BitLabs uid in callbacks is the user's `offerwall_identities.external_uid` (create it via `GET /api/v1/offerwall/bitlabs` or the service).
* Optionally pin `postgres:16-alpine` in `TestcontainersConfiguration` and drop the unused RabbitMQ container (only if no test needs RabbitMQ). Recommended: run new ITs with `spring.jpa.hibernate.ddl-auto=validate` to catch entity/DDL mismatches (drop it if legacy tables fail validation, and note it).

| IT class | Scenario |
|---|---|
| `LedgerSchemaIT` | migrations 018–027 apply on empty DB; `UPDATE`/`DELETE` on entries/transactions/`conversion_events`/`conversion_status_history`/`admin_audit_log` raise; unbalanced insert via `JdbcTemplate` fails at commit (deferred trigger); user-account CHECKs reject negative; `ck_redemption_requests_not_self` rejects self-decision |
| `LedgerConcurrencyIT` | user with debt 300: concurrent L2 (hold release) and L8 (redemption reject) → final DEBT = 0, AVAILABLE correct, integrity clean (proves lock-then-compute) |
| `BitLabsPostbackIT` | signed GET (compute hash in test exactly as BitLabs: HMAC-SHA1 over `http://localhost/api/public/postback/bitlabs?...`) → 200 `OK`, conversion `PENDING`, balance.pending = expected; same callback again → 200, no second conversion/ledger txn; 20 parallel identical callbacks → exactly one conversion and one `CONVERSION_PENDING_CREDIT`; bad hash → 403 + event `REJECTED_SIGNATURE`; from 127.0.0.1 → 403 `REJECTED_IP` (sampled row); unknown uid → 200 `UNKNOWN_USER`; RECONCILIATION before release → pending 0, `REVERSED`; advance clock 31 days + `releaseDue` → `APPROVED`, available credited; RECONCILIATION after release with partial spend → available 0 + debt; positive RECONCILIATION → reinstated `PENDING` cycle 1; negative COMPLETE with ref → reversal; negative without ref → 200 `NEEDS_REVIEW`, nothing changed; reconciliation with a different amount → `review_required`, not released by the job; `state=PENDING` → IGNORED; network set to DISABLED → 403; QUARANTINE → `UNDER_REVIEW`, no ledger |
| `ConversionEventOrderingIT` | CREDIT and REVERSAL for the same tx sent concurrently (repeat 20×) → always `REVERSED` with integrity clean; REINSTATEMENT before its REVERSAL → final credited; REVERSAL + REINSTATEMENT before CREDIT → `PENDING` |
| `GenericPostbackIT` | create GENERIC network (HMAC_SHA256) + offer via admin API, click via user API, postback with `click_id` → conversion linked to click/offer, points = min(offer, computed); second postback for the same click with a new txn → `UNDER_REVIEW` (cap 1); click of another network → `UNKNOWN_CLICK`; `pending` status → IGNORED; `rejected` after approve → reversal; TOKEN network: stored `raw_query` contains `token=***` |
| `ConversionReviewIT` | `UNDER_REVIEW` → CREDIT → `PENDING` + L1; flagged conversion → APPLY_REVERSAL → `REVERSED`; DISMISS → released on next run; self-review → 403 |
| `HoldReleaseJobIT` | due vs not-due; run twice (service call) → idempotent; concurrent release + reversal on same conversion → consistent final state (REVERSED from PENDING, or APPROVED then CLAWBACK) |
| `RedemptionFlowIT` | phone not verified → 403; admin phone override → verified; account younger than 45 days → 403 `REDEMPTION_NOT_ELIGIBLE` (advance clock); create with key K → 201; same K → 201 + `X-Idempotent-Replayed: true` + same `Location`, one redemption; same K different option → 422; second key while PENDING → 409 `REDEMPTION_LIMIT_EXCEEDED`; 10 parallel creates with distinct keys → exactly one PENDING and one reserve txn; daily cap → 403 `REDEMPTION_CAP_EXCEEDED`; approve by owner-admin → 403; approve → reserved 0, payout sink +R; reject → available restored; cancel by owner; other user's cancel → 404; stale `auth_time` → 403 `REAUTH_REQUIRED` |
| `PhoneVerificationIT` | send (with a stub `SmsService` `@Primary` in the test) → code row with `phone_e164`; change phone, confirm old code → 400; second user verifying the same number → 409; 4th send within an hour → 429 |
| `ForwardedHeaderSpoofIT` | `webEnvironment = RANDOM_PORT`, real HTTP: postback signed correctly but sent from 127.0.0.1 with `X-Forwarded-For: 18.199.243.90` → 403 `REJECTED_IP` with default config; same with `server.forward-headers-strategy=native` + `internal-proxies=10\.9\.9\.9` → still 403 |
| `GamificationClaimConcurrencyIT` | two threads claim same COMPLETED task → one success, one `TASK_NOT_CLAIMABLE`, reputation +rewardPoints once; two users claim the same task concurrently → both succeed |
| `LegacyFreezeIT` | context has no `BankSimulationService` bean; deposit/withdraw/join → 403 `FEATURE_DISABLED` |

### 12.4 Frontend tests (Vitest + Testing Library; add `import '../i18n'` to `src/test/setup.ts` and `i18n.changeLanguage('en')`)

Setup notes: `client.ts` imports the real `../keycloak` instance, so client tests use `vi.mock('../../keycloak', () => ({ default: { authenticated: true, token: 't', tokenParsed: { auth_time: Math.floor(Date.now() / 1000) }, updateToken: vi.fn().mockResolvedValue(true), login: vi.fn() } }))`. jsdom has no `window.open`: `vi.spyOn(window, 'open').mockReturnValue(fakePopup)` (and `null` for the blocked case). `features.legacyMoney` is read at import time: "legacy on" cases use `vi.stubEnv('VITE_FEATURE_LEGACY_MONEY', 'true')`, `vi.resetModules()` and a dynamic `import()` of the component.

| Test | Cases |
|---|---|
| `api/__tests__/client.test.ts` | non-OK with ErrorResponse → `ApiError` (status, code, message); non-JSON body → code null; 429 parses `Retry-After`; 503 still triggers maintenance |
| `utils/__tests__/apiErrorMessage.test.ts` | known code → translation; RATE_LIMITED interpolates seconds; RATE_LIMITED without Retry-After → generic text; unknown → `errors.unexpected` |
| `components/ui/__tests__/Modal.test.tsx` | focus moves into the dialog; Tab/Shift+Tab wrap; Escape closes; focus returns to the opener; `aria-labelledby` ids unique for two modals |
| `pages/__tests__/OffersPage.test.tsx` | renders offers; click calls `clickOffer` and sets popup location; non-https `redirectUrl` → popup closed + error; API error closes popup and shows message; blocked popup → Modal with link; empty state |
| `pages/__tests__/OfferwallPage.test.tsx` | iframe gets URL, title, `sandbox` without `allow-top-navigation`, `referrerpolicy="no-referrer"`; non-https URL → unavailable; `OFFERWALL_UNAVAILABLE` → unavailable message |
| `components/points/__tests__/PointsBalanceCard.test.tsx` | shows three balances formatted; debt notice only when debt > 0 |
| `components/points/__tests__/LedgerHistory.test.tsx` | DEBT row with positive amount rendered red, AVAILABLE positive green; `balanceAfter` shown as owed |
| `components/redemption/__tests__/RedeemConfirmModal.test.tsx` | sends `X-Idempotency-Key`; network error then retry reuses the same key; success resets key; inline error for `INSUFFICIENT_POINTS`; stale `auth_time` → re-auth block instead of submit; `REAUTH_REQUIRED` from API → re-auth block |
| `pages/__tests__/RedeemPage.test.tsx` | eligibility reasons rendered (phone → profile link, account too new → date); options disabled when insufficient / cap remaining too low / not eligible |
| `components/profile/__tests__/ProfileEditModal.test.tsx` | country select submits the ISO code; label is the translated name |
| `pages/admin/__tests__/AdminRedemptionsPage.test.tsx` | approve requires code or reference; approve/reject call API and refresh; masked code + "Show code"; phone override requires reason |
| `pages/admin/__tests__/AdminConversionsPage.test.tsx` | actions shown per state; note required; review calls API and refreshes |
| `components/admin/__tests__/NetworkFormModal.test.tsx` | 14.1 % is sent as `0.141`; TOKEN without IPs shows hint |
| `components/__tests__/Navbar.test.tsx` | legacy links hidden by default; admin link only for admin; offerwall link hidden when no providers |
| `components/__tests__/AdminRoute.test.tsx` | non-admin redirected |
| `locales/__tests__/locales.test.ts` | en/ru/ua have identical key sets for `nav, common, errors, offers, offerwall, points, redemption, admin, tasks, profile, welcome` |

`npm run lint`, `npm run build` (tsc strict) and `npm run test:run` must pass.

---

## 13. Implementation order

### BE-1 — freeze, secrets, hardening, schema, ledger core (blocks BE-2; FE can start in parallel)

1. Dependencies (4.4); `application.yml`, `.env.example`, compose, `.gitignore` (4.3); logging fix; `ForwardedHeadersGuard`; Swagger flag.
2. Keycloak realm template sanitization + `lottery-users-0.json.example` + `RealmTemplateSecretsTest` (4.7); JWT audience property.
3. `@EnableMethodSecurity`, admin URL rule, convention test, CORS changes, `GlobalExceptionHandler` additions + `ApiException` + all exception classes (9.3); `ReauthGuard`; `@ControllerSliceTest`; fix `RoleSecurityTest`, move `UserControllerTest`.
4. Legacy flags + guards + conditional `BankSimulationService` (4.1–4.2).
5. `claimReward` fix + `@DynamicUpdate` (4.6).
6. Liquibase 018–027 + master; all enums, entities, repositories (section 5).
7. `ClockConfig`, `SchedulingConfig`, `WebPagingConfig`, `LockTimeouts`, `PgErrors`, `AdminAuditService` (+ audit-log read endpoint), rate-limit infrastructure (10.3).
8. Phone verification hardening + admin override; delete the duplicate OTP path (4.8); country validation + migration 026 (4.9).
9. Ledger core: `SystemAccounts`, `PointsAccountService`, `LedgerService` (JDBC, lock-then-compute), `LegMath`, `RewardCalculator`, `ConversionLedgerOps`, `RedemptionLedgerOps`, `PointsQueryService`, `LedgerIntegrityChecker`/job; `PointsController` (`/balance`, `/ledger`).
10. Tests for 1–9 (12.1 subset, 12.2 security/legacy/framework errors, `LedgerSchemaIT`, `LedgerConcurrencyIT`, `PhoneVerificationIT`, `ForwardedHeaderSpoofIT`, `GamificationClaimConcurrencyIT`, `LegacyFreezeIT`).
    **Exit criteria:** app boots with only `SPRING_DATASOURCE_PASSWORD` set; with `docker-compose up` a fresh Keycloak import works (keys and client secret generated, local admin from the users file); every previously passing test still passes (except the deleted `VerificationCodeServiceTest`); failure count ≤ 7 (the 3 `RoleSecurityTest` fixed).

### BE-2 — offers, offerwall, postback, conversions, review, hold job, redemption

1. Network admin (validation, stats, audit) + `NetworkSecretResolver` + `PostbackSourceAllowlist` reload hook.
2. Offers (user list, admin CRUD), clicks (geo header).
3. Offerwall providers + `OfferwallIdentityService` + BitLabs URL.
4. Postback: `HmacUtils`, `QueryParams`, adapters, registry, `PostbackEventLogger` + sampler, `ConversionService`, `ConversionStateResolver`, `ConversionHistoryRecorder`, `PostbackService`, `PostbackController`.
5. Hold-release service/job, re-match service/job; `GET /points/conversions`; admin conversions (list, review), postbacks.
6. Idempotency service + cleanup job; redemption options (user + admin, price floor); eligibility; redemption create/list/cancel; admin approve/reject.
7. Apply `@RateLimited` annotations.
8. Tests (rest of 12.1–12.3). Swagger UI (with `SWAGGER_ENABLED=true`) shows all new endpoints.
   **Exit criteria:** `BitLabsPostbackIT`, `ConversionEventOrderingIT`, `GenericPostbackIT`, `ConversionReviewIT`, `HoldReleaseJobIT`, `RedemptionFlowIT` green; integrity checker clean after every IT.

### FE — all frontend (parallel from day 1)

1. Infra: accessible `Modal` (+ test), `features.ts`, CSP meta, `.env.example`, types (11.3), `ApiError`/`apiRequest`, utils (incl. `reauth`, `safeUrl`), services (11.4), `AdminRoute`, `Pagination`, routes (11.5), Navbar, i18n keys (11.7) + `ru` countries + test setup.
2. User pages: Offers, Offerwall, Points, Redeem; Dashboard/QuickActions changes; Profile (country codes, re-auth, legacy hiding); Tasks labels; legacy hiding.
3. Admin pages: Redemptions (incl. phone override), Conversions review queue, Redemption options, Networks, Offers.
4. Tests (12.4); lint/build.
5. Joint smoke test against BE-2 (local docker-compose + BitLabs dashboard callback tester pointed at a tunnel URL; `APP_PUBLIC_API_BASE_URL` must equal the tunnel URL). Verify the access token carries `aud: lottery-backend` and `auth_time`.

### Go-live checklist (ops) — items marked **[BLOCKING]** must be done before any real user or BitLabs traffic

1. **[BLOCKING]** Keycloak (4.7): new rsa/hmac/aes key providers, old ones deleted, `kid` changed; `lottery-backend` secret regenerated; `admin` user removed/reset and `ADMIN` members reviewed; brute-force protection on; direct access grants off on `lottery-frontend`; audience mapper; `auth_time` in access tokens; all sessions signed out.
2. **[BLOCKING]** Client IP (4.3): either no proxy (strategy `none`) or `SERVER_FORWARD_HEADERS_STRATEGY=native` + `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` = exact proxy addresses, edge overwrites `X-Forwarded-For`; run `ForwardedHeaderSpoofIT`'s request manually against the deployed URL (spoofed XFF from outside → `REJECTED_IP`).
3. **[BLOCKING]** Secrets: `SPRING_DATASOURCE_PASSWORD`, `KEYCLOAK_CREDENTIALS_SECRET`, `BITLABS_APP_TOKEN`, `BITLABS_APP_SECRET`, `APP_CLICKS_IP_HASH_PEPPER`, `APP_PUBLIC_API_BASE_URL`; `SWAGGER_ENABLED` unset/false; profile **not** `local`.
4. **[BLOCKING]** DB roles: migration owner role (used via `SPRING_LIQUIBASE_USER`/`SPRING_LIQUIBASE_PASSWORD`) owns the schema; runtime role gets `SELECT, INSERT` only on `points_transactions`, `points_ledger_entries`, `conversion_events`, `conversion_status_history`, `admin_audit_log` (`REVOKE UPDATE, DELETE, TRUNCATE ... FROM lottery_app`), normal DML elsewhere, and is not the owner of any table (so it cannot `DISABLE TRIGGER`, `TRUNCATE` or `DROP`).
5. **[BLOCKING]** Legal/privacy (Q8): BitLabs DPA accepted; privacy policy names BitLabs as processor; UA T&C for points (no cash value, reversals, debt, eligibility rules).
6. Configure the BitLabs dashboard (7.3 checklist + callback URL); `BITLABS_ENABLED=true`; run the BitLabs callback tester; `GET /api/v1/admin/postbacks` shows `APPLIED`.
7. Create redemption options (price floor enforced); verify `/actuator/health`; alerts on `points.release.overdue`, `postback.needs_review`, `postback.unmatched_events`, `postback.valid_signature_bad_ip`, `postback.integrity_error`, `ledger.idempotency_collision`, `ledger.integrity.violations`, `points.debt.created`.
8. Adding a GENERIC network later: set `APP_NETWORKS_SECRETS_<SECRETREF>` and restart before switching its `postback_mode` to `ACTIVE`.

---

## 14. Unit economics reference (for choosing the margin; no revenue forecast)

Per conversion: platform revenue = `payout`; user liability (face value) = `reward_points / 1000` USD = `payout × (1 − margin)` (rounded down); gross margin = `payout × margin` minus gift-card acquisition cost/fees, minus reversed conversions after redemption (bad debt). Track weekly (SQL, P0 has no dashboard):

```sql
-- reversal rate per network (last 90 days)
SELECT n.code, count(*) AS conversions, count(*) FILTER (WHERE c.status = 'REVERSED') AS reversed,
       round(count(*) FILTER (WHERE c.status = 'REVERSED')::numeric / NULLIF(count(*), 0), 4) AS reversal_rate
FROM lottery.conversions c JOIN lottery.advertiser_networks n ON n.id = c.network_id
WHERE c.created_at >= now() - interval '90 days' GROUP BY n.code;
-- outstanding liability in USD-equivalent points (pending + available + reserved) / 1000
SELECT SUM(balance) FILTER (WHERE type IN ('USER_PENDING','USER_AVAILABLE','USER_REDEEM_RESERVED')) / 1000.0 AS liability_usd
FROM lottery.points_accounts;
-- bad debt: points owed by users after post-release reversals (unrecovered clawbacks)
SELECT -SUM(balance) AS debt_points, count(*) FILTER (WHERE balance < 0) AS users_in_debt
FROM lottery.points_accounts WHERE type = 'USER_DEBT';
-- revenue: approved vs reversed payout per currency (last 30 days)
SELECT payout_currency, SUM(payout_amount) FILTER (WHERE status IN ('PENDING','APPROVED')) AS kept,
       SUM(payout_amount) FILTER (WHERE status = 'REVERSED') AS reversed
FROM lottery.conversions WHERE created_at >= now() - interval '30 days' GROUP BY payout_currency;
```

Also weekly: postbacks `APPLIED`, redemptions approved (face value), conversions in review, users blocked by eligibility rules.

---

## 15. Open questions (defaults chosen so work is not blocked)

| # | Question | Default in this spec |
|---|---|---|
| Q1 | Real SMS provider for phone verification (UA: which provider, cost per SMS, sender id)? | SMS disabled outside `local` (fail closed); admins verify numbers via the audited override (4.8). Integrate a provider in P1; the OTP flow is already bound to the number and capped. **Done 2026-12-22: TurboSMS, see IMPLEMENTATION_NOTES.md, "Stage 3".** |
| Q2 | BitLabs: exact macro spelling (`[%USER:UID%]` vs `[%UID%]`, `[%OFFER:TASK:STATE%]`, `[%OFFER:DELAY:RECOMMENDED%]` and its unit), iframe `hash` scheme, whether a re-inverting reconciliation's `ref` points to the original tx, and whether every COMPLETE/START_BONUS/SCREENOUT has its own `tx`. | TODOs in 7.3/7.4; iframe hash off; `delay` read as days; duplicates by `tx` logged. |
| Q3 | Hold period: 30 days for BitLabs (their docs: ~95% of reconciliations within 30 days, but "can technically occur anytime"). | 30 days (+ BitLabs recommended delay), per network, floor 7; residual risk handled by debt, eligibility (account age 45 d, ≥ 50% matured credits), caps (50k/day, 100k/week) and monitoring. Tune with data. |
| Q4 | Encrypt voucher codes at rest? | Plain text, never logged, masked in admin lists, full view audited. Encryption (app-level AES-GCM with a KMS key) in P1. |
| Q5 | `DECIMAL(19,4)` for network payouts vs AGENTS.md `DECIMAL(19,2)`. | 19,4 (documented deviation). |
| Q6 | FX for non-USD payouts and UAH-denominated gift cards. | Manual maps `points-per-unit` and `face-value-points-per-unit` (UAH 25 pts/UAH), reviewed monthly; option prices must stay above the floor. |
| Q7 | BitLabs survey/offer supply and payouts for Ukrainian traffic are unknown; consider a second provider early if fill is low. | One provider in P0. |
| Q8 | Legal: T&C for points (no cash value, expiry?), consumer-protection and tax treatment of gift-card rewards in Ukraine; BitLabs DPA; whether the brand name "LuckyPlay" reads as gambling. | No expiry implemented; points have no cash value (UI copy); DPA + privacy wording are go-live blockers. |
| Q9 | Should unattainable legacy tasks (deposit/ticket/competition actions) be deactivated? | Not touched in P0. |
| Q10 | Attribution window for direct offers (currently log-only at 30 days). | Credit anyway, WARN. |
| Q11 | Email notification on every redemption (account-takeover signal)? | P1 — no email infrastructure; mitigated by re-auth, brute-force protection, no password grant, manual review. |
| Q12 | Second approver (four-eyes) above a face-value threshold? | P1; P0 forbids self-approval and audits every decision. |
| Q13 | Starting `max_payout_per_conversion` for BitLabs (seed 20 USD) and the eligibility/cap defaults. | Seeds as given; review after the first month of data. |
| Q14 | GeoIP: is there an edge (e.g. Cloudflare) that can set a trusted country header? | `app.clicks.geo-country-header` empty → profile country only (hint). |

---

## 16. Decisions and resolved review issues (rev 2)

### 16.1 Key decisions

| # | Decision | Why |
|---|---|---|
| D1 | `conversion_events` (append-only, unique per provider event) is the dedup and ordering source of truth; the conversion state is derived from the net of matching events under a per-reference advisory lock. | Independent of raw-log retention; handles out-of-order, concurrent and repeated reconciliations. |
| D2 | `LedgerService.post(spec, legBuilder)` locks all four user accounts via JDBC first and passes fresh balances to the builder; `PointsAccount` is read-only in JPA. | Debt settlement/clawback/approval checks can no longer use stale or unlocked reads. |
| D3 | No unsigned postback mode; TOKEN needs an IP allowlist; HMAC_SHA256 preferred. | The allowlist is defence in depth only. |
| D4 | X-Forwarded-For is not trusted by default; native mode requires an explicit proxy regex (startup guard). | Default Tomcat trust of private ranges allowed IP spoofing. |
| D5 | SMS is disabled outside the `local` profile; admins verify phones through an audited override until a provider exists. | Fails closed, keeps the redemption flow usable in Ukraine. |
| D6 | Anything risky becomes `UNDER_REVIEW` (no points) or `review_required` (frozen) instead of an automatic credit/reversal; one admin review endpoint resolves both. | Quarantine, payout cap, click/user caps, unknown currency, partial reconciliations, repeatedly failing releases. |
| D7 | `@DynamicUpdate` (not `@Version`) on legacy `UserProfile`/`UserTaskProgress`. | `syncUserData` runs on parallel first-login requests; optimistic locking would break them. |
| D8 | BitLabs callback template drops `offer_name`; parsing uses only the signed query; duplicates of security params are rejected. | Advertiser-controlled free text could inject parameters. |
| D9 | Deferred to P1 (Q-list): email notifications, second approver, real SMS, voucher encryption, GENERIC reinstatement, retention jobs, GeoIP database. | Not needed to earn the first dollar safely; each has a P0 mitigation. |

### 16.2 Review issues → resolution

Security / integrity review:

| Issue (severity) | Resolution | Where |
|---|---|---|
| Keycloak export holds signing keys, client secret, admin123 user (high) | Template sanitized (no key providers, secret, human users) + guard test; rotation of keys/secret/admin as blocking go-live item; JWT audience check | 2.1, 4.4, 4.7, 13 |
| Phone gate bypassable: OTP not bound, numbers not unique, no rate limit, OTP in logs (high) | OTP stores E.164 phone and is checked on confirm; one active account per number; durable send caps + confirm bucket; masked logs, no codes; mock only in `local`; duplicate controller deleted; old flags reset | 4.8, 5.9, 9.2 |
| X-Forwarded-For spoofing (high) | Strategy `none` by default, explicit proxies + guard, edge must overwrite XFF, spoof IT; NONE mode dropped; literal IP/CIDR only; ERROR on valid signature from unknown IP | 4.3, 7.5, 7.6, 9.2, 12.3 |
| GENERIC repeated minting / cross-network click / token in raw log / shared secret (high) | Click must belong to the network; per-click (default 1) and per-user caps under click lock → review; token + `redactParams` redacted; TOKEN requires IPs; `UNIQUE(secret_ref)` | 5.4, 7.5, 7.6.1 |
| Debt/clawback legs computed from unlocked reads (medium) | Lock-then-compute contract, JDBC `UPDATE … RETURNING`, concurrency IT | 6.4–6.6, 12.3 |
| Hold-release job can stall on failing items (medium) | Keyset pagination, attempts + backoff, review after N failures, overdue gauge + alert | 5.5, 7.8 |
| BitLabs negative amounts ignored / stateful states / partial reconciliations (medium) | Kind table K1–K10 (never ignore negative), `state` param, amount check → review | 7.3, 7.6.2 |
| Reversal/reinstatement dedup tied to raw log; ordering; credit/reversal race (medium) | `conversion_events`, advisory lock, net-sum resolver, nightly re-match, status history | 5.5, 7.6.1–7.6.3 |
| Integrity errors acknowledged as DUPLICATE (medium) | DUPLICATE only for 23505 on two named constraints; everything else 500 + metric | 7.6 step 12 |
| No kill switch (medium) | `postback_mode` ACTIVE/QUARANTINE/DISABLED, audited | 5.4, 7.6, 9.2 |
| Raw log storage DoS (medium) | Code regex before DB; no rows for unknown networks; full rows only when authenticated; sampled 1 KB rows; body never stored; retention plan | 7.1, 7.6 step 7, 5.12 |
| Uncapped payout / overflow / unknown currency / >4 decimals (medium) | `max_payout_per_conversion` → review; strict numeric regex; currency → review; `setScale(4)` first | 5.4, 6.6, 7.3, 7.6.1 |
| Option price not checked against face value; no UAH (medium) | `face-value-points-per-unit` incl. UAH, price floor with tolerance, implied rate in DTO, audit history | 4.3, 9.2 |
| Bust-out after a 30-day hold (medium) | Recommended-delay macro, account-age + matured-share rules, daily/weekly caps, reversal stats, KPI SQL | 3, 8.2, 9.2, 14 |
| User UUID shared with BitLabs (medium) | Random per-network `external_uid`; DPA/privacy blocker; iframe hash when confirmed | 5.4, 7.4, 13 |
| Account takeover → voucher theft (medium) | Brute-force protection, no password grant, re-auth (`auth_time` ≤ 5 min) for redemption and phone change; email → Q11 | 4.4, 4.7, 8.2 |
| Self-approval, unlocked debt check, no re-check (medium) | 403 `SELF_ACTION_FORBIDDEN` + DB CHECK; all accounts locked; ACTIVE/phone re-checked; four-eyes → Q12 | 6.5, 8.3 |
| Integrity checker gaps (medium) | I7 SQL (pending sum, per-cycle txns, amounts), no-entry txns, system signs, debt ⇒ available 0, redemptions; run after every IT | 6.2, 12.3 |
| Unsigned body params / trailing params / macro injection (medium) | Parse only the signed query, body never read, exact digest, duplicate security params rejected, no free-text macros | 7.1–7.3, 7.5 |
| Admin endpoints rely on annotations only (medium) | URL rule + reflection convention test | 4.4 |
| No history of money-relevant config; app role can disable triggers (low) | `admin_audit_log`; separate migration/runtime roles with REVOKE | 5.8, 13 |
| Postback 429s for provider retry bursts (low) | Allowlisted sources bypass the bucket; `ratelimit.rejected` metric | 10.3 |
| Unbounded lock waits (low) | `SET LOCAL lock_timeout = 5s`; mapped to 500 / 409 | 4.5, 6.5 |
| Stuck IN_PROGRESS idempotency key; Location not replayed (low) | Reclaim after 2 min; `response_location` | 5.7, 8.1 |
| Offerwall iframe can top-navigate; redirect scheme unchecked (low) | `sandbox` without top-navigation, `no-referrer`, CSP `frame-src`, https checks | 11.2, 11.6 |
| Plaintext vouchers in admin list (low) | Masked in list, full view audited; encryption → Q4 | 9.2 |
| `join fetch` lock on tasks row; lost updates (low) | Lock query without fetch join; `@DynamicUpdate` (D7) | 4.6 |
| Geo bypass via editable profile country (low) | Optional trusted edge country header enforced at click; profile is a hint | 9.2, Q14 |
| Swagger public (low) | Disabled unless `SWAGGER_ENABLED=true` | 4.3 |

Contract / feasibility review:

| Issue (severity) | Resolution | Where |
|---|---|---|
| Country stored as localized name (high) | ISO alpha-2 contract, `@Pattern`, data migration, defensive use, FE select by code | 4.9, 5.10, 9.2 |
| `@WebMvcTest` slices pick up interceptor/config (high) | Interceptor not a bean, registered only with a registry; `@ControllerSliceTest` | 10.3, 12.2 |
| Phone gate unreachable with mock SMS (high) | Admin override endpoint + UI action; `require-phone-verification` flag; real SMS → Q1 | 4.8, 9.2, 11.6 |
| ShedLock skips repeated direct calls; crons/clock leak across ITs (medium) | Thin job wrappers + services; crons `-` in ITs; clock reset | 4.5, 7.8, 12.3 |
| TOKEN secret in raw log / admin API (medium) | Redaction before persist/log | 7.2, 7.5 |
| Click of another network credited (medium) | `UNKNOWN_CLICK` | 7.6.1 |
| Sort on native/JPQL queries → 500 (medium) | Fixed native order + countQuery + `CAST`; per-endpoint sort whitelist | 9.1, 9.2 |
| `max-page-size` ignored (medium) | `WebPagingConfig` customizer + test | 2.10, 4.5 |
| Admin redemption stats N+1, undefined lifetime points (medium) | Three batch queries; definitions | 9.2 |
| BitLabs dedup key vs conversion key (medium) | `providerEventKey = KIND:tx`; WARN on type mismatch; TODO confirm | 7.3 |
| Legacy money UI still visible (medium) | ProfileHeader/Stats/wallet fetch/TaskFormModal hidden; reputation label; welcome copy; no-cash-value text | 11.6, 11.7 |
| Framework exceptions → 500 (medium) | Handlers for method validation, constraint violation, 404/405/415, locking | 9.3 |
| Modal without focus management (medium) | Focus trap/restore, `useId`; popup fallback is a Modal | 11.1, 11.6 |
| Approve debt check without DEBT lock (low) | All four accounts locked | 6.5 |
| BitLabs IT from 127.0.0.1 hits allowlist (low) | Happy path from `18.199.243.90`; admin JWT recipe | 12.3 |
| FE test mocks missing (low) | Keycloak mock, `window.open` stub, `stubEnv` | 12.4 |
| DEBT ledger sign vs balance (low) | Mapper flips DEBT rows; FE inverse colours | 6.7, 11.6 |
| Idempotency IN_PROGRESS forever (low) | `in-progress-timeout: PT2M` reclaim | 8.1 |
| JS float margins/payouts (low) | BE `setScale(4)` before validation; FE rounding formula | 9.2, 11.1 |
| Locale tag, null Retry-After, env example (low) | `resolvedLanguage`; `RATE_LIMITED_GENERIC`; `.env.example` | 11.1, 11.2, 11.4 |
| GENERIC postback URL left to the admin (low) | `postbackUrlExample` + copy; secret/restart note | 9.2, 13 |
| `submitEntry` guard inconsistent; `spendForCompetition` unguarded (low) | One rule (paid vs free by entry fee); guard in `spendForCompetition` | 4.1, 4.2 |
| Placement ambiguities (low) | `InvalidPostbackException` in BE-2 adapter package, not `ApiException`; properties pattern; body never read | 4.1, 7.1, 7.2 |
