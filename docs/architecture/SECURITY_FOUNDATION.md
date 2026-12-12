# Security foundation

## Backend

- Spring Security is enabled in stateless mode.
- `/api/**` and `/actuator/**` require authentication.
- The default `local` profile binds only to the literal loopback address
  `127.0.0.1`. It creates a local single-user authenticated principal only for
  requests from a loopback peer with a loopback `Host` and an exact configured
  local frontend `Origin`.
- Local access is an origin- and loopback-bound access control, not a
  per-operating-system-user identity. The local machine is the trust boundary;
  it does not protect against malicious software running as that local user.
- The `shared` profile requires OIDC JWT authentication, an HTTPS issuer URI,
  and explicit HTTPS frontend origins. Startup fails unless exactly one
  supported profile is active and its binding/authentication settings are
  valid.
- CORS allows only configured frontend origins.
- Sensitive configuration is read from environment variables or secret stores.
- Actuator details are not exposed.
- Local mode uses no browser credential, bearer token, or session cookie.
  Requests are authenticated only after the loopback, `Host`, and `Origin`
  checks; shared mode uses stateless bearer JWTs. Neither mode relies on
  ambient cookie credentials.
- Centralized exception handling returns a stable API error shape.
- Bean Validation rejects invalid request values.
- Structured logs exclude request bodies and secret values.

## Frontend

- Angular HttpClient is centrally configured.
- HTTP failures are normalized through a reusable interceptor.
- Application authentication initializes from the protected
  `GET /api/v1/auth/session` endpoint. Local state contains only authentication
  status and mode, never credentials, cookies, or API tokens.
- The local API base URL uses `127.0.0.1`; browser requests must originate from
  an explicitly allowed local frontend origin.
- NgRx stores application state only, never credentials or API tokens.
- IndexedDB stores only local-first personal data.
- API URLs are environment-specific.

## Configuration

Local mode requires no username, password, API key, or session secret. Its
frontend origins are configured in `application-local.yml`. Shared mode
requires explicit deployment configuration:

- `INVESTIQ_ALLOWED_ORIGINS` (comma-separated HTTPS origins)
- `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`

Unsafe local binding, wildcard/non-local local origins, missing OIDC
configuration, and unknown or conflicting security profiles cause startup to
fail. No OIDC provider login flow is implemented in Angular yet.

The H2 development database is isolated in memory and is not Turso.

## Broker integration

Broker API routes remain behind the existing authentication policy. Read
operations receive the authenticated principal's owner identifier; broker
credentials and tokens are never returned by REST or put in Angular/NgRx.
The local principal is the single local user; shared owner isolation uses the
authenticated OIDC principal. Broker OAuth state and provider authorization
remain separate from application authentication.
The credential-vault interface is not backed by a storage implementation in
this step, and the default read-only client performs no network requests.

OAuth state is 256-bit random data. Only its SHA-256 digest is stored, scoped
to broker and authenticated owner, with a five-minute expiry and atomic
single-use consumption. Provider callback codes are neither logged nor stored;
token exchange remains disabled. The current state repository is in-memory
and suitable only for this single-instance local foundation. Before shared
deployment, replace it with an encrypted, durable implementation supporting
atomic consume and owner isolation. Custom broker endpoint validation requires
operator allow-listing of HTTPS hosts and safe endpoint paths.

## AI integration boundary

The Intelligence API is protected by the existing `/api/**` authentication
policy and currently runs only a local fixture adapter. It accepts no prompt
or API key and makes no external AI requests. `AiCredentialProvider` is an
interface only; no credential storage or credential-bearing frontend state
exists. Provider-specific prompts, integrations, and secure shared credential
storage must be reviewed and implemented separately before any live AI access.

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
