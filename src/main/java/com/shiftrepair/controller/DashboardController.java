package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.service.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class DashboardController extends BackendScreen {
    @FXML private Node page;
    @FXML private ComboBox<String> locationSelector;
    @FXML private DatePicker daySelector;
    @FXML private Label currentDate, totalCount, coveredCount, uncoveredCount, activeCount, attentionCount, sourceNotice, feedback;
    @FXML private Label scheduleHeading, priorityHeading, recoveryHeading, recoverySummary, recoveryStatus, pendingSummary;
    @FXML private Button viewRecoveryButton;
    @FXML private TableView<OperationsSnapshot.ScheduleItem> scheduleTable;
    @FXML private TableColumn<OperationsSnapshot.ScheduleItem,String> timeColumn, employeeColumn, roleColumn, statusColumn;
    @FXML private ListView<DashboardActivity.Entry> activityList;
    @FXML private VBox priorityPane, otherIssues;
    private OperationsSnapshot snapshot;
    private Map<String, String> originals = Map.of();
    @FXML private Label recoveryEmployee;
    private String recoveryId;
    private String uncoveredShiftId;
    private List<OperationalData.Callout> callouts = List.of();
    private List<RecoveryOpportunity> uncovered = List.of();
    private boolean rendering;

    @FXML private void initialize() {
        timeColumn.setCellValueFactory(c -> text(DisplayText.times(c.getValue().shift())));
        employeeColumn.setCellValueFactory(c -> text(CoverageText.employee(c.getValue(), snapshot.names(), originals)));
        roleColumn.setCellValueFactory(c -> text(DisplayText.role(c.getValue().shift())));
        statusColumn.setCellValueFactory(c -> text(RecoveryPresentation.coverage(c.getValue(), snapshot.recoveries())));
        List.of(timeColumn, employeeColumn, roleColumn, statusColumn).forEach(PresentationCells::wrap);
        PresentationCells.badge(statusColumn);
        scheduleTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        scheduleTable.setPlaceholder(new Label("No recorded shifts for this date and location."));
        activityList.setPlaceholder(new Label("No recorded recovery activity."));
        activityList.setCellFactory(v -> new ListCell<>() {
            private final Label marker = new Label(), title = new Label(), detail = new Label(), time = new Label();
            private final javafx.scene.layout.VBox text = new javafx.scene.layout.VBox(3, title, detail, time);
            private final javafx.scene.layout.HBox row = new javafx.scene.layout.HBox(12, marker, text);
            {
                title.getStyleClass().add("detail-value"); detail.getStyleClass().add("detail-label"); time.getStyleClass().add("detail-label");
                detail.getStyleClass().add("dashboard-activity-secondary"); time.getStyleClass().add("dashboard-activity-secondary");
                title.setWrapText(true); detail.setWrapText(true); time.setWrapText(true);
                title.setMaxWidth(Double.MAX_VALUE); detail.setMaxWidth(Double.MAX_VALUE); time.setMaxWidth(Double.MAX_VALUE);
                text.setMinWidth(0); text.setMaxWidth(Double.MAX_VALUE);
                javafx.scene.layout.HBox.setHgrow(text, javafx.scene.layout.Priority.ALWAYS);
                row.setAlignment(javafx.geometry.Pos.TOP_LEFT);
                row.prefWidthProperty().bind(activityList.widthProperty().subtract(45));
                setPadding(new javafx.geometry.Insets(10, 12, 10, 12));
            }
            @Override protected void updateItem(DashboardActivity.Entry value, boolean empty) {
                super.updateItem(value, empty); setText(null);
                setGraphic(empty || value == null ? null : row);
                if (empty || value == null) return;
                title.setText(value.title()); detail.setText(value.context()); time.setText(value.timestamp());
                marker.setText(value.marker()); marker.getStyleClass().setAll("status-badge", value.markerStyle());
                time.setTooltip(new Tooltip(DisplayText.deadline(value.at())));
            }
        });
        sourceNotice.managedProperty().bind(sourceNotice.visibleProperty());
        priorityPane.managedProperty().bind(priorityPane.visibleProperty());
        otherIssues.managedProperty().bind(otherIssues.visibleProperty());
        locationSelector.valueProperty().addListener((o,a,b) -> { if (!rendering) { context.location = b; renderDay(); } });
        daySelector.valueProperty().addListener((o,a,b) -> {
            if (!rendering && snapshot != null) {
                if (b == null) { daySelector.setValue(context.dashboardDate); return; }
                context.dashboardDate = b; renderDay();
            }
        });
        Tooltip.install(activeCount.getParent(), new Tooltip("Active recovery requests for the selected store, across all dates."));
        Tooltip.install(attentionCount.getParent(), new Tooltip("Recovery requests needing manager attention for the selected store, across all dates."));
        Tooltip.install(coveredCount.getParent(), new Tooltip("Covered means a recorded employee assignment, not verified hours worked."));
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    private record Data(OperationsSnapshot operations, ApplicationService.ManagerSnapshot manager, boolean needsSetup) { }
    protected void refresh() { runRefresh(() -> {
        boolean needsSetup = false;
        if (!context.service.developmentMode() && !context.service.demoMode()) {
            var records = context.service.local().records();
            needsSetup = records.employees().isEmpty() || records.shifts().isEmpty();
        }
        return new Data(context.service.operations(), context.service.manager(), needsSetup);
    }, data -> {
        callouts = data.manager().callouts(); uncovered = data.manager().uncovered();
        originals = CoverageText.originalEmployees(data.manager()); render(data.operations(), data.needsSetup());
    }); }
    private boolean needsSetup;
    private void render(OperationsSnapshot data, boolean needsSetup) {
        this.needsSetup = needsSetup;
        snapshot = data; rendering = true;
        try {
            daySelector.setValue(context.dashboardDate == null ? data.today() : context.dashboardDate);
            context.dashboardDate = daySelector.getValue();
            locationSelector.getItems().setAll(data.locations());
            if (context.location != null && data.locations().contains(context.location)) locationSelector.setValue(context.location);
            else locationSelector.getSelectionModel().selectFirst();
            context.location = locationSelector.getValue();
        } finally { rendering = false; }
        renderDay();
    }
    private void renderDay() {
        if (snapshot == null || daySelector.getValue() == null) return;
        var selectedDate = daySelector.getValue();
        var day = snapshot.day(selectedDate, context.location);
        currentDate.setText(selectedDate.format(DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy", Locale.US)) + " · " + DisplayText.ZONE);
        scheduleHeading.setText(selectedDate.equals(snapshot.today()) ? "Today's schedule"
                : "Schedule for " + selectedDate.format(DateTimeFormatter.ofPattern("MMM d", Locale.US)));
        totalCount.setText(day.available() ? ""+day.metrics().planned() : "—");
        coveredCount.setText(day.available() ? ""+day.metrics().covered() : "—");
        uncoveredCount.setText(day.available() ? ""+day.metrics().uncovered() : "—");
        sourceNotice.setText(needsSetup ? "Set up this workspace: 1. Set company hours policy in Schedule.  2. Add employees and qualifications in Employees.\n"
                + "3. Enter availability.  4. Record genuinely checked current-week hours when required.\n"
                + "5. Create shifts in Schedule.  6. Report callouts and manage coverage when needed." : "");
        sourceNotice.setVisible(needsSetup);
        var shifts = day.shifts().stream().sorted(Comparator.comparing(s -> s.shift().window().start())).toList();
        scheduleTable.getItems().setAll(shifts);
        scheduleTable.setPrefHeight(41 + Math.max(41, shifts.stream().mapToInt(s -> 41
                + (CoverageText.employee(s, snapshot.names(), originals).length() > 32 ? 23 : 0)).sum()));
        var scoped = snapshot.recoveries().stream().filter(v -> v.recovery().shift().locationId().equals(context.location))
                .sorted(Comparator.comparing((RecoveryView v) -> v.recovery().requestedAt()).reversed()
                        .thenComparing(v -> v.recovery().id())).toList();
        activeCount.setText(context.location == null ? "—" : "" + scoped.stream().filter(OperationsSnapshot::active).count());
        attentionCount.setText(context.location == null ? "—" : "" + scoped.stream()
                .filter(v -> v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.ESCALATED).count());
        var completed = scoped.stream().filter(v -> v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.COVERED
                        || v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.CLOSED_UNFILLED)
                .sorted(Comparator.comparing(DashboardController::completedAt).reversed()
                        .thenComparing(v -> v.recovery().id())).findFirst();
        var active = scoped.stream().filter(OperationsSnapshot::active).toList();
        var waiting = uncovered.stream().filter(p -> p.shift().locationId().equals(context.location))
                .filter(p -> originals.containsKey(p.shift().id()))
                .filter(p -> p.shift().window().start().isAfter(snapshot.asOf()))
                .filter(p -> scoped.stream().noneMatch(v -> v.recovery().shift().id().equals(p.shift().id())))
                .toList();
        record Issue(RecoveryView recovery, RecoveryOpportunity uncovered, int priority, java.time.Instant starts) { }
        var issues = new ArrayList<Issue>();
        active.forEach(v -> issues.add(new Issue(v, null,
                v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.ESCALATED ? 0 : 2,
                v.recovery().shift().window().start())));
        waiting.forEach(p -> issues.add(new Issue(null, p, 1, p.shift().window().start())));
        issues.sort(Comparator.comparingInt(Issue::priority).thenComparing(Issue::starts));
        otherIssues.getChildren().clear();
        priorityPane.getStyleClass().removeAll("operations-history", "operations-empty");
        recoveryId = null; uncoveredShiftId = null;
        recoverySummary.setVisible(true); pendingSummary.setVisible(true); recoveryStatus.setVisible(true); recoveryStatus.setManaged(true);
        if (!issues.isEmpty()) {
            var first = issues.getFirst();
            priorityHeading.setText(first.priority() < 2 ? "Coverage needs a decision" : "Coverage in progress");
            recoveryHeading.setText(first.recovery() == null ? "Uncovered shift" : "Active recovery");
            var shift = first.recovery() == null ? first.uncovered().shift() : first.recovery().recovery().shift();
            recoveryEmployee.setText(originals.containsKey(shift.id())
                    ? originals.get(shift.id()) + " · Called out" : "Coverage needed");
            recoverySummary.setText(DisplayText.role(shift) + " · " + DisplayText.shift(shift));
            if (first.recovery() == null) {
                uncoveredShiftId = shift.id();
                recoveryStatus.setText("Uncovered");
                recoveryStatus.getStyleClass().removeAll("status-warning", "status-success", "status-danger", "status-neutral");
                recoveryStatus.getStyleClass().add("status-danger");
                pendingSummary.setText("Review candidates before sending coverage offers.");
                viewRecoveryButton.setText("Review candidates");
            } else {
                recoveryId = first.recovery().recovery().id();
                recoveryStatus.setText(RecoveryPresentation.status(first.recovery()));
                PresentationCells.recoveryBadge(recoveryStatus, first.recovery().recovery().status());
                pendingSummary.setText(CoverageText.recipients(first.recovery(), snapshot.names()));
                viewRecoveryButton.setText("View recovery");
            }
            viewRecoveryButton.setDisable(false);
            recoverySummary.setManaged(true); pendingSummary.setManaged(true);
            for (var issue : issues.subList(1, issues.size())) {
                var otherShift = issue.recovery() == null ? issue.uncovered().shift() : issue.recovery().recovery().shift();
                var button = new Button(DisplayText.role(otherShift) + " · " + DisplayText.date(otherShift) + "  —  "
                        + (issue.recovery() == null ? "Review coverage" : RecoveryPresentation.status(issue.recovery())));
                button.getStyleClass().add("operations-issue-link");
                button.setMaxWidth(Double.MAX_VALUE);
                button.setOnAction(e -> {
                    if (issue.recovery() == null) { context.uncoveredShiftId = otherShift.id(); shell().showRecoveries(); }
                    else { context.recoveryId = issue.recovery().recovery().id(); shell().showRecoveryDetail(); }
                });
                otherIssues.getChildren().add(button);
            }
        } else {
            var recent = completed.or(() -> scoped.stream().findFirst());
            priorityHeading.setText(needsSetup ? "Set up your workspace" : "No active coverage problems");
            recoveryHeading.setText(recent.isEmpty() ? "Recovery overview"
                    : completed.isPresent() ? "Completed recovery" : "Historical recovery");
            recoveryEmployee.setText(recent.map(v -> originals.getOrDefault(v.recovery().shift().id(), "Shift coverage") + " · Called out")
                    .orElse(needsSetup ? "Workspace setup needed" : "No active recovery"));
            recoverySummary.setText(recent.map(v -> DisplayText.role(v.recovery().shift()) + " · " + DisplayText.shift(v.recovery().shift()))
                    .orElse(needsSetup ? "Add your team and first shift to begin managing coverage."
                            : "No recovery requires action right now."));
            recoveryStatus.setText(recent.map(RecoveryPresentation::status).orElse("No recovery"));
            recent.ifPresent(v -> PresentationCells.recoveryBadge(recoveryStatus, v.recovery().status()));
            pendingSummary.setText(recent.map(v -> CoverageText.recipients(v, snapshot.names()))
                    .orElse(needsSetup ? "Use Schedule for company policy and Employees for staff records."
                            : day.metrics().uncovered() > 0 ? "Review uncovered shifts in Schedule." : "Review today's staffing below."));
            recoveryId = recent.map(v -> v.recovery().id()).orElse(null);
            viewRecoveryButton.setText(recent.isPresent() ? "View history" : "Open Schedule");
            viewRecoveryButton.setDisable(false);
            priorityPane.getStyleClass().add(recent.isPresent() ? "operations-history" : "operations-empty");
            if (recent.isPresent()) {
                recoverySummary.setVisible(false); recoverySummary.setManaged(false);
                pendingSummary.setVisible(false); pendingSummary.setManaged(false);
            } else {
                recoveryStatus.setVisible(false); recoveryStatus.setManaged(false);
            }
        }
        otherIssues.setVisible(!otherIssues.getChildren().isEmpty());
        priorityPane.setVisible(!needsSetup || !issues.isEmpty());
        var activity = DashboardActivity.recent(scoped, callouts, snapshot.names(), context.location);
        activityList.getItems().setAll(activity);
        activityList.setPrefHeight(Math.max(95, activity.stream().mapToInt(e -> 76
                + Math.max(0, (e.title().length() - 110) / 70) * 18
                + Math.max(0, (e.context().length() - 130) / 90) * 18).sum() + 10));
    }
    private static java.time.Instant completedAt(RecoveryView view) {
        return view.events().stream().filter(e -> e.type() == RecoveryView.EventType.FILLED)
                .map(RecoveryView.Event::at).max(Comparator.naturalOrder()).orElse(view.recovery().requestedAt());
    }
    @FXML private void showRecoveryDetail() {
        if (uncoveredShiftId != null) { context.uncoveredShiftId = uncoveredShiftId; shell().showRecoveries(); }
        else if (recoveryId != null) { context.recoveryId = recoveryId; shell().showRecoveryDetail(); }
        else { context.scheduleDate = daySelector.getValue(); shell().showSchedule(); }
    }
    @FXML private void showSchedule() { context.scheduleDate = daySelector.getValue(); shell().showSchedule(); }
    @FXML private void showRecoveries() { shell().showRecoveries(); }
}
