# Step 5G Read-Only Broker Integration

## Delivered

- Added capability-based broker adapters for Upstox, Zerodha, Angel One, Dhan,
  and a custom read-only broker.
- Mapped provider account, holdings, and positions shapes into the existing
  Portfolio calculation input and reused `PortfolioCalculationService`.
- Added authenticated broker capability, connection initiation, OAuth callback,
  and read-only synchronization contracts.
- Added owner-bound, five-minute, single-use OAuth state stored as a digest.
- Added a credential-vault interface and a disabled default read-only client.
- Added custom broker HTTPS host allow-list and endpoint-path validation.
- Added Angular Brokers route, Material cards, status/capability display,
  connection/sync controls, and feature-specific NgRx state. NgRx receives no
  OAuth state, credentials, or access/refresh tokens.
- Updated architecture, security, and Python migration documentation.

## Safety and integration boundary

- No live broker HTTP, authorization redirect, token exchange, remote database,
  or credential storage is active.
- The default synchronization client returns HTTP 503 with
  `BROKER_INTEGRATION_UNAVAILABLE`. Mocked service tests prove owner scoping and
  Portfolio calculation reuse.
- OAuth callback validation does not exchange or retain provider codes.
- The in-memory OAuth state repository is for local single-instance use only.
  Shared deployment requires a durable atomic state store, encrypted
  user-scoped credential vault, provider clients, and explicit tenant mapping.
- Dhan/Angel One market quote enrichment and Dhan NSE instrument filtering are
  not live-verified. Custom adapter endpoint policy is implemented, but no
  custom HTTP client is enabled.
- No order or execution capability exists.

## Validation

- Backend: Maven `test` — **43 tests, 0 failures, 0 errors, 0 skipped**.
- Frontend: `npm test -- --watch=false` — **12 test files, 14 tests passed**.
- Frontend: `npm run build` — **passed**.

## Recommendation

**FOUNDATION PASS / LIVE INTEGRATION BLOCKED.** Adapter contracts, mapping,
OAuth state checks, ownership propagation, frontend state boundaries, and
no-network defaults are verified locally. Do not enable broker connectivity
until provider-specific clients and secure shared credential/state storage are
implemented and tested against isolated broker fixtures.
