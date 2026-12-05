package com.salon.backend.Services.Salon.Booking.SlotEngine;

import com.salon.backend.DTOs.Salon.Booking.BookingAvailabilityResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.function.Function;

/**
 * The one door to the Rust slot engine. It knows the mode and keeps the customer safe:
 * no error from the slot engine ever reaches the customer.
 */
@Slf4j
@Component
public class SlotEngineGateway {

    private final SlotEngineMode mode;
    private final SlotEngineClient client;
    private final SlotEngineRequestFactory requestFactory;

    @Autowired
    public SlotEngineGateway(
            @Value("${slot-engine.mode:off}") String mode,
            SlotEngineClient client,
            SlotEngineRequestFactory requestFactory) {
        this(SlotEngineMode.parse(mode), client, requestFactory);
        log.info("Slot engine mode: {}", this.mode);
    }

    private SlotEngineGateway(SlotEngineMode mode, SlotEngineClient client, SlotEngineRequestFactory requestFactory) {
        this.mode = mode;
        this.client = client;
        this.requestFactory = requestFactory;
    }

    /** A gateway that never calls Rust. For unit tests that build services by hand. */
    public static SlotEngineGateway off() {
        return new SlotEngineGateway(SlotEngineMode.OFF, null, null);
    }

    public SlotEngineMode mode() {
        return mode;
    }

    /**
     * Asks Rust and converts the answer. Empty when the mode is OFF or anything fails
     * (Rust is down, slow, sends an error, or sends an employee id Java does not know).
     */
    public Optional<BookingAvailabilityResponse> calculate(
            SlotEngineQuery query,
            Function<SlotEngineResult, BookingAvailabilityResponse> toResponse) {
        if (mode == SlotEngineMode.OFF) {
            return Optional.empty();
        }
        long startedAt = System.nanoTime();
        try {
            SlotEngineResult result = client.availability(requestFactory.build(query));
            BookingAvailabilityResponse response = toResponse.apply(result);
            log.debug("Slot engine answered for salon {} on {} in {} ms",
                    query.salon().getId(), query.date(), (System.nanoTime() - startedAt) / 1_000_000);
            return Optional.of(response);
        } catch (RuntimeException failure) {
            log.warn("Slot engine failed for salon {} on {}; Java answers instead: {}",
                    query.salon().getId(), query.date(), failure.toString());
            return Optional.empty();
        }
    }

    /** SHADOW mode: compare both answers. Java's answer is the one the customer gets. */
    public void reportShadow(
            SlotEngineQuery query,
            BookingAvailabilityResponse javaAnswer,
            BookingAvailabilityResponse rustAnswer) {
        if (javaAnswer.equals(rustAnswer)) {
            log.info("Slot engine shadow MATCH: salon {}, date {}, {} min, {} slots",
                    query.salon().getId(), query.date(), query.durationMinutes(), javaAnswer.slots().size());
            return;
        }
        log.warn("Slot engine shadow MISMATCH: salon {}, date {}, {} min, employee {}"
                        + "\n  java: {} slots, reason {}, next {}, slots {}"
                        + "\n  rust: {} slots, reason {}, next {}, slots {}",
                query.salon().getId(), query.date(), query.durationMinutes(), query.requestedEmployeeId(),
                javaAnswer.slots().size(), javaAnswer.unavailableReason(), javaAnswer.nextAvailableDate(),
                javaAnswer.slots(),
                rustAnswer.slots().size(), rustAnswer.unavailableReason(), rustAnswer.nextAvailableDate(),
                rustAnswer.slots());
    }
}
