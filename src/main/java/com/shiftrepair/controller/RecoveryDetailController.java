package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.service.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;

public class RecoveryDetailController extends BackendScreen {
    @FXML private Node page;
    @FXML private Label recoveryStatus, currentOffer, flowOffer, flowResult, feedback, shiftIdentity, shiftSummary, eligibleCount, deadline;
    @FXML private Button cancelButton;
    @FXML private Button approvalButton;
    @FXML private Button reviewCandidatesButton, updateHoursButton;
    @FXML private Button manualCoverageButton, closeUnfilledButton;
    private static final String STALE_HOURS = "Some employee work-hour records need updating before those employees can receive offers. Use Review employee work hours, then Review candidates for this recovery.";
    private com.shiftrepair.model.Shift approvalShift;
    @FXML private Label approvalNotice, dataLabel, calloutSummary;
    @FXML private Label flowCallout, flowCandidates;
    private List<OperationalData.Callout> callouts = List.of();
    @FXML private TableView<ScoringResult> candidateTable;
    @FXML private TableView<ScoringResult> approvalTable;
    @FXML private TableColumn<ScoringResult,String> approvalEmployeeColumn, approvalScoreColumn, approvalReasonColumn;
    @FXML private TableColumn<ScoringResult,String> rankColumn, candidateColumn, scoreColumn, candidateStatusColumn, availabilityColumn, overtimeColumn;
    private List<RecoveryView.Offer> offers = List.of();
    private Map<String, String> names = Map.of();
    private Set<String> recordedApprovals = Set.of();
    private boolean approvalsEditable;
    @FXML private void initialize() {
        recoveryStatus.setText("No recovery selected");
        currentOffer.setText("");
        flowResult.setText("Select a recovery from Recoveries.");
        cancelButton.setDisable(true);
        approvalButton.setDisable(true);
        reviewCandidatesButton.setDisable(true); updateHoursButton.setDisable(true);
        manualCoverageButton.setDisable(true); closeUnfilledButton.setDisable(true);
        rankColumn.setCellValueFactory(c -> text("-"));
        candidateColumn.setCellValueFactory(c -> text(DisplayText.employee(c.getValue().employeeId(), names)));
        scoreColumn.setCellValueFactory(c -> text(DisplayText.score(c.getValue())));
        candidateStatusColumn.setCellValueFactory(c -> text(DisplayText.eligibility(c.getValue())));
        availabilityColumn.setCellValueFactory(c -> text(offers.stream().filter(o -> o.employeeId().equals(c.getValue().employeeId()))
                .max(Comparator.comparing(RecoveryView.Offer::createdAt).thenComparing(RecoveryView.Offer::id))
                .map(o -> DisplayText.offerStatus(o.status())).orElse("Not offered")));
        overtimeColumn.setCellValueFactory(c -> text(DisplayText.summary(c.getValue())));
        candidateTable.setRowFactory(table -> {
            var row = new TableRow<ScoringResult>();
            row.itemProperty().addListener((o,a,b) -> row.setTooltip(b == null ? null : new Tooltip(DisplayText.summary(b)
                    + (recordedApprovals.contains(b.employeeId()) ? " Select this employee to update the recorded overtime decision." : ""))));
            return row;
        });
        candidateTable.setPlaceholder(new Label("No candidates."));
        approvalEmployeeColumn.setCellValueFactory(c -> text(DisplayText.employee(c.getValue().employeeId(), names)));
        approvalScoreColumn.setCellValueFactory(c -> text(DisplayText.score(c.getValue())));
        approvalReasonColumn.setCellValueFactory(c -> text(DisplayText.summary(c.getValue())));
        approvalTable.setPlaceholder(new Label("No candidates awaiting approval."));
        candidateTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        approvalTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        List.of(rankColumn, candidateColumn, scoreColumn, candidateStatusColumn, availabilityColumn, overtimeColumn,
                approvalEmployeeColumn, approvalScoreColumn, approvalReasonColumn).forEach(PresentationCells::wrap);
        PresentationCells.badge(candidateStatusColumn); PresentationCells.badge(availabilityColumn);
        candidateTable.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (b != null) approvalTable.getSelectionModel().clearSelection();
            updateApprovalAction();
            updateManualAction();
        });
        approvalTable.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (b != null) candidateTable.getSelectionModel().clearSelection();
            updateApprovalAction();
            updateManualAction();
        });
    }
    private SimpleStringProperty text(String value) { return new SimpleStringProperty(value); }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    private record Data(ApplicationService.ManagerSnapshot manager, List<com.shiftrepair.model.OvertimeApproval> approvals) { }
    protected void refresh() {
        String id = context.recoveryId;
        runRefresh(() -> new Data(context.service.manager(), context.service.demoMode() ? List.of()
                : context.service.local().recoveryData().approvals()), data -> {
            var snapshot = data.manager();
            names = DisplayText.names(snapshot);
            callouts = snapshot.callouts();
            var view = snapshot.recoveries().stream().filter(v -> v.recovery().id().equals(id)).findFirst();
            if (view.isEmpty()) {
                feedback.setText("Choose a recovery in Recoveries."); cancelButton.setDisable(true);
                approvalsEditable = false; updateApprovalAction(); reviewCandidatesButton.setDisable(true); updateHoursButton.setDisable(true);
                manualCoverageButton.setDisable(true); closeUnfilledButton.setDisable(true); return;
            }
            recordedApprovals = data.approvals().stream().filter(a -> a.shiftId().equals(view.get().recovery().shift().id()))
                    .map(com.shiftrepair.model.OvertimeApproval::employeeId).collect(java.util.stream.Collectors.toSet());
            render(view.get());
        });
    }
    private void render(RecoveryView v) {
        approvalShift = v.recovery().shift();
        boolean local = !context.service.demoMode();
        approvalsEditable = local && OperationsSnapshot.active(v);
        for (var button : List.of(reviewCandidatesButton, updateHoursButton)) {
            button.setVisible(approvalsEditable); button.setManaged(approvalsEditable);
        }
        reviewCandidatesButton.setDisable(!approvalsEditable || !v.recovery().shift().window().start().isAfter(java.time.Instant.now()));
        reviewCandidatesButton.setTooltip(reviewCandidatesButton.isDisable()
                ? new Tooltip("Only active recoveries for future shifts can be reviewed.") : null);
        updateHoursButton.setDisable(!local || !OperationsSnapshot.active(v));
        manualCoverageButton.setVisible(local); manualCoverageButton.setManaged(local);
        closeUnfilledButton.setVisible(local); closeUnfilledButton.setManaged(local);
        closeUnfilledButton.setDisable(!approvalsEditable);
        boolean staleHours = v.candidates().stream().anyMatch(DisplayText::needsHoursUpdate);
        boolean missingHours = v.candidates().stream().anyMatch(DisplayText::needsTargetWeekHours);
        if (OperationsSnapshot.active(v) && missingHours) feedback.setText(RecoveryPresentation.nextStep(v, names));
        else if (OperationsSnapshot.active(v) && staleHours) feedback.setText(STALE_HOURS);
        else if (RecoveryPresentation.newOfferCandidatesAvailable(v))
            feedback.setText(RecoveryPresentation.nextStep(v, names));
        else if (feedback.getText().equals(STALE_HOURS)) feedback.setText("");
        approvalButton.setVisible(local); approvalButton.setManaged(local);
        approvalNotice.setText(local ? "A valid overtime approval and manager-confirmed candidate review are required before a new offer is sent. A manager decision does not change actual hours worked."
                : "These employees receive no offers until valid approval is recorded. Approval entry is not available in this demo.");
        dataLabel.setText(context.service.developmentMode() ? "Development sample data" : local ? "Local manager-maintained shift" : "Synthetic classroom shift");
        dataLabel.setVisible(!context.service.developmentMode());
        calloutSummary.setText(callouts.stream().filter(c -> c.originalShift().id().equals(v.recovery().shift().id())).findFirst()
                .map(c -> "Originally assigned to " + DisplayText.employee(c.originalShift().assignedEmployeeId().orElseThrow(), names)
                        + "\nCallout reported " + DisplayText.deadline(c.reportedAt()) + " · " + c.reason()).orElse(""));
        calloutSummary.setVisible(!calloutSummary.getText().isEmpty()); calloutSummary.setManaged(calloutSummary.isVisible());
        shiftIdentity.setText(callouts.stream().filter(c -> c.originalShift().id().equals(v.recovery().shift().id())).findFirst()
                .map(c -> DisplayText.employee(c.originalShift().assignedEmployeeId().orElseThrow(), names)).orElse("Shift coverage"));
        shiftSummary.setText(DisplayText.role(v.recovery().shift()) + " · " + DisplayText.shift(v.recovery().shift()));
        recoveryStatus.setText(RecoveryPresentation.status(v));
        PresentationCells.recoveryBadge(recoveryStatus, v.recovery().status());
        offers = v.offers();
        candidateTable.getItems().setAll(v.candidates().stream()
                .filter(c -> c.eligibility().status() != EligibilityResult.Status.REQUIRES_APPROVAL).toList());
        approvalTable.getItems().setAll(v.candidates().stream()
                .filter(c -> c.eligibility().status() == EligibilityResult.Status.REQUIRES_APPROVAL).toList());
        if (local && !OperationsSnapshot.active(v)) approvalNotice.setText("This recovery is closed; overtime decisions are no longer available.");
        else if (staleHours) approvalNotice.setText("Update checked work-hour records before overtime eligibility can be determined.");
        else if (local && approvalTable.getItems().isEmpty() && recordedApprovals.isEmpty())
            approvalNotice.setText("No overtime approval is currently required.");
        updateApprovalAction();
        updateManualAction();
        candidateTable.refresh();
        eligibleCount.setText("" + v.candidates().stream().filter(c -> c.eligibility().isEligible()).count());
        currentOffer.setText(RecoveryPresentation.summary(v, names));
        flowOffer.setText(offers.stream().map(o -> DisplayText.employee(o.employeeId(), names) + ": " + DisplayText.offerStatus(o.status()))
                .collect(java.util.stream.Collectors.joining("\n")));
        flowResult.setText(v.assignment().map(s -> RecoveryPresentation.status(v) + " — " + DisplayText.employee(s.assignedEmployeeId().orElseThrow(), names))
                .orElse(RecoveryPresentation.status(v) + (OperationsSnapshot.active(v) ? " · Coverage needed" : "")));
        stage(flowCallout, "Callout recorded", !calloutSummary.getText().isEmpty());
        if (calloutSummary.getText().isEmpty()) stage(flowCallout, "Uncovered shift recorded", v.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.CREATED));
        stage(flowCandidates, "Candidates reviewed · " + v.candidates().stream().filter(c -> c.eligibility().isEligible()).count() + " eligible",
                v.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.CANDIDATES_EVALUATED));
        boolean offersSent = v.events().stream().anyMatch(e -> e.type() == RecoveryView.EventType.OFFER_CREATED);
        stage(flowOffer, offersSent ? "Offers sent" + (flowOffer.getText().isEmpty() ? "" : " · " + flowOffer.getText()) : "No offers sent", offersSent);
        if (offersSent && offers.stream().anyMatch(o -> o.status() == com.shiftrepair.model.ShiftOffer.Status.PENDING))
            flowOffer.getStyleClass().setAll("flow-step", "flow-current");
        stage(flowResult, flowResult.getText(), v.assignment().isPresent() || v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.CANCELLED
                || v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.CLOSED_UNFILLED);
        if (OperationsSnapshot.active(v) && RecoveryPresentation.count(v, com.shiftrepair.model.ShiftOffer.Status.PENDING) == 0)
            flowResult.getStyleClass().setAll("flow-step", "flow-current");
        DevelopmentDiagnostics.recovery(v);
        deadline.setText(offers.stream().filter(o -> o.status() == com.shiftrepair.model.ShiftOffer.Status.PENDING)
                .min(Comparator.comparing(RecoveryView.Offer::expiresAt))
                .map(o -> DisplayText.responseWindow(o) + " · Respond by " + DisplayText.deadline(o.expiresAt()))
                .orElse("No active deadline"));
        cancelButton.setDisable(v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.COVERED
                || v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.CANCELLED
                || v.recovery().status() == com.shiftrepair.model.RecoveryRequest.Status.CLOSED_UNFILLED);
    }
    private void stage(Label label, String text, boolean complete) {
        label.setText(text); label.getStyleClass().setAll("flow-step", complete ? "flow-complete" : "flow-next");
    }
    private ScoringResult approvalCandidate() {
        var selected = approvalTable.getSelectionModel().getSelectedItem();
        return selected == null ? candidateTable.getSelectionModel().getSelectedItem() : selected;
    }
    private void updateApprovalAction() {
        var selected = approvalCandidate();
        approvalButton.setDisable(!approvalsEditable || selected == null
                || selected.eligibility().status() != EligibilityResult.Status.REQUIRES_APPROVAL && !recordedApprovals.contains(selected.employeeId()));
    }
    private void updateManualAction() {
        var selected = approvalCandidate();
        manualCoverageButton.setDisable(!approvalsEditable || approvalShift == null
                || !approvalShift.window().start().isAfter(java.time.Instant.now()) || selected == null
                || !selected.eligibility().isEligible());
    }
    private boolean confirm(String title, String message) {
        var dialog = Dialogs.confirmation(page, title, message,
                title.contains("unfilled") ? "Close as unfilled" : title.contains("Cancel") ? "Cancel recovery" : "Record coverage", true);
        return dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }
    @FXML private void recordManualCoverage() {
        var selected = approvalCandidate();
        if (manualCoverageButton.isDisable() || selected == null) return;
        String employeeId = selected.employeeId();
        LocalForms.manualCoverage(page, DisplayText.employee(employeeId, names), approvalShift).ifPresent(reason -> {
            run(() -> context.service.local().manualCover(context.recoveryId, employeeId, reason), result -> {
                result.recovery().ifPresent(this::render); feedback.setText(DisplayText.result(result));
            });
        });
    }
    @FXML private void closeAsUnfilled() {
        if (closeUnfilledButton.isDisable()) return;
        LocalForms.unfilledReason(page, approvalShift).ifPresent(reason -> {
            run(() -> context.service.local().closeUnfilled(context.recoveryId, reason), result -> {
                result.recovery().ifPresent(this::render); feedback.setText(DisplayText.result(result));
            });
        });
    }
    @FXML private void cancelRecovery() {
        if (!confirm("Cancel recovery", "Cancel this recovery? Outstanding offers will be withdrawn and the decision will be recorded.")) return;
        String id = context.recoveryId;
        run(() -> context.service.cancel(id), result -> {
            result.recovery().ifPresent(this::render);
            feedback.setText(DisplayText.result(result));
        });
    }
    @FXML private void backToDashboard() { shell().showRecoveries(); }
    @FXML private void updateCheckedHours() {
        var candidate = approvalCandidate();
        if (candidate != null) context.directoryEmployeeId = candidate.employeeId();
        shell().showEmployees();
    }
    @FXML private void reviewCandidates() {
        String id = context.recoveryId;
        run(() -> context.service.local().previewRecovery(id), candidates -> {
            boolean hasRecipients = candidates.stream().anyMatch(c -> c.eligibility().isEligible());
            var dialog = Dialogs.confirmation(page, "Review recovery candidates",
                    hasRecipients ? "Reevaluate this recovery and send offers to fully eligible employees not previously offered this shift?"
                            : "Reevaluate this recovery. No employee is currently eligible to receive an offer.",
                    hasRecipients ? "Send offers" : "Recheck candidates", false);
            var targetWeek = callouts.stream().filter(c -> c.originalShift().id().equals(approvalShift.id()))
                    .findFirst().map(c -> c.policy().accountingPeriod()).orElse(null);
            dialog.getDialogPane().setContent(CandidateReview.content(candidates, names,
                    targetWeek, java.time.Instant.now()));
            dialog.getDialogPane().setPrefWidth(760);
            dialog.setResizable(true);
            busy = true;
            ButtonType choice;
            try { choice = dialog.showAndWait().orElse(ButtonType.CANCEL); }
            finally { busy = false; }
            if (choice == ButtonType.OK) run(() -> context.service.local().reevaluateRecovery(id), result -> {
                result.recovery().ifPresent(this::render); feedback.setText(DisplayText.result(result));
                result.recovery().filter(v -> v.candidates().stream().anyMatch(DisplayText::needsTargetWeekHours))
                        .ifPresent(v -> feedback.setText(RecoveryPresentation.nextStep(v, names)));
                if (result.recovery().stream().flatMap(v -> v.candidates().stream()).anyMatch(DisplayText::needsHoursUpdate)) feedback.setText(STALE_HOURS);
            });
        });
    }
    @FXML private void recordApproval() {
        var candidate = approvalCandidate();
        if (approvalButton.isDisable() || candidate == null) { feedback.setText("Select an employee awaiting approval or with a recorded overtime decision."); return; }
        LocalForms.approval(page, DisplayText.employee(candidate.employeeId(), names), approvalShift).ifPresent(value -> run(() -> context.service.local().recordApproval(context.recoveryId,
                candidate.employeeId(), value.hours(), value.decision(), value.reason()), result -> {
            feedback.setText(DisplayText.result(result)); refresh();
        }));
    }
}
