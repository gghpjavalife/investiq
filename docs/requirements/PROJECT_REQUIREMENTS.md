# InvestIQ project requirements

## Product

InvestIQ is an investment analytics and portfolio management application.
The application initially targets web and local Windows development, with
future cloud deployment and platform expansion in mind.

## Technology

- Java 21, Spring Boot, Spring MVC, Spring Data JPA, and Hibernate
- Spring Security, Maven, Turso, and Spring Scheduling
- Angular 22, standalone components, TypeScript, NgRx, Signals, Angular
  Material, Angular CDK, SCSS, Tailwind CSS, and Apache ECharts
- JUnit 5, Mockito, AssertJ, Spring Boot Test, Vitest, Playwright, ESLint,
  and JaCoCo

## Data ownership

Personal portfolio data remains local-first and is persisted in IndexedDB.
Turso stores shared market data. Turso credentials must never be exposed to
Angular or committed to source control. Shared deployments must enforce
strong user and tenant isolation.

## Integrations

Broker integrations begin read-only. Broker-specific authentication
requirements must be preserved for later trading capabilities.

AI providers and API keys are user-configured. Application-managed secrets
must not be exposed or stored in browser state. Sensitive credentials require
protected handling and encryption.

## Scheduling and deployment

Spring Boot owns application scheduling. GitHub Actions is permitted for
CI/CD, not business cron execution. Docker configuration is deferred.

## Testing

Financial rules must have one authoritative implementation and regression
tests. Backend and frontend testing must cover the affected behavior.

## Unresolved technical validations

The following items require verification before implementation assumptions
are relied upon:

- Turso JDBC compatibility
- Hibernate SQLite dialect compatibility
- JPA CRUD and transaction behavior
- Database schema migration compatibility
- Browser IndexedDB persistence
- Optional authentication security boundaries
- Shared-deployment isolation
- Scheduler execution ownership
- Python-to-Java financial parity testing

## Step 2 status

Local Spring Data JPA and Hibernate compatibility was exercised with the
isolated SQLite-compatible persistence POC. Turso Cloud JDBC verification
remains blocked until an isolated Turso database, credentials, and the
official native Java/JDBC binding are available for a dedicated test profile.
