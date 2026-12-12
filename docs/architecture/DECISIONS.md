# Architecture decisions

| Decision | Status | Rationale |
|---|---|---|
| Java 21 and Spring Boot | Confirmed | Typed backend platform with the requested ecosystem |
| Angular 22 standalone components | Confirmed | Modern feature-based frontend structure |
| NgRx plus Angular Signals | Confirmed | Shared state uses NgRx; local state uses Signals |
| Modular monolith | Confirmed | Appropriate initial deployment without microservice overhead |
| Turso shared market data | Confirmed | Shared database for market data |
| IndexedDB personal portfolio data | Confirmed | Local-first browser persistence |
| Local and shared application authentication | Confirmed | Local no-login access is bound to loopback and an approved browser origin; shared browser access uses verified OIDC identity and server-managed sessions |
| Browser OIDC login / BFF session | Adopted | Spring Security OAuth2 Login Authorization Code + PKCE, host-only HttpOnly Secure cookie sessions, CSRF-protected mutations, 30-minute idle and eight-hour absolute limits by default, and server-side authorization; bearer JWT clients remain separately scoped to `/api/non-browser/**` |
| Shared session persistence | Deferred for multi-instance deployment | The current servlet session is single-instance; shared deployments need a durable session store, revocation strategy, and operational policy before horizontal scaling |
| IdP single logout | Not implemented | InvestIQ logout invalidates the application session; provider-session termination is separate and requires an approved OIDC end-session design |
| Spring Scheduling | Confirmed | Spring Boot owns application scheduling |
| No Docker setup in Step 1 | Confirmed | Docker-ready configuration is deferred |
| No backend or frontend implementation | Confirmed | This step establishes only the foundation |
| TanStack Table | Conditional | Use only for advanced table requirements |
| Step 2 persistence recommendation | BLOCKED | Local SQLite-compatible JPA proof passed, but Turso Cloud JDBC/Hibernate verification could not be performed safely without isolated credentials and a published/buildable official JDBC artifact |
