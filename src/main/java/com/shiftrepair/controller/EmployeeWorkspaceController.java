package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.model.*;
import com.shiftrepair.service.RecoveryView;
import com.shiftrepair.theme.ThemeManager;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/** Authenticated, read-only personal views plus employee-scoped offer responses. */
public final class EmployeeWorkspaceController {
    @FXML private BorderPane root;
    @FXML private ScrollPane contentScroll;
    @FXML private Button overviewButton, scheduleButton, offersButton, detailsButton, themeToggleButton;
    @FXML private MenuButton accountMenu;
    @FXML private Label pageTitle, feedback;
    @FXML private VBox overviewPage, schedulePage, offersPage, detailsPage;
    @FXML private Label profileName, overviewEmployment, nextShift, upcomingCount, pendingCount;
    @FXML private DatePicker scheduleDaySelector;
    @FXML private Label scheduleCount;
    @FXML private VBox scheduleRows;
    @FXML private FlowPane offerRows;
    @FXML private Label offerEmpty;
    @FXML private VBox offerDetail;
    @FXML private Label offerRole, offerDate, offerTime, offerLocation, offerStatus, offerMessage, countdown, deadline;
    @FXML private Button acceptButton, declineButton;
    @FXML private Label detailsName, detailsStatus, qualifications, availability, scheduledHours, hours, policy;

    private ApplicationContext context;
    private Timeline refreshTimer, countdownTimer;
    private boolean busy;
    private String selectedOfferId;
    private Employee profile;
    private ApplicationService.EmployeeSnapshot snapshot;
    private List<OperationalData.Hours> hourRecords = List.of();
    private Optional<OperationalData.Settings> settings = Optional.empty();

    private record Data(Employee profile, ApplicationService.EmployeeSnapshot snapshot,
                        List<OperationalData.Hours> hours, Optional<OperationalData.Settings> settings) { }

    @FXML private void initialize() {
        scheduleDaySelector.setValue(LocalDate.now(DisplayText.ZONE));
        scheduleDaySelector.valueProperty().addListener((o, before, after) -> { if (after != null) renderSchedule(); });
        acceptButton.setDisable(true); declineButton.setDisable(true);
        feedback.managedProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.visibleProperty().bind(feedback.managedProperty());
    }

    public void connect(ApplicationContext context) {
        this.context = context;
        accountMenu.setText(context.session.displayName());
        themeToggleButton.setText(ThemeManager.getCurrentMode() == ThemeManager.Mode.LIGHT ? "☾" : "☀");
        showOverview();
        refreshTimer = new Timeline(new KeyFrame(Duration.seconds(5), e -> refresh()));
        refreshTimer.setCycleCount(Timeline.INDEFINITE);
        countdownTimer = new Timeline(new KeyFrame(Duration.seconds(1), e -> updateCountdown()));
        countdownTimer.setCycleCount(Timeline.INDEFINITE);
        root.sceneProperty().addListener((o, before, after) -> {
            stopTimers();
            if (after != null) startTimers();
        });
        // App connects after constructing Scene, so the initial attachment may already have happened.
        if (root.getScene() != null) startTimers();
    }

    private void startTimers() {
        refresh();
        refreshTimer.play();
        countdownTimer.play();
    }
    private void stopTimers() {
        if (refreshTimer != null) refreshTimer.stop();
        if (countdownTimer != null) countdownTimer.stop();
    }

    private void refresh() {
        if (busy || context == null || context.session == null || root.getScene() == null) return;
        busy = true;
        var session = context.session;
        context.submit(() -> {
            var access = context.auth.employee(session);
            return new Data(access.profile(), access.snapshot(), access.checkedHours(), access.companyHoursPolicy());
        }, data -> {
            busy = false;
            if (context.session != session || root.getScene() == null) return;
            profile = data.profile(); snapshot = data.snapshot(); hourRecords = data.hours(); settings = data.settings();
            renderOverview(); renderSchedule(); renderOffers(); renderDetails();
        }, error -> {
            busy = false;
            if (context.session != session || root.getScene() == null) return;
            if (error instanceof SecurityException || error.getCause() instanceof SecurityException) {
                stopTimers();
                if (context.logoutAction != null) context.logoutAction.run();
            } else feedback.setText("Could not refresh your workspace. Try again.");
        });
    }

    private void renderOverview() {
        if (profile == null || snapshot == null) return;
        Instant now = Instant.now();
        profileName.setText(profile.name());
        overviewEmployment.setText(profile.status() == Employee.EmploymentStatus.ACTIVE ? "Active employee" : "Inactive employee");
        nextShift.setText(EmployeePresentation.nextAssigned(snapshot.assignments(), now)
                .map(s -> DisplayText.role(s) + "  •  " + DisplayText.date(s) + "  •  " + DisplayText.times(s)
                        + "\n" + s.locationId())
                .orElse("No shifts currently assigned. Check with your manager if you expected a shift."));
        upcomingCount.setText(Long.toString(EmployeePresentation.upcomingCount(snapshot.assignments(), now)));
        pendingCount.setText(Long.toString(snapshot.offers().stream()
                .filter(o -> DisplayText.actionable(o, snapshot.recoveryStatuses().get(o.recoveryId()), now)).count()));
    }

    private void renderSchedule() {
        if (snapshot == null || scheduleDaySelector.getValue() == null) return;
        var shifts = EmployeePresentation.assignedOn(snapshot.assignments(), scheduleDaySelector.getValue());
        scheduleCount.setText(shifts.size() == 1 ? "1 assigned shift" : shifts.size() + " assigned shifts");
        scheduleRows.getChildren().clear();
        if (shifts.isEmpty()) {
            var empty = new Label(snapshot.assignments().isEmpty()
                    ? "No shifts currently assigned. Check with your manager if you expected a shift."
                    : "No shifts assigned on this date.");
            empty.setWrapText(true); empty.getStyleClass().add("detail-label");
            scheduleRows.getChildren().add(empty);
            return;
        }
        for (Shift shift : shifts) {
            var role = new Label(DisplayText.role(shift)); role.getStyleClass().add("selection-title");
            var detail = new Label(DisplayText.date(shift) + "  •  " + DisplayText.times(shift)
                    + "\n" + shift.locationId() + "  •  Assigned");
            detail.setWrapText(true); detail.getStyleClass().add("detail-label");
            var row = new VBox(5, role, detail); row.getStyleClass().add("employee-shift-row");
            scheduleRows.getChildren().add(row);
        }
    }

    private void renderOffers() {
        if (snapshot == null) return;
        var ordered = snapshot.offers().stream().sorted(Comparator.comparing(RecoveryView.Offer::createdAt).reversed()).toList();
        if (selectedOfferId == null || ordered.stream().noneMatch(o -> o.id().equals(selectedOfferId))) {
            selectedOfferId = ordered.stream().filter(o -> DisplayText.actionable(o,
                    snapshot.recoveryStatuses().get(o.recoveryId()), Instant.now()))
                    .findFirst().or(() -> ordered.stream().findFirst()).map(RecoveryView.Offer::id).orElse(null);
        }
        offerRows.getChildren().clear();
        offerEmpty.setVisible(ordered.isEmpty()); offerEmpty.setManaged(ordered.isEmpty());
        for (var offer : ordered) {
            var button = new Button(DisplayText.role(offer.shift()) + "\n" + DisplayText.date(offer.shift())
                    + "  •  " + EmployeePresentation.offerStatus(offer, snapshot.recoveryStatuses(), Instant.now()));
            button.setWrapText(true); button.setMinWidth(250); button.setPrefWidth(290);
            button.getStyleClass().add("employee-offer-choice");
            if (offer.id().equals(selectedOfferId)) button.getStyleClass().add("selected");
            button.setOnAction(e -> { selectedOfferId = offer.id(); renderOffers(); });
            offerRows.getChildren().add(button);
        }
        showOffer(ordered.stream().filter(o -> o.id().equals(selectedOfferId)).findFirst().orElse(null));
        renderOverview();
    }

    private void showOffer(RecoveryView.Offer offer) {
        offerDetail.setVisible(offer != null); offerDetail.setManaged(offer != null);
        if (offer == null) { acceptButton.setDisable(true); declineButton.setDisable(true); return; }
        offerRole.setText(DisplayText.role(offer.shift()));
        offerDate.setText(DisplayText.date(offer.shift()));
        offerTime.setText(DisplayText.times(offer.shift()));
        offerLocation.setText(offer.shift().locationId());
        deadline.setText(DisplayText.responseWindow(offer) + "  •  Respond by " + DisplayText.deadline(offer.expiresAt()));
        updateCountdown();
    }

    private void updateCountdown() {
        if (snapshot == null || selectedOfferId == null || root.getScene() == null) return;
        var offer = snapshot.offers().stream().filter(o -> o.id().equals(selectedOfferId)).findFirst().orElse(null);
        if (offer == null) return;
        Instant now = Instant.now();
        boolean active = DisplayText.actionable(offer, snapshot.recoveryStatuses().get(offer.recoveryId()), now);
        String status = EmployeePresentation.offerStatus(offer, snapshot.recoveryStatuses(), now);
        offerStatus.setText(status);
        offerStatus.getStyleClass().removeAll("status-warning", "status-success", "status-neutral");
        offerStatus.getStyleClass().add(active ? "status-warning"
                : offer.status() == ShiftOffer.Status.ACCEPTED ? "status-success" : "status-neutral");
        countdown.setText(active ? DisplayText.countdown(offer.expiresAt(), now) : status);
        offerMessage.setText(active ? "Can you cover this shift? Respond before the deadline."
                : switch (offer.status()) {
                    case ACCEPTED -> "You accepted this shift. It is now in My Schedule.";
                    case DECLINED -> "You declined this offer.";
                    case EXPIRED -> "The response deadline passed. This offer cannot be accepted.";
                    case CLOSED -> snapshot.recoveryStatuses().get(offer.recoveryId()) == RecoveryRequest.Status.COVERED
                            ? "Another employee covered this shift." : "This offer is no longer available.";
                    case PENDING -> status.equals("Expired") ? "The response deadline passed. This offer cannot be accepted."
                            : "This offer is no longer available.";
                });
        acceptButton.setDisable(!active || busy); declineButton.setDisable(!active || busy);
        // The offer card's saved deadline remains unchanged. A separate refresh retrieves manager-side changes.
    }

    private void renderDetails() {
        if (profile == null || snapshot == null) return;
        detailsName.setText(profile.name());
        detailsStatus.setText(profile.status() == Employee.EmploymentStatus.ACTIVE ? "Active employment" : "Inactive employment");
        qualifications.setText(profile.qualifications().isEmpty() ? "No qualifications recorded"
                : profile.qualifications().stream().map(q -> {
                    String type = q.qualification().type().name().toLowerCase(java.util.Locale.ROOT);
                    return Character.toUpperCase(type.charAt(0)) + type.substring(1) + ": " + q.qualification().code()
                            + q.expiresAt().map(t -> "  •  Expires " + DisplayText.deadline(t)).orElse("");
                }).sorted().collect(Collectors.joining("\n")));
        availability.setText(profile.availability().windows().isEmpty() ? "No availability recorded"
                : profile.availability().windows().stream().sorted(Comparator.comparing(TimeWindow::start))
                .map(w -> DisplayText.deadline(w.start()) + "  –  " + DisplayText.deadline(w.end()))
                .collect(Collectors.joining("\n")));
        if (settings.isEmpty()) {
            scheduledHours.setText("Company workweek not configured.");
            policy.setText("Ask your manager about the company hours policy.");
        } else {
            var company = settings.orElseThrow();
            var period = company.period(Instant.now());
            BigDecimal planned = EmployeePresentation.scheduledHours(snapshot.assignments(), period);
            scheduledHours.setText(planned.stripTrailingZeros().toPlainString() + " h assigned this company workweek\n"
                    + DisplayText.deadline(period.start()) + "  –  " + DisplayText.deadline(period.end()));
            policy.setText("Workweek begins " + company.weekStarts().toString().toLowerCase(java.util.Locale.ROOT)
                    + ". Regular-hours threshold: " + company.threshold().stripTrailingZeros().toPlainString()
                    + " h. Overtime: " + switch (company.overtimeMode()) {
                        case PROHIBITED -> "prohibited";
                        case MANAGER_APPROVAL_REQUIRED -> "manager approval required";
                        case PERMITTED -> "permitted";
                    } + ".");
        }
        var relevant = settings.isEmpty() ? hourRecords : hourRecords.stream()
                .filter(h -> h.period().equals(settings.orElseThrow().period(Instant.now()))).toList();
        hours.setText(relevant.isEmpty() ? "No checked work-hours record for this workweek."
                : relevant.stream().sorted(Comparator.comparing(OperationalData.Hours::recordedAt).reversed())
                .map(h -> h.actual().stripTrailingZeros().toPlainString() + " h recorded as worked\nChecked through "
                        + DisplayText.deadline(h.through()) + "\nRecorded " + DisplayText.deadline(h.recordedAt()))
                .collect(Collectors.joining("\n\n")));
    }

    private void showPage(String title, VBox page, Button button) {
        if (context == null || context.session == null) return;
        context.auth.employee(context.session);
        for (var view : List.of(overviewPage, schedulePage, offersPage, detailsPage)) {
            view.setVisible(view == page); view.setManaged(view == page);
        }
        for (var nav : List.of(overviewButton, scheduleButton, offersButton, detailsButton))
            nav.getStyleClass().remove("active");
        button.getStyleClass().add("active");
        pageTitle.setText(title);
        contentScroll.setVvalue(0);
    }
    @FXML private void showOverview() { showPage("Overview", overviewPage, overviewButton); }
    @FXML private void showSchedule() { showPage("My Schedule", schedulePage, scheduleButton); }
    @FXML private void showOffers() { showPage("Shift Offers", offersPage, offersButton); }
    @FXML private void showDetails() { showPage("My Details", detailsPage, detailsButton); }
    @FXML private void previousDay() { scheduleDaySelector.setValue(scheduleDaySelector.getValue().minusDays(1)); }
    @FXML private void nextDay() { scheduleDaySelector.setValue(scheduleDaySelector.getValue().plusDays(1)); }
    @FXML private void acceptOffer() { respond(true); }
    @FXML private void declineOffer() { respond(false); }

    private void respond(boolean accept) {
        if (busy || snapshot == null || selectedOfferId == null) return;
        var offer = snapshot.offers().stream().filter(o -> o.id().equals(selectedOfferId)).findFirst().orElse(null);
        if (offer == null || !DisplayText.actionable(offer, snapshot.recoveryStatuses().get(offer.recoveryId()), Instant.now())) return;
        var confirmation = Dialogs.confirmation(root, accept ? "Accept shift offer" : "Decline shift offer",
                accept ? "Accept this shift and add it to your assignments?" : "Decline this offer?",
                accept ? "Accept offer" : "Decline offer", !accept);
        if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        busy = true; acceptButton.setDisable(true); declineButton.setDisable(true);
        var session = context.session;
        context.submit(() -> context.auth.employee(session).respond(offer.id(), accept), result -> {
            busy = false;
            if (context.session != session || root.getScene() == null) return;
            feedback.setText(DisplayText.result(result));
            refresh();
        }, error -> {
            busy = false;
            if (context.session != session || root.getScene() == null) return;
            if (error instanceof SecurityException || error.getCause() instanceof SecurityException) {
                stopTimers(); if (context.logoutAction != null) context.logoutAction.run();
            } else { feedback.setText(DisplayText.failure(error)); refresh(); }
        });
    }
    @FXML private void toggleTheme() {
        ThemeManager.toggle(root.getScene());
        themeToggleButton.setText(ThemeManager.getCurrentMode() == ThemeManager.Mode.LIGHT ? "☾" : "☀");
    }
    @FXML private void logout() { stopTimers(); if (context.logoutAction != null) context.logoutAction.run(); }
}
