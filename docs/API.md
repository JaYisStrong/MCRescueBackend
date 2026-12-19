# MCRescue API Reference

Base URL: `http://<host>:8080` (emulator/dev host is configured in the app; no HTTPS in the demo deployment).
JSON in, JSON out. All timestamps are epoch milliseconds (`bigint`).

## Authentication

Bearer tokens are issued by `POST /auth/login` and stored in `auth_tokens` (7-day TTL enforced
on read; expired rows are deleted). Every REST endpoint except the ones below requires
`Authorization: Bearer <token>`:

- `POST /auth/register`, `POST /auth/login`
- `GET /auth/me?token=<token>` (validates a token, no header needed)
- `/ws` (the STOMP handshake; the CONNECT frame carries the token)

`POST /auth/logout` **does** require the header and revokes the presented token.

Every response (including 4xx and the exempt paths) carries security headers:
`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`,
`Cache-Control: no-store`.

Common statuses: `401` missing/invalid/expired token · `403` authenticated but not the owner or
wrong role · `404` unknown id · `429` rate limited (`Retry-After` set).

Rate limits (`LoginRateLimiter`): 5 failed logins/min per IP+email, 10 registrations/min per IP.
A successful login clears the counter.

## REST endpoints

Ownership checks are applied to requests, responses, messages and notifications: a caller may only
read/write rows tied to their own authenticated user id.

### Auth

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/auth/register` | Creates `auth_users` + `users` (BCrypt password hash) and returns a token |
| POST | `/auth/login` | `{email, password}` → `{token, ...user}` |
| GET | `/auth/me` | `?token=` → user + token, or 401 |
| POST | `/auth/logout` | Revokes the Bearer token |

### Users

| Method | Path | Notes |
| --- | --- | --- |
| PUT | `/users/{id}` | Upsert profile row (self only) |
| GET | `/users/{id}` | Profile |
| PUT | `/users/{id}/deviceToken` | Push token registration |

### Rescuers

| Method | Path | Notes |
| --- | --- | --- |
| PUT | `/rescuers/{id}` | Upsert rescuer profile |
| GET | `/rescuers` | All rescuers |
| GET | `/rescuers/{id}` | One rescuer |
| GET | `/rescuers/nearby` | `?latitude&longitude&radiusKm` — spatial query (`geography`), falls back to Haversine |
| PATCH | `/rescuers/{id}/availability` | `{available}` toggle |
| PATCH | `/rescuers/{id}/location` | `{latitude, longitude}` |
| PUT | `/rescuers/{id}/location` | Same, PUT form |
| PUT | `/rescuers/{id}/deviceToken` | Push token |

### Rescue requests

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/requests` | Create (`PENDING`). Fare is recomputed server-side from tier + distance |
| GET | `/requests/{id}` | Request detail |
| GET | `/requests/rider/{riderId}` | The rider's own requests |
| GET | `/requests/pending` | Open feed for rescuers |
| PATCH | `/requests/{id}/status` | Lifecycle transition (see below) |
| POST | `/requests/{id}/accept` | Transactional accept → `ACCEPTED` (never via PATCH) |
| DELETE | `/requests/{id}` | Delete (owner) |

### Responses (rescuer offers)

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/responses` | Rescuer responds to a request |
| GET | `/responses` | `?requestId=` list |
| POST | `/responses/{id}/accept` | `?rescuerId=` rider picks an offer |
| DELETE | `/responses/{id}` | Withdraw |
| GET | `/responses/answered/{rescuerId}` | Offers already answered |

### Messages & notifications

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/messages` | Send chat message |
| GET | `/messages` | `?requestId=` |
| DELETE | `/messages/{id}` | |
| POST | `/notifications` | Dispatch per-rescuer notifications for a request |
| GET | `/notifications` | `?rescuerId=` |
| PATCH | `/notifications/{id}/read` | Mark read |
| DELETE | `/notifications/{id}` | |

### Tracking & routing

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/tracking/{requestId}/location` | Rescuer GPS over REST (fallback to STOMP) |
| POST | `/rescuers/{id}/location` | Rescuer base location |
| POST | `/tracking/{requestId}/rider` | Rider phone GPS |
| GET | `/tracking/{requestId}` | Latest tracked positions |
| GET | `/tracking/rescuer/{rescuerId}` | Latest position for a rescuer |
| GET | `/routes/rescue` | OSRM route `?fromLat&fromLng&toLat&toLng` (Haversine fallback) |

## Request lifecycle

Single source of truth: `RequestLifecycle`.

```
PENDING ──► CANCELLED / EXPIRED
ACCEPTED ──► EN_ROUTE ──► COMPLETED
   │            │
   └────────────┴──► CANCELLED
```

- Terminal states (`COMPLETED`, `CANCELLED`, `EXPIRED`) are immutable.
- `ACCEPTED` is only reachable through the transactional accept endpoints, never `PATCH`.
- `PATCH /requests/{id}/status` actor rules: rider owner may cancel; assigned rescuer may set
  `EN_ROUTE` / `COMPLETED`; `EXPIRED` is system-only.

## Fare (server authoritative)

`FareCalculator` recomputes at acceptance from the radius tier and the **server-measured**
distance; the client's `feeAmount` is ignored.

| Radius tier | Base | Per km |
| --- | --- | --- |
| ≤ 1 km | ₱50 | ₱10 |
| ≤ 3 km | ₱75 | ₱15 |
| ≤ 5 km | ₱100 | ₱20 |
| ≤ 10 km | ₱150 | ₱25 |

`FREE` fee type stays ₱0.

## STOMP over WebSocket

Handshake: `ws://<host>:8080/ws`. Broker prefix `/topic`, application prefix `/app`.

CONNECT requires `Authorization: Bearer <token>`; unauthenticated frames are dropped.
SUBSCRIBE/SEND rules (`StompAuthInterceptor`):

| Destination | Who |
| --- | --- |
| `/topic/requests.live` | Rescuers only (incoming request feed) |
| `/topic/rescuers.available` | Rescuers only |
| `/topic/rescue.{requestId}` and sub-topics (`.rider`, chat) | That request's rider or assigned rescuer |
| `/app/rescue/{requestId}/location` | Assigned rescuer |
| `/app/rescue/{requestId}.rider` | The rider owning the request |
| `/app/rescuer.location`, `/app/rider.location` | The authenticated user's own stream |
| `/app/rescue.chat` | Chat participants; sender is forced to the authenticated user |
