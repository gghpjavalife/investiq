# Engineering standards

## Core principles

Apply SOLID pragmatically, DRY, KISS, YAGNI, dependency injection, strong
typing, testability, and separation of concerns. Avoid circular dependencies,
god classes, duplicate business logic, premature abstraction, and premature
optimization.

## Backend standards

- Use constructor injection.
- Keep controllers thin and validate requests explicitly.
- Put business use cases in services.
- Map entities to immutable DTOs where appropriate.
- Use `BigDecimal` for financial precision where required.
- Centralize exception handling.
- Use explicit transaction boundaries.
- Avoid N+1 queries and measure performance before optimizing.
- Keep scheduled jobs idempotent and protect scheduler operations.

## Frontend standards

- Use standalone components and lazy-loaded routes.
- Use OnPush change detection.
- Use Signals for local state and NgRx for shared state.
- Use Reactive Forms for complex forms.
- Keep typed API services outside stores.
- Keep component styles beside components.
- Reuse components and design tokens only for genuine reuse.

## Security standards

Document and implement Spring Security, secure broker OAuth, optional OIDC,
API authorization, secure sessions, HTTPS/TLS, CORS, CSP, applicable CSRF,
input validation, secret management, sensitive-data encryption, audit logging,
dependency scanning, scheduler protection, and tenant isolation.

Local development must not silently disable production security requirements.

## Performance standards

Use lazy loading, OnPush, memoized selectors, virtual scrolling when
appropriate, efficient charts, pagination, bounded concurrency, connection
management, controlled caching, timeouts, retries, and proper database
indexing. Performance must be measured before optimization.
