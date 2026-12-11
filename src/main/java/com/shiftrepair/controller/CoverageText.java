package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.model.*;
import com.shiftrepair.service.RecoveryView;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Presentation of recorded facts only; no eligibility or assignment decisions. */
final class CoverageText {
    private CoverageText() { }
    static Map<String, String> originalEmployees(ApplicationService.ManagerSnapshot data) {
        return data.callouts().stream().collect(Collectors.toUnmodifiableMap(c -> c.originalShift().id(),
                c -> DisplayText.employee(c.originalShift().assignedEmployeeId().orElseThrow(), DisplayText.names(data))));
    }
    static String employee(OperationsSnapshot.ScheduleItem item, Map<String, String> names, Map<String, String> originals) {
        return item.shift().assignedEmployeeId().map(id -> DisplayText.employee(id, names))
                .orElseGet(() -> originals.containsKey(item.shift().id()) ? originals.get(item.shift().id()) + " · Called out" : "Unassigned");
    }
    static String recipients(RecoveryView view, Map<String, String> names) {
        return RecoveryPresentation.summary(view, names);
    }
    static String availability(Employee employee, Instant now) {
        if (employee.availability().windows().stream().anyMatch(w -> !now.isBefore(w.start()) && now.isBefore(w.end()))) return "Available now";
        return employee.availability().windows().stream().map(TimeWindow::start).filter(t -> t.isAfter(now))
                .min(Comparator.naturalOrder()).map(t -> "Available from " + DisplayText.deadline(t)).orElse("No upcoming availability recorded");
    }
}
