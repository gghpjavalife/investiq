# Copilot development instructions

1. Understand the existing architecture before making changes.
2. Follow business-feature-first organization.
3. Reuse existing components and services.
4. Avoid duplicate business logic.
5. Preserve REST API contracts.
6. Update frontend and backend contracts together.
7. Keep NgRx and Angular service responsibilities separate.
8. Never expose credentials or secrets.
9. Add tests for new functionality.
10. Preserve authoritative financial calculations and add regression tests.
11. Avoid unnecessary dependencies.
12. Keep changes focused.
13. Run affected tests before completion.
14. Never silently change confirmed architecture decisions.
15. Report changes, tests, and unresolved issues.

Additional rules:

- Use constructor injection and thin backend controllers.
- Do not expose JPA entities through REST.
- Use explicit transactions and avoid N+1 queries.
- Keep local IndexedDB state separate from backend shared market data.
- Never store application secrets or user AI keys in NgRx or browser code.
- Prefer existing patterns and reusable design tokens.
- Preserve loopback-only, no-login local mode. Shared browser deployments use
  Spring Security OAuth2 Login with server-managed sessions; browser code must
  never receive OAuth tokens.
- Keep bearer-token APIs separate from browser BFF endpoints and require
  explicit server-side authorization for owner-scoped operations.
