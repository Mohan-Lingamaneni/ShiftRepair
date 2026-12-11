package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.service.*;
import com.shiftrepair.model.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;

public class RecoveriesController extends BackendScreen {
    @FXML private Node page;
    @FXML private TableView<RecoveryView> recoveryTable;
    @FXML private TableColumn<RecoveryView, String> employeeColumn, shiftColumn, roleColumn, statusColumn, candidateColumn, scoreColumn;
    @FXML private Label selectedEmployee, selectedShift, selectedStatus, selectedCandidate, selectedScore, eligibleCount, feedback;
    @FXML private Label activeCount, coveredCount, cancelledCount, attentionCount;
    @FXML private Button viewRecoveryButton, seedButton, createButton, newScenarioButton;
    @FXML private Label scenarioNotice;
    @FXML private ComboBox<String> shiftSelector;
    private Map<String, RecoveryOpportunity> positions = Map.of();
    private Map<String, String> names = Map.of();
    private Map<String, String> originals = Map.of();

    @FXML private void initialize() {
        employeeColumn.setCellValueFactory(c -> text(originals.getOrDefault(c.getValue().recovery().shift().id(), "Shift coverage")));
        shiftColumn.setCellValueFactory(c -> text(DisplayText.shift(c.getValue().recovery().shift())));
        roleColumn.setCellValueFactory(c -> text(DisplayText.role(c.getValue().recovery().shift())));
        statusColumn.setCellValueFactory(c -> text(RecoveryPresentation.status(c.getValue())));
        candidateColumn.setCellValueFactory(c -> text(CoverageText.recipients(c.getValue(), names).lines().findFirst().orElse("")));
        scoreColumn.setCellValueFactory(c -> text(bestScore(c.getValue())));
        recoveryTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        List.of(employeeColumn, shiftColumn, roleColumn, statusColumn, candidateColumn, scoreColumn).forEach(PresentationCells::wrap);
        PresentationCells.badge(statusColumn);
        recoveryTable.setPlaceholder(new Label("No persistent recoveries yet."));
        recoveryTable.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> select(b));
        select(null);
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    protected void refresh() { runRefresh(() -> context.service.manager(), this::render); }
    private void render(ApplicationService.ManagerSnapshot snapshot) {
        originals = CoverageText.originalEmployees(snapshot);
        names = DisplayText.names(snapshot);
        String selected = recoveryTable.getSelectionModel().getSelectedItem() == null ? context.recoveryId
                : recoveryTable.getSelectionModel().getSelectedItem().recovery().id();
        recoveryTable.getItems().setAll(snapshot.recoveries());
        recoveryTable.getItems().stream().filter(v -> v.recovery().id().equals(selected)).findFirst()
                .ifPresent(v -> recoveryTable.getSelectionModel().select(v));
        if (recoveryTable.getSelectionModel().getSelectedItem() == null) recoveryTable.getSelectionModel().selectFirst();
        select(recoveryTable.getSelectionModel().getSelectedItem());
        var map = new LinkedHashMap<String, RecoveryOpportunity>();
        snapshot.uncovered().forEach(p -> {
            String label = DisplayText.role(p.shift()) + " · " + DisplayText.shift(p.shift()) + " · " + p.shift().locationId();
            if (map.containsKey(label)) label += " · Position " + (map.size() + 1);
            map.put(label, p);
        });
        String old = map.entrySet().stream().filter(e -> e.getValue().shift().id().equals(context.uncoveredShiftId)).map(Map.Entry::getKey).findFirst().orElse(shiftSelector.getValue());
        positions = map;
        shiftSelector.getItems().setAll(map.keySet());
        if (map.containsKey(old)) shiftSelector.setValue(old); else shiftSelector.getSelectionModel().selectFirst();
        createButton.setDisable(map.isEmpty());
        seedButton.setVisible(context.service.demoMode()); seedButton.setManaged(context.service.demoMode());
        newScenarioButton.setVisible(context.service.demoMode()); newScenarioButton.setManaged(context.service.demoMode());
        scenarioNotice.setVisible(context.service.demoMode()); scenarioNotice.setManaged(context.service.demoMode());
        seedButton.setDisable(snapshot.demo().isPresent() || !snapshot.recoveries().isEmpty());
        activeCount.setText("" + snapshot.recoveries().stream().filter(OperationsSnapshot::active).count());
        coveredCount.setText("" + snapshot.recoveries().stream().filter(v -> v.recovery().status() == RecoveryRequest.Status.COVERED).count());
        cancelledCount.setText("" + snapshot.recoveries().stream().filter(v -> v.recovery().status() == RecoveryRequest.Status.CANCELLED).count());
        attentionCount.setText("" + snapshot.recoveries().stream().filter(v -> v.recovery().status() == RecoveryRequest.Status.ESCALATED).count());
        boolean cooling = snapshot.demo().map(d -> java.time.Instant.now().isBefore(d.initializedAt().plus(java.time.Duration.ofMinutes(1)))).orElse(false);
        newScenarioButton.setDisable(context.scenarioRequestId == null && (snapshot.demo().isEmpty()
                || snapshot.scenarios().size() >= com.shiftrepair.persistence.DemoCatalogStore.MAX_SCENARIOS || cooling));
        scenarioNotice.setText(snapshot.demo().map(d -> DisplayText.scenario(d) + " · " + snapshot.scenarios().size()
                + "/20 demo samples. Wait one minute between new demos. Previous shifts stay saved.")
                .orElse("Set up synthetic demo data to try ShiftRepair."));
        if (!context.service.demoMode()) feedback.setText(map.isEmpty() ? "Report a callout for an assigned shift in Schedule to start coverage recovery." : "Callout recorded. Review candidates for the called-out shift, then confirm sending local in-app offers.");
        else if (snapshot.demo().isEmpty()) feedback.setText("No demo data yet. Choose Set up demo to begin.");
        else if (map.isEmpty() && snapshot.recoveries().isEmpty()) feedback.setText("These demo shifts have passed. Create a new demo to continue; previous shifts stay saved.");
        if (snapshot.recoveries().stream().filter(OperationsSnapshot::active).flatMap(v -> v.candidates().stream()).anyMatch(DisplayText::needsHoursUpdate))
            feedback.setText("Some employee work-hour records need updating before those employees can receive offers. Open the recovery to review employee work hours and review candidates.");
        if (snapshot.recoveries().stream().filter(OperationsSnapshot::active).flatMap(v -> v.candidates().stream()).anyMatch(DisplayText::needsTargetWeekHours))
            feedback.setText("Checked work hours for a shift's workweek are needed before offers can be sent. Open Recovery Detail for the next step.");
        var selectedView = recoveryTable.getSelectionModel().getSelectedItem();
        if (selectedView != null && OperationsSnapshot.active(selectedView)
                && (RecoveryPresentation.count(selectedView, ShiftOffer.Status.PENDING) == 0
                    || RecoveryPresentation.newOfferCandidatesAvailable(selectedView)))
            feedback.setText(RecoveryPresentation.nextStep(selectedView, names));
    }
    private void select(RecoveryView v) {
        viewRecoveryButton.setDisable(v == null);
        selectedEmployee.setText(v == null ? "No recovery selected" : originals.containsKey(v.recovery().shift().id())
                ? originals.get(v.recovery().shift().id()) + " · Called out" : DisplayText.role(v.recovery().shift()) + " coverage");
        selectedShift.setText(v == null ? "" : DisplayText.shift(v.recovery().shift()));
        selectedStatus.setText(v == null ? "" : RecoveryPresentation.status(v));
        if (v != null) PresentationCells.recoveryBadge(selectedStatus, v.recovery().status());
        selectedCandidate.setText(v == null ? "—" : CoverageText.recipients(v, names));
        selectedScore.setText(v == null ? "—" : bestScore(v));
        eligibleCount.setText(v == null ? "0" : "" + v.candidates().stream().filter(c -> c.eligibility().isEligible()).count());
    }
    private String bestScore(RecoveryView view) {
        return view.candidates().stream().filter(c -> c.eligibility().isEligible())
                .max(Comparator.comparing(c -> c.overallScore().orElseThrow()))
                .map(DisplayText::score).orElse("—");
    }
    @FXML private void initializeDemo() {
        run(() -> { context.service.initializeDemo(); return context.service.manager(); }, snapshot -> {
            render(snapshot); feedback.setText("Synthetic demo data is ready.");
        });
    }
    @FXML private void newDemoScenario() {
        var dialog = Dialogs.confirmation(page, "Create a new synthetic scenario",
                "Create new demo employees and future shifts? Previous recoveries and assignments stay saved. "
                        + "All demo hours are synthetic. Limit: 20 demos, one per minute.",
                "Create scenario", false);
        busy = true;
        ButtonType choice;
        try { choice = dialog.showAndWait().orElse(ButtonType.CANCEL); }
        finally { busy = false; }
        if (choice != ButtonType.OK) return;
        if (context.scenarioRequestId == null) context.scenarioRequestId = UUID.randomUUID().toString();
        String request = context.scenarioRequestId;
        run(() -> { context.service.newDemoScenario(request); return context.service.manager(); }, snapshot -> {
            context.scenarioRequestId = null;
            context.employeeId = null; context.offerId = null; context.recoveryId = null;
            render(snapshot);
            feedback.setText("Synthetic scenario ready. Earlier recoveries and assignments remain available.");
        });
    }
    @FXML private void previewAndCreate() {
        var p = positions.get(shiftSelector.getValue());
        if (p == null) return;
        // Preview is side-effect free. The confirmation names the atomic create+broadcast operation.
        run(() -> context.service.preview(p.shift().id()), candidates -> {
            boolean hasRecipients = candidates.stream().anyMatch(c -> c.eligibility().isEligible());
            var dialog = Dialogs.confirmation(page, "Review coverage candidates",
                    hasRecipients ? "Send local in-app offers to all fully eligible employees?"
                            : "Record this recovery for manager follow-up? No employee is currently eligible to receive an offer.",
                    hasRecipients ? "Send offers" : "Record recovery", false);
            dialog.getDialogPane().setContent(CandidateReview.content(candidates, names,
                    p.policy().accountingPeriod(), java.time.Instant.now()));
            dialog.getDialogPane().setPrefWidth(760);
            dialog.setResizable(true);
            busy = true;
            ButtonType choice;
            try { choice = dialog.showAndWait().orElse(ButtonType.CANCEL); }
            finally { busy = false; }
            if (choice == ButtonType.OK) {
                run(() -> context.service.create(p.shift().id()), result -> {
                    feedback.setText(DisplayText.result(result));
                    result.recovery().ifPresent(v -> {
                        context.recoveryId = v.recovery().id();
                        shell().showRecoveryDetail();
                    });
                });
            }
        });
    }
    @FXML private void viewRecovery() {
        var v = recoveryTable.getSelectionModel().getSelectedItem();
        if (v != null) { context.recoveryId = v.recovery().id(); shell().showRecoveryDetail(); }
    }
    @FXML private void openSchedule() { shell().showSchedule(); }
}
