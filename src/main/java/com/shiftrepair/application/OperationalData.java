package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/** Local manager-maintained records; no external verification or authentication is implied. */
public record OperationalData(int version, Settings settings, List<Employee> employees, List<Shift> shifts,
                              List<Hours> hours, List<Callout> callouts, List<Edit> history,
                              List<ScheduleOvertimeDecision> scheduleDecisions) {
    public record Settings(DayOfWeek weekStarts, BigDecimal threshold, OvertimePolicy.Mode overtimeMode) {
        public Settings {
            Objects.requireNonNull(weekStarts);
            new OvertimePolicy(overtimeMode, threshold);
        }
        public TimeWindow period(Instant instant) {
            var start = instant.atZone(DisplayText.ZONE).toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(weekStarts)).atStartOfDay(DisplayText.ZONE);
            return new TimeWindow(start.toInstant(), start.plusDays(7).toInstant());
        }
        public EligibilityPolicy policy(Instant instant) {
            return policy(instant, ApplicationService.MANAGER);
        }
        public EligibilityPolicy policy(Instant instant, String managerId) {
            return new EligibilityPolicy(period(instant), new OvertimePolicy(overtimeMode, threshold),
                    Duration.ofHours(2), Duration.ofHours(1), Set.of(managerId), Map.of());
        }
    }
    public record Hours(String employeeId, TimeWindow period, BigDecimal actual, Instant through,
                        Instant recordedAt, String recordedBy) {
        public Hours {
            new WorkHourSummary(employeeId, period, BigDecimal.ZERO, actual);
            Objects.requireNonNull(through); Objects.requireNonNull(recordedAt); Objects.requireNonNull(recordedBy);
            if (through.isBefore(period.start()) || !through.isBefore(period.end()) || through.isAfter(recordedAt)
                    || recordedBy.isBlank() || actual.multiply(BigDecimal.valueOf(3600)).compareTo(OperationalService.seconds(period.start(), through)) > 0)
                throw new IllegalArgumentException("Invalid manual hours attestation");
        }
    }
    public record Callout(String id, Shift originalShift, Instant reportedAt, String managerId,
                          String reason, EligibilityPolicy policy) { }
    /** Append-only correction history. Before values retain the complete previous record. */
    public record Edit(Instant at, String action, String recordId, String before) { }
    /** Existing catalog payloads have no scheduling decisions. */
    public OperationalData(int version, Settings settings, List<Employee> employees, List<Shift> shifts,
                           List<Hours> hours, List<Callout> callouts, List<Edit> history) {
        this(version, settings, employees, shifts, hours, callouts, history, List.of());
    }
    public OperationalData {
        if (version != 1) throw new IllegalArgumentException("Unsupported operational data version");
        employees = List.copyOf(employees); shifts = List.copyOf(shifts); hours = List.copyOf(hours);
        callouts = List.copyOf(callouts); history = List.copyOf(history);
        scheduleDecisions = scheduleDecisions == null ? List.of() : List.copyOf(scheduleDecisions);
        var employeeIds = employees.stream().map(Employee::id).collect(java.util.stream.Collectors.toSet());
        var shiftIds = shifts.stream().map(Shift::id).collect(java.util.stream.Collectors.toSet());
        var savedShifts = shifts;
        if (employeeIds.size() != employees.size() || shiftIds.size() != shifts.size()
                || shifts.stream().anyMatch(s -> s.assignedEmployeeId().isEmpty() || !employeeIds.contains(s.assignedEmployeeId().orElseThrow()))
                || hours.stream().anyMatch(h -> !employeeIds.contains(h.employeeId()))
                || hours.stream().map(h -> List.of(h.employeeId(), h.period())).distinct().count() != hours.size()
                || callouts.stream().map(c -> c.originalShift().id()).distinct().count() != callouts.size()
                || callouts.stream().anyMatch(c -> !savedShifts.contains(c.originalShift()) || c.originalShift().assignedEmployeeId().isEmpty())
                || scheduleDecisions.stream().map(ScheduleOvertimeDecision::id).distinct().count() != scheduleDecisions.size()
                || scheduleDecisions.stream().anyMatch(d -> !employeeIds.contains(d.employeeId()))
                || settings == null && (!hours.isEmpty() || !shifts.isEmpty() || !scheduleDecisions.isEmpty()))
            throw new IllegalArgumentException("Operational records have invalid or duplicate references; no records were reset");
    }
    public static OperationalData empty() {
        return new OperationalData(1, null, List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
