# InvestIQ Integration Validation

## Scope

This review covers the implemented Steps 5H–5L modules and their integration
with the existing Portfolio, Equities, Trading, and Risk foundations. Validation
used local deterministic fixtures and an in-memory H2 database only. No Python
repository, remote Turso database, broker, AI provider, market-data provider,
or notification-delivery service was contacted.

## Verified integration flows

### Routing and navigation

The root router lazily loads all 12 feature routes and redirects `/` to
`/dashboard`. The app shell now provides persistent primary navigation to
Dashboard, Portfolio, Equities, Risk, Trading, Brokers, Intelligence, Mutual
Funds, Watchlists & Cart, Settings, Notifications, and Market Data. A focused
app test verifies each route link. The production build confirms all lazy
feature chunks compile.

### Frontend/backend contracts

The reviewed Angular API services use the matching Spring MVC paths and the
shared `{ success, data }` response envelope. The backend also returns a
timestamp, which clients safely ignore. Request field names match the
corresponding typed DTOs for Portfolio, Scanner, Risk, Trading research,
Intelligence, Mutual Funds, Notifications, Brokers, and Market Data.
Trading research now shares a typed request contract between its NgRx action
and API service.

| Feature | Verified API contract |
| --- | --- |
| Portfolio | `POST /api/v1/portfolio/calculate` |
| Equities / Scanner | `POST /api/v1/equities/scanner/results` and `/pipeline` |
| Risk | `POST /api/v1/risk/assess` |
| Trading | `POST /api/v1/trading/research` and `/quantity-validation` |
| Brokers | `GET /api/v1/brokers`; `POST /{broker}/connect` and `/{broker}/sync` |
| Intelligence | `POST /api/v1/intelligence/analyze` |
| Mutual Funds | `POST /api/v1/mutual-funds/valuation` |
| Notifications | `GET /api/v1/notifications/configuration`; `POST /market-exit/evaluate` |
| Market Data | `GET /api/v1/market-data/status`, `/quotes`, and `/candles` |
| Scheduling | `GET /api/v1/scheduling/jobs` |

Contract coverage gaps are intentional or currently unused: the backend
Trading `/rebalance` endpoint has no Angular API client; Market Data
`/instruments` has no Angular API client; Settings preferences are validated
locally and stored in IndexedDB rather than sent to the backend validation
endpoint; and the Broker OAuth callback is not invoked by an Angular client.
No order-placement route or client exists.

### State, persistence, and shared calculations

Root NgRx registration wires Portfolio, Equities, Risk, Trading, Brokers, and
Intelligence reducers/effects; Mutual Funds has a reducer for the shared
summary while its personal rows remain local. Watchlists/Cart and Settings
keep personal data in IndexedDB instead of NgRx. Broker state contains
capabilities and connection status only; it does not contain OAuth state,
access tokens, refresh tokens, or provider credentials.

Portfolio holdings, Mutual Fund holdings, watchlists, cart items, and
preferences use separate object stores in the `investiq-local` IndexedDB
database. The persistence regression suite verifies that writes resolve only
after transaction commit, aborted writes reject, old stores survive an
external version upgrade, a new store instance can read data after the
simulated reload, and separate test database names remain isolated. Upgrade
tests use uniquely named synthetic databases and never clear application
data. On `versionchange`, cached connections close and are reopened on the next
operation; a closed cached connection is also reopened after a
`InvalidStateError`. Storage errors remain explicit; there is no automatic
database reset or destructive recovery. API credentials are not part of the
persisted schemas.

The Dashboard consumes Portfolio selectors and does not recalculate portfolio
metrics. Mutual Fund valuation delegates to the existing Portfolio calculation
service. Trading research delegates whole-share sizing to Risk. Watchlist/cart
estimates are a separate display-only calculation, explicitly marked as
approximate in the migration reference.

## Python parity coverage and known numeric differences

The existing Java regression suites cover the characterized Python behaviors
documented in [PYTHON_REFERENCE.md](./PYTHON_REFERENCE.md):

- Portfolio normalization, signed/absolute P&L semantics, ordering,
  allocation, and zero-denominator behavior.
- Scanner ranking and pipeline missing-stage behavior.
- Risk guardrails, candidate validation, and whole-share sizing.
- Trading research geometry, calculated risk/reward, and quantity validation.
- Broker field mapping and OAuth state rejection/expiry behavior using mocks.
- AI response parsing, assessment validation, target filtering, defaults, and
  normalization.
- Mutual Fund validation, aggregation, NAV valuation, and zero-unit behavior.
- Market-data normalization, timestamp/freshness boundaries, market-hours, and
  scheduler retry/idempotency/overlap behavior.
- Notification exit-boundary behavior and disabled delivery configuration.

Backend Portfolio and Mutual Fund calculations use `BigDecimal` with the
shared eight-decimal `HALF_UP` contract. Portfolio percentage calculation now
multiplies by 100 before its final division, avoiding intermediate truncation
without changing the P&L/cost-basis formula. Risk allocation and Trading
risk/reward ratios also use scale 8 `HALF_UP`; whole-share sizing retains
round-down behavior. Risk and Trading share the same whole-share sizing
implementation; a calculated quantity outside the Java `int` response range
is rejected explicitly as `QUANTITY_OUT_OF_RANGE` rather than narrowed.
Market-data bid/ask spread normalization remains a
separate four-decimal `HALF_EVEN` contract, and candle volume must remain
integral.

Python reference calculations use unrounded floating-point values, so Java
outputs can still differ beyond eight decimals. The frontend receives JSON
decimals as JavaScript numbers, which cannot preserve arbitrary decimal
precision. This representation boundary remains unresolved; authoritative
Portfolio, Risk, Trading, and Mutual Fund calculations stay in Java. Cart
estimates now use decimal-string/`BigInt` multiplication and aggregation,
then half-away-from-zero two-decimal display formatting to avoid binary
floating-point accumulation artifacts. The source values still arrive as
JavaScript numbers, and cart values remain non-authoritative research
estimates.

New boundary tests pin Java rounding at 8 decimal places, percentage
calculation for repeating ratios, zero/missing inputs, whole-share limits,
and cart rounding/aggregation. These tests enforce the current Java contract;
they do not claim that Python's unrounded floating-point values are identical.

The Python reference test suites were not run during this validation. The
Python implementation was not modified; parity claims are limited to the
previously characterized reference behavior and the Java regression coverage.

## Security and external integration findings

- Spring Security requires authentication for `/api/**` and `/actuator/**`.
  The default local profile binds to `127.0.0.1` and authenticates a
  credential-free local principal only when the peer address and `Host` are
  loopback and the request `Origin` is allowlisted. Angular initializes from
  the protected `GET /api/v1/auth/session` endpoint and stores status/mode only;
  no credentials, tokens, or session cookies are used. Shared mode requires
  OIDC JWT, an HTTPS issuer, and explicit HTTPS origins. The Angular OIDC login
  provider is not implemented yet.
- Unsafe local network binding, non-local origins, missing OIDC configuration,
  and unknown/conflicting security profiles fail application startup.
  `/api/**` and `/actuator/**` remain authenticated and no sensitive endpoint
  was changed to `permitAll`.
- Local access is an equivalent loopback-and-origin access control, not
  per-operating-system-user authentication. The local machine is the trust
  boundary. Personal IndexedDB data is likewise not separated between multiple
  operating-system users sharing one browser profile.
- Broker connect, callback, and sync use the authenticated principal as the
  owner identifier. A valid OAuth callback remains
  `ACCEPTED_EXCHANGE_DEFERRED`; no provider exchange or secure token vault is
  enabled. Other current calculation APIs are stateless and do not persist
  user records.
- Personal IndexedDB data is local to the browser origin and is not namespaced
  by an application account. Multi-account separation on a shared browser
  profile remains unimplemented and must be addressed with the authentication
  design before shared-account deployment.
- AI, broker, and market-data adapters remain fixture/mock-only. Email and
  WhatsApp delivery remain disabled. Scheduling requires global and per-job
  enablement, both defaulting to false; there are no active cron triggers or
  job-run endpoints.
- Scheduler idempotency/lease state is in-memory and suitable only for one
  process. Shared deployment requires durable atomic coordination and an
  explicit transfer of job ownership. The default market calendar is
  weekday-only and has no exchange holiday data.

## Local Browser/API Smoke Validation (2026-12-12)

### Launch diagnosis

The existing `frontend/.vscode/launch.json` contains Chrome launch entries for
`ng serve` and `ng test`; it has no Java launch configuration. The previous
Java debugger attempt returned a Maven build exit code 1 without diagnostics.
The current VS Code log directory contained no launch logs, so the exact
debugger failure cause could not be established. Java 21.0.13.1, Maven 3.9.11,
and the already-packaged Spring Boot 3.5.7 JAR were available. Launching the
JAR through the debugger integration timed out without a debug session or
backend listener. Starting that same JAR directly succeeded, demonstrating
that application startup and the packaged artifact work; the unresolved
failure is limited to the VS Code debugger launch path.

### Browser/API results

| Check | Result |
| --- | --- |
| Backend startup | **PASS**; packaged JAR started with the `local` profile in 11.142 seconds. The only listener was `127.0.0.1:8080`; the configured in-memory H2 database was used. |
| Scheduling | **OFF**; both `investiq.scheduling.enabled` and `investiq.scheduling.jobs.market-data-refresh.enabled` were explicitly set to `false`. |
| Angular startup | **PASS**; `npm.cmd run start -- --host 127.0.0.1` served the app at `127.0.0.1:4200`. |
| Browser authentication handshake | **PASS**; Angular displayed “API access active”. Browser GET `http://127.0.0.1:8080/api/v1/auth/session` from the allowlisted `http://localhost:4200` origin returned **200**, `authenticated: true`, `mode: local`. |
| Authorized read-only API | **PASS**; browser GET `/api/v1/market-data/status` returned **200** with the deterministic `InvestIQ deterministic fixture` provider in `MOCK` mode. The Market Data screen rendered status, quote/candle fixture data, and disabled job status. |
| Untrusted Origin | **REJECTED**; GET `/api/v1/auth/session` with `Origin: https://untrusted.example` returned **403**. |
| Untrusted Host | **REJECTED**; the same endpoint with `Host: evil.example` returned **401**. |
| Credential exposure | **PASS**; the browser smoke fetch used `credentials: omit`; the observed local/session storage key lists were empty. The frontend auth state contains only status/mode/display information, and startup logs showed no credential or token values. |

The first Playwright response-listener attempt was inconclusive because the
page reload aborted in-flight feature requests. The subsequent in-page browser
fetches and rendered Market Data route both completed successfully. No
application code or configuration was changed for this smoke test. No remote
Turso, broker, AI, or market-data service was contacted.

## Validation results

| Command | Result |
| --- | --- |
| Maven `clean package` using Maven 3.9.11 and Java 21.0.13.1 | **PASS**; compilation and packaging succeeded; 103 tests passed, 0 failures, 0 errors, 0 skipped. The Spring context test used in-memory H2. |
| `npm.cmd run test -- --watch=false` | **PASS**; 55 tests passed across 26 files. |
| `npm.cmd run build` | **PASS**; Angular production bundle and lazy feature chunks generated. |
| Security/API regression checks | **PASS**; 31 Spring tests covered approved local-origin auth, protected endpoint access, CORS preflight, remote/untrusted request rejection, and unsafe profile/binding validation. |
| Local browser/API smoke test | **PASS**; see the dated results above. The VS Code Java debugger failure remains undiagnosed because its build output/logs were unavailable; the validated JAR started directly and browser/API checks passed. |
| `git diff --check` | **PASS** after source and documentation edits. |

Python pytest and live-provider integration tests are out of scope. No remote
service is contacted.

## Integration recommendation

The local security design, browser-origin/API flow, and read-only API access
passed both Spring regression tests and the live local browser smoke test.
Shared deployment still requires the configured OIDC provider and a future
Angular OIDC login flow; OIDC provider integration is intentionally not
included in this task.
