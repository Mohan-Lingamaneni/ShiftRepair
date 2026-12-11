package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import java.util.*;
import java.util.stream.Collectors;

/** Manager wording derived from persisted evidence; never changes lifecycle or authorizes an offer. */
public final class RecoveryPresentation {
    private RecoveryPresentation() { }
    public static long count(RecoveryView view, ShiftOffer.Status status) {
        return view.offers().stream().filter(o -> o.status() == status).count();
    }
    public static String status(RecoveryView v) {
        if (v.recovery().status() == RecoveryRequest.Status.COVERED) return v.events().stream()
                .anyMatch(e -> e.type() == RecoveryView.EventType.MANUAL_COVERAGE)
                ? "Covered — manager assigned" : "Covered — employee accepted";
        if (!OperationsSnapshot.active(v)) return DisplayText.recoveryStatus(v.recovery().status());
        if (count(v, ShiftOffer.Status.PENDING) > 0) return "Awaiting responses";
        if (v.offers().isEmpty() && v.candidates().stream().anyMatch(DisplayText::needsTargetWeekHours)) return "Awaiting work-hour verification";
        if (!v.offers().isEmpty() && count(v, ShiftOffer.Status.DECLINED) == v.offers().size()) return "All offers declined";
        if (!v.offers().isEmpty() && count(v, ShiftOffer.Status.EXPIRED) == v.offers().size()) return "All offers expired";
        if (v.candidates().stream().anyMatch(DisplayText::needsHoursUpdate)) return "Hours need updating";
        if (v.candidates().stream().anyMatch(c -> c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL && notPreviouslyOffered(v, c))) return "Overtime approval needed";
        if (v.candidates().stream().noneMatch(c -> c.eligibility().isEligible())) return "No eligible replacements";
        return "Coverage needed";
    }
    public static String nextStep(RecoveryView v, Map<String,String> names) {
        if (!OperationsSnapshot.active(v)) return "";
        if (count(v, ShiftOffer.Status.PENDING) > 0) return newOfferCandidatesAvailable(v)
                ? "Awaiting employee responses. More eligible employees are available; review candidates before sending additional offers."
                : "Awaiting employee responses.";
        if (v.candidates().stream().anyMatch(DisplayText::needsTargetWeekHours))
            return "Checked work hours for this shift's workweek are needed. When that week is current, record verified hours in Employees, then review candidates and confirm offers here.";
        if (v.candidates().stream().anyMatch(DisplayText::needsHoursUpdate))
            return "Employee work-hour records need updating. Review employee work hours in Employees, then review candidates for this recovery.";
        String approvals = v.candidates().stream().filter(c -> c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL && notPreviouslyOffered(v, c))
                .map(c -> DisplayText.employee(c.employeeId(), names)).distinct().sorted().collect(Collectors.joining(", "));
        if (!approvals.isEmpty()) return "Overtime approval needed: " + approvals + ". Review the approval requirements.";
        if (newOfferCandidatesAvailable(v))
            return "Review candidates and confirm before sending new offers.";
        if (!v.offers().isEmpty()) {
            String outcome = count(v, ShiftOffer.Status.DECLINED) == v.offers().size()
                    ? "No replacement accepted this shift."
                    : count(v, ShiftOffer.Status.EXPIRED) == v.offers().size()
                    ? "No responses were received before the deadline."
                    : "No replacement accepted this shift.";
            return outcome + "\nManager action is required to arrange alternative coverage.";
        }
        String blocker = v.candidates().stream().filter(c -> !c.eligibility().isEligible())
                .map(DisplayText::summary).filter(s -> !s.isBlank()).findFirst().orElse("No employee can cover this shift.");
        return blocker + "\nManual coverage action is required.";
    }
    public static String summary(RecoveryView v, Map<String,String> names) {
        if (v.recovery().replacementEmployeeId().isPresent())
            return "Assigned: " + DisplayText.employee(v.recovery().replacementEmployeeId().orElseThrow(), names);
        String counts = count(v, ShiftOffer.Status.PENDING) + " pending offers · "
                + count(v, ShiftOffer.Status.DECLINED) + " declined · " + count(v, ShiftOffer.Status.EXPIRED) + " expired";
        var pending = v.offers().stream().filter(o -> o.status() == ShiftOffer.Status.PENDING).toList();
        if (!pending.isEmpty()) {
            var earliest = pending.stream().min(Comparator.comparing(RecoveryView.Offer::expiresAt)).orElseThrow();
            return counts + "\nOffered to: " + pending.stream().map(o -> DisplayText.employee(o.employeeId(), names))
                    .distinct().sorted().collect(Collectors.joining(", ")) + "\n"
                    + DisplayText.responseWindow(earliest) + " · Respond by " + DisplayText.deadline(earliest.expiresAt())
                    + (newOfferCandidatesAvailable(v) ? "\nReview candidates before sending additional offers." : "");
        }
        return counts + (OperationsSnapshot.active(v) ? "\n" + nextStep(v, names) : "");
    }
    public static String coverage(OperationsSnapshot.ScheduleItem item, List<RecoveryView> recoveries) {
        if (item.coverage() == OperationsSnapshot.Coverage.COVERED) return recoveries.stream()
                .filter(v -> item.recoveryId().equals(Optional.of(v.recovery().id()))).findFirst()
                .map(RecoveryPresentation::status).orElse(DisplayText.coverage(item.coverage()));
        if (item.coverage() == OperationsSnapshot.Coverage.UNCOVERED && item.recoveryId().isPresent()) return recoveries.stream()
                .filter(v -> item.recoveryId().equals(Optional.of(v.recovery().id()))).findFirst()
                .filter(v -> v.recovery().status() == RecoveryRequest.Status.CLOSED_UNFILLED)
                .map(RecoveryPresentation::status).orElse(DisplayText.coverage(item.coverage()));
        if (item.coverage() != OperationsSnapshot.Coverage.RECOVERING) return DisplayText.coverage(item.coverage());
        boolean pending = recoveries.stream().filter(v -> item.recoveryId().equals(Optional.of(v.recovery().id())))
                .anyMatch(v -> count(v, ShiftOffer.Status.PENDING) > 0);
        return pending ? "Recovery in progress" : "Uncovered";
    }
    private static boolean notPreviouslyOffered(RecoveryView v, ScoringResult candidate) {
        return v.offers().stream().noneMatch(o -> o.employeeId().equals(candidate.employeeId()));
    }
    public static boolean newOfferCandidatesAvailable(RecoveryView v) {
        return OperationsSnapshot.active(v) && v.candidates().stream()
                .anyMatch(c -> c.eligibility().isEligible() && notPreviouslyOffered(v, c));
    }
}
