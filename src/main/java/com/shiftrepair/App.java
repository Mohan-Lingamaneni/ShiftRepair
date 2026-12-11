package com.shiftrepair;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.stage.Stage;
import com.shiftrepair.theme.ThemeManager;
import com.shiftrepair.application.ApplicationContext;
import com.shiftrepair.application.DevelopmentDiagnostics;
import com.shiftrepair.application.ApplicationService;
import com.shiftrepair.application.AuthService;
import com.shiftrepair.controller.AppShellController;
import com.shiftrepair.controller.AuthController;
import com.shiftrepair.controller.EmployeeWorkspaceController;
import com.shiftrepair.persistence.SqliteRecoveryStore;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.time.Clock;

import java.io.IOException;
import java.nio.file.Path;

public class App extends Application {
    private final ApplicationContext context = new ApplicationContext();
    private record Loaded(ApplicationService service, Path database, boolean development) { }

    @Override
    public void start(Stage stage) throws IOException {
        var loading = new Label("Opening ShiftRepair...");
        loading.setWrapText(true);
        stage.setTitle("ShiftRepair");
        stage.setScene(new Scene(new VBox(loading), 1150, 800));
        stage.show();
        boolean demoMode = "demo".equalsIgnoreCase(System.getProperty("shiftrepair.mode", System.getenv("SHIFTREPAIR_MODE")));
        boolean development = "development".equalsIgnoreCase(System.getProperty("shiftrepair.mode", System.getenv("SHIFTREPAIR_MODE")));
        boolean presentation = Boolean.getBoolean("shiftrepair.presentation");
        String propertyOverride = System.getProperty("shiftrepair.database");
        String environmentOverride = System.getenv("SHIFTREPAIR_DATABASE");
        String explicit = propertyOverride != null ? propertyOverride : environmentOverride;
        if (development && explicit != null) {
            loading.setText(developmentOverrideFailure(propertyOverride, environmentOverride));
            return;
        }
        if (development && presentation) {
            String problem = presentationModeFailure(Boolean.getBoolean("shiftrepair.dev.new"),
                    java.nio.file.Files.isRegularFile(
                            com.shiftrepair.application.DevelopmentWorkspace.defaultDirectory().resolve("current-workspace"),
                            java.nio.file.LinkOption.NOFOLLOW_LINKS));
            if (problem != null) { loading.setText(problem); return; }
        }
        Path database;
        try {
            database = explicit != null ? Path.of(explicit) : demoMode
                    ? SqliteRecoveryStore.defaultDatabasePath()
                    : SqliteRecoveryStore.defaultDatabasePath().resolveSibling("shiftrepair-local.db");
        } catch (RuntimeException error) {
            DevelopmentDiagnostics.failure("Find saved information", error);
            loading.setText(startupFailure(null, !demoMode && !development));
            return;
        }
        context.submit(() -> {
            if (development) {
                var opened = com.shiftrepair.application.DevelopmentWorkspace.openDefault(Clock.systemUTC(),
                        Boolean.getBoolean("shiftrepair.dev.new"));
                context.service = opened.service();
                context.selectDevelopmentScenario();
                return new Loaded(opened.service(), opened.database(), true);
            }
            var service = demoMode ? ApplicationService.demo(database, Clock.systemUTC()) : new ApplicationService(database, Clock.systemUTC());
            return new Loaded(service, database, false);
        }, loaded -> {
            context.service = loaded.service();
            try {
                if (demoMode) showApplication(stage); // Explicit legacy synthetic mode; normal and development require login.
                else {
                    context.auth = loaded.development()
                            ? AuthService.development(loaded.database(), Clock.systemUTC())
                            : new AuthService(loaded.database(), Clock.systemUTC());
                    context.logoutAction = () -> {
                        context.auth.logout(context.session);
                        context.session = null;
                        context.service = null;
                        // Detach the old root so its screen-scoped refresh timers stop.
                        if (stage.getScene() != null) stage.getScene().setRoot(new javafx.scene.layout.StackPane());
                        try { showAuth(stage); }
                        catch (IOException error) { DevelopmentDiagnostics.failure("Return to sign in", error); }
                    };
                    showAuth(stage);
                }
            }
            catch (IOException | RuntimeException | LinkageError error) {
                DevelopmentDiagnostics.failure("Load application", error);
                loading.setText("ShiftRepair could not open. Close and reopen the app.");
            }
        }, error -> {
            DevelopmentDiagnostics.failure("Open saved information", error);
            loading.setText(startupFailure(database, !demoMode && !development));
        });
    }

    private void showAuth(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(App.class.getResource("/com/shiftrepair/fxml/auth.fxml"));
        Scene scene = new Scene(loader.load(), 780, 500);
        scene.getStylesheets().add(App.class.getResource("/com/shiftrepair/css/auth.css").toExternalForm());
        ThemeManager.apply(scene);
        ((AuthController) loader.getController()).connect(context, session -> onAuthenticated(stage, session));
        stage.setTitle("ShiftRepair · Sign in");
        stage.setScene(scene);
        stage.setMinWidth(700); stage.setMinHeight(480);
        stage.setWidth(780); stage.setHeight(context.auth.initialization()
                == com.shiftrepair.persistence.AccountStore.Initialization.ALREADY_INITIALIZED ? 500 : 630);
        stage.show();
    }

    private void onAuthenticated(Stage stage, AuthService.Session session) {
        context.session = session;
        try {
            if (session.role() == com.shiftrepair.persistence.AccountStore.Role.MANAGER) {
                context.service = context.auth.managerApplication(session);
                showApplication(stage);
            } else {
                context.service = null;
                showEmployeeWorkspace(stage);
            }
        } catch (IOException | RuntimeException error) {
            DevelopmentDiagnostics.failure("Open authenticated workspace", error);
            context.auth.logout(session);
            context.session = null;
            context.service = null;
            try { showAuth(stage); }
            catch (IOException nested) { DevelopmentDiagnostics.failure("Return to sign in", nested); }
        }
    }

    private void showEmployeeWorkspace(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(App.class.getResource("/com/shiftrepair/fxml/employee-workspace.fxml"));
        Scene scene = new Scene(loader.load(), 1100, 780);
        scene.getStylesheets().add(App.class.getResource("/com/shiftrepair/css/styles.css").toExternalForm());
        scene.getStylesheets().add(App.class.getResource("/com/shiftrepair/css/connected-ui.css").toExternalForm());
        ThemeManager.apply(scene);
        ((EmployeeWorkspaceController) loader.getController()).connect(context);
        stage.setTitle("ShiftRepair · My workspace");
        stage.setScene(scene);
        stage.setMinWidth(800); stage.setMinHeight(620);
        stage.setWidth(1100); stage.setHeight(780);
        stage.show();
    }

    static String startupFailure(Path database, boolean normalMode) {
        if (!normalMode) return "ShiftRepair could not open this workspace. Check its location and access permissions. Saved information was not reset.";
        String location = database == null ? "the local application data folder"
                : database.toAbsolutePath().normalize().toString();
        return "ShiftRepair could not open its saved database at " + location + ".\n"
                + "Check that the location is available and that you can read and write there. Saved information was not reset.";
    }

    static String developmentOverrideFailure(String propertyOverride, String environmentOverride) {
        if (propertyOverride != null) return "Development mode cannot use -Dshiftrepair.database. "
                + "Remove that option from the launch command and reopen ShiftRepair. Saved workspaces were not changed.";
        if (environmentOverride != null) return "Development mode cannot use SHIFTREPAIR_DATABASE. "
                + "Clear that variable in the launch terminal and reopen ShiftRepair. Saved workspaces were not changed.";
        throw new IllegalArgumentException("No development database override is configured");
    }

    static String presentationModeFailure(boolean fresh, boolean currentExists) {
        if (fresh) return "Presentation Mode opens the current development session. Remove -Dshiftrepair.dev.new=true and reopen ShiftRepair.";
        if (!currentExists) return "Presentation Mode needs an existing development session. Open Development Mode first; saved data was not changed.";
        return null;
    }

    private void showApplication(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(
            App.class.getResource("/com/shiftrepair/fxml/app-shell.fxml"));
        Scene scene = new Scene(loader.load(), 1280, 850);
        scene.getStylesheets().add(
            App.class.getResource("/com/shiftrepair/css/styles.css").toExternalForm());
        scene.getStylesheets().add(
            App.class.getResource("/com/shiftrepair/css/incoming-shift-offer.css").toExternalForm());
        scene.getStylesheets().add(
            App.class.getResource("/com/shiftrepair/css/connected-ui.css").toExternalForm());
        ThemeManager.apply(scene);

        stage.setTitle("ShiftRepair");
        stage.setScene(scene);
        stage.setTitle(context.service.demoMode() ? "ShiftRepair · Synthetic demo" : "ShiftRepair");
        ((AppShellController) loader.getController()).connect(context);
        if (context.service.developmentMode()) stage.setTitle("ShiftRepair · Development sample data");
        stage.setWidth(1280);
        stage.setHeight(850);
        stage.show();
    }

    @Override public void stop() { context.close(); }

    public static void main(String[] args) {
        launch(args);
    }
}
