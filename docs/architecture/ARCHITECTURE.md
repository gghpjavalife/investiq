# InvestIQ architecture

## Architectural style

InvestIQ is a business-oriented modular monolith in a single repository.
Microservices and unnecessary abstractions are out of scope. Modules should
be independently understandable while sharing a deployable runtime.

## Backend organization

Business modules will include:

- dashboard
- portfolio
- marketdata
- equities
- trading
- mutualfunds
- brokers
- risk
- intelligence
- notifications
- settings
- scheduling

Cross-cutting concerns belong in `security`, `config`, and `shared`.

Controller, service, repository, model, entity, DTO, and mapper packages
should be used only where needed. REST contracts must not expose JPA entities.

## Frontend organization

The frontend will use feature-first organization under:

- `core`
- `shared`
- `features`

Business features include dashboard, portfolio, market data, equities,
trading, mutual funds, brokers, risk, intelligence, notifications, and
settings.

NgRx owns shared application state. Angular services own API communication and
local persistence. Angular Signals own appropriate local component state.

## Data boundaries

IndexedDB is the source for local-first personal portfolio state. Shared
market data is read from backend-owned Turso access. Shared deployments
require server-side authorization and isolation.

## Quality properties

The architecture prioritizes maintainability, testability, security,
performance, separation of concerns, and precise financial behavior.

## Verified persistence proof

The isolated POC at `backend/persistence-poc/` passed Java 21, Spring Boot
3.5.7, Spring Data JPA, Hibernate 6.6, Flyway, CRUD, commit, rollback,
pagination, sorting, unique constraint, and connection recovery tests using
an isolated SQLite file and the Hibernate SQLite community dialect.

Remote Turso Cloud verification is blocked. Turso's official Java JDBC project
is not currently published to Maven Central and requires a native build plus
local Maven publication. No isolated Turso URL or auth token was available,
and no production credentials or existing database were used.

## Step 4 security and local-first foundation

Spring Security remains enabled. Local mode is a stateless, single-user
experience bound to `127.0.0.1`, a loopback request peer and `Host`, and an
exact allowlisted browser `Origin`. It requires no application login, secret,
or session cookie. These checks are a local-machine trust boundary, not
per-operating-system-user authentication.

Shared browser mode uses Spring Security OAuth2 Login and the Authorization
Code flow with PKCE. Spring validates the OIDC response and retains authorized
client credentials server-side in the authenticated session. Browser APIs
authenticate through an HttpOnly, Secure session cookie; CSRF protection
remains enabled for mutations. Login failure is returned as a generic frontend
state, logout invalidates the application session, and session expiry is
detected on the next session check or protected API response. OAuth tokens are
never returned to Angular. `GET /api/v1/auth/session` reports status and a
non-secret storage scope; the CSRF endpoint returns a session-bound CSRF value
that Angular keeps only in service memory. Authenticated sessions rotate their
identifier at login, expire after 30 minutes idle or eight hours absolute by
default, and are tracked only by a host-only cookie. Session and CSRF responses
are marked `Cache-Control: no-store`.

The shared browser chain authenticates `/api/**` and `/actuator/**`, except
the narrowly scoped session/CSRF and OAuth protocol endpoints. Stateless
bearer-JWT clients, when authorized, are isolated under
`/api/non-browser/**`, with issuer, signature, expiry, and audience validation.
They do not share the browser session chain. CORS uses explicit origins and
credentials only; startup rejects unsafe production origins, callbacks,
cookie policy, profiles, and missing OIDC configuration.

Verified identity scopes are derived server-side from OIDC issuer and subject.
The same resolver supplies stable owner IDs to broker authorization state;
broker OAuth remains separate from application login. Feature storage callers
cannot provide an account identifier. Local scope continues using the existing
`investiq-local` IndexedDB database without migration or deletion. Auth scope
changes clear all NgRx feature state and devtools history, refresh other tabs
through a token-free BroadcastChannel message, and discard stale API/storage
operations.

OIDC browser behavior is covered by a deterministic loopback-only test
provider with ephemeral signing keys, discovery/JWKS, authorization code,
PKCE, and negative ID-token cases. The test-only HTTP exception is available
only with the `test` profile and explicit mock-provider flag, and is restricted
to loopback URIs. Production shared mode requires HTTPS.

Shared deployment configuration rejects non-HTTPS frontend, issuer, and
callback URLs; URL-based session tracking; configured cookie domains; insecure
cookies; and invalid idle/absolute timeout settings. TLS must be terminated by
the application or a trusted ingress that redirects HTTP to HTTPS, emits HSTS,
strips client-supplied forwarding headers, and restricts direct access to the
backend. No ingress/deployment manifests are part of this repository, so these
network controls remain deployment prerequisites rather than app-verified
facts.

The browser profile is not a security boundary between mutually untrusted
same-origin scripts or users sharing a browser profile: IndexedDB databases
are enumerable by same-origin JavaScript. No server-persisted owner-owned
portfolio repository currently exists; future shared personal-data endpoints
must enforce owner authorization using the verified owner resolver. Shared
session storage is in-memory by default and is suitable only for a single
backend instance until a durable, shared session store and revocation policy
are selected. IdP single logout is not implemented; application logout clears
the InvestIQ session only.

Backend infrastructure also includes reusable `ApiResponse` and `ApiError`
contracts, Bean Validation, and centralized exception handling. Secrets belong
in environment variables or secret managers, never source control, NgRx,
IndexedDB, browser storage, or logs. Personal data uses an IndexedDB store
interface with an external-free in-memory test implementation.

## Step 5G broker integration boundary

The `brokers` module defines read-only capability, account, holdings, position,
and connection contracts for Upstox, Zerodha, Angel One, Dhan, and a
custom operator-configured adapter. Broker-specific payload mappers produce
the existing Portfolio `HoldingInput` model and use `PortfolioCalculationService`;
they do not duplicate portfolio calculations or expose credentials.

Live provider HTTP, authorization-code exchange, token storage, and order
execution are disabled. The backend's default broker client returns an explicit
service-unavailable error. `BrokerCredentialVault` is an interface only, and
the OAuth state repository is an in-memory local implementation; a shared
deployment must provide encrypted credential storage and a durable,
atomic, user-scoped state store before enabling callbacks or synchronization.
OAuth state is random, stored by digest, bound to the authenticated owner and
broker, expires after five minutes, and is consumed once. Callback codes are
not exchanged or persisted.

## Step 5H AI response processing

The `intelligence` module provides a protected, stateless analysis endpoint and
framework-independent response normalization. Its Python-parity fixture covers
legacy assessment defaults, strict assessment validation, target filtering,
confidence and geometry checks, calculated risk/reward, and sector fallback.
The existing Risk ticker-sector map remains authoritative.

Only a local fixture-backed `MockAiProviderAdapter` is registered. There are no
provider prompts, outbound AI clients, remote AI calls, or persistence. The
credential-provider interface is a contract only and has no implementation.
Angular's lazy Intelligence feature holds analysis presentation state only;
requests and NgRx state contain no AI keys or credentials.

## Step 5I mutual-fund holdings

The `mutualfunds` module exposes an authenticated, stateless NAV valuation
endpoint. It validates the verified Python mutual-fund fields and delegates
holdings valuation and P&L to `PortfolioCalculationService`; no JPA entity,
Turso repository, broker client, live NAV source, or scheduler is used.

Angular keeps personal fund rows in the local IndexedDB store and component
state. NgRx contains only the aggregate mutual-fund summary intended for
cross-feature consumption. The feature accepts manually supplied NAV values;
it does not fetch or synchronize holdings from a provider.

## Step 5J watchlists and research cart

The watchlist is one ordered, local-first equity symbol list, seeded with the
verified Python scanner defaults. Symbols are added from scanner rows and
duplicates are case-insensitive; no external symbol catalog is queried. The
watchlist is passed as the Stage 0 scanner universe, while quotes and all
external data maps remain empty until a market-data integration is approved.

The research cart stores personal, ordered scanner snapshots in IndexedDB.
Ticker identity is case-insensitive. Re-adding an item refreshes its signal
and snapshot without changing its edited quantity. The existing Trading
quantity-validation API is reused before quantity saves and review. Review is
display-only and never places or submits an order. Estimates use only a saved
positive scanner price, require one known currency for totals, and do not
perform currency conversion.

Watchlist and cart state remain feature-local Signals; no NgRx state,
persistence backend, new business API, broker access, market-data call, or
scheduler is introduced.

## Step 5A portfolio foundation

The first business module is `portfolio`. It contains framework-independent
calculation models and a `BigDecimal` service, typed read-only DTOs, and a REST
calculation endpoint. No JPA entity or Turso persistence repository is added.

The Angular Portfolio feature uses model, service, store, and view folders.
NgRx owns shared portfolio state. API and IndexedDB storage services remain
separate. The holdings table and summary are responsive and use Angular
Material/CDK. No broker or trading functionality is implemented.

## Step 5K settings and notifications

Application notification preferences contain only three booleans and are
stored in the browser's local IndexedDB settings store. Storage reads validate
the supported fields; writes project only those fields. Email addresses,
phone numbers, broker tokens, and AI API keys are not collected or persisted.
The protected settings validation endpoint is stateless and does not persist
preferences on the backend.

The authenticated Notifications API delegates Market Exit calculations to
the Risk module and defaults to the verified 3.0 ATR multiplier. The
high-water mark is an explicit request input; backend evaluation does not
fetch quotes or retain portfolio/high-water state. The Angular preview accepts
manually supplied values only. In-app alert history remains in browser memory
for the active application session and is not sent to or stored by the backend.
Email and WhatsApp channels report `DISABLED`; no external sender is invoked,
no scheduling is activated, and notification delivery must not be enabled
until authorization, owner-scoped history, provider configuration, and secure
secret handling are implemented.

## Step 5L market data and Java scheduling

The `marketdata` module defines provider-neutral quote, instrument, metadata,
and OHLCV contracts. Upstox quote/history and Yahoo chart payload adapters
normalize the verified Python response shapes. The only registered provider
is a deterministic in-memory fixture adapter; no exchange, broker, Yahoo,
Turso, or other network client is active. `MarketDataSnapshotRepository` is
the persistence boundary; its current implementation is in-memory.

Quote freshness defaults to the Python 180-second TTL; expired snapshots are
returned with `STALE` metadata, while future-dated snapshots are rejected.
Indian market hours use `Asia/Kolkata`, weekdays, and inclusive 09:15–15:30
boundaries. A holiday-calendar interface is provided, but the default
weekday-only calendar has no holiday data and reports that limitation.

Java scheduling is guarded by `investiq.scheduling.enabled=false` and the
market-data job itself is separately disabled. No scheduled triggers or job
execution endpoint are registered. Authenticated `GET /api/v1/scheduling/jobs`
is read-only. The execution coordinator defines transient retries, idempotency,
and overlap prevention, backed only by an in-memory repository. This is a
local foundation, not a distributed lease implementation; a shared deployment
must supply a durable atomic repository before enabling jobs. Existing Python
job ownership is unchanged, so Java does not run duplicate scanner jobs.
Angular displays fixture freshness and job status only; it cannot start jobs.
