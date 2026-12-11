package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.RecoveryState;
import com.shiftrepair.service.*;
import java.math.*;
import java.time.*;
import java.util.*;

/** Read-only projection of stored source facts plus committed recovery assignments, never an assignment engine. */
public record OperationsSnapshot(Instant asOf, List<ScheduleItem> shifts, List<EmployeeItem> employees,
                                 List<RecoveryView> recoveries, List<DemoScenario> scenarios,
                                 List<String> locations, boolean completeSources, String notice) {
    public enum Coverage { SCHEDULED, UNCOVERED, RECOVERING, COVERED }
    public enum SourceStatus { VERIFIED, STALE, MISSING, CONFLICTING }
    public record ScheduleItem(Shift shift, Coverage coverage, Optional<String> recoveryId) { }
    public record EmployeeItem(Employee employee, TimeWindow period, Instant verifiedThrough,
                               Optional<BigDecimal> scheduledHours, Optional<BigDecimal> actualHours,
                               SourceStatus sourceStatus, int pendingApprovals, int decisionRecords) {
        public String roles() {
            return employee.qualifications().stream().map(EmployeeQualification::qualification)
                    .filter(q -> q.type() == Qualification.Type.ROLE).map(Qualification::code).sorted()
                    .collect(java.util.stream.Collectors.joining(", "));
        }
        public String qualifications() {
            return employee.qualifications().stream().sorted(Comparator.comparing(q -> q.qualification().code()))
                    .map(q -> q.qualification().code() + q.expiresAt().map(t -> " (expires " + DisplayText.deadline(t) + ")").orElse(""))
                    .collect(java.util.stream.Collectors.joining(", "));
        }
    }
    public record Metrics(int planned, int covered, int uncovered, int active, int attention) { }
    public record Day(LocalDate date, String location, boolean available, boolean stale,
                       List<ScheduleItem> shifts, Metrics metrics) { }

    public OperationsSnapshot {
        shifts = List.copyOf(shifts); employees = List.copyOf(employees); recoveries = List.copyOf(recoveries);
        scenarios = List.copyOf(scenarios); locations = List.copyOf(locations);
    }

    public LocalDate today() { return asOf.atZone(DisplayText.ZONE).toLocalDate(); }
    public Map<String,String> names() {
        return employees.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(e -> e.employee().id(), e -> e.employee().name()));
    }
    public Day day(LocalDate date, String location) {
        Objects.requireNonNull(date);
        var window = new TimeWindow(date.atStartOfDay(DisplayText.ZONE).toInstant(), date.plusDays(1).atStartOfDay(DisplayText.ZONE).toInstant());
        var rows = shifts.stream().filter(s -> s.shift().locationId().equals(location) && s.shift().window().overlaps(window)).toList();
        boolean known = completeSources && (scenarios.isEmpty() || scenarios.stream().flatMap(s -> s.positions().stream())
                .anyMatch(p -> p.shift().locationId().equals(location) && p.policy().accountingPeriod().contains(window)));
        var scoped = recoveries.stream().filter(r -> r.recovery().shift().locationId().equals(location)
                && r.recovery().shift().window().overlaps(window)).toList();
        int covered = (int) rows.stream().filter(s -> s.shift().assignedEmployeeId().isPresent()).count();
        return new Day(date, location, known, employees.stream().anyMatch(e -> e.sourceStatus() == SourceStatus.STALE), rows,
                new Metrics(rows.size(), covered, rows.size() - covered,
                        (int)scoped.stream().filter(OperationsSnapshot::active).count(),
                        (int)scoped.stream().filter(v -> v.recovery().status() == RecoveryRequest.Status.ESCALATED).count()));
    }
    public static boolean active(RecoveryView view) {
        return view.recovery().status() == RecoveryRequest.Status.OPEN || view.recovery().status() == RecoveryRequest.Status.ESCALATED;
    }
    public List<EmployeeItem> filterEmployees(String search, String role) {
        String needle = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        return employees.stream().filter(e -> e.employee().name().toLowerCase(Locale.ROOT).contains(needle)
                && (role == null || role.equals("All roles") || e.employee().qualifications().stream()
                        .anyMatch(q -> q.qualification().type() == Qualification.Type.ROLE && q.qualification().code().equals(role)))).toList();
    }

    private record Key(String employeeId, TimeWindow period) { }
    private record Fact(Employee employee, TimeWindow period, List<Shift> schedule, WorkHourSummary hours,
                         Instant verified, Duration maxAge, long revision) { }

    public static OperationsSnapshot build(Instant now, List<DemoScenario> scenarios, RecoveryService.ManagerData data) {
        var facts = new LinkedHashMap<Key,Fact>();
        for (var scenario : scenarios) for (var p : scenario.positions()) for (var candidate : p.candidates()) {
            var e = candidate.eligibility();
            facts.putIfAbsent(new Key(e.employee().id(), e.policy().accountingPeriod()), new Fact(e.employee(),
                    e.policy().accountingPeriod(), e.assignments(), e.workHours(), e.verifiedThrough(), e.policy().maxSnapshotAge(), 0));
        }
        for (RecoveryState.SourceFacts source : data.sources()) {
            var key = new Key(source.employee().id(), source.period());
            var old = facts.get(key);
            facts.put(key, new Fact(source.employee(), source.period(), source.assignments(), source.workHours(), source.verifiedThrough(),
                    old == null ? null : old.maxAge(), source.revision()));
        }
        var latest = new LinkedHashMap<String,Fact>();
        facts.values().forEach(f -> latest.merge(f.employee().id(), f, (a,b) -> b.revision() > a.revision() ? b : a));
        var shifts = new LinkedHashMap<String,Shift>();
        boolean consistent = true;
        for (var scenario : scenarios) for (var p : scenario.positions()) consistent &= add(shifts, p.shift());
        for (var f : latest.values()) {
            if (f.schedule() == null) { consistent = false; continue; }
            for (var shift : f.schedule()) consistent &= add(shifts, shift);
        }
        for (var view : data.recoveries()) consistent &= add(shifts, view.recovery().shift());
        // Accepted assignments are authoritative overlays for their original uncovered position.
        for (var assignment : data.assignments()) {
            var original = shifts.get(assignment.id());
            if (original != null && (!original.window().equals(assignment.window())
                    || !original.locationId().equals(assignment.locationId())
                    || !original.requiredQualifications().equals(assignment.requiredQualifications()))) consistent = false;
            shifts.put(assignment.id(), assignment);
        }
        var rows = new ArrayList<ScheduleItem>();
        for (var shift : shifts.values()) {
            var recovery = data.recoveries().stream().filter(v -> v.recovery().shift().id().equals(shift.id()))
                    .max(Comparator.comparing(OperationsSnapshot::active)
                            .thenComparing(v -> v.recovery().requestedAt()).thenComparing(v -> v.recovery().id()));
            var coverage = shift.assignedEmployeeId().isPresent()
                    ? data.assignments().stream().anyMatch(a -> a.id().equals(shift.id())) ? Coverage.COVERED : Coverage.SCHEDULED
                    : recovery.filter(OperationsSnapshot::active).isPresent() ? Coverage.RECOVERING : Coverage.UNCOVERED;
            rows.add(new ScheduleItem(shift, coverage, recovery.map(v -> v.recovery().id())));
        }
        rows.sort(Comparator.comparing((ScheduleItem s) -> s.shift().window().start()).thenComparing(s -> s.shift().id()));
        var staff = latest.values().stream().map(f -> employee(now, f, data)).sorted(Comparator
                .comparing((EmployeeItem e) -> e.employee().name()).thenComparing(e -> e.employee().id())).toList();
        var locations = rows.stream().map(s -> s.shift().locationId()).distinct().sorted().toList();
        boolean complete = !scenarios.isEmpty() && consistent && latest.values().stream().allMatch(f -> f.schedule() != null)
                && staff.stream().noneMatch(e -> e.sourceStatus() == SourceStatus.CONFLICTING);
        String notice = scenarios.isEmpty() ? "Scheduling data unavailable. Initialize a synthetic demo explicitly; no company data has been imported."
                : !complete ? "Partial or conflicting source schedules. Staffing totals are unavailable; recorded rows are shown for review."
                : staff.stream().anyMatch(e -> e.sourceStatus() != SourceStatus.VERIFIED)
                ? "Stored synthetic records include stale or incomplete snapshots. Counts describe recorded positions, not verified live staffing."
                : "Synthetic snapshots only. Counts describe recorded coverage positions, not attendance or actual time worked.";
        return new OperationsSnapshot(now, rows, staff, data.recoveries(), scenarios, locations, complete, notice);
    }

    private static boolean add(Map<String,Shift> shifts, Shift shift) {
        if (shift == null) return false;
        var old = shifts.putIfAbsent(shift.id(), shift);
        return old == null || old.equals(shift);
    }
    private static EmployeeItem employee(Instant now, Fact f, RecoveryService.ManagerData data) {
        var state = SourceStatus.VERIFIED;
        Optional<BigDecimal> scheduled = Optional.empty(), actual = Optional.empty();
        if (f.hours() == null || f.schedule() == null || f.verified() == null || f.maxAge() == null) state = SourceStatus.MISSING;
        else {
            try {
                new EmployeeSchedule(f.employee().id(), f.schedule());
                var summary = f.hours();
                BigDecimal baseSeconds = f.schedule().stream().map(s -> seconds(s.window(), f.period())).reduce(BigDecimal.ZERO, BigDecimal::add);
                int scale = Math.max(12, summary.scheduledHours().scale());
                BigDecimal elapsed = durationSeconds(Duration.between(f.period().start(), f.verified()));
                if (!summary.employeeId().equals(f.employee().id()) || !summary.period().equals(f.period())
                        || f.verified().isAfter(now) || f.verified().isBefore(f.period().start()) || !f.verified().isBefore(f.period().end())
                        || baseSeconds.divide(BigDecimal.valueOf(3600), scale, RoundingMode.CEILING).compareTo(summary.scheduledHours()) != 0
                        || summary.actualWorkedHours().multiply(BigDecimal.valueOf(3600)).compareTo(elapsed) > 0)
                    state = SourceStatus.CONFLICTING;
                else if (Duration.between(f.verified(), now).compareTo(f.maxAge()) > 0) state = SourceStatus.STALE;
                else {
                    var ids = f.schedule().stream().map(Shift::id).collect(java.util.stream.Collectors.toSet());
                    var extra = data.assignments().stream().filter(s -> s.assignedEmployeeId().orElse("").equals(f.employee().id()) && !ids.contains(s.id()))
                            .map(s -> seconds(s.window(), f.period())).reduce(BigDecimal.ZERO, BigDecimal::add);
                    scheduled = Optional.of(baseSeconds.add(extra).divide(BigDecimal.valueOf(3600), scale, RoundingMode.CEILING));
                    actual = Optional.of(summary.actualWorkedHours());
                }
            } catch (IllegalArgumentException | NullPointerException e) { state = SourceStatus.CONFLICTING; }
        }
        int pending = (int)data.recoveries().stream().filter(OperationsSnapshot::active).flatMap(r -> r.candidates().stream())
                .filter(c -> c.employeeId().equals(f.employee().id()) && c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL).count();
        int decisions = (int)data.approvals().stream().filter(a -> a.employeeId().equals(f.employee().id())).count();
        return new EmployeeItem(f.employee(), f.period(), f.verified(), scheduled, actual, state, pending, decisions);
    }
    private static BigDecimal seconds(TimeWindow shift, TimeWindow period) {
        Instant start = shift.start().isAfter(period.start()) ? shift.start() : period.start();
        Instant end = shift.end().isBefore(period.end()) ? shift.end() : period.end();
        if (!start.isBefore(end)) return BigDecimal.ZERO;
        return durationSeconds(Duration.between(start, end));
    }
    private static BigDecimal durationSeconds(Duration duration) {
        return BigDecimal.valueOf(duration.getSeconds()).add(BigDecimal.valueOf(duration.getNano(), 9));
    }
}
