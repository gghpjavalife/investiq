# Turso + JPA compatibility report

## Recommendation

**BLOCKED**

The local Spring Data JPA/Hibernate proof passed, but the complete Turso
Cloud compatibility proof could not be established safely. The repository
should not rely on Turso JDBC compatibility as proven until the dedicated
remote test is completed.

## Test environment

- Java: 21
- Spring Boot: 3.5.7
- Hibernate ORM: 6.6.33
- JDBC: SQLite JDBC 3.49.1.0
- Hibernate dialect: `org.hibernate.community.dialect.SQLiteDialect`
- Migration: Flyway Core
- Database: isolated `target/persistence-poc-test.db`

No production credentials, existing Python GGHP database, or external
database was accessed.

## Official Turso Java driver assessment

The official coordinate is `tech.turso:turso:0.0.1-SNAPSHOT`. Turso's
[Java connection guide](https://docs.turso.tech/connect/java) says the jar
must be built and published to Maven local; it is not published to Maven
Central. The official
[Java binding source](https://github.com/tursodatabase/turso/tree/66a4f01b610c95259c269d14b873bbb9e3aae221/bindings/java)
builds platform-specific native libraries, including Windows.

The official README calls this a JDBC driver for accessing/creating Turso
database **files**. Source inspection confirms `JDBC.java` accepts
`jdbc:turso:` and passes the suffix as a file path; `TursoDB` opens that path
through its native `openUtf8` call. This is an embedded/local-file JDBC
driver, not a remote Turso Cloud JDBC transport, and it does not establish a
Cloud connection from a `libsql://` URL or an auth token.

The POC does not include `tech.turso:turso`; it uses Xerial SQLite JDBC
`3.49.1.0`. Its Spring Boot `3.5.7` dependency management provides Hibernate
ORM `6.6.33` and the matching `org.hibernate.orm:hibernate-community-dialects`
artifact, with dialect `org.hibernate.community.dialect.SQLiteDialect`.
The Java `21` local POC passes with that stack. This does **not** verify the
official Turso driver with Hibernate or Spring Boot, and it does not verify
remote Turso Cloud compatibility. The official driver has no published
version or Spring Boot/Hibernate compatibility matrix to validate.

### Safe remote preparation

On 2026-12-12, the current Windows environment was checked by variable name
only. `TURSO_TEST_DATABASE_URL`, `TURSO_TEST_AUTH_TOKEN`, `TURSO_DATABASE_URL`,
and `TURSO_AUTH_TOKEN` were absent; no POC/root `.env` file was present.
Credential values were not read or displayed. With no URL/token, a dedicated
remote database cannot be identified or confirmed, so no remote connection
was attempted.

No remote datasource profile was added: the official driver above cannot use
the proposed remote settings. Once a remote-capable JDBC driver is selected
and an isolated test database is confirmed, its driver-specific URL and
credential inputs can be provided through environment variables (for example
`TURSO_TEST_DATABASE_URL` and `TURSO_TEST_AUTH_TOKEN`). Do not assume a token
maps to JDBC username/password until that driver's contract is verified.

## Verified locally

The automated POC passed:

- Basic JPA CRUD
- Transaction commit
- Transaction rollback
- Pageable pagination
- Sort by entity property
- Database unique constraint
- Concurrent API calls with a single-connection Hikari pool
- Connection close and reopen
- Flyway migration execution

Re-run on 2026-12-12 with an explicit local SQLite test URL: **6 tests passed,
0 failures, 0 errors, 0 skipped**. The test URL was
`jdbc:sqlite:file:./target/persistence-poc-test.db?busy_timeout=5000`; no
Turso endpoint or credentials were used.

The unique constraint is enforced by SQLite and is translated as a
Hibernate/JPA integrity exception. The exact exception-to-Spring-DAO
translation varied under the community dialect, so application code should
centralize constraint handling rather than depend on one exact subclass.

## Concurrency finding

The initial eight-thread local SQLite test used Hikari's default pool and
observed `SQLITE_BUSY` / database lock failures. Limiting the POC pool to
one connection avoided file-lock contention and allowed all writes to
complete. This result is SQLite file-database behavior and is not evidence
that Turso Cloud behaves the same way.

Turso Cloud has separate concurrent-write behavior and may support concurrent
transactions through its managed server. It must be measured directly.

## Connection recovery finding

Closing and reopening connections through Hikari succeeded with the local
SQLite JDBC pool. This verifies pool recovery only after normal connection
closure. Failover, invalid credentials, network outages, and Turso endpoint
changes were not tested.

## Migration compatibility

Flyway successfully validated and applied V1 to an isolated SQLite file.

This is not a Turso Cloud migration proof. Turso documents that SQLite
pragmas such as `user_version`, `application_id`, and `busy_timeout` behave
differently or are unsupported, and that Turso Cloud manages journaling.
Migration design must therefore use a `_schema_version` table or another
application migration mechanism rather than relying on SQLite
`PRAGMA user_version`. Migration SQL should avoid unsupported pragmas and
platform-specific dialect features.

## Blockers

1. The currently documented official `tech.turso:turso` JDBC driver is for
   local Turso database files, not a remote Turso Cloud endpoint.
2. No remote-capable official JDBC artifact or Spring Boot/Hibernate
   compatibility matrix was identified.
3. No isolated Turso URL or auth token was configured, so a dedicated test
   database could not be confirmed.
4. Remote Turso Cloud JPA CRUD, transactions, pagination, uniqueness,
   concurrency, recovery, and migration behavior has not been exercised.

## Required next evidence

To resume remote validation:

1. Obtain or select a JDBC driver that explicitly supports remote Turso Cloud
   connections and verify its supported Java/JDBC features.
2. Confirm a throwaway, dedicated Turso database and provide its
   driver-supported URL and credentials through environment variables only.
3. Add a separate POC profile using that driver; do not reuse the local POC
   database, Python GGHP database, or production credentials.
4. Repeat CRUD, rollback, pagination, uniqueness, concurrency, and recovery
   tests against the isolated database.
5. Execute Flyway or the selected migration strategy there and update this
   report with exact driver, service, and Hibernate versions.
