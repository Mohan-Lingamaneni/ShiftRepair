package com.shiftrepair.model;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Immutable decision about one proposed schedule, never an approval for a recovery offer. */
public record ScheduleOvertimeDecision(String id, String employeeId, Shift proposedShift, TimeWindow period,
                                       DayOfWeek weekStarts, OvertimePolicy policy, BigDecimal scheduledHours,
                                       Optional<BigDecimal> checkedProjection, BigDecimal requiredOvertimeHours,
                                       BigDecimal authorizedOvertimeHours, Decision decision, String managerId,
                                       Instant decidedAt, String reason) {
    public enum Decision { APPROVED, DENIED }

    public ScheduleOvertimeDecision {
        id = ModelChecks.text(id, "id");
        employeeId = ModelChecks.text(employeeId, "employeeId");
        Objects.requireNonNull(proposedShift, "proposedShift");
        if (!proposedShift.assignedEmployeeId().equals(Optional.of(employeeId)))
            throw new IllegalArgumentException("Decision employee must match proposed shift");
        Objects.requireNonNull(period, "period");
        if (!period.contains(proposedShift.window())) throw new IllegalArgumentException("Decision workweek must contain proposed shift");
        Objects.requireNonNull(weekStarts, "weekStarts");
        Objects.requireNonNull(policy, "policy");
        if (policy.mode() != OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED)
            throw new IllegalArgumentException("Scheduling decision requires manager-approval policy");
        scheduledHours = ModelChecks.hours(scheduledHours, "scheduledHours");
        Objects.requireNonNull(checkedProjection, "checkedProjection");
        checkedProjection.ifPresent(value -> ModelChecks.hours(value, "checkedProjection"));
        requiredOvertimeHours = ModelChecks.hours(requiredOvertimeHours, "requiredOvertimeHours");
        if (requiredOvertimeHours.signum() <= 0) throw new IllegalArgumentException("Decision requires projected overtime");
        authorizedOvertimeHours = ModelChecks.hours(authorizedOvertimeHours, "authorizedOvertimeHours");
        Objects.requireNonNull(decision, "decision");
        if (decision == Decision.APPROVED && authorizedOvertimeHours.compareTo(requiredOvertimeHours) < 0)
            throw new IllegalArgumentException("Authorized overtime does not cover the projection");
        if (decision == Decision.DENIED && authorizedOvertimeHours.signum() != 0)
            throw new IllegalArgumentException("Denied decision cannot authorize overtime");
        managerId = ModelChecks.text(managerId, "managerId");
        Objects.requireNonNull(decidedAt, "decidedAt");
        reason = ModelChecks.text(reason, "reason");
    }
}
