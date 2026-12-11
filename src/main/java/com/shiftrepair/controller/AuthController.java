package com.shiftrepair.controller;

import com.shiftrepair.application.ApplicationContext;
import com.shiftrepair.application.AuthService;
import com.shiftrepair.application.PasswordHasher;
import com.shiftrepair.persistence.AccountStore;
import com.shiftrepair.theme.ThemeManager;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Consumer;

/** One login surface for managers and employees; roles come only from saved accounts. */
public final class AuthController {
    @FXML private HBox root;
    @FXML private VBox formBox;
    private ApplicationContext context;
    private Consumer<AuthService.Session> onAuthenticated;
    private boolean busy;
    private Label error;
    private Button submit;

    public void connect(ApplicationContext context, Consumer<AuthService.Session> onAuthenticated) {
        this.context = context;
        this.onAuthenticated = onAuthenticated;
        root.getStyleClass().removeAll("auth-light", "auth-dark");
        root.getStyleClass().add(ThemeManager.getCurrentMode() == ThemeManager.Mode.LIGHT ? "auth-light" : "auth-dark");
        switch (context.auth.initialization()) {
            case EMPTY_NORMAL -> showSetup(false);
            case LEGACY_POPULATED -> showSetup(true);
            case ALREADY_INITIALIZED -> showLogin();
        }
    }

    private void heading(String title, String subtitle) {
        formBox.getChildren().clear();
        var theme = new Button("Appearance");
        theme.getStyleClass().add("auth-link");
        theme.setOnAction(event -> {
            ThemeManager.toggle(root.getScene());
            root.getStyleClass().removeAll("auth-light", "auth-dark");
            root.getStyleClass().add(ThemeManager.getCurrentMode() == ThemeManager.Mode.LIGHT ? "auth-light" : "auth-dark");
        });
        var titleLabel = new Label(title); titleLabel.getStyleClass().add("auth-heading");
        var subtitleLabel = note(subtitle); subtitleLabel.getStyleClass().add("auth-subtitle");
        formBox.getChildren().addAll(theme, spacer(16), titleLabel, subtitleLabel, spacer(12));
    }
    private void showLogin() {
        heading("Welcome back", "Sign in to ShiftRepair");
        var username = field("Username", "username");
        var password = password("Password", "password");
        error = error();
        submit = primary("Sign in", () -> {
            char[] secret = password.value();
            password.clear();
            if (username.getText().isBlank() || secret.length == 0) {
                Arrays.fill(secret, '\0'); showError("Enter your username and password."); return;
            }
            start();
            String user = username.getText().strip();
            context.submit(() -> {
                try { return context.auth.login(user, secret); }
                finally { Arrays.fill(secret, '\0'); }
            }, session -> {
                finish();
                if (session.isPresent()) onAuthenticated.accept(session.orElseThrow());
                else showError("Sign-in failed. Check your credentials or wait before trying again.");
            }, failure -> { finish(); showError("Sign-in is unavailable. Check this workspace and try again."); });
        });
        formBox.getChildren().addAll(labeled("Username", username), password.layout(), error, submit);
        submit.setDefaultButton(true);
        username.requestFocus();
    }
    private void showSetup(boolean legacy) {
        heading(legacy ? "Enroll workspace owner" : "Create manager account",
                legacy ? "Existing staffing records will be kept. Make a backup before enrolling."
                       : "Set up the first manager for this local workspace.");
        var name = field("Manager name", "managerName");
        var username = field("Username", "managerUsername");
        var password = password("Password", "managerPassword");
        var confirm = password("Confirm password", "confirmPassword");
        var guidance = note("Use a password of at least 12 characters. No default manager password is installed.");
        formBox.getChildren().addAll(labeled("Manager name", name), labeled("Username", username),
                password.layout(), confirm.layout(), guidance);
        TextField backup = null, phrase = null;
        if (legacy) {
            backup = field("New backup file", "backupPath");
            var browse = new Button("Choose backup location"); browse.getStyleClass().add("auth-link");
            TextField target = backup;
            browse.setOnAction(event -> {
                var chooser = new FileChooser(); chooser.setTitle("Choose a new SQLite backup file");
                chooser.setInitialFileName("shiftrepair-before-owner-enrollment.db");
                var selected = chooser.showSaveDialog(root.getScene().getWindow());
                if (selected != null) target.setText(selected.toPath().toString());
            });
            phrase = field("Type ENROLL EXISTING WORKSPACE", "confirmationPhrase");
            formBox.getChildren().addAll(labeled("New backup file", backup), browse,
                    labeled("Type ENROLL EXISTING WORKSPACE", phrase),
                    note("Local database access does not prove ownership. Keep the backup in a safe location."));
        }
        TextField backupInput = backup, phraseInput = phrase;
        error = error();
        submit = primary(legacy ? "Back up and enroll" : "Create manager", () -> {
            char[] secret = password.value(); char[] repeated = confirm.value();
            password.clear(); confirm.clear();
            if (!Arrays.equals(secret, repeated)) {
                Arrays.fill(secret, '\0'); Arrays.fill(repeated, '\0'); showError("Passwords do not match."); return;
            }
            Arrays.fill(repeated, '\0');
            try { PasswordHasher.requirePassword(secret); }
            catch (IllegalArgumentException invalid) {
                Arrays.fill(secret, '\0'); showError(invalid.getMessage()); return;
            }
            if (name.getText().isBlank() || username.getText().isBlank()) {
                Arrays.fill(secret, '\0'); showError("Enter a manager name and username."); return;
            }
            if (legacy && (backupInput.getText().isBlank() || !"ENROLL EXISTING WORKSPACE".equals(phraseInput.getText()))) {
                Arrays.fill(secret, '\0'); showError("Choose a new backup file and type the exact confirmation phrase."); return;
            }
            String user = username.getText().strip(), display = name.getText().strip();
            String backupPath = legacy ? backupInput.getText().strip() : null;
            String confirmation = legacy ? phraseInput.getText() : null;
            start();
            context.submit(() -> {
                try { return legacy
                        ? context.auth.enrollLegacyOwner(user, display, secret, Path.of(backupPath), confirmation)
                        : context.auth.createInitialManager(user, display, secret); }
                finally { Arrays.fill(secret, '\0'); }
            }, session -> { finish(); onAuthenticated.accept(session); }, failure -> {
                finish(); showError(legacy
                        ? "Enrollment was not completed. Check the backup path and account details. Existing records were preserved."
                        : "Manager setup was not completed. Check the account details or reopen this workspace.");
            });
        });
        formBox.getChildren().addAll(error, submit);
        submit.setDefaultButton(true);
        name.requestFocus();
    }
    private TextField field(String label, String id) {
        var input = new TextField(); input.setId(id); input.setPromptText(label); input.getStyleClass().add("auth-field");
        return input;
    }
    private VBox labeled(String label, javafx.scene.Node input) {
        var title = note(label); title.getStyleClass().add("auth-field-label");
        return new VBox(5, title, input);
    }
    private record PasswordInput(VBox layout, PasswordField hidden, TextField visible) {
        char[] value() { return hidden.getText().toCharArray(); }
        void clear() { hidden.clear(); visible.clear(); }
    }
    private PasswordInput password(String label, String id) {
        var hidden = new PasswordField(); hidden.setId(id); hidden.setPromptText(label); hidden.getStyleClass().add("auth-field");
        var visible = new TextField(); visible.setId(id + "Visible"); visible.setPromptText(label); visible.getStyleClass().add("auth-field");
        hidden.textProperty().bindBidirectional(visible.textProperty());
        visible.setVisible(false); visible.setManaged(false);
        HBox.setHgrow(hidden, Priority.ALWAYS); HBox.setHgrow(visible, Priority.ALWAYS);
        var toggle = new Button("Show"); toggle.getStyleClass().add("auth-link");
        toggle.setOnAction(event -> {
            boolean show = !visible.isVisible();
            visible.setVisible(show); visible.setManaged(show);
            hidden.setVisible(!show); hidden.setManaged(!show);
            toggle.setText(show ? "Hide" : "Show");
            (show ? visible : hidden).requestFocus();
        });
        return new PasswordInput(labeled(label, new HBox(8, hidden, visible, toggle)), hidden, visible);
    }
    private Label error() { var label = note(""); label.setId("authError"); label.getStyleClass().add("auth-error"); return label; }
    private Label note(String text) { var label = new Label(text); label.setWrapText(true); label.getStyleClass().add("auth-note"); return label; }
    private Pane spacer(double height) { var pane = new Pane(); pane.setMinHeight(height); pane.setPrefHeight(height); return pane; }
    private Button primary(String label, Runnable action) {
        var button = new Button(label); button.setId("authSubmit"); button.getStyleClass().add("auth-primary");
        button.setMaxWidth(Double.MAX_VALUE); button.setOnAction(event -> { if (!busy) action.run(); }); return button;
    }
    private void showError(String message) { error.setText(message); }
    private void start() { busy = true; submit.setDisable(true); error.setText(""); }
    private void finish() { busy = false; submit.setDisable(false); }
}
