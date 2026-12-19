# MCRescueBackend

REST + STOMP-over-WebSocket backend for **MCRescueApp**, backed by **Microsoft SQL Server**.

[![CI](https://github.com/JaYisStrong/MCRescueBackend/actions/workflows/ci.yml/badge.svg)](https://github.com/JaYisStrong/MCRescueBackend/actions/workflows/ci.yml)

| Doc | Contents |
| --- | --- |
| [docs/API.md](docs/API.md) | REST endpoints, auth rules, STOMP topics, lifecycle and fare rules |
| [docs/DATABASE.md](docs/DATABASE.md) | ERD, tables, integrity constraints, migrations, backup/restore |

## Stack

- Java / Spring Boot `3.2.5` (web, JDBC, WebSocket)
- SQL Server driver `mssql-jdbc:12.8.2.jre11`
- Gradle `8.7` + JDK `21` for building (the Spring Boot 3.2.5 plugin is incompatible with Gradle 9)
- Source/target compatibility: Java 17

## Build & test

```bash
JAVA_HOME=~/jdk21/Contents/Home ~/gradle-8.7/bin/gradle test bootJar --no-daemon
```

Unit tests are pure JUnit/Mockito (no database needed): `FareCalculator`, `RequestLifecycle`,
`TokenAuthFilter`, `StompAuthInterceptor`, `LoginRateLimiter`.

## Run

Requires SQL Server on `localhost:1433` with database `mcrescue` and schema loaded
(`src/main/resources/schema.sql` + `seed_demo.sql`; see [docs/DATABASE.md](docs/DATABASE.md)).

```bash
MCRESCUE_DB_PASSWORD='<sa-password>' \
  ~/jdk21/Contents/Home/bin/java -jar build/libs/MCRescueBackend-1.0.0.jar
```

Server starts on **port 8080**. `run.sh` is a convenience wrapper for `gradle bootRun`.

> ⚠️ Do not set `MCRESCUE_SQL_INIT=always` against a populated database.
