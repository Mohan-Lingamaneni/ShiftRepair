package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.RecoveryService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Synthetic records created only in an exclusively allocated, unpublished development database. */
final class DevelopmentFixture {
    private DevelopmentFixture() { }
    static void populate(ApplicationService app, Instant now) {
        var service = app.local();
        if (!service.records().equals(OperationalData.empty())) throw new IllegalStateException("Refusing to seed existing records");
        var settings = new OperationalData.Settings(now.atZone(DisplayText.ZONE).toLocalDate().minusDays(3).getDayOfWeek(),
                new BigDecimal("40"), OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED);
        service.settings(settings);
        // Keep the original seven shifts on Sarah's date; new independent examples use the following local day.
        var sampleDay = now.atZone(DisplayText.ZONE).toLocalDate();
        if (sampleDay.atTime(11, 0).atZone(DisplayText.ZONE).toInstant().isBefore(now.plus(Duration.ofHours(3))))
            sampleDay = sampleDay.plusDays(1);
        var base = sampleDay.atTime(8, 0).atZone(DisplayText.ZONE).toInstant();
        var nextBase = sampleDay.plusDays(1).atTime(8, 0).atZone(DisplayText.ZONE).toInstant();
        var cashier = Set.of(role("Cashier"), skill("Register"));
        var barista = Set.of(role("Barista"), skill("Register"));
        var stock = Set.of(role("Stock Associate"), skill("Inventory"));
        var shifts = new ArrayList<>(List.of(
                shift("sarah", base, 3, 9, cashier), shift("jordan", base, 11, 15, cashier),
                shift("priya", base, 1, 3, barista),
                shift("marcus", base, 12, 12.5, Set.of(role("Shift Lead"))),
                shift("emily", base, 9, 12, stock), shift("avery", base, 14, 18, cashier),
                shift("noah", base, 12, 15, stock)));
        shifts.addAll(List.of(
                shift("maya", nextBase, 1, 3, barista),
                shift("luis", nextBase, 12, 12.5, Set.of(role("Shift Lead"))),
                shift("taylor", nextBase, 2, 5, stock),
                shift("casey", nextBase, 10, 12, cashier)));
        var names = Map.ofEntries(
                Map.entry("jordan", "Jordan Lee"), Map.entry("priya", "Priya Patel"),
                Map.entry("sarah", "Sarah Martinez"), Map.entry("marcus", "Marcus Johnson"),
                Map.entry("emily", "Emily Chen"), Map.entry("avery", "Avery Thompson"),
                Map.entry("noah", "Noah Williams"), Map.entry("maya", "Maya Brooks"),
                Map.entry("luis", "Luis Rivera"), Map.entry("taylor", "Taylor Morgan"),
                Map.entry("casey", "Casey Nguyen"));
        var hours = Map.ofEntries(
                Map.entry("jordan", 12), Map.entry("priya", 16), Map.entry("sarah", 12),
                Map.entry("marcus", 39), Map.entry("emily", 8), Map.entry("avery", 10),
                Map.entry("noah", 18), Map.entry("maya", 14), Map.entry("luis", 24),
                Map.entry("taylor", 12), Map.entry("casey", 20));
        for (String key : List.of("jordan", "priya", "sarah", "marcus", "emily", "avery", "noah",
                "maya", "luis", "taylor", "casey")) {
            var own = shifts.stream().filter(s -> s.assignedEmployeeId().equals(Optional.of("r1-" + key))).findFirst().orElseThrow();
            var qualifications = new HashSet<>(own.requiredQualifications());
            if (key.equals("marcus")) qualifications.addAll(cashier);
            if (key.equals("luis")) qualifications.add(skill("Team coordination"));
            var windows = new ArrayList<TimeWindow>();
            windows.add(own.window());
            if (Set.of("jordan", "priya", "marcus", "emily", "avery").contains(key)) windows.add(shifts.getFirst().window());
            if (key.equals("noah")) windows.add(shifts.get(4).window());
            if (key.equals("emily") || key.equals("noah")) windows.add(shifts.get(9).window());
            if (key.equals("maya")) windows.add(shifts.get(2).window());
            if (key.equals("luis")) windows.add(shifts.get(3).window());
            if (key.equals("casey")) windows.add(shifts.get(1).window());
            service.saveEmployee(new Employee("r1-" + key, names.get(key), Employee.EmploymentStatus.ACTIVE,
                    qualifications.stream().map(q -> new EmployeeQualification(q, Optional.empty())).collect(java.util.stream.Collectors.toSet()),
                    new Availability(windows)), null);
            service.recordHours("r1-" + key, settings.period(now), BigDecimal.valueOf(hours.get(key)), now);
        }
        shifts.forEach(s -> service.saveShift(s, null));
        // A separate completed, genuine stock recovery supplies history; Sarah's scenario remains untouched.
        service.reportCallout(shifts.get(4), "Synthetic stock coverage example");
        var created = service.create(shifts.get(4).id());
        var offer = created.recovery().orElseThrow().offers().stream().filter(o -> o.employeeId().equals("r1-noah")).findFirst().orElseThrow();
        if (service.respond("r1-noah", offer.id(), true).code() != RecoveryService.Code.ACCEPTED)
            throw new IllegalStateException("Development stock coverage did not complete");
    }
    private static Qualification role(String value) { return new Qualification(Qualification.Type.ROLE, value); }
    private static Qualification skill(String value) { return new Qualification(Qualification.Type.SKILL, value); }
    private static Shift shift(String key, Instant base, double start, double end, Set<Qualification> required) {
        return new Shift("r1-shift-" + key, "Main Store", new TimeWindow(base.plusSeconds((long)(start * 3600)),
                base.plusSeconds((long)(end * 3600))), required, Optional.of("r1-" + key));
    }
}
