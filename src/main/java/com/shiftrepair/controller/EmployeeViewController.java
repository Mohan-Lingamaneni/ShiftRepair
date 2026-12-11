package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.service.*;
import com.shiftrepair.model.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.util.StringConverter;
import java.time.Instant;
import java.util.*;

public class EmployeeViewController extends BackendScreen {
    @FXML private Node page;
    @FXML private ComboBox<Employee> availabilitySelector;
    @FXML private Label availabilityValue, employeeName, offerStatus, responseMessage, feedback, offerSummary, identityLabel;
    @FXML private Label employeeRole, availabilityWindows;
    @FXML private TableView<Shift> upcomingShiftsTable;
    @FXML private TableColumn<Shift,String> dayColumn, shiftColumn, roleColumn, statusColumn, locationColumn;
    @FXML private ComboBox<RecoveryView.Offer> offerSelector, historySelector;
    @FXML private Button viewOfferButton;
    private boolean rendering;
    private Map<String,String> actorLabels = Map.of();
    private Map<String,String> assignmentSources = Map.of();

    @FXML private void initialize() {
        dayColumn.setCellValueFactory(c -> text(DisplayText.date(c.getValue())));
        shiftColumn.setCellValueFactory(c -> text(DisplayText.times(c.getValue())));
        roleColumn.setCellValueFactory(c -> text(DisplayText.role(c.getValue())));
        statusColumn.setCellValueFactory(c -> text(assignmentSources.getOrDefault(c.getValue().id(), "Assigned")));
        locationColumn.setCellValueFactory(c -> text(c.getValue().locationId()));
        upcomingShiftsTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        List.of(dayColumn, shiftColumn, roleColumn, statusColumn, locationColumn).forEach(PresentationCells::wrap);
        upcomingShiftsTable.setPlaceholder(new Label("No saved coverage assignments yet."));
        availabilitySelector.setConverter(new StringConverter<>() {
            public String toString(Employee e) { return e == null ? "" : actorLabels.getOrDefault(e.id(), e.name()); }
            public Employee fromString(String value) { throw new UnsupportedOperationException(); }
        });
        var converter = new StringConverter<RecoveryView.Offer>() {
            public String toString(RecoveryView.Offer o) {
                return o == null ? "" : DisplayText.role(o.shift()) + " · " + DisplayText.date(o.shift())
                        + " · " + DisplayText.offerStatus(o.status());
            }
            public RecoveryView.Offer fromString(String value) { throw new UnsupportedOperationException(); }
        };
        offerSelector.setConverter(converter);
        historySelector.setConverter(converter);
        availabilitySelector.valueProperty().addListener((o,a,b) -> {
            if (!rendering && b != null) {
                context.employeeId = b.id(); context.offerId = null; refresh();
            }
        });
        offerSelector.valueProperty().addListener((o,a,b) -> choose(offerSelector, historySelector, b));
        historySelector.valueProperty().addListener((o,a,b) -> choose(historySelector, offerSelector, b));
    }
    private void choose(ComboBox<RecoveryView.Offer> selected, ComboBox<RecoveryView.Offer> other, RecoveryView.Offer offer) {
        if (rendering || offer == null) return;
        rendering = true;
        try { other.getSelectionModel().clearSelection(); }
        finally { rendering = false; }
        selectOffer(offer);
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    private record Data(ApplicationService.ManagerSnapshot manager, ApplicationService.EmployeeSnapshot employee, String id) { }
    protected void refresh() {
        String selected = context.employeeId;
        runRefresh(() -> {
            var manager = context.service.manager();
            String id = selected != null ? selected : manager.employees().stream()
                    .map(Employee::id).findFirst().orElse(null);
            return new Data(manager, id == null ? null : context.service.employee(id), id);
        }, data -> {
            // A quiet refresh must not undo a demo-identity change made while IO was running.
            if (!Objects.equals(selected, context.employeeId)) { refresh(); return; }
            render(data);
        });
    }
    private void render(Data data) {
        identityLabel.setText(context.service.developmentMode() || context.service.demoMode()
                ? "Local testing · View as employee" : "Local employee selection · not a secure sign-in");
        rendering = true;
        RecoveryView.Offer chosen;
        try {
            var labels = new HashMap<String,String>();
            for (var scenario : data.manager().scenarios()) for (var employee : scenario.employees())
                labels.put(employee.id(), employee.name() + (data.manager().scenarios().size() > 1 ? " · " + DisplayText.scenario(scenario) : ""));
            actorLabels = labels;
            var employees = data.manager().employees();
            availabilitySelector.getItems().setAll(employees);
            context.employeeId = data.id();
            employees.stream().filter(e -> e.id().equals(data.id())).findFirst().ifPresent(availabilitySelector::setValue);
            employeeName.setText(availabilitySelector.getValue() == null ? "Choose an employee" : availabilitySelector.getValue().name());
            var employee = availabilitySelector.getValue();
            availabilityValue.setText(employee == null ? "No availability recorded" : CoverageText.availability(employee, Instant.now()));
            availabilityValue.getStyleClass().setAll("status-badge", PresentationCells.style(availabilityValue.getText()));
            employeeRole.setText(employee == null ? "" : employee.qualifications().stream().map(EmployeeQualification::qualification)
                    .filter(q -> q.type() == Qualification.Type.ROLE).map(Qualification::code).sorted().collect(java.util.stream.Collectors.joining(", ")));
            availabilityWindows.setText(employee == null ? "" : employee.availability().windows().stream()
                    .filter(w -> w.end().isAfter(Instant.now())).sorted(Comparator.comparing(TimeWindow::start))
                    .map(w -> DisplayText.deadline(w.start()) + " – " + DisplayText.deadline(w.end())).collect(java.util.stream.Collectors.joining("\n")));
            upcomingShiftsTable.getItems().setAll(data.employee() == null ? List.of() : data.employee().assignments());
            var sources = new HashMap<String,String>();
            for (var recovery : data.manager().recoveries()) if (recovery.assignment().isPresent())
                sources.put(recovery.recovery().shift().id(), recovery.events().stream()
                        .anyMatch(event -> event.type() == RecoveryView.EventType.MANUAL_COVERAGE)
                        ? "Assigned by manager" : "Accepted offer");
            assignmentSources = Map.copyOf(sources);
            upcomingShiftsTable.refresh();
            var offers = data.employee() == null ? List.<RecoveryView.Offer>of() : data.employee().offers().stream()
                    .sorted(Comparator.comparing(RecoveryView.Offer::createdAt).reversed().thenComparing(RecoveryView.Offer::id)).toList();
            Instant now = Instant.now();
            var active = offers.stream().filter(o -> DisplayText.actionable(o, data.employee().recoveryStatuses().get(o.recoveryId()), now)).toList();
            var history = offers.stream().filter(o -> !active.contains(o)).toList();
            offerSelector.getItems().setAll(active);
            historySelector.getItems().setAll(history);
            chosen = offers.stream().filter(o -> o.id().equals(context.offerId)).findFirst()
                    .orElse(active.isEmpty() ? (history.isEmpty() ? null : history.getFirst()) : active.getFirst());
            if (chosen != null) {
                if (active.contains(chosen)) offerSelector.setValue(chosen); else historySelector.setValue(chosen);
            }
            offerSelector.setDisable(active.isEmpty());
            historySelector.setDisable(history.isEmpty());
            offerStatus.setText(active.size() + " pending");
            responseMessage.setText(data.employee() == null ? "No employee records yet. Add employees in Employees."
                    : active.isEmpty() ? "You have no active coverage requests. Previous responses appear in history."
                    : "Open an active offer to review the shift and respond.");
        } finally { rendering = false; }
        selectOffer(chosen);
    }
    private void selectOffer(RecoveryView.Offer offer) {
        context.offerId = offer == null ? null : offer.id();
        viewOfferButton.setDisable(offer == null);
        viewOfferButton.setText(offer != null && offer.status() != ShiftOffer.Status.PENDING ? "View response details" : "View offer");
        offerSummary.setText(offer == null ? "No offers for this employee." : DisplayText.role(offer.shift()) + " · "
                + DisplayText.shift(offer.shift()) + "\n" + DisplayText.offerStatus(offer.status()));
    }
    @FXML private void viewOffer() { if (context.offerId != null) shell().showIncomingShiftOffer(); }
}
