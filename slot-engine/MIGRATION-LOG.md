# Slot engine migration log

This file records each Java rule that moved to Rust.
For each rule, it records where the Java code is, where the Rust code is, and the edge cases.

**Parity first:** Rust must give the same answer as Java, also for strange cases.
When we find a strange case, we write it here. We do not fix it during the move.
We fix it later in a separate change, in Java and Rust at the same time.

## Rules

| # | Rule | Java | Rust | Status |
|---|------|------|------|--------|
| 1 | Salon open for a time range | `EmployeeScheduleAvailability.isSalonOpenFor` | `schedule::is_salon_open_for` | Moved |
| 2 | Employee works in a time range | `EmployeeScheduleAvailability.isEmployeeAvailable` | `schedule::is_employee_available` | Moved |
| 3 | Booking conflict (with extended end) | `BookingAvailabilityServiceImpl.hasConflict` / `effectiveEnd` | `booking::has_conflict` / `effective_end` | Moved |
| 4 | Minimum lead time (30 min) | `BookingAvailabilityServiceImpl.meetsMinimumLeadTime` | `availability::meets_minimum_lead_time` | Moved |
| 5 | 15-minute slot grid | `BookingAvailabilityServiceImpl.computeSlots` / `latestStart` | `availability::compute_slots` / `slot_grid` | Moved |
| 6 | Next free day (14 days) | `BookingAvailabilityServiceImpl.findNextAvailableDate` | `availability::find_next_available_date` | Moved |
| 7 | Empty-day reason | `BookingAvailabilityServiceImpl.emptyDayReason` | `availability::empty_day_reason` | Moved |

Status of the rollout: Java calls Rust through `SlotEngineGateway` for the customer
"available times" screen and the reschedule screen. Mode `off` by default; `shadow` on the local dev backend.

## What stays in Java, and why

| Java code | Why it stays |
|-----------|--------------|
| `findQualifiedEmployees` | It reads employees and their service skills from the database. Java sends only the qualified employees. |
| `isSlotAvailable`, `isOnSlotGrid` | The **write path**: the last check when a booking is saved, inside the save transaction. We move the read path first; the write path moves only after the read path ran in `on` mode without problems. |
| `getAssignableEmployees`, `employeeUnavailableReason` | Owner screens with low traffic. No gain yet. |
| Names and specialties of employees | Rust returns ids only. Java adds the display data. |

## Edge cases

### Rule 1: salon open for a time range

| Case | Java | Rust | Note |
|------|------|------|------|
| Opening or closing time is null | `false` | Cannot happen: `SalonHours` needs both | Java must refuse the salon before it calls Rust. |
| Duration is 0 | `false` | `false` | Same. |
| Duration is negative | `false` | Cannot happen: `u32` | The JSON parser refuses a negative number (Step 4). |
| End is exactly at closing time | `true` | `true` | Same. |
| End goes past midnight | `false` | `false` | Same. |
| **Salon closes at midnight (closing = 00:00)** | `false` for every slot | `false` for every slot | **Possible bug.** A salon that is open until midnight gets no free times. We kept the Java behavior. Fix it later in both languages. |

### Rule 2: employee works in a time range

| Case | Java | Rust | Note |
|------|------|------|------|
| Date is null | `false` | Cannot happen: `NaiveDate` is required | |
| Salon is not open for the time | `false` | `false` | Uses rule 1. |
| **Employee has no schedule** (`null`) | `true` | `true` (`None`) | The employee works all opening hours. Important: this is NOT the same as an empty schedule. |
| **Schedule exists, but no period on that weekday** | `false` | `false` | An empty schedule means "never works". |
| Appointment fits in one period | `true` | `true` | Start = period start and end = period end are both OK. |
| **Appointment covers a break** (09:00-13:00 and 14:00-18:00, book 12:30 for 60 min) | `false` | `false` | One period must hold the full appointment. Two periods next to each other (09:00-13:00, 13:00-18:00) also do not join. Possible product question, not a bug in the move. |
| Period crosses midnight | Cannot be saved | Cannot happen | The save code needs start < end. |

### Rule 3: booking conflict

| Case | Java | Rust | Note |
|------|------|------|------|
| New booking starts when an old one ends (touching) | No conflict | No conflict | Strict `<` on both sides. |
| IN_PROGRESS booking with expected end later than planned | Uses expected end | Uses expected end | |
| IN_PROGRESS booking with expected end earlier than planned | Uses planned end | Uses planned end | A booking never gets shorter. |
| Expected end on a booking that is not IN_PROGRESS | Ignored | Ignored | Java sends `null` for these. |
| A booking from the day before that runs past midnight | Not seen | Not seen | Both load bookings by booking date only. Salon hours stop this in practice. |

### Rules 4-7

| Case | Java | Rust | Note |
|------|------|------|------|
| "Now" | Read many times during one request | Read one time by Java, sent in the request | A request at an exact minute boundary can give one slot more or less in one path. Rare shadow mismatch; not a bug. |
| Grid goes round midnight | Stops at opening time | Stops at opening time | Same loop. |
| `requestedEmployeeId` set and only that employee qualifies | TIME_OFF / NOT_WORKING checks | Same | Rust only needs "is it set", not the id. |
| Salon closed and no qualified employee | SALON_CLOSED | SALON_CLOSED | Closed is checked first. |
| Day data missing in the request | Cannot happen (Java reads the DB) | HTTP 422 | Java then answers with the Java path. |
| Rust down, slow (> 2 s) or error | — | — | `SlotEngineGateway` logs a warning, Java answers. The customer sees no error. |
