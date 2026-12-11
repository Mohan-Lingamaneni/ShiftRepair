package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.service.RecoveryView;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DashboardActivityTest {
    private final Instant now = Instant.parse("2026-10-23T14:00:00Z");
    private final Map<String,String> names = Map.of("owner", "Sarah Martinez", "replacement", "Jordan Lee");
    private Shift shift(String id, String location, boolean assigned) {
        return new Shift(id, location, new TimeWindow(now.plusSeconds(10800), now.plusSeconds(32400)),
                Set.of(new Qualification(Qualification.Type.ROLE, "Cashier")), assigned ? Optional.of("owner") : Optional.empty());
    }
    private OperationalData.Callout callout(String id, String location) {
        return new OperationalData.Callout("private-callout-id", shift(id, location, true), now, ApplicationService.MANAGER,
                "Private note must not enter activity", DemoScenario.create(now).positions().getFirst().policy());
    }
    private RecoveryView recovery(String id, String location, List<RecoveryView.Event> events) {
        return new RecoveryView(new RecoveryRequest("private-recovery-id-" + id, shift(id, location, false), ApplicationService.MANAGER,
                now, RecoveryRequest.Status.OPEN, Optional.empty()), List.of(), List.of(), events, Optional.empty());
    }
    private RecoveryView.Event event(RecoveryView.EventType type, Instant at, Optional<String> employee) {
        return new RecoveryView.Event(type, at, employee, Optional.of("private-offer-id"), "RAW_BACKEND_REASON");
    }
    @Test void calloutAppearsBeforeRecoveryCreationWithoutPrivateNotesOrIdentifiers() {
        var rows = DashboardActivity.recent(List.of(), List.of(callout("private-shift-id", "Main Store")), names, "Main Store");
        assertEquals(1, rows.size()); assertEquals("Sarah Martinez called out", rows.getFirst().title());
        assertTrue(rows.getFirst().context().contains("Sarah Martinez's Cashier shift"));
        assertTrue(rows.getFirst().context().contains(DisplayText.date(shift("private-shift-id", "Main Store", true))));
        assertTrue(rows.getFirst().context().contains(DisplayText.times(shift("private-shift-id", "Main Store", true))));
        assertFalse(rows.getFirst().toString().contains("Private note")); assertFalse(rows.getFirst().toString().contains("private-"));
    }
    @Test void tiedEventsUsePersistedOrderWithLatestFirst() {
        var events = List.of(event(RecoveryView.EventType.CREATED, now, Optional.empty()),
                event(RecoveryView.EventType.OFFER_CREATED, now, Optional.of("replacement")),
                event(RecoveryView.EventType.FILLED, now, Optional.of("replacement")));
        var view = recovery("shift", "Main Store", events);
        var rows = DashboardActivity.recent(List.of(view), List.of(callout("shift", "Main Store")), names, "Main Store");
        assertEquals("Coverage confirmed — Jordan Lee", rows.get(0).title());
        assertEquals("Coverage offered — Jordan Lee", rows.get(1).title());
        assertEquals("Recovery started", rows.get(2).title()); assertEquals("Sarah Martinez called out", rows.get(3).title());
        assertEquals(events, view.events());
    }
    @Test void actualTimestampsTakePrecedenceOverEventOrder() {
        var events = List.of(event(RecoveryView.EventType.OFFER_CREATED, now.plusSeconds(60), Optional.of("replacement")),
                event(RecoveryView.EventType.CANDIDATES_EVALUATED, now, Optional.empty()));
        assertTrue(DashboardActivity.recent(List.of(recovery("shift", "Main Store", events)), List.of(), names, "Main Store")
                .getFirst().title().contains("Coverage offered"));
    }
    @Test void filtersBothCalloutsAndRecoveryEventsToSelectedLocation() {
        var view = recovery("elsewhere", "Other Store", List.of(event(RecoveryView.EventType.CREATED, now, Optional.empty())));
        assertTrue(DashboardActivity.recent(List.of(view), List.of(callout("elsewhere", "Other Store")), names, "Main Store").isEmpty());
        assertTrue(DashboardActivity.recent(List.of(view), List.of(callout("elsewhere", "Other Store")), names, null).isEmpty());
    }
    @Test void limitsToTenLatestEntriesWithoutChangingRecords() {
        var events = new ArrayList<RecoveryView.Event>();
        for (int i = 0; i < 20; i++) events.add(event(RecoveryView.EventType.CANDIDATES_EVALUATED, now.plusSeconds(i), Optional.empty()));
        var view = recovery("shift", "Main Store", events);
        var result = DashboardActivity.recent(List.of(view), List.of(), names, "Main Store");
        assertEquals(10, result.size()); assertEquals(20, view.events().size());
        assertEquals(result, DashboardActivity.recent(List.of(view), List.of(), names, "Main Store"));
    }
    @Test void missingProvenanceDoesNotInventOriginalEmployee() {
        String row = DashboardActivity.recent(List.of(recovery("shift", "Main Store", List.of(
                event(RecoveryView.EventType.CREATED, now, Optional.empty())))), List.of(), names, "Main Store").getFirst().toString();
        assertFalse(row.contains("Sarah")); assertFalse(row.contains("called out"));
        assertFalse(row.contains("RAW_BACKEND_REASON")); assertFalse(row.contains("private-"));
    }
    @Test void structuredEntriesUseRecordedTimeAndExistingStatusStyles() {
        var rows = DashboardActivity.recent(List.of(recovery("shift", "Main Store", List.of(
                event(RecoveryView.EventType.FILLED, now.plusSeconds(120), Optional.of("replacement"))))),
                List.of(callout("shift", "Main Store")), names, "Main Store");
        assertEquals(now.plusSeconds(120), rows.getFirst().at());
        assertEquals("Oct 23, 9:02 AM", rows.getFirst().timestamp());
        assertEquals("✓", rows.getFirst().marker()); assertEquals("status-success", rows.getFirst().markerStyle());
        assertEquals("!", rows.getLast().marker()); assertEquals("status-danger", rows.getLast().markerStyle());
    }
    @Test void everyRecordedEventHasConcisePresentationWithoutRawMessages() {
        for (var type : RecoveryView.EventType.values()) {
            var entry = DashboardActivity.recent(List.of(recovery("shift", "Main Store", List.of(event(type, now, Optional.empty())))),
                    List.of(), names, "Main Store").getFirst();
            assertFalse(entry.title().isBlank()); assertFalse(entry.marker().isBlank());
            assertTrue(Set.of("status-neutral", "status-success", "status-warning", "status-danger").contains(entry.markerStyle()));
            assertFalse(entry.toString().contains("RAW_BACKEND_REASON")); assertFalse(entry.toString().contains("private-"));
            assertFalse(entry.toString().contains("Sarah"), "Missing provenance must not invent an employee");
        }
    }
}
