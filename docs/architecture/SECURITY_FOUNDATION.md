# Security foundation

## Backend

- Spring Security is enabled in stateless mode.
- `/api/**` and `/actuator/**` require authentication.
- Local HTTP Basic is the development authentication mode.
- OIDC JWT resource-server support is optional via
  `investiq.security.oidc-enabled=true` and Spring OAuth2 issuer configuration.
- CORS allows only configured frontend origins.
- Sensitive configuration is read from environment variables or secret stores.
- Actuator details are not exposed.
- Stateless API authentication does not use cookie-session CSRF assumptions.
- Centralized exception handling returns a stable API error shape.
- Bean Validation rejects invalid request values.
- Structured logs exclude request bodies and secret values.

## Frontend

- Angular HttpClient is centrally configured.
- HTTP failures are normalized through a reusable interceptor.
- Authentication state is abstracted and defaults to anonymous.
- NgRx stores application state only, never credentials or API tokens.
- IndexedDB stores only local-first personal data.
- API URLs are environment-specific.

## Local secrets

No secret values are committed. Environment variables may include:

- `INVESTIQ_LOCAL_USERNAME`
- `INVESTIQ_LOCAL_PASSWORD`
- `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`

The H2 development database is isolated in memory and is not Turso.

## Broker integration

Broker API routes remain behind the existing authentication policy. Read
operations receive the authenticated principal's owner identifier; broker
credentials and tokens are never returned by REST or put in Angular/NgRx.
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
