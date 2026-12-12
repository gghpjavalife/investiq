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

Turso's official Java binding is documented as a native JDBC-style Turso
driver. It is not published to Maven Central. The source project currently
requires building a platform native library and publishing
`tech.turso:turso:0.0.1-SNAPSHOT` to the local Maven repository.

Consequently, no Maven dependency can be resolved for this POC as a normal
published artifact. A Windows native binding build and a dedicated Turso
test profile remain prerequisite work.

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

1. Official Turso Java JDBC artifact is not available from Maven Central.
2. A platform-specific native library must be built and published locally.
3. No isolated Turso URL or auth token was configured.
4. Turso Cloud JPA CRUD, transactions, concurrency, recovery, and migration
   behavior has not been exercised.

## Required next evidence

To turn this assessment into PASS:

1. Build or obtain the official Turso Java JDBC native binding for Windows.
2. Publish it locally or vendor a reproducible build artifact.
3. Create a dedicated test profile using a throwaway Turso database.
4. Use environment variables only; never commit credentials.
5. Repeat CRUD, rollback, pagination, uniqueness, concurrency, and recovery
   tests against that database.
6. Execute Flyway or the selected migration strategy against the throwaway
   database.
7. Re-run and update this report with exact driver, Turso service, and
   Hibernate versions.
