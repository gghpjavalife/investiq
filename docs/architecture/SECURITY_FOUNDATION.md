# Security foundation

## Backend

- Spring Security remains enabled in both supported profiles. Protected
  application APIs and Actuator require authentication. Only the OAuth
  protocol endpoints and the session/CSRF status endpoints are anonymous.
- The default `local` profile binds only to the literal loopback address
  `127.0.0.1`. It creates a local single-user authenticated principal only for
  requests from a loopback peer with a loopback `Host` and an exact configured
  local frontend `Origin`.
- Local access is an origin- and loopback-bound access control, not a
  per-operating-system-user identity. The local machine is the trust boundary;
  it does not protect against malicious software running as that local user.
- Shared browser traffic uses Spring Security OAuth2 Login with the OIDC
  Authorization Code flow and PKCE. Spring validates state, nonce, issuer,
  audience, expiry, and ID-token signature using the provider's discovery and
  JWK metadata. OAuth access/refresh credentials are retained server-side;
  they are not returned to Angular.
- Shared browser APIs use a backend-managed HttpSession and the
  host-only `INVESTIQSESSION` cookie (`Path=/`, `HttpOnly`, `Secure`,
  cookie-only tracking, and configurable `SameSite`, default `Lax`). The
  application does not configure a cookie `Domain`. Session fixation
  protection rotates the identifier after authentication. The default idle
  timeout is 30 minutes and the default absolute authenticated lifetime is
  eight hours; the absolute deadline is recorded at successful login and
  checked on each authenticated request. Expired sessions are invalidated and
  their security context is cleared. Session and CSRF responses use
  `Cache-Control: no-store`. CSRF protection is enabled for browser mutations;
  `GET /api/v1/auth/csrf` provides the in-memory token contract consumed by
  Angular.
- `POST /api/v1/auth/logout` is CSRF-protected, invalidates the session, clears
  authentication, and expires the session cookie. This is application logout;
  it does not terminate the identity provider's own browser session.
- Shared stateless bearer-token clients, if authorized, use a separate
  `/api/non-browser/**` filter chain. It validates JWT signature, issuer,
  expiration, and configured audience and never falls back to browser-cookie
  authentication.
- CORS allows only configured frontend origins. Browser credentials are enabled
  only for those exact origins; wildcard CORS is not used.
- Sensitive configuration is read from environment variables or secret stores.
- Actuator details are not exposed.
- Centralized exception handling returns a stable API error shape.
- Bean Validation rejects invalid request values.
- Structured logs exclude request bodies and secret values.

Startup requires exactly one supported security profile and rejects unsafe
binding, missing OIDC configuration, unapproved origins, insecure production
callbacks, insecure cookie settings, URL-based session tracking, any configured
cookie `Domain`, and invalid idle/absolute timeout values. A test-only
exception accepts HTTP only for loopback OIDC fixtures when both the `test`
profile and explicit `investiq.security.mock-oidc-enabled=true` flag are
active; production configuration continues to require HTTPS.

The servlet session implementation is currently in-memory and single-instance.
Before horizontal scaling, configure a durable shared session store, session
revocation/invalidation behavior, and secure proxy/TLS settings. Such a store
will contain Spring Security authentication and authorized-client state and
must have access controls, encryption at rest, expiration, and a revocation
policy. Production HTTPS requires TLS at the app or trusted ingress, HTTP to
HTTPS redirects, HSTS at the public edge, removal of inbound client-supplied
forwarding headers, and network restrictions preventing direct public access
to the backend. The current repository has no ingress/deployment manifests and
cannot verify those network controls. Production readiness also requires a
real provider registration, approved issuer/audience, secret-manager-backed
confidential client credentials, and registered HTTPS callback/origins.
Mock-provider tests do not establish production IdP or ingress readiness.

The repository-owned Playwright suite runs Chromium against loopback-only
Angular, a shared-mode BFF using the existing synthetic OIDC provider, and the
local-mode backend. It uses fresh browser contexts, ephemeral provider keys,
synthetic identities, in-memory H2, and disabled scheduling; requests to
non-loopback hosts are blocked. Coverage includes Authorization Code + PKCE,
state rejection, protected APIs, cookie attributes and rotation, CSRF, logout
and session expiry, account-scoped IndexedDB, cross-tab logout, and local-mode
Origin/Host boundaries. It does not establish production IdP, HTTPS ingress,
or real-browser HTTPS cookie transport readiness.

## Frontend

- Angular HttpClient is centrally configured.
- HTTP failures are normalized through a reusable interceptor.
- Authentication initializes from `GET /api/v1/auth/session`. The shared
  endpoint may return an unauthenticated OIDC state so Angular can present a
  backend login link; local mode retains its no-login loopback handshake.
  Shared browser requests use the ambient HttpOnly session cookie; local mode
  does not rely on cookie authentication. Angular state holds authentication
  status, mode, non-sensitive display information, and the opaque storage
  scope; it never holds OAuth tokens, client secrets, broker credentials, or
  AI keys.
- Mutating shared-mode requests include the CSRF header from a private,
  in-memory service value. HTTP 401 on a protected API clears the active scope
  and exposes a session-expired state. The token is not added to NgRx, browser
  storage, URLs, or logs.
- The local API base URL uses `127.0.0.1`; browser requests must originate from
  an explicitly allowed local frontend origin.
- NgRx stores application state only, never credentials or API tokens. A
  verified account-scope change resets every in-memory feature slice and
  devtools history. A `BroadcastChannel` sends only a generic session-changed
  signal between same-origin tabs; each tab revalidates the session itself.
- Late API responses are discarded when the verified scope changes. IndexedDB
  operations already assert that their scope is still current before
  returning values or completing writes.
- IndexedDB storage APIs accept no database name or account identifier from
  feature callers. They resolve the active scope only from the authenticated
  session response. The fixed local scope continues using the existing
  `investiq-local` database and its current stores without moving or deleting
  records. OIDC account scopes use a separate database derived from an opaque
  identifier generated by the backend from the verified JWT issuer and
  subject.
- Authentication scope changes invalidate pending storage operations, clear
  personal NgRx summaries, and unmount feature views until authentication is
  confirmed again. Authentication tokens and secrets are never persisted in
  IndexedDB.
- Settings clears its form when the verified scope changes or expires, and
  discards asynchronous preference reads and writes from earlier scopes.
  Successful preference writes publish a scope-tagged change notification to
  open same-origin tabs; each Settings view reloads only when that scope is
  currently verified. Notifications carry no preference data and do not delete
  either account's IndexedDB records.
- API URLs are environment-specific.

The database split is an application-level separation against accidental
cross-account reads, not a security boundary: same-origin JavaScript can
enumerate and open every IndexedDB database for that origin. Accounts sharing
one browser profile also share that origin's storage. Local mode remains
single-user. The current backend APIs primarily perform stateless calculations;
the broker OAuth-state boundary uses an owner ID derived from verified issuer
and subject. Any future backend-persisted personal resource must enforce this
verified owner on every read/write and must not rely on IndexedDB namespaces.
Shared browser profiles cannot protect data from malicious same-origin code.

## Configuration

Local mode requires no username, password, API key, or session secret. Its
frontend origins are configured in `application-local.yml`. Shared mode
requires explicit deployment configuration:

- `INVESTIQ_ALLOWED_ORIGINS` (comma-separated HTTPS origins)
- `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`
- `INVESTIQ_OIDC_AUDIENCE` (required audience for non-browser JWT clients)
- `INVESTIQ_OIDC_CLIENT_ID`
- `INVESTIQ_OIDC_CLIENT_SECRET` (secret-manager/environment only)
- `INVESTIQ_OIDC_REDIRECT_URI` (fixed HTTPS callback ending in
  `/login/oauth2/code/investiq`)
- `INVESTIQ_FRONTEND_URL` (one approved HTTPS origin)
- `INVESTIQ_SESSION_IDLE_TIMEOUT` (default `30m`)
- `INVESTIQ_SESSION_ABSOLUTE_TIMEOUT` (default `8h`, must exceed idle timeout)
- `INVESTIQ_SESSION_COOKIE_SAME_SITE` (`Lax` by default; `None` only for
  explicitly approved cross-site HTTPS deployments)

Unsafe local binding, wildcard/non-local local origins, missing OIDC
configuration, and unknown or conflicting security profiles cause startup to
fail. No credentials or real identity-provider configuration are present in
the repository.

The H2 development database is isolated in memory and is not Turso.

The encrypted broker credential vault is enabled by `application-local.yml`
only when the `local` profile is active. Other profiles do not load this
setting, and the vault configuration rejects attempts to enable the SQLite
implementation outside local mode. Unless
`INVESTIQ_BROKER_VAULT_KEY_BASE64` supplies an existing external key, local
startup generates a cryptographically secure 32-byte AES key once and stores
its raw bytes outside the repository at
`${user.home}/.investiq/vault-key/broker-vault.key`. The key directory and file
are restricted to the current OS user with owner-only POSIX permissions or a
Windows ACL; startup fails closed if the file system cannot enforce those
permissions or the path is owned by another user. The generated key is reused
across restarts and is never logged or returned through an API.

The dedicated SQLite file remains at
`${user.home}/.investiq/broker-vault.sqlite3` unless
`INVESTIQ_BROKER_VAULT_DATABASE_PATH` selects another path. If both the key
file and external key are missing while a database file exists, startup
refuses to generate a replacement, preserving existing vault data. Existing
`INVESTIQ_BROKER_VAULT_KEY_BASE64` deployments remain supported; when both an
external key and key file exist, they must match. A wrong key is detected
during startup when encrypted records exist, and credentials are not made
available. With an empty vault there is no ciphertext against which to
distinguish a syntactically valid but unintended 32-byte key. Replacing or
losing the key makes existing records undecryptable; key backup and rotation
must be planned externally. The key is not stored in the database.

## Broker integration

Broker API routes remain behind the existing authentication policy. The
authenticated principal is resolved to an owner scope for reads. Broker
credentials and tokens are never returned by REST or put in Angular/NgRx.
The local principal is the single local user; shared owner isolation uses the
authenticated OIDC principal. Broker OAuth state and provider authorization
remain separate from application authentication.

`BrokerCredentialVault` has one local implementation backed by an isolated
SQLite file using the verified Xerial SQLite JDBC `3.49.1.0` driver. Credential
field payloads are encrypted with AES-256-GCM using a fresh 96-bit nonce; the
owner, broker, format version, and expiry are authenticated as associated
metadata. Expired records are not returned; updates replace one owner/broker
record, and revocation deletes it. The vault requires a `VerifiedOwnerScope`
created by `AuthenticatedOwnerResolver`, not a request-supplied owner ID.
Credentials are not exposed through a REST controller. The vault is opt-in
and broker operations remain unavailable until the vault and the provider
configuration are enabled; shared-mode credential storage is not enabled.

SQLite application/schema identifiers prevent initialization inside a
non-empty database belonging to another application. The database receives
owner-only POSIX permissions where supported; on Windows its access continues
to inherit the configured database directory's ACL. The separate key
directory and key file receive explicit current-user-only permissions/ACLs.
Python GGHP databases and credentials are not read or migrated. SQLite/JPA
behavior was verified separately by the isolated persistence POC; this vault
uses the same SQLite JDBC driver through a dedicated JDBC store, not JPA, and
does not change the application's in-memory H2 database. The vault interface
is the boundary for a future storage implementation. Remote Turso compatibility
remains unverified and is not used by this local vault.

Broker OAuth initiation, authorization-code/token exchange, refresh where
implemented, status, and disconnect are available for the configured Upstox,
Zerodha, and Dhan flows. Provider app credentials can be read from the
existing encrypted vault configuration saved through User Settings, with
server-side environment configuration retained as a fallback. Tokens and saved
provider configuration share the opt-in encrypted local vault; the read-only
client retrieves them using a `VerifiedOwnerScope`, and Angular receives only
configuration/connection status, calculated holdings, cash, and non-sensitive
diagnostics. OAuth initiation and credential persistence require explicit
consent. Manual read-only HTTP synchronization is implemented for Upstox,
Zerodha, and Dhan, including quote retrieval needed by the current
normalization adapters. Provider requests are user-triggered; the client
contains no order-placement path. These endpoints were exercised only with
mocked responses, not real provider credentials or live endpoints. Angel One
and custom-provider authentication/synchronization remain unavailable, as do
broker mutual-fund feeds and per-feed partial-refresh diagnostics.
Auto-refresh is not enabled. The existing vault remains local-profile-only;
shared-mode credential storage is not enabled.

User Settings stores only broker profile choices and the explicit consent
preference in the existing account-scoped IndexedDB settings record. Provider
secrets are transient in the Settings form for the save request and are never
written to IndexedDB or NgRx, nor returned in API responses. The backend
accepts credential writes only for the verified local owner and only when the
request includes explicit consent. Configuration update replaces prior
provider tokens, per-provider removal and consent withdrawal delete local
vault records, and OAuth disconnect clears tokens while retaining configured
app credentials. These deletion paths do not call provider revocation APIs.
Sensitive storage is unavailable in shared/OIDC mode. The server response
reports availability and configured status only; it does not prove that
provider credentials are valid.

The broker and User Settings integration was validated with Maven
`clean verify` (150 tests, 0 failures, 1 skipped), Angular unit tests (96 tests
across 29 files), an Angular production build, and `git diff --check`.
Provider behavior was tested with synthetic payloads and mocked HTTP responses
only; no live broker call was made.

OAuth state is 256-bit random data. Only its SHA-256 digest is stored, scoped
to broker and authenticated owner, with a five-minute expiry and atomic
single-use consumption. Provider callback codes are neither logged nor stored.
The current state repository is in-memory and suitable only for this
single-instance local foundation. Before shared deployment, replace it with
an encrypted, durable implementation supporting atomic consume and owner
isolation. Provider callback state round-tripping and token lifetime/refresh
behavior must be verified against each provider's current registration and
documentation before live use; in particular, Dhan state handling and
Upstox refresh/lifetime assumptions remain unverified. Dhan refresh and
provider-side revocation are not implemented. Local credential deletion is
performed even when remote revocation is unsupported or fails. Custom broker
endpoint validation requires operator allow-listing of HTTPS hosts and safe
endpoint paths.

## AI integration boundary

AI credential and Portfolio Thesis endpoints are protected by the existing
`/api/**` authentication policy and resolve the owner from the authenticated
principal. The existing local encrypted credential vault stores AI provider
keys under a separate namespace; it does not introduce another credential
store or change broker record identifiers. Saved AI credentials are available
only for the verified local owner, require explicit consent, and are not
returned by REST, written to IndexedDB, or placed in Angular/NgRx state.
Credential status responses contain configuration/storage status and expiry
metadata only. Removing a provider configuration or withdrawing sensitive
credential consent deletes the corresponding owner-scoped vault records.

The Portfolio Thesis path currently supports Gemini, preserves the Python
request/schema normalization behavior, and uses the existing portfolio
calculation data. A key can be supplied for one request or resolved from the
vault. The provider endpoint is fixed HTTPS and the API key is sent in a
request header; upstream error bodies and credentials are not returned to
callers or logged. Angular retains only a session-memory cache. Provider
responses and credential lifecycle are covered with mocked tests; no live AI
provider behavior or credential validity has been verified. Shared/OIDC
credential storage remains disabled, and the general Intelligence analysis
endpoint remains fixture-backed. Do not treat mocked tests as evidence of live
provider readiness. This workflow's validation completed with Maven
`clean verify` (163 tests, 0 failures, 1 skipped), Angular unit tests (99 tests
across 29 files), and an Angular production build. These checks used mocked
provider behavior only.

## Mutual-fund data boundary

Mutual-fund holdings are personal local-first data stored in IndexedDB. The
valuation API is authenticated and stateless; it receives only the submitted
holdings for calculation and does not persist them. NgRx stores aggregate
valuation state only. No broker or market-data service supplies NAV values.

## Market-data and scheduling boundary

Market-data and scheduling status endpoints remain under the authenticated
`/api/**` policy. Provider credentials have no frontend contract or storage
path. Only deterministic fixture data is registered; no live provider client
or Turso repository is enabled. Scheduling defaults off, the market-data job
is separately disabled, and no anonymous or authenticated job-run endpoint
exists. Job status is read-only. The in-memory execution repository is
single-instance only; shared execution requires durable atomic idempotency and
overlap controls before enabling jobs.
