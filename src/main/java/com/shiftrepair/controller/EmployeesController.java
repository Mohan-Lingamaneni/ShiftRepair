package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.model.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;

public class EmployeesController extends BackendScreen {
    @FXML private Node page;
    @FXML private TextField searchField;
    @FXML private ComboBox<String> roleFilter;
    @FXML private TableView<OperationsSnapshot.EmployeeItem> employeeTable;
    @FXML private TableColumn<OperationsSnapshot.EmployeeItem,String> employeeColumn,roleColumn,availabilityColumn,hoursColumn,skillsColumn,statusColumn;
    @FXML private Label selectedEmployee,selectedRole,selectedAvailability,selectedHours,selectedActualHours,selectedSkills,
            selectedEmploymentStatus,sourceNotice,verificationNotice,approvalNotice,feedback;
    private OperationsSnapshot snapshot;
    private boolean rendering;
    @FXML private Button addEmployeeButton, editEmployeeButton, recordHoursButton;
    @FXML private void initialize() {
        employeeColumn.setCellValueFactory(c -> text(c.getValue().employee().name()));
        roleColumn.setCellValueFactory(c -> text(c.getValue().roles().isBlank() ? "Not recorded" : c.getValue().roles()));
        availabilityColumn.setCellValueFactory(c -> text(CoverageText.availability(c.getValue().employee(), snapshot.asOf())));
        hoursColumn.setCellValueFactory(c -> text(DisplayText.hours(c.getValue().scheduledHours())));
        skillsColumn.setCellValueFactory(c -> text(c.getValue().qualifications().isBlank() ? "Not recorded" : c.getValue().qualifications()));
        statusColumn.setCellValueFactory(c -> text(c.getValue().employee().status()==Employee.EmploymentStatus.ACTIVE?"Active":"Inactive"));
        List.of(employeeColumn,roleColumn,availabilityColumn,hoursColumn,skillsColumn,statusColumn).forEach(PresentationCells::wrap);
        PresentationCells.badge(statusColumn);
        employeeTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        employeeTable.setPlaceholder(new Label("No matching employees."));
        searchField.textProperty().addListener((o,a,b) -> { if (!rendering) { context.employeeSearch=b; applyFilter(); } });
        roleFilter.valueProperty().addListener((o,a,b) -> { if (!rendering) { context.employeeRole=b; applyFilter(); } });
        employeeTable.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> details(b));
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    protected void refresh() { runRefresh(() -> context.service.operations(), this::render); }
    private void render(OperationsSnapshot data) {
        snapshot=data; rendering=true;
        try {
            searchField.setText(context.employeeSearch);
            var roles=new ArrayList<String>(); roles.add("All roles");
            data.employees().stream().flatMap(e -> e.employee().qualifications().stream())
                    .map(EmployeeQualification::qualification).filter(q -> q.type()==Qualification.Type.ROLE)
                    .map(Qualification::code).distinct().sorted().forEach(roles::add);
            roleFilter.getItems().setAll(roles);
            roleFilter.setValue(roles.contains(context.employeeRole)?context.employeeRole:"All roles");
        } finally { rendering=false; }
        boolean local = !context.service.demoMode();
        for (var button : List.of(addEmployeeButton, editEmployeeButton, recordHoursButton)) { button.setVisible(local); button.setManaged(local); }
        sourceNotice.setText(DisplayText.sourceNotice(data));
        // Keep the existing allocation; per-employee verification warnings remain visible below.
        sourceNotice.setVisible(!context.service.developmentMode());
        applyFilter();
    }
    private void applyFilter() {
        if(snapshot==null) return;
        var selected=employeeTable.getSelectionModel().getSelectedItem();
        String id=selected==null?context.directoryEmployeeId:selected.employee().id();
        var rows=snapshot.filterEmployees(searchField.getText(),roleFilter.getValue());
        employeeTable.getItems().setAll(rows);
        rows.stream().filter(e -> e.employee().id().equals(id)).findFirst()
                .ifPresentOrElse(employeeTable.getSelectionModel()::select, () -> employeeTable.getSelectionModel().selectFirst());
        details(employeeTable.getSelectionModel().getSelectedItem());
    }
    private void details(OperationsSnapshot.EmployeeItem row) {
        editEmployeeButton.setDisable(row == null);
        recordHoursButton.setDisable(row == null);
        if (row==null) {
            selectedEmployee.setText("No employee selected");
            for (var label:List.of(selectedRole,selectedAvailability,selectedHours,selectedActualHours,selectedSkills,selectedEmploymentStatus,verificationNotice,approvalNotice)) label.setText("—");
            return;
        }
        context.directoryEmployeeId=row.employee().id();
        selectedEmployee.setText(row.employee().name());
        selectedRole.setText(row.roles().isBlank()?"Role not recorded":row.roles());
        String availability=row.employee().availability().windows().stream()
                .map(w -> DisplayText.deadline(w.start())+" – "+DisplayText.deadline(w.end()))
                .collect(java.util.stream.Collectors.joining("\n"));
        selectedAvailability.setText(availability.isBlank()?"No availability declared":availability);
        selectedHours.setText(DisplayText.hours(row.scheduledHours()));
        selectedActualHours.setText(DisplayText.hours(row.actualHours()));
        selectedSkills.setText(row.qualifications().isBlank()?"No qualifications recorded":row.qualifications());
        selectedEmploymentStatus.setText(row.employee().status()==Employee.EmploymentStatus.ACTIVE?"Active":"Inactive");
        verificationNotice.setText(switch(row.sourceStatus()) {
            case VERIFIED -> "Hours verified";
            case STALE -> "Hours need updating — totals unavailable";
            case MISSING -> "Hours information missing — totals unavailable";
            case CONFLICTING -> "Hours records need manager review";
        } + (row.verifiedThrough()==null?"":"\nLast verified through "+DisplayText.deadline(row.verifiedThrough())));
        verificationNotice.setTooltip(new Tooltip("Company workweek: " + DisplayText.deadline(row.period().start()) + " – "
                + DisplayText.deadline(row.period().end()) + "\nHours are manually checked against records; schedules do not prove hours worked."));
        approvalNotice.setText(row.pendingApprovals()+" active recoveries awaiting overtime review; "+row.decisionRecords()
                +" recorded manager decisions. This is not an approval or a current eligibility determination.");
    }
    @FXML private void addEmployee() {
        run(() -> context.service.local().records(), data -> LocalForms.employee(page, null, data)
                .ifPresent(value -> run(() -> context.service.local().saveEmployee(value, null), saved -> refresh())));
    }
    @FXML private void editEmployee() {
        var row = employeeTable.getSelectionModel().getSelectedItem();
        if (row != null) run(() -> context.service.local().records(), data -> LocalForms.employee(page, row.employee(), data)
                .ifPresent(value -> run(() -> context.service.local().saveEmployee(value, row.employee()), saved -> refresh())));
    }
    @FXML private void recordHours() {
        var row = employeeTable.getSelectionModel().getSelectedItem(); if (row == null) return;
        run(() -> context.service.local().records(), data -> {
            if (data.settings() == null) { feedback.setText("Set company hours policy in Schedule first."); return; }
            var period = data.settings().period(snapshot.asOf());
            LocalForms.hours(page, row.employee().name(), period).ifPresent(value -> run(() -> {
                context.service.local().recordHours(row.employee().id(), period, value.actual(), value.through());
                return true;
            }, saved -> refresh()));
        });
    }
}
