package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.service.*;
import com.shiftrepair.model.ShiftOffer;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.time.Duration;
import java.util.Map;

public class IncomingShiftOfferController extends BackendScreen {
    @FXML private Node page;
    @FXML private Label offerHeading, feedback;
    private Map<String, String> names = Map.of();
    @FXML private VBox offerCard, offerContent, emptyState, confirmationBox;
    @FXML private FlowPane responseActions;
    @FXML private Label offerStatus, employeeName, shiftDate, shiftTime, shiftDuration, role, locationLabel,
            originalEmployee, timeRemaining, deadlineHint, responseMessage, confirmationSummary, demoLabel;

    @FXML private Button acceptButton, declineButton, confirmAcceptButton, doneButton, backButton;
    private RecoveryView.Offer offer;
    private com.shiftrepair.model.RecoveryRequest.Status recoveryStatus;
    private boolean confirming;
    private String outcome;
    private Runnable onBack;
    private String coveringFor;
    private javafx.animation.Timeline countdown;

    @FXML private void initialize() {
        countdown = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1), e -> updateCountdown()));
        countdown.setCycleCount(javafx.animation.Timeline.INDEFINITE);
        page.sceneProperty().addListener((o, before, after) -> { countdown.stop(); if (after != null) countdown.play(); });
        show(confirmationBox, false);
        show(offerContent, false);
        show(emptyState, true);
        acceptButton.setDisable(true);
        declineButton.setDisable(true);
        demoLabel.setText(workspaceLabel());
    }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    protected void refresh() {
        String employee = context.employeeId, id = context.offerId;
        if (employee == null || id == null) {
            responseMessage.setText("Select an employee offer first."); return;
        }
        runRefresh(() -> new OfferData(context.service.employee(employee), context.service.manager()), data -> {
            var snapshot = data.snapshot();
            names = DisplayText.names(data.manager());
            offer = snapshot.offers().stream().filter(o -> o.id().equals(id)).findFirst().orElse(null);
            coveringFor = offer == null ? null : CoverageText.originalEmployees(data.manager()).get(offer.shift().id());
            recoveryStatus = offer == null ? null : snapshot.recoveryStatuses().get(offer.recoveryId());
            render();
        });
    }
    private void render() {
        demoLabel.setText(workspaceLabel());
        show(offerContent, offer != null);
        show(emptyState, offer == null);
        show(offerStatus, offer != null);
        show(backButton, true);
        if (offer == null) { confirming = false; return; }
        boolean pending = DisplayText.actionable(offer, recoveryStatus, java.time.Instant.now());
        if (!pending) confirming = false;
        show(confirmationBox, confirming);
        show(responseActions, pending && !confirming);
        show(doneButton, !pending);
        show(backButton, pending);
        show(deadlineHint, pending);
        acceptButton.setDisable(!pending);
        declineButton.setDisable(!pending);
        confirmAcceptButton.setDisable(!pending || !confirming);
        offerStatus.setText(DisplayText.offerStatus(offer.status()));
        offerHeading.setText(offer.status() == ShiftOffer.Status.ACCEPTED ? "Shift Accepted" : "Incoming Shift Offer");
        offerStatus.getStyleClass().removeAll("status-warning", "status-success", "status-danger", "status-neutral");
        offerStatus.getStyleClass().add(pending ? "status-warning" : offer.status() == ShiftOffer.Status.ACCEPTED ? "status-success" : "status-neutral");
        employeeName.setText("For " + DisplayText.employee(offer.employeeId(), names));
        role.setText(DisplayText.role(offer.shift()));
        shiftDate.setText(DisplayText.date(offer.shift()));
        shiftTime.setText(DisplayText.times(offer.shift()));
        long minutes = Duration.between(offer.shift().window().start(), offer.shift().window().end()).toMinutes();
        shiftDuration.setText(minutes / 60 + " hr" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " min"));
        locationLabel.setText(offer.shift().locationId());
        originalEmployee.setText(coveringFor == null ? "Times shown in store local time" : "Covering for " + coveringFor);
        timeRemaining.setText(pending ? "Respond by " + DisplayText.deadline(offer.expiresAt())
                : offer.status() == ShiftOffer.Status.ACCEPTED ? "Assignment confirmed" : DisplayText.offerStatus(offer.status()));
        deadlineHint.setText(pending ? DisplayText.responseWindow(offer) + " · Respond by "
                + DisplayText.deadline(offer.expiresAt()) + " · Available until claimed" : "");
        responseMessage.setText(outcome != null ? outcome : switch (offer.status()) {
            case ACCEPTED -> "You have successfully been assigned this shift.";
            case DECLINED -> "You declined this offer.";
            case EXPIRED -> "This offer expired and can no longer be accepted.";
            case CLOSED -> recoveryStatus == com.shiftrepair.model.RecoveryRequest.Status.COVERED
                    ? "This shift is already covered."
                    : recoveryStatus == com.shiftrepair.model.RecoveryRequest.Status.CANCELLED
                    ? "Your manager cancelled the coverage request."
                    : recoveryStatus == com.shiftrepair.model.RecoveryRequest.Status.CLOSED_UNFILLED
                    ? "Your manager closed this recovery without coverage."
                    : "This offer is no longer available. Contact your manager if you need help.";
            case PENDING -> "Choose whether you can cover this shift.";
        });
        responseMessage.getStyleClass().removeAll("assignment-success", "response-message");
        responseMessage.getStyleClass().add(offer.status() == ShiftOffer.Status.ACCEPTED ? "assignment-success" : "detail-label");
        DevelopmentDiagnostics.offer(offer);
        updateCountdown();
    }
    private void updateCountdown() {
        if (offer == null || offer.status() != ShiftOffer.Status.PENDING) return;
        var now = java.time.Instant.now();
        boolean actionable = DisplayText.actionable(offer, recoveryStatus, now);
        timeRemaining.setText(actionable ? DisplayText.countdown(offer.expiresAt(), now)
                : !now.isBefore(offer.expiresAt()) ? "Expired" : "Response deadline passed or offer withdrawn");
        deadlineHint.setText(DisplayText.responseWindow(offer) + " · Respond by "
                + DisplayText.deadline(offer.expiresAt()) + " · Available until claimed");
        if (!actionable) {
            acceptButton.setDisable(true); declineButton.setDisable(true); confirmAcceptButton.setDisable(true);
            confirming = false; show(confirmationBox, false); show(responseActions, false);
        }
        // This timer only changes presentation. The backend alone expires offers and commits responses.
    }
    private String workspaceLabel() {
        if (context != null && context.service.developmentMode()) return "Development sample data";
        return context != null && context.service.demoMode() ? "Synthetic demo data"
                : "Local employee view · selection is not a secure sign-in";
    }
    @FXML private void acceptShift() {
        if (offer == null || offer.status() != ShiftOffer.Status.PENDING) return;
        confirming = true;
        confirmationSummary.setText(DisplayText.shift(offer.shift()) + "\n" + offer.shift().locationId());
        render();
    }
    @FXML private void confirmAcceptance() { if (confirming) respond(true); }
    @FXML private void cancelAcceptance() { confirming = false; render(); }
    @FXML private void declineShift() {
        if (offer == null || offer.status() != ShiftOffer.Status.PENDING) return;
        var dialog = Dialogs.confirmation(offerCard, "Decline shift offer",
                "Decline this offer? It will no longer be available to accept.", "Decline offer", true);
        if (dialog.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL) == javafx.scene.control.ButtonType.OK) respond(false);
    }
    private void respond(boolean accept) {
        if (offer == null || offer.status() != ShiftOffer.Status.PENDING) return;
        String employee = context.employeeId, id = offer.id();
        run(() -> {
            var result = context.service.respond(employee, id, accept);
            return new Response(result, context.service.employee(employee));
        }, response -> {
            confirming = false;
            outcome = DisplayText.result(response.result());
            offer = response.snapshot().offers().stream().filter(o -> o.id().equals(id)).findFirst().orElse(null);
            recoveryStatus = offer == null ? null : response.snapshot().recoveryStatuses().get(offer.recoveryId());
            render();
        });
    }
    private record Response(RecoveryService.Result result, ApplicationService.EmployeeSnapshot snapshot) { }
    private record OfferData(ApplicationService.EmployeeSnapshot snapshot, ApplicationService.ManagerSnapshot manager) { }
    @FXML private void dismissOffer() { backToEmployeeView(); }
    @FXML private void backToEmployeeView() { if (onBack != null) onBack.run(); }
    public void setOnBack(Runnable handler) { onBack = handler; }
    private static void show(Node node, boolean visible) { node.setVisible(visible); node.setManaged(visible); }
}
