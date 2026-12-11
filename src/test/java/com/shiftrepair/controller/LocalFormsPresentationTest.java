package com.shiftrepair.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import com.shiftrepair.model.Qualification;
import com.shiftrepair.application.DisplayText;
import com.shiftrepair.application.UserInputException;
import org.junit.jupiter.api.Test;

class LocalFormsPresentationTest {
    @Test
    void minimumAllowanceIsRoundedUpWithoutChangingTheExactDecisionValue() {
        assertEquals("1.73", LocalForms.displayHours(new BigDecimal("1.725445615917"), true));
        assertEquals("0.01", LocalForms.displayHours(new BigDecimal("0.0001"), true));
        assertEquals("0", LocalForms.displayHours(BigDecimal.ZERO, true));
    }

    @Test
    void projectionsUseReadableTwoDecimalPresentation() {
        assertEquals("41.73", LocalForms.displayHours(new BigDecimal("41.725445615917"), false));
        assertEquals("2.5", LocalForms.displayHours(new BigDecimal("2.5000"), false));
    }

    @Test void twelveHourEntryHandlesMidnightNoonAndExactMinutes() {
        var day = LocalDate.of(2026, 11, 21);
        assertEquals(LocalDateTime.of(2026, 11, 21, 0, 0),
                LocalForms.formInstant(day, "12:00", "AM", "start").atZone(DisplayText.ZONE).toLocalDateTime());
        assertEquals(LocalDateTime.of(2026, 11, 21, 12, 0),
                LocalForms.formInstant(day, "12:00", "PM", "start").atZone(DisplayText.ZONE).toLocalDateTime());
        assertEquals(LocalDateTime.of(2026, 11, 21, 13, 7),
                LocalForms.formInstant(day, "1:07", "PM", "start").atZone(DisplayText.ZONE).toLocalDateTime());
    }

    @Test void invalidAndIncompleteTimesKeepExplicitErrors() {
        assertTrue(assertThrows(UserInputException.class,
                () -> LocalForms.formInstant(null, "2:00", "PM", "start")).getMessage().contains("Complete"));
        for (String input : new String[]{"13:00", "1:60", "1:5", "word"})
            assertThrows(UserInputException.class,
                    () -> LocalForms.formInstant(LocalDate.of(2026, 11, 21), input, "PM", "start"));
    }

    @Test void daylightSavingGapAndRepeatedHourRemainRejected() {
        assertThrows(UserInputException.class,
                () -> LocalForms.formInstant(LocalDate.of(2026, 3, 8), "2:30", "AM", "start"));
        assertThrows(UserInputException.class,
                () -> LocalForms.formInstant(LocalDate.of(2026, 11, 1), "1:30", "AM", "start"));
    }

    @Test void suggestionsAreSeparatedByTypeEvenWhenCodesMatch() {
        var names = LocalForms.qualificationSuggestions(List.of(
                new Qualification(Qualification.Type.ROLE, "Cashier"),
                new Qualification(Qualification.Type.ROLE, "Barista"),
                new Qualification(Qualification.Type.SKILL, "Cashier"),
                new Qualification(Qualification.Type.SKILL, "Register"),
                new Qualification(Qualification.Type.CERTIFICATION, "Food safety"),
                new Qualification(Qualification.Type.ROLE, "Cashier")));
        assertEquals(List.of("Barista", "Cashier"), names.get(Qualification.Type.ROLE));
        assertEquals(List.of("Cashier", "Register"), names.get(Qualification.Type.SKILL));
        assertEquals(List.of("Food safety"), names.get(Qualification.Type.CERTIFICATION));
    }

    @Test void emptyNormalCatalogStillProvidesEachEditableCategory() {
        var names = LocalForms.qualificationSuggestions(List.of());
        for (var type : Qualification.Type.values()) assertEquals(List.of(), names.get(type));
    }
}
