package com.salon.backend.Services.Salon.Booking.SlotEngine;

import com.salon.backend.Entities.salons.Salon;
import com.salon.backend.Entities.users.User;

import java.time.LocalDate;
import java.util.List;

/**
 * One availability question, before Java loads the data for it.
 *
 * @param employees           the qualified employees, in name order
 * @param excludedBookingId   a booking to ignore (the booking that is being rescheduled), or null
 * @param requestedEmployeeId the employee the customer picked, or null
 */
public record SlotEngineQuery(
        Salon salon,
        List<User> employees,
        LocalDate date,
        int durationMinutes,
        Long excludedBookingId,
        Long requestedEmployeeId
) {
}
