# slot-engine

The Rust service that calculates free booking times for SalonHub.

- **Java** (Spring Boot) owns the database, login and access checks. It loads the data and sends it here.
- **Rust** (this service) owns the calculation only. It has no database and no clock: "now" comes from Java.

The rule-by-rule history and the edge cases are in [MIGRATION-LOG.md](MIGRATION-LOG.md).

## Code map

| File | Job |
|------|-----|
| `src/schedule.rs` | Rule 1 (salon opening hours) and rule 2 (employee work periods) |
| `src/booking.rs` | Rule 3 (booking conflicts, extended in-progress bookings) |
| `src/availability.rs` | Rules 4-7 (lead time, 15-minute grid, next free day, empty-day reason) |
| `src/api.rs` | JSON contract and the `POST /v1/availability` handler |
| `src/main.rs` | Web server, `GET /health`, settings from the environment |

Java side: `src/main/java/com/salon/backend/Services/Salon/Booking/SlotEngine/`.

## Run it locally

```powershell
cd "C:\My Work\SalonBookingv2\backend\slot-engine"
cargo run
```

It listens on `http://127.0.0.1:8090`. Check it with `GET /health`.

| Variable | Default | Meaning |
|----------|---------|---------|
| `HOST` | `127.0.0.1` | Address to listen on. Use `0.0.0.0` in a container. |
| `PORT` | `8090` | Port. Render sets it. |
| `RUST_LOG` | `info` | Log level, for example `debug`. |

## Turn it on in the Java backend

Set these environment variables for the backend (or put them in `.env`):

| Variable | Default | Meaning |
|----------|---------|---------|
| `SLOT_ENGINE_MODE` | `off` | `off`: Java only. `shadow`: both run, Java answers, differences are logged. `on`: Rust answers, Java is the fallback. |
| `SLOT_ENGINE_URL` | `http://127.0.0.1:8090` | Where the slot engine runs. |
| `SLOT_ENGINE_CONNECT_TIMEOUT` | `PT1S` | Time to wait for a connection. |
| `SLOT_ENGINE_READ_TIMEOUT` | `PT2S` | Time to wait for the answer. |

In shadow mode, search the backend log for:

- `Slot engine shadow MATCH` - both answers are the same.
- `Slot engine shadow MISMATCH` - the answers are different. The line shows both answers. Add the case to `MIGRATION-LOG.md`.
- `Slot engine failed` - Rust did not answer. Java answered instead.

## Rollout plan

1. **off** in production while the service is deployed and checked with `/health`.
2. **shadow** in production for at least one or two weeks of real traffic. Every `MISMATCH` is a bug in the move: fix it, then continue.
3. **on** when there are no mismatches. Java stays as the fallback.
4. After a stable period, delete the Java calculation (`buildJavaResponse` and its helpers).

To go back at any time, set `SLOT_ENGINE_MODE=off` and restart the backend. No data changes.

## Deploy on Render

The image was not built on the development computer (Docker is not installed there).
Render builds it from this folder.

1. In Render, create a **Private Service** (only your other Render services can reach it).
   Private services need a paid instance type.
   - Runtime: Docker
   - Root directory: `slot-engine` (inside the backend repo)
   - Dockerfile path: `./Dockerfile`
   - Region: the same region as the backend
2. Render gives the service an internal address, for example `slot-engine:8090`.
3. On the backend service, set `SLOT_ENGINE_URL=http://<internal address>` and `SLOT_ENGINE_MODE=shadow`.

If you use a public **Web Service** instead (for example on the free plan), the endpoint is open to everybody.
The data has no personal information (only ids and times), but anyone can send it work.
In that case, add a shared secret header before you turn the mode on.

## The API

`POST /v1/availability` - all dates and times are ISO text.

```json
{
  "now": "2026-12-05T17:00:00",
  "salon": { "opening": "09:00:00", "closing": "18:00:00" },
  "fromDate": "2026-12-06",
  "durationMinutes": 60,
  "requestedEmployeeId": null,
  "employees": [
    { "id": 7, "schedule": { "periods": [ { "day": "SUNDAY", "start": "09:00:00", "end": "17:00:00" } ] } },
    { "id": 9, "schedule": null }
  ],
  "days": [
    {
      "date": "2026-12-06",
      "salonClosed": false,
      "employeesOff": [],
      "busy": [
        { "employeeId": 7, "start": "2026-12-06T10:00:00", "durationMinutes": 45, "inProgress": false, "expectedEnd": null }
      ]
    }
  ]
}
```

`days` must hold `fromDate` and the 14 days after it (15 days). A missing or repeated day gives `422`.

Answer:

```json
{
  "slots": [ { "time": "09:00:00", "employeeIds": [7, 9] } ],
  "unavailableReason": null,
  "nextAvailableDate": null
}
```
