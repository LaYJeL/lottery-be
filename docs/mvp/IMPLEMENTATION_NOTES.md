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
