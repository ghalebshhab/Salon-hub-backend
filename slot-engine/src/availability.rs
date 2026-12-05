//! Rules 4-7: lead time, the slot grid, the next free day and the empty-day reason.
//!
//! Java source: `BookingAvailabilityServiceImpl` (`computeSlots`, `meetsMinimumLeadTime`,
//! `latestStart`, `findNextAvailableDate`, `emptyDayReason`, `availableEmployeesAt`).
//!
//! Java loads all the data for the requested day and the next 14 days one time,
//! and sends it here. This module never reads a database or the clock:
//! "now" comes from Java in the input.

use std::collections::{HashMap, HashSet};

use chrono::{Datelike, Days, NaiveDate, NaiveDateTime, NaiveTime, TimeDelta};

use crate::booking::{BusyBooking, has_conflict};
use crate::schedule::{EmployeeSchedule, SalonHours, is_employee_available, is_salon_open_for};

/// Distance between two possible start times. Java: `SLOT_INTERVAL_MINUTES`.
pub const SLOT_INTERVAL_MINUTES: i64 = 15;
/// A customer cannot book a time that starts sooner than this. Java: `MINIMUM_LEAD_MINUTES`.
pub const MINIMUM_LEAD_MINUTES: i64 = 30;
/// How many days after the requested day the "next free day" search checks.
/// Java: `NEXT_AVAILABLE_SEARCH_DAYS`.
pub const NEXT_AVAILABLE_SEARCH_DAYS: u64 = 14;

/// An employee who can do every requested service. Java finds these
/// (`findQualifiedEmployees`) and sends them in name order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Employee {
    pub id: i64,
    /// `None`: no schedule, so the employee works all opening hours.
    pub schedule: Option<EmployeeSchedule>,
}

/// Everything that changes from day to day.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct DayData {
    pub salon_closed: bool,
    pub employees_off: HashSet<i64>,
    /// Busy bookings per employee id.
    pub busy: HashMap<i64, Vec<BusyBooking>>,
}

/// All the input for one availability question.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AvailabilityInput {
    pub now: NaiveDateTime,
    pub hours: SalonHours,
    /// The day the customer asked for.
    pub from_date: NaiveDate,
    pub duration_minutes: u32,
    /// True when the customer picked one employee.
    pub requested_employee: bool,
    pub employees: Vec<Employee>,
    /// Must hold `from_date` and the next `NEXT_AVAILABLE_SEARCH_DAYS` days.
    pub days: HashMap<NaiveDate, DayData>,
}

/// One possible start time and the employees who are free for it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Slot {
    pub time: NaiveTime,
    pub employee_ids: Vec<i64>,
}

/// Why a day has no free time. Java: `BookingUnavailableReason`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UnavailableReason {
    SalonClosed,
    NoQualifiedEmployee,
    TimeOff,
    NotWorking,
    NoTimeLeftToday,
    FullyBooked,
}

impl UnavailableReason {
    /// The same text as the Java constants.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::SalonClosed => "SALON_CLOSED",
            Self::NoQualifiedEmployee => "NO_QUALIFIED_EMPLOYEE",
            Self::TimeOff => "TIME_OFF",
            Self::NotWorking => "NOT_WORKING",
            Self::NoTimeLeftToday => "NO_TIME_LEFT_TODAY",
            Self::FullyBooked => "FULLY_BOOKED",
        }
    }
}

/// The answer. When `slots` is empty, the reason is set, and the next free day is set if one exists.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Availability {
    pub slots: Vec<Slot>,
    pub unavailable_reason: Option<UnavailableReason>,
    pub next_available_date: Option<NaiveDate>,
}

/// The input does not hold data for a day that the calculation needs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MissingDay(pub NaiveDate);

impl AvailabilityInput {
    fn day(&self, date: NaiveDate) -> Result<&DayData, MissingDay> {
        self.days.get(&date).ok_or(MissingDay(date))
    }

    /// Every date the calculation can need: the requested day and the search window.
    fn needed_dates(&self) -> impl Iterator<Item = NaiveDate> + '_ {
        (0..=NEXT_AVAILABLE_SEARCH_DAYS)
            .filter_map(|offset| self.from_date.checked_add_days(Days::new(offset)))
    }
}

/// The full calculation. Java: `buildResponse`.
pub fn calculate(input: &AvailabilityInput) -> Result<Availability, MissingDay> {
    // Check all days first, so a missing day is always an error,
    // not only when the search reaches it.
    if let Some(missing) = input
        .needed_dates()
        .find(|date| !input.days.contains_key(date))
    {
        return Err(MissingDay(missing));
    }

    let slots = compute_slots(input, input.from_date)?;
    if !slots.is_empty() {
        return Ok(Availability {
            slots,
            unavailable_reason: None,
            next_available_date: None,
        });
    }
    Ok(Availability {
        slots,
        unavailable_reason: Some(empty_day_reason(input, input.from_date)?),
        next_available_date: find_next_available_date(input)?,
    })
}

/// Rule 4: the appointment must start at least 30 minutes after "now".
/// Java: `meetsMinimumLeadTime`.
pub fn meets_minimum_lead_time(now: NaiveDateTime, date: NaiveDate, time: NaiveTime) -> bool {
    date.and_time(time) >= now + TimeDelta::minutes(MINIMUM_LEAD_MINUTES)
}

/// Rule 5: every start time on the 15-minute grid (from opening time) with at least one free employee.
/// Java: `computeSlots`.
fn compute_slots(input: &AvailabilityInput, date: NaiveDate) -> Result<Vec<Slot>, MissingDay> {
    let day = input.day(date)?;
    if input.employees.is_empty() || day.salon_closed {
        return Ok(Vec::new());
    }

    let mut slots = Vec::new();
    for candidate in slot_grid(input.hours, input.duration_minutes) {
        if !meets_minimum_lead_time(input.now, date, candidate) {
            continue;
        }
        let employee_ids = free_employee_ids(input, day, date, candidate);
        if !employee_ids.is_empty() {
            slots.push(Slot {
                time: candidate,
                employee_ids,
            });
        }
    }
    Ok(slots)
}

/// Start times from opening time, every 15 minutes, while the appointment still fits
/// in the opening hours. Stops if the clock goes round to the opening time again.
fn slot_grid(hours: SalonHours, duration_minutes: u32) -> impl Iterator<Item = NaiveTime> {
    let step = TimeDelta::minutes(SLOT_INTERVAL_MINUTES);
    std::iter::successors(Some(hours.opening), move |previous| {
        // `+` on NaiveTime goes round midnight, like Java `LocalTime.plusMinutes`.
        let next = *previous + step;
        (next != hours.opening).then_some(next)
    })
    .take_while(move |candidate| is_salon_open_for(hours, *candidate, duration_minutes))
}

/// Java: `availableEmployeesAt`. Keeps the input order (Java sends name order).
fn free_employee_ids(
    input: &AvailabilityInput,
    day: &DayData,
    date: NaiveDate,
    start: NaiveTime,
) -> Vec<i64> {
    input
        .employees
        .iter()
        .filter(|employee| !day.employees_off.contains(&employee.id))
        .filter(|employee| {
            is_employee_available(
                employee.schedule.as_ref(),
                input.hours,
                date,
                start,
                input.duration_minutes,
            )
        })
        .filter(|employee| {
            let busy = day.busy.get(&employee.id).map(Vec::as_slice).unwrap_or(&[]);
            !has_conflict(busy, date, start, input.duration_minutes)
        })
        .map(|employee| employee.id)
        .collect()
}

/// The last start time that still fits in the opening hours. Java: `latestStart`.
fn latest_start(hours: SalonHours, duration_minutes: u32) -> Option<NaiveTime> {
    slot_grid(hours, duration_minutes).last()
}

/// Rule 6: the first later day (up to 14 days) with a free time. Java: `findNextAvailableDate`.
fn find_next_available_date(input: &AvailabilityInput) -> Result<Option<NaiveDate>, MissingDay> {
    if input.employees.is_empty() {
        return Ok(None);
    }
    for date in input.needed_dates().skip(1) {
        if !compute_slots(input, date)?.is_empty() {
            return Ok(Some(date));
        }
    }
    Ok(None)
}

/// Rule 7: why the day has no free time. Java: `emptyDayReason`. The order of the checks is the same as Java.
fn empty_day_reason(
    input: &AvailabilityInput,
    date: NaiveDate,
) -> Result<UnavailableReason, MissingDay> {
    let day = input.day(date)?;
    if day.salon_closed {
        return Ok(UnavailableReason::SalonClosed);
    }
    if input.employees.is_empty() {
        return Ok(UnavailableReason::NoQualifiedEmployee);
    }
    if input.requested_employee
        && let [employee] = input.employees.as_slice()
    {
        if day.employees_off.contains(&employee.id) {
            return Ok(UnavailableReason::TimeOff);
        }
        if let Some(schedule) = &employee.schedule
            && schedule
                .periods
                .iter()
                .all(|period| period.day != date.weekday())
        {
            return Ok(UnavailableReason::NotWorking);
        }
    }
    let today = input.now.date();
    let no_time_left = latest_start(input.hours, input.duration_minutes)
        .is_none_or(|last| !meets_minimum_lead_time(input.now, date, last));
    if date == today && no_time_left {
        return Ok(UnavailableReason::NoTimeLeftToday);
    }
    Ok(UnavailableReason::FullyBooked)
}
