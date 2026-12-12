# Step 3 setup and validation

## Backend

Requirements:

- Java 21
- Apache Maven

Build and test:

```powershell
C:\Tools\apache-maven-3.9.11\bin\mvn.cmd -f backend\investiq-backend\pom.xml clean test
```

Run:

```powershell
C:\Tools\apache-maven-3.9.11\bin\mvn.cmd -f backend\investiq-backend\pom.xml spring-boot:run
```

The local runtime uses an isolated in-memory H2 database. It does not connect
to Turso and does not use credentials or an existing Python GGHP database.
Spring Security remains enabled.

## Frontend

Requirements:

- Node.js
- npm

Install:

```powershell
Set-Location frontend
npm.cmd install
```

Run:

```powershell
npm.cmd start
```

Build:

```powershell
npm.cmd run build
```

Test once:

```powershell
npm.cmd run test -- --watch=false
```

## Validation results

- Backend: Spring Boot 3.5.7, Java 21.0.13.1, and Maven 3.9.11; Maven test suite
  passed 1 test with 0 failures and 0 errors.
- Frontend: Angular 22.3.1, Angular Material/CDK 22.3.3, NgRx 22.0.1,
  Tailwind CSS 4.3.5, TypeScript 6.0.3, and Vitest 5.1.2; strict TypeScript
  mode is enabled. Production build passed. Vitest passed 1 test file and
  2 tests with 0 failures.
- Backend startup: Spring Boot reached `http://127.0.0.1:8080` and
  `/actuator/health` returned HTTP 200 with `{"status":"UP"}`.

No remote Turso connection or financial business implementation was added.

# Step 4 security and local-first validation

## Backend

- Spring Boot 3.5.7, Java 21.0.13.1, Hibernate 6.6.33.
- Maven tests: 3 tests, 0 failures, 0 errors.
- Maven build: `BUILD SUCCESS`.
- Live startup: Tomcat started on port 8080.
- Unauthenticated API status: HTTP 401.
- Unauthenticated Actuator health: HTTP 401.
- H2 remains isolated in memory.
- No Turso URL, credentials, or production secret was used.

## Frontend

- Angular 22.3.1 production build passed.
- Angular tests: 2 test files, 3 tests, 0 failures.
- Strict TypeScript remains enabled.
- The personal-data store has a native IndexedDB implementation and an
  in-memory test implementation.
