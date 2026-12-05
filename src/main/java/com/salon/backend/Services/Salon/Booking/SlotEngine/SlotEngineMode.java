package com.salon.backend.Services.Salon.Booking.SlotEngine;

import java.util.Locale;

/**
 * Who calculates the free appointment times.
 *
 * <ul>
 *   <li>{@code OFF}: only Java. The Rust slot engine is not called.</li>
 *   <li>{@code SHADOW}: Java and Rust both calculate. Java's answer goes to the customer,
 *       and any difference is written to the log.</li>
 *   <li>{@code ON}: Rust's answer goes to the customer. If Rust fails, Java answers.</li>
 * </ul>
 */
public enum SlotEngineMode {
    OFF,
    SHADOW,
    ON;

    /** Reads {@code slot-engine.mode}. An unknown value is OFF, the safe choice. */
    public static SlotEngineMode parse(String value) {
        if (value == null || value.isBlank()) {
            return OFF;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return OFF;
        }
    }
}
