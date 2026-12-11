package com.shiftrepair.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Chooses a response window from the actual time left until a shift starts. */
public final class OfferResponseWindowPolicy {
    private static final Duration H48 = Duration.ofHours(48);
    private static final Duration H24 = Duration.ofHours(24);
    private static final Duration H12 = Duration.ofHours(12);
    private static final Duration H6 = Duration.ofHours(6);
    private static final Duration H2 = Duration.ofHours(2);
    private static final Duration M30 = Duration.ofMinutes(30);
    private static final Duration M15 = Duration.ofMinutes(15);
    private static final Duration M5 = Duration.ofMinutes(5);

    private OfferResponseWindowPolicy() { }

    public static Duration window(Instant broadcastAt, Instant shiftStartsAt) {
        Objects.requireNonNull(broadcastAt, "broadcastAt");
        Objects.requireNonNull(shiftStartsAt, "shiftStartsAt");
        if (!shiftStartsAt.isAfter(broadcastAt)) {
            throw new IllegalArgumentException("Offers require a future shift");
        }
        Duration remaining = Duration.between(broadcastAt, shiftStartsAt);
        if (remaining.compareTo(H48) > 0) return H24;
        if (remaining.compareTo(H24) > 0) return H12;
        if (remaining.compareTo(H12) > 0) return H6;
        if (remaining.compareTo(H6) > 0) return H2;
        if (remaining.compareTo(H2) > 0) return M30;
        if (remaining.compareTo(M30) > 0) return M15;
        return M5;
    }

    public static Instant deadline(Instant broadcastAt, Instant shiftStartsAt) {
        Duration remaining = Duration.between(broadcastAt, shiftStartsAt);
        Duration window = window(broadcastAt, shiftStartsAt);
        return remaining.compareTo(window) <= 0 ? shiftStartsAt : broadcastAt.plus(window);
    }
}
