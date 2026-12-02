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
