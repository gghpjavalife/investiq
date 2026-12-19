# Configuration & Externalized Settings Inventory

InvestIQ has Spring Boot and Angular runtime configuration, with Python GGHP producer configuration externalized through environment variables and deployment secrets. Credentials are environment/secret-store supplied; no credential values are reproduced here.

## Configuration Sources

| Source | Type | Path/Location | Notes |
|---|---|---|---|
| Spring Boot configuration | YAML | `backend/investiq-backend/src/main/resources/application.yml`, `application-local.yml`, `application-shared.yml` | Default `local` profile; profile overlays provide local and shared-browser settings. |
| Maven build | XML | `backend/investiq-backend/pom.xml` | Java and Spring Boot versions and build plugins. |
| Angular environment configuration | TypeScript | `frontend/src/environments/` | Development API URL and production same-origin URL. |
| Angular build configuration | JSON/TypeScript | `frontend/angular.json`, `frontend/package.json` | Build, serve, and test targets. |
| Python GGHP configuration | Python/environment | `src/core/config.py` and environment/`.env` outside InvestIQ | Loads producer configuration; local `.env` values are intentionally not inspected or copied. |
| Modal deployment | Python/deployment secrets | `modal_worker.py`, `src/services/equity_pipeline_modal.py` | Two scheduler definitions exist; the README documents deployment of `src/services/equity_pipeline_modal.py`. Actual deployed app is not verified. |
| GitHub Actions | YAML/deployment secrets | `.github/workflows/` in Python GGHP | Scheduled history backfill and enrichment jobs use repository secrets. |
| Local broker credential storage | Encrypted local storage | Configured by the Java broker vault or Python local OAuth store | Separate from shared scanner research data. |
| Docker/Kubernetes/external config server | Not found | — | No repository-owned deployment configuration was identified in the inspected scope. |

## Build Profiles

| Profile | Activation | Purpose | Key Dependencies/Plugins |
|---|---|---|---|
| Maven default | `mvn` in `backend/investiq-backend` | Compile, test, and package the backend | Spring Boot Maven plugin; no Maven profiles found. |
| Angular development | `ng serve` | Local development server | Angular CLI development target. |
| Angular production | `ng build` | Optimized browser build | Angular production configuration. |
| Python GGHP | `uv sync` / GitHub Actions install | Install the Python producer and UI | Python 3.12 is selected by the Modal and relevant GitHub Actions configurations. |

## Runtime Profiles

| Profile | Activation Method | Config Files | Key Overrides |
|---|---|---|---|
| Spring `local` | Default in `application.yml` | `application.yml`, `application-local.yml` | Loopback binding and local security; the local YAML explicitly enables the encrypted broker vault. |
| Spring `shared` | `SPRING_PROFILES_ACTIVE=shared` or equivalent | `application.yml`, `application-shared.yml` | OIDC login and server-managed sessions; OIDC client/issuer settings come from environment variables. |
| Angular development | Development serve target | Angular environment/build configuration | Local backend URL. |
| Angular production | Production build target | Angular environment/build configuration | Empty API base URL for same-origin requests. |
| Python producer | Process environment and deployment secret binding | `src/core/config.py`, Modal/GitHub configuration | Upstox/Turso credentials are provisioned outside source. |

## Properties Inventory

### Spring Boot

| Property Key | Default | Profiles | Source |
|---|---|---|---|
| `server.port` | `8080` | All | `application.yml` |
| `server.address` | Unset | Local | `application-local.yml` (`127.0.0.1`) |
| `spring.datasource.*` | In-memory H2; username `sa`; blank password | All | `application.yml` |
| `spring.jpa.open-in-view` | `false` | All | `application.yml` |
| `spring.jpa.hibernate.ddl-auto` | `validate` | All | `application.yml` |
| `spring.flyway.enabled` | `true` | All | `application.yml` |
| `investiq.security.mode` / `oidc-enabled` | `local` / `false` | Local | `application-local.yml` |
| `investiq.security.mode` / `oidc-enabled` | `oidc` / `true` | Shared | `application-shared.yml` |
| Shared allowed origins and frontend URL | Empty | Shared | `INVESTIQ_ALLOWED_ORIGINS`, `INVESTIQ_FRONTEND_URL` |
| Shared session absolute/idle timeout | `8h` / `30m` | Shared | `INVESTIQ_SESSION_ABSOLUTE_TIMEOUT`, `INVESTIQ_SESSION_IDLE_TIMEOUT` |
| Shared session cookie same-site | `Lax` | Shared | `INVESTIQ_SESSION_COOKIE_SAME_SITE` |
| OIDC client ID, secret, redirect URI, issuer, audience | Empty | Shared | `INVESTIQ_OIDC_CLIENT_ID`, `INVESTIQ_OIDC_CLIENT_SECRET`, `INVESTIQ_OIDC_REDIRECT_URI`, `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`, `INVESTIQ_OIDC_AUDIENCE` |
| `investiq.research.turso.database-url` | Configured default endpoint | All | `TURSO_PRIMARY_DB_URL` |
| `investiq.research.turso.auth-token` | Empty; no credential fallback | All | `TURSO_AUTH_TOKEN` |
| `investiq.research.turso.analytics-token` | Empty; no credential fallback | All | `UPSTOX_ANALYTICS_TOKEN` |
| `investiq.research.turso.read-limit` | `100` | All | `INVESTIQ_TURSO_READ_LIMIT`; applies to portfolio research lookup, not the published scanner catalog/row pagination. |
| `investiq.brokers.vault.enabled` | `true` in the default `local` profile; `false` from the base YAML otherwise | Local / non-local | `application-local.yml` enables it directly; base `application.yml` references `INVESTIQ_BROKER_VAULT_ENABLED`. It is rejected when enabled outside `local`. |
| Local broker vault database path | `${user.home}/.investiq/broker-vault.sqlite3` | Local | Override with `INVESTIQ_BROKER_VAULT_DATABASE_PATH`. |
| Local broker vault key file / optional key material | `${user.home}/.investiq/vault-key/broker-vault.key` / empty | Local | Key file is fixed in `application-local.yml`; optional `INVESTIQ_BROKER_VAULT_KEY_BASE64`. |
| Broker OAuth client credentials and redirect URIs | Credentials empty; redirect URIs have local defaults | Local | `INVESTIQ_UPSTOX_*`, `INVESTIQ_ZERODHA_*`, and `INVESTIQ_DHAN_*` placeholders in `application-local.yml`. |
| `investiq.scheduling.enabled` | `false` | All | Application configuration; no scheduled scanner producer is registered in Java. |
| Market-data quote cache TTL | `180` seconds | All | Application configuration. |
| `investiq.brokers.read-only.enabled` | `true` when unset | All | Conditional Java client defaults to enabled when the property is missing. |
| Risk market-exit ATR multiplier | `3.0` | All | `application.yml`. |
| Actuator exposure and health detail | `health,info` / `never` | All | `application.yml`. |

`INVESTIQ_TURSO_READ_LIMIT` has no direct Python equivalent; Python cache queries use their existing bounded batches. `INVESTIQ_BROKER_VAULT_ENABLED` is Java-specific; in the default `local` profile, `application-local.yml` sets the vault to `true`, so the base YAML's environment-backed setting is not the effective default. Python GGHP has its own encrypted local OAuth storage. `UPSTOX_ANALYTICS_TOKEN` is required by Python producer operations that call the analytics provider; Java uses it for Stage 3 cache-key selection and does not call that provider.

### Python GGHP

| Property Key | Default | Profiles | Source |
|---|---|---|---|
| `TURSO_PRIMARY_DB_URL` | Empty/unconfigured | Local and scheduled jobs | Environment, Modal secret, or GitHub Actions secret. |
| `TURSO_AUTH_TOKEN` | Empty/unconfigured | Local and scheduled jobs | Environment, Modal secret, or GitHub Actions secret. |
| `UPSTOX_ANALYTICS_TOKEN` | Empty/unconfigured | Local and scheduled jobs | Environment, Modal secret, or GitHub Actions secret. |
| OAuth database path | Local SQLite default | Local | Python configuration; no value copied. |
| OAuth credential encryption key | Optional external key; otherwise existing local encryption behavior | Local | Environment/OS-protected local key material. |

## Startup Parameters & Resource Requirements

| Service | JVM/Runtime Options | Memory | Instance Count |
|---|---|---|---|
| Spring Boot backend | HTTP port `8080`; no repository-defined JVM heap flags found | Not specified | Not specified |
| Angular development server | Angular CLI defaults unless overridden | Not specified | One local process |
| Python Modal pipeline | Documented full-pipeline function timeout: `7,200` seconds; no fixed CPU/memory allocation was identified | Modal default/not specified | Scheduler-managed |
| GitHub Actions jobs | Python 3.12 runner | Hosted runner default | One job per scheduled workflow run |

## Startup Dependency Chain

1. Python scheduled producers require their deployment secret binding, Turso connectivity, and the relevant market-data/provider configuration before performing their scheduled work.
2. The Spring Boot backend can start independently, but published scanner reads require configured Turso URL/authentication. Stage 3 cache selection also depends on the analytics-token fingerprint or a matching broker-token fingerprint.
3. Angular requires the backend to serve scanner data; production uses same-origin API requests.
4. The optional Java broker vault requires the local profile and its configured encrypted database/key material. It is not required for published scanner reads.

The README documents `src/services/equity_pipeline_modal.py` as the Modal deployment target. A separate root `modal_worker.py` defines other schedules, and repository audit notes call out the deployment ambiguity. Confirm the live Modal app before treating either schedule as active.

## Secrets & Sensitive Configuration

| Secret Reference | Type | Storage (masked) |
|---|---|---|
| `TURSO_AUTH_TOKEN` | Turso access token | Process environment / Modal secret / GitHub Actions secret `[MASKED]` |
| `UPSTOX_ANALYTICS_TOKEN` | Analytics provider token | Process environment / Modal secret / GitHub Actions secret `[MASKED]` |
| `INVESTIQ_BROKER_VAULT_KEY_BASE64` or key-file reference | Local encryption key | Local environment or protected file `[MASKED]` |
| OAuth client credentials | Broker OAuth secrets | Encrypted local storage / deployment configuration `[MASKED]` |

### Secrets Provisioning Workflow

Local Java and Python processes receive credentials through environment variables; scheduled Python jobs receive them through the configured Modal or GitHub Actions secret stores. The Java broker vault uses local encrypted storage and is enabled by the default `local` profile; browser code does not receive OAuth tokens. No secret values were copied into this inventory. The current Spring configuration no longer supplies literal fallbacks for the Turso auth token or analytics token; older Git history may still contain prior values, so assess and rotate any still-active credentials outside this code change.

## Feature Flags

| Flag Name | Default | Controlled By |
|---|---|---|
| `investiq.brokers.vault.enabled` | `true` in `local`, `false` in base configuration | Base config references `INVESTIQ_BROKER_VAULT_ENABLED`; `application-local.yml` overrides it to `true` |
| `investiq.scheduling.enabled` | `false` | Spring configuration |
| `investiq.brokers.read-only.enabled` | `true` | Spring configuration |
| Python login requirement | `false` unless configured | Python environment/configuration |

## Framework & Runtime Versions

| Component | Version | Source |
|---|---|---|
| Spring Boot | `3.5.7` | `backend/investiq-backend/pom.xml` |
| Java | `21` | Maven compiler configuration |
| Angular | Project-declared version | `frontend/package.json` |
| Node.js | Not pinned in repository configuration | Package/build configuration |
| Python | `3.12` for scheduled Modal/GitHub jobs | Python deployment/workflow files |
| Maven | Wrapper/build-tool version as declared by repository | Backend Maven wrapper/configuration |
