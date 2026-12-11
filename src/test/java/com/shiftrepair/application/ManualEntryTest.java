package com.shiftrepair.application;

import com.shiftrepair.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class ManualEntryTest {
    @Test void qualificationsRoundTripWithRoleSkillAndInclusiveCertificationExpiry() {
        var qualifications = ManualEntry.qualifications("ROLE:Cashier\nSKILL:Register\nCERTIFICATION:Food safety|2027-12-31");
        assertEquals(3, qualifications.size());
        assertEquals(qualifications, ManualEntry.qualifications(ManualEntry.qualifications(qualifications)));
        var expiry = qualifications.stream().filter(q -> q.qualification().type() == Qualification.Type.CERTIFICATION).findFirst().orElseThrow().expiresAt().orElseThrow();
        assertEquals(LocalDate.of(2028, 1, 1), expiry.atZone(DisplayText.ZONE).toLocalDate());
    }
    @ParameterizedTest @ValueSource(strings = {"unknown:Role", "ROLE:", "ROLE:Cashier\nROLE:Cashier", "CERTIFICATION:Safety|wrong", "ROLE Cashier", "ROLE:Cashier|2027-01-01|extra"})
    void invalidQualificationEntryRejected(String text) { assertThrows(UserInputException.class, () -> ManualEntry.qualifications(text)); }
    @Test void overnightAvailabilityAndAdjacentWindowsUseDates() {
        var availability = ManualEntry.availability("2026-10-23T22:00 / 2026-10-24T00:00\n2026-10-24T00:00 / 2026-10-24T02:00");
        assertTrue(availability.covers(ManualEntry.window("2026-10-23T23:00", "2026-10-24T01:00")));
        assertEquals(availability, ManualEntry.availability(ManualEntry.availability(availability)));
    }
    @ParameterizedTest @ValueSource(strings = {"2026-03-08T02:30", "2026-11-01T01:30", "2026-13-01T10:00", "not a date"})
    void malformedAndAmbiguousLocalTimesAreNotSilentlyAdjusted(String time) { assertThrows(UserInputException.class, () -> ManualEntry.instant(time)); }
    @Test void impossibleOrIncompleteIntervalsRejected() {
        assertThrows(UserInputException.class, () -> ManualEntry.window("2026-10-23T22:00", "2026-10-23T02:00"));
        assertThrows(UserInputException.class, () -> ManualEntry.availability("2026-10-23T22:00"));
    }
}
