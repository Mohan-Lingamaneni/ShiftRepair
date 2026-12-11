package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.*;
import com.shiftrepair.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import java.sql.DriverManager;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class OperationsIntegrationTest {
    @TempDir Path directory;
    private final ApplicationServiceTest.MutableClock clock = new ApplicationServiceTest.MutableClock();
    private Path database() { return directory.resolve("operations.db"); }
    private ApplicationService open() { return ApplicationService.demo(database(), clock); }
    private ApplicationService seeded() { var app=open(); app.initializeDemo(); return app; }
    private OperationsSnapshot.Day today(ApplicationService app) {
        var state=app.operations(); return state.day(state.today(),"Synthetic Main Store");
    }
    private RecoveryView create(ApplicationService app) {
        return app.create(app.manager().demo().orElseThrow().positions().getFirst().shift().id()).recovery().orElseThrow();
    }
    private void accept(ApplicationService app, RecoveryView view) {
        var offer=view.offers().getFirst();
        assertEquals(RecoveryService.Code.ACCEPTED,app.respond(offer.employeeId(),offer.id(),true).code());
    }

    @Test void emptyDatabaseReportsUnavailableRatherThanVerifiedZeroStaffing() {
        var app=open(); var snapshot=app.operations();
        assertFalse(snapshot.day(snapshot.today(),null).available());
        assertTrue(snapshot.shifts().isEmpty()); assertTrue(snapshot.employees().isEmpty());
        assertTrue(snapshot.notice().contains("unavailable"));
    }
    @Test void initialCountsDeduplicateRepeatedCandidateSchedulesAndSeparateUncoveredPositions() {
        var app=seeded(); var day=today(app);
        assertTrue(day.available());
        assertEquals(new OperationsSnapshot.Metrics(7,5,2,0,0),day.metrics());
        assertEquals(7,day.shifts().stream().map(s -> s.shift().id()).distinct().count());
        assertEquals(5,app.operations().employees().size());
    }
    @Test void creationAcceptanceAndRestartAreConsistentWithoutDoubleCountingOrInventingWorkedHours() {
        var app=seeded(); var view=create(app);
        assertEquals(1,today(app).metrics().active());
        assertEquals(OperationsSnapshot.Coverage.RECOVERING,app.operations().shifts().stream()
                .filter(s -> s.shift().id().equals(view.recovery().shift().id())).findFirst().orElseThrow().coverage());
        var offer=view.offers().getFirst();
        var before=app.operations().employees().stream().filter(e -> e.employee().id().equals(offer.employeeId())).findFirst().orElseThrow();
        accept(app,view);
        var reopened=open();
        assertEquals(new OperationsSnapshot.Metrics(7,6,1,0,0),today(reopened).metrics());
        var shift=reopened.operations().shifts().stream().filter(s -> s.shift().id().equals(view.recovery().shift().id())).findFirst().orElseThrow();
        assertEquals(OperationsSnapshot.Coverage.COVERED,shift.coverage());
        assertEquals(offer.employeeId(),shift.shift().assignedEmployeeId().orElseThrow());
        var after=reopened.operations().employees().stream().filter(e -> e.employee().id().equals(offer.employeeId())).findFirst().orElseThrow();
        assertEquals(0,after.scheduledHours().orElseThrow().compareTo(before.scheduledHours().orElseThrow().add(new BigDecimal("2"))));
        assertEquals(before.actualHours(),after.actualHours());
        assertEquals(1,reopened.employee(offer.employeeId()).assignments().size());
        assertEquals(0,reopened.employee(view.offers().get(1).employeeId()).offers().stream().filter(o -> o.status()==ShiftOffer.Status.PENDING).count());
    }
    @Test void expiredOffersEscalateAndStillCountAsUncoveredAndActiveUntilResolution() {
        var app=seeded(); create(app); clock.advance(Duration.ofMinutes(15));
        assertEquals(new OperationsSnapshot.Metrics(7,5,2,1,1),today(open()).metrics());
    }
    @Test void cancellationReleasesCoverageWithoutDeletingThePlannedShift() {
        var app=seeded(); var view=create(app); app.cancel(view.recovery().id());
        assertEquals(new OperationsSnapshot.Metrics(7,5,2,0,0),today(app).metrics());
        assertEquals(7,app.operations().shifts().size());
    }
    @Test void recreatedRecoveryWinsOverCancelledHistoryWithTheSameTimestamp() {
        var app=seeded(); var cancelled=create(app); app.cancel(cancelled.recovery().id());
        var current=create(app);
        var row=app.operations().shifts().stream().filter(s -> s.shift().id().equals(current.recovery().shift().id())).findFirst().orElseThrow();
        assertEquals(OperationsSnapshot.Coverage.RECOVERING,row.coverage());
        assertEquals(current.recovery().id(),row.recoveryId().orElseThrow());
        assertEquals(new OperationsSnapshot.Metrics(7,5,2,1,0),today(app).metrics());
    }
    @Test void employeeSearchAndRoleFilteringUseStoredFactsAndOvertimeIndicators() {
        var app=seeded(); create(app);
        assertEquals("Jordan Lee",app.operations().filterEmployees("  JORDAN  ","All roles").getFirst().employee().name());
        assertEquals(4,app.operations().filterEmployees("","Cashier").size());
        assertTrue(app.operations().filterEmployees("Jordan","Stock Associate").isEmpty());
        var marcus=app.operations().filterEmployees("Marcus",null).getFirst();
        assertEquals(1,marcus.pendingApprovals()); assertEquals(0,marcus.decisionRecords());
        assertEquals(0,marcus.actualHours().orElseThrow().compareTo(new BigDecimal("39")));
    }
    @Test void staleEmployeeHoursAreWithheldButRecordedScheduleRemainsLabeledStale() {
        var app=seeded(); clock.advance(Duration.ofHours(3));
        var snapshot=open().operations();
        assertTrue(snapshot.employees().stream().allMatch(e -> e.sourceStatus()==OperationsSnapshot.SourceStatus.STALE));
        assertTrue(snapshot.employees().stream().allMatch(e -> e.scheduledHours().isEmpty() && e.actualHours().isEmpty()));
        assertTrue(today(app).stale()); assertTrue(snapshot.notice().contains("stale"));
    }
    private void replaceHours(ApplicationService app, WorkHourSummary hours) {
        var view=create(app); var position=app.manager().demo().orElseThrow().positions().getFirst();
        var candidates=new ArrayList<>(position.candidates());
        var e=candidates.getFirst().eligibility();
        candidates.set(0,new ScoringRequest(new EligibilityRequest(e.employee(),e.targetShift(),e.assignments(),hours,e.policy(),
                e.approvals(),e.verifiedThrough(),clock.instant()),Optional.empty()));
        assertEquals(RecoveryService.Code.REEVALUATED,RecoveryService.open(database(),clock,Set.of(ApplicationService.MANAGER))
                .reevaluate(ApplicationService.MANAGER,view.recovery().id(),candidates).code());
    }
    @Test void missingAuthoritativeHoursDoNotFallBackToOlderCatalogValues() {
        var app=seeded(); replaceHours(app,null);
        var employee=open().operations().filterEmployees("Jordan",null).getFirst();
        assertEquals(OperationsSnapshot.SourceStatus.MISSING,employee.sourceStatus());
        assertTrue(employee.scheduledHours().isEmpty()); assertTrue(employee.actualHours().isEmpty());
    }
    @Test void contradictoryScheduledTotalsAreFlaggedAndStaffingTotalsUnavailable() {
        var app=seeded(); var original=app.manager().demo().orElseThrow().positions().getFirst().candidates().getFirst().eligibility();
        replaceHours(app,new WorkHourSummary(original.employee().id(),original.workHours().period(),new BigDecimal("8"),new BigDecimal("4")));
        var snapshot=open().operations();
        assertEquals(OperationsSnapshot.SourceStatus.CONFLICTING,snapshot.filterEmployees("Jordan",null).getFirst().sourceStatus());
        assertFalse(today(app).available());
    }
    @Test void currentDateAndOvernightOverlapUseStoreZoneRatherThanUtc() {
        var localClock=Clock.fixed(Instant.parse("2026-10-24T01:30:00Z"),ZoneOffset.UTC);
        var app=ApplicationService.demo(database(),localClock); app.initializeDemo();
        var snapshot=app.operations();
        assertEquals(LocalDate.of(2026,10,23),snapshot.today());
        var today=snapshot.day(snapshot.today(),"Synthetic Main Store");
        var tomorrow=snapshot.day(snapshot.today().plusDays(1),"Synthetic Main Store");
        assertEquals(1,today.shifts().size());
        assertEquals(7,tomorrow.shifts().size());
        assertEquals(today.shifts().getFirst().shift().id(),tomorrow.shifts().getFirst().shift().id());
        assertTrue(DisplayText.times(today.shifts().getFirst().shift()).contains("Oct 24"));
        assertFalse(snapshot.day(snapshot.today().plusDays(30),"Synthetic Main Store").available());
    }
    @Test void unknownLocationDoesNotReportVerifiedStaffingZeros() {
        var app=seeded(); assertFalse(app.operations().day(app.operations().today(),"Unknown store").available());
    }
    @Test void explicitRenewalPreservesCompletedScenarioAndAppendsUniqueFutureRecords() throws Exception {
        var app=seeded(); var original=app.manager().demo().orElseThrow(); var view=create(app); accept(app,view);
        clock.advance(Duration.ofHours(3));
        var renewed=app.newDemoScenario("renewal-1");
        assertNotEquals(original,renewed); assertEquals(2,app.manager().scenarios().size());
        assertEquals(original,app.manager().scenarios().getFirst());
        var oldIds=original.employees().stream().map(Employee::id).toList();
        assertTrue(renewed.employees().stream().noneMatch(e -> oldIds.contains(e.id())));
        assertTrue(renewed.positions().stream().allMatch(p -> p.shift().window().start().isAfter(clock.instant())
                && p.shift().window().start().atZone(DisplayText.ZONE).getMinute()%15==0));
        var newView=create(app); accept(app,newView);
        var reopened=open();
        assertEquals(2,reopened.manager().recoveries().size());
        assertTrue(reopened.manager().recoveries().stream().allMatch(v -> v.recovery().status()==RecoveryRequest.Status.COVERED));
        assertEquals(1,reopened.employee(view.offers().getFirst().employeeId()).assignments().size());
        assertEquals(1,reopened.employee(newView.offers().getFirst().employeeId()).assignments().size());
        assertEquals(13,reopened.operations().shifts().stream().map(s -> s.shift().id()).distinct().count());
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.createStatement();var row=s.executeQuery("PRAGMA user_version")) {
            assertTrue(row.next()); assertEquals(3,row.getInt(1));
        }
    }
    @Test void sameRequestIsIdempotentAcrossReopenAndConcurrentInstances() throws Exception {
        var app=seeded(); clock.advance(Duration.ofMinutes(1)); var other=open();
        try(var executor=Executors.newFixedThreadPool(2)) {
            var a=executor.submit(() -> app.newDemoScenario("same-key"));
            var b=executor.submit(() -> other.newDemoScenario("same-key"));
            assertEquals(a.get(),b.get()); assertEquals(a.get(),open().newDemoScenario("same-key"));
        }
        assertEquals(2,open().manager().scenarios().size());
    }
    @Test void differentConcurrentRequestsRespectCooldownAndDoNotCreateDuplicateScenarios() throws Exception {
        var app=seeded(); clock.advance(Duration.ofMinutes(1)); var other=open();
        try(var executor=Executors.newFixedThreadPool(2)) {
            var results=executor.invokeAll(List.<Callable<Boolean>>of(
                    () -> { try { app.newDemoScenario("a"); return true; } catch(IllegalStateException e) { return false; } },
                    () -> { try { other.newDemoScenario("b"); return true; } catch(IllegalStateException e) { return false; } }));
            assertEquals(1,results.stream().filter(f -> {try{return f.get();}catch(Exception e){throw new AssertionError(e);}}).count());
        }
        assertEquals(2,open().manager().scenarios().size());
    }
    @Test void cooldownAndTotalCapPreserveAllExistingRecordsAndAllowIdempotentRetries() {
        var app=seeded(); assertThrows(IllegalStateException.class,() -> app.newDemoScenario("too-soon"));
        for(int i=1;i<DemoCatalogStore.MAX_SCENARIOS;i++) {
            clock.advance(Duration.ofMinutes(1)); app.newDemoScenario("key-"+i);
        }
        clock.advance(Duration.ofMinutes(1));
        assertThrows(IllegalStateException.class,() -> app.newDemoScenario("over-cap"));
        assertEquals(20,open().manager().scenarios().size());
        assertEquals(app.manager().demo().orElseThrow(),open().newDemoScenario("key-19"));
        assertThrows(IllegalArgumentException.class,() -> app.newDemoScenario(" "));
    }
    @Test void startupAndOrdinaryReadsDoNotMigrateOrRenewTheLegacyCatalog() throws Exception {
        var app=seeded(); String before;
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.createStatement();var row=s.executeQuery("SELECT payload FROM application_demo_catalog")) {
            assertTrue(row.next()); before=row.getString(1);
        }
        clock.advance(Duration.ofDays(1)); open().operations(); open().initializeDemo();
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.createStatement();var row=s.executeQuery("SELECT payload FROM application_demo_catalog")) {
            assertTrue(row.next()); assertEquals(before,row.getString(1));
        }
    }
    @Test void unknownCatalogVersionFailsWithoutOverwritingPayload() throws Exception {
        seeded(); String bad="{\"version\":99}";
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.prepareStatement("UPDATE application_demo_catalog SET payload=?")) {
            s.setString(1,bad); s.executeUpdate();
        }
        assertThrows(PersistenceException.class,() -> open().newDemoScenario("no-reset"));
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.createStatement();var row=s.executeQuery("SELECT payload FROM application_demo_catalog")) {
            assertTrue(row.next()); assertEquals(bad,row.getString(1));
        }
    }
    @Test void failedCatalogMigrationRollsBackAndPreservesCompletedRecovery() throws Exception {
        var app=seeded(); var original=app.manager().demo().orElseThrow(); var view=create(app); accept(app,view);
        clock.advance(Duration.ofMinutes(1));
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+database());var s=c.createStatement()) {
            s.execute("CREATE TRIGGER reject_catalog_update BEFORE UPDATE ON application_demo_catalog BEGIN SELECT RAISE(ABORT,'synthetic failure'); END");
        }
        assertThrows(PersistenceException.class,() -> app.newDemoScenario("failed-migration"));
        var reopened=open();
        assertEquals(List.of(original),reopened.manager().scenarios());
        assertEquals(RecoveryRequest.Status.COVERED,reopened.manager().recoveries().getFirst().recovery().status());
        assertEquals(1,reopened.employee(view.offers().getFirst().employeeId()).assignments().size());
    }
}
