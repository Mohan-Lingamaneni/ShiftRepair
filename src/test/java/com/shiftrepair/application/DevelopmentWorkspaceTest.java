package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.time.*;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DevelopmentWorkspaceTest {
    @TempDir Path directory;
    Clock clock = Clock.fixed(Instant.parse("2026-10-23T14:00:00Z"), ZoneOffset.UTC);
    @ParameterizedTest @ValueSource(strings={"2026-10-26T04:59:59Z", "2026-10-27T04:59:59Z", "2026-11-01T06:59:59Z", "2027-03-14T07:59:59Z", "2027-01-01T06:00:00Z"})
    void presentationWorksAcrossDatesAndRestart(String instant) throws Exception {
        clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        var opened = open(); var local = opened.service().local(); var shift = sarah(local);
        try (var context = new ApplicationContext()) {
            context.service = opened.service(); context.selectDevelopmentScenario();
            assertEquals(shift.window().start().atZone(DisplayText.ZONE).toLocalDate(), context.dashboardDate);
            assertEquals(context.dashboardDate, context.scheduleDate);
            assertEquals(shift.id(), context.scheduleShiftId);
            assertEquals(shift.locationId(), context.location);
        }
        assertFalse(shift.window().start().isBefore(clock.instant().plus(Duration.ofHours(3))));
        var originalHours = local.records().hours();
        local.reportCallout(shift, "Presentation callout");
        var preview = local.preview(shift.id());
        for (var candidate : preview) assertEquals(switch(candidate.employeeId()) {
            case "r1-jordan", "r1-avery" -> EligibilityResult.Status.ELIGIBLE;
            case "r1-marcus" -> EligibilityResult.Status.REQUIRES_APPROVAL;
            default -> EligibilityResult.Status.INELIGIBLE;
        }, candidate.eligibility().status());
        assertTrue(local.manager().recoveries().stream().noneMatch(r -> r.recovery().shift().id().equals(shift.id())));
        assertTrue(local.employee("r1-jordan").offers().isEmpty());
        var created = local.create(shift.id()).recovery().orElseThrow();
        assertEquals(Set.of("r1-jordan", "r1-avery"), created.offers().stream().map(RecoveryView.Offer::employeeId).collect(java.util.stream.Collectors.toSet()));
        for (var offer : created.offers()) assertEquals(
                OfferResponseWindowPolicy.deadline(clock.instant(), shift.window().start()), offer.expiresAt());
        var winner = created.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        clock = Clock.offset(clock, Duration.ofMinutes(3));
        var running = ApplicationService.development(opened.database(), clock);
        assertEquals(RecoveryService.Code.ACCEPTED, running.respond("r1-jordan", winner.id(), true).code());
        var restarted = open().service();
        var saved = restarted.manager().recoveries().stream().filter(r -> r.recovery().id().equals(created.recovery().id())).findFirst().orElseThrow();
        assertEquals(RecoveryRequest.Status.COVERED, saved.recovery().status());
        assertEquals(ShiftOffer.Status.CLOSED, saved.offers().stream().filter(o -> o.employeeId().equals("r1-avery")).findFirst().orElseThrow().status());
        var day = restarted.operations().day(shift.window().start().atZone(DisplayText.ZONE).toLocalDate(), shift.locationId());
        var row = day.shifts().stream().filter(s -> s.shift().id().equals(shift.id())).findFirst().orElseThrow();
        assertEquals(OperationsSnapshot.Coverage.COVERED, row.coverage());
        assertEquals(Optional.of("r1-jordan"), row.shift().assignedEmployeeId());
        assertEquals(originalHours, restarted.local().records().hours());
        byte[] previous = Files.readAllBytes(opened.database());
        var second = DevelopmentWorkspace.open(workspace(), Clock.offset(clock, Duration.ofDays(1)), true);
        assertNotEquals(opened.database(), second.database());
        assertArrayEquals(previous, Files.readAllBytes(opened.database()));
        assertEquals(Optional.of("r1-sarah"), sarah(second.service().local()).assignedEmployeeId());
    }

    @Test void normalStartupDoesNotSelectASampleDate() {
        try (var context = new ApplicationContext()) {
            context.service = new ApplicationService(directory.resolve("normal-date.db"), clock);
            context.selectDevelopmentScenario();
            assertNull(context.dashboardDate); assertNull(context.scheduleDate); assertNull(context.location);
        }
    }
    Path workspace() { return directory.resolve("development"); }
    DevelopmentWorkspace.Opened open() { return DevelopmentWorkspace.open(workspace(), clock, false); }
    @Test void twoManualRecoverySessionsUseSeparateDatabasesAndRetainEarlierResults() throws Exception {
        var first = open(); var oldClock = clock;
        var firstView = callout(first.service().local()).recovery().orElseThrow();
        var firstOffer = firstView.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        assertEquals(RecoveryService.Code.ACCEPTED, first.service().respond("r1-jordan", firstOffer.id(), true).code());
        var before = first.service().local().records(); byte[] bytes = Files.readAllBytes(first.database());
        clock = Clock.offset(clock, Duration.ofDays(1));
        var second = DevelopmentWorkspace.open(workspace(), clock, true);
        assertNotEquals(first.database(), second.database()); assertArrayEquals(bytes, Files.readAllBytes(first.database()));
        var local = second.service().local();
        assertEquals(Optional.of("r1-sarah"), sarah(local).assignedEmployeeId());
        assertTrue(local.records().callouts().stream().noneMatch(c -> c.originalShift().id().equals("r1-shift-sarah")));
        var secondView = callout(local).recovery().orElseThrow();
        assertEquals(2, secondView.offers().size());
        var secondOffer = secondView.offers().stream().filter(o -> o.employeeId().equals("r1-avery")).findFirst().orElseThrow();
        assertEquals(RecoveryService.Code.ACCEPTED, second.service().respond("r1-avery", secondOffer.id(), true).code());
        var restarted = open().service(); assertEquals(Optional.of("r1-avery"), sarah(restarted.local()).assignedEmployeeId());
        assertEquals(before, ApplicationService.development(first.database(), oldClock).local().records());
        assertEquals(Optional.of("r1-jordan"), sarah(ApplicationService.development(first.database(), oldClock).local()).assignedEmployeeId());
    }
    Shift sarah(OperationalService local) { return local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow(); }
    RecoveryService.Result callout(OperationalService local) {
        local.reportCallout(sarah(local), "Synthetic manual test"); return local.create("r1-shift-sarah");
    }
    @Test void populatedOperationalWorkspaceHasFamiliarNamesAndUntouchedScenario() {
        var app = open().service(); var local = app.local();
        assertTrue(app.developmentMode()); assertFalse(app.demoMode());
        assertEquals(Set.of("Jordan Lee", "Priya Patel", "Sarah Martinez", "Marcus Johnson", "Emily Chen", "Avery Thompson", "Noah Williams",
                        "Maya Brooks", "Luis Rivera", "Taylor Morgan", "Casey Nguyen"),
                local.records().employees().stream().map(Employee::name).collect(java.util.stream.Collectors.toSet()));
        assertEquals(11, local.shifts().size()); assertEquals(11, local.records().hours().size());
        assertEquals(Optional.of("r1-sarah"), sarah(local).assignedEmployeeId());
        assertEquals(1, app.manager().recoveries().size());
        assertEquals(RecoveryRequest.Status.COVERED, app.manager().recoveries().getFirst().recovery().status());
        assertTrue(app.operations().notice().contains("synthetic"));
        assertTrue(app.employee("r1-jordan").offers().isEmpty());
    }
    @Test void schedulesQualificationsAndSnapshotsAreConsistent() {
        var local = open().service().local(); var data = local.records();
        for (var employee : data.employees()) {
            var shifts = local.shifts().stream().filter(s -> s.assignedEmployeeId().equals(Optional.of(employee.id()))).toList();
            assertDoesNotThrow(() -> new EmployeeSchedule(employee.id(), shifts));
            for (var shift : shifts) {
                assertTrue(employee.availability().covers(shift.window()));
                assertTrue(employee.qualifications().stream().map(EmployeeQualification::qualification).toList().containsAll(shift.requiredQualifications()));
                assertTrue(data.settings().period(clock.instant()).contains(shift.window()));
            }
        }
        for (var hours : data.hours()) {
            assertEquals(clock.instant(), hours.through()); assertEquals(clock.instant(), hours.recordedAt());
            assertTrue(hours.actual().signum() >= 0);
            assertTrue(hours.actual().compareTo(BigDecimal.valueOf(Duration.between(hours.period().start(), hours.through()).toHours())) <= 0);
        }
    }
    @Test void exactExpectedEligibilityAndRealSimultaneousOffers() {
        var local = open().service().local();
        local.reportCallout(sarah(local), "Synthetic callout");
        var candidates = local.preview("r1-shift-sarah");
        assertEquals(10, candidates.size());
        for (var c : candidates) assertEquals(switch (c.employeeId()) {
            case "r1-jordan", "r1-avery" -> EligibilityResult.Status.ELIGIBLE;
            case "r1-marcus" -> EligibilityResult.Status.REQUIRES_APPROVAL;
            default -> EligibilityResult.Status.INELIGIBLE;
        }, c.eligibility().status(), c.employeeId() + " " + c.eligibility());
        assertEquals(1, local.manager().recoveries().size(), "Preview does not reserve Sarah's shift");
        var result = local.create("r1-shift-sarah"); assertEquals(RecoveryService.Code.CREATED, result.code());
        assertEquals(Set.of("r1-jordan", "r1-avery"), result.recovery().orElseThrow().offers().stream().map(RecoveryView.Offer::employeeId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1, local.employee("r1-jordan").offers().size());
        assertTrue(local.employee("r1-marcus").offers().isEmpty());
    }
    @Test void newEmployeesHaveDistinctRolesAvailabilityShiftsAndCheckedHours() {
        var data = open().service().local().records();
        var expected = Map.of(
                "maya", Set.of(new Qualification(Qualification.Type.ROLE, "Barista"), new Qualification(Qualification.Type.SKILL, "Register")),
                "luis", Set.of(new Qualification(Qualification.Type.ROLE, "Shift Lead"), new Qualification(Qualification.Type.SKILL, "Team coordination")),
                "taylor", Set.of(new Qualification(Qualification.Type.ROLE, "Stock Associate"), new Qualification(Qualification.Type.SKILL, "Inventory")),
                "casey", Set.of(new Qualification(Qualification.Type.ROLE, "Cashier"), new Qualification(Qualification.Type.SKILL, "Register")));
        for (var entry : expected.entrySet()) {
            var id = "r1-" + entry.getKey();
            var employee = data.employees().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
            assertEquals(Employee.EmploymentStatus.ACTIVE, employee.status());
            assertEquals(entry.getValue(), employee.qualifications().stream().map(EmployeeQualification::qualification)
                    .collect(java.util.stream.Collectors.toSet()));
            var own = data.shifts().stream().filter(s -> s.id().equals("r1-shift-" + entry.getKey())).findFirst().orElseThrow();
            assertEquals(Optional.of(id), own.assignedEmployeeId());
            assertTrue(employee.availability().covers(own.window()));
            assertEquals(1, data.hours().stream().filter(h -> h.employeeId().equals(id)).count());
            assertEquals(clock.instant(), data.hours().stream().filter(h -> h.employeeId().equals(id)).findFirst().orElseThrow().through());
        }
        assertEquals(2, data.employees().stream().filter(e -> e.id().equals("r1-maya")).findFirst().orElseThrow().availability().windows().size());
        assertEquals(2, data.employees().stream().filter(e -> e.id().equals("r1-luis")).findFirst().orElseThrow().availability().windows().size());
        assertEquals(1, data.employees().stream().filter(e -> e.id().equals("r1-taylor")).findFirst().orElseThrow().availability().windows().size());
        assertEquals(2, data.employees().stream().filter(e -> e.id().equals("r1-casey")).findFirst().orElseThrow().availability().windows().size());
    }
    @Test void eachFreshShiftHasTheExpectedRealEligibilityMatrix() {
        var eligible = Map.ofEntries(
                Map.entry("sarah", Set.of("r1-jordan", "r1-avery")),
                Map.entry("jordan", Set.of("r1-casey")), Map.entry("priya", Set.of("r1-maya")),
                Map.entry("marcus", Set.of("r1-luis")), Map.entry("avery", Set.<String>of()),
                Map.entry("noah", Set.<String>of()), Map.entry("maya", Set.<String>of()),
                Map.entry("luis", Set.<String>of()), Map.entry("taylor", Set.of("r1-emily", "r1-noah")),
                Map.entry("casey", Set.<String>of()));
        for (var entry : eligible.entrySet()) {
            var opened = DevelopmentWorkspace.open(directory.resolve("matrix-" + entry.getKey()), clock, false);
            var app = opened.service();
            var local = app.local();
            var shift = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-" + entry.getKey())).findFirst().orElseThrow();
            local.reportCallout(shift, "Synthetic role coverage check");
            var preview = local.preview(shift.id());
            assertEquals(10, preview.size(), entry.getKey());
            assertEquals(entry.getValue(), preview.stream().filter(c -> c.eligibility().status() == EligibilityResult.Status.ELIGIBLE)
                    .map(ScoringResult::employeeId).collect(java.util.stream.Collectors.toSet()), entry.getKey());
            assertEquals(entry.getKey().equals("sarah") ? Set.of("r1-marcus") : Set.<String>of(),
                    preview.stream().filter(c -> c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL)
                            .map(ScoringResult::employeeId).collect(java.util.stream.Collectors.toSet()), entry.getKey());
            assertTrue(preview.stream().filter(c -> c.eligibility().status() != EligibilityResult.Status.INELIGIBLE)
                    .allMatch(c -> c.overallScore().isPresent()), entry.getKey());
            assertEquals(1, app.manager().recoveries().size(), "Preview must not broadcast for " + entry.getKey());
            var created = local.create(shift.id()).recovery().orElseThrow();
            assertEquals(entry.getValue(), created.offers().stream().map(RecoveryView.Offer::employeeId)
                    .collect(java.util.stream.Collectors.toSet()), entry.getKey() + " broadcast recipients");
            if (created.offers().isEmpty()) {
                var closed = local.closeUnfilled(created.recovery().id(), "No qualified replacement available").recovery().orElseThrow();
                assertEquals(RecoveryRequest.Status.CLOSED_UNFILLED, closed.recovery().status(), entry.getKey());
                assertTrue(closed.assignment().isEmpty(), entry.getKey());
            } else {
                var winner = created.offers().getFirst();
                assertEquals(RecoveryService.Code.ACCEPTED, local.respond(winner.employeeId(), winner.id(), true).code(), entry.getKey());
                var covered = app.manager().recoveries().stream().filter(v -> v.recovery().id().equals(created.recovery().id())).findFirst().orElseThrow();
                assertEquals(RecoveryRequest.Status.COVERED, covered.recovery().status(), entry.getKey());
                assertEquals(1, covered.offers().stream().filter(o -> o.status() == ShiftOffer.Status.ACCEPTED).count(), entry.getKey());
                assertTrue(covered.offers().stream().filter(o -> !o.id().equals(winner.id()))
                        .noneMatch(o -> o.status() == ShiftOffer.Status.PENDING), entry.getKey());
            }
            var reopened = ApplicationService.development(opened.database(), clock).manager().recoveries().stream()
                    .filter(v -> v.recovery().id().equals(created.recovery().id())).findFirst().orElseThrow();
            assertEquals(created.offers().isEmpty() ? RecoveryRequest.Status.CLOSED_UNFILLED : RecoveryRequest.Status.COVERED,
                    reopened.recovery().status(), entry.getKey() + " restart state");
        }
        var emily = open().service().manager().recoveries().getFirst();
        assertEquals("r1-shift-emily", emily.recovery().shift().id());
        assertEquals(Set.of("r1-noah"), emily.offers().stream().map(RecoveryView.Offer::employeeId)
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals(ShiftOffer.Status.ACCEPTED, emily.offers().getFirst().status());
    }
    @Test void baristaAndStockRecoveriesRequireManagerCreationAndPersistAcrossRestart() {
        for (var scenario : Map.of("priya", Set.of("r1-maya"), "taylor", Set.of("r1-emily", "r1-noah")).entrySet()) {
            var opened = DevelopmentWorkspace.open(directory.resolve("broadcast-" + scenario.getKey()), clock, false);
            var local = opened.service().local();
            var shift = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-" + scenario.getKey())).findFirst().orElseThrow();
            local.reportCallout(shift, "Synthetic role test");
            assertEquals(1, opened.service().manager().recoveries().size());
            assertEquals(scenario.getValue(), local.preview(shift.id()).stream()
                    .filter(c -> c.eligibility().isEligible()).map(ScoringResult::employeeId)
                    .collect(java.util.stream.Collectors.toSet()));
            assertEquals(1, opened.service().manager().recoveries().size(), "Candidate preview must send nothing");
            var created = local.create(shift.id()).recovery().orElseThrow();
            assertEquals(scenario.getValue(), created.offers().stream().map(RecoveryView.Offer::employeeId)
                    .collect(java.util.stream.Collectors.toSet()));
            assertEquals(scenario.getValue(), ApplicationService.development(opened.database(), clock).manager().recoveries().stream()
                    .filter(v -> v.recovery().id().equals(created.recovery().id())).findFirst().orElseThrow().offers().stream()
                    .map(RecoveryView.Offer::employeeId).collect(java.util.stream.Collectors.toSet()));
        }
    }
    @Test void newStockRecoveryClosesCompetingOfferAfterFirstAcceptance() {
        var opened = open(); var local = opened.service().local();
        var shift = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-taylor")).findFirst().orElseThrow();
        local.reportCallout(shift, "Synthetic stock callout");
        var recovery = local.create(shift.id()).recovery().orElseThrow();
        var noah = recovery.offers().stream().filter(o -> o.employeeId().equals("r1-noah")).findFirst().orElseThrow();
        var emily = recovery.offers().stream().filter(o -> o.employeeId().equals("r1-emily")).findFirst().orElseThrow();
        assertEquals(RecoveryService.Code.ACCEPTED, local.respond("r1-noah", noah.id(), true).code());
        var restarted = ApplicationService.development(opened.database(), clock);
        var saved = restarted.manager().recoveries().stream().filter(v -> v.recovery().id().equals(recovery.recovery().id())).findFirst().orElseThrow();
        assertEquals(RecoveryRequest.Status.COVERED, saved.recovery().status());
        assertEquals(ShiftOffer.Status.CLOSED, saved.offers().stream().filter(o -> o.id().equals(emily.id())).findFirst().orElseThrow().status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, restarted.respond("r1-emily", emily.id(), true).code());
        assertEquals(Optional.of("r1-noah"), restarted.local().shifts().stream().filter(s -> s.id().equals(shift.id()))
                .findFirst().orElseThrow().assignedEmployeeId());
    }
    @Test void newStockRecoveryCanBeManuallyCoveredAfterBothOffersDecline() {
        var opened = open(); var local = opened.service().local();
        var shift = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-taylor")).findFirst().orElseThrow();
        local.reportCallout(shift, "Synthetic stock callout");
        var recovery = local.create(shift.id()).recovery().orElseThrow();
        for (var offer : recovery.offers()) assertEquals(RecoveryService.Code.DECLINED,
                local.respond(offer.employeeId(), offer.id(), false).code());
        var result = local.manualCover(recovery.recovery().id(), "r1-emily", "Employee later agreed directly");
        assertEquals(RecoveryService.Code.MANUALLY_COVERED, result.code());
        var saved = ApplicationService.development(opened.database(), clock).manager().recoveries().stream()
                .filter(v -> v.recovery().id().equals(recovery.recovery().id())).findFirst().orElseThrow();
        assertEquals(RecoveryRequest.Status.COVERED, saved.recovery().status());
        assertEquals(Optional.of("r1-emily"), saved.recovery().replacementEmployeeId());
        assertEquals(2, saved.offers().stream().filter(o -> o.status() == ShiftOffer.Status.DECLINED).count());
        assertTrue(saved.offers().stream().noneMatch(o -> o.status() == ShiftOffer.Status.ACCEPTED));
    }
    @Test void shiftWithNoReplacementCanBeClosedUnfilledWithoutChangingHistory() {
        var opened = open(); var local = opened.service().local();
        var shift = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-avery")).findFirst().orElseThrow();
        local.reportCallout(shift, "Synthetic evening absence");
        var created = local.create(shift.id()).recovery().orElseThrow();
        assertTrue(created.offers().isEmpty());
        assertEquals(RecoveryService.Code.CLOSED_UNFILLED,
                local.closeUnfilled(created.recovery().id(), "No available overnight replacement").code());
        var reopened = ApplicationService.development(opened.database(), clock);
        var saved = reopened.manager().recoveries().stream().filter(v -> v.recovery().id().equals(created.recovery().id())).findFirst().orElseThrow();
        assertEquals(RecoveryRequest.Status.CLOSED_UNFILLED, saved.recovery().status());
        assertTrue(saved.assignment().isEmpty());
        assertEquals(Optional.of("r1-avery"), reopened.local().records().shifts().stream()
                .filter(s -> s.id().equals(shift.id())).findFirst().orElseThrow().assignedEmployeeId());
    }
    @Test void acceptanceClosesRivalAndPersistsAcrossRestart() {
        var opened = open(); var local = opened.service().local();
        var view = callout(local).recovery().orElseThrow();
        var winner = view.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        var rival = view.offers().stream().filter(o -> o.employeeId().equals("r1-avery")).findFirst().orElseThrow();
        assertEquals(RecoveryService.Code.ACCEPTED, local.respond("r1-jordan", winner.id(), true).code());
        var restarted = open(); assertEquals(opened.database(), restarted.database());
        var saved = restarted.service().manager().recoveries().stream().filter(v -> v.recovery().id().equals(view.recovery().id())).findFirst().orElseThrow();
        assertEquals(RecoveryRequest.Status.COVERED, saved.recovery().status());
        assertEquals(ShiftOffer.Status.CLOSED, saved.offers().stream().filter(o -> o.id().equals(rival.id())).findFirst().orElseThrow().status());
        assertNotEquals(RecoveryService.Code.ACCEPTED, restarted.service().local().respond("r1-avery", rival.id(), true).code());
        assertEquals(Optional.of("r1-jordan"), sarah(restarted.service().local()).assignedEmployeeId());
        assertEquals(Optional.of("r1-sarah"), restarted.service().local().records().shifts().getFirst().assignedEmployeeId());
    }
    @Test void decliningLeavesOtherOfferPending() {
        var local = open().service().local(); var view = callout(local).recovery().orElseThrow();
        var first = view.offers().getFirst();
        assertEquals(RecoveryService.Code.DECLINED, local.respond(first.employeeId(), first.id(), false).code());
        var other = view.offers().getLast();
        assertEquals(ShiftOffer.Status.PENDING, local.employee(other.employeeId()).offers().getFirst().status());
    }
    @Test void approvalRequiredCandidateGetsOfferOnlyAfterRealApproval() {
        var local = open().service().local(); var view = callout(local).recovery().orElseThrow();
        assertTrue(local.employee("r1-marcus").offers().isEmpty());
        local.recordApproval(view.recovery().id(), "r1-marcus", new BigDecimal("8"), OvertimeApproval.Decision.APPROVED, "Synthetic approval test");
        assertTrue(local.employee("r1-marcus").offers().isEmpty());
        local.reevaluateRecovery(view.recovery().id());
        var offer = local.employee("r1-marcus").offers().getFirst();
        assertEquals(RecoveryService.Code.ACCEPTED, local.respond("r1-marcus", offer.id(), true).code());
        assertEquals(Optional.of("r1-marcus"), sarah(open().service().local()).assignedEmployeeId());
    }
    @Test void reopenPreservesEditsAndDoesNotRefreshAttestations() {
        var local = open().service().local(); var employee = local.records().employees().getFirst();
        local.saveEmployee(new Employee(employee.id(), "Jordan Lee (edited)", employee.status(), employee.qualifications(), employee.availability()), employee);
        var before = local.records();
        clock = Clock.offset(clock, Duration.ofMinutes(121));
        assertEquals(before, open().service().local().records());
        var later = open().service().local(); later.reportCallout(sarah(later), "Stale source test");
        assertTrue(later.preview("r1-shift-sarah").stream().allMatch(c -> c.eligibility().status() == EligibilityResult.Status.INELIGIBLE));
    }
    @Test void newWorkspacePreservesOldDatabaseAndSelectsNewOne() throws Exception {
        var old = open(); byte[] bytes = Files.readAllBytes(old.database());
        var next = DevelopmentWorkspace.open(workspace(), clock, true);
        assertNotEquals(old.database(), next.database()); assertArrayEquals(bytes, Files.readAllBytes(old.database()));
        assertEquals(next.database(), open().database());
    }
    @Test void normalAndLegacyDatabasesStayUntouched() throws Exception {
        var normal = directory.resolve("normal.db"); new ApplicationService(normal, clock);
        var legacy = directory.resolve("legacy.db"); ApplicationService.demo(legacy, clock).initializeDemo();
        byte[] normalBytes = Files.readAllBytes(normal), legacyBytes = Files.readAllBytes(legacy);
        var dev = open();
        assertArrayEquals(normalBytes, Files.readAllBytes(normal)); assertArrayEquals(legacyBytes, Files.readAllBytes(legacy));
        assertNotEquals(normal, dev.database()); assertNotEquals(legacy, dev.database());
        assertThrows(RuntimeException.class, () -> new ApplicationService(dev.database(), clock));
        assertThrows(RuntimeException.class, () -> ApplicationService.demo(dev.database(), clock));
    }
    @ParameterizedTest @ValueSource(strings={"normal", "legacy", "empty"})
    void unidentifiedExistingDatabasesNeverSeeded(String type) throws Exception {
        Files.createDirectories(workspace()); String name = "r1-" + UUID.randomUUID() + ".db";
        var db = workspace().resolve(name);
        if (type.equals("normal")) new ApplicationService(db, clock);
        else if (type.equals("legacy")) ApplicationService.demo(db, clock).initializeDemo();
        else Files.createFile(db);
        Files.writeString(workspace().resolve("current-workspace"), name);
        byte[] before = Files.readAllBytes(db);
        assertThrows(RuntimeException.class, this::open);
        assertThrows(RuntimeException.class, () -> DevelopmentWorkspace.open(workspace(), clock, true));
        assertArrayEquals(before, Files.readAllBytes(db));
    }
    @Test void unrecognizedDirectoryNeedsExplicitNewWorkspace() throws Exception {
        Files.createDirectories(workspace()); var unknown = workspace().resolve("orphan.db"); Files.writeString(unknown, "retain");
        assertThrows(RuntimeException.class, this::open);
        DevelopmentWorkspace.open(workspace(), clock, true);
        assertEquals("retain", Files.readString(unknown));
    }
    @Test void traversalPointerRejectedEvenForFreshLaunch() throws Exception {
        Files.createDirectories(workspace()); Files.writeString(workspace().resolve("current-workspace"), "../normal.db");
        assertThrows(RuntimeException.class, this::open);
        assertThrows(RuntimeException.class, () -> DevelopmentWorkspace.open(workspace(), clock, true));
        assertEquals("../normal.db", Files.readString(workspace().resolve("current-workspace")));
    }
    @Test void unknownMarkerVersionFailsClosed() throws Exception {
        var db = open().database();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + db); var s = c.createStatement()) { s.execute("UPDATE development_workspace SET format_version=2"); }
        byte[] before = Files.readAllBytes(db); assertThrows(RuntimeException.class, this::open);
        assertArrayEquals(before, Files.readAllBytes(db));
    }
    @ParameterizedTest @ValueSource(strings={"2026-10-26T04:59:59Z", "2026-11-01T06:59:59Z", "2027-01-01T06:00:00Z"})
    void seedWorksAcrossWeekAndDstBoundaries(String instant) {
        clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        assertEquals(11, open().service().local().records().employees().size());
    }
    @Test void populatedFixtureCannotBeReapplied() {
        var app = open().service(); var before = app.local().records();
        assertThrows(IllegalStateException.class, () -> DevelopmentFixture.populate(app, clock.instant()));
        assertEquals(before, app.local().records());
    }

    @ParameterizedTest @ValueSource(strings={
            "2026-10-26T04:59:59Z", // late evening in Chicago: next local day
            "2026-10-26T06:00:00Z", // early morning: same local day
            "2026-10-26T12:59:59Z", // just before the same-day cutoff
            "2026-10-26T13:01:00Z", // after the cutoff: next local day
            "2026-11-01T06:59:59Z", // daylight-saving transition
            "2027-03-14T07:59:59Z", // spring daylight-saving transition
            "2027-01-01T06:00:00Z"  // year boundary
    })
    void freshSessionShowsAllSevenShiftsOnSarahsDateWithoutChangingOlderSessions(String instant) throws Exception {
        clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        var opened = open(); var local = opened.service().local(); var shift = sarah(local);
        var date = shift.window().start().atZone(DisplayText.ZONE).toLocalDate();
        assertFalse(shift.window().start().isBefore(clock.instant().plus(Duration.ofHours(3))));
        var day = opened.service().operations().day(date, "Main Store");
        assertEquals(7, day.shifts().size());
        assertEquals(7, day.metrics().planned());
        assertEquals(7, day.metrics().covered());
        assertEquals(7, day.shifts().stream().map(s -> s.shift().id()).distinct().count());
        assertEquals(Set.of("r1-shift-avery", "r1-shift-maya", "r1-shift-luis", "r1-shift-taylor", "r1-shift-casey"),
                opened.service().operations().day(date.plusDays(1), "Main Store")
                        .shifts().stream().map(s -> s.shift().id()).collect(java.util.stream.Collectors.toSet()));
        var selected = new ApplicationContext();
        try {
            selected.service = opened.service(); selected.selectDevelopmentScenario();
            assertEquals(date, selected.scheduleDate); assertEquals(date, selected.dashboardDate);
        } finally { selected.close(); }
        assertEquals(Optional.of("r1-sarah"), shift.assignedEmployeeId());
        assertTrue(local.records().callouts().stream().noneMatch(c -> c.originalShift().id().equals(shift.id())));
        assertEquals(11, local.records().hours().size());
        byte[] saved = Files.readAllBytes(opened.database());
        var reopened = open();
        assertEquals(opened.database(), reopened.database());
        assertArrayEquals(saved, Files.readAllBytes(opened.database()));
        assertEquals(7, reopened.service().operations().day(date, "Main Store").shifts().size());
    }

    @ParameterizedTest @ValueSource(strings={"2026-10-24T05:15:00Z", "2026-10-26T04:59:59Z", "2026-11-01T06:59:59Z"})
    void freshSessionProvidesFutureManualCalloutAndTimeForCandidateReview(String instant) {
        clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        var opened = open(); var local = opened.service().local(); var shift = sarah(local);
        assertFalse(shift.window().start().isBefore(clock.instant().plus(Duration.ofHours(3))));
        assertTrue(local.records().callouts().stream().noneMatch(c -> c.originalShift().id().equals(shift.id())));
        // Allow a realistic delay before the manager demonstrates the callout.
        var later = ApplicationService.development(opened.database(), Clock.offset(clock, Duration.ofMinutes(90)));
        var saved = later.local().reportCallout(shift, "Synthetic delayed manual callout");
        assertEquals(shift, saved.originalShift());
        assertEquals(Optional.of("r1-sarah"), later.local().records().shifts().getFirst().assignedEmployeeId());
        assertEquals(OperationsSnapshot.Coverage.UNCOVERED, later.operations().shifts().stream()
                .filter(s -> s.shift().id().equals(shift.id())).findFirst().orElseThrow().coverage());
        assertTrue(later.preview(shift.id()).stream().anyMatch(c -> c.eligibility().isEligible()));
        assertTrue(later.manager().recoveries().stream().noneMatch(r -> r.recovery().shift().id().equals(shift.id())));
        assertTrue(later.employee("r1-jordan").offers().isEmpty());
    }
}
