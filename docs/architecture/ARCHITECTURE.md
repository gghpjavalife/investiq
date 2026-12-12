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

The backend uses Spring Security in stateless API mode. The API and Actuator
require authentication. Local development may use HTTP Basic, while shared
deployment may enable JWT/OIDC. CORS is restricted to configured frontend
origins. CSRF is disabled only for stateless API authentication.

Backend infrastructure includes secure CORS, reusable `ApiResponse` and
`ApiError` contracts, Bean Validation, and centralized exception handling.
Secrets belong in environment variables or secret managers, never source
control or browser state.

The frontend provides Angular HttpClient and a reusable HTTP error interceptor.
Authentication is abstracted and defaults to anonymous mode; login remains
optional. Personal data uses an IndexedDB store interface with an external-
free in-memory test implementation.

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

## Step 5A portfolio foundation

The first business module is `portfolio`. It contains framework-independent
calculation models and a `BigDecimal` service, typed read-only DTOs, and a REST
calculation endpoint. No JPA entity or Turso persistence repository is added.

The Angular Portfolio feature uses model, service, store, and view folders.
NgRx owns shared portfolio state. API and IndexedDB storage services remain
separate. The holdings table and summary are responsive and use Angular
Material/CDK. No broker or trading functionality is implemented.
