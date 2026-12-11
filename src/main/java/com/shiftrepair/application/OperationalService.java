package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.*;
import com.shiftrepair.service.*;
import java.math.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.function.BiFunction;

/** Local manager commands compose operational edits and the existing recovery service atomically. */
public final class OperationalService {
    private final OperationalStore store;
    private final Clock clock;
    private final boolean development;
    private final boolean authenticatedBoundary;
    private final AuthService auth;
    private final AuthService.Session session;
    private final com.shiftrepair.persistence.AccountStore.Role accountRole;
    private final String managerId;
    public OperationalService(Path path, Clock clock) { this(path, clock, false); }
    OperationalService(Path path, Clock clock, boolean development) {
        this(path, clock, development, false);
    }
    OperationalService(Path path, Clock clock, boolean development, boolean authenticatedBoundary) {
        this.store = new OperationalStore(path, development); this.clock = clock; this.development = development;
        this.authenticatedBoundary = authenticatedBoundary;
        this.auth = null; this.session = null; this.accountRole = null;
        this.managerId = ApplicationService.MANAGER;
    }
    OperationalService(Path path, Clock clock, boolean development, AuthService auth, AuthService.Session session,
                       com.shiftrepair.persistence.AccountStore.Role role) {
        this.store = new OperationalStore(path, development); this.clock = clock; this.development = development;
        this.authenticatedBoundary = true;
        this.auth = java.util.Objects.requireNonNull(auth);
        this.session = java.util.Objects.requireNonNull(session);
        this.accountRole = java.util.Objects.requireNonNull(role);
        this.managerId = role == com.shiftrepair.persistence.AccountStore.Role.MANAGER
                ? session.accountId() : ApplicationService.MANAGER;
    }
    private final class Editor {
        OperationalData.Settings settings;
        final List<Employee> employees;
        final List<Shift> shifts;
        final List<OperationalData.Hours> hours;
        final List<OperationalData.Callout> callouts;
        final List<OperationalData.Edit> history;
        final List<ScheduleOvertimeDecision> scheduleDecisions;
        Editor(OperationalData data) {
            settings = data.settings(); employees = new ArrayList<>(data.employees()); shifts = new ArrayList<>(data.shifts());
            hours = new ArrayList<>(data.hours()); callouts = new ArrayList<>(data.callouts()); history = new ArrayList<>(data.history());
            scheduleDecisions = new ArrayList<>(data.scheduleDecisions());
        }
        OperationalData freeze() { return new OperationalData(1, settings, employees, shifts, hours, callouts, history, scheduleDecisions); }
        Employee employee(String id) { return employees.stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> invalid("Choose an existing employee.")); }
        Shift shift(String id) { return shifts.stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> invalid("Choose an existing scheduled shift.")); }
        void audit(String action, String id, Object before) {
            history.add(new OperationalData.Edit(clock.instant(), action, id, before == null ? "" : before.toString()));
        }
        OperationalData.Settings requireSettings() {
            if (settings == null) throw invalid("Set the company workweek and overtime policy first.");
            return settings;
        }
        List<Shift> current(RecoveryService service) {
            var current = new LinkedHashMap<String, Shift>(); shifts.forEach(s -> current.put(s.id(), s));
            callouts.forEach(c -> current.put(c.originalShift().id(), open(c.originalShift())));
            service.managerData(managerId).assignments().forEach(s -> current.put(s.id(), s));
            return List.copyOf(current.values());
        }
        List<ScoringRequest> inputs(Shift target, EligibilityPolicy policy, RecoveryService service) {
            var scheduled = current(service);
            var original = callouts.stream().filter(c -> c.originalShift().id().equals(target.id()))
                    .map(c -> c.originalShift().assignedEmployeeId().orElseThrow()).findFirst().orElse(null);
            return employees.stream().filter(e -> !e.id().equals(original)).map(e -> {
                var assignments = scheduled.stream().filter(s -> s.assignedEmployeeId().equals(Optional.of(e.id()))).toList();
                var entry = hours.stream().filter(h -> h.employeeId().equals(e.id()) && h.period().equals(policy.accountingPeriod())).findFirst();
                WorkHourSummary summary = entry.map(h -> new WorkHourSummary(e.id(), h.period(), scheduledHours(assignments, h.period()), h.actual())).orElse(null);
                return new ScoringRequest(new EligibilityRequest(e, target, assignments, summary, policy, List.of(),
                        entry.map(OperationalData.Hours::through).orElse(null), clock.instant()), Optional.empty());
            }).toList();
        }
        void refreshActive(RecoveryService service) {
            for (var view : service.managerData(managerId).recoveries()) if (OperationsSnapshot.active(view)) {
                var callout = callouts.stream().filter(c -> c.originalShift().id().equals(view.recovery().shift().id())).findFirst().orElseThrow();
                var result = service.recheck(managerId, view.recovery().id(), inputs(view.recovery().shift(), callout.policy(), service));
                if (result.code() == RecoveryService.Code.INVALID_REQUEST) throw invalid("Updated records could not be reconciled. No changes were saved.");
            }
        }
    }
    private <T> T transaction(BiFunction<Editor, RecoveryService, T> action) {
        if (auth != null) auth.validate(session, accountRole);
        try { return store.transact(tx -> {
            if (auth != null) tx.requireAccount(session.accountId(), accountRole.name(), session.accountUpdatedAt());
            if (!development && !authenticatedBoundary && tx.accountsPresent())
                throw new SecurityException("Sign in before accessing this workspace");
            var editor = new Editor(tx.data);
            var service = new RecoveryService(clock, managerId.equals(ApplicationService.MANAGER)
                    ? Set.of(managerId) : Set.of(ApplicationService.MANAGER, managerId), tx.recoveries);
            T result = action.apply(editor, service);
            tx.data = editor.freeze();
            return result;
        }); }
        catch (PersistenceException error) {
            if (error.getCause() instanceof SecurityException denied) throw denied;
            throw error;
        }
    }
    public OperationalData records() { return transaction((e, r) -> e.freeze()); }
    public void settings(OperationalData.Settings settings) {
        Objects.requireNonNull(settings);
        transaction((e, r) -> {
            if (r.managerData(managerId).recoveries().stream().anyMatch(OperationsSnapshot::active))
                throw invalid("Finish or cancel active recoveries before changing company policy.");
            if (e.settings != null && e.settings.weekStarts() != settings.weekStarts() && !e.hours.isEmpty())
                throw invalid("The workweek cannot change after hours are recorded. Existing hour periods must stay consistent.");
            if (e.settings != null && !e.settings.equals(settings)) {
                var allAssignments = e.current(r).stream().filter(s -> s.assignedEmployeeId().isPresent()).toList();
                var future = allAssignments.stream().filter(s -> s.window().start().isAfter(clock.instant())).toList();
                for (var shift : future) {
                    var period = settings.period(shift.window().start());
                    if (!period.contains(shift.window()))
                        throw invalid("The new company workweek would split a scheduled shift. Correct the shift before changing policy.");
                    var assignments = allAssignments.stream().filter(s -> s.assignedEmployeeId().equals(shift.assignedEmployeeId())).toList();
                    if (settings.overtimeMode() != OvertimePolicy.Mode.PERMITTED
                            && scheduledHours(assignments, period).compareTo(settings.threshold()) > 0)
                        throw invalid("The new policy would leave a future schedule over its hours limit. Review and correct the schedule first.");
                }
            }
            e.audit("COMPANY_POLICY", "company", e.settings); e.settings = settings; return null;
        });
    }
    public Employee saveEmployee(Employee value, Employee expected) {
        return transaction((e, r) -> {
            var existing = e.employees.stream().filter(x -> x.id().equals(value.id())).findFirst().orElse(null);
            if (!Objects.equals(existing, expected)) throw invalid("This employee changed. Refresh before saving again.");
            if (value.qualifications().stream().map(EmployeeQualification::qualification).distinct().count() != value.qualifications().size())
                throw invalid("Enter each qualification once, with one expiry date.");
            if (value.qualifications().stream().noneMatch(q -> q.qualification().type() == Qualification.Type.ROLE))
                throw invalid("Enter at least one role for this employee.");
            for (var shift : e.current(r)) if (shift.assignedEmployeeId().equals(Optional.of(value.id())) && shift.window().end().isAfter(clock.instant()))
                validateAssignee(value, shift);
            e.audit(existing == null ? "EMPLOYEE_CREATED" : "EMPLOYEE_UPDATED", value.id(), existing);
            e.employees.removeIf(x -> x.id().equals(value.id())); e.employees.add(value); e.refreshActive(r); return value;
        });
    }
    public Shift saveShift(Shift value, Shift expected) {
        return transaction((e, r) -> {
            var assessment = assess(e, r, value, expected);
            if (assessment.requiresApproval()) throw invalid("This schedule needs explicit manager overtime approval before it can be saved.");
            persistShift(e, r, value, expected);
            return value;
        });
    }
    /** A read-only proposal; a decision is checked again against the authoritative transaction state. */
    public ScheduleAssessment assessShift(Shift value, Shift expected) {
        return transaction((e, r) -> assess(e, r, value, expected));
    }
    public record ScheduleAssessment(Shift proposed, Shift expected, String employeeName, TimeWindow period,
                                     OperationalData.Settings settings, BigDecimal plannedHours,
                                     Optional<BigDecimal> checkedProjection, BigDecimal requiredOvertimeHours,
                                     OperationalData reviewedData, RecoveryService.ManagerData reviewedRecoveries) {
        public boolean requiresApproval() {
            return settings.overtimeMode() == OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED
                    && requiredOvertimeHours.signum() > 0;
        }
    }
    public record ScheduleDecisionResult(ScheduleOvertimeDecision decision, Optional<Shift> savedShift) { }
    /** Denials are recorded without a shift; approvals and their shift are one SQLite transaction. */
    public ScheduleDecisionResult decideShift(ScheduleAssessment reviewed, ScheduleOvertimeDecision.Decision choice,
                                              BigDecimal authorizedHours, String reason) {
        Objects.requireNonNull(reviewed);
        return transaction((e, r) -> {
            if (!e.freeze().equals(reviewed.reviewedData()) || !r.managerData(managerId).equals(reviewed.reviewedRecoveries()))
                throw invalid("Staffing or company records changed while this decision was open. Review the schedule again.");
            var current = assess(e, r, reviewed.proposed(), reviewed.expected());
            if (!current.requiresApproval() || !current.period().equals(reviewed.period())
                    || current.plannedHours().compareTo(reviewed.plannedHours()) != 0)
                throw invalid("The overtime assessment changed. Review the schedule again.");
            if (choice == null || reason == null || reason.isBlank()) throw invalid("Choose a decision and enter a reason.");
            var allowance = choice == ScheduleOvertimeDecision.Decision.DENIED ? BigDecimal.ZERO : authorizedHours;
            if (allowance == null || allowance.signum() < 0)
                throw invalid("Enter a valid nonnegative overtime allowance.");
            if (choice == ScheduleOvertimeDecision.Decision.APPROVED
                    && allowance.compareTo(current.requiredOvertimeHours()) < 0)
                throw invalid("The minimum additional overtime allowance is now "
                        + current.requiredOvertimeHours().stripTrailingZeros().toPlainString()
                        + " hours. Review the updated assessment and explicitly authorize at least this amount; no shift was saved.");
            var decision = new ScheduleOvertimeDecision(UUID.randomUUID().toString(), reviewed.proposed().assignedEmployeeId().orElseThrow(),
                    reviewed.proposed(), current.period(), current.settings().weekStarts(),
                    current.settings().policy(reviewed.proposed().window().start()).overtime(), current.plannedHours(),
                    current.checkedProjection(), current.requiredOvertimeHours(), allowance, choice, managerId, clock.instant(), reason.strip());
            e.scheduleDecisions.add(decision);
            e.audit("SCHEDULE_OVERTIME_" + choice, reviewed.proposed().id(), decision);
            if (choice == ScheduleOvertimeDecision.Decision.APPROVED) {
                persistShift(e, r, reviewed.proposed(), reviewed.expected());
                return new ScheduleDecisionResult(decision, Optional.of(reviewed.proposed()));
            }
            return new ScheduleDecisionResult(decision, Optional.empty());
        });
    }
    private void persistShift(Editor e, RecoveryService r, Shift value, Shift existing) {
        e.audit(existing == null ? "SHIFT_CREATED" : "SHIFT_CORRECTED", value.id(), existing);
        e.shifts.removeIf(s -> s.id().equals(value.id())); e.shifts.add(value); e.refreshActive(r);
    }
    private ScheduleAssessment assess(Editor e, RecoveryService r, Shift value, Shift expected) {
            e.requireSettings();
            var existing = e.shifts.stream().filter(s -> s.id().equals(value.id())).findFirst().orElse(null);
            if (!Objects.equals(existing, expected)) throw invalid("This shift changed. Refresh before saving again.");
            if (e.callouts.stream().anyMatch(c -> c.originalShift().id().equals(value.id())))
                throw invalid("A called-out shift is historical. Manage its recovery instead of editing it.");
            if (existing != null && !existing.equals(value) && r.managerData(managerId).sources().stream()
                    .anyMatch(source -> source.assignments() != null && source.assignments().stream().anyMatch(s -> s.id().equals(value.id()))))
                throw invalid("This shift is already part of recorded recovery history and cannot be corrected in place.");
            if (!value.window().start().isAfter(clock.instant()) || existing != null && !existing.window().start().isAfter(clock.instant()))
                throw invalid("Only shifts that have not started may be created or corrected.");
            if (value.requiredQualifications().stream().noneMatch(q -> q.type() == Qualification.Type.ROLE)) throw invalid("Choose a required role.");
            String employeeId = value.assignedEmployeeId().orElseThrow(() -> invalid("Assign an employee to the scheduled shift."));
            var employee = e.employee(employeeId); validateAssignee(employee, value);
            var assignments = new ArrayList<>(e.current(r).stream().filter(s -> !s.id().equals(value.id())
                    && s.assignedEmployeeId().equals(Optional.of(employeeId))).toList());
            assignments.add(value);
            try { new EmployeeSchedule(employeeId, assignments); }
            catch (IllegalArgumentException error) { throw invalid("This employee already has an overlapping shift."); }
            // Planning a later workweek uses scheduled commitments only. Actual hours for
            // that week cannot yet be verified; recovery offers still use EligibilityEngine.
            var policy = e.settings.policy(value.window().start(), managerId);
            if (!policy.accountingPeriod().contains(value.window())) throw invalid("Split shifts that cross the configured workweek boundary.");
            var plannedHours = scheduledHours(assignments, policy.accountingPeriod());
            if (plannedHours.compareTo(e.settings.threshold()) > 0
                    && e.settings.overtimeMode() == OvertimePolicy.Mode.PROHIBITED)
                throw invalid("Planned shifts exceed the company hours limit under the prohibited-overtime policy.");
            Optional<BigDecimal> checkedProjection = Optional.empty();
            if (!policy.accountingPeriod().start().isAfter(clock.instant())) {
                var hourRecord = e.hours.stream().filter(h -> h.employeeId().equals(employeeId) && h.period().equals(policy.accountingPeriod())).findFirst();
                var otherAssignments = assignments.stream().filter(s -> !s.id().equals(value.id())).toList();
                var summary = hourRecord.map(h -> new WorkHourSummary(employeeId, h.period(), scheduledHours(otherAssignments, h.period()), h.actual())).orElse(null);
                var eligibility = new EligibilityEngine().evaluate(new EligibilityRequest(employee, open(value), otherAssignments, summary, policy,
                        List.of(), hourRecord.map(OperationalData.Hours::through).orElse(null), clock.instant()));
                if (eligibility.reasons().stream().anyMatch(reason -> reason.code() == EligibilityResult.Code.STALE_DATA))
                    throw invalid("Checked actual hours are now stale. Record newly verified hours, then review this shift again.");
                if (eligibility.status() == EligibilityResult.Status.INELIGIBLE)
                    throw invalid("This assignment did not pass eligibility checks. Check availability, qualifications, current workweek and recently checked actual hours before saving.");
                checkedProjection = eligibility.projectedHours();
            }
            BigDecimal required = plannedHours.subtract(e.settings.threshold()).max(BigDecimal.ZERO);
            if (checkedProjection.isPresent()) required = required.max(checkedProjection.get().subtract(e.settings.threshold()));
            required = required.max(BigDecimal.ZERO);
            if (e.settings.overtimeMode() == OvertimePolicy.Mode.PROHIBITED && required.signum() > 0)
                throw invalid("This assignment exceeds the company hours limit under the prohibited-overtime policy.");
            return new ScheduleAssessment(value, expected, employee.name(), policy.accountingPeriod(), e.settings,
                    plannedHours, checkedProjection, required, e.freeze(), r.managerData(managerId));
    }
    public void recordHours(String employeeId, TimeWindow period, BigDecimal actual, Instant through) {
        transaction((e, r) -> {
            e.employee(employeeId); var settings = e.requireSettings();
            if (!settings.period(clock.instant()).equals(period)) throw invalid("Record actual hours for the current configured workweek.");
            if (actual == null || actual.signum() < 0 || through == null || through.isBefore(period.start()) || through.isAfter(clock.instant())
                    || !through.isBefore(period.end()) || actual.multiply(BigDecimal.valueOf(3600)).compareTo(seconds(period.start(), through)) > 0)
                throw invalid("Actual hours must be nonnegative, within elapsed time, and checked through a time in this workweek that is not in the future.");
            var previous = e.hours.stream().filter(h -> h.employeeId().equals(employeeId) && h.period().equals(period)).findFirst().orElse(null);
            if (previous != null && through.isBefore(previous.through())) throw invalid("The checked-through time cannot move backwards.");
            e.audit("MANUAL_HOURS_RECORDED", employeeId, previous);
            e.hours.removeIf(h -> h.employeeId().equals(employeeId) && h.period().equals(period));
            e.hours.add(new OperationalData.Hours(employeeId, period, actual, through, clock.instant(), managerId));
            e.refreshActive(r); return null;
        });
    }
    public OperationalData.Callout reportCallout(Shift expected, String reason) {
        return transaction((e, r) -> {
            String shiftId = expected.id();
            var shift = e.shift(shiftId);
            if (reason == null || reason.isBlank()) throw invalid("Enter a short callout note.");
            if (!shift.equals(expected)) throw invalid("The assignment changed. Refresh before reporting this callout.");
            if (!shift.window().start().isAfter(clock.instant())) {
                String timing = shift.window().end().isAfter(clock.instant()) ? "already started" : "already ended";
                throw invalid("This shift has " + timing + " (scheduled start: " + DisplayText.deadline(shift.window().start())
                        + "). Report callouts before the shift starts; choose a future scheduled shift."
                        + (development ? " For a fresh sample, start a new isolated development session; earlier sessions stay saved." : ""));
            }
            if (e.callouts.stream().anyMatch(c -> c.originalShift().id().equals(shiftId))) throw invalid("This shift already has a recorded callout.");
            var policy = e.requireSettings().policy(shift.window().start(), managerId);
            if (!policy.accountingPeriod().contains(shift.window()))
                throw invalid("Split shifts that cross the configured workweek boundary before reporting a callout.");
            var callout = new OperationalData.Callout(UUID.randomUUID().toString(), shift, clock.instant(), managerId, reason.strip(), policy);
            e.callouts.add(callout); e.audit("CALLOUT_REPORTED", shiftId, shift); e.refreshActive(r); return callout;
        });
    }
    public List<Shift> shifts() { return transaction(Editor::current); }
    public OperationsSnapshot operations() {
        return transaction((e, r) -> {
            var data = r.managerData(managerId);
            var current = e.current(r);
            var rows = current.stream().map(s -> {
                var view = data.recoveries().stream().filter(v -> v.recovery().shift().id().equals(s.id())
                        && v.recovery().status() != RecoveryRequest.Status.CANCELLED).findFirst();
                var coverage = view.isPresent() && view.get().assignment().isPresent() ? OperationsSnapshot.Coverage.COVERED
                        : s.assignedEmployeeId().isPresent() ? OperationsSnapshot.Coverage.SCHEDULED
                        : view.isPresent() && OperationsSnapshot.active(view.get()) ? OperationsSnapshot.Coverage.RECOVERING : OperationsSnapshot.Coverage.UNCOVERED;
                return new OperationsSnapshot.ScheduleItem(s, coverage, view.map(v -> v.recovery().id()));
            }).toList();
            var period = e.settings == null ? new TimeWindow(clock.instant(), clock.instant().plus(Duration.ofDays(7))) : e.settings.period(clock.instant());
            var staff = e.employees.stream().map(employee -> {
                var hours = e.hours.stream().filter(h -> h.employeeId().equals(employee.id()) && h.period().equals(period)).findFirst();
                var status = hours.isEmpty() ? OperationsSnapshot.SourceStatus.MISSING
                        : hours.get().through().isAfter(clock.instant()) ? OperationsSnapshot.SourceStatus.CONFLICTING
                        : Duration.between(hours.get().through(), clock.instant()).compareTo(Duration.ofHours(2)) > 0
                        ? OperationsSnapshot.SourceStatus.STALE : OperationsSnapshot.SourceStatus.VERIFIED;
                var assignments = current.stream().filter(s -> s.assignedEmployeeId().equals(Optional.of(employee.id()))).toList();
                int approvals = (int) data.recoveries().stream().filter(OperationsSnapshot::active).flatMap(v -> v.candidates().stream())
                        .filter(c -> c.employeeId().equals(employee.id()) && c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL).count();
                return new OperationsSnapshot.EmployeeItem(employee, period, hours.map(OperationalData.Hours::through).orElse(null),
                        Optional.of(scheduledHours(assignments, period)), status == OperationsSnapshot.SourceStatus.VERIFIED
                        ? hours.map(OperationalData.Hours::actual) : Optional.empty(), status, approvals,
                        (int)data.approvals().stream().filter(a -> a.employeeId().equals(employee.id())).count());
            }).toList();
            return new OperationsSnapshot(clock.instant(), rows, staff, data.recoveries(), List.of(),
                    current.stream().map(Shift::locationId).distinct().sorted().toList(), true,
                    development ? "Development sample data. Employees, schedules and checked hours are synthetic; no employer verification."
                    : "Local manager-maintained records. Actual hours require manual checking; no employer-system synchronization.");
        });
    }
    public RecoveryService.ManagerData recoveryData() { return transaction((e, r) -> r.managerData(managerId)); }
    public List<RecoveryOpportunity> opportunities() {
        return transaction(this::opportunities);
    }
    public ApplicationService.ManagerSnapshot manager() {
        return transaction((e, r) -> new ApplicationService.ManagerSnapshot(Optional.empty(), r.managerData(managerId).recoveries(),
                opportunities(e, r), List.of(), e.employees, e.callouts));
    }
    private List<RecoveryOpportunity> opportunities(Editor e, RecoveryService r) {
        var reserved = r.managerData(managerId).recoveries().stream().filter(v -> v.recovery().status() != RecoveryRequest.Status.CANCELLED)
                .map(v -> v.recovery().shift().id()).collect(java.util.stream.Collectors.toSet());
        return e.callouts.stream().filter(c -> !reserved.contains(c.originalShift().id()) && c.originalShift().window().start().isAfter(clock.instant()))
                .map(c -> opportunity(e, r, c)).toList();
    }
    public RecoveryService.Result recordApproval(String recoveryId, String employeeId, BigDecimal overtimeHours,
                                                OvertimeApproval.Decision decision, String reason) {
        return transaction((e, r) -> {
            e.employee(employeeId);
            var view = r.managerData(managerId).recoveries().stream().filter(v -> v.recovery().id().equals(recoveryId)).findFirst()
                    .orElseThrow(() -> invalid("Choose an existing active recovery."));
            if (!OperationsSnapshot.active(view)) throw invalid("This recovery is already finished.");
            var callout = callout(e, view.recovery().shift().id());
            if (overtimeHours == null || overtimeHours.signum() <= 0 || reason == null || reason.isBlank() || decision == null)
                throw invalid("Enter a positive overtime allowance, a decision and a reason.");
            var approval = new OvertimeApproval(UUID.randomUUID().toString(), employeeId, view.recovery().shift().id(),
                    callout.policy().accountingPeriod(), overtimeHours, decision, managerId, clock.instant(), reason);
            var inputs = e.inputs(view.recovery().shift(), callout.policy(), r).stream().map(c -> {
                var input = c.eligibility();
                if (!input.employee().id().equals(employeeId)) return c;
                return new ScoringRequest(new EligibilityRequest(input.employee(), input.targetShift(), input.assignments(), input.workHours(),
                        input.policy(), List.of(approval), input.verifiedThrough(), input.evaluatedAt()), c.history());
            }).toList();
            if (inputs.stream().noneMatch(c -> c.eligibility().employee().id().equals(employeeId))) throw invalid("This employee cannot cover the callout.");
            e.audit("OVERTIME_DECISION", employeeId, approval);
            return r.recheck(managerId, recoveryId, inputs);
        });
    }
    private RecoveryOpportunity opportunity(Editor e, RecoveryService r, OperationalData.Callout c) {
        var target = open(c.originalShift());
        return new RecoveryOpportunity(target, c.policy(), e.inputs(target, c.policy(), r),
                new RecoveryConfig(Duration.ofMinutes(5), ScoringConfig.provisionalExample()));
    }
    private OperationalData.Callout callout(Editor e, String id) {
        return e.callouts.stream().filter(c -> c.originalShift().id().equals(id)).findFirst().orElseThrow(() -> invalid("Report a callout for this shift first."));
    }
    public List<ScoringResult> preview(String shiftId) {
        return transaction((e, r) -> {
            var p = opportunity(e, r, callout(e, shiftId));
            var ranking = r.preview(managerId, p.shift(), p.policy(), p.candidates(), p.config());
            return java.util.stream.Stream.of(ranking.eligibleCandidates(), ranking.conditionalCandidates(), ranking.excludedCandidates()).flatMap(List::stream).toList();
        });
    }
    public RecoveryService.Result create(String shiftId) {
        return transaction((e, r) -> {
            var p = opportunity(e, r, callout(e, shiftId));
            return r.create("recovery-" + UUID.randomUUID(), managerId, p.shift(), p.policy(), p.candidates(), p.config());
        });
    }
    private RecoveryView reviewableRecovery(RecoveryService service, String id) {
        var view = service.managerData(managerId).recoveries().stream().filter(v -> v.recovery().id().equals(id)).findFirst()
                .orElseThrow(() -> invalid("Choose an existing recovery."));
        if (!OperationsSnapshot.active(view)) throw invalid("This recovery is already finished. Its history remains available.");
        if (!view.recovery().shift().window().start().isAfter(clock.instant()))
            throw invalid("This shift has already started. Review a future shift; saved history cannot be reset.");
        return view;
    }
    /** Read-only candidate evaluation; the saved recovery and existing offers are not replaced. */
    public List<ScoringResult> previewRecovery(String id) {
        return transaction((e, r) -> {
            var view = reviewableRecovery(r, id);
            var ranking = r.preview(managerId, id, e.inputs(view.recovery().shift(), callout(e, view.recovery().shift().id()).policy(), r));
            return java.util.stream.Stream.of(ranking.eligibleCandidates(), ranking.conditionalCandidates(), ranking.excludedCandidates())
                    .flatMap(List::stream).toList();
        });
    }
    /** Explicit manager-confirmed refresh. Existing expiry, no-repeat and overtime protections still apply. */
    public RecoveryService.Result reevaluateRecovery(String id) {
        return transaction((e, r) -> {
            var view = reviewableRecovery(r, id);
            return r.reevaluate(managerId, id, e.inputs(view.recovery().shift(), callout(e, view.recovery().shift().id()).policy(), r));
        });
    }
    public RecoveryService.Result cancel(String id) { return transaction((e, r) -> r.cancel(managerId, id)); }
    public RecoveryService.Result manualCover(String recoveryId, String employeeId, String reason) {
        return transaction((e, r) -> {
            e.employee(employeeId);
            var view = r.managerData(managerId).recoveries().stream().filter(v -> v.recovery().id().equals(recoveryId)).findFirst()
                    .orElseThrow(() -> invalid("Choose an existing recovery."));
            if (!OperationsSnapshot.active(view)) throw invalid("This recovery is already finished.");
            var source = callout(e, view.recovery().shift().id());
            return r.manualCover(managerId, recoveryId, employeeId, e.inputs(view.recovery().shift(), source.policy(), r), reason);
        });
    }
    public RecoveryService.Result closeUnfilled(String recoveryId, String reason) {
        return transaction((e, r) -> r.closeUnfilled(managerId, recoveryId, reason));
    }
    public ApplicationService.EmployeeSnapshot employee(String id) {
        return transaction((e, r) -> {
            e.employee(id);
            var offers = r.offersFor(id);
            var ids = offers.stream().map(RecoveryView.Offer::recoveryId).collect(java.util.stream.Collectors.toSet());
            var statuses = r.list(managerId).stream().filter(v -> ids.contains(v.recovery().id())).collect(java.util.stream.Collectors.toMap(v -> v.recovery().id(), v -> v.recovery().status()));
            return new ApplicationService.EmployeeSnapshot(offers, e.current(r).stream().filter(s -> s.assignedEmployeeId().equals(Optional.of(id))).toList(), statuses);
        });
    }
    public RecoveryService.Result respond(String id, String offerId, boolean accept) {
        return transaction((e, r) -> { e.employee(id); return accept ? r.accept(id, offerId) : r.decline(id, offerId); });
    }
    private static void validateAssignee(Employee employee, Shift shift) {
        if (employee.status() != Employee.EmploymentStatus.ACTIVE) throw invalid("The assigned employee must be active.");
        if (!employee.availability().covers(shift.window())) throw invalid("The assigned employee must be available for the entire shift.");
        for (var required : shift.requiredQualifications()) if (employee.qualifications().stream().noneMatch(q -> q.qualification().equals(required) && q.covers(shift.window())))
            throw invalid("The assigned employee needs every required role, skill and valid certification.");
    }
    static Shift open(Shift shift) { return new Shift(shift.id(), shift.locationId(), shift.window(), shift.requiredQualifications(), Optional.empty()); }
    static BigDecimal scheduledHours(List<Shift> shifts, TimeWindow period) {
        return shifts.stream().map(s -> {
            var start = s.window().start().isAfter(period.start()) ? s.window().start() : period.start();
            var end = s.window().end().isBefore(period.end()) ? s.window().end() : period.end();
            return end.isAfter(start) ? seconds(start, end) : BigDecimal.ZERO;
        }).reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(3600), 12, RoundingMode.CEILING);
    }
    static BigDecimal seconds(Instant start, Instant end) {
        var duration = Duration.between(start, end);
        return BigDecimal.valueOf(duration.getSeconds()).add(BigDecimal.valueOf(duration.getNano(), 9));
    }
    private static UserInputException invalid(String message) { return new UserInputException(message); }
}
