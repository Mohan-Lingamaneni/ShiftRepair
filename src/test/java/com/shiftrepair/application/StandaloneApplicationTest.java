package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.*;
import com.shiftrepair.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneApplicationTest {
    @TempDir Path directory;
    final ApplicationServiceTest.MutableClock clock = new ApplicationServiceTest.MutableClock();
    final Qualification role = new Qualification(Qualification.Type.ROLE, "Cashier");
    final Qualification skill = new Qualification(Qualification.Type.SKILL, "Register");
    ApplicationService app;
    OperationalService local;
    OperationalData.Settings policy;
    Employee owner, first, second;
    Shift shift;
    Path database() { return directory.resolve("local.db"); }
    @BeforeEach void setup() {
        app = new ApplicationService(database(), clock); local = app.local();
        policy = new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("40"), OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED);
        local.settings(policy);
        owner = employee("Sam Carter"); first = employee("Taylor Brooks"); second = employee("Morgan Chen");
        hours(owner, "0");
        shift = scheduled(owner, clock.instant().plusSeconds(7200), clock.instant().plusSeconds(14400));
    }
    Employee employee(String name) {
        var employee = new Employee(UUID.randomUUID().toString(), name, Employee.EmploymentStatus.ACTIVE,
                Set.of(new EmployeeQualification(role, Optional.empty()), new EmployeeQualification(skill, Optional.empty())),
                new Availability(List.of(policy.period(clock.instant()))));
        return local.saveEmployee(employee, null);
    }
    void hours(Employee employee, String value) { local.recordHours(employee.id(), policy.period(clock.instant()), new BigDecimal(value), clock.instant()); }
    Shift scheduled(Employee employee, Instant start, Instant end) {
        return local.saveShift(new Shift(UUID.randomUUID().toString(), "North Shop", new TimeWindow(start, end), Set.of(role, skill), Optional.of(employee.id())), null);
    }
    Employee availableIn(Employee employee, TimeWindow window) {
        var updated = new Employee(employee.id(), employee.name(), employee.status(), employee.qualifications(),
                new Availability(List.of(policy.period(clock.instant()), window)));
        return local.saveEmployee(updated, employee);
    }
    void callout() { local.reportCallout(shift, "Unavailable for scheduled coverage"); }
    RecoveryView broadcast() { callout(); return app.create(shift.id()).recovery().orElseThrow(); }
    RecoveryView.Offer offer(RecoveryView view, Employee employee) { return view.offers().stream().filter(o -> o.employeeId().equals(employee.id())).findFirst().orElseThrow(); }
    void rejected(Runnable action, String text) {
        var error = assertThrows(RuntimeException.class, action::run);
        assertTrue(DisplayText.failure(error).toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)), DisplayText.failure(error));
    }
    @Test void allDeclinedOffersCanEndInTruthfulManualCoverage() {
        hours(first, "0"); hours(second, "0");
        var view = broadcast();
        assertEquals(RecoveryService.Code.DECLINED, local.respond(first.id(), offer(view, first).id(), false).code());
        assertEquals(RecoveryService.Code.DECLINED, local.respond(second.id(), offer(view, second).id(), false).code());
        var result = local.manualCover(view.recovery().id(), first.id(), "Employee agreed by phone");
        assertEquals(RecoveryService.Code.MANUALLY_COVERED, result.code());
        var covered = result.recovery().orElseThrow();
        assertEquals("Covered — manager assigned", RecoveryPresentation.status(covered));
        assertEquals(2, covered.offers().stream().filter(o -> o.status() == ShiftOffer.Status.DECLINED).count());
        assertTrue(covered.offers().stream().noneMatch(o -> o.status() == ShiftOffer.Status.ACCEPTED));
        assertEquals(first.id(), covered.assignment().orElseThrow().assignedEmployeeId().orElseThrow());
        assertTrue(covered.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.MANUAL_COVERAGE
                && e.message().contains("Employee agreed by phone")));
        var reopened = new ApplicationService(database(), clock);
        assertEquals(covered, reopened.manager().recoveries().getFirst());
        assertEquals(OperationsSnapshot.Coverage.COVERED, reopened.operations().shifts().getFirst().coverage());
    }
    @Test void manualCoverageWithdrawsPendingOffersAndBlocksCompetingAcceptance() {
        hours(first, "0"); hours(second, "0");
        var view = broadcast();
        var result = local.manualCover(view.recovery().id(), first.id(), "Confirmed outside the app");
        assertEquals(RecoveryService.Code.MANUALLY_COVERED, result.code());
        assertEquals(2, result.recovery().orElseThrow().offers().stream().filter(o -> o.status() == ShiftOffer.Status.CLOSED).count());
        assertEquals(RecoveryService.Code.ALREADY_FILLED, local.respond(second.id(), offer(view, second).id(), true).code());
        assertEquals(1, new ApplicationService(database(), clock).local().recoveryData().assignments().size());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            try (var row = s.executeQuery("SELECT source,winning_offer_id,manager_id,reason FROM assigned_shifts")) {
                assertTrue(row.next()); assertEquals("MANAGER_RECORDED", row.getString(1)); assertNull(row.getString(2));
                assertEquals(ApplicationService.MANAGER, row.getString(3)); assertEquals("Confirmed outside the app", row.getString(4));
            }
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE assigned_shifts SET source='ACCEPTED_OFFER'"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE offers SET status='ACCEPTED',claim_recovery_id=recovery_id"));
        } catch (java.sql.SQLException error) { throw new AssertionError(error); }
    }
    @Test void noEligibleCandidatesCanBeClosedUnfilledWithoutClaimingCoverage() {
        callout(); var view = app.create(shift.id()).recovery().orElseThrow();
        assertTrue(view.offers().isEmpty());
        var result = local.closeUnfilled(view.recovery().id(), "No replacement agreed to cover");
        assertEquals(RecoveryService.Code.CLOSED_UNFILLED, result.code());
        var closed = result.recovery().orElseThrow();
        assertEquals(RecoveryRequest.Status.CLOSED_UNFILLED, closed.recovery().status());
        assertTrue(closed.assignment().isEmpty());
        assertEquals("Closed — unfilled", RecoveryPresentation.status(closed));
        assertTrue(closed.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.CLOSED_UNFILLED
                && e.message().contains("No replacement agreed")));
        assertEquals(OperationsSnapshot.Coverage.UNCOVERED, app.operations().shifts().getFirst().coverage());
        assertEquals(closed, new ApplicationService(database(), clock).manager().recoveries().getFirst());
        rejected(() -> local.manualCover(view.recovery().id(), first.id(), "Late agreement"), "already finished");
    }
    @Test void unfilledClosureWithdrawsPendingOffersAndCannotBeReopened() {
        hours(first, "0");
        var view = broadcast();
        var closed = local.closeUnfilled(view.recovery().id(), "No employee ultimately agreed").recovery().orElseThrow();
        assertEquals(RecoveryRequest.Status.CLOSED_UNFILLED, closed.recovery().status());
        assertEquals(ShiftOffer.Status.CLOSED, offer(closed, first).status());
        assertEquals(RecoveryService.Code.RECOVERY_UNFILLED, local.respond(first.id(), offer(view, first).id(), true).code());
        assertEquals(OperationsSnapshot.Coverage.UNCOVERED, app.operations().shifts().getFirst().coverage());
        rejected(() -> local.previewRecovery(view.recovery().id()), "already finished");
        assertEquals(closed, new ApplicationService(database(), clock).manager().recoveries().getFirst());
    }
    @Test void manualCoverageRejectsMissingHoursAndUnavailableEmployee() {
        var view = broadcast();
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(view.recovery().id(), first.id(), "Not actually valid").code());
        hours(first, "0");
        var unavailable = new Employee(first.id(), first.name(), first.status(), first.qualifications(), new Availability(List.of()));
        local.saveEmployee(unavailable, first);
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(view.recovery().id(), first.id(), "Still unavailable").code());
        assertTrue(app.manager().recoveries().getFirst().assignment().isEmpty());
    }
    @Test void expiredOffersCanStillEndInVerifiedManualCoverage() {
        hours(first, "0");
        var view = broadcast();
        clock.advance(Duration.ofMinutes(16));
        assertEquals(ShiftOffer.Status.EXPIRED, app.manager().recoveries().getFirst().offers().getFirst().status());
        var result = local.manualCover(view.recovery().id(), first.id(), "Employee later confirmed directly");
        assertEquals(RecoveryService.Code.MANUALLY_COVERED, result.code());
        assertEquals(ShiftOffer.Status.EXPIRED, result.recovery().orElseThrow().offers().getFirst().status());
    }
    @Test void manualCoverageRechecksQualificationsConflictsAndStaleHours() {
        hours(first, "0");
        var view = broadcast();
        var unqualified = new Employee(first.id(), first.name(), first.status(),
                Set.of(new EmployeeQualification(role, Optional.empty())), first.availability());
        local.saveEmployee(unqualified, first);
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(view.recovery().id(), first.id(), "No skill").code());
        local.saveEmployee(first, unqualified);
        scheduled(first, shift.window().start(), shift.window().end());
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(view.recovery().id(), first.id(), "Conflicting assignment").code());
        var later = scheduled(owner, clock.instant().plus(Duration.ofHours(5)), clock.instant().plus(Duration.ofHours(7)));
        local.reportCallout(later, "Later callout");
        var stale = app.create(later.id()).recovery().orElseThrow();
        clock.advance(Duration.ofHours(3));
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(stale.recovery().id(), first.id(), "Old hours").code());
    }
    @Test void manualCoverageRequiresCurrentScopedOvertimeApproval() {
        hours(first, "39");
        var view = broadcast();
        assertEquals(RecoveryService.Code.ELIGIBILITY_CHANGED,
                local.manualCover(view.recovery().id(), first.id(), "Needs overtime").code());
        local.recordApproval(view.recovery().id(), first.id(), new BigDecimal("2"),
                OvertimeApproval.Decision.APPROVED, "Manager authorized checked overtime");
        assertTrue(app.manager().recoveries().getFirst().offers().isEmpty());
        assertEquals(RecoveryService.Code.MANUALLY_COVERED,
                local.manualCover(view.recovery().id(), first.id(), "Employee agreed separately").code());
    }
    @Test void manualCoverageAndOfferAcceptanceCannotBothAssignTheShift() throws Exception {
        hours(first, "0"); hours(second, "0");
        var view = broadcast();
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var manual = workers.submit(() -> { gate.await(); return local.manualCover(view.recovery().id(), first.id(), "Agreed directly"); });
            var accepted = workers.submit(() -> { gate.await(); return local.respond(second.id(), offer(view, second).id(), true); });
            gate.countDown();
            try { manual.get(20, TimeUnit.SECONDS); } catch (ExecutionException expected) { assertTrue(DisplayText.failure(expected).contains("finished")); }
            accepted.get(20, TimeUnit.SECONDS);
        }
        var saved = new ApplicationService(database(), clock).local().recoveryData();
        assertEquals(1, saved.assignments().size());
        assertEquals(RecoveryRequest.Status.COVERED, saved.recoveries().getFirst().recovery().status());
    }
    /** Simulates an already imported future assignment; ordinary future-week shift entry is separate work. */
    Shift existingFutureShift(Instant start, Instant end) {
        var future = policy.period(start);
        var availability = new Availability(List.of(policy.period(clock.instant()), future));
        for (var employee : List.of(owner, first, second)) {
            var updated = new Employee(employee.id(), employee.name(), employee.status(), employee.qualifications(), availability);
            local.saveEmployee(updated, employee);
            if (employee.id().equals(owner.id())) owner = updated;
            if (employee.id().equals(first.id())) first = updated;
            if (employee.id().equals(second.id())) second = updated;
        }
        var imported = new Shift(UUID.randomUUID().toString(), "North Shop", new TimeWindow(start, end), Set.of(role, skill), Optional.of(owner.id()));
        new OperationalStore(database()).transact(tx -> {
            var data = tx.data;
            var shifts = new ArrayList<>(data.shifts()); shifts.add(imported);
            tx.data = new OperationalData(data.version(), data.settings(), data.employees(), shifts, data.hours(), data.callouts(), data.history());
            return null;
        });
        return imported;
    }
    @ParameterizedTest @ValueSource(ints = {0, 1, 4})
    void advanceCalloutWaitsForTargetWeekEvidenceAndManagerConfirmation(int weeksAhead) {
        Instant start = policy.period(clock.instant()).end().plus(Duration.ofDays(1 + 7L * weeksAhead));
        var future = existingFutureShift(start, start.plus(Duration.ofHours(3)));
        var callout = local.reportCallout(future, "Advance absence notice");
        assertEquals(policy.period(start), callout.policy().accountingPeriod());
        assertEquals(OperationsSnapshot.Coverage.UNCOVERED, app.operations().shifts().stream()
                .filter(s -> s.shift().id().equals(future.id())).findFirst().orElseThrow().coverage());
        assertTrue(app.preview(future.id()).stream().allMatch(DisplayText::needsTargetWeekHours));
        var created = app.create(future.id());
        assertEquals(RecoveryService.Code.CREATED, created.code());
        var view = created.recovery().orElseThrow();
        assertTrue(view.offers().isEmpty());
        assertEquals("Awaiting work-hour verification", RecoveryPresentation.status(view));
        assertTrue(RecoveryPresentation.nextStep(view, app.operations().names()).contains("record verified hours"));
        assertEquals(view.recovery().id(), new ApplicationService(database(), clock).manager().recoveries().getFirst().recovery().id());
        assertTrue(new ApplicationService(database(), clock).manager().recoveries().getFirst().offers().isEmpty());
        rejected(() -> local.recordHours(first.id(), policy.period(start), BigDecimal.ZERO, clock.instant()), "current");
        clock.advance(Duration.between(clock.instant(), policy.period(start).start().plus(Duration.ofHours(1))));
        hours(first, "0"); hours(second, "0");
        var refreshed = app.manager().recoveries().getFirst();
        assertTrue(refreshed.offers().isEmpty(), "Hours maintenance must not send offers");
        assertEquals(2, local.previewRecovery(view.recovery().id()).stream().filter(c -> c.eligibility().isEligible()).count());
        assertTrue(app.manager().recoveries().getFirst().offers().isEmpty(), "Preview must not send offers");
        var confirmed = local.reevaluateRecovery(view.recovery().id()).recovery().orElseThrow();
        assertEquals(2, confirmed.offers().size());
        assertEquals(1, app.manager().recoveries().size(), "Recovery must be reused");
        assertEquals(2, new ApplicationService(database(), clock).manager().recoveries().getFirst().offers().size());
        assertEquals(RecoveryService.Code.DUPLICATE_RECOVERY, app.create(future.id()).code());
        var accepted = local.respond(first.id(), offer(confirmed, first).id(), true);
        assertEquals(RecoveryService.Code.ACCEPTED, accepted.code());
        assertEquals(RecoveryService.Code.ALREADY_FILLED, local.respond(second.id(), offer(confirmed, second).id(), true).code());
        assertEquals(1, new ApplicationService(database(), clock).local().recoveryData().assignments().stream()
                .filter(s -> s.id().equals(future.id())).count());
    }
    @Test void targetWeekOvertimeStillRequiresApprovalAndExplicitOfferConfirmation() {
        Instant start = policy.period(clock.instant()).end().plus(Duration.ofDays(3));
        var future = existingFutureShift(start, start.plus(Duration.ofHours(3)));
        local.reportCallout(future, "Advance overtime coverage");
        var recovery = app.create(future.id()).recovery().orElseThrow();
        clock.advance(Duration.between(clock.instant(), policy.period(start).start().plus(Duration.ofHours(40))));
        hours(first, "39");
        assertEquals(EligibilityResult.Status.REQUIRES_APPROVAL, local.previewRecovery(recovery.recovery().id()).stream()
                .filter(c -> c.employeeId().equals(first.id())).findFirst().orElseThrow().eligibility().status());
        assertTrue(app.manager().recoveries().getFirst().offers().isEmpty());
        local.recordApproval(recovery.recovery().id(), first.id(), new BigDecimal("3"),
                OvertimeApproval.Decision.APPROVED, "Verified target-week overtime");
        assertTrue(app.manager().recoveries().getFirst().offers().isEmpty(), "Approval is not broadcast confirmation");
        assertEquals(1, local.reevaluateRecovery(recovery.recovery().id()).recovery().orElseThrow().offers().size());
    }
    @Test void advanceCalloutUsesStoreLocalWeekAtExactBoundaryAndAcrossDaylightSaving() {
        var boundary = policy.period(clock.instant()).end();
        var future = existingFutureShift(boundary, boundary.plus(Duration.ofHours(2)));
        assertEquals(boundary, local.reportCallout(future, "Boundary notice").policy().accountingPeriod().start());
        var dstStart = LocalDate.of(2027, 3, 14).atTime(1, 30).atZone(DisplayText.ZONE).toInstant();
        var dst = existingFutureShift(dstStart, dstStart.plus(Duration.ofHours(2)));
        assertEquals(policy.period(dstStart), local.reportCallout(dst, "Daylight saving notice").policy().accountingPeriod());
        assertTrue(app.create(dst.id()).recovery().orElseThrow().offers().isEmpty());
    }
    @Test void advanceOvernightShiftWithinWorkweekCanBeRecordedButCrossWeekShiftIsRejected() {
        var nextWeek = policy.period(clock.instant()).end();
        var overnight = existingFutureShift(nextWeek.plus(Duration.ofDays(2)).minus(Duration.ofHours(1)),
                nextWeek.plus(Duration.ofDays(2)).plus(Duration.ofHours(2)));
        assertEquals(overnight.id(), local.reportCallout(overnight, "Overnight notice").originalShift().id());
        var crossWeek = existingFutureShift(nextWeek.minus(Duration.ofHours(1)), nextWeek.plus(Duration.ofHours(1)));
        rejected(() -> local.reportCallout(crossWeek, "Cross-week notice"), "split shifts");
    }
    @Test void normalUseRequiresNoSyntheticCatalogOrSeed() throws Exception {
        assertFalse(app.demoMode()); assertTrue(app.manager().demo().isEmpty()); assertEquals(3, app.manager().employees().size());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement();
             var row = s.executeQuery("SELECT count(*) FROM sqlite_master WHERE name='application_demo_catalog'")) {
            assertTrue(row.next()); assertEquals(0, row.getInt(1));
        }
        rejected(() -> app.initializeDemo(), "disabled");
    }
    @Test void nameActiveRoleQualificationsAndAvailabilitySurviveRestart() {
        var reopened = new ApplicationService(database(), clock);
        assertEquals(local.records(), reopened.local().records());
        assertEquals(3, reopened.operations().employees().size());
        assertEquals(owner, reopened.manager().employees().stream().filter(e -> e.id().equals(owner.id())).findFirst().orElseThrow());
    }
    @Test void missingRoleRejectedWithoutLosingRecords() {
        var invalid = new Employee("new", "Casey Ross", Employee.EmploymentStatus.ACTIVE, Set.of(), new Availability(List.of()));
        var before = local.records(); rejected(() -> local.saveEmployee(invalid, null), "role"); assertEquals(before, local.records());
    }
    @Test void conflictingQualificationExpiryRecordsRejected() {
        var invalid = new Employee("new", "Casey Ross", Employee.EmploymentStatus.ACTIVE,
                Set.of(new EmployeeQualification(role, Optional.empty()), new EmployeeQualification(role, Optional.of(clock.instant().plusSeconds(20000)))), new Availability(List.of()));
        rejected(() -> local.saveEmployee(invalid, null), "once");
    }
    @Test void staleEmployeeEditRejectedAndCorrectionHistoryPreserved() {
        var edited = new Employee(first.id(), "Taylor Brooks-Smith", first.status(), first.qualifications(), first.availability());
        local.saveEmployee(edited, first);
        rejected(() -> local.saveEmployee(first, first), "changed");
        assertTrue(local.records().history().stream().anyMatch(h -> h.action().equals("EMPLOYEE_UPDATED") && h.before().contains("Taylor Brooks")));
    }
    @Test void assignedEmployeeCannotBeMadeInactiveOrUnavailableSilently() {
        rejected(() -> local.saveEmployee(new Employee(owner.id(), owner.name(), Employee.EmploymentStatus.INACTIVE, owner.qualifications(), owner.availability()), owner), "active");
        rejected(() -> local.saveEmployee(new Employee(owner.id(), owner.name(), owner.status(), owner.qualifications(), new Availability(List.of())), owner), "available");
    }
    @Test void scheduledShiftConflictsAreRejectedAndAdjacentShiftsAllowed() {
        rejected(() -> scheduled(owner, shift.window().start().plusSeconds(600), shift.window().end().plusSeconds(600)), "overlapping");
        scheduled(owner, shift.window().end(), shift.window().end().plusSeconds(3600));
        assertEquals(2, local.shifts().size());
    }
    @Test void unavailableAndUnqualifiedAssignmentsRejected() {
        var none = new Employee(first.id(), first.name(), first.status(), Set.of(new EmployeeQualification(role, Optional.empty())), new Availability(List.of()));
        local.saveEmployee(none, first); hours(none, "0");
        rejected(() -> scheduled(none, shift.window().start(), shift.window().end()), "available");
        var unqualified = new Employee(first.id(), first.name(), first.status(), none.qualifications(), first.availability()); local.saveEmployee(unqualified, none);
        rejected(() -> scheduled(unqualified, shift.window().start(), shift.window().end()), "required role");
    }
    @Test void unknownEmployeeReferenceRejected() {
        rejected(() -> local.saveShift(new Shift("unknown", "North Shop", shift.window(), Set.of(role), Optional.of("missing")), null), "existing employee");
    }
    @Test void ordinaryScheduleEntryCannotBypassMissingHoursOrOvertime() {
        rejected(() -> scheduled(first, shift.window().start(), shift.window().end()), "actual hours");
        hours(first, "39"); rejected(() -> scheduled(first, shift.window().start(), shift.window().end()), "approval");
    }
    @ParameterizedTest @ValueSource(ints = {1, 4})
    void laterWorkweekShiftsCanBePlannedWithoutInventingActualHours(int weeksAhead) {
        var targetWeek = policy.period(clock.instant()).end().atZone(DisplayText.ZONE)
                .plusWeeks(weeksAhead - 1).toInstant();
        var period = policy.period(targetWeek);
        var employee = availableIn(first, period);
        var start = targetWeek.plus(Duration.ofHours(10));
        var saved = scheduled(employee, start, start.plus(Duration.ofHours(3)));
        assertTrue(local.records().hours().stream().noneMatch(h -> h.employeeId().equals(employee.id()) && h.period().equals(period)));
        assertEquals(saved, new ApplicationService(database(), clock).local().records().shifts().stream()
                .filter(s -> s.id().equals(saved.id())).findFirst().orElseThrow());
        var snapshot = app.operations();
        assertTrue(snapshot.day(start.atZone(DisplayText.ZONE).toLocalDate(), "North Shop").shifts().stream()
                .anyMatch(s -> s.shift().id().equals(saved.id())));
        assertTrue(app.employee(employee.id()).assignments().stream().anyMatch(s -> s.id().equals(saved.id())));
    }
    @Test void futurePlanningStillRequiresActiveQualifiedAvailableConflictFreeAssignee() {
        var period = policy.period(policy.period(clock.instant()).end());
        var start = period.start().plus(Duration.ofHours(10));
        var employee = availableIn(first, period);
        var saved = scheduled(employee, start, start.plus(Duration.ofHours(2)));
        rejected(() -> scheduled(employee, start.plus(Duration.ofHours(1)), start.plus(Duration.ofHours(3))), "overlapping");
        assertEquals(saved.id(), local.records().shifts().getLast().id());
        var unavailable = new Employee(second.id(), second.name(), second.status(), second.qualifications(), new Availability(List.of()));
        local.saveEmployee(unavailable, second);
        rejected(() -> scheduled(unavailable, start, start.plus(Duration.ofHours(2))), "available");
        var unqualified = new Employee(second.id(), second.name(), second.status(), Set.of(new EmployeeQualification(role, Optional.empty())),
                new Availability(List.of(period)));
        local.saveEmployee(unqualified, unavailable);
        rejected(() -> scheduled(unqualified, start, start.plus(Duration.ofHours(2))), "required role");
        var inactive = new Employee(second.id(), second.name(), Employee.EmploymentStatus.INACTIVE, second.qualifications(),
                new Availability(List.of(period)));
        local.saveEmployee(inactive, unqualified);
        rejected(() -> scheduled(inactive, start, start.plus(Duration.ofHours(2))), "active");
    }
    @ParameterizedTest @ValueSource(strings = {"PROHIBITED", "MANAGER_APPROVAL_REQUIRED", "PERMITTED"})
    void futurePlanningAppliesConfiguredScheduledHoursLimit(String mode) {
        policy = new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("40"), OvertimePolicy.Mode.valueOf(mode));
        local.settings(policy);
        var period = policy.period(policy.period(clock.instant()).end());
        var employee = availableIn(first, period);
        var firstStart = period.start().plus(Duration.ofHours(1));
        scheduled(employee, firstStart, firstStart.plus(Duration.ofHours(39)));
        var nextStart = firstStart.plus(Duration.ofHours(40));
        if (mode.equals("PERMITTED")) scheduled(employee, nextStart, nextStart.plus(Duration.ofHours(2)));
        else rejected(() -> scheduled(employee, nextStart, nextStart.plus(Duration.ofHours(2))),
                mode.equals("PROHIBITED") ? "prohibited" : "approval");
        assertEquals(mode.equals("PERMITTED") ? 3 : 2, local.records().shifts().size());
    }
    @Test void futureScheduleOvertimeNeedsExplicitDecisionAndPersistsSeparately() {
        var period = policy.period(policy.period(clock.instant()).end());
        var employee = availableIn(first, period);
        var start = period.start().plus(Duration.ofHours(1));
        scheduled(employee, start, start.plus(Duration.ofHours(39)));
        var proposed = new Shift("future-extra", "North Shop", new TimeWindow(start.plus(Duration.ofHours(40)),
                start.plus(Duration.ofHours(42))), Set.of(role, skill), Optional.of(employee.id()));
        var assessment = local.assessShift(proposed, null);
        assertTrue(assessment.requiresApproval());
        assertEquals(0, assessment.requiredOvertimeHours().compareTo(BigDecimal.ONE));
        assertTrue(assessment.checkedProjection().isEmpty());
        rejected(() -> local.saveShift(proposed, null), "explicit manager");
        assertTrue(local.records().scheduleDecisions().isEmpty());
        rejected(() -> local.decideShift(assessment, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("0.5"), "Approved extra coverage"), "allowance");
        var saved = local.decideShift(assessment, ScheduleOvertimeDecision.Decision.APPROVED,
                BigDecimal.ONE, "Approved extra coverage");
        assertEquals(Optional.of(proposed), saved.savedShift());
        var reopened = new ApplicationService(database(), clock).local().records();
        assertEquals(proposed, reopened.shifts().getLast());
        assertEquals(1, reopened.scheduleDecisions().size());
        assertEquals(ScheduleOvertimeDecision.Decision.APPROVED, reopened.scheduleDecisions().getFirst().decision());
        assertTrue(reopened.hours().stream().noneMatch(h -> h.period().equals(period)));
        rejected(() -> local.saveShift(new Shift("another-extra", "North Shop", new TimeWindow(start.plus(Duration.ofHours(43)),
                start.plus(Duration.ofHours(44))), Set.of(role, skill), Optional.of(employee.id())), null), "explicit manager");
    }
    @Test void currentWeekCheckedHoursCanRequireSchedulingApprovalAtExactBoundary() {
        hours(first, "38");
        var proposal = new Shift("current-extra", "North Shop", shift.window(), Set.of(role, skill), Optional.of(first.id()));
        var exact = local.assessShift(proposal, null);
        assertFalse(exact.requiresApproval());
        hours(first, "39");
        var review = local.assessShift(proposal, null);
        assertTrue(review.requiresApproval());
        assertTrue(review.checkedProjection().isPresent());
        rejected(() -> local.decideShift(exact, ScheduleOvertimeDecision.Decision.APPROVED,
                BigDecimal.ONE, "Old review"), "changed");
        var approved = local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                review.requiredOvertimeHours(), "Authorized after checking actual hours");
        assertEquals(Optional.of(proposal), approved.savedShift());
        assertEquals(review.checkedProjection(), Optional.of(approved.decision().checkedProjection().orElseThrow()));
        assertEquals(1, new ApplicationService(database(), clock).local().records().scheduleDecisions().size());
    }
    @Test void elapsedTimeCanIncreaseProjectionWithoutInvalidatingSufficientApproval() {
        hours(first, "39");
        var proposal = new Shift("elapsed-extra", "North Shop", shift.window(), Set.of(role, skill), Optional.of(first.id()));
        var review = local.assessShift(proposal, null);
        var shown = review.checkedProjection().orElseThrow();
        clock.advance(Duration.ofSeconds(5));
        var result = local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("2"), "Staffing need confirmed");
        assertEquals(Optional.of(proposal), result.savedShift());
        assertTrue(result.decision().checkedProjection().orElseThrow().compareTo(shown) > 0);
        assertTrue(result.decision().requiredOvertimeHours().compareTo(review.requiredOvertimeHours()) > 0);
        assertEquals(0, result.decision().authorizedOvertimeHours().compareTo(new BigDecimal("2")));
        assertEquals(result.decision(), new ApplicationService(database(), clock).local().records().scheduleDecisions().getFirst());
    }
    @Test void elapsedTimeCanOutgrowAllowanceAndRollBackTheWholeDecision() {
        hours(first, "39");
        var proposal = new Shift("insufficient-extra", "North Shop", shift.window(), Set.of(role, skill), Optional.of(first.id()));
        var review = local.assessShift(proposal, null);
        var allowance = review.requiredOvertimeHours();
        var before = local.records();
        clock.advance(Duration.ofSeconds(5));
        var fresh = local.assessShift(proposal, null);
        assertTrue(fresh.requiredOvertimeHours().compareTo(allowance) > 0);
        rejected(() -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                allowance, "Original displayed amount"), fresh.requiredOvertimeHours().stripTrailingZeros().toPlainString());
        assertEquals(before, local.records());
        assertTrue(local.records().scheduleDecisions().isEmpty());
    }
    @Test void checkedHoursBecomingStaleDuringApprovalRejectsWithoutSaving() {
        hours(first, "39");
        var later = new TimeWindow(clock.instant().plus(Duration.ofHours(4)), clock.instant().plus(Duration.ofHours(6)));
        var proposal = new Shift("stale-extra", "North Shop", later, Set.of(role, skill), Optional.of(first.id()));
        var review = local.assessShift(proposal, null);
        var before = local.records();
        clock.advance(Duration.ofHours(2).plusSeconds(1));
        rejected(() -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("10"), "Stale review"), "stale");
        assertEquals(before, local.records());
    }
    @Test void changedEmployeeOrPolicyStillInvalidatesSchedulingReview() {
        hours(first, "39");
        var proposal = new Shift("changed-extra", "North Shop", shift.window(), Set.of(role, skill), Optional.of(first.id()));
        var review = local.assessShift(proposal, null);
        var renamed = new Employee(first.id(), "Taylor Updated", first.status(), first.qualifications(), first.availability());
        local.saveEmployee(renamed, first);
        rejected(() -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("2"), "Old employee review"), "changed");
        var renewed = local.assessShift(proposal, null);
        local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("41"), OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED));
        rejected(() -> local.decideShift(renewed, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("2"), "Old policy review"), "changed");
        assertTrue(local.records().scheduleDecisions().isEmpty());
    }
    @Test void changedScheduleOrRecoveryStillInvalidatesSchedulingReview() {
        hours(first, "39");
        var later = new TimeWindow(clock.instant().plus(Duration.ofHours(5)), clock.instant().plus(Duration.ofHours(7)));
        var proposal = new Shift("changed-context-extra", "North Shop", later, Set.of(role, skill), Optional.of(first.id()));
        var review = local.assessShift(proposal, null);
        var corrected = new Shift(shift.id(), shift.locationId(),
                new TimeWindow(shift.window().start().plus(Duration.ofHours(1)), shift.window().end().plus(Duration.ofHours(1))),
                shift.requiredQualifications(), shift.assignedEmployeeId());
        local.saveShift(corrected, shift);
        rejected(() -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("10"), "Old schedule review"), "changed");
        var renewed = local.assessShift(proposal, null);
        local.reportCallout(corrected, "Owner called out");
        rejected(() -> local.decideShift(renewed, ScheduleOvertimeDecision.Decision.APPROVED,
                new BigDecimal("10"), "Old recovery review"), "changed");
        assertTrue(local.records().scheduleDecisions().isEmpty());
        assertTrue(local.records().shifts().stream().noneMatch(s -> s.id().equals(proposal.id())));
    }
    @Test void denialIsAuditedWithoutSavingShiftAndStaleReviewCannotSave() {
        var period = policy.period(policy.period(clock.instant()).end());
        var employee = availableIn(first, period);
        var start = period.start().plus(Duration.ofHours(1));
        scheduled(employee, start, start.plus(Duration.ofHours(39)));
        var proposal = new Shift("denied-extra", "North Shop", new TimeWindow(start.plus(Duration.ofHours(40)),
                start.plus(Duration.ofHours(42))), Set.of(role, skill), Optional.of(employee.id()));
        var review = local.assessShift(proposal, null);
        var denied = local.decideShift(review, ScheduleOvertimeDecision.Decision.DENIED, BigDecimal.ZERO, "Not needed");
        assertTrue(denied.savedShift().isEmpty());
        assertEquals(1, local.records().scheduleDecisions().size());
        rejected(() -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                BigDecimal.ONE, "Late approval"), "changed");
        assertTrue(local.records().shifts().stream().noneMatch(s -> s.id().equals(proposal.id())));
    }
    @Test void schedulingDecisionRollsBackWithShiftIfCatalogWriteFails() throws Exception {
        var period = policy.period(policy.period(clock.instant()).end());
        var employee = availableIn(first, period);
        var start = period.start().plus(Duration.ofHours(1));
        scheduled(employee, start, start.plus(Duration.ofHours(39)));
        var proposal = new Shift("rollback-extra", "North Shop", new TimeWindow(start.plus(Duration.ofHours(40)),
                start.plus(Duration.ofHours(42))), Set.of(role, skill), Optional.of(employee.id()));
        var review = local.assessShift(proposal, null);
        var before = local.records();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("CREATE TRIGGER fail_schedule_decision BEFORE UPDATE ON operational_catalog BEGIN SELECT RAISE(ABORT,'test write failure'); END");
        }
        assertThrows(RuntimeException.class, () -> local.decideShift(review, ScheduleOvertimeDecision.Decision.APPROVED,
                BigDecimal.ONE, "Approved for rollback test"));
        assertEquals(before, new ApplicationService(database(), clock).local().records());
    }
    @Test void oldOperationalCatalogWithoutSchedulingDecisionsStillLoads() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var select = c.createStatement();
             var row = select.executeQuery("SELECT payload FROM operational_catalog")) {
            assertTrue(row.next());
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(row.getString(1));
            tree.remove("scheduleDecisions");
            try (var update = c.prepareStatement("UPDATE operational_catalog SET payload=? WHERE id=1")) {
                update.setString(1, mapper.writeValueAsString(tree)); update.executeUpdate();
            }
        }
        var reopened = new ApplicationService(database(), clock).local().records();
        assertTrue(reopened.scheduleDecisions().isEmpty());
        assertEquals(local.records().shifts(), reopened.shifts());
    }
    @Test void futurePlanningAllowsOvernightAndDstButNotCrossWorkweek() {
        var dst = ManualEntry.window("2027-03-14T01:30", "2027-03-14T03:30");
        var period = policy.period(dst.start());
        var employee = availableIn(first, period);
        assertEquals(Duration.ofHours(1), dst.duration());
        assertEquals(dst, scheduled(employee, dst.start(), dst.end()).window());
        rejected(() -> ManualEntry.window("2027-03-14T02:30", "2027-03-14T04:30"), "daylight-saving");
        var overnight = new TimeWindow(period.start().plus(Duration.ofDays(2)).minus(Duration.ofHours(1)),
                period.start().plus(Duration.ofDays(2)).plus(Duration.ofHours(2)));
        assertEquals(overnight, scheduled(employee, overnight.start(), overnight.end()).window());
        var extended = local.saveEmployee(new Employee(employee.id(), employee.name(), employee.status(), employee.qualifications(),
                new Availability(List.of(policy.period(clock.instant()),
                        new TimeWindow(period.start(), period.end().plus(Duration.ofHours(1)))))), employee);
        var crossWeek = new TimeWindow(period.end().minus(Duration.ofHours(1)), period.end().plus(Duration.ofHours(1)));
        rejected(() -> scheduled(extended, crossWeek.start(), crossWeek.end()), "workweek");
    }
    @Test void newlyPlannedFutureShiftCanBeCalledOutButDoesNotIssuePrematureOffers() {
        var period = policy.period(policy.period(clock.instant()).end());
        var scheduledOwner = availableIn(owner, period);
        availableIn(first, period);
        var target = scheduled(scheduledOwner, period.start().plus(Duration.ofHours(12)), period.start().plus(Duration.ofHours(15)));
        var callout = local.reportCallout(target, "Advance notice");
        assertEquals(period, callout.policy().accountingPeriod());
        assertTrue(app.preview(target.id()).stream().allMatch(DisplayText::needsTargetWeekHours));
        var recovery = app.create(target.id()).recovery().orElseThrow();
        assertTrue(recovery.offers().isEmpty());
        assertEquals("Awaiting work-hour verification", RecoveryPresentation.status(recovery));
        assertTrue(new ApplicationService(database(), clock).manager().recoveries().getFirst().offers().isEmpty());
        assertTrue(local.records().hours().stream().noneMatch(h -> h.period().equals(period)));
    }
    @Test void calloutUncoversShiftRetainsOriginalAndWaitsForManagerBroadcast() {
        callout();
        assertTrue(local.shifts().getFirst().assignedEmployeeId().isEmpty());
        assertEquals(owner.id(), local.records().callouts().getFirst().originalShift().assignedEmployeeId().orElseThrow());
        assertEquals(shift, local.records().shifts().getFirst()); assertTrue(app.manager().recoveries().isEmpty());
        assertEquals(1, app.manager().uncovered().size());
        assertEquals(OperationsSnapshot.Coverage.UNCOVERED, app.operations().shifts().getFirst().coverage());
    }
    @Test void duplicateCalloutAndPostCalloutCorrectionsRejected() {
        callout(); var before = local.records();
        rejected(this::callout, "already"); rejected(() -> local.saveShift(shift, shift), "historical");
        assertEquals(before, local.records());
    }
    @Test void originalAbsentEmployeeExcludedAndMissingActualsNeverBecomeEligible() {
        callout(); var candidates = app.preview(shift.id());
        assertEquals(2, candidates.size()); assertTrue(candidates.stream().noneMatch(c -> c.employeeId().equals(owner.id())));
        assertTrue(candidates.stream().allMatch(c -> c.eligibility().status() == EligibilityResult.Status.INELIGIBLE));
        assertTrue(app.manager().recoveries().isEmpty());
    }
    @Test void qualifiedCandidatesAreScoredAndBroadcastSimultaneously() {
        hours(first, "4"); hours(second, "8"); callout();
        var candidates = app.preview(shift.id()); assertEquals(2, candidates.size());
        assertTrue(candidates.stream().allMatch(c -> c.eligibility().isEligible() && c.overallScore().isPresent()));
        var view = app.create(shift.id()).recovery().orElseThrow(); assertEquals(2, view.offers().size());
        assertEquals(view.offers().getFirst().createdAt(), view.offers().getLast().createdAt());
        assertEquals(RecoveryService.Code.DUPLICATE_RECOVERY, app.create(shift.id()).code());
    }
    @Test void acceptancePersistsClosesRivalsAndUpdatesAllProjections() {
        hours(first, "4"); hours(second, "8"); var view = broadcast();
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(view, first).id(), true).code());
        var reopened = new ApplicationService(database(), clock);
        assertEquals(RecoveryService.Code.ALREADY_FILLED, reopened.respond(second.id(), offer(view, second).id(), true).code());
        assertEquals(first.id(), reopened.operations().shifts().getFirst().shift().assignedEmployeeId().orElseThrow());
        assertEquals(OperationsSnapshot.Coverage.COVERED, reopened.operations().shifts().getFirst().coverage());
        assertEquals(1, reopened.employee(first.id()).assignments().size());
        assertEquals(0, reopened.employee(owner.id()).assignments().size());
        assertEquals(owner.id(), reopened.local().records().callouts().getFirst().originalShift().assignedEmployeeId().orElseThrow());
        var day = reopened.operations().day(shift.window().start().atZone(DisplayText.ZONE).toLocalDate(), "North Shop");
        assertEquals(1, day.metrics().covered()); assertEquals(0, day.metrics().uncovered());
    }
    @Test void declineDoesNotAssignOrCloseOtherEmployeeOffer() {
        hours(first, "0"); hours(second, "0"); var view = broadcast();
        assertEquals(RecoveryService.Code.DECLINED, app.respond(first.id(), offer(view, first).id(), false).code());
        assertEquals(1, app.employee(second.id()).offers().stream().filter(o -> o.status() == ShiftOffer.Status.PENDING).count());
        assertTrue(app.employee(first.id()).assignments().isEmpty());
    }
    @Test void recordEditsRecheckActiveOffersAndCannotBeAcceptedUsingOldEligibility() {
        hours(first, "0"); var view = broadcast();
        var unavailable = new Employee(first.id(), first.name(), first.status(), first.qualifications(), new Availability(List.of()));
        local.saveEmployee(unavailable, first);
        assertEquals(ShiftOffer.Status.CLOSED, app.employee(first.id()).offers().getFirst().status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(view, first).id(), true).code());
    }
    @Test void checkedHoursUpdateRechecksButOnlyManagerConfirmationSendsNewOffer() {
        hours(first, "0"); var created = broadcast();
        assertEquals(List.of(first.id()), created.offers().stream().map(RecoveryView.Offer::employeeId).toList());
        hours(second, "0");
        var saved = app.manager().recoveries().getFirst();
        assertEquals(created.offers(), saved.offers());
        assertTrue(RecoveryPresentation.newOfferCandidatesAvailable(saved));
        assertTrue(RecoveryPresentation.summary(saved, Map.of()).contains("Review candidates"));
        assertEquals(2, local.previewRecovery(saved.recovery().id()).stream().filter(c -> c.eligibility().isEligible()).count());
        assertEquals(created.offers(), new ApplicationService(database(), clock).manager().recoveries().getFirst().offers());
        var confirmed = local.reevaluateRecovery(saved.recovery().id()).recovery().orElseThrow();
        assertEquals(2, confirmed.offers().size());
        assertEquals(offer(created, first), offer(confirmed, first));
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond(second.id(), offer(confirmed, second).id(), true).code());
        var restarted = new ApplicationService(database(), clock);
        assertEquals(ShiftOffer.Status.CLOSED, restarted.employee(first.id()).offers().getFirst().status());
        assertEquals(second.id(), restarted.operations().shifts().getFirst().shift().assignedEmployeeId().orElseThrow());
    }
    @Test void employeeAvailabilityEditDoesNotBroadcastNewlyEligibleCandidate() {
        hours(first, "0"); hours(second, "0");
        var unavailable = new Employee(second.id(), second.name(), second.status(), second.qualifications(),
                new Availability(List.of()));
        local.saveEmployee(unavailable, second);
        var created = broadcast();
        assertEquals(List.of(first.id()), created.offers().stream().map(RecoveryView.Offer::employeeId).toList());
        local.saveEmployee(second, unavailable);
        var saved = app.manager().recoveries().getFirst();
        assertEquals(created.offers(), saved.offers());
        assertTrue(RecoveryPresentation.newOfferCandidatesAvailable(saved));
        assertTrue(local.previewRecovery(saved.recovery().id()).stream()
                .anyMatch(c -> c.employeeId().equals(second.id()) && c.eligibility().isEligible()));
        assertEquals(created.offers(), app.manager().recoveries().getFirst().offers());
        assertEquals(2, local.reevaluateRecovery(saved.recovery().id()).recovery().orElseThrow().offers().size());
    }
    @Test void maintenanceWithdrawsInvalidOfferAndCannotReviveIt() {
        hours(first, "0"); hours(second, "0"); var created = broadcast();
        var unavailable = new Employee(first.id(), first.name(), first.status(), first.qualifications(),
                new Availability(List.of()));
        local.saveEmployee(unavailable, first);
        var saved = new ApplicationService(database(), clock).manager().recoveries().getFirst();
        assertEquals(ShiftOffer.Status.CLOSED, offer(saved, first).status());
        assertEquals(ShiftOffer.Status.PENDING, offer(saved, second).status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(created, first).id(), true).code());
        local.saveEmployee(first, unavailable);
        assertEquals(2, local.reevaluateRecovery(saved.recovery().id()).recovery().orElseThrow().offers().size());
        assertEquals(ShiftOffer.Status.CLOSED, app.employee(first.id()).offers().getFirst().status());
    }
    @Test void expiredOfferRemainsExpiredWhenUpdatedHoursMakeAnotherCandidateEligible() {
        hours(first, "0"); var created = broadcast();
        clock.advance(Duration.between(clock.instant(), offer(created, first).expiresAt()).plusSeconds(1));
        hours(second, "0");
        var saved = app.manager().recoveries().getFirst();
        assertEquals(ShiftOffer.Status.EXPIRED, offer(saved, first).status());
        assertEquals(1, saved.offers().size());
        var confirmed = local.reevaluateRecovery(saved.recovery().id()).recovery().orElseThrow();
        assertEquals(ShiftOffer.Status.EXPIRED, offer(confirmed, first).status());
        assertEquals(2, confirmed.offers().size());
        assertEquals(second.id(), confirmed.offers().getLast().employeeId());
    }
    @Test void correctionOfHistoricalRecoverySourceIsRejectedWithoutBroadcast() {
        hours(first, "0"); hours(second, "0");
        var other = scheduled(second, shift.window().end(), shift.window().end().plusSeconds(3600));
        var created = broadcast();
        var before = local.records();
        var correction = new Shift(other.id(), "Different Shop", other.window(), other.requiredQualifications(),
                other.assignedEmployeeId());
        rejected(() -> local.saveShift(correction, other), "recovery history");
        assertEquals(before, local.records());
        assertEquals(created.offers(), app.manager().recoveries().getFirst().offers());
    }
    @Test void normalScheduleCorrectionsAreAuditedAndStaleCorrectionsRejected() {
        var corrected = new Shift(shift.id(), "South Shop", shift.window(), shift.requiredQualifications(), shift.assignedEmployeeId());
        local.saveShift(corrected, shift); rejected(() -> local.saveShift(shift, shift), "changed");
        assertEquals("South Shop", local.shifts().getFirst().locationId());
        assertTrue(local.records().history().stream().anyMatch(h -> h.action().equals("SHIFT_CORRECTED") && h.before().contains("North Shop")));
    }
    @ParameterizedTest @ValueSource(strings = {"-1", "200"}) void invalidActualHoursRejected(String value) {
        rejected(() -> hours(first, value), "hours");
    }
    @Test void futureCutoffsAndWrongPeriodRejected() {
        rejected(() -> local.recordHours(first.id(), policy.period(clock.instant()), BigDecimal.ZERO, clock.instant().plusSeconds(1)), "future");
        rejected(() -> local.recordHours(first.id(), policy.period(clock.instant().minus(Duration.ofDays(7))), BigDecimal.ZERO, clock.instant()), "current");
    }
    @Test void conditionalOvertimeDoesNotReceiveOfferUntilExplicitValidDecision() {
        hours(first, "39"); var view = broadcast();
        assertTrue(view.offers().isEmpty()); assertEquals(EligibilityResult.Status.REQUIRES_APPROVAL, view.candidates().stream().filter(c -> c.employeeId().equals(first.id())).findFirst().orElseThrow().eligibility().status());
        var approved = local.recordApproval(view.recovery().id(), first.id(), new BigDecimal("5"), OvertimeApproval.Decision.APPROVED, "Coverage authorized");
        assertTrue(approved.recovery().orElseThrow().offers().isEmpty());
        assertTrue(RecoveryPresentation.newOfferCandidatesAvailable(approved.recovery().orElseThrow()));
        var confirmed = local.reevaluateRecovery(view.recovery().id()).recovery().orElseThrow();
        assertEquals(1, confirmed.offers().size());
        var reopened = new ApplicationService(database(), clock);
        assertEquals(1, reopened.local().recoveryData().approvals().size());
        assertEquals(RecoveryService.Code.ACCEPTED, reopened.respond(first.id(), offer(confirmed, first).id(), true).code());
    }
    @Test void deniedOvertimeCannotCreateOffer() {
        hours(first, "39"); var view = broadcast();
        var denied = local.recordApproval(view.recovery().id(), first.id(), new BigDecimal("5"), OvertimeApproval.Decision.DENIED, "Allowance denied");
        assertTrue(denied.recovery().orElseThrow().offers().isEmpty());
    }
    @Test void prohibitedAndPermittedPolicyAreConfigurableWithoutChangingEngine() {
        local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("30"), OvertimePolicy.Mode.PROHIBITED));
        hours(first, "29"); callout();
        assertEquals(EligibilityResult.Status.INELIGIBLE, app.preview(shift.id()).stream().filter(c -> c.employeeId().equals(first.id())).findFirst().orElseThrow().eligibility().status());
        // Callouts freeze policy. New settings apply to later callouts, not historical decisions.
        local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("30"), OvertimePolicy.Mode.PERMITTED));
        assertEquals(OvertimePolicy.Mode.PROHIBITED, local.records().callouts().getFirst().policy().overtime().mode());
    }
    @Test void activeRecoveryPreventsPolicyChangesAndPreservesTransaction() {
        hours(first, "0"); broadcast(); var before = local.records();
        rejected(() -> local.settings(new OperationalData.Settings(DayOfWeek.SUNDAY, BigDecimal.TEN, OvertimePolicy.Mode.PROHIBITED)), "active");
        assertEquals(before, local.records());
    }
    @Test void unknownOfferActorAndOtherEmployeesOffersCannotBeAccepted() {
        hours(first, "0"); var view = broadcast();
        assertEquals(RecoveryService.Code.NOT_OFFERED, app.respond(second.id(), offer(view, first).id(), true).code());
        rejected(() -> app.employee("missing"), "existing employee");
    }
    @Test void overnightShiftsUseActualDatesAndConflicts() {
        var start = clock.instant().atZone(DisplayText.ZONE).toLocalDate().atTime(23, 0).atZone(DisplayText.ZONE).toInstant();
        var overnight = scheduled(owner, start, start.plusSeconds(10800));
        rejected(() -> scheduled(owner, start.plusSeconds(7200), start.plusSeconds(14400)), "overlapping");
        assertEquals(3, Duration.between(overnight.window().start(), overnight.window().end()).toHours());
    }
    @Test void crossingWorkweekAndAlreadyStartedCalloutsFailClearly() {
        var boundary = policy.period(clock.instant()).end();
        var wider = new Employee(owner.id(), owner.name(), owner.status(), owner.qualifications(),
                new Availability(List.of(new TimeWindow(policy.period(clock.instant()).start(), boundary.plusSeconds(86400)))));
        local.saveEmployee(wider, owner);
        rejected(() -> scheduled(owner, boundary.minusSeconds(3600), boundary.plusSeconds(3600)), "workweek");
        clock.advance(Duration.ofHours(3)); rejected(this::callout, "before");
    }
    @Test void existingEmptyCoreSchemaMigratesToVersionThree() throws Exception {
        var path = directory.resolve("v1.db"); new SqliteRecoveryStore(path);
        var migrated = new ApplicationService(path, clock); assertTrue(migrated.local().records().employees().isEmpty());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + path); var s = c.createStatement(); var row = s.executeQuery("PRAGMA user_version")) {
            assertTrue(row.next()); assertEquals(3, row.getInt(1));
        }
    }
    @Test void legacySyntheticDatabaseCannotBeMixedOrReinterpreted() {
        var path = directory.resolve("legacy.db"); var demo = ApplicationService.demo(path, clock); demo.initializeDemo(); demo.create("demo-shift-1");
        var before = demo.manager(); assertThrows(RuntimeException.class, () -> new ApplicationService(path, clock));
        assertEquals(before, ApplicationService.demo(path, clock).manager());
        assertThrows(RuntimeException.class, () -> ApplicationService.demo(database(), clock));
        assertEquals(3, new ApplicationService(database(), clock).manager().employees().size());
    }
    @Test void twoIndependentConnectionsCannotBothAcceptTheSamePosition() throws Exception {
        hours(first, "0"); hours(second, "0"); var view = broadcast();
        var other = new ApplicationService(database(), clock);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            var a = executor.submit(() -> { gate.await(); return app.respond(first.id(), offer(view, first).id(), true).code(); });
            var b = executor.submit(() -> { gate.await(); return other.respond(second.id(), offer(view, second).id(), true).code(); });
            gate.countDown();
            assertEquals(1, List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)).stream().filter(c -> c == RecoveryService.Code.ACCEPTED).count());
        }
        assertEquals(1, local.recoveryData().assignments().size());
    }
    @Test void failureSavingOperationalEditRollsBackOfferWithdrawalAndHistoryTogether() throws Exception {
        hours(first, "0"); var view = broadcast(); var before = local.records();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("CREATE TRIGGER fail_operational_save BEFORE UPDATE ON operational_catalog BEGIN SELECT RAISE(ABORT,'test disk failure'); END");
        }
        var unavailable = new Employee(first.id(), first.name(), first.status(), first.qualifications(), new Availability(List.of()));
        assertThrows(RuntimeException.class, () -> local.saveEmployee(unavailable, first));
        assertEquals(before, local.records());
        assertEquals(ShiftOffer.Status.PENDING, app.employee(first.id()).offers().getFirst().status());
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(view, first).id(), true).code());
    }
    @Test void readingOrEditingEmployeeDoesNotInventFreshHours() {
        hours(first, "37"); clock.advance(Duration.ofMinutes(90)); callout();
        var assessment = app.preview(shift.id()).stream().filter(c -> c.employeeId().equals(first.id())).findFirst().orElseThrow();
        assertEquals(EligibilityResult.Status.REQUIRES_APPROVAL, assessment.eligibility().status());
        assertTrue(assessment.eligibility().projectedHours().orElseThrow().compareTo(new BigDecimal("40")) > 0);
        var before = local.records().hours();
        var updated = new Employee(first.id(), "Taylor B.", first.status(), first.qualifications(), first.availability());
        local.saveEmployee(updated, first); assertEquals(before, local.records().hours());
    }
    @Test void staleActualHoursRemainClearlyUnavailable() {
        hours(first, "0"); clock.advance(Duration.ofHours(3));
        var row = app.operations().employees().stream().filter(e -> e.employee().id().equals(first.id())).findFirst().orElseThrow();
        assertEquals(OperationsSnapshot.SourceStatus.STALE, row.sourceStatus()); assertTrue(row.actualHours().isEmpty());
    }
    @Test void permittedOvertimeIsEligibleAndDoesNotNeedApproval() {
        local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("30"), OvertimePolicy.Mode.PERMITTED));
        hours(first, "35"); var view = broadcast(); assertEquals(1, view.offers().size());
    }
    @Test void additiveMigrationRefusesUnknownOperationalPayloadWithoutReset() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("UPDATE operational_catalog SET payload='corrupt payload'");
        }
        assertThrows(RuntimeException.class, () -> new ApplicationService(database(), clock));
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement(); var row = s.executeQuery("SELECT payload FROM operational_catalog")) {
            assertTrue(row.next()); assertEquals("corrupt payload", row.getString(1));
        }
    }
    @Test void newWorkweekNeedsNewHoursWithoutOverwritingPreviousPeriod() {
        var previous = local.records().hours(); clock.advance(Duration.ofDays(7));
        var row = app.operations().employees().stream().filter(e -> e.employee().id().equals(owner.id())).findFirst().orElseThrow();
        assertEquals(OperationsSnapshot.SourceStatus.MISSING, row.sourceStatus());
        var updated = new Employee(owner.id(), owner.name(), owner.status(), owner.qualifications(), new Availability(List.of(policy.period(clock.instant()))));
        local.saveEmployee(updated, owner); hours(owner, "0");
        scheduled(updated, clock.instant().plusSeconds(7200), clock.instant().plusSeconds(14400));
        assertEquals(2, local.records().hours().size()); assertTrue(local.records().hours().containsAll(previous));
    }
    @Test void staleCalloutConfirmationCannotApplyToCorrectedShift() {
        var corrected = new Shift(shift.id(), "South Shop", shift.window(), shift.requiredQualifications(), shift.assignedEmployeeId());
        local.saveShift(corrected, shift); rejected(this::callout, "changed"); assertTrue(local.records().callouts().isEmpty());
    }

    @ParameterizedTest @ValueSource(longs = {7200, 7201, 14400})
    void startedOrEndedCalloutRollsBackAndExplainsWhatToDo(long elapsedSeconds) {
        var before = local.records(); clock.advance(Duration.ofSeconds(elapsedSeconds));
        var error = assertThrows(RuntimeException.class, this::callout);
        String explanation = DisplayText.failure(error);
        assertTrue(explanation.contains(elapsedSeconds >= 14400 ? "already ended" : "already started"), explanation);
        assertTrue(explanation.contains(DisplayText.deadline(shift.window().start())), explanation);
        assertTrue(explanation.contains("future scheduled shift"), explanation);
        assertFalse(explanation.contains("development session"));
        assertEquals(before, new ApplicationService(database(), clock).local().records());
        assertEquals(Optional.of(owner.id()), local.shifts().getFirst().assignedEmployeeId());
        assertTrue(app.manager().recoveries().isEmpty());
    }

    @Test void failedCalloutWriteCannotReportSuccessOrChangeAssignmentHistory() throws Exception {
        var before = local.records();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("CREATE TRIGGER fail_callout_save BEFORE UPDATE ON operational_catalog BEGIN SELECT RAISE(ABORT,'test disk failure'); END");
        }
        assertThrows(RuntimeException.class, this::callout);
        assertEquals(before, new ApplicationService(database(), clock).local().records());
        assertEquals(Optional.of(owner.id()), local.shifts().getFirst().assignedEmployeeId());
        assertTrue(app.manager().recoveries().isEmpty());
        assertTrue(app.employee(first.id()).offers().isEmpty());
    }

    @Test void newSimultaneousOffersHaveOnePersistedDynamicDeadlineForManagerAndEmployees() {
        hours(first, "0"); hours(second, "0");
        var created = broadcast(); var expected = clock.instant().plus(Duration.ofMinutes(15));
        assertEquals(2, created.offers().size());
        assertTrue(created.offers().stream().allMatch(o -> expected.equals(o.expiresAt())));
        var reopened = new ApplicationService(database(), clock);
        var manager = reopened.manager().recoveries().getFirst();
        assertEquals(created.offers(), manager.offers());
        for (var saved : manager.offers()) {
            assertEquals(saved, reopened.employee(saved.employeeId()).offers().getFirst());
            assertEquals("15m 0s remaining", DisplayText.countdown(saved.expiresAt(), clock.instant()));
        }
    }

    @Test void lastMomentValidAcceptanceStillClosesCompetingOfferAndPersists() {
        hours(first, "0"); hours(second, "0"); var view = broadcast();
        clock.advance(Duration.between(clock.instant(), offer(view, first).expiresAt()).minusNanos(1));
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(view, first).id(), true).code());
        var reopened = new ApplicationService(database(), clock);
        assertEquals(ShiftOffer.Status.CLOSED, reopened.employee(second.id()).offers().getFirst().status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, reopened.respond(second.id(), offer(view, second).id(), true).code());
        assertEquals(Optional.of(first.id()), reopened.manager().recoveries().getFirst().assignment().orElseThrow().assignedEmployeeId());
    }

    @ParameterizedTest @ValueSource(longs = {0, 1})
    void storedDeadlineRejectsAcceptanceAtOrAfterExpiry(long seconds) {
        hours(first, "0"); hours(second, "0"); var view = broadcast();
        clock.advance(Duration.between(clock.instant(), offer(view, first).expiresAt()).plusSeconds(seconds));
        var reopened = new ApplicationService(database(), clock);
        assertEquals(RecoveryService.Code.OFFER_EXPIRED, reopened.respond(first.id(), offer(view, first).id(), true).code());
        assertTrue(reopened.manager().recoveries().getFirst().offers().stream().allMatch(o -> o.status() == ShiftOffer.Status.EXPIRED));
        assertTrue(reopened.employee(first.id()).assignments().isEmpty());
        assertTrue(reopened.employee(second.id()).assignments().isEmpty());
    }

    @Test void shortNoticeWindowStillStopsAtShiftStartWhenSooner() {
        clock.advance(Duration.ofMinutes(118)); hours(first, "0");
        var view = broadcast();
        assertEquals(1, view.offers().size());
        assertEquals(shift.window().start(), view.offers().getFirst().expiresAt());
        assertEquals(Duration.ofMinutes(2), Duration.between(clock.instant(), view.offers().getFirst().expiresAt()));
    }

    private RecoveryView staleFutureRecovery() {
        shift = scheduled(owner, clock.instant().plus(Duration.ofHours(5)), clock.instant().plus(Duration.ofHours(7)));
        hours(first, "0"); hours(second, "0");
        clock.advance(Duration.ofMinutes(121)); callout();
        var result = app.create(shift.id()).recovery().orElseThrow();
        assertEquals(RecoveryRequest.Status.ESCALATED, result.recovery().status()); assertTrue(result.offers().isEmpty());
        return result;
    }
    @Test void staleRecoveryPreviewExplainsHoursAndDoesNotBroadcastOrReverify() {
        var view = staleFutureRecovery(); var records = local.records();
        var preview = local.previewRecovery(view.recovery().id());
        assertEquals(2, preview.size());
        assertTrue(preview.stream().allMatch(DisplayText::needsHoursUpdate));
        assertTrue(preview.stream().allMatch(c -> DisplayText.summary(c).contains("work-hour records need updating")));
        assertTrue(preview.stream().allMatch(c -> DisplayText.eligibility(c).equals("Hours need updating")));
        var reopened = new ApplicationService(database(), clock);
        assertEquals(records, reopened.local().records());
        assertEquals(view, reopened.manager().recoveries().getFirst(), "Preview must not record evaluation events or create offers");
        assertTrue(reopened.employee(first.id()).offers().isEmpty());
    }
    @Test void confirmedCheckedHoursAndReevaluationReuseRecoveryAndPreserveWinningAcceptance() {
        var view = staleFutureRecovery(); String id = view.recovery().id(); var original = local.records().shifts();
        // These explicit manager commands are the existing hours-update workflow, disclosed before UI confirmation.
        hours(first, "0"); hours(second, "0");
        var preview = local.previewRecovery(id); assertEquals(2, preview.stream().filter(c -> c.eligibility().isEligible()).count());
        assertTrue(preview.stream().allMatch(c -> c.overallScore().isPresent()));
        var refreshed = local.reevaluateRecovery(id).recovery().orElseThrow();
        assertEquals(id, refreshed.recovery().id()); assertEquals(1, app.manager().recoveries().size());
        assertEquals(2, refreshed.offers().size()); assertEquals(RecoveryRequest.Status.OPEN, refreshed.recovery().status());
        assertTrue(refreshed.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.REOPENED));
        assertTrue(refreshed.offers().stream().allMatch(o -> o.expiresAt().equals(
                OfferResponseWindowPolicy.deadline(o.createdAt(), o.shift().window().start()))));
        assertEquals(original, local.records().shifts());
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond(first.id(), offer(refreshed, first).id(), true).code());
        var restarted = new ApplicationService(database(), clock);
        assertEquals(ShiftOffer.Status.CLOSED, restarted.employee(second.id()).offers().getFirst().status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, restarted.respond(second.id(), offer(refreshed, second).id(), true).code());
        assertEquals(id, restarted.manager().recoveries().getFirst().recovery().id());
        assertEquals(original, restarted.local().records().shifts());
        assertEquals(refreshed.events(), restarted.manager().recoveries().getFirst().events().subList(0, refreshed.events().size()));
    }
    @Test void refreshedHoursDoNotBypassOvertimeApprovalOrOtherEligibilityChecks() {
        var view = staleFutureRecovery(); hours(first, "0"); hours(second, "39");
        var conditional = local.previewRecovery(view.recovery().id()).stream().filter(c -> c.employeeId().equals(second.id())).findFirst().orElseThrow();
        assertEquals(EligibilityResult.Status.REQUIRES_APPROVAL, conditional.eligibility().status());
        var refreshed = local.reevaluateRecovery(view.recovery().id()).recovery().orElseThrow();
        assertEquals(List.of(first.id()), refreshed.offers().stream().map(RecoveryView.Offer::employeeId).toList());
        var wrongRole = new Employee("unqualified-review", "Riley Brooks", Employee.EmploymentStatus.ACTIVE,
                Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Barista"), Optional.empty())),
                new Availability(List.of(policy.period(clock.instant()))));
        local.saveEmployee(wrongRole, null); hours(wrongRole, "0");
        var excluded = local.previewRecovery(view.recovery().id()).stream().filter(c -> c.employeeId().equals(wrongRole.id())).findFirst().orElseThrow();
        assertEquals(EligibilityResult.Status.INELIGIBLE, excluded.eligibility().status());
        assertTrue(excluded.eligibility().reasons().stream().anyMatch(r -> r.code() == EligibilityResult.Code.MISSING_QUALIFICATION));
        assertTrue(local.employee(wrongRole.id()).offers().isEmpty());
        var approved = local.recordApproval(view.recovery().id(), second.id(), new BigDecimal("2"), OvertimeApproval.Decision.APPROVED, "Synthetic explicit manager approval");
        assertTrue(approved.recovery().orElseThrow().offers().stream().noneMatch(o -> o.employeeId().equals(second.id())));
        assertTrue(local.reevaluateRecovery(view.recovery().id()).recovery().orElseThrow().offers().stream()
                .anyMatch(o -> o.employeeId().equals(second.id())));
    }
    @Test void existingReviewDoesNotReofferToExpiredRecipientsOrExtendTheirDeadline() {
        hours(first, "0"); hours(second, "0"); var view = broadcast();
        clock.advance(Duration.between(clock.instant(), offer(view, first).expiresAt()).plusSeconds(1));
        var expired = app.manager().recoveries().getFirst();
        local.previewRecovery(view.recovery().id());
        var refreshed = local.reevaluateRecovery(view.recovery().id()).recovery().orElseThrow();
        assertEquals(expired.offers(), refreshed.offers()); assertEquals(RecoveryRequest.Status.ESCALATED, refreshed.recovery().status());
        assertEquals(1, app.manager().recoveries().size());
    }
    @Test void existingReviewRejectsMissingClosedAndAlreadyStartedRequests() {
        var view = staleFutureRecovery(); rejected(() -> local.previewRecovery("missing"), "existing recovery");
        app.cancel(view.recovery().id()); rejected(() -> local.reevaluateRecovery(view.recovery().id()), "finished");
        var replacement = app.create(shift.id()).recovery().orElseThrow();
        clock.advance(Duration.ofHours(4));
        rejected(() -> local.previewRecovery(replacement.recovery().id()), "already started");
        rejected(() -> local.reevaluateRecovery(replacement.recovery().id()), "already started");
        assertEquals(2, app.manager().recoveries().size());
    }

    @Test void storedLegacyFiveMinuteDeadlineIsNotExtendedAfterRestart() throws Exception {
        hours(first, "0"); hours(second, "0"); var created = broadcast();
        var originalDeadline = clock.instant().plus(Duration.ofMinutes(5));
        // Model offers saved by the former fixed-window version in this test's private SQLite database.
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database());
             var update = connection.prepareStatement("UPDATE offers SET expires_at = ? WHERE recovery_id = ?")) {
            update.setString(1, originalDeadline.toString());
            update.setString(2, created.recovery().id());
            assertEquals(2, update.executeUpdate());
        }
        clock.advance(Duration.ofMinutes(4));
        var reopened = new ApplicationService(database(), clock);
        var saved = reopened.manager().recoveries().getFirst();
        assertTrue(saved.offers().stream().allMatch(o -> o.expiresAt().equals(originalDeadline)));
        clock.advance(Duration.ofMinutes(1));
        assertEquals(RecoveryService.Code.OFFER_EXPIRED, reopened.respond(first.id(), offer(saved, first).id(), true).code());
        assertTrue(reopened.employee(first.id()).assignments().isEmpty());
    }
}
