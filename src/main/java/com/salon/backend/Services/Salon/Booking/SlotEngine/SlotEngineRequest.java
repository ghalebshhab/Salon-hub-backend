package com.salon.backend.Services.Salon.Booking.SlotEngine;

import java.util.List;

/**
 * The JSON body of {@code POST /v1/availability} on the Rust slot engine.
 * Rust side: {@code slot-engine/src/api.rs} ({@code AvailabilityRequest}).
 *
 * <p>Dates and times are plain ISO strings ({@code 2026-12-06}, {@code 09:00:00},
 * {@code 2026-12-06T09:00:00}). We format them ourselves, so the contract does not
 * depend on the Jackson date settings.
 */
public record SlotEngineRequest(
        String now,
        SalonHours salon,
        String fromDate,
        int durationMinutes,
        Long requestedEmployeeId,
        List<Employee> employees,
        List<Day> days
) {

    public record SalonHours(String opening, String closing) {
    }

    /** {@code schedule} is null when the employee has no schedule (works all opening hours). */
    public record Employee(Long id, Schedule schedule) {
    }

    public record Schedule(List<Period> periods) {
    }

    /** {@code day} is a {@link java.time.DayOfWeek} name, for example {@code MONDAY}. */
    public record Period(String day, String start, String end) {
    }

    public record Day(String date, boolean salonClosed, List<Long> employeesOff, List<BusyBooking> busy) {
    }

    public record BusyBooking(
            Long employeeId,
            String start,
            int durationMinutes,
            boolean inProgress,
            String expectedEnd
    ) {
    }
}
