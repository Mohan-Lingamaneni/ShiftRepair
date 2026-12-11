package com.shiftrepair.application;

import com.shiftrepair.model.RecoveryRequest;
import com.shiftrepair.model.Shift;
import com.shiftrepair.model.ShiftOffer;
import com.shiftrepair.model.TimeWindow;
import com.shiftrepair.service.RecoveryView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Read-only, store-local formatting decisions for the authenticated employee UI. */
public final class EmployeePresentation {
    private EmployeePresentation() { }

    public static List<Shift> assignedOn(List<Shift> assignments, LocalDate day) {
        Instant start = day.atStartOfDay(DisplayText.ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(DisplayText.ZONE).toInstant();
        return assignments.stream().filter(s -> s.window().start().isBefore(end) && s.window().end().isAfter(start))
                .sorted(Comparator.comparing(s -> s.window().start())).toList();
    }

    public static Optional<Shift> nextAssigned(List<Shift> assignments, Instant now) {
        return assignments.stream().filter(s -> s.window().end().isAfter(now))
                .min(Comparator.comparing(s -> s.window().start()));
    }

    public static long upcomingCount(List<Shift> assignments, Instant now) {
        return assignments.stream().filter(s -> !s.window().start().isBefore(now)).count();
    }

    public static BigDecimal scheduledHours(List<Shift> assignments, TimeWindow period) {
        BigDecimal seconds = assignments.stream().map(s -> {
            Instant start = s.window().start().isAfter(period.start()) ? s.window().start() : period.start();
            Instant end = s.window().end().isBefore(period.end()) ? s.window().end() : period.end();
            return end.isAfter(start) ? OperationalService.seconds(start, end) : BigDecimal.ZERO;
        }).reduce(BigDecimal.ZERO, BigDecimal::add);
        return seconds.divide(BigDecimal.valueOf(3600), 12, RoundingMode.CEILING);
    }

    /** Cosmetic state only. RecoveryService still decides whether a response is accepted. */
    public static String offerStatus(RecoveryView.Offer offer, Map<String, RecoveryRequest.Status> recoveries, Instant now) {
        if (offer.status() == ShiftOffer.Status.PENDING) {
            if (!now.isBefore(offer.expiresAt()) || !now.isBefore(offer.shift().window().start())) return "Expired";
            var recovery = recoveries.get(offer.recoveryId());
            if (recovery == RecoveryRequest.Status.COVERED) return "Shift covered";
            if (recovery == RecoveryRequest.Status.CANCELLED) return "Cancelled";
            if (recovery == RecoveryRequest.Status.CLOSED_UNFILLED) return "Closed";
            if (recovery != RecoveryRequest.Status.OPEN) return "Unavailable";
        }
        return DisplayText.offerStatus(offer.status());
    }
}
