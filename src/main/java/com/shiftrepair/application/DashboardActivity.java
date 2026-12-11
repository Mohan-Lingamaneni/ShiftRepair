package com.shiftrepair.application;

import com.shiftrepair.model.Shift;
import com.shiftrepair.service.RecoveryView;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Read-only presentation entries for the existing Dashboard activity list. */
public final class DashboardActivity {
    private DashboardActivity() { }
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US).withZone(DisplayText.ZONE);
    public record Entry(Instant at, String title, String context, String timestamp, String marker, String markerStyle) {
        @Override public String toString() { return title + "\n" + context + "\n" + timestamp; }
    }
    private record Item(Instant at, String shiftId, int sequence, Entry entry) { }

    public static List<Entry> recent(List<RecoveryView> recoveries, List<OperationalData.Callout> callouts,
                                      Map<String, String> names, String location) {
        var items = new ArrayList<Item>();
        var originals = new HashMap<String, String>();
        for (var callout : callouts) {
            var shift = callout.originalShift();
            if (!shift.locationId().equals(location)) continue;
            String original = shift.assignedEmployeeId().map(id -> DisplayText.employee(id, names)).orElse("Employee");
            originals.put(shift.id(), original);
            items.add(item(callout.reportedAt(), shift, -1, original + " called out", original, "!", "status-danger"));
        }
        for (var view : recoveries) {
            var shift = view.recovery().shift();
            if (!shift.locationId().equals(location)) continue;
            for (int index = 0; index < view.events().size(); index++) {
                var event = view.events().get(index);
                String title = switch (event.type()) {
                    case CREATED -> "Recovery started";
                    case CANDIDATES_EVALUATED -> "Candidates reviewed";
                    case OFFER_CREATED -> "Coverage offered";
                    case OFFER_DECLINED -> "Offer declined";
                    case OFFER_EXPIRED -> "Offer expired";
                    case OFFER_CLOSED -> "Offer withdrawn";
                    case ACCEPTANCE_REJECTED -> "Acceptance not completed";
                    case FILLED -> "Coverage confirmed";
                    case CANCELLED -> "Recovery cancelled";
                    case ESCALATED -> "Manager review needed";
                    case REOPENED -> "Recovery reopened";
                    case MANUAL_COVERAGE -> "Manager recorded coverage";
                    case CLOSED_UNFILLED -> "Recovery closed without coverage";
                };
                title += event.employeeId().map(id -> " — " + DisplayText.employee(id, names)).orElse("");
                String style = switch (event.type()) {
                    case FILLED, MANUAL_COVERAGE -> "status-success";
                    case ESCALATED, ACCEPTANCE_REJECTED -> "status-warning";
                    case CANCELLED, CLOSED_UNFILLED, OFFER_DECLINED -> "status-danger";
                    default -> "status-neutral";
                };
                String marker = switch (event.type()) {
                    case FILLED, MANUAL_COVERAGE -> "✓";
                    case ESCALATED, ACCEPTANCE_REJECTED -> "!";
                    default -> "•";
                };
                items.add(item(event.at(), shift, index, title, originals.get(shift.id()), marker, style));
            }
        }
        // The stored event order resolves equal timestamps within a recovery. Shift ID only breaks
        // otherwise indistinguishable ties; it does not claim a chronological order across shifts.
        return items.stream().sorted(Comparator.comparing(Item::at).reversed()
                        .thenComparing(Item::shiftId).thenComparing(Comparator.comparingInt(Item::sequence).reversed()))
                .limit(10).map(Item::entry).toList();
    }
    private static Item item(Instant at, Shift shift, int sequence, String title, String original, String marker, String style) {
        String context = (original == null ? "" : original + "'s ") + DisplayText.role(shift) + " shift · "
                + DisplayText.date(shift) + " · " + DisplayText.times(shift);
        return new Item(at, shift.id(), sequence, new Entry(at, title, context, TIME.format(at), marker, style));
    }
}
