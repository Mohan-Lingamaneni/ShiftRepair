package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Persisted, explicitly synthetic source snapshots. Opening the app never re-verifies them. */
public record DemoScenario(int version, Instant initializedAt, List<Position> positions) {
    public record Position(Shift shift, EligibilityPolicy policy, List<ScoringRequest> candidates,
                           RecoveryConfig config) {
        public Position { candidates = List.copyOf(candidates); }
    }

    public DemoScenario {
        if (version != 1) throw new IllegalArgumentException("Unsupported demo catalog version");
        Objects.requireNonNull(initializedAt);
        positions = List.copyOf(positions);
        if (positions.isEmpty()) throw new IllegalArgumentException("Demo catalog has no positions");
    }

    public List<Employee> employees() {
        return positions.getFirst().candidates().stream().map(c -> c.eligibility().employee()).toList();
    }

    public static DemoScenario create(Instant now) {
        return create(now, "demo", false);
    }

    /** A new synthetic world with distinct stable IDs; historical employees/assignments are never reused/reset. */
    public static DemoScenario create(Instant now, String scenarioId) {
        if (scenarioId == null || scenarioId.isBlank()) throw new IllegalArgumentException("Scenario ID required");
        return create(now, "demo-" + scenarioId, true);
    }

    private static DemoScenario create(Instant now, String prefix, boolean renewed) {
        var period = new TimeWindow(now.minus(Duration.ofDays(7)), now.plus(Duration.ofDays(7)));
        var role = new Qualification(Qualification.Type.ROLE, "Cashier");
        var skill = new Qualification(Qualification.Type.SKILL, "Register");
        var policy = new EligibilityPolicy(period,
                new OvertimePolicy(OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED, new BigDecimal("40")),
                Duration.ofHours(2), Duration.ofHours(1), Set.of(ApplicationService.MANAGER), Map.of());
        var config = new RecoveryConfig(Duration.ofMinutes(5), ScoringConfig.provisionalExample());
        var positions = new ArrayList<Position>();
        for (int position = 1; position <= 2; position++) {
            var start = now.plus(Duration.ofHours(position == 1 ? 2 : 5));
            if (renewed) {
                var local = start.atZone(DisplayText.ZONE).withSecond(0).withNano(0);
                start = local.plusMinutes((15 - local.getMinute() % 15) % 15).toInstant();
            }
            var shift = new Shift(prefix + "-shift-" + position, "Synthetic Main Store",
                    new TimeWindow(start, start.plus(Duration.ofHours(2))), Set.of(role, skill), Optional.empty());
            var candidates = new ArrayList<ScoringRequest>();
            String[] ids = {"demo-jordan", "demo-priya", "demo-marcus", "demo-avery", "demo-noah"};
            if (renewed) for (int index = 0; index < ids.length; index++) ids[index] = prefix + ids[index].substring(4);
            String[] names = {"Jordan Lee", "Priya Patel", "Marcus Johnson", "Avery Thompson", "Noah Williams"};
            int[] hours = {4, 8, 39, 2, 3};
            for (int i = 0; i < ids.length; i++) {
                var stockRole = new Qualification(Qualification.Type.ROLE, "Stock Associate");
                var qualifications = i == 3 ? (renewed
                        ? Set.of(new EmployeeQualification(stockRole, Optional.empty())) : Set.<EmployeeQualification>of())
                        : Set.of(new EmployeeQualification(role, Optional.empty()),
                                 new EmployeeQualification(skill, Optional.empty()));
                var employee = new Employee(ids[i], names[i], i == 4 ? Employee.EmploymentStatus.INACTIVE
                        : Employee.EmploymentStatus.ACTIVE, qualifications, new Availability(List.of(period)));
                var scheduled = new Shift(prefix + "-scheduled-" + ids[i], "Synthetic Main Store",
                        new TimeWindow(now.plus(Duration.ofHours(9)), now.plus(Duration.ofHours(11))),
                        Set.of(renewed && i == 3 ? stockRole : role), Optional.of(ids[i]));
                var schedule = renewed && i == 4 ? List.<Shift>of() : List.of(scheduled);
                var summary = new WorkHourSummary(ids[i], period, BigDecimal.valueOf(schedule.size() * 2L), BigDecimal.valueOf(hours[i]));
                candidates.add(new ScoringRequest(new EligibilityRequest(employee, shift, schedule,
                        summary, policy, List.of(), now, now), Optional.empty()));
            }
            positions.add(new Position(shift, policy, candidates, config));
        }
        return new DemoScenario(1, now, positions);
    }
}
