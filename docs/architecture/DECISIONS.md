# Architecture decisions

| Decision | Status | Rationale |
|---|---|---|
| Java 21 and Spring Boot | Confirmed | Typed backend platform with the requested ecosystem |
| Angular 22 standalone components | Confirmed | Modern feature-based frontend structure |
| NgRx plus Angular Signals | Confirmed | Shared state uses NgRx; local state uses Signals |
| Modular monolith | Confirmed | Appropriate initial deployment without microservice overhead |
| Turso shared market data | Confirmed | Shared database for market data |
| IndexedDB personal portfolio data | Confirmed | Local-first browser persistence |
| Local and shared application authentication | Confirmed | Local single-user access is bound to loopback and an approved browser origin; shared API requires verified OIDC JWTs |
| Browser OIDC login / BFF session | Deferred | Current shared API is stateless bearer-JWT with CSRF disabled and no OAuth2 client/session; an HttpOnly-cookie BFF requires an explicit security architecture decision |
| Spring Scheduling | Confirmed | Spring Boot owns application scheduling |
| No Docker setup in Step 1 | Confirmed | Docker-ready configuration is deferred |
| No backend or frontend implementation | Confirmed | This step establishes only the foundation |
| TanStack Table | Conditional | Use only for advanced table requirements |
| Step 2 persistence recommendation | BLOCKED | Local SQLite-compatible JPA proof passed, but Turso Cloud JDBC/Hibernate verification could not be performed safely without isolated credentials and a published/buildable official JDBC artifact |
