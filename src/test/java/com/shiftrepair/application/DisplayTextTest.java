package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DisplayTextTest {
    @ParameterizedTest @CsvSource({
            "21581,5h 59m 41s remaining", "3909,1h 5m 9s remaining",
            "870,14m 30s remaining", "45,45s remaining",
            "3600,1h 0m 0s remaining", "60,1m 0s remaining", "1,1s remaining",
            "0,Expired", "-1,Expired"})
    void countdownUsesDeadlineAndClampsExpiredValues(long seconds, String expected) {
        var time = Instant.parse("2026-10-23T14:00:00Z");
        assertEquals(expected, DisplayText.countdown(time.plusSeconds(seconds), time));
    }
    @Test void countdownRoundsFractionalSecondsUpWhileDeadlineIsFuture() {
        var time = Instant.parse("2026-10-23T14:00:00Z");
        assertEquals("1s remaining", DisplayText.countdown(time.plusNanos(1), time));
    }
    @ParameterizedTest @EnumSource(RecoveryService.Code.class)
    void operationMessagesNeverExposeInternalBackendText(RecoveryService.Code code) {
        var result = new RecoveryService.Result(code, "Internal employee-id Optional[91.123456] SQL diagnostics", Optional.empty(), Optional.empty());
        String displayed = DisplayText.result(result);
        assertFalse(displayed.contains("employee-id"));
        assertFalse(displayed.contains("Optional"));
        assertFalse(displayed.contains("SQL"));
        assertFalse(displayed.isBlank());
    }
    private final Instant now = Instant.parse("2026-10-23T14:00:00Z");
    private final DemoScenario demo = DemoScenario.create(now);
    private ScoringResult eligible() {
        var p = demo.positions().getFirst();
        return new ScoringEngine().score(p.candidates().getFirst(), p.config().scoring());
    }
    private RecoveryView.Offer offer(ShiftOffer.Status status) {
        return new RecoveryView.Offer("internal-offer", "internal-recovery", "demo-jordan",
                demo.positions().getFirst().shift(), status, now, now.plusSeconds(900), eligible());
    }
    @ParameterizedTest @CsvSource({"0,0", "100,100", "91.234567,91.2", "91.25,91.3"})
    void scoreRoundsOnlyForDisplay(String exact, String displayed) {
        var base = eligible();
        var value = new BigDecimal(exact);
        var factors = base.factors().stream().map(f -> new ScoringResult.FactorScore(f.factor(), value, f.weight(),
                value.multiply(f.weight()).movePointLeft(2), f.dataStatus(), f.explanation())).toList();
        var result = new ScoringResult(base.employeeId(), base.eligibility(), Optional.of(value), factors);
        assertEquals(displayed, DisplayText.score(result));
        assertEquals(value, result.overallScore().orElseThrow(), "Exact persisted scoring must stay untouched");
    }
    @Test void employeeNamesResolveWithoutExposingIdsAsPrimaryText() {
        var names = DisplayText.names(Optional.of(demo));
        assertEquals("Jordan Lee", DisplayText.employee("demo-jordan", names));
        assertEquals("Employee", DisplayText.employee("unknown-internal-id", names));
    }
    @Test void dateAndTimesUseLocationZoneAndIncludeOvernightEndDate() {
        var shift = new Shift("internal", "Store", new TimeWindow(Instant.parse("2026-10-24T04:30:00Z"),
                Instant.parse("2026-10-24T07:00:00Z")), Set.of(), Optional.empty());
        assertEquals("Fri, Oct 23, 2026", DisplayText.date(shift));
        assertEquals("11:30 PM CDT – Oct 24, 2:00 AM CDT", DisplayText.times(shift));
        assertEquals("Oct 23, 11:30 PM CDT - Oct 24, 2:00 AM CDT", DisplayText.shift(shift));
    }
    @ParameterizedTest @EnumSource(ShiftOffer.Status.class)
    void onlyPendingOffersCanBeActionable(ShiftOffer.Status status) {
        assertEquals(status == ShiftOffer.Status.PENDING, DisplayText.actionable(offer(status), RecoveryRequest.Status.OPEN, now));
    }
    @Test void elapsedDeadlinesAndTerminalOrMissingRecoveryStatusesAreNotActionable() {
        var pending = offer(ShiftOffer.Status.PENDING);
        assertFalse(DisplayText.actionable(pending, RecoveryRequest.Status.OPEN, pending.expiresAt()));
        assertFalse(DisplayText.actionable(pending, RecoveryRequest.Status.CANCELLED, now));
        assertFalse(DisplayText.actionable(pending, RecoveryRequest.Status.COVERED, now));
        assertFalse(DisplayText.actionable(pending, null, now));
    }
    @Test void missingHoursMessageDistinguishesFutureAndCurrentWorkweeks() {
        var base = eligible();
        var missing = new ScoringResult(base.employeeId(),
                new EligibilityResult(EligibilityResult.Status.INELIGIBLE,
                        List.of(new EligibilityResult.Reason(EligibilityResult.Code.MISSING_DATA, "Missing target-week hours")),
                        Optional.empty()), Optional.empty(), List.of());
        var week = new TimeWindow(now.plusSeconds(86400), now.plusSeconds(8 * 86400));
        assertTrue(DisplayText.summary(missing, week, now).contains("has not begun"));
        assertTrue(DisplayText.summary(missing, week, now.plusSeconds(2 * 86400)).contains("current workweek"));
        assertFalse(DisplayText.summary(missing, week, now.plusSeconds(2 * 86400)).contains("has not begun"));
        assertTrue(DisplayText.summary(missing).contains("when that week is current"));
    }
    @Test void approvalAndExcludedCandidatesHaveHumanReadableReasons() {
        var p = demo.positions().getFirst();
        var approval = new ScoringEngine().score(p.candidates().get(2), p.config().scoring());
        var excluded = new ScoringEngine().score(p.candidates().get(3), p.config().scoring());
        assertEquals("Approval needed", DisplayText.eligibility(approval.eligibility().status()));
        assertTrue(DisplayText.summary(approval).contains("Overtime needs manager approval"));
        assertTrue(DisplayText.summary(excluded).contains("required role, skill or certification"));
        assertEquals("Not scored", DisplayText.score(excluded));
        assertFalse(DisplayText.summary(excluded).contains("MISSING_QUALIFICATION"));
        assertTrue(DisplayText.reasons(excluded).contains("MISSING_QUALIFICATION"));
    }
}
