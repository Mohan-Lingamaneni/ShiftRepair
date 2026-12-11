package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import com.shiftrepair.persistence.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ApplicationServiceTest {
    @TempDir Path directory;
    private final MutableClock clock = new MutableClock();
    private Path database() { return directory.resolve("application.db"); }
    private ApplicationService open() { return ApplicationService.demo(database(), clock); }
    private ApplicationService seeded() { var app = open(); app.initializeDemo(); return app; }
    private RecoveryView create(ApplicationService app) {
        var result = app.create("demo-shift-1");
        assertEquals(RecoveryService.Code.CREATED, result.code());
        return result.recovery().orElseThrow();
    }
    private RecoveryView.Offer offer(RecoveryView view, String id) {
        return view.offers().stream().filter(o -> o.employeeId().equals(id)).findFirst().orElseThrow();
    }

    @Test void firstLaunchOpensDatabaseWithoutSeedingOrCreatingRecoveries() {
        var app = open();
        assertTrue(Files.exists(database()));
        assertTrue(app.manager().demo().isEmpty());
        assertTrue(app.manager().recoveries().isEmpty());
        assertTrue(app.manager().uncovered().isEmpty());
    }
    @Test void explicitSeedSurvivesReopenWithoutDuplicatesOrFreshVerification() {
        var app = seeded();
        var initial = app.manager().demo().orElseThrow();
        clock.advance(Duration.ofMinutes(4));
        var reopened = open();
        assertEquals(initial, reopened.initializeDemo());
        assertEquals(initial, reopened.manager().demo().orElseThrow());
        assertEquals(5, initial.employees().size());
        assertEquals(2, reopened.manager().uncovered().size());
        assertTrue(reopened.manager().recoveries().isEmpty());
        assertEquals(initial.initializedAt(), initial.positions().getFirst().candidates().getFirst().eligibility().verifiedThrough());
    }
    @Test void simultaneousInitializationAcrossInstancesKeepsSingleCatalog() throws Exception {
        var a = open(); var b = open();
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(a::initializeDemo);
            var second = executor.submit(b::initializeDemo);
            assertEquals(first.get(), second.get());
        }
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement();
             var rows = s.executeQuery("SELECT COUNT(*) FROM application_demo_catalog")) {
            assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
        }
    }
    @Test void previewDoesNotCreateOffersAndSeparatesConditionalAndIneligible() {
        var app = seeded();
        var preview = app.preview("demo-shift-1");
        assertEquals(2, preview.stream().filter(c -> c.eligibility().isEligible()).count());
        assertEquals(1, preview.stream().filter(c -> c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL).count());
        assertEquals(2, preview.stream().filter(c -> c.eligibility().status() == EligibilityResult.Status.INELIGIBLE).count());
        assertTrue(app.manager().recoveries().isEmpty());
        assertTrue(app.employee("demo-jordan").offers().isEmpty());
    }
    @Test void creationBroadcastsOnlyToFullyEligibleEmployeesAndRemovesUncoveredPosition() {
        var app = seeded(); var v = create(app);
        assertEquals(2, v.offers().size());
        assertTrue(v.offers().stream().allMatch(o -> o.scoring().eligibility().isEligible()));
        assertEquals(1, v.offers().stream().map(RecoveryView.Offer::expiresAt).distinct().count());
        assertTrue(v.offers().stream().allMatch(o -> o.expiresAt().equals(
                OfferResponseWindowPolicy.deadline(o.createdAt(), o.shift().window().start()))));
        assertEquals(1, app.manager().uncovered().size());
        assertEquals(RecoveryService.Code.DUPLICATE_RECOVERY, app.create("demo-shift-1").code());
        assertEquals(2, app.manager().recoveries().getFirst().offers().size());
        assertTrue(app.employee("demo-marcus").offers().isEmpty());
    }
    @Test void sharedManagerEmployeeStateAndFirstAcceptanceCloseRivalsAndPersistAfterRestart() {
        var manager = seeded(); var v = create(manager);
        var employeeAdapter = open();
        var jordan = offer(v, "demo-jordan"); var priya = offer(v, "demo-priya");
        assertEquals(List.of(jordan), employeeAdapter.employee("demo-jordan").offers());
        assertEquals(RecoveryService.Code.ACCEPTED, employeeAdapter.respond("demo-jordan", jordan.id(), true).code());
        var updated = manager.manager().recoveries().getFirst();
        assertEquals(RecoveryRequest.Status.COVERED, updated.recovery().status());
        assertEquals(ShiftOffer.Status.CLOSED, offer(updated, "demo-priya").status());
        assertEquals(Map.of(v.recovery().id(), RecoveryRequest.Status.COVERED),
                employeeAdapter.employee("demo-priya").recoveryStatuses());
        assertEquals(RecoveryService.Code.ALREADY_FILLED, employeeAdapter.respond("demo-priya", priya.id(), true).code());
        var reopened = open();
        assertEquals(RecoveryRequest.Status.COVERED, reopened.manager().recoveries().getFirst().recovery().status());
        assertEquals(1, reopened.employee("demo-jordan").assignments().size());
        assertEquals(ShiftOffer.Status.ACCEPTED, reopened.employee("demo-jordan").offers().getFirst().status());
        reopened.initializeDemo();
        assertEquals(1, reopened.manager().recoveries().size());
    }
    @Test void cannotReadOrRespondAsUnknownActorOrUseAnotherEmployeesOffer() {
        var app = seeded(); var v = create(app);
        var jordan = offer(v, "demo-jordan");
        assertThrows(IllegalArgumentException.class, () -> app.employee("unknown"));
        assertThrows(IllegalArgumentException.class, () -> app.respond("unknown", jordan.id(), true));
        assertEquals(RecoveryService.Code.NOT_OFFERED, app.respond("demo-priya", jordan.id(), true).code());
        assertTrue(app.employee("demo-priya").offers().stream().noneMatch(o -> o.id().equals(jordan.id())));
        assertTrue(app.employee("demo-jordan").assignments().isEmpty());
    }
    @Test void expiredOfferIsExplainedAndCannotBeAcceptedAfterReopen() {
        var app = seeded(); var v = create(app);
        clock.advance(Duration.between(clock.instant(), v.offers().getFirst().expiresAt()));
        var reopened = open();
        assertEquals(ShiftOffer.Status.EXPIRED, reopened.employee("demo-jordan").offers().getFirst().status());
        assertEquals(RecoveryService.Code.OFFER_EXPIRED, reopened.respond("demo-jordan", offer(v,"demo-jordan").id(), true).code());
        assertTrue(reopened.employee("demo-jordan").assignments().isEmpty());
    }
    @Test void cancellationWithdrawsOffersAndRejectsAcceptance() {
        var app = seeded(); var v = create(app);
        assertEquals(RecoveryService.Code.CANCELLED, app.cancel(v.recovery().id()).code());
        assertEquals(ShiftOffer.Status.CLOSED, app.employee("demo-jordan").offers().getFirst().status());
        assertEquals(Map.of(v.recovery().id(), RecoveryRequest.Status.CANCELLED), app.employee("demo-jordan").recoveryStatuses());
        assertEquals(RecoveryService.Code.RECOVERY_CANCELLED, app.respond("demo-jordan",offer(v,"demo-jordan").id(),true).code());
        assertEquals(2, app.manager().uncovered().size());
    }
    @Test void declineDoesNotAssignOrPreventOtherEmployeeAcceptance() {
        var app = seeded(); var v = create(app);
        assertEquals(RecoveryService.Code.DECLINED, app.respond("demo-jordan",offer(v,"demo-jordan").id(),false).code());
        assertEquals(RecoveryService.Code.ACCEPTED, app.respond("demo-priya",offer(v,"demo-priya").id(),true).code());
        assertTrue(app.employee("demo-jordan").assignments().isEmpty());
    }
    @Test void elapsedShiftsAreNotOfferedAsUncoveredAndStaleFactsAreNotRenewed() {
        var app = seeded();
        clock.advance(Duration.ofHours(3));
        var preview = open().preview("demo-shift-2");
        assertTrue(preview.stream().allMatch(c -> c.eligibility().status() == EligibilityResult.Status.INELIGIBLE));
        assertTrue(preview.stream().anyMatch(c -> c.eligibility().reasons().stream().anyMatch(r -> r.code() == EligibilityResult.Code.STALE_DATA)));
        assertEquals(1, open().manager().uncovered().size());
        assertEquals(RecoveryService.Code.INVALID_REQUEST, app.create("demo-shift-1").code());
    }
    @Test void existingBackendRecordsWithoutCatalogDisableSeedingWithoutChangingRecords() {
        var app = seeded(); create(app);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            // Simulate a pre-integration DB: core data exists, application catalog does not.
            s.executeUpdate("DELETE FROM application_demo_catalog");
        } catch (Exception e) { throw new AssertionError(e); }
        var reopened = open();
        assertThrows(IllegalStateException.class, reopened::initializeDemo);
        assertEquals(1, reopened.manager().recoveries().size());
        assertTrue(reopened.manager().demo().isEmpty());
    }
    @Test void failedStorageOpenDoesNotResetOrOverwriteExistingFile() throws Exception {
        Files.writeString(database(), "not a sqlite database");
        assertThrows(PersistenceException.class, this::open);
        assertEquals("not a sqlite database", Files.readString(database()));
    }
    @Test void catalogVersionFailureIsReportedWithoutReset() throws Exception {
        seeded();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.executeUpdate("UPDATE application_demo_catalog SET payload='{}' WHERE id=1");
        }
        assertThrows(PersistenceException.class, () -> open().manager());
    }
    @Test void unknownShiftAndMissingInitializationGiveClearErrors() {
        var app = open();
        assertThrows(IllegalStateException.class, () -> app.create("missing"));
        app.initializeDemo();
        assertThrows(IllegalArgumentException.class, () -> app.create("missing"));
    }
    @Test void managerListingAuthorizationAndEmployeeHistoryAreEnforced() {
        var app = seeded(); var v = create(app);
        var backend = RecoveryService.open(database(), clock, Set.of(ApplicationService.MANAGER));
        assertThrows(IllegalArgumentException.class, () -> backend.list("not-manager"));
        assertThrows(IllegalArgumentException.class, () -> backend.preview("not-manager", v.recovery().shift(),
                app.manager().demo().orElseThrow().positions().getFirst().policy(), List.of(),
                app.manager().demo().orElseThrow().positions().getFirst().config()));
        assertTrue(backend.offersFor("unknown").isEmpty());
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-23T14:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
