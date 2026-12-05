//! Rule 3: booking conflicts.
//!
//! Java source: `BookingAvailabilityServiceImpl.hasConflict` and `effectiveEnd`.

use chrono::{NaiveDate, NaiveDateTime, NaiveTime, TimeDelta};

/// A booking that holds an employee's time (status PENDING, ACCEPTED or IN_PROGRESS).
///
/// Java picks these bookings with `BUSY_STATUSES` and sends only them.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BusyBooking {
    pub start: NaiveDateTime,
    pub duration_minutes: u32,
    /// True when the status is IN_PROGRESS.
    pub in_progress: bool,
    /// `tracking.expectedEndAt` in Java. Only used when `in_progress` is true.
    pub expected_end: Option<NaiveDateTime>,
}

/// When the booking really stops holding the employee.
///
/// A running service that took longer than planned holds the employee
/// until its expected end. A shorter expected end never makes the booking shorter.
pub fn effective_end(booking: &BusyBooking) -> NaiveDateTime {
    let planned_end = booking.start + TimeDelta::minutes(i64::from(booking.duration_minutes));
    match (booking.in_progress, booking.expected_end) {
        (true, Some(expected_end)) if expected_end > planned_end => expected_end,
        _ => planned_end,
    }
}

/// True when a new appointment overlaps one of the employee's busy bookings.
///
/// Two time ranges overlap when each one starts before the other one ends.
/// Touching ranges (one ends at 10:00, the next starts at 10:00) do not overlap.
pub fn has_conflict(
    busy: &[BusyBooking],
    date: NaiveDate,
    start: NaiveTime,
    duration_minutes: u32,
) -> bool {
    let candidate_start = date.and_time(start);
    let candidate_end = candidate_start + TimeDelta::minutes(i64::from(duration_minutes));
    busy.iter()
        .any(|existing| existing.start < candidate_end && candidate_start < effective_end(existing))
}
