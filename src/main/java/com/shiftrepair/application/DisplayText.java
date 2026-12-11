package com.shiftrepair.application;

import com.shiftrepair.model.Shift;
import com.shiftrepair.service.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.stream.Collectors;
import java.math.RoundingMode;
import java.util.*;
import com.shiftrepair.model.*;

/** Explicit classroom location zone, independent of the laptop's default zone. */
public final class DisplayText {
    public static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("MMM d, h:mm a z", Locale.US).withZone(ZONE);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US).withZone(ZONE);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a z", Locale.US).withZone(ZONE);
    private DisplayText() { }
    /** Cosmetic countdown from the authoritative deadline; never an acceptance authorization. */
    public static String countdown(Instant deadline, Instant now) {
        java.time.Duration remaining = java.time.Duration.between(now, deadline);
        if (remaining.isZero() || remaining.isNegative()) return "Expired";
        long seconds = remaining.getSeconds() + (remaining.getNano() > 0 ? 1 : 0);
        long hours = seconds / 3600;
        long minutes = seconds % 3600 / 60;
        long secondsPart = seconds % 60;
        if (hours > 0) return hours + "h " + minutes + "m " + secondsPart + "s remaining";
        if (minutes > 0) return minutes + "m " + secondsPart + "s remaining";
        return secondsPart + "s remaining";
    }
    /** The window actually granted to this saved offer, including any shift-start cap. */
    public static String responseWindow(com.shiftrepair.service.RecoveryView.Offer offer) {
        java.time.Duration duration = java.time.Duration.between(offer.createdAt(), offer.expiresAt());
        long seconds = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
        if (seconds % 3600 == 0) {
            long hours = seconds / 3600;
            return hours + "-hour response window";
        }
        if (seconds % 60 == 0) {
            long minutes = seconds / 60;
            return minutes + "-minute response window";
        }
        return seconds / 60 + " min " + seconds % 60 + " sec response window";
    }
    public static String shift(Shift shift) {
        return FORMAT.format(shift.window().start()) + " - " + FORMAT.format(shift.window().end());
    }
    public static String role(Shift shift) {
        return shift.requiredQualifications().stream()
                .filter(q -> q.type() == com.shiftrepair.model.Qualification.Type.ROLE)
                .map(com.shiftrepair.model.Qualification::code).sorted().collect(Collectors.joining(", "));
    }
    public static String score(ScoringResult result) {
        return result.overallScore().map(s -> s.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()).orElse("Not scored");
    }
    public static String date(Shift shift) { return DATE.format(shift.window().start()); }
    public static String times(Shift shift) {
        boolean sameDay = shift.window().start().atZone(ZONE).toLocalDate().equals(shift.window().end().atZone(ZONE).toLocalDate());
        return TIME.format(shift.window().start()) + " – " + (sameDay ? TIME.format(shift.window().end()) : FORMAT.format(shift.window().end()));
    }
    public static Map<String, String> names(Optional<DemoScenario> demo) {
        return demo.stream().flatMap(d -> d.employees().stream()).collect(Collectors.toUnmodifiableMap(Employee::id, Employee::name));
    }
    public static Map<String, String> names(ApplicationService.ManagerSnapshot snapshot) {
        return snapshot.employees().stream().collect(Collectors.toUnmodifiableMap(Employee::id, Employee::name));
    }
    public static String coverage(OperationsSnapshot.Coverage status) {
        return switch (status) {
            case SCHEDULED -> "Scheduled";
            case UNCOVERED -> "Uncovered";
            case RECOVERING -> "Recovery in progress";
            case COVERED -> "Covered by replacement";
        };
    }
    public static String hours(Optional<java.math.BigDecimal> hours) {
        return hours.map(h -> h.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " h").orElse("Unavailable");
    }
    public static String scenario(DemoScenario scenario) {
        return "Demo " + DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a z", Locale.US).withZone(ZONE).format(scenario.initializedAt());
    }
    public static String activity(RecoveryView.EventType type) {
        return switch (type) {
            case CREATED -> "Recovery created";
            case CANDIDATES_EVALUATED -> "Candidate eligibility reviewed";
            case OFFER_CREATED -> "Coverage offer sent";
            case OFFER_DECLINED -> "Offer declined";
            case OFFER_EXPIRED -> "Offer expired";
            case OFFER_CLOSED -> "Competing or withdrawn offer closed";
            case ACCEPTANCE_REJECTED -> "Acceptance did not pass current checks";
            case FILLED -> "Replacement assigned";
            case CANCELLED -> "Recovery cancelled";
            case ESCALATED -> "Manager review needed";
            case REOPENED -> "Recovery reopened for eligible offers";
            case MANUAL_COVERAGE -> "Manager recorded coverage";
            case CLOSED_UNFILLED -> "Recovery closed without coverage";
        };
    }
    public static String employee(String id, Map<String, String> names) { return names.getOrDefault(id, "Employee"); }
    public static String eligibility(EligibilityResult.Status status) {
        return switch (status) {
            case ELIGIBLE -> "Eligible";
            case REQUIRES_APPROVAL -> "Approval needed";
            case INELIGIBLE -> "Not eligible";
        };
    }
    public static String offerStatus(ShiftOffer.Status status) {
        return switch (status) {
            case PENDING -> "Awaiting response";
            case ACCEPTED -> "Accepted";
            case DECLINED -> "Declined";
            case EXPIRED -> "Expired";
            case CLOSED -> "Withdrawn";
        };
    }
    public static String recoveryStatus(RecoveryRequest.Status status) {
        return switch (status) {
            case OPEN -> "Seeking coverage";
            case COVERED -> "Covered";
            case CANCELLED -> "Cancelled";
            case ESCALATED -> "Needs manager review";
            case CLOSED_UNFILLED -> "Closed — unfilled";
        };
    }
    public static boolean needsHoursUpdate(ScoringResult result) {
        return result.eligibility().reasons().stream().anyMatch(r -> r.code() == EligibilityResult.Code.STALE_DATA);
    }
    public static boolean needsTargetWeekHours(ScoringResult result) {
        return result.eligibility().reasons().stream().anyMatch(r -> r.code() == EligibilityResult.Code.MISSING_DATA);
    }
    public static String eligibility(ScoringResult result) {
        return needsHoursUpdate(result) ? "Hours need updating" : eligibility(result.eligibility().status());
    }
    public static String summary(ScoringResult result) {
        if (result.eligibility().isEligible()) return "Qualified, available and free of scheduling conflicts.";
        if (result.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL)
            return "Overtime needs manager approval before an offer can be sent.";
        return result.eligibility().reasons().stream().map(r -> switch (r.code()) {
            case INACTIVE_EMPLOYEE -> "Employment is inactive.";
            case MISSING_QUALIFICATION, QUALIFICATION_EXPIRED -> "A required role, skill or certification is missing or expired.";
            case NOT_AVAILABLE -> "Availability does not cover the full shift.";
            case SHIFT_CONFLICT -> "Another scheduled shift overlaps.";
            case OVERTIME_PROHIBITED -> "Projected hours exceed the company's permitted limit.";
            case APPROVAL_DENIED -> "Manager approval was declined.";
            case TARGET_ALREADY_STARTED -> "This shift has already started.";
            case STALE_DATA -> "Employee work-hour records need updating before offers can be sent.";
            case MISSING_DATA -> "Checked work hours for this shift's workweek are unavailable. Record verified hours in Employees when that week is current, then review candidates.";
            case INVALID_SNAPSHOT_TIME -> "The dates of the actual-hour checks need review.";
            case CONTRADICTORY_HOURS, INVALID_SCHEDULE, PERIOD_MISMATCH -> "Schedule and hours records do not agree. Review the current workweek and assignments.";
            default -> "Scheduling records or company requirements need review.";
        }).distinct().limit(2).collect(Collectors.joining(" "));
    }
    public static String summary(ScoringResult result, TimeWindow targetWeek, Instant now) {
        if (!needsTargetWeekHours(result) || targetWeek == null || now == null) return summary(result);
        if (targetWeek.start().isAfter(now))
            return "This shift's workweek has not begun. When it begins, record genuinely verified hours in Employees, then review candidates.";
        if (!now.isBefore(targetWeek.start()) && now.isBefore(targetWeek.end()))
            return "Checked hours are missing for this shift's current workweek. Record genuinely verified hours in Employees, then review candidates.";
        return summary(result);
    }
    /** UI affordance only: the backend still rechecks all eligibility and acceptance rules. */
    public static boolean actionable(RecoveryView.Offer offer, RecoveryRequest.Status recovery, Instant now) {
        return offer.status() == ShiftOffer.Status.PENDING && recovery == RecoveryRequest.Status.OPEN
                && now.isBefore(offer.expiresAt()) && now.isBefore(offer.shift().window().start());
    }
    public static String result(RecoveryService.Result result) {
        DevelopmentDiagnostics.result(result);
        return switch (result.code()) {
            case ACCEPTED -> "You have successfully been assigned this shift.";
            case DECLINED -> "You declined this offer. Your schedule has not changed.";
            case ALREADY_FILLED -> "This shift is already covered. No additional assignment was made.";
            case RECOVERY_CANCELLED -> "The manager cancelled this recovery.";
            case RECOVERY_UNFILLED -> "The manager closed this recovery without coverage.";
            case OFFER_EXPIRED -> "The response deadline has passed. This offer has expired.";
            case ELIGIBILITY_CHANGED -> "Your eligibility changed. The shift was not assigned; contact your manager.";
            case CREATED -> "Coverage request created.";
            case REEVALUATED -> "Candidate eligibility updated.";
            case CANCELLED -> "Coverage request cancelled. Outstanding offers were withdrawn.";
            case MANUALLY_COVERED -> "Manual coverage saved. Outstanding offers were withdrawn.";
            case CLOSED_UNFILLED -> "Recovery closed without coverage. The shift remains uncovered.";
            case FOUND -> "Coverage request loaded.";
            case NOT_AUTHORIZED -> "You cannot respond to this offer. Return to your shifts and choose your own offer.";
            case NOT_FOUND -> "This request is no longer available. Refresh to see the current status.";
            case NOT_OFFERED -> "This shift is not currently offered to you.";
            case INVALID_REQUEST -> "This request could not be completed. Check your selection and refresh before trying again.";
            case DUPLICATE_RECOVERY -> "A coverage request already exists for this shift.";
            case OFFER_NOT_PENDING -> "This offer is no longer awaiting a response. Refresh to see the current status.";
        };
    }
    /** Presentation wording preserves data-quality warnings without exposing implementation details. */
    public static String sourceNotice(OperationsSnapshot snapshot) {
        if (snapshot.scenarios().isEmpty()) return snapshot.notice();
        if (!snapshot.completeSources()) return "Some scheduling information is missing or conflicting. Totals are unavailable; review the saved shifts.";
        if (snapshot.employees().stream().anyMatch(e -> e.sourceStatus() != OperationsSnapshot.SourceStatus.VERIFIED))
            return "Synthetic demo data. Some hours need review or updating; saved shifts may be out of date.";
        return "Synthetic demo data. Scheduled coverage does not confirm attendance or hours worked.";
    }
    public static String reasons(ScoringResult result) {
        return result.eligibility().reasons().stream().map(r -> r.code() + ": " + r.message()).collect(Collectors.joining("\n"));
    }
    public static String deadline(Instant deadline) { return FORMAT.format(deadline); }
    public static String failure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            if (cause instanceof UserInputException) return cause.getMessage();
        return "We couldn't complete that request. Refresh to check the current status before trying again. If the problem continues, contact your manager.";
    }
}
