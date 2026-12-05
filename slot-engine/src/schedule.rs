//! Opening-hours and work-schedule rules.
//!
//! Java source: `Services/Salon/Employee/EmployeeScheduleAvailability.java`.

use chrono::{Datelike, NaiveDate, NaiveTime, TimeDelta, Weekday};

/// The daily opening hours of a salon.
///
/// Java keeps these as two nullable fields on the `Salon` entity.
/// Here both are required. A salon with no hours never reaches this code:
/// the caller must refuse it first (Java does this in `isActiveSalon`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SalonHours {
    pub opening: NaiveTime,
    pub closing: NaiveTime,
}

/// True when an appointment that starts at `start` and lasts `duration_minutes`
/// fits fully inside the salon's opening hours on one day.
///
/// Java: `EmployeeScheduleAvailability.isSalonOpenFor(Salon, LocalTime, int)`.
///
/// Rules (same as Java):
/// 1. The duration must be more than zero.
/// 2. The start must not be before the opening time.
/// 3. The end must not go past midnight into the next day.
/// 4. The end must not be after the closing time (ending exactly at closing is OK).
pub fn is_salon_open_for(hours: SalonHours, start: NaiveTime, duration_minutes: u32) -> bool {
    // Rule 1. `u32` cannot be negative, so only zero is left to refuse.
    if duration_minutes == 0 {
        return false;
    }

    // Rule 2.
    if start < hours.opening {
        return false;
    }

    // `overflowing_add_signed` adds time on a 24-hour clock.
    // It also returns how many seconds "fell over" midnight.
    // Zero means the end is still on the same day.
    let duration = TimeDelta::minutes(i64::from(duration_minutes));
    let (end, seconds_past_midnight) = start.overflowing_add_signed(duration);

    // Rule 3 and rule 4.
    seconds_past_midnight == 0 && end <= hours.closing
}

/// One block of work time on one day of the week, for example Monday 09:00-13:00.
///
/// Java: the `EmployeeWorkingPeriod` entity.
/// Java checks these facts when the owner saves a schedule
/// (`EmployeeScheduleManagementImpl`), so this code can trust them:
/// - `start` is before `end`,
/// - the period is inside the salon opening hours,
/// - periods on the same day do not overlap.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WorkingPeriod {
    pub day: Weekday,
    pub start: NaiveTime,
    pub end: NaiveTime,
}

/// The weekly work plan of one employee.
///
/// Java: the `EmployeeSchedule` entity. One day can have more than one period
/// (for example 09:00-13:00 and 16:00-20:00, with a break between them).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct EmployeeSchedule {
    pub periods: Vec<WorkingPeriod>,
}

/// True when the employee works for the full appointment on that date.
///
/// Java: `EmployeeScheduleAvailability.isEmployeeAvailable(EmployeeSchedule, Salon, LocalDate, LocalTime, int)`.
///
/// Rules (same as Java):
/// 1. The appointment must fit in the salon opening hours (`is_salon_open_for`).
/// 2. **No schedule (`None`)**: the employee works all opening hours, so the answer is `true`.
/// 3. **A schedule with no period on that weekday**: the employee does not work that day, so `false`.
/// 4. Otherwise, ONE period on that weekday must hold the full appointment.
///    The appointment cannot use the end of one period and the start of the next.
pub fn is_employee_available(
    schedule: Option<&EmployeeSchedule>,
    hours: SalonHours,
    date: NaiveDate,
    start: NaiveTime,
    duration_minutes: u32,
) -> bool {
    // Rule 1.
    if !is_salon_open_for(hours, start, duration_minutes) {
        return false;
    }

    // Rule 2. `let ... else` takes the value out of `Some`, or leaves the function on `None`.
    let Some(schedule) = schedule else {
        return true;
    };

    // Rule 1 proved that the end is on the same day, so a plain `+` is safe here.
    let end = start + TimeDelta::minutes(i64::from(duration_minutes));
    let weekday = date.weekday();

    // Rules 3 and 4. `any` on an empty list is `false`, the same as Java `anyMatch`.
    schedule
        .periods
        .iter()
        .filter(|period| period.day == weekday)
        .any(|period| start >= period.start && end <= period.end)
}
