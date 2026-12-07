# MCRescueBackend

REST API backend for **MCRescueApp**, backed by **Microsoft SQL Server 2025**.

It implements the Android contract declared in:

```
app/src/main/java/com/group3/mcrescueapp/repository/McRescueApi.kt
```

…and mirrors the tables created in:

```
database/mcrescue_schema.sql
```

---

## Stack

- Java / Spring Boot `3.2.5`
- `spring-boot-starter-web` (REST)
- `spring-boot-starter-jdbc` (SQL Server access via `JdbcTemplate`)
- `com.microsoft.sqlserver:mssql-jdbc:12.8.2.jre11`

## Run

```bash
cd /Users/johnpaulculala/AndroidStudioProjects/MCRescueBackend
./run.sh
```

`run.sh` points `JAVA_HOME` at the Android Studio bundled JBR and runs:

```bash
gradle bootRun --no-daemon
```

Server starts on **port 8080**.

## Configuration

`src/main/resources/application.properties`:

```properties
server.port=8080

spring.datasource.url=jdbc:sqlserver://127.0.0.1:1433;databaseName=mcrescue;encrypt=true;trustServerCertificate=true
spring.datasource.username=sa
spring.datasource.password=${MCRESCUE_DB_PASSWORD}
spring.datasource.driver-class-name=com.microsoft.sqlserver.jdbc.SQLServerDriver
spring.sql.init.mode=never
```

Set the password in your environment before starting the backend (it is not
committed in this repo):

```bash
export MCRESCUE_DB_PASSWORD='<your-local-sa-password>'
```

- SQL Server container: `mcr.microsoft.com/mssql/server:2025-latest` (container name `mscrescue`)
- DB name: `mcrescue`
- SSL: `encrypt=true;trustServerCertificate=true` (local Docker cert)

## Endpoints implemented

| Method | Path | Purpose |
|---|---|---|
| PUT | `/users/{id}` | upsert user |
| GET | `/users/{id}` | get user |
| PUT | `/users/{id}/deviceToken` | set user push token |
| PUT | `/rescuers/{id}` | upsert rescuer |
| GET | `/rescuers` | available rescuers |
| GET | `/rescuers/{id}` | get rescuer |
| PATCH | `/rescuers/{id}/availability` | set availability |
| PATCH | `/rescuers/{id}/location` | update location |
| PUT | `/rescuers/{id}/deviceToken` | set rescuer push token |
| POST | `/requests` | create request |
| GET | `/requests/{id}` | get request |
| GET | `/requests/rider/{riderId}` | rider requests |
| GET | `/requests/pending` | pending requests |
| PATCH | `/requests/{id}/status` | update status |
| DELETE | `/requests/{id}` | delete request |
| POST | `/responses` | create response |
| GET | `/responses` | responses by `requestId` |
| POST | `/responses/{id}/accept` | accept response |
| DELETE | `/responses/{id}` | delete response |
| GET | `/responses/answered/{rescuerId}` | answered request ids |
| POST | `/messages` | send message |
| GET | `/messages` | messages by `requestId` |
| DELETE | `/messages/{id}` | delete message |
| POST | `/notifications` | dispatch notifications |
| GET | `/notifications` | notifications by `rescuerId` |
| PATCH | `/notifications/{id}/read` | mark read |
| DELETE | `/notifications/{id}` | delete notification |

## Android base URL

- Emulator: `ApiClient.baseUrl = "http://10.0.2.2:8080/"`
- Physical device: `ApiClient.baseUrl = ApiClient.physicalBaseUrl("<LAN-IP>")` → e.g. `http://192.168.1.50:8080/`

## Troubleshooting

- Backend not reachable from emulator → `10.0.2.2` is the emulator's alias for the host.
- Backend not reachable from physical device → use the Mac's LAN IP, not `127.0.0.1`.
- SQL Server not reachable → container `mscrescue` running, port `1433`, DB `mcrescue`, schema applied.
- SSL errors → `encrypt=true;trustServerCertificate=true` already set.
