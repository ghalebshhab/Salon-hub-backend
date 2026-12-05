# Learning plan: the Rust slot-engine migration

This plan teaches the migration with **our real code**, one module at a time.
We do one module (or one part of a module) per session, over the coming days.

Each module has the same parts:

- **Goal:** what you can do at the end.
- **Read:** the files in our project to study.
- **Do:** exercises.
- **You know it when:** a check that you understood.

Two habits for every module:

1. **Predict, then run.** Before you send a request or run code, write the answer you expect.
   When your prediction is wrong, you found the thing to learn.
2. **Explain it in 3 sentences.** At the end of a module, write 3 sentences in your own words.
   If you cannot, read the module again.

## Progress

| # | Module | Main question | Our files | Status |
|---|--------|---------------|-----------|--------|
| 1 | The map | How does one request go from the browser to Rust and back? | All files, one time | In progress (started 2026-12-05) |
| 2 | Rust basics from our code | `Option`, `Result`, `?`, `&`, `match`, `enum`, iterators | `schedule.rs`, `booking.rs` | To do |
| 3 | Domain modeling | How do types stop bad data? DTO vs domain type | `api.rs` (`TryFrom`), `schedule.rs` | To do |
| 4 | Pure core, I/O at the edge | Why has Rust no database and no clock? | `lib.rs`, `availability.rs`, `SlotEngineRequestFactory` | To do |
| 5 | The service boundary | Contracts, `/v1`, 422 vs 400, timeouts, fallback | `api.rs`, `SlotEngineClient`, `SlotEngineGateway` | To do |
| 6 | Safe rollout | Feature flags, shadow traffic, rollback | `SlotEngineMode`, `buildResponse`, README rollout | To do |
| 7 | Performance | Where does the time really go? N+1 queries, measuring | Java `findNextAvailableDate` vs the 4 range queries | To do |
| 8 | Deploy | Multi-stage Docker, static binary, non-root user, private service | `Dockerfile`, README | To do |
| ★ | Final project | Fix the midnight bug in both languages, then move `isSlotAvailable` (the write path) to Rust yourself | — | To do |

Paths: Rust files are in `slot-engine/src/`. Java files are in
`src/main/java/com/salon/backend/Services/Salon/Booking/` (and its `SlotEngine/` folder).

---

## Module 1: The map — follow one request

**Goal:** You can name each place a "free times" request goes through, and say why each place exists.

### The full path

```
Browser (booking page)
  │  POST /api/bookings/availability
  ▼
① BookingController.getAvailability             Java – HTTP in, login (currentUser)
  ▼
② BookingAvailabilityServiceImpl.getAvailability Java – access checks, input checks, qualified employees
  ▼
③ buildResponse  ── reads slot-engine.mode ──┐
  │ OFF → buildJavaResponse (old path)       │
  ▼                                          │
④ SlotEngineGateway.calculate                Java – safety: no error reaches the customer
  ▼
⑤ SlotEngineRequestFactory.build             Java – 4 DB queries for 15 days → SlotEngineRequest
  ▼
⑥ SlotEngineClient.availability              Java – HTTP POST, timeouts 1 s / 2 s
  │  POST http://127.0.0.1:8090/v1/availability  (JSON)
  ▼
⑦ main.rs router → api::availability         Rust – serde reads the JSON (bad JSON → 4xx)
  ▼
⑧ TryFrom<AvailabilityRequest>               Rust – DTO → rule types (repeated day → 422)
  ▼
⑨ availability::calculate                    Rust – rules 1–7, pure (missing day → 422)
  ▼
⑩ AvailabilityResponse → JSON                Rust – employee ids only
  ▼
⑪ fromSlotEngine                             Java – ids → names and specialties
  ▼
⑫ SHADOW: reportShadow(java, rust) → log MATCH / MISMATCH; customer gets Java's answer
   ON:     customer gets Rust's answer (or Java's, if ④ returned empty)
```

### The key idea: the data changes shape 6 times

| # | Shape | Where | Owner |
|---|-------|-------|-------|
| 1 | JPA entities (`Salon`, `User`, `Booking`) | Java ② ⑤ | Database layer |
| 2 | `SlotEngineRequest` (records with ISO strings) | Java ⑤ | Contract, Java side |
| 3 | JSON text | Network | Nobody: both sides must agree |
| 4 | `AvailabilityRequest` (serde DTO) | Rust ⑦ | Contract, Rust side |
| 5 | `AvailabilityInput` (rule types) | Rust ⑧ ⑨ | The rules |
| 6 | `BookingAvailabilityResponse` | Java ⑪ | Public API to the frontend |

**Why so many shapes?** Each layer can change without breaking the others.
You can rename a database column, and only shape 1 changes. You can change a rule, and only shape 5 changes.
The frontend sees no change at all, because shape 6 stays the same.

> **Each boundary owns its own types.** This is the most important architecture idea in the migration.

### Where it can fail, and what happens then

| Failure | Where | Customer result |
|---------|-------|-----------------|
| Rust is not running | ⑥ connection refused | `Slot engine failed` log, Java answers |
| Rust is slow (> 2 s) | ⑥ read timeout | Same: Java answers |
| JSON has an unknown field | ⑦ `deny_unknown_fields` | 4xx from Rust, Java answers |
| A day is missing | ⑨ | 422 from Rust, Java answers |
| Rust returns an unknown employee id | ⑪ exception in `toResponse` | Caught in ④, Java answers |

All five end at the same safe place: **Java answers**. This is called a **fallback**.
It is why we can deploy Rust with low risk.

### Exercises

**Exercise 1 — See it live (10 min)**

1. Open http://localhost:5173, log in as the test customer, and open the booking page for salon 1.
   Choose a service and a date.
2. In the backend log, find `Slot engine shadow MATCH`. Write down the salon id, the date and the number of slots.
3. Count the time buttons in the browser. Is the number the same as in the log?

**Exercise 2 — Predict, then run (15 min)**

The README sample request (2 employees, open 09:00–18:00, 60 minutes) returned **33 slots**.
Before you run anything, write your predictions:

- a) `durationMinutes = 120`. How many slots? What is the last time?
- b) Employee 9 gets `"schedule": {"periods": []}`. How many slots? Why is this not the same as `null`?
- c) `now = "2026-12-06T12:00:00"`. What is the first time?

Then send the requests (PowerShell sample in the README) and compare.

**Exercise 3 — Break it on purpose (5 min)**

Stop the `slot-engine` server and open the booking page again.
What does the customer see? What line does the backend log show? Start the slot engine again after.

### You know it when you can

- Draw the 12 steps from memory (roughly).
- Explain why Rust returns **ids** and not names.
- Say what happens at each of the 5 failure points.

### Hand in

Your predictions from exercise 2 and your 3-sentence summary.

---

## Module 2: Rust basics from our code

**Goal:** You can read every line of `schedule.rs` and `booking.rs` and say what each Rust feature does.

- `struct` and `#[derive(...)]`: `SalonHours`, `WorkingPeriod`, `BusyBooking`
- `Option<T>` instead of `null`: `expected_end`, `schedule: Option<&EmployeeSchedule>`
- `match` with a guard: `effective_end`
- `let ... else`: `is_employee_available`
- Borrowing (`&`) vs owning: why the rules take `&[BusyBooking]` and not `Vec<BusyBooking>`
- Iterators: `iter().filter().any()` vs Java streams
- `u32` vs `i64`: why types replace checks

**Exercise idea:** write your first `#[test]` for rule 1 (salon open), using the cases from Module 1 of the migration log.

## Module 3: Domain modeling

**Goal:** You can design a type that makes bad data impossible, and explain DTO vs domain type.

- "Make invalid states unrepresentable": `SalonHours` has no nullable fields
- `None` vs empty list: the employee schedule case
- `TryFrom` as the gate between the outside world and the rules (`api.rs`)
- `enum` for closed sets: `UnavailableReason`, `DayOfWeekDto`
- Parity first: why we copied the midnight bug on purpose

## Module 4: Pure core, I/O at the edge

**Goal:** You can split code into "decides" and "gets data", and say why it matters.

- `lib.rs` vs `main.rs`
- Time as input: why `now` comes from Java
- How a pure function makes tests and comparisons easy
- Compare: Java `computeSlots` reads the database inside the loop; Rust gets all data first

## Module 5: The service boundary

**Goal:** You can design a safe call between two services.

- An API contract on both sides (`SlotEngineRequest.java` ↔ `api.rs`), `/v1` versioning
- `deny_unknown_fields`: strict contracts
- HTTP status codes: 4xx from axum for bad JSON, 422 for valid JSON with wrong content
- Timeouts: why 1 s / 2 s and not 30 s
- The gateway pattern and fallback

## Module 6: Safe rollout

**Goal:** You can plan a release that you can undo in one minute.

- Feature flags: `off` / `shadow` / `on`
- Shadow traffic: compare without risk
- Reading MATCH / MISMATCH logs, and what to do with a mismatch
- Rollback: `SLOT_ENGINE_MODE=off` and restart
- When to delete the old Java code

## Module 7: Performance

**Goal:** You can find where time really goes, measure it, and not guess.

- N+1 queries: Java `findNextAvailableDate` (up to ~60 queries) vs 4 range queries
- Why Rust alone does not fix database time
- Debug vs release builds (`cargo build --release`, `lto`)
- Measuring: log timings, simple benchmarks

## Module 8: Deploy

**Goal:** You can explain each line of the Dockerfile and deploy the service.

- Multi-stage builds: a big build image, a small run image
- Static musl binary on Alpine
- Layer caching with the empty-program trick
- Non-root user, `HOST=0.0.0.0`, `PORT`
- Render private service vs public web service

## Final project ★

1. **Fix the midnight bug** (salon closes at `00:00` → no slots) in Java and Rust in one change.
   Write the plan first, then the code. Update `MIGRATION-LOG.md`.
2. **Move the write path** (`isSlotAvailable`) to Rust yourself, with shadow mode.
   Claude only reviews.

---

## Notes and answers

Write your predictions, summaries and questions here, with the date.
