package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.model.Employee;
import com.shiftrepair.persistence.AccountStore;
import javafx.event.ActionEvent;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.util.*;

/** Manager-only account controls. Staffing employees remain separate from login records. */
public final class AccountsController extends BackendScreen {
    @FXML private Node page;
    @FXML private Label feedback;
    @FXML private TableView<Row> accountTable;
    @FXML private TableColumn<Row,String> nameColumn, usernameColumn, statusColumn;
    @FXML private Button createButton, resetButton, toggleButton;
    private record Row(Employee employee, AccountStore.AccountSummary account) { }
    private record Data(List<Employee> employees, List<AccountStore.AccountSummary> accounts) { }

    @FXML private void initialize() {
        nameColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().employee().name()));
        usernameColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().account() == null
                ? "Not set up" : c.getValue().account().username()));
        statusColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().account() == null
                ? "No login" : c.getValue().account().disabled() ? "Disabled" : "Enabled"));
        accountTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        accountTable.setPlaceholder(new Label("Add employees before creating login accounts."));
        accountTable.getSelectionModel().selectedItemProperty().addListener((o, before, after) -> actions(after));
        actions(null);
    }
    protected Node root() { return page; }
    protected Label message() { return feedback; }
    protected void refresh() {
        var session = context.session;
        runRefresh(() -> {
            var manager = context.auth.manager(session);
            return new Data(manager.records().employees(), manager.accounts());
        }, data -> {
            String selectedId = accountTable.getSelectionModel().getSelectedItem() == null ? null
                    : accountTable.getSelectionModel().getSelectedItem().employee().id();
            var links = new HashMap<String,AccountStore.AccountSummary>();
            data.accounts().stream().filter(a -> a.role() == AccountStore.Role.EMPLOYEE)
                    .forEach(a -> a.employeeId().ifPresent(id -> links.put(id, a)));
            accountTable.getItems().setAll(data.employees().stream()
                    .sorted(Comparator.comparing(Employee::name)).map(e -> new Row(e, links.get(e.id()))).toList());
            accountTable.getItems().stream().filter(r -> r.employee().id().equals(selectedId)).findFirst()
                    .ifPresent(accountTable.getSelectionModel()::select);
            actions(accountTable.getSelectionModel().getSelectedItem());
        });
    }
    private void actions(Row row) {
        createButton.setDisable(row == null || row.account() != null || row.employee().status() != Employee.EmploymentStatus.ACTIVE);
        resetButton.setDisable(row == null || row.account() == null);
        toggleButton.setDisable(row == null || row.account() == null);
        toggleButton.setText(row != null && row.account() != null && row.account().disabled() ? "Enable access" : "Disable access");
    }
    private Dialog<ButtonType> dialog(String title, VBox content) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(page.getScene().getWindow()); dialog.setTitle(title); dialog.setHeaderText(title);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Dialogs.style(dialog.getDialogPane(), page);
        dialog.getDialogPane().getStyleClass().addAll("local-entry", "account-dialog");
        dialog.getDialogPane().setPrefWidth(460);
        var confirm = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        confirm.setText(title.equals("Create employee login") ? "Create login" : "Reset password");
        confirm.getStyleClass().add("primary-button");
        var cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        cancel.getStyleClass().add("secondary-button");
        return dialog;
    }
    private static Label label(String text, String style, TextField field) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        if (field != null) { label.setLabelFor(field); field.setAccessibleText(text); }
        return label;
    }
    private static Label validation() {
        var error = label("", "account-validation", null);
        error.setId("accountValidation");
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        error.visibleProperty().bind(error.managedProperty());
        return error;
    }
    private static void validate(Dialog<ButtonType> dialog, TextField username, PasswordField password,
                                 PasswordField confirm, Label error) {
        dialog.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, event -> {
            if (username != null && username.getText().isBlank()) {
                error.setText("Enter a username."); username.requestFocus(); event.consume();
            } else if (password.getText().length() < 12) {
                error.setText("Enter a password with at least 12 characters."); password.requestFocus(); event.consume();
            } else if (!password.getText().equals(confirm.getText())) {
                error.setText("Passwords do not match. Re-enter the confirmation."); confirm.requestFocus(); event.consume();
            } else error.setText("");
        });
    }
    @FXML private void createAccount() {
        var row = accountTable.getSelectionModel().getSelectedItem();
        if (row == null || row.account() != null) return;
        var username = new TextField(row.employee().name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "."));
        username.setPromptText("Username");
        var password = new PasswordField(); password.setId("accountPassword"); password.setPromptText("At least 12 characters");
        var confirm = new PasswordField(); confirm.setId("accountConfirm"); confirm.setPromptText("Confirm password");
        var error = validation();
        var content = new VBox(10, label("Create login for " + row.employee().name(), "account-description", null),
                label("Username", "account-field-label", username), username,
                label("Initial password", "account-field-label", password), password,
                label("Confirm password", "account-field-label", confirm), confirm,
                label("Use at least 12 characters. A manager can reset this password later.",
                        "account-helper", null), error);
        var create = dialog("Create employee login", content);
        validate(create, username, password, confirm, error);
        if (create.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        char[] secret = password.getText().toCharArray();
        boolean matches = Arrays.equals(secret, confirm.getText().toCharArray());
        password.clear(); confirm.clear();
        if (!matches || secret.length < 12) {
            Arrays.fill(secret, '\0'); feedback.setText("Passwords must match and contain at least 12 characters."); return;
        }
        var session = context.session;
        String chosenUsername = username.getText().strip();
        run(() -> {
            try { return context.auth.manager(session).createEmployeeAccount(chosenUsername, row.employee().name(), row.employee().id(), secret); }
            finally { Arrays.fill(secret, '\0'); }
        }, account -> { feedback.setText("Employee login created."); refresh(); });
    }
    @FXML private void resetPassword() {
        var row = accountTable.getSelectionModel().getSelectedItem();
        if (row == null || row.account() == null) return;
        var password = new PasswordField(); password.setId("accountPassword"); password.setPromptText("At least 12 characters");
        var confirm = new PasswordField(); confirm.setId("accountConfirm"); confirm.setPromptText("Confirm password");
        var error = validation();
        var content = new VBox(10, label("Set a new password for " + row.employee().name(), "account-description", null),
                label("New password", "account-field-label", password), password,
                label("Confirm password", "account-field-label", confirm), confirm,
                label("Existing sessions for this account will be invalidated.", "account-helper", null), error);
        var reset = dialog("Reset employee password", content);
        validate(reset, null, password, confirm, error);
        if (reset.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        char[] secret = password.getText().toCharArray();
        boolean matches = Arrays.equals(secret, confirm.getText().toCharArray());
        password.clear(); confirm.clear();
        if (!matches || secret.length < 12) {
            Arrays.fill(secret, '\0'); feedback.setText("Passwords must match and contain at least 12 characters."); return;
        }
        var session = context.session;
        run(() -> {
            try { context.auth.manager(session).resetPassword(row.account().id(), secret); return true; }
            finally { Arrays.fill(secret, '\0'); }
        }, done -> { feedback.setText("Password reset. Previous sessions are no longer valid."); refresh(); });
    }
    @FXML private void toggleAccess() {
        var row = accountTable.getSelectionModel().getSelectedItem();
        if (row == null || row.account() == null) return;
        boolean disable = !row.account().disabled();
        var confirmation = Dialogs.confirmation(page, disable ? "Disable employee login" : "Enable employee login",
                (disable ? "Disable" : "Enable") + " access for " + row.employee().name() + "?",
                disable ? "Disable access" : "Enable access", disable);
        if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        var session = context.session;
        run(() -> { context.auth.manager(session).setDisabled(row.account().id(), disable); return true; },
                done -> { feedback.setText(disable ? "Account disabled." : "Account enabled."); refresh(); });
    }
}
