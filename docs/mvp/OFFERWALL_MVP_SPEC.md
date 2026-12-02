# Offerwall MVP ("Quick P0") — Implementation Spec

Status: READY FOR IMPLEMENTATION · Date: 2026-12-02 · Branch: `claude/project-thread-dijchy` (both repos) · Do not commit/push without owner approval.

This document is the single contract between the **backend** (`/home/user/lottery-be`) and **frontend** (`/home/user/lottery-fe`) engineers. Field names, enum values, paths, status codes and error codes in this document are normative. If something is ambiguous, follow the most literal reading and record the question in section 15 instead of improvising a different contract.

Both engineers must also follow the repository rules in `lottery-be/AGENTS.md` (= `CLAUDE.md`) and `lottery-fe/CLAUDE.md`. Where this spec deliberately deviates from those rules, the deviation is called out explicitly with **[DEVIATION]**.

---

## 0. TL;DR

* The platform stops paying for visits and stops paid lotteries/deposits/withdrawals. Revenue = **confirmed conversions** reported by offerwall/affiliate networks via **S2S postbacks**.
* Users earn integer **points**. Points land in **PENDING** for a per-network **hold period** (>= the network's reversal window; BitLabs = 30 days), then move to **AVAILABLE**, and can be redeemed for gift cards/vouchers through a **manual, admin-approved redemption**.
* The platform keeps a **margin** per network (default 30%, allowed 20–50%) between what the network pays and what the user receives.
* All point movements go through a **double-entry, append-only ledger** with pessimistic locking on user balance rows.
* First concrete provider: **BitLabs** (iframe offerwall + HMAC-SHA1 signed GET callbacks). Direct affiliate offers use a configurable **GENERIC** postback adapter.

---

## 1. Scope

### 1.1 In scope (P0)

1. Freeze legacy money features behind config flags (deposits, withdrawals, payment methods, simulated bank job, paid and free competition entry, currency rewards from tasks). Existing balances frozen, not migrated.
2. Move secrets in `application.yml` to env vars with no real defaults.
3. Enable method security (`@PreAuthorize` is currently NOT enforced — see 2.3).
4. Domain + schema: `AdvertiserNetwork`, `Offer`, `Click`, `Conversion`, `PostbackEvent`, points ledger (`PointsAccount`, `PointsTransaction`, `PointsLedgerEntry`), `RedemptionOption`, `RedemptionRequest`, `IdempotencyKey`, ShedLock table.
5. Offer list + click endpoint (records a Click, returns redirect URL with `{click_id}` substituted).
6. Offerwall endpoint returning the BitLabs iframe URL for the current user.
7. S2S postback endpoint `GET|POST /api/public/postback/{networkCode}` with signature verification (constant-time), IP allowlist, idempotency, raw log, approve + reversal + reinstatement handling.
8. Conversions with hold; scheduled hold-release job (ShedLock).
9. Manual redemption with `X-Idempotency-Key`, phone verification gate, min threshold, admin approve/reject, user cancel.
10. Rate limiting (bucket4j) on click, offerwall URL, redemption and postback endpoints (+ new read endpoints), `429` + `Retry-After`.
11. Fix the double-credit race in `GamificationService.claimReward` (confirmed, see 4.6).
12. Frontend: hide lotteries/competitions/deposit/withdraw; Offers, Offerwall, Points, Redeem pages; minimal admin pages (networks, offers, redemptions, redemption options); i18n en/ru/ua; tests.

### 1.2 Explicitly out of scope

* Free sweepstakes / prize draws of any kind (after legal review). Competitions stay frozen.
* Any cash-out (bank, card, crypto, PayPal). Redemption = gift cards/vouchers delivered manually by an admin.
* Automated gift-card APIs (Tremendous, Tango, etc.), automated fulfilment.
* Migration/conversion of legacy wallet balances into points. Legacy tables are left untouched (read-only).
* Real SMS provider integration (phone verification currently uses `MockSmsService` — see Open Question Q1).
* Multi-instance rate limiting (buckets are in-memory per instance).
* BitLabs stateful offer callbacks, Magic Receipts, ban callbacks, BitLabs S2S user API.
* More than one offerwall provider (adapter interface allows adding more later).
* Fraud scoring / device fingerprinting / VPN detection beyond: hold period, manual redemption review, phone gate, IP hashing on clicks, rate limits.
* Referral program, leaderboards, push/email notifications.
* Data-retention jobs, GDPR export/anonymisation tooling (retention requirements are noted, not built).
* EU market specifics (VAT, consumer law). Ukraine is the test market.
* Admin UI for conversions and raw postback logs (backend read endpoints are in scope; FE pages are P1/optional).

---

## 2. Current-state findings that affect this work (verified by reading the code)

| # | Finding | Where | Impact / action in this spec |
|---|---|---|---|
| 2.1 | Committed secrets: Keycloak client secret default `${KEYCLOAK_CREDENTIALS_SECRET:2mbKmNZ6...}`, DB password `lottery_password`; same Keycloak secret in `keycloak/import/lottery-realm.json:763` | `src/main/resources/application.yml` | BE-1 removes defaults. **The Keycloak client secret must be rotated in every non-local environment** (it is in git history). |
| 2.2 | `UserProvisioningFilter` logs the whole `Authentication` (JWT claims incl. email) at INFO on every request | `security/UserProvisioningFilter.java` | BE-1: log at DEBUG, log only `userId`/request URI, never the token. |
| 2.3 | **No `@EnableMethodSecurity` anywhere** → every `@PreAuthorize("hasRole('ADMIN')")` is ignored → `/api/v1/admin/**` is reachable by any authenticated user | `config/SecurityConfig.java` | BE-1: add `@EnableMethodSecurity`. CRITICAL, prerequisite for all new admin endpoints. |
| 2.4 | `GlobalExceptionHandler.handleRuntimeException` would turn `AccessDeniedException` into a 500 once method security is on | `exception/GlobalExceptionHandler.java` | BE-1: explicit `AccessDeniedException` → 403 handler (plus others, see 9.3). |
| 2.5 | `BankSimulationService` credits wallet balances every 30 s for any `PROCESSING` deposit — no real payment | `service/BankSimulationService.java` | BE-1: bean only created when flag is on (default off). |
| 2.6 | `GamificationService.claimReward` reads progress without lock/version → concurrent claims can double-credit reputation and `profile.balance` | `service/GamificationService.java` | BE-1 fix (4.6). |
| 2.7 | Two parallel "balances": `user_profiles.balance` (credited by task currency rewards) and `wallets.balance` | models | Both frozen. Points are a new, separate ledger. |
| 2.8 | `@Async` on `GamificationEventListener` has no effect (no `@EnableAsync`) | `event/GamificationEventListener.java` | Not changed in P0 (noted). Do not rely on async events for points. |
| 2.9 | FE calls endpoints that do not exist on BE: `/api/v1/lotteries/**`, `/api/v1/dashboard/**` | `lottery-fe/src/api/lotteryService.ts`, `dashboardService.ts` | FE stops calling them when legacy is off (11.6). |
| 2.10 | Page JSON: BE uses `@EnableSpringDataWebSupport(pageSerializationMode = VIA_DTO)` → `{"content":[...],"page":{"size","number","totalElements","totalPages"}}`; FE `Page<T>` type assumes flat fields | `LotteryApplication.java`, `lottery-fe/src/types/wallet.ts` | New FE type `PagedResponse<T>` (11.3). Legacy type untouched. |
| 2.11 | CORS allowed headers do not include `X-Idempotency-Key`; no exposed headers | `application.yml`, `CorsConfig` | BE-1 adds them (8). |
| 2.12 | FE `authenticatedFetch` throws `Error(statusText)` and discards `ErrorResponse`; it triggers app-wide maintenance mode on **any 503** | `lottery-fe/src/api/client.ts` | FE adds `ApiError` (11.4). **No new endpoint may return 503.** |
| 2.13 | Liquibase: last changeset `017-fix-account-level-tiers.sql` (no `015`, and `017` has no formatted-SQL header). New files continue at `018`. | `db/changelog` | 5.1 |
| 2.14 | Baseline tests (results in `build/test-results`, run 2026-12-02 20:14 UTC): 41 run, 10 failed — `RoleSecurityTest` ×3 (`CorsConfig` bean missing in slice), `CompetitionEntryApprovalTest` ×4 (seed uses `COMPLETED`, not in `CompetitionStatus`), `UserFlowIntegrationTest` ×2 (expects a DB on `localhost:5434`), `UserProvisioningCacheTest` ×1. Docker/Testcontainers works (`LotteryApplicationTests` passes). | `src/test` | BE-1 fixes `RoleSecurityTest`. Nobody may increase the failure count. |
| 2.15 | FE `tsconfig.app.json` has `erasableSyntaxOnly: true` and `verbatimModuleSyntax: true` | `lottery-fe` | **No TS `enum`s, no constructor parameter properties**, use `import type`. Use string-literal unions / `as const` objects (existing pattern). |
| 2.16 | Phone verification exists (`users/me/verification/phone/send|confirm`, flag `user_onboardings.phone_verified`, reset on phone change) but SMS is mocked | `UserVerificationService`, `MockSmsService` | Redemption gate uses `phone_verified`. See Q1. |

---

## 3. Glossary and units

* **Point**: integer unit (`BIGINT` / Java `long` / JSON number). **1,000 points = 1.00 USD of redemption face value.** Points are never shown as money to users.
* **Payout**: what the network pays the platform for a conversion, `DECIMAL(19,4)` in the network's `payout_currency`.
* **Margin**: fraction of the payout the platform keeps, `DECIMAL(5,4)`, e.g. `0.3000`.
* **Reward points** for a conversion: `floor(payout × pointsPerUnit[currency] × (1 − margin))`.
* **Hold**: `hold_until = conversion.created_at + network.hold_days`.
* **Debt**: points a user owes after a reversal that happened after release and exceeded the AVAILABLE balance.

**[DEVIATION] money scale.** AGENTS.md 3.10 asks for `DECIMAL(19,2)`. Network payouts are routinely sub-cent (survey payouts like `0.0125 USD`), so `payout_amount`/`offers.payout` use `DECIMAL(19,4)`. These are *network-reported revenue figures*, not user balances; user balances are integer points. Redemption face values (`face_value`) use `DECIMAL(19,2)` per the rules. Any arithmetic uses `BigDecimal` with explicit `RoundingMode`; comparisons use `compareTo`.

---

## 4. Legacy freeze, secrets, security hardening (BE-1)

### 4.1 Config flags

New `@ConfigurationProperties(prefix = "app.features.legacy")` class `config/LegacyFeatureProperties` (Lombok `@Getter @Setter`, all `boolean`, all default `false`):

| Property | Env var | Default | Guards |
|---|---|---|---|
| `app.features.legacy.deposits-enabled` | `FEATURE_LEGACY_DEPOSITS` | `false` | `WalletService.deposit` |
| `app.features.legacy.withdrawals-enabled` | `FEATURE_LEGACY_WITHDRAWALS` | `false` | `WalletService.withdraw` |
| `app.features.legacy.payment-methods-enabled` | `FEATURE_LEGACY_PAYMENT_METHODS` | `false` | `WalletService.addPaymentMethod` |
| `app.features.legacy.bank-simulation-enabled` | `FEATURE_LEGACY_BANK_SIMULATION` | `false` | `BankSimulationService` bean existence |
| `app.features.legacy.paid-competitions-enabled` | `FEATURE_LEGACY_PAID_COMPETITIONS` | `false` | `CompetitionService.joinCompetition` when `entryFee > 0` |
| `app.features.legacy.free-competitions-enabled` | `FEATURE_LEGACY_FREE_COMPETITIONS` | `false` | `CompetitionService.joinCompetition` and `submitEntry` when `entryFee == 0` |
| `app.features.legacy.task-currency-rewards-enabled` | `FEATURE_LEGACY_TASK_CURRENCY_REWARDS` | `false` | currency part of `GamificationService.claimReward` (reputation still awarded) |

### 4.2 Exact code changes

| File | Change |
|---|---|
| `service/BankSimulationService.java` | Add `@ConditionalOnProperty(prefix = "app.features.legacy", name = "bank-simulation-enabled", havingValue = "true")`. No other change. |
| `service/WalletService.java` | First statement of `deposit`, `withdraw`, `addPaymentMethod`: `if (!legacy.isXxxEnabled()) throw new FeatureDisabledException("deposits")` (resp. `"withdrawals"`, `"payment-methods"`). Read endpoints (`getWalletSummary`, `getTransactions`, `getPaymentMethods`) unchanged. Also replace `jakarta.transaction.Transactional` with Spring's `org.springframework.transaction.annotation.Transactional` (consistency; not behavioural for these methods). |
| `service/CompetitionService.java` | In `joinCompetition` after loading the competition: `entryFee.compareTo(ZERO) > 0 ? paid flag : free flag` → `FeatureDisabledException("competitions")`. Same free-flag check at the top of `submitEntry`. Admin methods unchanged. |
| `service/GamificationService.java` | See 4.6. |
| `controller/WalletController.java`, `CompetitionController.java` | No change (the service throws; handler maps to 403 `FEATURE_DISABLED`). |
| Legacy data | **No data migration.** `wallets`, `transactions`, `payment_methods`, `user_profiles.balance/total_winnings`, competitions untouched. Existing `PROCESSING` transactions stay `PROCESSING` forever (bank job is off). |

`FeatureDisabledException` → HTTP **403**, `error = "FEATURE_DISABLED"`, message `"Feature disabled: <name>"`.

### 4.3 Secrets → env vars (`application.yml`)

Rules: secrets get an **empty** default (`${VAR:}`) so the app/tests still start; non-secret local defaults (localhost URLs, usernames) are allowed. Components that need a secret fail closed when it is blank (network secret → postback rejected with 500 `CONFIG_ERROR`; IP pepper → IP hash not stored + WARN once; BitLabs token → offerwall `404 OFFERWALL_UNAVAILABLE`).

Target `src/main/resources/application.yml` (full file; keys not listed here are removed):

```yaml
server:
  port: ${SERVER_PORT:8088}
  # Trust X-Forwarded-For only from internal proxies (Tomcat RemoteIpValve). Default internal-proxies = private
  # ranges + loopback. Override with SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES (regex) when behind a public LB.
  forward-headers-strategy: native
  tomcat:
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
  jpa:
    hibernate:
      ddl-auto: none
    properties:
      hibernate:
        default_schema: lottery
  data:
    web:
      pageable:
        max-page-size: 100
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI:http://localhost:8080/realms/lottery}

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

  features:
    legacy:
      deposits-enabled: ${FEATURE_LEGACY_DEPOSITS:false}
      withdrawals-enabled: ${FEATURE_LEGACY_WITHDRAWALS:false}
      payment-methods-enabled: ${FEATURE_LEGACY_PAYMENT_METHODS:false}
      bank-simulation-enabled: ${FEATURE_LEGACY_BANK_SIMULATION:false}
      paid-competitions-enabled: ${FEATURE_LEGACY_PAID_COMPETITIONS:false}
      free-competitions-enabled: ${FEATURE_LEGACY_FREE_COMPETITIONS:false}
      task-currency-rewards-enabled: ${FEATURE_LEGACY_TASK_CURRENCY_REWARDS:false}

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
      # further networks: env APP_NETWORKS_SECRETS_<SECRETREF> binds to key <secretref> (lowercase)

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

  conversions:
    release-cron: ${APP_CONVERSIONS_RELEASE_CRON:0 */5 * * * *}
    release-batch-size: 200
    release-max-batches-per-run: 10

  redemption:
    min-points: ${APP_REDEMPTION_MIN_POINTS:5000}

  idempotency:
    ttl: PT24H
    cleanup-cron: 0 17 * * * *

  ledger:
    integrity-check-cron: ${APP_LEDGER_INTEGRITY_CRON:0 30 3 * * *}

  rate-limit:
    enabled: ${APP_RATE_LIMIT_ENABLED:true}
    policies:
      click:      { capacity: 30,  refill-period: PT1M, key: USER }
      offerwall:  { capacity: 30,  refill-period: PT1M, key: USER }
      redemption: { capacity: 10,  refill-period: PT1M, key: USER }
      postback:   { capacity: 600, refill-period: PT1M, key: IP }
      read:       { capacity: 100, refill-period: PT1M, key: USER }

# Game balance configuration (unchanged)
game:
  balance:
    leveling-exponent: 1.5
    base-xp: 100
    max-level: 99
    verification-code-expiry-minutes: 5
    max-verification-attempts: 3
```

`.env.example` additions (placeholders only): `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `APP_PUBLIC_API_BASE_URL`, `BITLABS_ENABLED`, `BITLABS_APP_TOKEN`, `BITLABS_APP_SECRET`, `APP_CLICKS_IP_HASH_PEPPER`, `LOG_LEVEL_APP`. `docker-compose.yml` backend service: pass the same vars through.

### 4.4 Security config changes

`config/SecurityConfig.java`:

* Add `@EnableMethodSecurity` on the class.
* `permitAll` matchers: `"/api/public/**", "/api/v1/health", "/actuator/health", "/actuator/health/**", "/swagger-ui/**", "/v3/api-docs/**"`. Everything else authenticated (unchanged).
* CORS: also `configuration.setExposedHeaders(corsConfig.getExposedHeaders())`.

`config/CorsConfig.java`: add `private List<String> exposedHeaders = List.of("Retry-After", "X-Idempotent-Replayed", "Location");` and add `"X-Idempotency-Key"` to the default `allowedHeaders`.

`security/UserProvisioningFilter.java`: replace the three INFO logs with one `log.debug("Provisioned userId={} uri={}", userId, request.getRequestURI())`; never log the `Authentication`/token.

Fix `test/.../security/RoleSecurityTest.java`: `@Import({SecurityConfig.class, CorsConfig.class})` (root cause of its 3 failures). With `@EnableMethodSecurity` it must now pass all 3 cases.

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

### 4.6 `GamificationService.claimReward` double-credit fix (confirmed)

**Root cause.** `claimReward` loads `UserTaskProgress` without a lock (`findByUserIdAndTaskId`) and `UserTaskProgress`/`UserProfile` have no `@Version`. Two concurrent `POST /api/v1/tasks/{id}/claim` (double click, retry) can both observe `COMPLETED`; the second transaction reads the profile after the first commits and adds `rewardPoints` again (and `rewardCurrency` to `profile.balance`). Independent concurrent claims also lose updates on `reputation`.

**Fix (minimal):**

1. `UserTaskProgressRepository`:
   ```java
   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("select p from UserTaskProgress p join fetch p.task where p.user.id = :userId and p.task.id = :taskId")
   Optional<UserTaskProgress> findByUserIdAndTaskIdForUpdate(@Param("userId") UUID userId, @Param("taskId") UUID taskId);
   ```
2. New `repository/UserProfileRepository extends JpaRepository<UserProfile, UUID>` with
   ```java
   @Lock(LockModeType.PESSIMISTIC_WRITE)
   @Query("select p from UserProfile p where p.userId = :userId")
   Optional<UserProfile> findByUserIdForUpdate(@Param("userId") UUID userId);
   ```
3. `claimReward`: lock progress (above) → if status != `COMPLETED` throw `TaskNotClaimableException` → set `CLAIMED` → lock profile via `findByUserIdForUpdate` (throw `UserNotFoundException` if absent) → reputation/level update as today → currency part only `if (legacy.isTaskCurrencyRewardsEnabled())` → save. Lock order is always progress row, then profile row.
4. Tests: unit test (mocks) asserting the `ForUpdate` methods are used and currency is skipped when the flag is off; Testcontainers test: two threads claim the same completed task concurrently → exactly one succeeds, reputation increases exactly once.

---

## 5. Data model

All new tables live in schema `lottery`. All timestamps are `TIMESTAMPTZ` mapped to `java.time.Instant`. All PKs are `UUID` generated in Java (`@GeneratedValue(strategy = GenerationType.UUID)` or `UUID.randomUUID()`), except fixed seed rows. Entities that are user/admin editable extend `model/Auditable` (columns `created_at`, `modified_at`, `created_by`, `modified_by`). Append-only entities do not extend `Auditable` and are annotated `@org.hibernate.annotations.Immutable`.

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
      file: db/changelog/changeset/021-create-conversions-postback-events.sql
  - include:
      file: db/changelog/changeset/022-create-redemptions.sql
  - include:
      file: db/changelog/changeset/023-create-idempotency-keys.sql
  - include:
      file: db/changelog/changeset/024-seed-bitlabs-network.sql
```

**All schema changes (018–024) and all JPA entities/repositories/enums are delivered in BE-1**, so BE-2 never edits migrations in parallel.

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
    id              UUID PRIMARY KEY,
    code            VARCHAR(32)  NOT NULL,
    name            VARCHAR(120) NOT NULL,
    adapter_type    VARCHAR(16)  NOT NULL,
    secret_ref      VARCHAR(32)  NOT NULL,
    allowed_ips     TEXT[]       NOT NULL DEFAULT '{}',
    payout_currency VARCHAR(3)   NOT NULL DEFAULT 'USD',
    platform_margin DECIMAL(5,4) NOT NULL,
    hold_days       INT          NOT NULL,
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    postback_config JSONB        NULL,
    version         BIGINT       NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    modified_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by      UUID,
    modified_by     UUID,
    CONSTRAINT uk_advertiser_networks_code UNIQUE (code),
    CONSTRAINT ck_networks_code CHECK (code ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_secret_ref CHECK (secret_ref ~ '^[a-z0-9]{2,32}$'),
    CONSTRAINT ck_networks_adapter CHECK (adapter_type IN ('BITLABS','GENERIC')),
    CONSTRAINT ck_networks_currency CHECK (payout_currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_networks_margin CHECK (platform_margin >= 0 AND platform_margin < 1),
    CONSTRAINT ck_networks_hold CHECK (hold_days BETWEEN 1 AND 180)
);

CREATE TABLE lottery.offers (
    id                    UUID PRIMARY KEY,
    network_id            UUID          NOT NULL REFERENCES lottery.advertiser_networks(id),
    external_id           VARCHAR(128)  NOT NULL,
    title                 VARCHAR(255)  NOT NULL,
    description           TEXT          NULL,
    image_url             VARCHAR(500)  NULL,
    tracking_url_template VARCHAR(2048) NOT NULL,
    payout                DECIMAL(19,4) NOT NULL,
    reward_points         BIGINT        NOT NULL,
    country_codes         TEXT[]        NOT NULL DEFAULT '{}',   -- empty = all countries
    active                BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order            INT           NOT NULL DEFAULT 0,
    version               BIGINT        NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by            UUID,
    modified_by           UUID,
    CONSTRAINT uk_offers_network_external UNIQUE (network_id, external_id),
    CONSTRAINT ck_offers_payout CHECK (payout > 0),
    CONSTRAINT ck_offers_reward CHECK (reward_points > 0),
    CONSTRAINT ck_offers_tracking CHECK (tracking_url_template LIKE 'https://%'
                                         AND position('{click_id}' IN tracking_url_template) > 0)
);
CREATE INDEX idx_offers_active_sort ON lottery.offers(active, sort_order);
CREATE INDEX idx_offers_network ON lottery.offers(network_id);

CREATE TABLE lottery.clicks (
    click_id     UUID PRIMARY KEY,            -- the value substituted into {click_id}
    user_id      UUID NOT NULL REFERENCES lottery.users(id),
    offer_id     UUID NOT NULL REFERENCES lottery.offers(id),
    network_id   UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    ip_hash      VARCHAR(64)  NULL,           -- hex HMAC-SHA256(pepper, ip); NULL if pepper not configured
    user_agent   VARCHAR(512) NULL,
    country_code VARCHAR(2)   NULL,           -- from user profile at click time
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_clicks_user_created ON lottery.clicks(user_id, created_at DESC);
CREATE INDEX idx_clicks_offer_created ON lottery.clicks(offer_id, created_at DESC);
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
  "signatureMode": "TOKEN",
  "signatureParam": "token"
}
```

Required: `clickIdParam`, `txnIdParam`, `signatureMode`; `signatureParam` required unless `signatureMode = NONE`. If `statusParam` is null every postback is an approval. Status matching is case-insensitive.

### 5.5 `021-create-conversions-postback-events.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:021-create-conversions-postback-events
CREATE TABLE lottery.postback_events (
    id                      UUID PRIMARY KEY,
    network_id              UUID NULL REFERENCES lottery.advertiser_networks(id),
    network_code            VARCHAR(64)  NOT NULL,
    received_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    remote_ip               VARCHAR(45)  NOT NULL,
    http_method             VARCHAR(8)   NOT NULL,
    raw_query               TEXT         NULL,     -- truncated to 8192 chars
    raw_body                TEXT         NULL,     -- truncated to 8192 chars
    user_agent              VARCHAR(512) NULL,
    signature_valid         BOOLEAN      NULL,
    ip_allowed              BOOLEAN      NULL,
    event_kind              VARCHAR(16)  NULL,
    dedup_key               VARCHAR(255) NULL,
    external_txn_id         VARCHAR(128) NULL,
    related_external_txn_id VARCHAR(128) NULL,
    processing_status       VARCHAR(32)  NOT NULL,
    error_message           VARCHAR(1000) NULL,
    conversion_id           UUID NULL,
    processed_at            TIMESTAMPTZ  NULL,
    CONSTRAINT ck_postback_events_kind CHECK (event_kind IS NULL OR event_kind IN ('CREDIT','REVERSAL','REINSTATEMENT','IGNORE')),
    CONSTRAINT ck_postback_events_status CHECK (processing_status IN ('RECEIVED','APPLIED','DUPLICATE','IGNORED',
        'UNKNOWN_USER','UNKNOWN_CLICK','UNMATCHED_REVERSAL','REJECTED_IP','REJECTED_SIGNATURE','INVALID_REQUEST',
        'UNKNOWN_NETWORK','CONFIG_ERROR','INTERNAL_ERROR'))
);
CREATE UNIQUE INDEX ux_postback_events_applied_dedup ON lottery.postback_events(network_id, dedup_key)
    WHERE processing_status = 'APPLIED';
CREATE INDEX idx_postback_events_received ON lottery.postback_events(received_at DESC);
CREATE INDEX idx_postback_events_status ON lottery.postback_events(processing_status, received_at DESC);
CREATE INDEX idx_postback_events_unmatched ON lottery.postback_events(network_id, related_external_txn_id)
    WHERE processing_status = 'UNMATCHED_REVERSAL';

CREATE TABLE lottery.conversions (
    id                UUID PRIMARY KEY,
    network_id        UUID NOT NULL REFERENCES lottery.advertiser_networks(id),
    user_id           UUID NOT NULL REFERENCES lottery.users(id),
    offer_id          UUID NULL REFERENCES lottery.offers(id),
    click_id          UUID NULL REFERENCES lottery.clicks(click_id),
    external_txn_id   VARCHAR(128) NOT NULL,
    external_offer_id VARCHAR(128) NULL,
    offer_name        VARCHAR(255) NULL,
    payout_amount     DECIMAL(19,4) NOT NULL,
    payout_currency   VARCHAR(3)    NOT NULL,
    margin_applied    DECIMAL(5,4)  NOT NULL,
    reward_points     BIGINT        NOT NULL,
    status            VARCHAR(16)   NOT NULL,
    cycle             INT           NOT NULL DEFAULT 0,
    hold_until        TIMESTAMPTZ   NOT NULL,
    approved_at       TIMESTAMPTZ   NULL,
    reversed_at       TIMESTAMPTZ   NULL,
    reversal_reason   VARCHAR(255)  NULL,
    clawback_points   BIGINT        NOT NULL DEFAULT 0,
    debt_points       BIGINT        NOT NULL DEFAULT 0,
    version           BIGINT        NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    modified_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by        UUID,
    modified_by       UUID,
    CONSTRAINT uk_conversions_network_txn UNIQUE (network_id, external_txn_id),
    CONSTRAINT ck_conversions_status CHECK (status IN ('PENDING','APPROVED','REVERSED')),
    CONSTRAINT ck_conversions_points CHECK (reward_points >= 0),
    CONSTRAINT ck_conversions_payout CHECK (payout_amount >= 0),
    CONSTRAINT ck_conversions_clawback CHECK (clawback_points >= 0 AND debt_points >= 0)
);
CREATE INDEX idx_conversions_release ON lottery.conversions(hold_until) WHERE status = 'PENDING';
CREATE INDEX idx_conversions_user_created ON lottery.conversions(user_id, created_at DESC);
CREATE INDEX idx_conversions_network_status ON lottery.conversions(network_id, status);

ALTER TABLE lottery.postback_events
    ADD CONSTRAINT fk_postback_events_conversion FOREIGN KEY (conversion_id) REFERENCES lottery.conversions(id);
```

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
    voucher_code          VARCHAR(512)  NULL,          -- sensitive: never logged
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
    CONSTRAINT ck_redemption_requests_cost CHECK (points_cost > 0)
);
CREATE UNIQUE INDEX ux_redemptions_one_pending_per_user ON lottery.redemption_requests(user_id) WHERE status = 'PENDING';
CREATE INDEX idx_redemptions_user_created ON lottery.redemption_requests(user_id, created_at DESC);
CREATE INDEX idx_redemptions_status_created ON lottery.redemption_requests(status, created_at);
```

No seed options (prices are a business decision); admins create them (FE admin page, 11.8).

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
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_idempotency_keys UNIQUE (user_id, scope, idem_key),
    CONSTRAINT ck_idempotency_status CHECK (status IN ('IN_PROGRESS','COMPLETED'))
);
CREATE INDEX idx_idempotency_keys_expires ON lottery.idempotency_keys(expires_at);
```

### 5.8 `024-seed-bitlabs-network.sql`

```sql
--liquibase formatted sql
--changeset offerwall-mvp:024-seed-bitlabs-network
INSERT INTO lottery.advertiser_networks
    (id, code, name, adapter_type, secret_ref, allowed_ips, payout_currency, platform_margin, hold_days, active, postback_config)
VALUES
    (gen_random_uuid(), 'bitlabs', 'BitLabs', 'BITLABS', 'bitlabs',
     '{20.76.54.40/29,18.199.243.90,18.157.62.114,18.193.24.206}', 'USD', 0.3000, 30, TRUE, NULL);
```

(IPs and the 30-day window come from the BitLabs docs, see 7.3/7.5.)

### 5.9 Java enums (`enums/`, stored with `@Enumerated(EnumType.STRING)`)

```
PointsAccountType       USER_PENDING, USER_AVAILABLE, USER_REDEEM_RESERVED, USER_DEBT, SYSTEM_ISSUANCE, SYSTEM_REDEMPTION_PAYOUT
PointsTransactionType   CONVERSION_PENDING_CREDIT, CONVERSION_RELEASE, CONVERSION_REVERSAL_PENDING, CONVERSION_REVERSAL_CLAWBACK,
                        CONVERSION_REINSTATE_CREDIT, REDEMPTION_RESERVE, REDEMPTION_FULFILL, REDEMPTION_RELEASE
LedgerReferenceType     CONVERSION, REDEMPTION
ConversionStatus        PENDING, APPROVED, REVERSED
NetworkAdapterType      BITLABS, GENERIC
GenericSignatureMode    NONE, TOKEN, HMAC_SHA256
PostbackEventKind       CREDIT, REVERSAL, REINSTATEMENT, IGNORE
PostbackProcessingStatus RECEIVED, APPLIED, DUPLICATE, IGNORED, UNKNOWN_USER, UNKNOWN_CLICK, UNMATCHED_REVERSAL,
                        REJECTED_IP, REJECTED_SIGNATURE, INVALID_REQUEST, UNKNOWN_NETWORK, CONFIG_ERROR, INTERNAL_ERROR
RedemptionStatus        PENDING, APPROVED, REJECTED, CANCELLED
IdempotencyStatus       IN_PROGRESS, COMPLETED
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

### 6.2 Sign convention and invariants

* Every entry has a signed `amount` (positive = account balance increases). Every `points_transactions` row has **≥ 2 entries summing to 0**, at most one entry per account (legs on the same account are merged before insert; zero legs are dropped).
* I1 — per transaction `SUM(amount) = 0` (enforced in `LedgerService` and by the deferred constraint trigger).
* I2 — global `SUM(amount) over all entries = 0` (consequence of I1).
* I3 — for every user account `balance = SUM(entries.amount)`.
* I4 — `USER_PENDING`, `USER_AVAILABLE`, `USER_REDEEM_RESERVED` ≥ 0; `USER_DEBT` ≤ 0 (DB CHECK + service check).
* I5 — entries and transactions are append-only (DB triggers + `@Immutable`).
* I6 — each business step posts at most once: `points_transactions.idempotency_key` is unique and deterministic.
* I7 — for each conversion: `status = PENDING` ⇔ its `reward_points` sit in `USER_PENDING` (for the current `cycle`).

`LedgerIntegrityChecker` (BE-1) runs these SQL checks and is used by tests and a nightly ShedLock job (`app.ledger.integrity-check-cron`, lock name `ledgerIntegrityCheck`), logging `ERROR` with the offending ids on any violation:

```sql
-- I1
SELECT transaction_id FROM lottery.points_ledger_entries GROUP BY transaction_id HAVING SUM(amount) <> 0 OR COUNT(*) < 2;
-- I3
SELECT a.id FROM lottery.points_accounts a
LEFT JOIN (SELECT account_id, SUM(amount) s FROM lottery.points_ledger_entries GROUP BY account_id) e ON e.account_id = a.id
WHERE a.user_id IS NOT NULL AND a.balance <> COALESCE(e.s, 0);
```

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

**Debt-settlement rule:** every credit into `USER_AVAILABLE` (release, redemption release) first settles debt: `s = min(amount, D)`, debit-side unchanged, `USER_DEBT += s`, `USER_AVAILABLE += amount − s`.

| # | Trigger | Transaction type | Entries | Conversion / redemption state change |
|---|---|---|---|---|
| L1 | Approved postback (CREDIT), P > 0 | `CONVERSION_PENDING_CREDIT` | `SYSTEM_ISSUANCE −P`, `USER_PENDING +P` | new conversion `PENDING`, `hold_until = now + hold_days` |
| L2 | Hold job, `hold_until <= now` | `CONVERSION_RELEASE` | `USER_PENDING −P`, `USER_DEBT +s`, `USER_AVAILABLE +(P−s)` (omit zero legs) | `PENDING → APPROVED`, `approved_at = now` |
| L3 | Reversal while `PENDING` | `CONVERSION_REVERSAL_PENDING` | `USER_PENDING −P`, `SYSTEM_ISSUANCE +P` | `PENDING → REVERSED`, `reversed_at`, `reversal_reason` |
| L4 | Reversal while `APPROVED` | `CONVERSION_REVERSAL_CLAWBACK` | `a = min(P, AVAILABLE.balance)`, `d = P − a`: `USER_AVAILABLE −a`, `USER_DEBT −d`, `SYSTEM_ISSUANCE +P` (omit zero legs) | `APPROVED → REVERSED`, `clawback_points = a`, `debt_points = d`; if `d > 0` log WARN `"user debt created"` |
| L5 | Reinstatement (positive reconciliation) on `REVERSED` | `CONVERSION_REINSTATE_CREDIT` | `SYSTEM_ISSUANCE −P`, `USER_PENDING +P` | `cycle += 1`, `REVERSED → PENDING`, `hold_until = now + hold_days`, clear `reversed_at`/`reversal_reason`, `clawback_points = debt_points = 0` (history stays in ledger) |
| L6 | User creates redemption | `REDEMPTION_RESERVE` | `USER_AVAILABLE −R`, `USER_REDEEM_RESERVED +R` | new redemption `PENDING` |
| L7 | Admin approves | `REDEMPTION_FULFILL` | `USER_REDEEM_RESERVED −R`, `SYSTEM_REDEMPTION_PAYOUT +R` | `PENDING → APPROVED` |
| L8 | Admin rejects / user cancels | `REDEMPTION_RELEASE` | `USER_REDEEM_RESERVED −R`, `USER_DEBT +s`, `USER_AVAILABLE +(R−s)` | `PENDING → REJECTED` / `CANCELLED` |

If P = 0 (payout too small after margin) no ledger transaction is posted for L1/L2/L3/L5; the conversion still moves through its states (I7 holds trivially). Reversals are always for the **full** P of the current cycle (partial reconciliations are out of scope; see 7.6).

Debt policy summary: clawback takes from `AVAILABLE` first, the remainder becomes debt (`USER_DEBT`), never from `PENDING` or `REDEEM_RESERVED`. While `D > 0`: new redemptions are refused (`403 ACCOUNT_RESTRICTED`) and admin approval of an existing pending redemption is refused (`409 USER_HAS_DEBT`; the admin should reject it, which settles debt via L8).

### 6.5 Locking strategy

* `LedgerService.post(...)` is `@Transactional(propagation = Propagation.MANDATORY)` — callers own the transaction.
* Lock order inside any transaction:
  1. the business row (`conversions` or `redemption_requests`) via `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) — never both kinds in one transaction;
  2. all touched **user** account rows in one query, **sorted by `id`**:
     ```java
     @Lock(LockModeType.PESSIMISTIC_WRITE)
     @Query("select a from PointsAccount a where a.id in :ids order by a.id")
     List<PointsAccount> lockByIdsOrdered(@Param("ids") Collection<UUID> ids);
     ```
  3. system accounts are never locked.
* This ordering makes postback credits, hold release, reversals and redemptions deadlock-free with respect to each other.
* `@Version` exists on `PointsAccount`, `Conversion`, `RedemptionRequest`, `AdvertiserNetwork`, `Offer`, `RedemptionOption` as a second line of defence.

### 6.6 `LedgerService` contract (BE-1)

```java
package com.game.lottery.service.ledger;

public record LedgerLeg(UUID accountId, long amount) {}

public record LedgerPosting(
        PointsTransactionType type,
        LedgerReferenceType referenceType,
        UUID referenceId,
        String idempotencyKey,
        String description,          // nullable, <= 255, e.g. offer name / option title
        List<LedgerLeg> legs) {}

public interface LedgerService {
    /** Validates, locks user accounts (sorted), applies balances, inserts txn + entries. Returns transaction id.
     *  Throws InsufficientPointsException if a user account would violate I4,
     *  LedgerInvariantViolationException (500) for unbalanced/empty postings,
     *  DuplicateLedgerTransactionException if idempotencyKey already exists (checked by SELECT first). */
    UUID post(LedgerPosting posting);
}

public interface PointsAccountService {
    UserAccounts ensureUserAccounts(UUID userId);                 // upsert, returns ids of the 4 user accounts
    record UserAccounts(UUID pending, UUID available, UUID reserved, UUID debt) {}
}

public interface RewardCalculator {
    /** floor(payout × pointsPerUnit[currency] × (1 − margin)); 0 for payout <= 0.
     *  Throws CurrencyNotConfiguredException when currency is missing in app.points.points-per-unit. */
    long rewardPoints(BigDecimal payout, String currency, BigDecimal margin);
}
```

Computation in `RewardCalculator`: `payout.multiply(BigDecimal.valueOf(ppu)).multiply(BigDecimal.ONE.subtract(margin)).setScale(0, RoundingMode.FLOOR).longValueExact()`.

Higher-level flows (`ConversionLedgerOps`, `RedemptionLedgerOps`) build the legs exactly as table 6.4 and call `post`. Audit log on every successful post (INFO, MDC keys `userId`, `transactionId`, `conversionId`/`redemptionId`): type, legs with `balance_after`.

### 6.7 Reading balances

* User balance: `SELECT type, balance FROM points_accounts WHERE user_id = :userId` (readOnly, no lock). Missing rows = 0. API maps `USER_DEBT` to a positive `debt`.
* User history: entries on the user's own accounts only, joined with their transaction:
  ```java
  @Query(value = "select e from PointsLedgerEntry e join fetch e.transaction t join fetch e.account a where a.userId = :userId",
         countQuery = "select count(e) from PointsLedgerEntry e join e.account a where a.userId = :userId")
  Page<PointsLedgerEntry> findUserEntries(@Param("userId") UUID userId, Pageable pageable);   // sort: createdAt desc
  ```
* System balances (admin/reporting only): `SUM(amount)` per system account.

---

## 7. Postback protocol

### 7.1 Endpoint

`GET|POST /api/public/postback/{networkCode}` — public (no JWT), rate limit policy `postback` (per IP), `Content-Type` of response `text/plain`. Implemented by `controller/PostbackController`, which builds a `PostbackRequest` and delegates to `PostbackService.handle(...)`, then returns `adapter.toResponse(outcome)` (or the default mapping in 7.7 when the network is unknown).

`PostbackRequest.verificationUrl` = `app.networks.public-base-url` (no trailing slash) + `request.getRequestURI()` (raw, undecoded) + (`request.getQueryString()` != null ? `"?" + request.getQueryString()` : `""`). **Never decode or re-encode** before verification. `remoteIp` = `request.getRemoteAddr()` (already resolved by Tomcat RemoteIpValve from trusted proxies only).

### 7.2 Adapter interface

```java
package com.game.lottery.service.postback.adapter;

public record PostbackRequest(
        String networkCode,
        String httpMethod,
        String verificationUrl,
        String rawQuery,                 // may be null
        Map<String, String> params,      // decoded; first value per name; includes form params for POST
        String rawBody,                  // may be null
        String remoteIp,
        String userAgent) {}

public record ParsedPostback(
        PostbackEventKind kind,
        String dedupKey,                 // unique per network per distinct provider event
        String externalTxnId,            // CREDIT: the conversion key; REVERSAL/REINSTATEMENT: null
        String relatedExternalTxnId,     // REVERSAL/REINSTATEMENT: key of the original conversion
        String userRef,                  // BITLABS: our user UUID as string; GENERIC: null
        UUID clickId,                    // GENERIC: click id; BITLABS: null
        BigDecimal payoutAmount,         // signed as received; null if absent (GENERIC falls back to offer.payout)
        String payoutCurrency,           // null => network.payoutCurrency
        BigDecimal networkRewardValue,   // provider's user-currency value (BITLABS "val"), informational
        String externalOfferId,
        String offerName,
        String rawStatus,
        String ignoreReason) {}          // set when kind == IGNORE

public enum PostbackOutcome {
    APPLIED, DUPLICATE, IGNORED, UNKNOWN_USER, UNKNOWN_CLICK, UNMATCHED_REVERSAL,
    REJECTED_IP, REJECTED_SIGNATURE, INVALID_REQUEST, UNKNOWN_NETWORK, CONFIG_ERROR, INTERNAL_ERROR
}

public interface PostbackAdapter {
    NetworkAdapterType type();
    /** Constant-time comparison only (MessageDigest.isEqual on byte arrays). Never log the secret. */
    boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret);
    /** Throws InvalidPostbackException(reason) for missing/malformed parameters. */
    ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network);
    /** Maps the outcome to what the provider expects (status code + plain-text body). */
    ResponseEntity<String> toResponse(PostbackOutcome outcome);
}
```

`PostbackAdapterRegistry` maps `NetworkAdapterType → PostbackAdapter` (Spring injects `List<PostbackAdapter>`). `NetworkSecretResolver.resolve(secretRef)` returns `Optional<String>` from `NetworksProperties.secrets` (blank = empty).

`util/HmacUtils` (or `service/postback/HmacUtils`): `hmacHex(String algorithm /* "HmacSHA1" | "HmacSHA256" */, String secret, String data)` using `javax.crypto.Mac`, UTF-8, lowercase hex via `HexFormat.of()`; `constantTimeEqualsHex(String expected, String provided)` = `MessageDigest.isEqual(expected.getBytes(US_ASCII), provided.toLowerCase(Locale.ROOT).getBytes(US_ASCII))`.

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

**Callback URL to configure in the BitLabs dashboard** (TODO(bitlabs): confirm macro spelling with the dashboard's callback tester; names below are from the "Callback parameters" page):

```
https://<APP_PUBLIC_API_BASE_URL host>/api/public/postback/bitlabs?uid=[%USER:UID%]&tx=[%TX%]&ref=[%REF%]&type=[%ACTIVITY:TYPE%]&usd=[%VALUE:USD%]&val=[%VALUE:CURRENCY%]&offer_id=[%OFFER:ID%]&offer_name=[%OFFER:NAME%]
```

BitLabs appends `&hash=<hex>` at the end.

**Dashboard settings checklist (ops, before go-live):** stateful offer callbacks **OFF**; "Send $0 Rewarded Callbacks" **OFF**; "Rewarded Qualification" **OFF** (not paid by BitLabs); Currency: Base Currency Multiplier = `1000` (= `app.points.points-per-unit.USD`), User Reward Share = `1 − platform_margin` (70% for 0.30), Hide Decimals ON — so the number BitLabs shows in the iframe equals what we credit.

**Signature:** `idx = verificationUrl.lastIndexOf("&hash=")`; if `idx < 0` → invalid. `signed = verificationUrl.substring(0, idx)`, `provided = verificationUrl.substring(idx + 6)` (must be 40 hex chars) → `constantTimeEqualsHex(hmacHex("HmacSHA1", secret, signed), provided)`.
Unit-test vector from the docs: URL `https://publisher.com/complete?uid=8cc877ee-af19-488d-b28d-216fb866b996&val=500`, secret `JLOIAUNMHFli7ZJOQVEzm98rzqnm9` → `dbcd6bb8ca677344592842a52b4fca9bec36cd4b` (verified locally).

**Parse rules:**

| Param | Required | Rule |
|---|---|---|
| `tx` | yes | non-blank, ≤ 128 chars |
| `uid` | for CREDIT | must parse as UUID (else outcome `UNKNOWN_USER`, not INVALID) |
| `type` | no | blank ⇒ `COMPLETE` (offer callbacks may not carry a survey type) |
| `usd` | yes | `new BigDecimal(value)`; reject non-numeric |
| `val` | no | parsed if numeric, informational only |
| `ref` | for RECONCILIATION | blank ⇒ outcome `UNMATCHED_REVERSAL` |
| `offer_id`, `offer_name` | no | truncated to 128 / 255 |

Kind mapping:
* `type ∈ {COMPLETE, START_BONUS, SCREENOUT}` and `usd > 0` → `CREDIT` (`externalTxnId = tx`).
* same types and `usd <= 0` → `IGNORE` (`ignoreReason = "zero payout"`).
* `type = RECONCILIATION` and `usd <= 0` → `REVERSAL` (`relatedExternalTxnId = ref`).
* `type = RECONCILIATION` and `usd > 0` → `REINSTATEMENT` (`relatedExternalTxnId = ref`). TODO(bitlabs): confirm that a re-inverting reconciliation's `ref` points to the original COMPLETE tx.
* any other type → `IGNORE` (`ignoreReason = "unsupported type <type>"`).
* `dedupKey = tx + ":" + normalizedType`.
* User-facing points are computed by us from `usd` (7.6), never from `val`; if `abs(computed − val) > 1` log WARN `"bitlabs currency mismatch"` (dashboard misconfiguration).

**IP allowlist** (seeded): `20.76.54.40/29`, `18.199.243.90`, `18.157.62.114`, `18.193.24.206` (from the Callbacks page).

**Response mapping (`toResponse`):** see 7.7. BitLabs only cares about 200 vs non-200; non-200 means "retry". Body is plain text.

### 7.4 BitLabs offerwall URL (`BitLabsOfferwallUrlBuilder`)

Source: https://developer.bitlabs.ai/docs/iframeweb-integration — `https://web.bitlabs.ai/?uid={UID}&token={TOKEN}`; `uid` max 255 chars, must not contain `% $ * & #`; optional `theme` (`LIGHT|DARK`), `display_mode` (`surveys`, `offers`, `gaming`, `magic_receipts`, `cashback`, `all`, comma-combinable), `username`, `hash` ("hmac sha1 hash from the URL ... to validate the set parameter settings").

Build: `UriComponentsBuilder.fromHttpUrl(baseUrl).queryParam("uid", userId.toString()).queryParam("token", appToken)` + `theme` + optional `display_mode`, `.encode().toUriString()`. `uid` = the user's UUID (a UUID contains none of the forbidden characters). Do not send `username`/email (privacy).

TODO(bitlabs) — iframe `hash`: the docs name the parameter but the "#hashing" section is not published; key and signed string are unconfirmed. Implementation: if `iframe-hash-enabled=true`, append `&hash=` + `hmacHex("HmacSHA1", BITLABS_APP_SECRET, urlWithoutHash)`; default `false`. Confirm with BitLabs support before enabling.

### 7.5 GENERIC adapter (`GenericPostbackAdapter`, type `GENERIC`)

For direct affiliate offers. Configured per network via `postback_config` (5.4).

* Signature:
  * `TOKEN`: `constantTimeEquals(param[signatureParam], secret)` (byte compare of UTF-8).
  * `HMAC_SHA256`: `signatureParam` must be the **last** query parameter; `signed` = `verificationUrl` up to `"&" + signatureParam + "="` (or `"?" + ...` if it is the only param); compare `hmacHex("HmacSHA256", secret, signed)` constant-time.
  * `NONE`: returns `true` only if `network.allowedIps` is non-empty (fail closed; also enforced at network save).
* Parse: `clickId = UUID(param[clickIdParam])` (unparsable → `UNKNOWN_CLICK`), `txn = param[txnIdParam]` (required, ≤ 128), `payout = param[payoutParam]` if configured and present, `currency = param[currencyParam]` if configured.
* Status: `statusParam == null` → approved. Else (case-insensitive) in `approvedValues` → `CREDIT` (`externalTxnId = txn`); in `reversedValues` → `REVERSAL` (`relatedExternalTxnId = txn`); in `pendingValues` → `IGNORE` (`ignoreReason = "network pending"`; we credit only network-approved conversions); otherwise `IGNORE`.
* `dedupKey = txn + ":" + normalizedStatus` (`"approved"` when no status param).

### 7.6 Processing algorithm (`PostbackService.handle`)

MDC for the whole call: `networkCode`, `postbackEventId`, later `userId`, `conversionId`.

1. **Log raw** — `PostbackEventLogger.logReceived(request)` in `REQUIRES_NEW` (committed even if later steps fail): insert `postback_events` with `processing_status = RECEIVED`, raw fields (truncate to 8192), `remote_ip`, `user_agent`. Log INFO without the query string (it contains user IPs only if configured; `hash` is not secret but keep logs short).
2. **Network** — `findByCode(networkCode)`; absent → status `UNKNOWN_NETWORK`, HTTP 404. Postbacks are accepted for **inactive** networks too (`active` controls exposure to users, not revenue we already earned).
3. **IP** — if `allowed_ips` non-empty and `remoteIp` matches none (`org.springframework.security.web.util.matcher.IpAddressMatcher`) → `REJECTED_IP` (`ip_allowed=false`), 403.
4. **Secret** — `NetworkSecretResolver.resolve(secretRef)`; empty and adapter needs one → `CONFIG_ERROR` (log ERROR), 500.
5. **Signature** — invalid → `REJECTED_SIGNATURE` (`signature_valid=false`, log WARN), 403.
6. **Parse** — `InvalidPostbackException` → `INVALID_REQUEST`, 400. `IGNORE` kind → `IGNORED`, 200.
7. **Apply** in one transaction (`TransactionTemplate`, REQUIRED), dispatch on kind:
   * **CREDIT**
     1. Resolve user: BITLABS → `uid` as UUID → `userRepository.existsById`; GENERIC → `clickRepository.findById(clickId)` → user, offer, (log WARN if click older than `attribution-window-days`, still credit). Not found → `UNKNOWN_USER` / `UNKNOWN_CLICK`, 200.
     2. If a conversion with `(network_id, externalTxnId)` exists → `DUPLICATE`, 200.
     3. Payout: parsed payout, else (GENERIC) `offer.payout`; currency: parsed, else `network.payoutCurrency`.
     4. `points = rewardCalculator.rewardPoints(payout, currency, network.platformMargin)`; GENERIC with offer: `points = min(points, offer.rewardPoints)`.
     5. If an `UNMATCHED_REVERSAL` event exists for `(network_id, related_external_txn_id = externalTxnId)` (out-of-order delivery) → insert conversion directly as `REVERSED` with `reversal_reason = "reversed before credit"`, no ledger posting; mark event `APPLIED`.
     6. Else insert conversion (`PENDING`, `cycle 0`, `margin_applied`, `hold_until = now + hold_days`, `offer_name`), `ensureUserAccounts`, post L1 (if `points > 0`).
   * **REVERSAL** — `findByNetworkIdAndExternalTxnIdForUpdate(network, relatedExternalTxnId)`; absent → `UNMATCHED_REVERSAL`, 200. `PENDING` → L3; `APPROVED` → L4; `REVERSED` → `DUPLICATE`, 200.
   * **REINSTATEMENT** — lock conversion; absent → `UNMATCHED_REVERSAL`; `REVERSED` → L5; otherwise `IGNORED` (WARN "reinstatement on non-reversed conversion").
   * Finally set the event `processing_status = APPLIED`, `conversion_id`, `event_kind`, `dedup_key`, txn ids, `processed_at`, and flush. A unique violation on `ux_postback_events_applied_dedup` or `uk_conversions_network_txn` or `uk_points_transactions_idem` rolls the transaction back → caught outside → `DUPLICATE`, 200.
8. **Non-applied outcomes** are written to the event row with `PostbackEventLogger.updateStatus(eventId, status, message, ...)` in `REQUIRES_NEW` after the business transaction has rolled back / not run.
9. Unexpected exception → `INTERNAL_ERROR` (log ERROR with stack), 500 → the provider retries; processing is idempotent.

Account status: conversions are recorded for `BLOCKED`/`DELETED` users too (we were paid); redemption requires `ACTIVE` (8.3).

### 7.7 Response codes

| Outcome | HTTP | Body | Rationale |
|---|---|---|---|
| `APPLIED`, `DUPLICATE`, `IGNORED` | 200 | `OK` | stop retries |
| `UNKNOWN_USER`, `UNKNOWN_CLICK`, `UNMATCHED_REVERSAL` | 200 | `OK` | retrying cannot help; investigate from logs |
| `INVALID_REQUEST` | 400 | `INVALID` | retries give time to fix a template mistake; harmless (idempotent) |
| `REJECTED_IP`, `REJECTED_SIGNATURE` | 403 | `FORBIDDEN` | |
| `UNKNOWN_NETWORK` | 404 | `NOT_FOUND` | |
| `CONFIG_ERROR`, `INTERNAL_ERROR` | 500 | `ERROR` | provider retries after we fix config |
| rate limited | 429 | ErrorResponse JSON + `Retry-After` | |

Both adapters use this table in P0 (the adapter method exists so that a future provider with different expectations can override it).

### 7.8 Hold-release job (`service/conversion/ConversionHoldReleaseJob`)

```java
@Scheduled(cron = "${app.conversions.release-cron}")
@SchedulerLock(name = "conversionHoldRelease", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
public void releaseDueConversions()
```

* Loop up to `release-max-batches-per-run`: `ids = conversionRepository.findDueIds(PENDING, now, PageRequest.of(0, batchSize))` (`select c.id from Conversion c where c.status = :status and c.holdUntil <= :now order by c.holdUntil`). Stop when fewer than `batchSize`.
* Per id, own transaction (`TransactionTemplate`): lock conversion (`PESSIMISTIC_WRITE`) → re-check `PENDING` and `holdUntil <= now` → post L2 (if `rewardPoints > 0`) → `APPROVED`, `approvedAt = now`.
* Per-item failures are logged (ERROR, with `conversionId`) and counted; never thrown out of the job. Idempotent by state check + ledger idempotency key.
* Metrics (Micrometer, via actuator): counters `points.release.success`, `points.release.failure`; gauge `points.release.last_run_epoch_seconds`.

---

## 8. Redemption

### 8.1 Idempotency (`service/idempotency/IdempotencyService`)

Header `X-Idempotency-Key`: required on `POST /api/v1/redemptions`; 8–128 chars, `^[A-Za-z0-9_-]+$` (FE sends a UUID v4). Missing/invalid → 400 `IDEMPOTENCY_KEY_REQUIRED`.

Algorithm for scope `REDEMPTION_CREATE`, fingerprint = hex SHA-256 of `optionId.toString()`:

1. `claim(userId, scope, key, fingerprint)` in `REQUIRES_NEW` (via `TransactionTemplate`):
   `DELETE ... WHERE user_id=? AND scope=? AND idem_key=? AND expires_at < now()` then
   `INSERT ... (status='IN_PROGRESS', expires_at = now + app.idempotency.ttl) ON CONFLICT (user_id, scope, idem_key) DO NOTHING`.
   * inserted → proceed;
   * not inserted → load row: fingerprint differs → 422 `IDEMPOTENCY_KEY_REUSED`; `COMPLETED` → **replay**: return stored `response_status` + deserialized body with header `X-Idempotent-Replayed: true`; `IN_PROGRESS` → 409 `IDEMPOTENCY_IN_PROGRESS`.
2. Business operation + `complete(claimId, status, bodyJson)` in **one** transaction (`complete` is `@Transactional(propagation = MANDATORY)`; the orchestrator runs both inside a `TransactionTemplate`).
3. On any exception from step 2: `release(claimId)` (`REQUIRES_NEW` delete) and rethrow — the client may retry with the same key after fixing the cause.
4. `IdempotencyCleanupJob`: `@Scheduled(cron = "${app.idempotency.cleanup-cron}") @SchedulerLock(name = "idempotencyCleanup")` deletes rows with `expires_at < now()`.

### 8.2 Create (`RedemptionService.create(userId, CreateRedemptionRequest, idemKey)`)

Inside step 2 above:
1. Load option; absent → 404 `REDEMPTION_OPTION_NOT_FOUND`; inactive → 400 `REDEMPTION_OPTION_INACTIVE`.
2. Load user + onboarding: `accountStatus != ACTIVE` → 403 `ACCOUNT_RESTRICTED`; `!phoneVerified` → 403 `PHONE_NOT_VERIFIED`.
3. `cost = option.pointsCost`; `cost < app.redemption.min-points` → 400 `BELOW_MIN_REDEMPTION` (defensive; also enforced on option save).
4. `ensureUserAccounts`, lock AVAILABLE, RESERVED, DEBT (sorted). `debt > 0` → 403 `ACCOUNT_RESTRICTED`. `available < cost` → 400 `INSUFFICIENT_POINTS`.
5. If a `PENDING` redemption exists for the user → 409 `REDEMPTION_LIMIT_EXCEEDED` (DB partial unique index is the backstop; its violation maps to the same code).
6. Insert redemption (`PENDING`, snapshots), post L6, set `reserve_txn_id`. Return `RedemptionDto` with **201**, `Location: /api/v1/redemptions/{id}`.

### 8.3 Admin decisions and user cancel

* Approve `PUT /api/v1/admin/redemptions/{id}/approve` `{voucherCode?, fulfillmentReference?, adminNote?}` — at least one of `voucherCode`/`fulfillmentReference` non-blank (400 `VALIDATION_FAILED` otherwise). Lock redemption; status must be `PENDING` (else 409 `INVALID_REDEMPTION_STATE`); user debt > 0 → 409 `USER_HAS_DEBT`; post L7; set `APPROVED`, `decided_by = CurrentUser.get()`, `decided_at`, `settle_txn_id`, fields. Log INFO (never the voucher code).
* Reject `PUT /api/v1/admin/redemptions/{id}/reject` `{reason}` (required, ≤ 500) — `PENDING` only; post L8; `REJECTED`.
* User cancel `POST /api/v1/redemptions/{id}/cancel` — own redemption (else 404 `REDEMPTION_NOT_FOUND`), `PENDING` only (else 409); post L8; `CANCELLED`.

Voucher codes are stored as plain text in P0 (see Q4); never logged; returned only to the owning user (and admins) when `APPROVED`.

---

## 9. REST API contract

Conventions (existing): prefix `/api/v1`; JWT required except `/api/public/**`; admin endpoints under `/api/v1/admin/**` with class-level `@PreAuthorize("hasRole('ADMIN')")`; Jackson ISO-8601 for `Instant` (e.g. `"2026-12-02T20:11:38.123456Z"`); BigDecimal as JSON numbers; points as JSON integers; nullable fields are present with `null` (not omitted); errors use `ErrorResponse`.

### 9.1 Shared shapes

```json
// ErrorResponse (existing; timestamp is LocalDateTime without zone — FE must not parse it)
{ "timestamp": "2026-12-02T22:11:38.123", "status": 400, "error": "INSUFFICIENT_POINTS",
  "message": "Not enough available points", "path": "/api/v1/redemptions" }

// Page<T> (VIA_DTO)
{ "content": [ ... ], "page": { "size": 20, "number": 0, "totalElements": 57, "totalPages": 3 } }
```

Paged endpoints accept `page` (0-based), `size` (default 20, max 100), `sort` (`field,asc|desc`); default sort per endpoint is given below. An unknown sort property → 400 `INVALID_PARAMETER`.

### 9.2 Endpoints

#### User — offers, offerwall

| Method | Path | Rate limit | Request | Success | Errors |
|---|---|---|---|---|---|
| GET | `/api/v1/offers` | read | `?page&size` (default sort `sortOrder,asc` then `createdAt,desc`) | 200 `Page<OfferDto>` | — |
| POST | `/api/v1/offers/{offerId}/click` | click | no body | 201 `OfferClickResponse` | 404 `OFFER_NOT_FOUND`, 400 `OFFER_NOT_AVAILABLE` (inactive offer/network or geo mismatch), 400 `INVALID_PARAMETER` (bad UUID) |
| GET | `/api/v1/offerwall/providers` | read | — | 200 `OfferwallProviderDto[]` (empty when none enabled) | — |
| GET | `/api/v1/offerwall/{provider}` | offerwall | — | 200 `OfferwallUrlResponse` | 404 `OFFERWALL_UNAVAILABLE` (unknown/disabled/no token) |

Offer list filter: `offer.active AND network.active AND (cardinality(country_codes) = 0 OR :country = ANY(country_codes))`, where `:country` = `user_profiles.country` (upper-case); if the user has no country only offers with empty `country_codes` are listed. Native query with JOIN to networks (no N+1).

```json
// OfferDto (never contains tracking URL or payout)
{ "id": "uuid", "networkCode": "admitad", "title": "string", "description": "string|null",
  "imageUrl": "string|null", "rewardPoints": 1500, "countryCodes": ["UA"] }

// OfferClickResponse
{ "clickId": "uuid", "redirectUrl": "https://track.example.com/c?sub=3f2c...-uuid" }

// OfferwallProviderDto
{ "provider": "bitlabs", "name": "BitLabs" }

// OfferwallUrlResponse
{ "provider": "bitlabs", "url": "https://web.bitlabs.ai/?uid=<userUuid>&token=<appToken>&theme=DARK" }
```

Click creation: `clickId = UUID.randomUUID()`, `redirectUrl = template.replace("{click_id}", URLEncoder.encode(clickId.toString(), UTF_8))`, store `ip_hash = hmacHex("HmacSHA256", pepper, remoteIp)` (null if pepper blank), `user_agent` (truncate 512), `country_code`. Log INFO `click created userId offerId clickId`.

#### User — points

| Method | Path | Rate limit | Success |
|---|---|---|---|
| GET | `/api/v1/points/balance` | read | 200 `PointsBalanceDto` |
| GET | `/api/v1/points/ledger` | read | 200 `Page<LedgerEntryDto>` (default sort `createdAt,desc`) |
| GET | `/api/v1/points/conversions` | read | 200 `Page<ConversionDto>` (default sort `createdAt,desc`) |

```json
// PointsBalanceDto
{ "pending": 2100, "available": 5600, "reserved": 0, "debt": 0, "minRedemptionPoints": 5000 }

// LedgerEntryDto (only entries on the caller's own accounts)
{ "id": "uuid", "transactionId": "uuid", "transactionType": "CONVERSION_RELEASE",
  "accountType": "AVAILABLE",            // PENDING | AVAILABLE | REDEEM_RESERVED | DEBT
  "amount": 700, "balanceAfter": 5600,
  "referenceType": "CONVERSION",         // CONVERSION | REDEMPTION
  "referenceId": "uuid", "description": "string|null", "createdAt": "2026-12-02T20:11:38Z" }

// ConversionDto (no payout, no margin)
{ "id": "uuid", "networkCode": "bitlabs", "networkName": "BitLabs", "offerTitle": "string|null",
  "rewardPoints": 700, "status": "PENDING",              // PENDING | APPROVED | REVERSED
  "holdUntil": "2027-01-01T20:11:38Z", "createdAt": "2026-12-02T20:11:38Z",
  "approvedAt": null, "reversedAt": null }
```

`offerTitle` = `offer.title` if linked, else `conversion.offer_name`.

#### User — redemption

| Method | Path | Rate limit | Request | Success | Errors |
|---|---|---|---|---|---|
| GET | `/api/v1/redemption-options` | read | — | 200 `RedemptionOptionDto[]` (active only, sort `sortOrder,pointsCost`) | — |
| POST | `/api/v1/redemptions` | redemption | header `X-Idempotency-Key`; body `CreateRedemptionRequest` | 201 `RedemptionDto` (+`Location`); replay: stored status + `X-Idempotent-Replayed: true` | 400 `IDEMPOTENCY_KEY_REQUIRED`, 400 `VALIDATION_FAILED`, 404 `REDEMPTION_OPTION_NOT_FOUND`, 400 `REDEMPTION_OPTION_INACTIVE`, 400 `BELOW_MIN_REDEMPTION`, 400 `INSUFFICIENT_POINTS`, 403 `PHONE_NOT_VERIFIED`, 403 `ACCOUNT_RESTRICTED`, 409 `REDEMPTION_LIMIT_EXCEEDED`, 409 `IDEMPOTENCY_IN_PROGRESS`, 422 `IDEMPOTENCY_KEY_REUSED`, 429 `RATE_LIMITED` |
| GET | `/api/v1/redemptions` | read | `?page&size` (default `createdAt,desc`) | 200 `Page<RedemptionDto>` | — |
| POST | `/api/v1/redemptions/{id}/cancel` | redemption | — | 200 `RedemptionDto` | 404 `REDEMPTION_NOT_FOUND`, 409 `INVALID_REDEMPTION_STATE` |

```json
// RedemptionOptionDto
{ "id": "uuid", "code": "GIFT_CARD_UAH_500", "title": "string", "description": "string|null",
  "pointsCost": 13000, "faceValue": 500.00, "faceCurrency": "UAH", "imageUrl": "string|null" }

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

#### Admin (`hasRole('ADMIN')`; 401 without JWT, 403 for non-admin)

| Method | Path | Request | Success | Errors |
|---|---|---|---|---|
| GET | `/api/v1/admin/networks` | — | 200 `AdminNetworkDto[]` (sort by code) | |
| POST | `/api/v1/admin/networks` | `CreateNetworkRequest` | 201 `AdminNetworkDto` | 400 `VALIDATION_FAILED`, 409 `NETWORK_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/networks/{id}` | `UpdateNetworkRequest` | 200 `AdminNetworkDto` | 404 `NETWORK_NOT_FOUND`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/offers` | `?networkId&page&size` (default `createdAt,desc`) | 200 `Page<AdminOfferDto>` | |
| POST | `/api/v1/admin/offers` | `CreateOfferRequest` | 201 `AdminOfferDto` | 404 `NETWORK_NOT_FOUND`, 400 `NETWORK_NOT_SUPPORTED` (non-GENERIC network), 400 `VALIDATION_FAILED`, 409 `OFFER_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/offers/{id}` | `UpdateOfferRequest` | 200 `AdminOfferDto` | 404 `OFFER_NOT_FOUND`, 400 `VALIDATION_FAILED` |
| GET | `/api/v1/admin/redemption-options` | — | 200 `AdminRedemptionOptionDto[]` (all) | |
| POST | `/api/v1/admin/redemption-options` | `UpsertRedemptionOptionRequest` | 201 `AdminRedemptionOptionDto` | 400 `VALIDATION_FAILED`, 400 `BELOW_MIN_REDEMPTION`, 409 `REDEMPTION_OPTION_ALREADY_EXISTS` |
| PUT | `/api/v1/admin/redemption-options/{id}` | `UpsertRedemptionOptionRequest` (code immutable: must equal existing) | 200 | 404 `REDEMPTION_OPTION_NOT_FOUND` |
| GET | `/api/v1/admin/redemptions` | `?status&page&size` (default `createdAt,asc`) | 200 `Page<AdminRedemptionDto>` | |
| GET | `/api/v1/admin/redemptions/{id}` | — | 200 `AdminRedemptionDto` | 404 `REDEMPTION_NOT_FOUND` |
| PUT | `/api/v1/admin/redemptions/{id}/approve` | `ApproveRedemptionRequest` | 200 `AdminRedemptionDto` | 404, 409 `INVALID_REDEMPTION_STATE`, 409 `USER_HAS_DEBT`, 400 `VALIDATION_FAILED` |
| PUT | `/api/v1/admin/redemptions/{id}/reject` | `RejectRedemptionRequest` | 200 `AdminRedemptionDto` | 404, 409 `INVALID_REDEMPTION_STATE` |
| GET | `/api/v1/admin/conversions` | `?status&userId&networkId&page&size` (default `createdAt,desc`) | 200 `Page<AdminConversionDto>` | |
| GET | `/api/v1/admin/postbacks` | `?status&networkCode&page&size` (default `receivedAt,desc`) | 200 `Page<PostbackEventDto>` | |

```json
// AdminNetworkDto
{ "id": "uuid", "code": "bitlabs", "name": "BitLabs", "adapterType": "BITLABS",     // BITLABS | GENERIC
  "secretRef": "bitlabs", "secretConfigured": true,
  "allowedIps": ["20.76.54.40/29", "18.199.243.90"], "payoutCurrency": "USD",
  "platformMargin": 0.3, "holdDays": 30, "active": true,
  "postbackConfig": null,                                                          // GenericPostbackConfig | null
  "postbackUrl": "https://api.example.com/api/public/postback/bitlabs",
  "createdAt": "...", "modifiedAt": "..." }

// CreateNetworkRequest
{ "code": "admitad", "name": "Admitad", "adapterType": "GENERIC", "secretRef": "admitad",
  "allowedIps": [], "payoutCurrency": "USD", "platformMargin": 0.3, "holdDays": 7, "active": true,
  "postbackConfig": { ...GenericPostbackConfig... } }

// UpdateNetworkRequest — same as Create without "code" and "adapterType" (both immutable)
```

Network validation: `code`/`secretRef` `^[a-z0-9]{2,32}$`; `name` 1–120; `payoutCurrency` must be a key of `app.points.points-per-unit`; `platformMargin` within `[min-margin, max-margin]`; `holdDays` within `[min-hold-days, 180]`; each `allowedIps` entry parses with `new IpAddressMatcher(entry)`; GENERIC requires `postbackConfig` (validated as in 5.4), BITLABS requires it null; `signatureMode = NONE` requires non-empty `allowedIps`. Margin/hold changes apply to future conversions only (snapshotted on the conversion).

```json
// AdminOfferDto
{ "id": "uuid", "networkId": "uuid", "networkCode": "admitad", "externalId": "string",
  "title": "string", "description": "string|null", "imageUrl": "string|null",
  "trackingUrlTemplate": "https://.../?subid={click_id}", "payout": 2.5, "payoutCurrency": "USD",
  "rewardPoints": 1750, "maxRewardPoints": 1750, "countryCodes": ["UA"], "active": true, "sortOrder": 0,
  "createdAt": "...", "modifiedAt": "..." }

// CreateOfferRequest
{ "networkId": "uuid", "externalId": "string", "title": "string", "description": "string|null",
  "imageUrl": "string|null", "trackingUrlTemplate": "string", "payout": 2.5, "rewardPoints": 1750,
  "countryCodes": ["UA"], "active": true, "sortOrder": 0 }

// UpdateOfferRequest — same as Create without "networkId" and "externalId"
```

Offer validation: `trackingUrlTemplate` starts with `https://`, contains `{click_id}`, ≤ 2048; `payout > 0` (scale ≤ 4); `rewardPoints >= 1` and `<= maxRewardPoints` where `maxRewardPoints = rewardCalculator.rewardPoints(payout, network.payoutCurrency, network.platformMargin)`; `countryCodes` each `^[A-Z]{2}$`; `imageUrl` null or `https://...` ≤ 500.

```json
// AdminRedemptionOptionDto = RedemptionOptionDto + { "active": true, "sortOrder": 0, "createdAt": "...", "modifiedAt": "..." }

// UpsertRedemptionOptionRequest
{ "code": "GIFT_CARD_UAH_500", "title": "string", "description": "string|null", "pointsCost": 13000,
  "faceValue": 500.00, "faceCurrency": "UAH", "imageUrl": "string|null", "active": true, "sortOrder": 0 }

// AdminRedemptionDto = RedemptionDto + {
  "userId": "uuid", "userEmail": "string|null", "userPhone": "string|null", "phoneVerified": true,
  "adminNote": "string|null", "decidedBy": "uuid|null",
  "userStats": { "accountCreatedAt": "...", "approvedConversions": 12, "reversedConversions": 1,
                 "pendingPoints": 2100, "availablePoints": 5600, "debtPoints": 0, "lifetimeCreditedPoints": 21000 } }

// ApproveRedemptionRequest
{ "voucherCode": "string|null", "fulfillmentReference": "string|null", "adminNote": "string|null" }
// RejectRedemptionRequest
{ "reason": "string" }

// AdminConversionDto
{ "id": "uuid", "networkCode": "bitlabs", "userId": "uuid", "offerId": "uuid|null", "clickId": "uuid|null",
  "externalTxnId": "string", "offerName": "string|null", "payoutAmount": 1.0, "payoutCurrency": "USD",
  "marginApplied": 0.3, "rewardPoints": 700, "status": "PENDING", "cycle": 0, "holdUntil": "...",
  "createdAt": "...", "approvedAt": null, "reversedAt": null, "reversalReason": null,
  "clawbackPoints": 0, "debtPoints": 0 }

// PostbackEventDto
{ "id": "uuid", "networkCode": "bitlabs", "receivedAt": "...", "remoteIp": "18.199.243.90", "httpMethod": "GET",
  "rawQuery": "string|null", "signatureValid": true, "ipAllowed": true, "eventKind": "CREDIT",
  "dedupKey": "string|null", "externalTxnId": "string|null", "relatedExternalTxnId": "string|null",
  "processingStatus": "APPLIED", "errorMessage": "string|null", "conversionId": "uuid|null", "processedAt": "..." }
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
| `InvalidRequestException(String message)` — cross-field/business validation (network config, offer limits, approve needs code or reference, margin/hold bounds) | 400 | `VALIDATION_FAILED` |
| `OfferNotFoundException` | 404 | `OFFER_NOT_FOUND` |
| `OfferNotAvailableException` | 400 | `OFFER_NOT_AVAILABLE` |
| `OfferAlreadyExistsException` | 409 | `OFFER_ALREADY_EXISTS` |
| `NetworkNotFoundException` | 404 | `NETWORK_NOT_FOUND` |
| `NetworkAlreadyExistsException` | 409 | `NETWORK_ALREADY_EXISTS` |
| `NetworkNotSupportedException` | 400 | `NETWORK_NOT_SUPPORTED` |
| `OfferwallUnavailableException` | 404 | `OFFERWALL_UNAVAILABLE` |
| `InsufficientPointsException` | 400 | `INSUFFICIENT_POINTS` |
| `BelowMinRedemptionException` | 400 | `BELOW_MIN_REDEMPTION` |
| `RedemptionOptionNotFoundException` | 404 | `REDEMPTION_OPTION_NOT_FOUND` |
| `RedemptionOptionInactiveException` | 400 | `REDEMPTION_OPTION_INACTIVE` |
| `RedemptionOptionAlreadyExistsException` | 409 | `REDEMPTION_OPTION_ALREADY_EXISTS` |
| `RedemptionNotFoundException` | 404 | `REDEMPTION_NOT_FOUND` |
| `InvalidRedemptionStateException` | 409 | `INVALID_REDEMPTION_STATE` |
| `RedemptionLimitExceededException` | 409 | `REDEMPTION_LIMIT_EXCEEDED` |
| `UserHasDebtException` | 409 | `USER_HAS_DEBT` |
| `PhoneNotVerifiedException` | 403 | `PHONE_NOT_VERIFIED` |
| `AccountRestrictedException` | 403 | `ACCOUNT_RESTRICTED` |
| `IdempotencyKeyRequiredException` | 400 | `IDEMPOTENCY_KEY_REQUIRED` |
| `IdempotencyKeyReusedException` | 422 | `IDEMPOTENCY_KEY_REUSED` |
| `IdempotencyRequestInProgressException` | 409 | `IDEMPOTENCY_IN_PROGRESS` |
| `RateLimitExceededException(long retryAfterSeconds)` | 429 | `RATE_LIMITED` |
| `LedgerInvariantViolationException` | 500 | `INTERNAL_ERROR` (message generic to client, details logged) |
| `DuplicateLedgerTransactionException` | 409 | `DUPLICATE_OPERATION` (internal; postback flow maps to DUPLICATE) |
| `CurrencyNotConfiguredException` | 500 | `INTERNAL_ERROR` |
| `InvalidPostbackException` | — | never reaches the handler (postback flow) |

Additional handlers in `GlobalExceptionHandler` (Spring picks the most specific exception type, so these win over the existing generic `RuntimeException` handler; `AuthenticationException` mostly occurs in filters and is listed for completeness):

| Exception | HTTP | `error` |
|---|---|---|
| `org.springframework.security.access.AccessDeniedException` | 403 | `FORBIDDEN` |
| `org.springframework.security.core.AuthenticationException` | 401 | `UNAUTHORIZED` |
| `MethodArgumentTypeMismatchException`, `MissingServletRequestParameterException`, `HttpMessageNotReadableException`, `org.springframework.data.mapping.PropertyReferenceException` | 400 | `INVALID_PARAMETER` |
| `MissingRequestHeaderException` for `X-Idempotency-Key` | 400 | `IDEMPOTENCY_KEY_REQUIRED` |
| `MethodArgumentNotValidException` (existing) | 400 | change `error` to `VALIDATION_FAILED` (message format unchanged) |

---

## 10. Backend package / class list

Legend: **N** new, **M** modified. Package root `com.game.lottery`.

### BE-1

| Path | N/M | Notes |
|---|---|---|
| `build.gradle.kts` | M | actuator, shedlock ×2, bucket4j (4.4) |
| `src/main/resources/application.yml` | M | 4.3 |
| `.env.example`, `docker-compose.yml` | M | new env vars |
| `config/SecurityConfig` | M | `@EnableMethodSecurity`, matchers, exposed headers |
| `config/CorsConfig` | M | exposedHeaders, idempotency header |
| `config/LegacyFeatureProperties` | N | `app.features.legacy` |
| `config/PointsProperties` | N | `app.points` (`Map<String,Long> pointsPerUnit`, `BigDecimal minMargin`, `maxMargin`, `int minHoldDays`) |
| `config/NetworksProperties` | N | `app.networks` (`String publicBaseUrl`, `Map<String,String> secrets`) |
| `config/OfferwallProperties` | N | `app.offerwall.bitlabs.*` |
| `config/ClicksProperties` | N | `app.clicks` |
| `config/ConversionsProperties` | N | `app.conversions` |
| `config/RedemptionProperties` | N | `app.redemption` |
| `config/IdempotencyProperties` | N | `app.idempotency` (`Duration ttl`, `String cleanupCron`) |
| `config/RateLimitProperties` | N | `app.rate-limit` (`boolean enabled`, `Map<String, Policy> policies`; `Policy(long capacity, Duration refillPeriod, KeyType key)`; `KeyType {USER, IP}`) |
| `config/ClockConfig` | N | |
| `config/SchedulingConfig` | N | ShedLock |
| `security/UserProvisioningFilter` | M | logging |
| `service/BankSimulationService` | M | conditional bean |
| `service/WalletService` | M | flags |
| `service/CompetitionService` | M | flags |
| `service/GamificationService` | M | 4.6 |
| `repository/UserTaskProgressRepository` | M | lock query |
| `repository/UserProfileRepository` | N | lock query |
| `enums/*` (5.9) | N | 10 enums |
| `model/AdvertiserNetwork`, `Offer`, `Click`, `Conversion`, `PostbackEvent`, `PointsAccount`, `PointsTransaction` (`@Immutable`), `PointsLedgerEntry` (`@Immutable`), `RedemptionOption`, `RedemptionRequest`, `IdempotencyKey`, `GenericPostbackConfig` (record) | N | |
| `repository/AdvertiserNetworkRepository`, `OfferRepository`, `ClickRepository`, `ConversionRepository`, `PostbackEventRepository`, `PointsAccountRepository`, `PointsTransactionRepository`, `PointsLedgerEntryRepository`, `RedemptionOptionRepository`, `RedemptionRequestRepository`, `IdempotencyKeyRepository` | N | |
| `db/changelog/changeset/018…024`, `db.changelog-master.yml` | N/M | section 5 |
| `service/ledger/SystemAccounts`, `LedgerLeg`, `LedgerPosting`, `LedgerService` (+`impl`), `PointsAccountService`, `RewardCalculator`, `ConversionLedgerOps`, `RedemptionLedgerOps`, `PointsQueryService`, `LedgerIntegrityChecker`, `LedgerIntegrityJob` | N | section 6 |
| `dto/points/PointsBalanceDto`, `LedgerEntryDto` (records) | N | |
| `mapper/LedgerEntryMapper` | N | MapStruct, maps account type `USER_X → X` |
| `controller/PointsController` | N | `GET /api/v1/points/balance`, `GET /api/v1/points/ledger` |
| `exception/ApiException` + all exceptions in 9.3, `GlobalExceptionHandler` | N/M | |
| `security/ratelimit/RateLimited` (annotation `String value()` = policy), `RateLimiterRegistry`, `RateLimitInterceptor`, `config/WebMvcConfig` | N | 10.3 (built in BE-1 so BE-2 only annotates) |

### BE-2

| Path | N/M | Notes |
|---|---|---|
| `service/network/NetworkSecretResolver`, `NetworkAdminService` | N | |
| `service/offer/OfferService`, `OfferAdminService`, `ClickService`, `TrackingUrlBuilder` | N | |
| `service/offerwall/OfferwallService`, `BitLabsOfferwallUrlBuilder` | N | |
| `service/postback/PostbackService`, `PostbackEventLogger`, `HmacUtils`, `IpAllowlist` | N | |
| `service/postback/adapter/PostbackAdapter`, `PostbackRequest`, `ParsedPostback`, `PostbackOutcome`, `InvalidPostbackException`, `PostbackAdapterRegistry`, `BitLabsPostbackAdapter`, `GenericPostbackAdapter` | N | |
| `service/conversion/ConversionService` (credit/reversal/reinstate), `ConversionHoldReleaseJob`, `ConversionQueryService` | N | |
| `service/redemption/RedemptionService`, `RedemptionAdminService`, `RedemptionOptionService` | N | |
| `service/idempotency/IdempotencyService`, `IdempotencyCleanupJob` | N | |
| `dto/offer/*`, `dto/offerwall/*`, `dto/points/ConversionDto`, `dto/redemption/*`, `dto/admin/*` (records, names exactly as in 9.2) | N | |
| `mapper/OfferMapper`, `NetworkMapper`, `ConversionMapper`, `RedemptionMapper`, `RedemptionOptionMapper`, `PostbackEventMapper` | N | MapStruct |
| `controller/OfferController`, `OfferwallController`, `RedemptionController` (also serves `/api/v1/redemption-options`), `PostbackController`, `AdminNetworkController`, `AdminOfferController`, `AdminRedemptionController`, `AdminRedemptionOptionController`, `AdminConversionController` (conversions + postbacks) | N | |
| `controller/PointsController` | M | add `GET /api/v1/points/conversions` |

### 10.3 Rate limiting design

* `@RateLimited("click")` on controller methods; `RateLimitInterceptor implements HandlerInterceptor` (registered for `/api/**` in `WebMvcConfig`) reads the annotation from the `HandlerMethod`.
* Key: `policy + ":" + (KeyType.USER ? CurrentUser.get() (fallback IP) : request.getRemoteAddr())`.
* `RateLimiterRegistry`: Caffeine `Cache<String, Bucket>` (`maximumSize 100_000`, `expireAfterAccess 10 min`); bucket = `Bucket.builder().addLimit(limit -> limit.capacity(c).refillGreedy(c, period)).build()`.
* `bucket.tryConsumeAndReturnRemaining(1)`; when not consumed → throw `RateLimitExceededException(ceil(nanosToWaitForRefill / 1e9))` → 429 JSON + `Retry-After`.
* `app.rate-limit.enabled=false` disables (tests). Per-instance only (documented limitation).
* Annotate: offers list/offerwall providers/points GETs/redemption GETs/options → `read`; click → `click`; offerwall URL → `offerwall`; redemption create/cancel → `redemption`; postback → `postback`.

---

## 11. Frontend

### 11.1 Constraints

* React 19, TS strict, `erasableSyntaxOnly` (**no `enum`, no parameter properties**), `verbatimModuleSyntax` (`import type`).
* New code uses **Tailwind classes** (no new inline style objects), `t()` for every user-facing string, components < 200 lines, `useCallback` for handlers passed down, loading + error states everywhere, no `alert()`/`window.confirm()` in new code (use `Modal`), no `console.*`.
* Reuse `components/ui` (`Button`, `Card`, `Modal`, `Input`, `Select`, `Badge`, `Skeleton`, `LoadingSpinner`, `ToastContainer` + `useToast`).
* Points are integers: format with `Intl.NumberFormat(locale)`; locale map `en → en-US`, `ru → ru-RU`, `ua → uk-UA`. Dates with `Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' })` in the browser's time zone. `faceValue` with `Intl.NumberFormat(locale, { style: 'currency', currency: faceCurrency })`.

### 11.2 Feature flag

`src/config/features.ts`:

```ts
export const features = {
    legacyMoney: import.meta.env.VITE_FEATURE_LEGACY_MONEY === 'true',
} as const;
```

Default (unset) = `false` → lotteries, competitions, wallet deposit/withdraw/payment methods, dashboard draws/tickets are hidden and their routes redirect.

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
export type ConversionStatus = 'PENDING' | 'APPROVED' | 'REVERSED';
export interface PointsBalanceDto { pending: number; available: number; reserved: number; debt: number; minRedemptionPoints: number; }
export interface LedgerEntryDto { id: string; transactionId: string; transactionType: LedgerTransactionType;
    accountType: PointsAccountType; amount: number; balanceAfter: number; referenceType: LedgerReferenceType;
    referenceId: string; description: string | null; createdAt: string; }
export interface ConversionDto { id: string; networkCode: string; networkName: string; offerTitle: string | null;
    rewardPoints: number; status: ConversionStatus; holdUntil: string; createdAt: string;
    approvedAt: string | null; reversedAt: string | null; }
```

`src/types/redemption.ts`

```ts
export type RedemptionStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';
export interface RedemptionOptionDto { id: string; code: string; title: string; description: string | null;
    pointsCost: number; faceValue: number; faceCurrency: string; imageUrl: string | null; }
export interface CreateRedemptionRequest { optionId: string; }
export interface RedemptionDto { id: string; optionId: string; optionCode: string; optionTitle: string;
    pointsCost: number; faceValue: number; faceCurrency: string; status: RedemptionStatus;
    voucherCode: string | null; fulfillmentReference: string | null; rejectionReason: string | null;
    createdAt: string; decidedAt: string | null; }
```

`src/types/admin.ts`

```ts
export type NetworkAdapterType = 'BITLABS' | 'GENERIC';
export type GenericSignatureMode = 'NONE' | 'TOKEN' | 'HMAC_SHA256';
export interface GenericPostbackConfig { clickIdParam: string; txnIdParam: string; payoutParam: string | null;
    currencyParam: string | null; statusParam: string | null; approvedValues: string[]; pendingValues: string[];
    reversedValues: string[]; signatureMode: GenericSignatureMode; signatureParam: string | null; }
export interface AdminNetworkDto { id: string; code: string; name: string; adapterType: NetworkAdapterType;
    secretRef: string; secretConfigured: boolean; allowedIps: string[]; payoutCurrency: string;
    platformMargin: number; holdDays: number; active: boolean; postbackConfig: GenericPostbackConfig | null;
    postbackUrl: string; createdAt: string; modifiedAt: string; }
export interface CreateNetworkRequest { code: string; name: string; adapterType: NetworkAdapterType; secretRef: string;
    allowedIps: string[]; payoutCurrency: string; platformMargin: number; holdDays: number; active: boolean;
    postbackConfig: GenericPostbackConfig | null; }
export type UpdateNetworkRequest = Omit<CreateNetworkRequest, 'code' | 'adapterType'>;
export interface AdminOfferDto { id: string; networkId: string; networkCode: string; externalId: string; title: string;
    description: string | null; imageUrl: string | null; trackingUrlTemplate: string; payout: number;
    payoutCurrency: string; rewardPoints: number; maxRewardPoints: number; countryCodes: string[];
    active: boolean; sortOrder: number; createdAt: string; modifiedAt: string; }
export interface CreateOfferRequest { networkId: string; externalId: string; title: string; description: string | null;
    imageUrl: string | null; trackingUrlTemplate: string; payout: number; rewardPoints: number;
    countryCodes: string[]; active: boolean; sortOrder: number; }
export type UpdateOfferRequest = Omit<CreateOfferRequest, 'networkId' | 'externalId'>;
export interface AdminRedemptionOptionDto extends RedemptionOptionDto { active: boolean; sortOrder: number;
    createdAt: string; modifiedAt: string; }
export interface UpsertRedemptionOptionRequest { code: string; title: string; description: string | null;
    pointsCost: number; faceValue: number; faceCurrency: string; imageUrl: string | null; active: boolean; sortOrder: number; }
export interface AdminUserStats { accountCreatedAt: string; approvedConversions: number; reversedConversions: number;
    pendingPoints: number; availablePoints: number; debtPoints: number; lifetimeCreditedPoints: number; }
export interface AdminRedemptionDto extends RedemptionDto { userId: string; userEmail: string | null;
    userPhone: string | null; phoneVerified: boolean; adminNote: string | null; decidedBy: string | null;
    userStats: AdminUserStats; }
export interface ApproveRedemptionRequest { voucherCode: string | null; fulfillmentReference: string | null; adminNote: string | null; }
export interface RejectRedemptionRequest { reason: string; }
```

(`admin.ts` imports `RedemptionOptionDto`/`RedemptionDto` with `import type`.)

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
* `src/utils/apiErrorMessage.ts`: `getApiErrorMessage(err: unknown, t: TFunction): string` → `ApiError` with `code` and `i18n.exists('errors.codes.' + code)` → translated; `RATE_LIMITED` → `t('errors.codes.RATE_LIMITED', { seconds })`; else `t('errors.unexpected')`.
* `src/utils/idempotency.ts`: `export const newIdempotencyKey = (): string => crypto.randomUUID();`
* `src/utils/format.ts`: `formatPoints(n, lang)`, `formatDateTime(iso, lang)`, `formatMoney(value, currency, lang)`.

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
get(id: string): Promise<AdminRedemptionDto>
approve(id: string, req: ApproveRedemptionRequest): Promise<AdminRedemptionDto>    // PUT
reject(id: string, req: RejectRedemptionRequest): Promise<AdminRedemptionDto>      // PUT
// src/api/adminRedemptionOptionService.ts
list(): Promise<AdminRedemptionOptionDto[]>; create(req: UpsertRedemptionOptionRequest): Promise<AdminRedemptionOptionDto>
update(id: string, req: UpsertRedemptionOptionRequest): Promise<AdminRedemptionOptionDto>
```

### 11.5 Routes (`App.tsx`)

All protected routes keep the existing pattern (`keycloak.authenticated ? <ErrorBoundary>...</ErrorBoundary> : <Navigate to="/" />`). Admin pages are `React.lazy` + `Suspense` (fallback `LoadingSpinner`) and wrapped in a new `components/AdminRoute.tsx` (`useAuth().isAdmin` else `<Navigate to="/" replace />`).

| Path | Element | Notes |
|---|---|---|
| `/` | `DashboardPage` (modified) | |
| `/offers` | `OffersPage` | new |
| `/offerwall` | `OfferwallPage` | new |
| `/points` | `PointsPage` | new |
| `/redeem` | `RedeemPage` | new |
| `/tasks`, `/profile`, `/status`, `/login` | unchanged | |
| `/wallet` | `legacyMoney ? WalletPage : <Navigate to="/points" replace />` | |
| `/lotteries`, `/competitions`, `/competitions/:id` | `legacyMoney ? (existing) : <Navigate to="/offers" replace />` | |
| `/admin` | `<Navigate to="/admin/redemptions" replace />` | admin |
| `/admin/networks` | `AdminNetworksPage` | admin |
| `/admin/offers` | `AdminOffersPage` | admin |
| `/admin/redemptions` | `AdminRedemptionsPage` | admin |
| `/admin/redemption-options` | `AdminRedemptionOptionsPage` | admin |

### 11.6 Pages and components

Navigation (`components/Navbar.tsx`, modify): links (i18n `nav.*`): Home `/`, Offers `/offers`, Offerwall `/offerwall` (only if `getProviders()` returns ≥ 1; fetch once on mount, hide on error), Tasks `/tasks`, Points `/points`, Redeem `/redeem`, Profile `/profile`, Admin `/admin` (only `isAdmin`). Lotteries/Competitions/Wallet links only when `features.legacyMoney`. Convert the touched parts to Tailwind; the logout/login buttons use `t('navbar.logout')` (existing key).

| Page / component | Behaviour |
|---|---|
| `pages/OffersPage.tsx` + `components/offers/OfferCard.tsx`, `OfferList.tsx` | Paged grid (20/page, `components/common/Pagination.tsx`). Card: image (with `alt`), title, description, `t('offers.reward', { points })`, button `t('offers.start')`. **Click flow (popup-safe):** synchronously `const popup = window.open('about:blank', '_blank')` in the click handler, then `await offerService.clickOffer(id)`; on success `popup.opener = null; popup.location.href = redirectUrl`; on error `popup?.close()` + toast `getApiErrorMessage`. If `popup` is null (blocked) fall back to rendering an anchor `<a href={redirectUrl} target="_blank" rel="noopener noreferrer">` in a toast/modal. Disable the button while pending. Empty state `t('offers.empty')`. |
| `pages/OfferwallPage.tsx` + `components/offerwall/OfferwallFrame.tsx` | Calls `getProviders()`, uses the first provider (P0: `bitlabs`), then `getOfferwallUrl(provider)`. Renders `<iframe src={url} title={t('offerwall.iframeTitle')} className="w-full h-[80vh] rounded-xl border-0 bg-white" allow="clipboard-write" />` (no `sandbox` in P0 — BitLabs opens offers in new tabs; revisit). Above it show the static text `t('offerwall.pendingInfo')` (hold days are not exposed by the API). Loading skeleton; `OFFERWALL_UNAVAILABLE` → friendly empty state. Do not cache the URL across users. |
| `pages/PointsPage.tsx` + `components/points/PointsBalanceCard.tsx`, `DebtNotice.tsx`, `ConversionList.tsx`, `LedgerHistory.tsx` | Balance card: three tiles Pending / Available / Reserved (+ hint "available after hold"). `debt > 0` → `DebtNotice` (warning). Tabs (buttons with `aria-pressed`): Activity (conversions, status `Badge`: PENDING=warning with "available on {holdUntil}", APPROVED=success, REVERSED=error) and History (ledger entries: `t('points.txType.' + transactionType)`, account badge `t('points.account.' + accountType)`, signed amount green/red, `balanceAfter`, description, date). Both paged. Button "Redeem" → `/redeem`. |
| `pages/RedeemPage.tsx` + `components/redemption/RedemptionOptionCard.tsx`, `RedeemConfirmModal.tsx`, `MyRedemptionsList.tsx`, `PhoneVerificationNotice.tsx` | Loads balance, options, `userService.getProfile()` (for `onboardingStatus.phoneVerified`), my redemptions. Option card disabled when `available < pointsCost`, `debt > 0`, phone not verified, or a `PENDING` redemption exists (with the reason text). Not verified → `PhoneVerificationNotice` with link to `/profile`. Confirm modal shows cost and remaining balance. **Idempotency:** generate `newIdempotencyKey()` when the modal opens (stored in state); reuse it for every retry of that submission; reset after success or when the modal closes. Submit disabled while pending. On success: toast, refresh balance + list. Errors via `getApiErrorMessage` inline in the modal (`role="alert"`). My redemptions: status badge, cost, face value, date; `APPROVED` shows voucher code (monospace, copy button with `aria-label`) and/or reference; `REJECTED` shows reason; `PENDING` has "Cancel" (confirmation via `Modal`). |
| `pages/DashboardPage.tsx` (modify) | When `!legacyMoney`: do not call `dashboardService` (endpoints don't exist); stats row = Available points, Pending points, Reputation (from `/users/me`); replace `UpcomingDraws`/`RecentActivity` with a "Recent points activity" card (`pointsService.getLedger(0, 5)`); `QuickActions` (modify) buttons Offers / Offerwall / Tasks with i18n. Legacy layout unchanged when the flag is on. |
| `components/admin/AdminNav.tsx` | Tab links: Redemptions, Redemption options, Networks, Offers. |
| `pages/admin/AdminRedemptionsPage.tsx` + `components/admin/RedemptionReviewTable.tsx`, `ApproveRedemptionModal.tsx`, `RejectRedemptionModal.tsx` | Status filter (default PENDING, oldest first). Row: date, user email/phone (+verified badge), option, cost, user stats (approved/reversed conversions, debt highlighted red). Approve modal: voucher code, fulfilment reference, note; client validation "at least one of code/reference". Reject modal: reason (required). Errors `USER_HAS_DEBT`, `INVALID_REDEMPTION_STATE` shown inline. Refresh list after action. |
| `pages/admin/AdminRedemptionOptionsPage.tsx` + `components/admin/RedemptionOptionFormModal.tsx` | Table + create/edit modal (code immutable on edit; `pointsCost`, `faceValue`, `faceCurrency`, `active`, `sortOrder`). |
| `pages/admin/AdminNetworksPage.tsx` + `components/admin/NetworkTable.tsx`, `NetworkFormModal.tsx` | Table: code, name, adapter, margin %, hold days, active, `secretConfigured` badge (red "secret missing" when false), postback URL with copy button. Form: create/edit (code/adapter immutable on edit), allowed IPs as one-per-line textarea, margin as percent input converted to fraction, GENERIC config sub-form (params, value lists comma-separated, signature mode select). |
| `pages/admin/AdminOffersPage.tsx` + `components/admin/OfferTable.tsx`, `OfferFormModal.tsx` | Network filter (GENERIC networks only), paged table, create/edit modal; show `maxRewardPoints` returned by the API after save; client checks: `https://`, contains `{click_id}`, rewardPoints ≥ 1; server errors inline. |
| `components/common/Pagination.tsx` | Prev/next + "page x of y", buttons with `aria-label`, works with `PageMeta`. |
| `components/AdminRoute.tsx` | guard (above) |

Hidden when `!legacyMoney`: Lotteries & Competitions nav/routes, Wallet nav/route (→ Points), `BalanceCard` deposit/withdraw (route redirected), `PaymentMethodsList`, dashboard balance/tickets/competitions/draws, `QuickActions` lottery/competition buttons, `rewardCurrency` display in `TaskCard` (show only when legacy is on).

### 11.7 i18n

Add the following namespaces to `src/locales/en.json`, `ru.json`, `ua.json` with **identical key sets** (a test enforces parity for these namespaces). English values below are normative for `en`; `ru`/`ua` are translated by the FE engineer.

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
    "codes": {
      "FEATURE_DISABLED": "This feature is currently unavailable.",
      "OFFER_NOT_FOUND": "This offer no longer exists.",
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
      "VALIDATION_FAILED": "Please check the form fields.",
      "INVALID_PARAMETER": "Invalid request.",
      "FORBIDDEN": "You don't have access to this action.",
      "NETWORK_ALREADY_EXISTS": "A network with this code already exists.",
      "NETWORK_NOT_FOUND": "Network not found.",
      "NETWORK_NOT_SUPPORTED": "Offers can only be added to GENERIC networks.",
      "OFFER_ALREADY_EXISTS": "An offer with this external id already exists for the network.",
      "REDEMPTION_OPTION_ALREADY_EXISTS": "A reward with this code already exists."
    }
  },
  "offers": { "title": "Offers", "subtitle": "Complete partner offers to earn points",
              "reward": "+{{points}} pts", "start": "Start", "opening": "Opening...", "empty": "No offers available right now",
              "popupBlocked": "Your browser blocked the new tab. Open the offer:", "openLink": "Open offer",
              "pendingInfo": "Points appear as pending after the partner confirms your action." },
  "offerwall": { "title": "Surveys & Tasks", "subtitle": "Answer surveys and complete tasks to earn points",
                 "iframeTitle": "Offerwall", "pendingInfo": "Rewards are credited as pending and become available after the hold period.",
                 "unavailable": "Surveys are temporarily unavailable." },
  "points": {
    "title": "Points", "subtitle": "Your points balance and activity",
    "pending": "Pending", "available": "Available", "reserved": "Reserved", "pendingHint": "Available after the hold period",
    "debtTitle": "Points owed", "debtText": "A reward was reversed after it became available. {{points}} pts will be deducted from future rewards.",
    "tabActivity": "Activity", "tabHistory": "History", "redeemCta": "Redeem points",
    "availableOn": "Available on {{date}}",
    "status": { "PENDING": "Pending", "APPROVED": "Available", "REVERSED": "Reversed" },
    "account": { "PENDING": "Pending", "AVAILABLE": "Available", "REDEEM_RESERVED": "Reserved", "DEBT": "Owed" },
    "txType": { "CONVERSION_PENDING_CREDIT": "Reward pending", "CONVERSION_RELEASE": "Reward available",
                "CONVERSION_REVERSAL_PENDING": "Pending reward reversed", "CONVERSION_REVERSAL_CLAWBACK": "Reward reversed",
                "CONVERSION_REINSTATE_CREDIT": "Reward reinstated", "REDEMPTION_RESERVE": "Redemption requested",
                "REDEMPTION_FULFILL": "Redemption completed", "REDEMPTION_RELEASE": "Redemption returned" },
    "recentActivity": "Recent points activity", "empty": "No activity yet"
  },
  "redemption": {
    "title": "Redeem", "subtitle": "Exchange available points for gift cards",
    "cost": "{{points}} pts", "faceValue": "Value: {{value}}", "redeem": "Redeem",
    "confirmTitle": "Confirm redemption", "confirmText": "Redeem {{title}} for {{points}} pts?",
    "remaining": "Remaining after redemption: {{points}} pts", "submitting": "Submitting...",
    "success": "Request submitted. We'll review it shortly.",
    "reasons": { "insufficient": "Not enough available points", "phone": "Verify your phone to redeem",
                 "debt": "Points owed must be settled first", "pendingExists": "You already have a request in progress" },
    "phoneNoticeTitle": "Phone verification required", "phoneNoticeText": "Verify your phone number in your profile to redeem rewards.",
    "goToProfile": "Go to profile",
    "myTitle": "My redemptions", "voucherCode": "Voucher code", "reference": "Reference", "rejectionReason": "Reason",
    "cancel": "Cancel request", "cancelConfirm": "Cancel this request? Points will be returned to your available balance.",
    "status": { "PENDING": "In review", "APPROVED": "Completed", "REJECTED": "Rejected", "CANCELLED": "Cancelled" },
    "noOptions": "No rewards available right now"
  },
  "admin": {
    "title": "Admin",
    "tabs": { "redemptions": "Redemptions", "options": "Reward options", "networks": "Networks", "offers": "Offers" },
    "redemptions": { "filterStatus": "Status", "user": "User", "option": "Reward", "cost": "Cost", "created": "Created",
                     "stats": "Conversions: {{approved}} approved / {{reversed}} reversed", "debt": "Debt: {{points}} pts",
                     "approve": "Approve", "reject": "Reject", "voucherCode": "Voucher code", "reference": "Fulfilment reference",
                     "note": "Internal note", "reason": "Rejection reason", "codeOrReferenceRequired": "Enter a voucher code or a reference",
                     "approved": "Redemption approved", "rejected": "Redemption rejected" },
    "options": { "create": "New reward", "edit": "Edit reward", "code": "Code", "titleField": "Title", "description": "Description",
                 "pointsCost": "Points cost", "faceValue": "Face value", "faceCurrency": "Currency", "imageUrl": "Image URL",
                 "active": "Active", "sortOrder": "Sort order", "saved": "Reward saved" },
    "networks": { "create": "New network", "edit": "Edit network", "code": "Code", "name": "Name", "adapterType": "Adapter",
                  "secretRef": "Secret reference", "secretMissing": "Secret missing", "secretOk": "Secret configured",
                  "allowedIps": "Allowed IPs / CIDRs (one per line)", "payoutCurrency": "Payout currency",
                  "margin": "Platform margin (%)", "holdDays": "Hold (days)", "active": "Active", "postbackUrl": "Postback URL",
                  "genericConfig": "Postback parameters", "clickIdParam": "Click id param", "txnIdParam": "Transaction id param",
                  "payoutParam": "Payout param", "currencyParam": "Currency param", "statusParam": "Status param",
                  "approvedValues": "Approved values", "pendingValues": "Pending values", "reversedValues": "Reversed values",
                  "signatureMode": "Signature mode", "signatureParam": "Signature param", "saved": "Network saved" },
    "offers": { "create": "New offer", "edit": "Edit offer", "network": "Network", "externalId": "External id", "titleField": "Title",
                "description": "Description", "imageUrl": "Image URL", "trackingUrl": "Tracking URL template (must contain {click_id})",
                "payout": "Payout", "rewardPoints": "Reward points", "maxRewardPoints": "Max allowed: {{points}} pts",
                "countryCodes": "Countries (comma-separated, empty = all)", "active": "Active", "sortOrder": "Sort order",
                "saved": "Offer saved" }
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
| `RewardCalculatorTest` | 1.00 USD, 0.30 → 700; 0.0125 USD → 8 (floor); 0 / negative → 0; EUR uses 1080; unknown currency → exception; no floating point |
| `LedgerServiceImplTest` | rejects < 2 legs, sum ≠ 0, zero legs; merges same-account legs; locks accounts via `lockByIdsOrdered` with sorted ids; throws `InsufficientPointsException` when AVAILABLE would go negative; sets `balanceAfter`; duplicate idempotency key → `DuplicateLedgerTransactionException` |
| `ConversionLedgerOpsTest` | exact legs for L1–L5 incl. debt settlement (`D=300, P=700 → DEBT +300, AVAILABLE +400`) and clawback split (`AVAILABLE=200, P=700 → −200 / DEBT −500`); P=0 posts nothing |
| `RedemptionLedgerOpsTest` | L6–L8 legs, L8 with debt settlement |
| `BitLabsPostbackAdapterTest` | doc vector `dbcd6bb8...`; tampered param → false; missing `&hash=` → false; uppercase hex accepted; kind mapping table 7.3 (COMPLETE/START_BONUS/SCREENOUT/RECONCILIATION ±/unknown/blank type); dedup key format; missing `tx`/`usd` → `InvalidPostbackException` |
| `GenericPostbackAdapterTest` | TOKEN ok/ko (constant-time path), HMAC_SHA256 over URL w/o sig, NONE requires allowlist; status mapping approved/pending/reversed/unknown; bad click UUID → UNKNOWN_CLICK |
| `PostbackServiceTest` | each outcome in 7.7 (mock adapter/repos), raw event always logged, inactive network still processed, out-of-order reversal then credit → REVERSED with no ledger post |
| `ConversionServiceTest` | duplicate credit → DUPLICATE; GENERIC points capped by `offer.rewardPoints`; reversal on PENDING/APPROVED/REVERSED; reinstatement increments cycle |
| `ConversionHoldReleaseJobTest` | only due PENDING released; per-item failure doesn't stop batch; status re-check under lock |
| `RedemptionServiceTest` | every error code in 8.2; happy path posts L6; approve/reject/cancel transitions; approve with debt → `UserHasDebtException`; voucher code never logged (assert via log capture optional) |
| `IdempotencyServiceTest` | new key proceeds; completed replay returns stored body + replay flag; different fingerprint → 422; in-progress → 409; failure releases key; expired key reclaimed |
| `OfferServiceTest`, `ClickServiceTest` | geo filter, inactive network hidden, `{click_id}` substitution + encoding, ip hash null when pepper blank |
| `BitLabsOfferwallUrlBuilderTest` | URL contains uid/token/theme, optional display_mode, 404 when disabled/no token |
| `NetworkAdminServiceTest`, `OfferAdminServiceTest` | validation rules in 9.2 (margin bounds, hold floor, CIDR parse, GENERIC config, max reward) |
| `RateLimiterRegistryTest` | capacity exhausted → exception with Retry-After ≥ 1; separate keys independent |
| `WalletServiceTest` (M), `CompetitionServiceTest` (M) | flags off → `FeatureDisabledException`; flags on → old behaviour |
| `GamificationServiceTest` (M) | uses `ForUpdate` methods; currency skipped when flag off; non-COMPLETED → exception |

### 12.2 Controller tests (`@WebMvcTest` + `@Import({SecurityConfig.class, CorsConfig.class})`, `@MockBean UserProvisioningService` and services, `SecurityMockMvcRequestPostProcessors.jwt()`)

* Every admin controller: 401 without token, 403 with `ROLE_USER`, 200/201 with `ROLE_ADMIN` (proves method security is on).
* Validation: bad UUID path → 400 `INVALID_PARAMETER`; invalid bodies → 400 `VALIDATION_FAILED`; missing `X-Idempotency-Key` → 400 `IDEMPOTENCY_KEY_REQUIRED`.
* `PostbackController`: no JWT needed; status/body per outcome.
* Rate limiting: N+1st call → 429 with `Retry-After` header and `error = RATE_LIMITED`.
* Wallet/competition legacy endpoints → 403 `FEATURE_DISABLED`.
* `RoleSecurityTest` (fixed) green.

### 12.3 Integration tests (Testcontainers, Docker available)

Base: `@SpringBootTest @AutoConfigureMockMvc @Import(TestcontainersConfiguration.class)`, properties `app.rate-limit.enabled=false`, `app.networks.secrets.bitlabs=test-secret`, `app.networks.public-base-url=http://localhost`, `app.clicks.ip-hash-pepper=pepper`. Replace the `Clock` bean with a mutable test clock (`@TestConfiguration` + `@Primary`). Authenticated calls via `jwt().jwt(j -> j.subject(<uuid>))` (subject must be a UUID — `UserProvisioningService` uses it as the user id). ITs that exercise postbacks or redemptions must **not** be annotated `@Transactional` (the flows use `REQUIRES_NEW` and real commits; use fresh random users per test instead of cleanup). MockMvc's remote address is `127.0.0.1`; override per request with `.with(r -> { r.setRemoteAddr("1.2.3.4"); return r; })` for IP tests. Optionally pin `postgres:16-alpine` in `TestcontainersConfiguration` and drop the unused RabbitMQ container (speeds up the suite; only if no test needs RabbitMQ). Recommended: run new ITs with `spring.jpa.hibernate.ddl-auto=validate` to catch entity/DDL mismatches (drop it if legacy tables fail validation, and note it).

| IT class | Scenario |
|---|---|
| `LedgerSchemaIT` | migrations apply on empty DB; `UPDATE`/`DELETE` on entries/transactions raise; unbalanced insert via `JdbcTemplate` fails at commit (deferred trigger); user-account CHECKs reject negative; `LedgerIntegrityChecker` clean after all other ITs' flows |
| `BitLabsPostbackIT` | signed GET (compute hash in test exactly as BitLabs: HMAC-SHA1 over `http://localhost/api/public/postback/bitlabs?...`) → 200 `OK`, conversion `PENDING`, balance.pending = expected; same callback again → 200, no second conversion/ledger txn; 20 parallel identical callbacks → exactly one conversion and one `CONVERSION_PENDING_CREDIT`; bad hash → 403 + event `REJECTED_SIGNATURE`; allowlist `10.0.0.0/8` vs request from 127.0.0.1 → 403 `REJECTED_IP`; unknown uid → 200 `UNKNOWN_USER`; RECONCILIATION before release → pending 0, `REVERSED`; advance clock 31 days + run job → `APPROVED`, available credited; RECONCILIATION after release with partial spend → available 0 + debt; positive RECONCILIATION → reinstated `PENDING` cycle 1 |
| `GenericPostbackIT` | create GENERIC network (TOKEN) + offer via admin API, click via user API, postback with `click_id` → conversion linked to click/offer, points = min(offer, computed); `pending` status → IGNORED; `rejected` after approve → reversal |
| `HoldReleaseJobIT` | due vs not-due; run twice → idempotent; concurrent job + reversal on same conversion → consistent final state (one of: REVERSED from PENDING, or APPROVED then CLAWBACK) and integrity holds |
| `RedemptionFlowIT` | phone not verified → 403; verify phone (set flag in DB) → create with key K → 201; same K → 201 + `X-Idempotent-Replayed: true`, one redemption; same K different option → 422; second key while PENDING → 409 `REDEMPTION_LIMIT_EXCEEDED`; 10 parallel creates with distinct keys → exactly one PENDING and one reserve txn; approve → reserved 0, payout sink +R; reject → available restored; cancel by owner; other user's cancel → 404 |
| `GamificationClaimConcurrencyIT` | two threads claim same COMPLETED task → one success, one `TASK_NOT_CLAIMABLE`, reputation +rewardPoints once |
| `LegacyFreezeIT` | context has no `BankSimulationService` bean; deposit/withdraw/join → 403 `FEATURE_DISABLED` |

### 12.4 Frontend tests (Vitest + Testing Library; add `import '../i18n'` to `src/test/setup.ts` and `i18n.changeLanguage('en')`)

| Test | Cases |
|---|---|
| `api/__tests__/client.test.ts` | non-OK with ErrorResponse → `ApiError` (status, code, message); non-JSON body → code null; 429 parses `Retry-After`; 503 still triggers maintenance |
| `utils/__tests__/apiErrorMessage.test.ts` | known code → translation; RATE_LIMITED interpolates seconds; unknown → `errors.unexpected` |
| `pages/__tests__/OffersPage.test.tsx` | renders offers; click calls `clickOffer` and sets popup location; API error closes popup and shows message; empty state |
| `pages/__tests__/OfferwallPage.test.tsx` | iframe gets URL and title; `OFFERWALL_UNAVAILABLE` → unavailable message |
| `components/points/__tests__/PointsBalanceCard.test.tsx` | shows three balances formatted; debt notice only when debt > 0 |
| `components/redemption/__tests__/RedeemConfirmModal.test.tsx` | sends `X-Idempotency-Key`; network error then retry reuses the same key; success resets key; inline error for `INSUFFICIENT_POINTS` |
| `pages/__tests__/RedeemPage.test.tsx` | options disabled when insufficient / phone unverified (notice with profile link) / pending exists |
| `pages/admin/__tests__/AdminRedemptionsPage.test.tsx` | approve requires code or reference; approve/reject call API and refresh |
| `components/__tests__/Navbar.test.tsx` | legacy links hidden by default; admin link only for admin; offerwall link hidden when no providers |
| `components/__tests__/AdminRoute.test.tsx` | non-admin redirected |
| `locales/__tests__/locales.test.ts` | en/ru/ua have identical key sets for `nav, common, errors, offers, offerwall, points, redemption, admin` |

`npm run lint`, `npm run build` (tsc strict) and `npm run test:run` must pass.

---

## 13. Implementation order

### BE-1 — freeze, secrets, schema, ledger core (blocks BE-2; FE can start in parallel)

1. Dependencies (4.4); `application.yml`, `.env.example`, compose (4.3); logging fix.
2. `@EnableMethodSecurity`, CORS changes, `GlobalExceptionHandler` additions + `ApiException` + all exception classes (9.3); fix `RoleSecurityTest`.
3. Legacy flags + guards + conditional `BankSimulationService` (4.1–4.2).
4. `claimReward` fix (4.6).
5. Liquibase 018–024 + master; all enums, entities, repositories (section 5).
6. `ClockConfig`, `SchedulingConfig`, rate-limit infrastructure (10.3).
7. Ledger core: `SystemAccounts`, `PointsAccountService`, `LedgerService`, `RewardCalculator`, `ConversionLedgerOps`, `RedemptionLedgerOps`, `PointsQueryService`, `LedgerIntegrityChecker`/job; `PointsController` (`/balance`, `/ledger`).
8. Tests for 1–7 (12.1 subset, 12.2 security/legacy, `LedgerSchemaIT`, `GamificationClaimConcurrencyIT`, `LegacyFreezeIT`).
   **Exit criteria:** app boots with only `SPRING_DATASOURCE_PASSWORD` set; existing passing tests still pass; failure count ≤ 7 (the 3 `RoleSecurityTest` fixed).

### BE-2 — offers, offerwall, postback, conversions, hold job, redemption

1. Network admin + `NetworkSecretResolver`.
2. Offers (user list, admin CRUD), clicks.
3. Offerwall providers + BitLabs URL.
4. Postback: `HmacUtils`, adapters, registry, `PostbackEventLogger`, `ConversionService`, `PostbackService`, `PostbackController`.
5. Hold-release job; `GET /points/conversions`; admin conversions/postbacks.
6. Idempotency service + cleanup job; redemption options (user + admin); redemption create/list/cancel; admin approve/reject.
7. Apply `@RateLimited` annotations.
8. Tests (rest of 12.1–12.3). Swagger UI shows all new endpoints.
   **Exit criteria:** `BitLabsPostbackIT`, `GenericPostbackIT`, `HoldReleaseJobIT`, `RedemptionFlowIT` green; integrity checker clean.

### FE — all frontend (parallel from day 1)

1. Infra: `features.ts`, types (11.3), `ApiError`/`apiRequest`, utils, services (11.4), `AdminRoute`, `Pagination`, routes (11.5), Navbar, i18n keys (11.7) + test setup.
2. User pages: Offers, Offerwall, Points, Redeem; Dashboard/QuickActions changes; legacy hiding.
3. Admin pages: Redemptions, Redemption options, Networks, Offers.
4. Tests (12.4); lint/build.
5. Joint smoke test against BE-2 (local docker-compose + BitLabs dashboard callback tester pointed at a tunnel URL; `APP_PUBLIC_API_BASE_URL` must equal the tunnel URL).

### Go-live checklist (ops)

Rotate Keycloak client secret; set `BITLABS_APP_TOKEN`, `BITLABS_APP_SECRET`, `BITLABS_ENABLED=true`, `APP_PUBLIC_API_BASE_URL`, `APP_CLICKS_IP_HASH_PEPPER`, `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` if behind a public LB; configure the BitLabs dashboard (7.3); create redemption options; verify `/actuator/health`; run the BitLabs callback tester; check `GET /api/v1/admin/postbacks` shows `APPLIED`.

---

## 14. Unit economics reference (for choosing the margin; no revenue forecast)

Per conversion: platform revenue = `payout`; user liability (face value) = `reward_points / 1000` USD = `payout × (1 − margin)` (rounded down); gross margin = `payout × margin` minus gift-card acquisition cost/fees, minus reversed conversions after redemption (bad debt). Track weekly: postbacks APPLIED, sum of payout (approved vs reversed), reversal rate per network, redemptions approved (face value), outstanding liability = Σ(pending + available + reserved) / 1000 USD.

---

## 15. Open questions (defaults chosen so work is not blocked)

| # | Question | Default in this spec |
|---|---|---|
| Q1 | Real SMS provider for phone verification? With `MockSmsService` the redemption phone gate is not a real control in production. | Gate implemented on `phone_verified`; manual admin review is the real control until an SMS provider is integrated. |
| Q2 | BitLabs: exact macro spelling in the dashboard, iframe `hash` scheme, and whether a re-inverting reconciliation's `ref` points to the original tx. | TODOs in 7.3/7.4; iframe hash off. |
| Q3 | Hold period: 30 days for BitLabs (their docs: most reconciliations within 30 days). Shorter hold = better UX but more debt risk. | 30 days, configurable per network, global floor 7. |
| Q4 | Encrypt voucher codes at rest? | Plain text, never logged, visible to owner + admins. |
| Q5 | `DECIMAL(19,4)` for network payouts vs AGENTS.md `DECIMAL(19,2)`. | 19,4 (documented deviation). |
| Q6 | FX for non-USD payouts and UAH-denominated gift cards. | Manual `points-per-unit` map; option `points_cost` set by admin. |
| Q7 | BitLabs survey/offer supply and payouts for Ukrainian traffic are unknown; consider a second provider early if fill is low. | One provider in P0. |
| Q8 | Legal: T&C for points (no cash value, expiry?), consumer-protection and tax treatment of gift-card rewards in Ukraine. | No expiry implemented; points have no cash value (copy in UI). |
| Q9 | Should unattainable legacy tasks (deposit/ticket/competition actions) be deactivated? | Not touched in P0. |
| Q10 | Attribution window for direct offers (currently log-only at 30 days). | Credit anyway, WARN. |
