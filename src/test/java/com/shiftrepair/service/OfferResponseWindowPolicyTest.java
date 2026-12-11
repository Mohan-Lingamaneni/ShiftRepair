package com.shiftrepair.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

class OfferResponseWindowPolicyTest {
    private static final Instant NOW = Instant.parse("2026-10-23T15:00:00Z");

    @ParameterizedTest
    @CsvSource({
            "PT72H, PT24H", "PT48H0.000000001S, PT24H", "PT48H, PT12H",
            "PT24H0.000000001S, PT12H", "PT24H, PT6H",
            "PT12H0.000000001S, PT6H", "PT12H, PT2H",
            "PT6H0.000000001S, PT2H", "PT6H, PT30M",
            "PT2H0.000000001S, PT30M", "PT2H, PT15M",
            "PT30M0.000000001S, PT15M", "PT30M, PT5M", "PT1M, PT5M"
    })
    void tiersAndExactBoundariesUseShorterWindow(String remaining, String expected) {
        Instant start = NOW.plus(Duration.parse(remaining));
        Duration window = Duration.parse(expected);
        assertEquals(window, OfferResponseWindowPolicy.window(NOW, start));
        assertEquals(NOW.plus(window).isBefore(start) ? NOW.plus(window) : start,
                OfferResponseWindowPolicy.deadline(NOW, start));
    }

    @Test void startedOrStartingNowCannotReceiveOffers() {
        assertThrows(IllegalArgumentException.class, () -> OfferResponseWindowPolicy.deadline(NOW, NOW));
        assertThrows(IllegalArgumentException.class, () -> OfferResponseWindowPolicy.deadline(NOW, NOW.minusSeconds(1)));
    }

    @Test void daylightSavingChangesUseActualElapsedTime() {
        ZoneId chicago = ZoneId.of("America/Chicago");
        for (ZonedDateTime broadcast : new ZonedDateTime[] {
                ZonedDateTime.of(2027, 3, 14, 1, 30, 0, 0, chicago),
                ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, chicago)
        }) {
            Instant at = broadcast.toInstant();
            Instant start = at.plus(Duration.ofHours(6));
            assertEquals(Duration.ofMinutes(30), OfferResponseWindowPolicy.window(at, start));
            assertEquals(at.plus(Duration.ofMinutes(30)), OfferResponseWindowPolicy.deadline(at, start));
        }
    }
}
