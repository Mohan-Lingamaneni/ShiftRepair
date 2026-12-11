package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;

public class ScheduleController extends BackendScreen {
    @FXML private Node page;
    @FXML private DatePicker daySelector;
    @FXML private ComboBox<String> locationSelector;
    @FXML private Label totalCount, coveredCount, uncoveredCount, activeCount, sourceNotice, feedback;
    @FXML private TableView<OperationsSnapshot.ScheduleItem> scheduleTable;
    @FXML private TableColumn<OperationsSnapshot.ScheduleItem,String> timeColumn, employeeColumn, roleColumn, statusColumn;
    private OperationsSnapshot snapshot;
    private Map<String,String> originals = Map.of();
    private boolean rendering;
    @FXML private Button newShiftButton, editShiftButton, calloutButton, policyButton;
    @FXML private void initialize() {
        timeColumn.setCellValueFactory(c -> text(DisplayText.times(c.getValue().shift())));
        employeeColumn.setCellValueFactory(c -> text(CoverageText.employee(c.getValue(), snapshot.names(), originals)));
        roleColumn.setCellValueFactory(c -> text(DisplayText.role(c.getValue().shift())));
        statusColumn.setCellValueFactory(c -> text(RecoveryPresentation.coverage(c.getValue(), snapshot.recoveries())));
        List.of(timeColumn,employeeColumn,roleColumn,statusColumn).forEach(PresentationCells::wrap);
        PresentationCells.badge(statusColumn);
        scheduleTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        scheduleTable.setPlaceholder(new Label("No recorded shifts for the selected day and location."));
        scheduleTable.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (b != null && context != null) context.scheduleShiftId = b.shift().id();
            editShiftButton.setDisable(b == null || b.coverage() != OperationsSnapshot.Coverage.SCHEDULED);
            calloutButton.setDisable(b == null || b.coverage() != OperationsSnapshot.Coverage.SCHEDULED);
        });
        daySelector.valueProperty().addListener((o,a,b) -> { if (!rendering && b != null) { context.scheduleDate=b; renderDay(); } });
        locationSelector.valueProperty().addListener((o,a,b) -> { if (!rendering) { context.location=b; renderDay(); } });
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    private record Data(OperationsSnapshot operations, ApplicationService.ManagerSnapshot manager) { }
    protected void refresh() { runRefresh(() -> new Data(context.service.operations(), context.service.manager()), data -> {
        originals = CoverageText.originalEmployees(data.manager()); render(data.operations());
    }); }
    private void render(OperationsSnapshot data) {
        snapshot=data; rendering=true;
        for (var button : List.of(newShiftButton, editShiftButton, calloutButton, policyButton)) {
            button.setVisible(!context.service.demoMode()); button.setManaged(!context.service.demoMode());
        }
        try {
            daySelector.setValue(context.scheduleDate == null ? data.today() : context.scheduleDate);
            context.scheduleDate=daySelector.getValue();
            locationSelector.getItems().setAll(data.locations());
            if (context.location != null && data.locations().contains(context.location)) locationSelector.setValue(context.location);
            else locationSelector.getSelectionModel().selectFirst();
            context.location=locationSelector.getValue();
        } finally { rendering=false; }
        renderDay();
    }
    private void renderDay() {
        if (snapshot == null || daySelector.getValue()==null) return;
        var day=snapshot.day(daySelector.getValue(),context.location);
        String selectedId = context.scheduleShiftId;
        scheduleTable.getItems().setAll(day.shifts().stream().sorted(Comparator.comparing(s -> s.shift().window().start())).toList());
        scheduleTable.getItems().stream().filter(s -> s.shift().id().equals(selectedId)).findFirst()
                .ifPresent(scheduleTable.getSelectionModel()::select);
        totalCount.setText(day.available()?""+day.metrics().planned():"—");
        coveredCount.setText(day.available()?""+day.metrics().covered():"—");
        uncoveredCount.setText(day.available()?""+day.metrics().uncovered():"—");
        activeCount.setText(context.location==null?"—":""+day.metrics().active());
        sourceNotice.setText((context.service.developmentMode() ? "" : DisplayText.sourceNotice(snapshot) + "\n") + (day.available() ? "Each shift is listed once if it overlaps the selected local day."
                : "Complete schedule data is unavailable for this date/location. Recorded partial rows may still appear."));
    }
    @FXML private void companyPolicy() {
        run(() -> context.service.local().records(), data -> LocalForms.policy(page, data.settings()).ifPresent(value -> run(() -> {
            context.service.local().settings(value); return true;
        }, saved -> refresh())));
    }
    @FXML private void newShift() { shiftForm(null); }
    @FXML private void editShift() {
        var row = scheduleTable.getSelectionModel().getSelectedItem(); if (row != null) shiftForm(row.shift());
    }
    private void shiftForm(com.shiftrepair.model.Shift original) {
        run(() -> context.service.local().records(), data -> {
            if (data.settings() == null) { feedback.setText("Set company hours policy before scheduling shifts."); return; }
            if (data.employees().isEmpty()) { feedback.setText("Add employees and availability in Employees first."); return; }
            LocalForms.shift(page, data, original).ifPresent(value -> run(() -> context.service.local().assessShift(value, original), assessment -> {
                if (assessment.requiresApproval()) {
                    LocalForms.scheduleApproval(page, assessment).ifPresent(decision -> run(() -> context.service.local().decideShift(
                            assessment, decision.decision(), decision.hours(), decision.reason()), result -> {
                        if (result.savedShift().isPresent()) {
                            context.scheduleDate = value.window().start().atZone(DisplayText.ZONE).toLocalDate();
                            context.location = value.locationId(); refresh();
                        } else { refresh(); feedback.setText("Scheduling overtime denied. No shift was saved; the decision is recorded."); }
                    }));
                } else run(() -> context.service.local().saveShift(value, original), saved -> {
                    context.scheduleDate = saved.window().start().atZone(DisplayText.ZONE).toLocalDate(); context.location = saved.locationId(); refresh();
                });
            }));
        });
    }
    @FXML private void reportCallout() {
        var row = scheduleTable.getSelectionModel().getSelectedItem(); if (row == null) return;
        var shift = row.shift(); var employee = shift.assignedEmployeeId().orElse(null); if (employee == null) return;
        LocalForms.callout(page, DisplayText.employee(employee, snapshot.names()), shift).ifPresent(note -> run(() ->
                context.service.local().reportCallout(shift, note), saved -> {
            context.uncoveredShiftId = shift.id(); shell().showRecoveries();
        }));
    }
}
