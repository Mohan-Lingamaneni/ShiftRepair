package com.shiftrepair.application;

import com.shiftrepair.model.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/** Strict local-entry parsing; DST gaps/ambiguities are rejected rather than silently shifted. */
public final class ManualEntry {
    private ManualEntry() { }
    public static Instant instant(String value) {
        try {
            var local = LocalDateTime.parse(value.strip());
            var offsets = DisplayText.ZONE.getRules().getValidOffsets(local);
            if (offsets.size() != 1) throw new IllegalArgumentException();
            return local.toInstant(offsets.getFirst());
        } catch (RuntimeException error) { throw new UserInputException("Enter an unambiguous store-local date/time, for example 2026-10-23T16:00. Daylight-saving gaps and repeated times are not supported."); }
    }
    public static TimeWindow window(String start, String end) {
        var first = instant(start); var last = instant(end);
        if (!last.isAfter(first)) throw new UserInputException("The end must be after the start. For overnight work, enter the next day's end date.");
        return new TimeWindow(first, last);
    }
    public static Availability availability(String text) {
        var windows = new ArrayList<TimeWindow>();
        for (String line : text.lines().filter(s -> !s.isBlank()).toList()) {
            var fields = line.split("/", -1);
            if (fields.length != 2) throw new UserInputException("Enter each availability window as start / end, one per line.");
            windows.add(window(fields[0], fields[1]));
        }
        return new Availability(windows);
    }
    public static Set<EmployeeQualification> qualifications(String text) {
        var result = new LinkedHashSet<EmployeeQualification>();
        var codes = new HashSet<Qualification>();
        for (String line : text.lines().filter(s -> !s.isBlank()).toList()) {
            var parts = line.strip().split("\\|", -1);
            int separator = parts[0].indexOf(':');
            if (separator < 1 || parts.length > 2) throw new UserInputException("Use ROLE:Cashier, SKILL:Register or CERTIFICATION:Food safety|2027-12-31, one per line.");
            try {
                var qualification = new Qualification(Qualification.Type.valueOf(parts[0].substring(0, separator).strip().toUpperCase(Locale.ROOT)), parts[0].substring(separator + 1).strip());
                if (!codes.add(qualification)) throw new IllegalArgumentException();
                Optional<Instant> expires = parts.length == 1 ? Optional.empty() : Optional.of(LocalDate.parse(parts[1].strip()).plusDays(1).atStartOfDay(DisplayText.ZONE).toInstant());
                result.add(new EmployeeQualification(qualification, expires));
            } catch (RuntimeException error) { throw new UserInputException("Check qualification type, name, duplicate entries and optional expiry date (YYYY-MM-DD)."); }
        }
        return Set.copyOf(result);
    }
    public static String local(Instant instant) { return instant.atZone(DisplayText.ZONE).toLocalDateTime().withNano(0).toString(); }
    public static String availability(Availability value) {
        return value.windows().stream().map(w -> local(w.start()) + " / " + local(w.end())).collect(Collectors.joining("\n"));
    }
    public static String qualifications(Set<EmployeeQualification> values) {
        return values.stream().sorted(Comparator.comparing(q -> q.qualification().type() + q.qualification().code()))
                .map(q -> q.qualification().type() + ":" + q.qualification().code() + q.expiresAt()
                        .map(t -> "|" + t.minusNanos(1).atZone(DisplayText.ZONE).toLocalDate()).orElse(""))
                .collect(Collectors.joining("\n"));
    }
}
