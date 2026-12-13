# InvestIQ Integration Validation

## Scope

This review covers the implemented Steps 5H–5L modules and their integration
with the existing Portfolio, Equities, Trading, and Risk foundations. Validation
used local deterministic fixtures and an in-memory H2 database only. No Python
repository, remote Turso database, broker, AI provider, market-data provider,
or notification-delivery service was contacted.

## Verified integration flows

### Routing and navigation

The root router lazily loads 14 feature routes and redirects `/` to
`/dashboard`. The visible shell follows GGHP's four primary workspaces
(Portfolio, Positions, Explore, Cart) and shows Equities, Debts, F&O, and
Mutual Funds subtabs on Explore routes. Angular-only routes remain available
from an additional-workspaces disclosure while their parity is unresolved.
Focused app tests verify the primary and Explore navigation; the production
build confirms lazy feature chunks compile. Source-based shell parity and
remaining screen gaps are tracked in
[UI_UX_PARITY.md](./UI_UX_PARITY.md); no screenshot comparison is claimed.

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
also share origin storage. Local mode remains single-user. This earlier
storage-only validation preceded the BFF implementation; end-to-end shared
login and cross-tab account switching are verified in the current BFF results
below.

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
  loopback and the request `Origin` is allowlisted. `GET /api/v1/auth/session`
  preserves local mode and returns an opaque shared storage scope derived
  server-side from verified OIDC issuer and subject claims. Shared browser
  mode uses Spring OAuth2 Login with Authorization Code + PKCE, a backend
  session, HttpOnly Secure cookie, CSRF-protected mutations, login/logout, and
  session-expiration handling. Angular never receives OAuth tokens.
- Shared bearer-token validation remains separate under
  `/api/non-browser/**`; JWT signature, issuer, expiration, and audience are
  validated there. Broker OAuth remains a separate provider flow. Broker state
  ownership now uses the verified stable owner resolver rather than a mutable
  display name.
- Unsafe local network binding, non-local origins, missing OIDC configuration,
  and unknown/conflicting security profiles fail application startup.
  Protected business routes remain authenticated. Only OAuth protocol routes
  and the session/CSRF status endpoints are anonymous.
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

The local no-login path remains loopback- and origin-bound. Shared browser BFF
behavior is implemented and verified against a deterministic local OIDC
provider in backend tests and the integrated Chromium browser. Shared
production readiness is **PARTIAL** until a real provider registration,
secret-managed client credentials, HTTPS origins/callback, durable shared
session strategy, IdP logout policy, and owner checks for any future
server-persisted personal resources are established.

## Shared BFF authentication implementation and validation (2026-12-12)

The approved shared-browser architecture is Spring Security OAuth2 Login with
Authorization Code + PKCE, verified OIDC identity, server-held authorized
client credentials, and a backend-managed HttpSession. Browser APIs use the
HttpOnly, Secure `INVESTIQSESSION` cookie; CSRF remains enabled for mutations.
Local mode remains the existing loopback-only, no-login flow. Stateless bearer
JWT clients are isolated under `/api/non-browser/**`.

The frontend now supports shared login/logout, session initialization,
unauthenticated/error states, in-memory CSRF headers, 401 expiration handling,
and token-free cross-tab session refresh. NgRx feature state and devtools
history reset when the verified scope changes; stale API responses are
discarded. IndexedDB retains the existing local database and uses opaque,
backend-derived account scope for shared users. The backend broker controller
uses the verified issuer/subject resolver as its owner ID; broker OAuth remains
separate from application authentication.

The test-only provider is bound exclusively to `127.0.0.1`, uses ephemeral RSA
keys, serves OIDC discovery/JWKS, issues signed ID tokens, checks client
authentication and PKCE verifier, and has no external-network dependencies.
HTTP is accepted only when the explicit `test` profile and mock-provider flag
are both set, and only for loopback issuer/frontend/callback URIs. Production
shared mode continues to require HTTPS. No real provider credentials, external
OIDC provider, Turso, broker, AI, or market-data service was used.

### Browser/API evidence

The test backend used the isolated in-memory H2 database and listened only on
`127.0.0.1:8080`; Angular served at `127.0.0.1:4200`. The mock OIDC provider
used a separate ephemeral loopback port. The manual Chromium smoke used only
synthetic accounts.

| Check | Result |
| --- | --- |
| Anonymous session handshake | **PASS**; `GET /api/v1/auth/session` returned HTTP 200 with `authenticated=false`, `mode=oidc`. |
| Authorization initiation and callback | **PASS**; backend initiation returned a redirect, the provider issued a code after validating S256 PKCE, and the callback returned the browser to the Angular origin. |
| Authenticated session and scope | **PASS**; browser `GET /api/v1/auth/session` returned HTTP 200, `authenticated=true`, and an opaque `account-<sha256>` scope. |
| CSRF handshake | **PASS**; browser `GET /api/v1/auth/csrf` returned HTTP 200 with `X-CSRF-TOKEN`; Angular logout succeeded using the in-memory token. |
| Session cookie | **PASS**; response header was `INVESTIQSESSION` with `Path=/; Secure; HttpOnly; SameSite=Lax`. The browser's `document.cookie` exposed no cookie. The cookie value was not recorded. |
| Protected API behavior | **PASS**; authenticated owner-scope read succeeded in MockMvc. After logout, browser session status was false and protected `GET /api/v1/market-data/status` returned HTTP 401. |
| Logout and cross-tab change | **PASS**; logout returned the app to sign-in. A second tab signed in as another synthetic account; the first tab revalidated the changed shared session, and logout there propagated to the other tab. |
| Browser storage/token exposure | **PASS**; localStorage and sessionStorage key lists were empty. OAuth access/ID tokens were not returned to Angular; the only client-held secret-like value was the transient CSRF token in service memory. |
| Untrusted Origin | **PASS**; the Spring CORS integration test rejected an untrusted Origin with HTTP 403 and emitted no allow-origin header. |

### Playwright automation status

Run `npm run test:e2e` from `frontend/`. The repository-owned Playwright Test
configuration starts Angular on `127.0.0.1:4200`, the shared-mode test BFF on
`127.0.0.1:8080`, and the local-mode backend on `127.0.0.1:8081`. The BFF
reuses `LoopbackMockOidcProvider` and `MockBffTestApplication`; it does not
duplicate the OIDC implementation. The harness compiles test sources and
resolves the test classpath in Maven offline mode, launches only local test
servers, disables scheduling, and terminates the child JVMs with the runner.
The test BFF uses in-memory H2, fresh ephemeral RSA signing keys, and synthetic
accounts. Each test receives a new browser context with empty storage state;
test data uses only isolated synthetic IndexedDB databases. A network fence
blocks non-loopback browser requests. No real identity provider, remote Turso,
broker, AI, or market-data service is contacted.

The test runner is `@playwright/test` 1.66.0 and uses Chromium 160.0.8195.19.
Install dependencies with `npm ci` and the browser with
`npx playwright install chromium` from `frontend/`. Traces and failure
artifacts are written only under the Git-ignored `frontend/test-results/`.

The automated browser scenarios cover synthetic OIDC login and PKCE parameters,
invalid state, anonymous/protected API behavior, token-exposure checks across
browser storage and NgRx DevTools state, session-cookie attributes and
post-login rotation, CSRF rejection and Angular logout, expired/invalidated
session rejection, idle and absolute expiry, account-scoped IndexedDB
separation and persistence, cross-tab logout, and trusted/untrusted local
Origin/Host behavior. Existing Angular tests cover rejection of a stale
IndexedDB read completing after a scope switch.

The Account A/Account B regression passes with its strict assertions: Settings
clears values on scope changes, rejects stale asynchronous reads, and refreshes
the current account's preferences when another tab saves them. The test also
verifies that both accounts' IndexedDB records remain present and separate.
The shared BFF uses HTTP only for the loopback mock provider, so Chromium
verifies the `Secure` cookie attribute but not cookie transport over a real
HTTPS ingress. Real IdP and deployment behavior remain unverified.

### Security regression coverage

The loopback OIDC integration suite verifies successful login, valid issuer
and client audience, signature validation, PKCE, invalid issuer, invalid
audience, invalid signature, expired ID token, tampered state, unauthenticated
API rejection, CSRF rejection/acceptance, logout/session invalidation, distinct
verified account scopes, and trusted-origin CORS. Separate tests retain
resource-server JWT audience/signature coverage and verify that mutable
display-name changes do not change the resolved owner ID.

### Remaining limitations and production requirements

- The default servlet session store is in-memory and single-instance. Shared
  multi-instance deployment requires a durable session store, revocation and
  invalidation policy, secure TLS termination, and operational cookie settings.
- The configured `SameSite` default is `Lax`; use `None` only when a genuinely
  cross-site frontend/API deployment requires it and HTTPS is enforced.
- Shared sessions now use a 30-minute idle timeout and an eight-hour absolute
  authenticated lifetime by default. The absolute deadline is not extended by
  activity and is enforced on the next authenticated request.
- The application validates HTTPS-facing OIDC/frontend/callback configuration,
  host-only cookie settings, cookie-only tracking, and positive compatible
  session lifetimes. It cannot verify TLS termination or network ingress from
  application configuration alone.
- Production deployment must terminate TLS at the app or trusted ingress,
  redirect HTTP to HTTPS, emit HSTS, strip untrusted forwarding headers, and
  prevent public direct access to the backend. No deployment/ingress manifest
  exists in this repository; these controls remain deployment blockers.
- Application logout invalidates the InvestIQ session but does not terminate
  the identity provider's SSO session.
- Current backend personal-data calculations are stateless. The broker OAuth
  state uses the verified owner ID but remains in-memory; production broker
  OAuth/token storage must remain disabled until encrypted durable storage and
  atomic owner-scoped state are provided. Future persisted personal APIs must
  enforce owner authorization server-side.
- IndexedDB account databases prevent accidental application-level mixing,
  not malicious same-origin access or inspection by another user sharing the
  same browser profile.
- Mock-provider tests do not establish production IdP readiness. A real issuer,
  client registration, HTTPS redirect URI, approved origins, client secret
  delivery, monitoring, and session operations remain deployment requirements.

### Validation results

- Playwright Chromium security suite: **PASS**; 7 passed, 0 failed,
  0 skipped, including the strict Account A/Account B Settings regression.
- Maven `clean verify`: **PASS**; 122 tests, 0 failures, 0 errors, 0 skipped.
- Angular `npm run test`: **PASS**; 27 test files and 69 tests.
- Angular `npm run build`: **PASS**; production bundle generated.
- `git diff --check`: **PASS**.

Overall readiness: **PARTIAL**. Mock OIDC validation is not a substitute for
real provider registration or confirmation of public TLS/ingress controls.

### GGHP shell and Portfolio checkpoint

InvestIQ was captured in fresh Playwright Chromium contexts at CSS viewport
sizes 1440x900 and 390x844, with `deviceScaleFactor: 1`. Browser requests
were restricted to `127.0.0.1` and `localhost`; no external requests were
allowed. Both pages returned HTTP 200 with no browser page errors, showed the
default Angel One selection and a disabled Connect action, and had no
horizontal overflow. Screenshots are saved under
`frontend/test-results/parity/` and are Git-ignored. These are InvestIQ
captures only: no GGHP reference screenshots were available, and the Python
application was not launched because safe runtime isolation from broker,
market-data, AI, notification, and trading side effects was not established.

| Check | Result |
| --- | --- |
| Focused Dashboard/Portfolio tests | **PASS** — 1 file, 4 tests. |
| Angular unit suite | **PASS** — 28 files, 78 tests (`npm test -- --watch=false`). |
| Angular production build | **PASS WITH WARNING** — `npm run build`; `dashboard.component.scss` is 4.64 kB, 641 bytes over the 4 kB component-style warning budget (8 kB error budget). |
| Playwright security suite | **BLOCKED / NOT RUN** — its synthetic BFF requires port 8080. Port 8080 is occupied by the identified local InvestIQ backend (PID 22684, `InvestiqBackendApplication --spring.profiles.active=local`), not the synthetic test BFF; it was left running. |
| GGHP visual comparison | **BLOCKED** — no source screenshots were available and Python was not launched. |
| `git diff --check` | **PASS**. |
| External services, personal browser databases, or Python files | Not accessed. |

The verified differences and remaining Portfolio gaps are tracked in
[UI_UX_PARITY.md](./UI_UX_PARITY.md). This checkpoint does not change
authentication behavior or enable broker connections.
