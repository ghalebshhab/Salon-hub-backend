package com.salon.backend.Services.Salon.Booking.SlotEngine;

import java.util.List;

/**
 * The JSON answer of the Rust slot engine.
 * Rust side: {@code slot-engine/src/api.rs} ({@code AvailabilityResponse}).
 * Employees come back as ids only; Java adds names and specialties.
 */
public record SlotEngineResult(
        List<Slot> slots,
        String unavailableReason,
        String nextAvailableDate
) {

    public record Slot(String time, List<Long> employeeIds) {
    }
}
