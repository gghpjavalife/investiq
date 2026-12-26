# InvestIQ Backend

This is the initialized Spring Boot 3.5.7 application for Java 21.

## Local start

```powershell
C:\Tools\apache-maven-3.9.11\bin\mvn.cmd -f backend\investiq-backend\pom.xml spring-boot:run
```

The local database is an isolated in-memory H2 database. It is not Turso and
must not be used as the shared market-data persistence design.

Spring Security remains enabled. Actuator health and application endpoints
may require authentication according to the framework defaults.

## Security

- `/api/**` and `/actuator/**` require authentication.
- CORS is restricted to configured local frontend origins.
- OIDC is activated with `investiq.security.oidc-enabled=true`.
- Never commit credentials. Supply local or OIDC configuration through
  environment variables or a secret manager.

## Market trading calendars

Versioned NSE and BSE calendars belong in
`src/main/resources/market-calendars/nse.json` and `bse.json`. Add a segment
entry only from an official exchange calendar or circular. Each entry must
declare its verified coverage, regular sessions, holiday events, special
sessions, official source URLs, and last-verified dates. Special sessions take
precedence over holidays and regular weekly schedules.

The backend caches parsed snapshots in memory and reloads the resource set at
startup and at most every six hours when a calendar is queried. It does not
fetch exchange or market-data providers during refresh. Dates outside verified
coverage (or segments without a snapshot) remain `UNKNOWN`; jobs are skipped
only when all relevant exchange sessions are confirmed `CLOSED`. Do not add
future dates based on weekday or holiday assumptions.

Only scheduled quote synchronization and priority Stage 3 enrichment depend
on the equity cash session. Historical backfills, fundamentals, reconciliation,
and validated publication remain independent of market closure.

## One-shot Upstox V3 availability probe

The provider-only probe checks the selected canonical instrument for
2025-12-03 through 2025-12-08. It starts an isolated, non-web Spring context
with the `local` and `upstox-history-verifier` profiles, loads the existing
Upstox token property, and invokes `fetchDailyHistoryV3` directly. The
verifier-only profile keeps its configuration out of the normal application
context. It does not initialize pipeline, scheduler,
database, checkpoint, or publication components. Running it makes one live
Upstox provider request; do not use it as a backfill command.

```powershell
C:\Tools\apache-maven-3.9.11\bin\mvn.cmd -f backend\investiq-backend\pom.xml `
  "-Dspring-boot.run.main-class=com.investiq.marketdata.service.UpstoxHistoryAvailabilityVerifier" `
  spring-boot:run
```

Expected trading-date coverage is reported only when a verified local NSE
equity-cash calendar covers the full range. Otherwise the probe reports it as
unverified rather than inferring sessions from weekdays.
