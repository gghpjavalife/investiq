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
preferences retain their existing object stores in `investiq-local` for the
fixed local single-user scope. OIDC account scopes use separate databases
named from a backend-generated opaque scope; feature callers cannot supply a
database or account identifier. The storage layer rejects operations when no
verified scope is active or when the scope changes during an operation. The
persistence regression suite verifies that writes resolve only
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

### Real-browser IndexedDB validation (2026-12-12)

Playwright ran in the integrated Chromium browser (Chrome 150.0.7871.250,
Electron 43.8.13) on Windows against an isolated fixture origin,
`http://127.0.0.1:43179`. The fixture served the current
`IndexedDbPersonalDataStore` implementation transpiled from source with only
its Angular decorator/type imports removed. It did not load the InvestIQ app
origin or open the application's `investiq-local` database. All records used
the unique synthetic database
`investiq-browser-1797074176006-7cb68910377cf8`; that database and its
synthetic backup database were deleted after validation.

| Scenario | Result |
| --- | --- |
| Reload persistence | **PASS**; a synthetic portfolio record was written, the page was reloaded, and a newly instantiated store read the same value. |
| Schema upgrades | **PASS**; adding a store via an external version-2 upgrade preserved the existing portfolio value. The application store then added another object store (version 3); prior values and both new stores remained readable. |
| Multiple tabs / concurrent writes | **PASS**; two same-origin tabs each committed eight writes concurrently; all 16 distinct records were subsequently readable. |
| Transaction abort / recovery | **PASS**; a write was aborted after its request succeeded, the store rejected the operation and the aborted key was absent; a subsequent write/read succeeded. |
| Quota error / recovery | **PASS, simulated**; `put` was made to throw a `QuotaExceededError`; the store rejected it and a subsequent write/read succeeded. Actual browser quota exhaustion was not forced because it would require consuming unpredictable storage. `navigator.storage.estimate()` was available at the fixture origin (15,784 bytes used of an estimated 3,136,929,538-byte quota at test time). |
| Per-account isolation at the time of this earlier check | **NOT PROVIDED**; a synthetic record labelled as account A was readable from a peer tab in the same origin. The account-aware implementation is validated separately below. |
| Export/import feasibility | **PASS for JSON-compatible records**; a JSON snapshot of three synthetic object stores (20 records, including one empty store) was restored to a fresh synthetic database. Store names and all key/value records matched; the serialized snapshot was 839 bytes. A production backup format still needs versioned metadata, validation, integrity checks, and policy for future schema migrations. |

No existing browser data was read, cleared, or modified. The browser test server
was stopped after cleanup. No production application behavior was changed for
this validation.

### Account-aware IndexedDB validation (2026-12-12)

Playwright ran in the integrated Chromium build against a fresh, isolated
fixture origin at `http://127.0.0.1:43227`. It loaded the current
`IndexedDbPersonalDataStore` source with Angular DI metadata removed and a
test-only authentication provider. Account scopes were synthetic values in
the exact format accepted from the backend; backend unit tests separately
verify that production OIDC scopes derive from the verified issuer and
subject. No production origin or pre-existing browser database was opened.

| Scenario | Result |
| --- | --- |
| Local compatibility and reload | **PASS**; a unique synthetic key in the legacy `investiq-local` database remained readable after reload, then was removed. |
| Legacy schema upgrade | **PASS**; a synthetic record survived an external version-1-to-2 upgrade; the cached connection closed and reopened. The key was then removed. |
| Account switching | **PASS**; A and B used distinct `investiq-account-<opaque-id>` databases. Switching A→B did not return A's record; switching back returned A's data, while B retained only B's record. |
| Stale operation during switch | **PASS**; a read started under A and completed after changing to B rejected instead of returning a value. |
| Two-tab isolation and concurrent writes | **PASS**; two same-origin tabs held different account scopes; B could not read A's record, and each tab committed five concurrent writes to its own account database. |
| Cleanup | **PASS**; all five synthetic account databases were deleted and the local synthetic key was removed. Only empty synthetic schema stores remained in the isolated test origin. |

This prevents accidental cross-account reads through application storage
APIs; it is not protection against malicious same-origin JavaScript, which can
open any IndexedDB database for the origin. Users sharing one browser profile
also share origin storage. Local mode remains single-user. The Angular OIDC
login flow is not implemented, so shared-account browser login and
end-to-end account switching remain unverified.

### Account-scope regression validation (2026-12-12)

- Backend `mvn clean verify`: **PASS**, 106 tests, 0 failures, 0 errors,
  0 skipped; package completed successfully.
- Angular `npm test -- --watch=false`: **PASS**, 26 test files and 62 tests.
- Angular production `npm run build`: **PASS**.
- `git diff --check`: **PASS** after the final documentation edits.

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
  loopback and the request `Origin` is allowlisted. The protected
  `GET /api/v1/auth/session` returns `local` for the fixed local identity or an
  opaque scope derived server-side from a verified OIDC JWT issuer and
  subject. Angular validates the scope and stores no credentials or tokens.
  Shared mode requires
  OIDC JWT, an HTTPS issuer, and explicit HTTPS origins. The Angular OIDC login
  provider is not implemented yet.
- Unsafe local network binding, non-local origins, missing OIDC configuration,
  and unknown/conflicting security profiles fail application startup.
  `/api/**` and `/actuator/**` remain authenticated and no sensitive endpoint
  was changed to `permitAll`.
- Local access is an equivalent loopback-and-origin access control, not
  per-operating-system-user authentication. The local machine is the trust
  boundary. Local personal data remains shared by the single local identity.
- Broker connect, callback, and sync use the authenticated principal as the
  owner identifier. A valid OAuth callback remains
  `ACCEPTED_EXCHANGE_DEFERRED`; no provider exchange or secure token vault is
  enabled. Other current calculation APIs are stateless and do not persist
  user records.
- Authenticated local-first records are routed to account-specific IndexedDB
  databases using the server-issued opaque scope; local records remain in
  `investiq-local` without migration. This prevents accidental cross-account
  reads through application storage APIs, but is not a security boundary
  against same-origin JavaScript. Separate accounts sharing the same browser
  profile can inspect each other's IndexedDB databases. Shared deployment must
  keep backend owner checks authoritative.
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

## OIDC browser/BFF implementation assessment (2026-12-12)

The existing shared profile is a stateless OAuth2 Resource Server. Its filter
chain disables CSRF, sets `SessionCreationPolicy.STATELESS`, and allows CORS
without credentials. No OAuth2 client dependency/registration, authorization
callback, session cookie, login/logout route, or CSRF token flow exists.
Angular initializes from `/api/v1/auth/session` but has no login flow or bearer
token handler. Therefore the currently implemented shared bearer API cannot
provide the requested browser BFF login without a material security
architecture change.

The BFF also changes the authenticated principal type: account-scope
derivation currently accepts only a verified `JwtAuthenticationToken`, while
an OAuth2 client session uses an OIDC user principal. A reviewed mapping is
needed before using the OIDC subject for storage scope and server-side owner
authorization. Session persistence, cookie attributes, CSRF configuration,
logout/revocation, session expiration, and cross-tab session invalidation
policies also require explicit design.

The current Angular state and scope synchronization is per tab. A tab that
has not reinitialized its session can retain stale in-memory state after
another tab's identity changes; storage operations within that tab still
reject a scope change once the tab's authentication state is updated. No
cross-tab identity broadcast or session refresh was added because there is no
backend browser session to revalidate.

**No OIDC login/logout flow or mock authorization server was added.** A mock
that skips JWT verification or stands in for browser session/CSRF behavior
would not validate the requested security properties. The approved independent
scope is the existing signed bearer-JWT resource-server path: it now requires
configured issuer and audience and uses Spring's JWK signature validation.
The integration test served a synthetic JWK set from a loopback-only
test-server and signed tokens with ephemeral test RSA keys. This verifies the
shared resource-server filter chain, but is not a complete OIDC provider:
there was no discovery document, authorization-code endpoint, browser login,
or real identity provider. No external service or production credential was
used. The existing browser fixture validates storage scopes but does not
exercise OIDC browser login.

### Validation for this assessment

- Backend `mvn clean verify`: **PASS**, 113 tests, 0 failures, 0 errors,
  0 skipped; package completed successfully. New shared-mode tests cover a
  valid signature, missing authentication, wrong issuer, wrong audience,
  expired token, invalid signature, and distinct scopes for distinct verified
  subjects. Local profile regression tests remain passing.
- Angular `npm.cmd test -- --watch=false`: **PASS**, 26 test files and 62 tests.
- Angular production `npm.cmd run build`: **PASS**.
- `git diff --check`: **PASS**.
- Playwright OIDC login/logout and session-cookie checks: **NOT RUN**; the
  existing repository has no Playwright authentication suite and no BFF
  session endpoints. The prior isolated Playwright test covered IndexedDB
  scope separation only.

### Remaining requirements before browser OIDC

- Approve the BFF/session-cookie architecture and the persistence/invalidation
  model for sessions.
- Configure a real deployment issuer, audience, client registration, redirect
  URIs, and secret-manager-backed client credentials; keep those values out of
  source control and browser state.
- Add CSRF-protected state-changing requests, OAuth2 callback/logout handling,
  account-principal mapping, and owner-isolation tests.
- Add an isolated, test-only signed OIDC/JWKS fixture and Playwright coverage
  for login, logout, expiration, account switching, reload, and multiple tabs.
