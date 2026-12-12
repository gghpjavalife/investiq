# InvestIQ Backend

This is the initialized Spring Boot 3.5.7 application for Java 21.

## Local start

```powershell
C:\Tools\apache-maven-3.9.11\bin\mvn.cmd -f backend\investiq-backend\pom.xml spring-boot:run
```

The local database is an isolated in-memory H2 database. It is not Turso and
must not be used as the shared market-data persistence design.

Spring Security remains enabled. Actuator health and application endpoints
may require authentication according to the framework defaults.

## Security

- `/api/**` and `/actuator/**` require authentication.
- CORS is restricted to configured local frontend origins.
- OIDC is activated with `investiq.security.oidc-enabled=true`.
- Never commit credentials. Supply local or OIDC configuration through
  environment variables or a secret manager.
