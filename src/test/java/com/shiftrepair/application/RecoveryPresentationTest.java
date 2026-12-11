package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryPresentationTest {
    @TempDir Path directory;
    final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"), ZoneOffset.UTC);

    @Test void threeDeclinesHaveConciseOutcomeWithoutRepeatingCandidateReasons() {
        var local = DevelopmentWorkspace.open(directory, clock, false).service().local();
        var shift = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        local.reportCallout(shift, "Synthetic three-decline regression");
        var initial = local.create(shift.id()).recovery().orElseThrow();
        var approved = local.recordApproval(initial.recovery().id(), "r1-marcus", new java.math.BigDecimal("8"),
                OvertimeApproval.Decision.APPROVED, "Synthetic reviewed allowance").recovery().orElseThrow();
        assertEquals(2, approved.offers().size());
        approved = local.reevaluateRecovery(initial.recovery().id()).recovery().orElseThrow();
        assertEquals(3, approved.offers().size());
        for (var offer : approved.offers()) local.respond(offer.employeeId(), offer.id(), false);
        var view = local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(initial.recovery().id())).findFirst().orElseThrow();
        String expected = "0 pending offers · 3 declined · 0 expired\n"
                + "No replacement accepted this shift.\nManager action is required to arrange alternative coverage.";
        assertEquals("All offers declined", RecoveryPresentation.status(view));
        assertEquals(expected, RecoveryPresentation.summary(view, DisplayText.names(local.manager())));
        assertEquals(1, expected.split("No replacement accepted", -1).length - 1);
        assertFalse(RecoveryPresentation.summary(view, DisplayText.names(local.manager())).contains("qualification"));
        assertTrue(view.candidates().stream().anyMatch(c -> DisplayText.summary(c).contains("role, skill or certification")));
    }

    @Test void expiredApprovalDoesNotSuggestReofferingToAnEmployeeWhoAlreadyDeclined() {
        var opened = DevelopmentWorkspace.open(directory, clock, false);
        var local = opened.service().local();
        var shift = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        local.reportCallout(shift, "Synthetic no-repeat regression");
        var initial = local.create(shift.id()).recovery().orElseThrow();
        var approved = local.recordApproval(initial.recovery().id(), "r1-marcus", new java.math.BigDecimal("8"),
                OvertimeApproval.Decision.APPROVED, "Synthetic reviewed allowance").recovery().orElseThrow();
        approved = local.reevaluateRecovery(initial.recovery().id()).recovery().orElseThrow();
        assertEquals(3, approved.offers().size());
        for (var offer : approved.offers()) local.respond(offer.employeeId(), offer.id(), false);
        var later = ApplicationService.development(opened.database(), Clock.offset(clock, Duration.ofMinutes(61))).local();
        var refreshed = later.reevaluateRecovery(initial.recovery().id()).recovery().orElseThrow();
        assertEquals(0, RecoveryPresentation.count(refreshed, ShiftOffer.Status.PENDING));
        assertEquals(3, refreshed.offers().size());
        assertTrue(RecoveryPresentation.nextStep(refreshed, Map.of()).contains("Manager action is required to arrange alternative coverage"));
        assertFalse(RecoveryPresentation.nextStep(refreshed, Map.of()).contains("Review the approval requirements"));
    }

    @ParameterizedTest @ValueSource(strings={"pending", "declined", "expired", "mixed", "accepted", "stale", "noEligible"})
    void outcomesComeFromRealSavedRecordsAndSurviveRestart(String outcome) {
        var opened = DevelopmentWorkspace.open(directory, clock, false);
        var app = opened.service(); var local = app.local();
        String shiftId = outcome.equals("noEligible") ? "r1-shift-avery" : "r1-shift-sarah";
        var shift = local.shifts().stream().filter(s -> s.id().equals(shiftId)).findFirst().orElseThrow();
        var useClock = outcome.equals("stale") ? Clock.offset(clock, Duration.ofMinutes(121)) : clock;
        app = ApplicationService.development(opened.database(), useClock); local = app.local();
        local.reportCallout(shift, "Synthetic presentation regression");
        local.preview(shiftId);
        assertTrue(local.manager().recoveries().stream().noneMatch(v -> v.recovery().shift().id().equals(shiftId)));
        var view = local.create(shiftId).recovery().orElseThrow();
        if (outcome.equals("declined")) for (var o : view.offers()) assertEquals(RecoveryService.Code.DECLINED, local.respond(o.employeeId(), o.id(), false).code());
        if (outcome.equals("mixed")) { var o = view.offers().getFirst(); local.respond(o.employeeId(), o.id(), false); }
        if (outcome.equals("accepted")) { var o = view.offers().getFirst(); assertEquals(RecoveryService.Code.ACCEPTED, local.respond(o.employeeId(), o.id(), true).code()); }
        if (outcome.equals("expired") || outcome.equals("mixed"))
            useClock = Clock.fixed(view.offers().getFirst().expiresAt(), ZoneOffset.UTC);
        var reopened = ApplicationService.development(opened.database(), useClock);
        String id = view.recovery().id();
        var saved = reopened.manager().recoveries().stream().filter(v -> v.recovery().id().equals(id)).findFirst().orElseThrow();
        assertEquals(switch(outcome) {
            case "pending" -> "Awaiting responses";
            case "declined" -> "All offers declined";
            case "expired" -> "All offers expired";
            case "accepted" -> "Covered — employee accepted";
            case "stale" -> "Hours need updating";
            case "noEligible" -> "No eligible replacements";
            default -> "Overtime approval needed";
        }, RecoveryPresentation.status(saved));
        var summary = RecoveryPresentation.summary(saved, DisplayText.names(reopened.manager()));
        if (outcome.equals("declined")) {
            assertTrue(summary.contains("0 pending offers · 2 declined · 0 expired"), summary);
            assertTrue(summary.contains("Overtime approval needed: Marcus Johnson"), summary);
            assertFalse(summary.contains("required role, skill"), summary);
        }
        if (outcome.equals("expired")) {
            assertTrue(summary.contains("0 pending offers · 0 declined · 2 expired"), summary);
            assertTrue(summary.contains("Overtime approval needed: Marcus Johnson"), summary);
            assertFalse(summary.contains("No replacement accepted"), summary);
        }
        if (outcome.equals("mixed")) assertTrue(summary.contains("0 pending offers · 1 declined · 1 expired"), summary);
        if (outcome.equals("pending")) {
            assertTrue(summary.contains(DisplayText.responseWindow(saved.offers().getFirst())), summary);
            assertTrue(summary.contains(DisplayText.deadline(saved.offers().getFirst().expiresAt())), summary);
            assertFalse(summary.contains("Manager action is required"));
        }
        if (outcome.equals("noEligible")) {
            assertTrue(summary.contains("Availability does not cover the full shift"), summary);
            assertTrue(summary.contains("Manual coverage action"), summary);
            assertFalse(summary.contains("Review employee work hours"), summary);
            assertEquals(1, summary.split("Availability does not cover the full shift", -1).length - 1);
            assertTrue(saved.offers().isEmpty());
        }
        if (outcome.equals("stale")) { assertTrue(summary.contains("Review employee work hours")); assertFalse(summary.contains("qualification")); assertTrue(saved.offers().isEmpty()); }
        var snapshot = reopened.operations();
        var row = snapshot.shifts().stream().filter(s -> s.shift().id().equals(shiftId)).findFirst().orElseThrow();
        assertEquals(outcome.equals("pending") ? "Recovery in progress" : outcome.equals("accepted") ? "Covered — employee accepted" : "Uncovered",
                RecoveryPresentation.coverage(row, snapshot.recoveries()));
        if (!outcome.equals("accepted")) assertTrue(OperationsSnapshot.active(saved), "Presentation must not cancel or close requests");
        else assertEquals(1, RecoveryPresentation.count(saved, ShiftOffer.Status.CLOSED));
        var before = reopened.local().records();
        RecoveryPresentation.status(saved); RecoveryPresentation.summary(saved, Map.of());
        assertEquals(before, reopened.local().records());
    }
}
