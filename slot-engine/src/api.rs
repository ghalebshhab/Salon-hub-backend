//! The HTTP contract: JSON shapes and the `POST /v1/availability` handler.
//!
//! The JSON types ("DTOs") are kept apart from the rule types on purpose.
//! The JSON can change (new field, new name) without a change to the rules, and the other way round.
//! Java side of the contract: `Services/Salon/Booking/SlotEngine/SlotEngineRequest.java` and `SlotEngineResult.java`.

use std::collections::{HashMap, HashSet};

use axum::Json;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use chrono::{NaiveDate, NaiveDateTime, NaiveTime, Weekday};
use serde::{Deserialize, Serialize};

use crate::availability::{self, AvailabilityInput, DayData, Employee};
use crate::booking::BusyBooking;
use crate::schedule::{EmployeeSchedule, SalonHours, WorkingPeriod};

// ---------- Request (Java -> Rust) ----------

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct AvailabilityRequest {
    pub now: NaiveDateTime,
    pub salon: SalonHoursDto,
    pub from_date: NaiveDate,
    pub duration_minutes: u32,
    pub requested_employee_id: Option<i64>,
    pub employees: Vec<EmployeeDto>,
    pub days: Vec<DayDto>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct SalonHoursDto {
    pub opening: NaiveTime,
    pub closing: NaiveTime,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct EmployeeDto {
    pub id: i64,
    pub schedule: Option<ScheduleDto>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct ScheduleDto {
    pub periods: Vec<PeriodDto>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct PeriodDto {
    pub day: DayOfWeekDto,
    pub start: NaiveTime,
    pub end: NaiveTime,
}

/// Java `java.time.DayOfWeek` names.
#[derive(Debug, Clone, Copy, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum DayOfWeekDto {
    Monday,
    Tuesday,
    Wednesday,
    Thursday,
    Friday,
    Saturday,
    Sunday,
}

impl From<DayOfWeekDto> for Weekday {
    fn from(day: DayOfWeekDto) -> Self {
        match day {
            DayOfWeekDto::Monday => Weekday::Mon,
            DayOfWeekDto::Tuesday => Weekday::Tue,
            DayOfWeekDto::Wednesday => Weekday::Wed,
            DayOfWeekDto::Thursday => Weekday::Thu,
            DayOfWeekDto::Friday => Weekday::Fri,
            DayOfWeekDto::Saturday => Weekday::Sat,
            DayOfWeekDto::Sunday => Weekday::Sun,
        }
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct DayDto {
    pub date: NaiveDate,
    pub salon_closed: bool,
    pub employees_off: Vec<i64>,
    pub busy: Vec<BusyBookingDto>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct BusyBookingDto {
    pub employee_id: i64,
    pub start: NaiveDateTime,
    pub duration_minutes: u32,
    pub in_progress: bool,
    pub expected_end: Option<NaiveDateTime>,
}

// ---------- Response (Rust -> Java) ----------

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AvailabilityResponse {
    pub slots: Vec<SlotDto>,
    pub unavailable_reason: Option<&'static str>,
    pub next_available_date: Option<NaiveDate>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SlotDto {
    pub time: NaiveTime,
    pub employee_ids: Vec<i64>,
}

#[derive(Debug, Serialize)]
struct ErrorBody {
    error: String,
}

/// A request that has valid JSON but wrong content. Answered with HTTP 422.
#[derive(Debug, PartialEq, Eq)]
pub struct InvalidRequest(pub String);

impl IntoResponse for InvalidRequest {
    fn into_response(self) -> Response {
        (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(ErrorBody { error: self.0 }),
        )
            .into_response()
    }
}

// ---------- Conversion: DTO -> rule types ----------

impl TryFrom<AvailabilityRequest> for AvailabilityInput {
    type Error = InvalidRequest;

    fn try_from(request: AvailabilityRequest) -> Result<Self, Self::Error> {
        let mut days = HashMap::with_capacity(request.days.len());
        for day in request.days {
            let date = day.date;
            let mut busy: HashMap<i64, Vec<BusyBooking>> = HashMap::new();
            for booking in day.busy {
                busy.entry(booking.employee_id)
                    .or_default()
                    .push(BusyBooking {
                        start: booking.start,
                        duration_minutes: booking.duration_minutes,
                        in_progress: booking.in_progress,
                        expected_end: booking.expected_end,
                    });
            }
            let data = DayData {
                salon_closed: day.salon_closed,
                employees_off: day.employees_off.into_iter().collect::<HashSet<_>>(),
                busy,
            };
            if days.insert(date, data).is_some() {
                return Err(InvalidRequest(format!(
                    "day {date} is sent more than one time"
                )));
            }
        }

        let employees = request
            .employees
            .into_iter()
            .map(|employee| Employee {
                id: employee.id,
                schedule: employee.schedule.map(|schedule| EmployeeSchedule {
                    periods: schedule
                        .periods
                        .into_iter()
                        .map(|period| WorkingPeriod {
                            day: period.day.into(),
                            start: period.start,
                            end: period.end,
                        })
                        .collect(),
                }),
            })
            .collect();

        Ok(AvailabilityInput {
            now: request.now,
            hours: SalonHours {
                opening: request.salon.opening,
                closing: request.salon.closing,
            },
            from_date: request.from_date,
            duration_minutes: request.duration_minutes,
            requested_employee: request.requested_employee_id.is_some(),
            employees,
            days,
        })
    }
}

// ---------- Handler ----------

/// POST /v1/availability
///
/// Bad JSON (wrong type, missing field, unknown field) is refused by axum with a 4xx answer.
/// Good JSON with a missing or repeated day is refused here with 422.
pub async fn availability(
    Json(request): Json<AvailabilityRequest>,
) -> Result<Json<AvailabilityResponse>, InvalidRequest> {
    let input = AvailabilityInput::try_from(request)?;
    let result = availability::calculate(&input)
        .map_err(|missing| InvalidRequest(format!("no data for day {}", missing.0)))?;

    Ok(Json(AvailabilityResponse {
        slots: result
            .slots
            .into_iter()
            .map(|slot| SlotDto {
                time: slot.time,
                employee_ids: slot.employee_ids,
            })
            .collect(),
        unavailable_reason: result.unavailable_reason.map(|reason| reason.as_str()),
        next_available_date: result.next_available_date,
    }))
}
