# Lottery & Raffle Service

## 1. Project Overview & Business Logic

**Goal:** Build a robust service where users complete tasks to earn/buy participation in lottery draws or receive a prize.

### Core Domain Models
* **User:** A registered participant, that has passed person validation.
* **Task:** An activity (e.g., "Buy product", "Subscribe on channel", etc) that rewards the user.
* **Ticket/Entry:** A proof of participation in a specific Draw. Can be earned via Tasks or purchased.
* **Draw (Lottery):** An event with a specific start/end time, prize pool, and winning criteria.
* **Prize:** The reward (physical item, digital currency, etc.).

### Critical Business Rules
1.  **Fairness:** The winner selection logic must be demonstrably random and tamper-proof.
2.  **Integrity:** A user cannot participate more times than their tickets allow.
3.  **Concurrency:** Prevent "double-spending" of tickets or duplicate task rewards under high load.

## 2. Tech Stack & Architecture

* **Backend:** Java 21+, Spring Boot 3.x.
* **Database:** PostgreSQL.
* **User-Management:** Keycloak.
* **ORM:** Hibernate 6 (JPA).
* **Security:** Spring Security (OAuth2/JWT).
* **Architecture Pattern:** Layered Architecture (Controller -> Service -> Repository).
* **Testing:** JUnit 5, Mockito, and Testcontainers.

## 3. Setup & Running

### Prerequisites
- Java 21+
- Docker & Docker Compose

### Local configuration
Secrets are never committed; `application.yml` reads them from environment variables with empty defaults.
1.  Copy `.env.example` to `.env` (git-ignored) and fill in local values.
2.  `keycloak/import/lottery-realm.json` is a structure-only template: Keycloak generates signing keys and the
    `lottery-backend` client secret on the first import. Copy the generated secret from the Keycloak admin console
    (Clients → lottery-backend → Credentials) into `KEYCLOAK_CREDENTIALS_SECRET`, or run
    `scripts/smoke/kc-client-secret.sh`, which writes it into `.env`.
3.  Optional local admin user: copy `keycloak/lottery-users-0.json.example` to `keycloak/import/lottery-users-0.json`
    (git-ignored) before the first `docker-compose up`; change the temporary password on first login.
    * The realm stores the e-mail address as the username, so you sign in with the e-mail address (`admin@example.com`).
    * The file must be readable by the Keycloak container user (uid 1000), e.g. `chmod 644`.
    * It is read only on the first import into an empty Keycloak database (`docker compose down -v` to import again).
4.  Swagger UI is disabled unless `SWAGGER_ENABLED=true` (set automatically by docker-compose for local use).
5.  If `quay.io` is not reachable, set `KEYCLOAK_IMAGE=keycloak/keycloak:26.4.7` in `.env` (the same image on Docker Hub).
6.  A scripted local full-stack smoke test (backend, frontend, Keycloak, signed BitLabs postbacks, Playwright) is in
    [`scripts/smoke/README.md`](scripts/smoke/README.md).
7.  Survey walls (BitLabs, CPX Research) and SMS codes (TurboSMS) are off until their keys are set in `.env`; the
    go-live steps for CPX Research and TurboSMS are in
    [`docs/mvp/IMPLEMENTATION_NOTES.md`](docs/mvp/IMPLEMENTATION_NOTES.md), section "Stage 3".

### Running the Application
1.  Start the infrastructure (PostgreSQL, Keycloak, etc.):
    ```bash
    docker-compose up -d
    ```
2.  Build and run the application (outside compose, with the local profile):
    ```bash
    SPRING_PROFILES_ACTIVE=local SPRING_DATASOURCE_PASSWORD=<db password> ./gradlew bootRun
    ```

### Running Tests
```bash
./gradlew test
```

## 4. Key Directives
- **Security:** `java.util.Random` is strictly forbidden for game logic. `java.security.SecureRandom` MUST be used.
- **Transactions:** Services modifying balances or tickets must use `@Transactional`.
- **Validation:** All inputs must be validated at the Controller level.
