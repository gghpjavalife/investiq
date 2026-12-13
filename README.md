# InvestIQ

InvestIQ is a Java/Spring Boot and Angular investment analytics monorepo.
Personal portfolio state is local-first. Shared market-data persistence and
live broker connections are not enabled in the current local foundation.

## Technology stack

- Backend: Java 21, Spring Boot, Spring MVC, Spring Data JPA, Hibernate,
  Spring Security, Maven, Spring Scheduling
- Frontend: Angular 22, standalone components, TypeScript, NgRx, Signals,
  Angular Material, Angular CDK, SCSS, and Tailwind CSS
- Testing: JUnit 5, Mockito, AssertJ, Spring Boot Test, Vitest, and Playwright
- Repository: Git monorepo
- Shared database target: Turso (Cloud compatibility is not verified)
- Browser persistence: IndexedDB

## Architecture

InvestIQ is a business-oriented modular monolith. It is organized around
business features rather than technical layers. The repository keeps the
Angular frontend, Java backend, API contracts, documentation, scripts, and
automation configuration together.

Broker integrations remain read-only initially. Scheduling is owned by Spring
Boot. Application-managed credentials must never reach or be stored in the
Angular frontend.

## Repository structure

```text
investiq/
  backend/     Spring Boot application and isolated persistence POC
  frontend/    Angular application and feature modules
  contracts/   API and shared contract documentation
  docs/        Requirements, architecture, and migration results
  scripts/     Repository and development validation scripts
  .github/     GitHub and Copilot configuration
  .vscode/     Recommended VS Code settings and extensions
```

The repository includes the foundations and migrations through Step 5G.
Broker OAuth initiation and token lifecycle handling are implemented for the
configured Upstox, Zerodha, and Dhan flows, with tokens stored only in the
opt-in local encrypted vault. Providers are unconfigured by default, live
provider behavior has not been verified, and order execution remains
disabled. Turso Cloud compatibility is not verified; see the architecture
and migration reports under `docs/`.

## Local prerequisites

Install or provision the following for local development:

- Java 21 JDK
- Maven
- Node.js and npm supported by Angular 22
- Angular CLI
- Git
- VS Code
- Docker only when container workflows are introduced

## Local setup

See [backend/investiq-backend/README.md](backend/investiq-backend/README.md)
and [frontend/README.md](frontend/README.md) for local application commands.
The backend uses isolated in-memory H2 by default; no remote Turso or broker
service is contacted by the current foundation.

## Security principles

- Never commit credentials or environment secrets.
- Keep Turso credentials out of Angular.
- Protect user-provided AI API keys.
- Enforce authentication and authorization in the backend.
- Isolate users and tenants in shared deployments.
- Validate inputs and use centralized exception handling.
- Use HTTPS/TLS and configure CORS, CSP, CSRF, and secure sessions.
- Maintain audit logs and dependency scanning.

## Validation

Run the repository validation script from the repository root:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\validate-repository.ps1
```

Run the loopback-only Chromium browser security tests from `frontend/`:

```powershell
npm ci
npx playwright install chromium
npm run test:e2e
```

Playwright starts Angular, a shared-mode Spring BFF with the existing
loopback-only synthetic OIDC provider, and the local-mode backend. All bind to
`127.0.0.1`; the backend uses in-memory H2, ephemeral signing keys, synthetic
identities, and disabled scheduling. Browser contexts are fresh and test
requests to non-loopback hosts are blocked. The suite covers login/PKCE,
session and CSRF controls, account-aware IndexedDB, and local-mode boundaries.
No live identity provider, Turso, broker, AI, or market-data service is used.
Results and traces are written under `frontend/test-results/`, ignored by Git.
See [docs/migration/INTEGRATION_VALIDATION.md](docs/migration/INTEGRATION_VALIDATION.md)
for current results and known limitations.
