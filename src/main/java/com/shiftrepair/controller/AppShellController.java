package com.shiftrepair.controller;

import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.layout.BorderPane;
import com.shiftrepair.theme.ThemeManager;
import com.shiftrepair.application.ApplicationContext;

import java.io.IOException;

public class AppShellController {
    private ApplicationContext context;

    public void connect(ApplicationContext context) {
        this.context = context;
        if (context.session != null) {
            context.auth.manager(context.session);
            accountMenu.setText(context.session.displayName());
            accountMenu.setVisible(true); accountMenu.setManaged(true);
            accountsButton.setVisible(true); accountsButton.setManaged(true);
            employeeViewButton.setVisible(false); employeeViewButton.setManaged(false);
        }
        if (showTestSessionControl(context.service.developmentMode(), Boolean.getBoolean("shiftrepair.presentation"))) {
            var help = new Button("New Test Session…");
            help.getStyleClass().add("secondary-button");
            help.setId("newTestSessionHelp");
            help.setOnAction(event -> showNewSessionInstructions());
            ((javafx.scene.layout.HBox)shell.getTop()).getChildren().add(help);
        }
        showDashboard();
    }

    static boolean showTestSessionControl(boolean development, boolean presentation) {
        return development && !presentation;
    }

    private void showNewSessionInstructions() {
        var dialog = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
        dialog.initOwner(shell.getScene().getWindow());
        dialog.setTitle("New Test Session");
        dialog.setHeaderText("Start a separate development session");
        var instructions = new Label("Close ShiftRepair, then run this command in the project terminal.\n"
                + "Running it creates a new populated session; previous results are preserved.\n"
                + "Start the demonstration promptly: checked hours remain fresh for two hours.\n"
                + "To reopen the same session later, omit the new-session option.");
        instructions.setWrapText(true);
        instructions.getStyleClass().add("detail-label");
        var command = new javafx.scene.control.TextField("mvn -Pdevelopment \"-Dshiftrepair.dev.new=true\" javafx:run");
        command.setEditable(false);
        command.setId("newTestSessionCommand");
        dialog.getDialogPane().setContent(new javafx.scene.layout.VBox(12, instructions, command));
        dialog.getDialogPane().setPrefWidth(580);
        dialog.getDialogPane().getStyleClass().addAll("app-shell", "candidate-dialog", "local-entry");
        dialog.getDialogPane().getStylesheets().addAll(shell.getScene().getStylesheets());
        dialog.showAndWait();
    }

    @FXML
    private BorderPane shell;

    @FXML
    private Label pageTitle;

    @FXML
    private Button dashboardButton;

    @FXML
    private Button scheduleButton;

    @FXML
    private Button recoveriesButton;

    @FXML
    private Button employeesButton;

    @FXML
    private Button employeeViewButton;
    @FXML private Button accountsButton;
    @FXML private MenuButton accountMenu;

    @FXML
    private Button themeToggleButton;

    @FXML
    private void initialize() {
        shell.setUserData(this);
    }

    @FXML
    public void showDashboard() {
        if (!authorized()) return;
        showPage("Dashboard", "/com/shiftrepair/fxml/dashboard-placeholder.fxml", dashboardButton);
    }

    @FXML
    private void toggleTheme() {
        ThemeManager.toggle(themeToggleButton.getScene());
        themeToggleButton.setText(ThemeManager.getCurrentMode() == ThemeManager.Mode.LIGHT ? "☾" : "☀");
    }

    public void showRecoveryDetail() {
        if (!authorized()) return;
        showPage("Recovery Detail", "/com/shiftrepair/fxml/recovery-detail.fxml", recoveriesButton);
    }

    @FXML
    public void showSchedule() {
        if (!authorized()) return;
        showPage("Schedule", "/com/shiftrepair/fxml/schedule-placeholder.fxml", scheduleButton);
    }

    @FXML
    public void showRecoveries() {
        if (!authorized()) return;
        showPage("Recoveries", "/com/shiftrepair/fxml/recoveries-placeholder.fxml", recoveriesButton);
    }

    @FXML
    public void showEmployees() {
        if (!authorized()) return;
        showPage("Employees", "/com/shiftrepair/fxml/employees-placeholder.fxml", employeesButton);
    }

    @FXML
    private void showEmployeeView() {
        showEmployeeViewPage();
    }

    public void showEmployeeViewPage() {
        if (context.auth != null) return;
        showPage("Employee View", "/com/shiftrepair/fxml/employee-view-placeholder.fxml", employeeViewButton);
    }
    @FXML public void showAccounts() {
        if (!authorized()) return;
        showPage("Accounts", "/com/shiftrepair/fxml/accounts.fxml", accountsButton);
    }
    @FXML private void logout() { if (context.logoutAction != null) context.logoutAction.run(); }
    private boolean authorized() {
        if (context == null || context.auth == null) return true; // Explicit legacy synthetic/test shell only.
        try { context.auth.manager(context.session); return true; }
        catch (SecurityException denied) {
            if (context.logoutAction != null) context.logoutAction.run();
            return false;
        }
    }

    public void showIncomingShiftOffer() {
        if (context.auth != null || !authorized()) return;
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource(
                    "/com/shiftrepair/fxml/incoming-shift-offer.fxml"));
            Node page = loader.load();
            IncomingShiftOfferController controller = loader.getController();
            controller.connect(context);
            controller.setOnBack(this::showEmployeeViewPage);
            shell.setCenter(page);
            pageTitle.setText("Incoming Shift Offer");
            clearActiveNavigation();
            employeeViewButton.getStyleClass().add("active");
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load incoming shift offer", exception);
        }
    }

    private void showPage(String title, String viewPath, Button selectedButton) {
        try {
            FXMLLoader loader = new FXMLLoader(getClass().getResource(viewPath));
            Node page = loader.load();
            if (loader.getController() instanceof BackendScreen backend) backend.connect(context);
            shell.setCenter(page);
            pageTitle.setText(title + (loader.getController() instanceof BackendScreen ? "" : " · Mock preview"));

            clearActiveNavigation();
            selectedButton.getStyleClass().add("active");
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load page: " + viewPath, exception);
        }
    }

    private void clearActiveNavigation() {
        dashboardButton.getStyleClass().remove("active");
        scheduleButton.getStyleClass().remove("active");
        recoveriesButton.getStyleClass().remove("active");
        employeesButton.getStyleClass().remove("active");
        employeeViewButton.getStyleClass().remove("active");
        accountsButton.getStyleClass().remove("active");
    }
}
