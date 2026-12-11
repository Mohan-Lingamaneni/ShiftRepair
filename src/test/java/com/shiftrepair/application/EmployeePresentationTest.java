package com.shiftrepair.application;

import com.shiftrepair.model.Shift;
import com.shiftrepair.model.TimeWindow;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EmployeePresentationTest {
    private static Shift shift(String id, String start, String end) {
        return new Shift(id, "Main Store", new TimeWindow(Instant.parse(start), Instant.parse(end)),
                Set.of(), Optional.of("employee"));
    }

    @Test void scheduleUsesStoreLocalDateAndShowsOvernightShiftOnBothDays() {
        Shift overnight = shift("overnight", "2026-11-24T05:30:00Z", "2026-11-24T08:30:00Z");
        assertEquals(List.of(overnight), EmployeePresentation.assignedOn(List.of(overnight), LocalDate.of(2026, 11, 23)));
        assertEquals(List.of(overnight), EmployeePresentation.assignedOn(List.of(overnight), LocalDate.of(2026, 11, 24)));
        assertTrue(EmployeePresentation.assignedOn(List.of(overnight), LocalDate.of(2026, 11, 25)).isEmpty());
    }

    @Test void nextShiftAndCountUseActualIntervals() {
        Shift current = shift("current", "2026-11-23T16:00:00Z", "2026-11-23T20:00:00Z");
        Shift future = shift("future", "2026-11-24T16:00:00Z", "2026-11-24T20:00:00Z");
        var now = Instant.parse("2026-11-23T18:00:00Z");
        assertEquals(current, EmployeePresentation.nextAssigned(List.of(future, current), now).orElseThrow());
        assertEquals(1, EmployeePresentation.upcomingCount(List.of(current, future), now));
    }

    @Test void scheduledHoursClipAtCompanyPeriodBoundary() {
        Shift crossBoundary = shift("cross", "2026-11-24T05:00:00Z", "2026-11-24T08:00:00Z");
        var period = new TimeWindow(Instant.parse("2026-11-24T06:00:00Z"),
                Instant.parse("2026-12-01T06:00:00Z"));
        assertEquals(0, new BigDecimal("2").compareTo(EmployeePresentation.scheduledHours(List.of(crossBoundary), period)));
    }
}
