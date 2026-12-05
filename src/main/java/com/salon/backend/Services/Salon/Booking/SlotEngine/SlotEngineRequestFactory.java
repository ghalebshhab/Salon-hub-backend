package com.salon.backend.Services.Salon.Booking.SlotEngine;

import com.salon.backend.Entities.salons.bookings.Booking;
import com.salon.backend.Entities.salons.bookings.BookingStatus;
import com.salon.backend.Entities.salons.schedule.EmployeeSchedule;
import com.salon.backend.Entities.salons.schedule.EmployeeTimeOff;
import com.salon.backend.Entities.salons.schedule.SalonClosure;
import com.salon.backend.Entities.users.User;
import com.salon.backend.Repositories.Salon.BookingRepo;
import com.salon.backend.Repositories.Salon.EmployeeScheduleRepo;
import com.salon.backend.Repositories.Salon.EmployeeTimeOffRepo;
import com.salon.backend.Repositories.Salon.SalonClosureRepo;
import com.salon.backend.Services.Salon.Booking.BookingAvailabilityServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Loads everything the slot engine needs, for the requested day and the next 14 days,
 * with 4 queries in total. The Java path loads the same data again for each day it checks
 * (up to about 60 queries when a day is full).
 *
 * <p>The data is the same data the Java path uses, so both paths can be compared.
 */
@Component
@RequiredArgsConstructor
public class SlotEngineRequestFactory {

    private final EmployeeScheduleRepo scheduleRepo;
    private final BookingRepo bookingRepo;
    private final EmployeeTimeOffRepo timeOffRepo;
    private final SalonClosureRepo closureRepo;
    private final Clock clock;

    public SlotEngineRequest build(SlotEngineQuery query) {
        LocalDate fromDate = query.date();
        LocalDate toDate = fromDate.plusDays(BookingAvailabilityServiceImpl.NEXT_AVAILABLE_SEARCH_DAYS);
        List<Long> employeeIds = query.employees().stream().map(User::getId).toList();

        List<SalonClosure> closures = closureRepo.findOverlapping(query.salon().getId(), fromDate, toDate);
        Map<Long, EmployeeSchedule> schedules = Map.of();
        List<EmployeeTimeOff> timeOff = List.of();
        Map<LocalDate, List<Booking>> bookingsByDate = Map.of();
        // An empty IN () list is not valid SQL on every database, so skip these queries.
        if (!employeeIds.isEmpty()) {
            schedules = scheduleRepo.findByEmployeeIdIn(employeeIds).stream()
                    .collect(Collectors.toMap(schedule -> schedule.getEmployee().getId(), Function.identity()));
            timeOff = timeOffRepo.findOverlapping(employeeIds, fromDate, toDate);
            bookingsByDate = bookingRepo.findByAssignedEmployeeIdInAndBookingDateBetweenAndStatusIn(
                            employeeIds, fromDate, toDate, BookingAvailabilityServiceImpl.BUSY_STATUSES)
                    .stream()
                    .filter(booking -> !Objects.equals(booking.getId(), query.excludedBookingId()))
                    .collect(Collectors.groupingBy(Booking::getBookingDate));
        }

        List<SlotEngineRequest.Day> days = new ArrayList<>();
        for (LocalDate date = fromDate; !date.isAfter(toDate); date = date.plusDays(1)) {
            days.add(day(date, closures, timeOff, bookingsByDate.getOrDefault(date, List.of())));
        }

        Map<Long, EmployeeSchedule> schedulesById = schedules;
        List<SlotEngineRequest.Employee> employees = query.employees().stream()
                .map(user -> new SlotEngineRequest.Employee(user.getId(), schedule(schedulesById.get(user.getId()))))
                .toList();

        return new SlotEngineRequest(
                LocalDateTime.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                new SlotEngineRequest.SalonHours(
                        time(query.salon().getOpeningTime()),
                        time(query.salon().getClosingTime())),
                fromDate.toString(),
                query.durationMinutes(),
                query.requestedEmployeeId(),
                employees,
                days
        );
    }

    private SlotEngineRequest.Day day(
            LocalDate date,
            List<SalonClosure> closures,
            List<EmployeeTimeOff> timeOff,
            List<Booking> bookings) {
        boolean salonClosed = closures.stream().anyMatch(closure -> closure.covers(date));
        List<Long> employeesOff = timeOff.stream()
                .filter(entry -> entry.covers(date))
                .map(entry -> entry.getEmployee().getId())
                .distinct()
                .toList();
        List<SlotEngineRequest.BusyBooking> busy = bookings.stream()
                .map(this::busyBooking)
                .toList();
        return new SlotEngineRequest.Day(date.toString(), salonClosed, employeesOff, busy);
    }

    private SlotEngineRequest.BusyBooking busyBooking(Booking booking) {
        boolean inProgress = booking.getStatus() == BookingStatus.IN_PROGRESS;
        LocalDateTime expectedEnd = inProgress && booking.getTracking() != null
                ? booking.getTracking().getExpectedEndAt()
                : null;
        return new SlotEngineRequest.BusyBooking(
                booking.getAssignedEmployee().getId(),
                LocalDateTime.of(booking.getBookingDate(), booking.getBookingTime())
                        .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                booking.getTotalDurationMinutes(),
                inProgress,
                expectedEnd == null ? null : expectedEnd.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        );
    }

    private SlotEngineRequest.Schedule schedule(EmployeeSchedule schedule) {
        if (schedule == null) {
            return null;
        }
        return new SlotEngineRequest.Schedule(schedule.getPeriods().stream()
                .map(period -> new SlotEngineRequest.Period(
                        period.getDayOfWeek().name(),
                        time(period.getStartTime()),
                        time(period.getEndTime())))
                .toList());
    }

    /** Always {@code HH:mm:ss}; {@code LocalTime.toString()} drops zero seconds. */
    private static String time(java.time.LocalTime time) {
        return time.format(DateTimeFormatter.ISO_LOCAL_TIME);
    }
}
