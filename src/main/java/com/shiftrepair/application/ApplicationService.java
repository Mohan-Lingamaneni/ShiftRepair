package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.*;
import com.shiftrepair.service.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;

/** UI-facing application API. Demo identities simulate actors; they are NOT authentication. */
public final class ApplicationService {
    public static final String MANAGER = "demo-manager";
    private final RecoveryService recovery;
    private final DemoCatalogStore catalog;
    private final Clock clock;
    private final OperationalService operational;
    private final boolean developmentMode;
    public boolean developmentMode() { return developmentMode; }
    static ApplicationService development(Path database, Clock clock) { return new ApplicationService(database, clock, false, true); }

    public record ManagerSnapshot(Optional<DemoScenario> demo, List<RecoveryView> recoveries,
                                   List<RecoveryOpportunity> uncovered, List<DemoScenario> scenarios, List<Employee> operationalEmployees,
                                   List<OperationalData.Callout> callouts) {
        public ManagerSnapshot {
            recoveries = List.copyOf(recoveries); uncovered = List.copyOf(uncovered); scenarios = List.copyOf(scenarios);
            operationalEmployees = List.copyOf(operationalEmployees);
            callouts = List.copyOf(callouts);
        }
        public ManagerSnapshot(Optional<DemoScenario> demo, List<RecoveryView> recoveries, List<RecoveryOpportunity> uncovered) {
            this(demo, recoveries, uncovered, demo.stream().toList(), List.of(), List.of());
        }
        public List<Employee> employees() {
            if (!operationalEmployees.isEmpty()) return operationalEmployees;
            return scenarios.stream().sorted(Comparator.comparing(DemoScenario::initializedAt).reversed())
                    .flatMap(s -> s.employees().stream()).toList();
        }
    }
    public record EmployeeSnapshot(List<RecoveryView.Offer> offers, List<Shift> assignments,
                                   Map<String, RecoveryRequest.Status> recoveryStatuses) {
        public EmployeeSnapshot {
            offers = List.copyOf(offers);
            assignments = List.copyOf(assignments);
            recoveryStatuses = Map.copyOf(recoveryStatuses);
        }
    }

    public ApplicationService(Path database, Clock clock) { this(database, clock, false); }
    /** Explicit fixture/legacy mode, always use a separate database from operational records. */
    public static ApplicationService demo(Path database, Clock clock) { return new ApplicationService(database, clock, true); }
    private ApplicationService(Path database, Clock clock, boolean demoMode) {
        this(database, clock, demoMode, false);
    }
    private ApplicationService(Path database, Clock clock, boolean demoMode, boolean developmentMode) {
        this.developmentMode = developmentMode;
        this.clock = Objects.requireNonNull(clock);
        if (demoMode) {
            recovery = RecoveryService.open(database, clock, Set.of(MANAGER));
            catalog = new DemoCatalogStore(database);
            operational = null;
        } else {
            operational = new OperationalService(database, clock, developmentMode);
            recovery = null;
            catalog = null;
        }
    }
    static ApplicationService authenticatedManager(OperationalService service, Clock clock, boolean developmentMode) {
        return new ApplicationService(service, clock, developmentMode);
    }
    private ApplicationService(OperationalService service, Clock clock, boolean developmentMode) {
        this.operational = Objects.requireNonNull(service);
        this.clock = Objects.requireNonNull(clock);
        this.developmentMode = developmentMode;
        this.recovery = null;
        this.catalog = null;
    }

    public DemoScenario initializeDemo() { requireDemoMode(); return catalog.initialize(clock.instant()); }
    public DemoScenario newDemoScenario(String requestId) { requireDemoMode(); return catalog.createScenario(requestId, clock.instant()); }
    public OperationsSnapshot operations() {
        if (operational != null) return operational.operations();
        var scenarios = catalog.readAll();
        var data = recovery.managerData(MANAGER);
        return OperationsSnapshot.build(clock.instant(), scenarios, data);
    }

    public ManagerSnapshot manager() {
        if (operational != null) return operational.manager();
        var scenarios = catalog.readAll();
        var demo = scenarios.isEmpty() ? Optional.<DemoScenario>empty() : Optional.of(scenarios.getLast());
        var views = recovery.managerData(MANAGER).recoveries();
        var reserved = views.stream().filter(v -> v.recovery().status() != RecoveryRequest.Status.CANCELLED)
                .map(v -> v.recovery().shift().id()).collect(java.util.stream.Collectors.toSet());
        var uncovered = demo.stream().flatMap(d -> d.positions().stream())
                .filter(p -> !reserved.contains(p.shift().id()) && p.shift().window().start().isAfter(clock.instant())).toList();
        return new ManagerSnapshot(demo, views, uncovered.stream().map(p -> new RecoveryOpportunity(p.shift(), p.policy(), p.candidates(), p.config())).toList(), scenarios, List.of(), List.of());
    }

    /** Creation already broadcasts simultaneously; preview must not create offers or reserve the shift. */
    public List<ScoringResult> preview(String shiftId) {
        if (operational != null) return operational.preview(shiftId);
        var position = position(shiftId);
        var ranking = recovery.preview(MANAGER, position.shift(), position.policy(),
                position.candidates().stream().map(this::currentEvaluation).toList(), position.config());
        return java.util.stream.Stream.of(ranking.eligibleCandidates(), ranking.conditionalCandidates(), ranking.excludedCandidates())
                .flatMap(List::stream).toList();
    }

    public RecoveryService.Result create(String shiftId) {
        if (operational != null) return operational.create(shiftId);
        var position = position(shiftId);
        return recovery.create("demo-recovery-" + UUID.randomUUID(), MANAGER, position.shift(), position.policy(),
                position.candidates().stream().map(this::currentEvaluation).toList(), position.config());
    }

    private ScoringRequest currentEvaluation(ScoringRequest c) {
        var e = c.eligibility();
        // Only evaluation advances. Never fabricate a fresh source verification cutoff on navigation.
        return new ScoringRequest(new EligibilityRequest(e.employee(), e.targetShift(), e.assignments(), e.workHours(),
                e.policy(), e.approvals(), e.verifiedThrough(), clock.instant()), c.history());
    }

    private DemoScenario.Position position(String shiftId) {
        var scenarios = catalog.readAll();
        if (scenarios.isEmpty()) throw new IllegalStateException("Initialize synthetic data first");
        return scenarios.stream().flatMap(s -> s.positions().stream()).filter(p -> p.shift().id().equals(shiftId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown synthetic uncovered shift"));
    }

    public RecoveryService.Result cancel(String recoveryId) { return operational != null ? operational.cancel(recoveryId) : recovery.cancel(MANAGER, recoveryId); }
    public EmployeeSnapshot employee(String employeeId) {
        if (operational != null) return operational.employee(employeeId);
        requireDemoEmployee(employeeId);
        var offers = recovery.offersFor(employeeId);
        var owned = offers.stream().map(RecoveryView.Offer::recoveryId).collect(java.util.stream.Collectors.toSet());
        // Expose only parent statuses for this employee's offers, never another employee's candidates/inbox.
        var statuses = recovery.list(MANAGER).stream().filter(v -> owned.contains(v.recovery().id()))
                .collect(java.util.stream.Collectors.toMap(v -> v.recovery().id(), v -> v.recovery().status()));
        return new EmployeeSnapshot(offers, recovery.assignmentsFor(employeeId), statuses);
    }
    public RecoveryService.Result respond(String employeeId, String offerId, boolean accept) {
        if (operational != null) return operational.respond(employeeId, offerId, accept);
        requireDemoEmployee(employeeId);
        return accept ? recovery.accept(employeeId, offerId) : recovery.decline(employeeId, offerId);
    }
    private void requireDemoEmployee(String id) {
        if (catalog.readAll().stream().flatMap(d -> d.employees().stream()).noneMatch(e -> e.id().equals(id)))
            throw new IllegalArgumentException("Select a known synthetic employee");
    }
    public boolean demoMode() { return operational == null; }
    public OperationalService local() {
        if (operational == null) throw new UserInputException("Manual records require operational mode and a separate operational database.");
        return operational;
    }
    private void requireDemoMode() {
        if (operational != null) throw new UserInputException("Synthetic data is disabled in the operational database.");
    }}
