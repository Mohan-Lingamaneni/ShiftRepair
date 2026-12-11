package com.shiftrepair.application;

import com.shiftrepair.controller.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.image.*;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.*;
import com.shiftrepair.model.*;
import static org.junit.jupiter.api.Assertions.*;

/** Loads real FXML on the FX thread. No user's database or on-screen Stage is used. */
class FxApplicationIntegrationTest {
    private static final ConcurrentLinkedQueue<Throwable> asynchronousErrors = new ConcurrentLinkedQueue<>();
    @TempDir Path directory;
    @BeforeAll static void toolkit() throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread,error) -> asynchronousErrors.add(error));
            Platform.setImplicitExit(false); ready.countDown();
        });
        assertTrue(ready.await(15, TimeUnit.SECONDS), "JavaFX toolkit startup timed out");
    }
    @AfterAll static void stopToolkit() { Platform.exit(); }
    @AfterEach void noUncaughtUiFailures() {
        var errors=new java.util.ArrayList<Throwable>();
        Throwable error; while((error=asynchronousErrors.poll())!=null) errors.add(error);
        assertTrue(errors.isEmpty(),() -> "Uncaught JavaFX failures: "+errors);
    }
    private <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
    private FXMLLoader loader(String file) {
        return new FXMLLoader(getClass().getResource("/com/shiftrepair/fxml/" + file + ".fxml"));
    }
    private static void formDateTime(Node pane, String prefix, Instant value) {
        var local = value.atZone(DisplayText.ZONE);
        ((DatePicker)pane.lookup("#" + prefix + "Date")).setValue(local.toLocalDate());
        ((TextField)pane.lookup("#" + prefix + "Time")).setText(local.format(java.time.format.DateTimeFormatter.ofPattern("h:mm")));
        @SuppressWarnings("unchecked") var period = (ComboBox<String>)pane.lookup("#" + prefix + "Period");
        period.setValue(local.getHour() < 12 ? "AM" : "PM");
    }
    private static void formQualifications(DialogPane pane, String containerId, String addId, String... codes) {
        var container = (javafx.scene.layout.VBox)pane.lookup("#" + containerId);
        for (String code : codes) {
            ((Button)pane.lookup("#" + addId)).fire();
            var row = (javafx.scene.layout.HBox)container.getChildren().get(container.getChildren().size() - 2);
            int separator = code.indexOf(':');
            @SuppressWarnings("unchecked") var type = (ComboBox<Qualification.Type>)row.lookup("#qualificationType");
            @SuppressWarnings("unchecked") var name = (ComboBox<String>)row.lookup("#qualificationName");
            type.setValue(Qualification.Type.valueOf(code.substring(0, separator)));
            name.getEditor().setText(code.substring(separator + 1));
        }
    }
    private static void formAvailability(DialogPane pane, Instant start, Instant end) {
        ((Button)pane.lookup("#addAvailability")).fire();
        formDateTime(pane, "availabilityStart", start);
        formDateTime(pane, "availabilityEnd", end);
    }
    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void emptyNormalCatalogAcceptsCustomTypesAndOffersSavedNamesLater(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var path = directory.resolve("custom-qualifications-" + theme + ".db");
            context.service = new ApplicationService(path, Clock.systemUTC());
            var local = context.service.local();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1280, 850);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showEmployees(); return window;
            });
            try {
                drain(context);
                var create = fillNextDialog(pane -> {
                    ((TextField)pane.lookup("#employeeNameInput")).setText("Riley Parker");
                    var rows = (javafx.scene.layout.VBox)pane.lookup("#qualificationsInput");
                    formQualifications(pane, "qualificationsInput", "addQualification",
                            "ROLE:Night Concierge", "SKILL:Guest communication", "CERTIFICATION:First aid");
                    for (int index = 0; index < 3; index++) {
                        var row = (javafx.scene.layout.HBox)rows.getChildren().get(index);
                        @SuppressWarnings("unchecked") var names = (ComboBox<String>)row.lookup("#qualificationName");
                        assertTrue(names.getItems().isEmpty(), "An empty normal workspace must not invent suggestions");
                        assertTrue(names.isEditable());
                        assertTrue(names.getEditor().getPromptText().startsWith("Type a new "));
                    }
                    var certification = (javafx.scene.layout.HBox)rows.getChildren().get(2);
                    ((DatePicker)certification.lookup("#qualificationExpiry")).setValue(LocalDate.of(2027, 12, 31));
                    snapshotDialog(pane, "type-specific-empty-" + theme);
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#addEmployeeButton")).fire(); return null; });
                assertTrue(create.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().employees().size() == 1); drain(context);
                var saved = local.records().employees().getFirst();
                assertEquals(3, saved.qualifications().size());
                assertTrue(saved.qualifications().stream().anyMatch(q -> q.qualification().equals(new Qualification(Qualification.Type.ROLE, "Night Concierge"))));
                assertTrue(saved.qualifications().stream().anyMatch(q -> q.qualification().equals(new Qualification(Qualification.Type.SKILL, "Guest communication"))));
                assertTrue(saved.qualifications().stream().anyMatch(q -> q.qualification().equals(new Qualification(Qualification.Type.CERTIFICATION, "First aid"))
                        && q.expiresAt().isPresent()));
                var reopen = fillNextDialog(pane -> {
                    ((Button)pane.lookup("#addQualification")).fire();
                    var rows = (javafx.scene.layout.VBox)pane.lookup("#qualificationsInput");
                    var row = (javafx.scene.layout.HBox)rows.getChildren().getFirst();
                    @SuppressWarnings("unchecked") var type = (ComboBox<Qualification.Type>)row.lookup("#qualificationType");
                    @SuppressWarnings("unchecked") var names = (ComboBox<String>)row.lookup("#qualificationName");
                    type.setValue(Qualification.Type.ROLE); assertEquals(List.of("Night Concierge"), names.getItems());
                    assertEquals("Choose or type role", names.getEditor().getPromptText());
                    type.setValue(Qualification.Type.SKILL); assertEquals(List.of("Guest communication"), names.getItems());
                    assertEquals("Choose or type skill", names.getEditor().getPromptText());
                    type.setValue(Qualification.Type.CERTIFICATION); assertEquals(List.of("First aid"), names.getItems());
                    assertEquals("Choose or type certification", names.getEditor().getPromptText());
                    snapshotDialog(pane, "type-specific-saved-" + theme);
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#addEmployeeButton")).fire(); return null; });
                assertTrue(reopen.await(12, TimeUnit.SECONDS));
                assertEquals(saved, local.records().employees().getFirst());
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); drain(context); }
        }
    }
    @Test void developmentFixtureSuggestionsReflectRecordedQualificationTypes() throws Exception {
        try (var context = new ApplicationContext()) {
            var workspace = DevelopmentWorkspace.open(directory.resolve("qualification-fixture"), Clock.systemUTC(), false);
            context.service = workspace.service();
            var catalog = context.service.local().records().employees().stream()
                    .flatMap(employee -> employee.qualifications().stream()).map(EmployeeQualification::qualification).toList();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1280, 850);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-dark.css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showEmployees(); return window;
            });
            try {
                drain(context);
                var opened = fillNextDialog(pane -> {
                    ((Button)pane.lookup("#addQualification")).fire();
                    var rows = (javafx.scene.layout.VBox)pane.lookup("#qualificationsInput");
                    var row = (javafx.scene.layout.HBox)rows.getChildren().getFirst();
                    @SuppressWarnings("unchecked") var type = (ComboBox<Qualification.Type>)row.lookup("#qualificationType");
                    @SuppressWarnings("unchecked") var names = (ComboBox<String>)row.lookup("#qualificationName");
                    for (var kind : Qualification.Type.values()) {
                        type.setValue(kind);
                        var expected = catalog.stream().filter(q -> q.type() == kind).map(Qualification::code).distinct().sorted().toList();
                        assertEquals(expected, names.getItems());
                    }
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#addEmployeeButton")).fire(); return null; });
                assertTrue(opened.await(12, TimeUnit.SECONDS));
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); drain(context); }
        }
    }
    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void structuredEmployeeEditPreservesAndChangesOnlyChosenRows(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var path = directory.resolve("structured-employee-" + theme + ".db");
            context.service = new ApplicationService(path, Clock.systemUTC());
            var local = context.service.local();
            var first = ManualEntry.window("2026-11-23T09:00", "2026-11-23T17:00");
            var second = ManualEntry.window("2026-11-24T09:00", "2026-11-24T17:00");
            var third = ManualEntry.window("2026-11-25T20:00", "2026-11-26T02:00");
            var original = new Employee("structured-worker", "Taylor Brooks", Employee.EmploymentStatus.ACTIVE,
                    ManualEntry.qualifications("ROLE:Cashier|2027-12-31\nSKILL:Register"), new Availability(List.of(first, second)));
            local.saveEmployee(original, null);
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1280, 850);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showEmployees(); return window;
            });
            try {
                drain(context);
                var cancelled = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.CANCEL)).fire());
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#editEmployeeButton")).fire(); return null; });
                assertTrue(cancelled.await(12, TimeUnit.SECONDS)); drain(context);
                assertEquals(original, local.records().employees().getFirst());
                var edited = fillNextDialog(pane -> {
                    var qualifications = (javafx.scene.layout.VBox)pane.lookup("#qualificationsInput");
                    var availability = (javafx.scene.layout.VBox)pane.lookup("#availabilityInput");
                    assertEquals(3, qualifications.getChildren().size());
                    assertEquals(3, availability.getChildren().size());
                    ((Button)pane.lookup("#addQualification")).fire();
                    var qualification = (javafx.scene.layout.HBox)qualifications.getChildren().get(2);
                    @SuppressWarnings("unchecked") var type = (ComboBox<Qualification.Type>)qualification.lookup("#qualificationType");
                    @SuppressWarnings("unchecked") var name = (ComboBox<String>)qualification.lookup("#qualificationName");
                    type.setValue(Qualification.Type.ROLE);
                    assertEquals(List.of("Cashier"), name.getItems());
                    name.getEditor().setText("Regional Safety Level II");
                    type.setValue(Qualification.Type.SKILL);
                    assertEquals(List.of("Register"), name.getItems());
                    assertEquals("Regional Safety Level II", name.getEditor().getText());
                    type.setValue(Qualification.Type.CERTIFICATION);
                    assertEquals(List.of(), name.getItems());
                    assertEquals("Regional Safety Level II", name.getEditor().getText());
                    ((DatePicker)qualification.lookup("#qualificationExpiry")).setValue(LocalDate.of(2027, 12, 31));
                    ((Button)availability.getChildren().getFirst().lookup("#removeAvailability")).fire();
                    ((Button)pane.lookup("#addAvailability")).fire();
                    var newWindow = availability.getChildren().get(availability.getChildren().size() - 2);
                    formDateTime(newWindow, "availabilityStart", third.start());
                    formDateTime(newWindow, "availabilityEnd", third.end());
                    snapshotDialog(pane, "structured-employee-edit-" + theme);
                    var employeeName = (TextField)pane.lookup("#employeeNameInput");
                    employeeName.setText("");
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    assertTrue(((Label)pane.lookup("#entryValidation")).getText().contains("name"));
                    assertEquals(4, qualifications.getChildren().size());
                    employeeName.setText("Taylor Brooks Updated");
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#editEmployeeButton")).fire(); return null; });
                assertTrue(edited.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().employees().getFirst().name().equals("Taylor Brooks Updated"));
                var result = local.records().employees().getFirst();
                assertEquals(3, result.qualifications().size());
                assertTrue(result.qualifications().containsAll(original.qualifications()));
                assertTrue(result.qualifications().stream().anyMatch(q -> q.qualification().code().equals("Regional Safety Level II")
                        && q.expiresAt().orElseThrow().atZone(DisplayText.ZONE).toLocalDate().equals(LocalDate.of(2028, 1, 1))));
                assertEquals(List.of(second, third), result.availability().windows());
                assertEquals(result, new ApplicationService(path, Clock.systemUTC()).local().records().employees().getFirst());
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); drain(context); }
        }
    }
    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void structuredShiftFormSchedulesAndCorrectsFutureOvernightShift(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var path = directory.resolve("structured-shift-" + theme + ".db");
            context.service = new ApplicationService(path, Clock.systemUTC());
            var local = context.service.local();
            local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("40"), OvertimePolicy.Mode.PERMITTED));
            var day = LocalDate.now(DisplayText.ZONE).plusWeeks(2)
                    .with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY));
            var start = ManualEntry.instant(day + "T22:05");
            var end = ManualEntry.instant(day.plusDays(1) + "T02:37");
            var revisedEnd = ManualEntry.instant(day.plusDays(1) + "T03:10");
            var worker = new Employee("overnight-worker", "Morgan Rivera", Employee.EmploymentStatus.ACTIVE,
                    ManualEntry.qualifications("ROLE:Stock Associate"),
                    new Availability(List.of(new TimeWindow(start.minusSeconds(3600), revisedEnd.plusSeconds(3600)))));
            local.saveEmployee(worker, null);
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1280, 850);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showSchedule(); return window;
            });
            try {
                drain(context);
                var policy = fillNextDialog(pane -> {
                    assertTrue(pane.lookupAll(".combo-box").stream().anyMatch(n -> n instanceof ComboBox<?> c && c.getItems().size() == 3));
                    snapshotDialog(pane, "structured-company-policy-" + theme);
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#policyButton")).fire(); return null; });
                assertTrue(policy.await(12, TimeUnit.SECONDS)); drain(context);
                var create = fillNextDialog(pane -> {
                    @SuppressWarnings("unchecked") var assignee = (ComboBox<Employee>)pane.lookup("#assigneeInput");
                    assignee.setValue(worker);
                    @SuppressWarnings("unchecked") var location = (ComboBox<String>)pane.lookup("#locationInput");
                    location.getEditor().setText("Warehouse North");
                    formDateTime(pane, "start", start);
                    formDateTime(pane, "end", end);
                    formQualifications(pane, "requirementsInput", "addRequirement", "ROLE:Stock Associate");
                    var requirements = (javafx.scene.layout.VBox)pane.lookup("#requirementsInput");
                    var row = (javafx.scene.layout.HBox)requirements.getChildren().getFirst();
                    @SuppressWarnings("unchecked") var role = (ComboBox<Qualification.Type>)row.lookup("#qualificationType");
                    @SuppressWarnings("unchecked") var names = (ComboBox<String>)row.lookup("#qualificationName");
                    assertEquals(List.of("Stock Associate"), names.getItems());
                    role.setValue(Qualification.Type.SKILL);
                    assertEquals(List.of(), names.getItems());
                    assertEquals("Stock Associate", names.getEditor().getText());
                    role.setValue(Qualification.Type.ROLE);
                    assertEquals("Stock Associate", names.getEditor().getText());
                    ((DatePicker)pane.lookup("#endDate")).setValue(null);
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    assertTrue(((Label)pane.lookup("#entryValidation")).getText().contains("Complete"));
                    assertEquals("Warehouse North", location.getEditor().getText());
                    formDateTime(pane, "end", end);
                    snapshotDialog(pane, "structured-shift-create-" + theme);
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#newShiftButton")).fire(); return null; });
                assertTrue(create.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().shifts().size() == 1);
                var created = local.records().shifts().getFirst();
                assertEquals(start, created.window().start()); assertEquals(end, created.window().end());
                drain(context);
                var correct = fillNextDialog(pane -> {
                    assertEquals(day, ((DatePicker)pane.lookup("#startDate")).getValue());
                    assertEquals(day.plusDays(1), ((DatePicker)pane.lookup("#endDate")).getValue());
                    assertEquals("10:05", ((TextField)pane.lookup("#startTime")).getText());
                    formDateTime(pane, "end", revisedEnd);
                    snapshotDialog(pane, "structured-shift-correct-" + theme);
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> {
                    ((TableView<?>)pageLookup(stage.getScene(), "#scheduleTable")).getSelectionModel().selectFirst();
                    ((Button)pageLookup(stage.getScene(), "#editShiftButton")).fire(); return null;
                });
                assertTrue(correct.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().shifts().getFirst().window().end().equals(revisedEnd));
                var corrected = local.records().shifts().getFirst();
                assertEquals(created.id(), corrected.id()); assertEquals(start, corrected.window().start());
                assertEquals(corrected, new ApplicationService(path, Clock.systemUTC()).local().records().shifts().getFirst());
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); drain(context); }
        }
    }

    @Test void isolatedDevelopmentStartupOpensTheRedesignedDashboardWindow() throws Exception {
        try (var context = new ApplicationContext()) {
            var workspace = DevelopmentWorkspace.open(directory.resolve("isolated-startup"), Clock.systemUTC(), false);
            context.service = workspace.service();
            context.selectDevelopmentScenario();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load();
                var scene = new Scene(root, 1280, 850);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-dark.css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage();
                window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                return window;
            });
            try {
                drain(context);
                fx(() -> {
                    assertTrue(stage.isShowing());
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    assertEquals("The day ahead", ((Label)pageLookup(scene, ".page-title")).getText());
                    assertNotNull(pageLookup(scene, "#priorityHeading"));
                    assertNotNull(pageLookup(scene, "#scheduleTable"));
                    assertNotNull(pageLookup(scene, "#activityList"));
                    writeSnapshot(scene, "isolated-development-startup");
                    return null;
                });
                assertTrue(Files.isRegularFile(workspace.database()));
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @ParameterizedTest @CsvSource({
            "1280,850,light,history", "1600,900,dark,history",
            "1280,850,dark,active", "1600,900,light,active",
            "1280,850,light,multiple", "1600,900,dark,multiple",
            "1280,850,dark,long", "1600,900,light,long",
            "1280,850,light,empty", "1600,900,dark,empty"})
    void operationsDashboardRendersDistinctWorkStatesWithoutHorizontalActivityScroll(
            int width, int height, String theme, String state) throws Exception {
        try (var context = new ApplicationContext()) {
            Clock clock = Clock.fixed(Instant.parse("2026-10-25T04:00:00Z"), ZoneOffset.UTC);
            if (state.equals("empty")) context.service = new ApplicationService(directory.resolve("empty-" + theme + ".db"), clock);
            else {
                context.service = DevelopmentWorkspace.open(directory.resolve("visual-" + theme + "-" + state), clock, false).service();
                var local = context.service.local();
                if (state.equals("active") || state.equals("multiple")) {
                    var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
                    local.reportCallout(sarah, "Visual review of coverage");
                    local.create(sarah.id());
                    if (state.equals("multiple")) {
                        var marcus = local.shifts().stream().filter(s -> s.id().equals("r1-shift-marcus")).findFirst().orElseThrow();
                        local.reportCallout(marcus, "Second coverage issue");
                    }
                }
                if (state.equals("long")) {
                    for (String id : List.of("r1-emily", "r1-noah")) {
                        var original = local.records().employees().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
                        local.saveEmployee(new com.shiftrepair.model.Employee(id,
                                original.name() + " Alexandria Montgomery-Williams of the North District",
                                original.status(), original.qualifications(), original.availability()), original);
                    }
                }
                context.dashboardDate = java.time.LocalDate.of(2026, 10, 25);
            }
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, width, height);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                fx(() -> {
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    var priority = (Label)pageLookup(scene, "#priorityHeading");
                    var history = pageLookup(scene, "#recoveryHeading");
                    var list = (ListView<?>)pageLookup(scene, "#activityList");
                    assertTrue(stage.isShowing());
                    assertTrue(list.lookupAll(".scroll-bar").stream().noneMatch(n -> n instanceof ScrollBar bar
                            && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL && bar.isVisible()));
                    switch (state) {
                        case "history", "long" -> {
                            assertEquals("No active coverage problems", priority.getText());
                            assertEquals("Completed recovery", ((Label)history).getText());
                            assertEquals("View history", ((Button)pageLookup(scene, "#viewRecoveryButton")).getText());
                        }
                        case "active" -> assertEquals("Active recovery", ((Label)history).getText());
                        case "multiple" -> assertFalse(((javafx.scene.layout.VBox)pageLookup(scene, "#otherIssues")).getChildren().isEmpty());
                        case "empty" -> {
                            assertEquals("Set up your workspace", priority.getText());
                            assertTrue(((Label)pageLookup(scene, "#sourceNotice")).isVisible());
                            var expected = javafx.scene.paint.Color.web(theme.equals("dark") ? "#C9C2B5" : "#5F655F");
                            assertEquals(expected, ((Label)((TableView<?>)pageLookup(scene, "#scheduleTable")).getPlaceholder()).getTextFill());
                            assertEquals(expected, ((Label)list.getPlaceholder()).getTextFill());
                        }
                        default -> throw new AssertionError(state);
                    }
                    writeSnapshot(scene, "operations-" + state + "-" + theme + "-" + width);
                    var page = (ScrollPane)((BorderPane)scene.getRoot()).getCenter();
                    writeImage(page.getContent().snapshot(null, null), "operations-" + state + "-" + theme + "-" + width + "-content");
                    if (state.equals("multiple")) {
                        var other = (javafx.scene.layout.VBox)pageLookup(scene, "#otherIssues");
                        ((Button)other.getChildren().getFirst()).fire();
                        assertNotNull(context.recoveryId, "Each additional issue opens its own recovery");
                    }
                    return null;
                });
                drain(context);
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @Test void normalFirstRunGuidesSetupThenShowsOrdinaryDashboardAfterSavedShift() throws Exception {
        Path database = directory.resolve("first-run-normal.db");
        Clock clock = Clock.fixed(Instant.parse("2026-10-26T17:00:00Z"), ZoneOffset.UTC);
        try (var context = new ApplicationContext()) {
            context.service = new ApplicationService(database, clock);
            assertTrue(context.service.local().records().employees().isEmpty());
            assertTrue(context.service.local().records().shifts().isEmpty());
            assertTrue(context.service.manager().scenarios().isEmpty());
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load();
                var window = new javafx.stage.Stage();
                window.setScene(new Scene(root, 1366, 768)); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                return window;
            });
            try {
                drain(context);
                fx(() -> {
                    var scene = stage.getScene();
                    assertNull(scene.lookup("#newTestSessionHelp"));
                    assertEquals("Workspace setup needed", ((Label)pageLookup(scene, "#recoveryEmployee")).getText());
                    String guidance = ((Label)pageLookup(scene, "#sourceNotice")).getText();
                    for (String step : List.of("company hours policy", "employees and qualifications", "availability",
                            "checked current-week hours", "Create shifts", "Report callouts"))
                        assertTrue(guidance.contains(step), guidance);
                    assertFalse(guidance.contains("sample data"));
                    ((AppShellController)shellLoader.getController()).showEmployeeViewPage(); return null;
                });
                drain(context);
                fx(() -> {
                    String label = ((Label)pageLookup(stage.getScene(), "#identityLabel")).getText();
                    assertTrue(label.contains("not a secure sign-in"), label);
                    assertFalse(label.toLowerCase().contains("testing"));
                    return null;
                });
                var local = context.service.local();
                local.settings(new OperationalData.Settings(DayOfWeek.MONDAY, new BigDecimal("40"),
                        OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED));
                var role = new Qualification(Qualification.Type.ROLE, "Cashier");
                Instant start = Instant.parse("2026-11-03T18:00:00Z");
                var employee = new Employee(UUID.randomUUID().toString(), "Casey Rivera",
                        Employee.EmploymentStatus.ACTIVE, Set.of(new EmployeeQualification(role, Optional.empty())),
                        new Availability(List.of(new TimeWindow(start.minus(Duration.ofHours(2)), start.plus(Duration.ofHours(8))))));
                local.saveEmployee(employee, null);
                local.saveShift(new Shift(UUID.randomUUID().toString(), "Main Store",
                        new TimeWindow(start, start.plus(Duration.ofHours(3))), Set.of(role), Optional.of(employee.id())), null);
                fx(() -> { ((AppShellController)shellLoader.getController()).showDashboard(); return null; });
                drain(context);
                fx(() -> {
                    assertEquals("", ((Label)pageLookup(stage.getScene(), "#sourceNotice")).getText());
                    assertFalse(((Label)pageLookup(stage.getScene(), "#recoveryEmployee")).getText().contains("setup"));
                    return null;
                });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
        var reopened = new ApplicationService(database, clock);
        assertEquals(1, reopened.local().records().employees().size());
        assertEquals(1, reopened.local().records().shifts().size());
        assertTrue(reopened.manager().scenarios().isEmpty());
    }

    @ParameterizedTest @CsvSource({"declined,light", "declined,dark", "threeDeclined,light", "threeDeclined,dark", "expired,light", "expired,dark", "noEligible,light", "noEligible,dark"})
    void exhaustedRecoveryHasConsistentManagerPresentation(String outcome, String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.now()));
            var opened = DevelopmentWorkspace.open(directory.resolve("outcomes"), clock, false);
            context.service = opened.service(); var local = context.service.local();
            String shiftId = outcome.equals("noEligible") ? "r1-shift-avery" : "r1-shift-sarah";
            var shift = local.shifts().stream().filter(s -> s.id().equals(shiftId)).findFirst().orElseThrow();
            local.reportCallout(shift, "Synthetic manager outcome test");
            var recovery = local.create(shift.id()).recovery().orElseThrow();
            context.recoveryId = recovery.recovery().id(); context.location = shift.locationId();
            context.dashboardDate = shift.window().start().atZone(DisplayText.ZONE).toLocalDate(); context.scheduleDate = context.dashboardDate;
            if (outcome.equals("declined")) for (var offer : recovery.offers()) local.respond(offer.employeeId(), offer.id(), false);
            if (outcome.equals("threeDeclined")) {
                var approved = local.recordApproval(recovery.recovery().id(), "r1-marcus", new java.math.BigDecimal("8"),
                        com.shiftrepair.model.OvertimeApproval.Decision.APPROVED, "Synthetic reviewed allowance").recovery().orElseThrow();
                approved = local.reevaluateRecovery(recovery.recovery().id()).recovery().orElseThrow();
                assertEquals(3, approved.offers().size());
                for (var offer : approved.offers()) local.respond(offer.employeeId(), offer.id(), false);
            }
            if (outcome.equals("expired"))
                clock.advance(java.time.Duration.between(clock.instant(), recovery.offers().getFirst().expiresAt()));
            String expected = outcome.equals("declined") || outcome.equals("threeDeclined") ? "All offers declined"
                    : outcome.equals("expired") ? "All offers expired" : "No eligible replacements";
            String shortOutcome = "0 pending offers · 3 declined · 0 expired\nNo replacement accepted this shift.\n"
                    + "Manager action is required to arrange alternative coverage.";
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, theme.equals("dark") ? 1366 : 1600, theme.equals("dark") ? 768 : 900);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css")) scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                fx(() -> {
                    assertEquals(expected, ((Label)pageLookup(stage.getScene(), "#recoveryStatus")).getText());
                    assertTrue(((Label)pageLookup(stage.getScene(), "#pendingSummary")).getText().contains("0 pending offers"));
                    if (outcome.equals("threeDeclined")) assertEquals(shortOutcome, ((Label)pageLookup(stage.getScene(), "#pendingSummary")).getText());
                    writeSnapshot(stage.getScene(), "outcome-dashboard-" + outcome + "-" + theme);
                    ((AppShellController)shellLoader.getController()).showSchedule(); return null;
                }); drain(context);
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)pageLookup(stage.getScene(), "#scheduleTable");
                    var row = table.getItems().stream().filter(s -> s.shift().id().equals(shiftId)).findFirst().orElseThrow();
                    assertEquals("Uncovered", table.getColumns().getLast().getCellData(row));
                    ((AppShellController)shellLoader.getController()).showRecoveries(); return null;
                }); drain(context);
                fx(() -> {
                    assertEquals(expected, ((Label)pageLookup(stage.getScene(), "#selectedStatus")).getText());
                    if (outcome.equals("threeDeclined")) {
                        assertEquals(shortOutcome, ((Label)pageLookup(stage.getScene(), "#selectedCandidate")).getText());
                        assertFalse(((Label)pageLookup(stage.getScene(), "#selectedScore")).getText().isBlank());
                        assertEquals("3", ((Label)pageLookup(stage.getScene(), "#eligibleCount")).getText());
                    }
                    writeSnapshot(stage.getScene(), "outcome-recoveries-" + outcome + "-" + theme);
                    ((AppShellController)shellLoader.getController()).showRecoveryDetail(); return null;
                }); drain(context);
                fx(() -> {
                    assertEquals(expected, ((Label)pageLookup(stage.getScene(), "#recoveryStatus")).getText());
                    assertTrue(((Label)pageLookup(stage.getScene(), "#currentOffer")).getText().contains("0 pending offers"));
                    assertTrue(((Label)pageLookup(stage.getScene(), "#flowResult")).getText().contains(expected));
                    assertEquals(!outcome.equals("noEligible"), ((Label)pageLookup(stage.getScene(), "#flowOffer")).getText().contains("Offers sent"));
                    if (outcome.equals("threeDeclined")) {
                        @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)pageLookup(stage.getScene(), "#candidateTable");
                        var emily = candidates.getItems().stream().filter(c -> c.employeeId().equals("r1-emily")).findFirst().orElseThrow();
                        assertTrue(String.valueOf(candidates.getColumns().get(5).getCellData(emily)).contains("required role, skill or certification"));
                    }
                    writeImage(((ScrollPane)((BorderPane)stage.getScene().getRoot()).getCenter()).getContent().snapshot(null, null), "outcome-detail-" + outcome + "-" + theme);
                    ((AppShellController)shellLoader.getController()).showEmployees(); return null;
                }); drain(context);
                fx(() -> { writeImage(((ScrollPane)((BorderPane)stage.getScene().getRoot()).getCenter()).getContent().snapshot(null, null), "simplified-employees-" + theme); return null; });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @ParameterizedTest @CsvSource({"true,light", "true,dark", "false,light", "false,dark"})
    void newSessionInstructionsAreDevelopmentOnlyAndDoNotAllocate(boolean development, String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = Clock.fixed(java.time.Instant.parse("2026-10-27T04:59:59Z"), java.time.ZoneOffset.UTC);
            var workspace = directory.resolve("presentation");
            context.service = development ? DevelopmentWorkspace.open(workspace, clock, false).service()
                    : new ApplicationService(directory.resolve("operational.db"), clock);
            context.selectDevelopmentScenario();
            var records = context.service.local().records();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, 1366, 768);
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/styles.css").toExternalForm());
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/theme-" + theme + ".css").toExternalForm());
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/connected-ui.css").toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                fx(() -> {
                    assertEquals(development, stage.getScene().lookup("#newTestSessionHelp") != null);
                    var date = ((DatePicker)pageLookup(stage.getScene(), "#daySelector")).getValue();
                    assertEquals(development ? java.time.LocalDate.of(2026, 10, 27) : java.time.LocalDate.of(2026, 10, 26), date);
                    writeSnapshot(stage.getScene(), "presentation-start-" + development + "-" + theme);
                    return null;
                });
                if (development) {
                    String pointer = Files.readString(workspace.resolve("current-workspace"));
                    var handled = fillNextDialog(pane -> {
                        try {
                            var command = (TextField)pane.lookup("#newTestSessionCommand");
                            assertFalse(command.isEditable());
                            assertEquals("mvn -Pdevelopment \"-Dshiftrepair.dev.new=true\" javafx:run", command.getText());
                            snapshotDialog(pane, "presentation-instructions-" + theme);
                        } finally { ((Button)pane.lookupButton(ButtonType.OK)).fire(); }
                    });
                    fx(() -> { ((Button)stage.getScene().lookup("#newTestSessionHelp")).fire(); return null; });
                    assertTrue(handled.await(12, TimeUnit.SECONDS));
                    assertEquals(pointer, Files.readString(workspace.resolve("current-workspace")));
                    try (var files = Files.list(workspace)) { assertEquals(1, files.filter(p -> p.toString().endsWith(".db")).count()); }
                }
                assertEquals(records, context.service.local().records());
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @ParameterizedTest @CsvSource({"true,true,light", "true,true,dark", "true,false,light", "true,false,dark", "false,true,light", "false,true,dark"})
    void presentationFlagOnlyHidesDevelopmentSessionControl(boolean development, boolean presentation, String theme) throws Exception {
        var previous = System.getProperty("shiftrepair.presentation");
        System.setProperty("shiftrepair.presentation", Boolean.toString(presentation));
        try (var context = new ApplicationContext()) {
            var workspace = directory.resolve("presentation-mode");
            var clock = Clock.fixed(Instant.parse("2026-11-22T18:00:00Z"), java.time.ZoneOffset.UTC);
            context.service = development ? DevelopmentWorkspace.open(workspace, clock, false).service()
                    : new ApplicationService(directory.resolve("presentation-normal.db"), clock);
            context.selectDevelopmentScenario();
            var before = context.service.local().records();
            String pointer = development ? Files.readString(workspace.resolve("current-workspace")) : null;
            var loader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = loader.load();
                var scene = new Scene(root, theme.equals("light") ? 1280 : 1600, theme.equals("light") ? 850 : 900);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)loader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                fx(() -> {
                    assertEquals(development && !presentation, stage.getScene().lookup("#newTestSessionHelp") != null);
                    assertNotNull(pageLookup(stage.getScene(), "#daySelector"));
                    writeSnapshot(stage.getScene(), "presentation-mode-" + development + "-" + presentation + "-" + theme);
                    return null;
                });
                assertEquals(before, context.service.local().records());
                if (development) {
                    assertEquals(pointer, Files.readString(workspace.resolve("current-workspace")));
                    try (var files = Files.list(workspace)) {
                        assertEquals(1, files.filter(path -> path.toString().endsWith(".db")).count());
                    }
                }
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        } finally {
            if (previous == null) System.clearProperty("shiftrepair.presentation");
            else System.setProperty("shiftrepair.presentation", previous);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void calloutInstructionsAndCompactFormRenderClearly(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var workspace = DevelopmentWorkspace.open(directory.resolve("callout-visual-" + theme), Clock.systemUTC(), false);
            context.service = workspace.service();
            var before = context.service.local().records();
            var shift = context.service.local().shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            context.scheduleDate = shift.window().start().atZone(DisplayText.ZONE).toLocalDate();
            var loader = loader("schedule-placeholder");
            var stage = fx(() -> {
                Parent page = loader.load(); ((BackendScreen)loader.getController()).connect(context);
                var scene = new Scene(page, theme.equals("light") ? 1280 : 1600, theme.equals("light") ? 850 : 900);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show(); return window;
            });
            try {
                drain(context);
                var dialog = fillNextDialog(pane -> {
                    var explanation = pane.lookupAll(".form-help").stream().filter(Label.class::isInstance)
                            .map(Label.class::cast).filter(label -> label.getText().contains("original assignment")).findFirst().orElseThrow();
                    assertTrue(explanation.isVisible());
                    assertTrue(pane.getHeight() < 420, "Callout dialog should not leave a large empty viewport");
                    assertTrue(((Button)pane.lookupButton(ButtonType.OK)).isVisible());
                    snapshotDialog(pane, "callout-polish-" + theme);
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)loader.getNamespace().get("scheduleTable");
                    var row = table.getItems().stream().filter(item -> item.shift().id().equals(shift.id())).findFirst().orElseThrow();
                    table.getSelectionModel().select(row);
                    assertFalse(((Button)loader.getNamespace().get("calloutButton")).isDisable());
                    ((Button)loader.getNamespace().get("calloutButton")).fire(); return null;
                });
                assertTrue(dialog.await(12, TimeUnit.SECONDS));
                assertEquals(before, context.service.local().records());
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @ParameterizedTest @CsvSource({"1280,850,light", "1600,900,light", "1280,850,dark", "1600,900,dark"})
    void dashboardDatesUseStoreLocalDaysKeepGeometryAndNavigateWithoutWriting(int width, int height, String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            // UTC is already Oct 25; the store's local day is still Oct 24.
            var clock = Clock.fixed(java.time.Instant.parse("2026-10-25T04:00:00Z"), java.time.ZoneOffset.UTC);
            var workspace = DevelopmentWorkspace.open(directory.resolve("dashboard-dates"), clock, false);
            context.service = workspace.service();
            var local = context.service.local();
            var sarah = local.records().employees().stream().filter(e -> e.id().equals("r1-sarah")).findFirst().orElseThrow();
            var original = local.records().shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            var northWindow = new com.shiftrepair.model.TimeWindow(clock.instant().plus(java.time.Duration.ofHours(10)),
                    clock.instant().plus(java.time.Duration.ofHours(11)));
            var windows = new java.util.ArrayList<>(sarah.availability().windows()); windows.add(northWindow);
            local.saveEmployee(new com.shiftrepair.model.Employee(sarah.id(), sarah.name(), sarah.status(), sarah.qualifications(),
                    new com.shiftrepair.model.Availability(windows)), sarah);
            local.saveShift(new com.shiftrepair.model.Shift("north-test-shift", "North Store", northWindow,
                    original.requiredQualifications(), Optional.of(sarah.id())), null);
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, width, height);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                var records = local.records(); var recoveriesBefore = local.recoveryData();
                byte[] databaseBefore = Files.readAllBytes(workspace.database());
                fx(() -> {
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    var picker = (DatePicker)pageLookup(scene, "#daySelector");
                    assertEquals(java.time.LocalDate.of(2026, 10, 24), picker.getValue());
                    assertEquals(picker.getValue(), context.dashboardDate);
                    assertEquals("0", ((Label)pageLookup(scene, "#totalCount")).getText());
                    assertEquals("Today's schedule", ((Label)pageLookup(scene, "#scheduleHeading")).getText());
                    assertTrue(((Label)pageLookup(scene, "#currentDate")).getText().contains("Oct 24"));
                    assertEquals(4, scene.getRoot().lookupAll(".metric-card").size());
                    for (var card : scene.getRoot().lookupAll(".metric-card")) {
                        var bounds = card.localToScene(card.getBoundsInLocal());
                        assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= scene.getWidth(),
                                "Dashboard metric extends beyond the visible scene at " + width + "px: " + bounds);
                        for (var label : card.lookupAll(".metric-label")) {
                            var textBounds = label.localToScene(label.getBoundsInLocal());
                            assertTrue(textBounds.getMaxX() <= scene.getWidth(),
                                    "Dashboard metric label is clipped at " + width + "px: " + textBounds);
                        }
                    }
                    var priority = pageLookup(scene, "#priorityHeading").localToScene(pageLookup(scene, "#priorityHeading").getBoundsInLocal());
                    var metrics = pageLookup(scene, "#totalCount").localToScene(pageLookup(scene, "#totalCount").getBoundsInLocal());
                    assertTrue(priority.getMinY() < metrics.getMinY(), "Recovery priorities precede compact metrics");
                    picker.setValue(java.time.LocalDate.of(2026, 10, 25));
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)pageLookup(scene, "#scheduleTable");
                    assertEquals(7, table.getItems().size());
                    assertEquals("7", ((Label)pageLookup(scene, "#totalCount")).getText());
                    assertEquals("7", ((Label)pageLookup(scene, "#coveredCount")).getText());
                    assertEquals("0", ((Label)pageLookup(scene, "#uncoveredCount")).getText());
                    assertTrue(table.getItems().stream().anyMatch(s -> s.shift().id().equals(original.id())));
                    assertEquals("Schedule for Oct 25", ((Label)pageLookup(scene, "#scheduleHeading")).getText());
                    assertTrue(((Label)pageLookup(scene, "#currentDate")).getText().contains("Oct 25"));
                    scene.getRoot().applyCss(); scene.getRoot().layout();
                    writeSnapshot(scene, "dashboard-dates-" + theme + "-" + width);
                    writeImage(((ScrollPane)((BorderPane)scene.getRoot()).getCenter()).getContent().snapshot(null, null),
                            "dashboard-dates-" + theme + "-" + width + "-content");
                    picker.setValue(java.time.LocalDate.of(2026, 10, 26));
                    assertEquals(java.util.Set.of("r1-shift-avery", "r1-shift-maya", "r1-shift-luis", "r1-shift-taylor", "r1-shift-casey"),
                            table.getItems().stream().map(s -> s.shift().id()).collect(java.util.stream.Collectors.toSet()),
                            "The overnight assignment appears once alongside the following day's shifts");
                    assertEquals("5", ((Label)pageLookup(scene, "#totalCount")).getText());
                    assertEquals("5", ((Label)pageLookup(scene, "#coveredCount")).getText());
                    picker.setValue(java.time.LocalDate.of(2026, 10, 23));
                    assertTrue(table.getItems().isEmpty());
                    assertEquals("0", ((Label)pageLookup(scene, "#totalCount")).getText());
                    picker.setValue(java.time.LocalDate.of(2026, 10, 25));
                    @SuppressWarnings("unchecked") var stores = (ComboBox<String>)pageLookup(scene, "#locationSelector");
                    stores.setValue("North Store");
                    assertEquals(List.of("north-test-shift"), table.getItems().stream().map(s -> s.shift().id()).toList());
                    assertArrayEquals(databaseBefore, Files.readAllBytes(workspace.database()), "Date/location filtering must not write SQLite");
                    ((Button)pageLookup(scene, "#viewScheduleButton")).fire(); return null;
                }); drain(context);
                fx(() -> {
                    assertEquals(java.time.LocalDate.of(2026, 10, 25), ((DatePicker)pageLookup(stage.getScene(), "#daySelector")).getValue());
                    assertEquals("North Store", ((ComboBox<?>)pageLookup(stage.getScene(), "#locationSelector")).getValue());
                    assertEquals("1", ((Label)pageLookup(stage.getScene(), "#totalCount")).getText());
                    ((DatePicker)pageLookup(stage.getScene(), "#daySelector")).setValue(java.time.LocalDate.of(2026, 10, 26));
                    ((AppShellController)shellLoader.getController()).showDashboard(); return null;
                }); drain(context);
                fx(() -> {
                    assertEquals(java.time.LocalDate.of(2026, 10, 25), ((DatePicker)pageLookup(stage.getScene(), "#daySelector")).getValue());
                    assertEquals("North Store", ((ComboBox<?>)pageLookup(stage.getScene(), "#locationSelector")).getValue());
                    // Clearing the picker must not leave the displayed date and rows out of sync.
                    var center = (ScrollPane)((BorderPane)stage.getScene().getRoot()).getCenter();
                    ((DatePicker)center.getContent().lookup("#daySelector")).setValue(null);
                    assertEquals(context.dashboardDate, ((DatePicker)center.getContent().lookup("#daySelector")).getValue());
                    return null;
                });
                assertEquals(records, local.records());
                assertEquals(recoveriesBefore, local.recoveryData(), "Navigation must preserve all recovery records");
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"open", "escalated", "completed", "cancelled"})
    void dashboardRecoverySummaryAndCountsUseAllDatesWithExplicitHistory(String state) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.parse("2026-10-25T04:00:00Z")));
            var workspace = DevelopmentWorkspace.open(directory.resolve("dashboard-recoveries"), clock, false);
            context.service = workspace.service(); var local = context.service.local();
            clock.advance(java.time.Duration.ofSeconds(1));
            var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            local.reportCallout(sarah, "Synthetic future shift coverage");
            var created = local.create(sarah.id()).recovery().orElseThrow();
            if (state.equals("completed")) {
                clock.advance(java.time.Duration.ofSeconds(1));
                var jordan = created.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
                assertEquals(com.shiftrepair.service.RecoveryService.Code.ACCEPTED, local.respond("r1-jordan", jordan.id(), true).code());
            } else if (state.equals("escalated"))
                clock.advance(java.time.Duration.between(clock.instant(), created.offers().getFirst().expiresAt()));
            else if (state.equals("cancelled")) local.cancel(created.recovery().id());
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, 1366, 768);
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context); var before = local.records(); var recoveriesBefore = local.recoveryData();
                byte[] bytes = Files.readAllBytes(workspace.database());
                fx(() -> {
                    var scene = stage.getScene();
                    boolean active = state.equals("open") || state.equals("escalated");
                    assertEquals(active ? "Active recovery" : "Completed recovery", ((Label)pageLookup(scene, "#recoveryHeading")).getText());
                    assertEquals(active ? "1" : "0", ((Label)pageLookup(scene, "#activeCount")).getText());
                    assertEquals(state.equals("escalated") ? "1" : "0", ((Label)pageLookup(scene, "#attentionCount")).getText());
                    if (state.equals("completed")) {
                        assertTrue(((Label)pageLookup(scene, "#recoveryEmployee")).getText().contains("Sarah Martinez"));
                        assertEquals("Covered — employee accepted", ((Label)pageLookup(scene, "#recoveryStatus")).getText());
                        assertTrue(((Label)pageLookup(scene, "#pendingSummary")).getText().contains("Jordan Lee"));
                    } else if (state.equals("cancelled")) {
                        assertTrue(((Label)pageLookup(scene, "#recoveryEmployee")).getText().contains("Emily Chen"));
                    } else assertTrue(((Label)pageLookup(scene, "#recoveryEmployee")).getText().contains("Sarah Martinez"));
                    var picker = (DatePicker)pageLookup(scene, "#daySelector");
                    assertEquals(picker.getValue().equals(java.time.LocalDate.of(2026, 10, 25)) ? "7" : "0",
                            ((Label)pageLookup(scene, "#totalCount")).getText());
                    for (var date : List.of(java.time.LocalDate.of(2026, 10, 23), java.time.LocalDate.of(2026, 10, 25), java.time.LocalDate.of(2026, 11, 1))) {
                        picker.setValue(date);
                        assertEquals(active ? "1" : "0", ((Label)pageLookup(scene, "#activeCount")).getText());
                        assertEquals(state.equals("escalated") ? "1" : "0", ((Label)pageLookup(scene, "#attentionCount")).getText());
                        boolean shiftDay = date.equals(java.time.LocalDate.of(2026, 10, 25));
                        assertEquals(shiftDay ? "7" : "0", ((Label)pageLookup(scene, "#totalCount")).getText());
                        assertEquals(shiftDay && !state.equals("completed") ? "1" : "0", ((Label)pageLookup(scene, "#uncoveredCount")).getText());
                        assertEquals(shiftDay ? state.equals("completed") ? "7" : "6" : "0", ((Label)pageLookup(scene, "#coveredCount")).getText());
                    }
                    assertArrayEquals(bytes, Files.readAllBytes(workspace.database()), "Changing dates must not write SQLite");
                    ((Button)pageLookup(scene, "#viewRecoveryButton")).fire(); return null;
                }); drain(context);
                assertEquals(state.equals("cancelled") ? "r1-shift-emily" : sarah.id(),
                        local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId))
                                .findFirst().orElseThrow().recovery().shift().id());
                assertEquals(before, local.records()); assertEquals(recoveriesBefore, local.recoveryData());
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }
    @ParameterizedTest @CsvSource({"light,true", "dark,true", "light,false", "dark,false"})
    void dashboardCleanupKeepsGeometryAndRendersTimelineInBothModes(String theme, boolean development) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = Clock.fixed(java.time.Instant.now(), java.time.ZoneOffset.UTC);
            if (development) context.service = DevelopmentWorkspace.open(directory.resolve("cleanup-dev"), clock, false).service();
            else {
                context.service = new ApplicationService(directory.resolve("cleanup-normal.db"), clock);
                DevelopmentFixture.populate(context.service, clock.instant());
            }
            var view = loader("dashboard-placeholder");
            var stage = fx(() -> {
                BorderPane shell = loader("app-shell").load(); Parent page = view.load();
                ((BackendScreen)view.getController()).connect(context); shell.setCenter(page);
                var scene = new Scene(shell, 1366, 768);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show(); return window;
            });
            try {
                drain(context);
                var operations = context.service.operations();
                fx(() -> {
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    var notice = (Label)view.getNamespace().get("sourceNotice");
                    assertEquals("", notice.getText());
                    assertFalse(notice.isVisible());
                    assertFalse(notice.isManaged(), "Hidden development copy must not reserve space");
                    assertNotNull(view.getNamespace().get("priorityHeading"));
                    assertEquals(4, scene.getRoot().lookupAll(".dashboard-stat").size());
                    var list = (ListView<?>)view.getNamespace().get("activityList");
                    assertTrue(list.getPrefHeight() >= 95);
                    assertTrue(list.getPrefHeight() > 120, "Recorded activity expands into the page scroll");
                    var populated = list.lookupAll(".list-cell").stream().filter(n -> n instanceof ListCell<?> cell && !cell.isEmpty()).toList();
                    assertFalse(populated.isEmpty());
                    for (Node node : populated) {
                        var cell = (ListCell<?>)node; assertNull(cell.getText()); assertNotNull(cell.getGraphic());
                        var title = (Label)cell.getGraphic().lookup(".detail-value"); assertNotNull(title);
                        var secondary = cell.getGraphic().lookupAll(".dashboard-activity-secondary"); assertEquals(2, secondary.size());
                        for (Node label : secondary) {
                            var text = (Label)label; assertTrue(text.getFont().getSize() < title.getFont().getSize());
                            assertEquals(javafx.scene.paint.Color.web(theme.equals("dark") ? "#C9C2B5" : "#5F655F"), text.getTextFill());
                        }
                        assertNotNull(cell.getGraphic().lookup(".status-badge"));
                    }
                    assertTrue(list.lookupAll(".scroll-bar").stream().noneMatch(n -> n instanceof ScrollBar bar
                            && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL && bar.isVisible()));
                    writeSnapshot(scene, "dashboard-cleanup-" + theme + "-" + development);
                    writeImage(((ScrollPane)view.getRoot()).getContent().snapshot(null, null), "dashboard-cleanup-" + theme + "-" + development + "-content");
                    return null;
                });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }
    @ParameterizedTest @ValueSource(strings={"light", "dark"})
    void dashboardKeepsCompletedHistoryAndCalloutReviewNavigationWithoutChangingItsLayout(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = DevelopmentWorkspace.open(directory.resolve("targeted-dashboard"), Clock.systemUTC(), false).service();
            var local = context.service.local();
            var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, 1366, 768);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context); return window;
            });
            try {
                drain(context);
                var bounds = fx(() -> {
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    var saved = new java.util.HashMap<String,javafx.geometry.Bounds>();
                    for (String id : List.of("totalCount", "coveredCount", "uncoveredCount", "activeCount", "scheduleTable", "activityList")) {
                        Node node = pageLookup(scene, "#" + id); saved.put(id, node.localToScene(node.getBoundsInLocal()));
                    }
                    writeSnapshot(scene, "targeted-callout-before-" + theme); return saved;
                });
                assertTrue(local.records().callouts().stream().noneMatch(c -> c.originalShift().id().equals(sarah.id())));
                local.reportCallout(sarah, "Synthetic preservation test");
                fx(() -> { ((AppShellController)shellLoader.getController()).showDashboard(); return null; }); drain(context);
                fx(() -> {
                    var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    assertEquals("Uncovered shift", ((Label)pageLookup(scene, "#recoveryHeading")).getText());
                    assertEquals("Sarah Martinez · Called out", ((Label)pageLookup(scene, "#recoveryEmployee")).getText());
                    assertEquals("Uncovered", ((Label)pageLookup(scene, "#recoveryStatus")).getText());
                    assertTrue(((ListView<?>)pageLookup(scene, "#activityList")).getItems().getFirst().toString().contains("Sarah Martinez called out"));
                    assertNotNull(pageLookup(scene, "#scheduleTable"));
                    assertNotNull(pageLookup(scene, "#activityList"));
                    writeSnapshot(scene, "targeted-callout-after-" + theme);
                    ((AppShellController)shellLoader.getController()).showRecoveries(); return null;
                }); drain(context);
                assertEquals(1, context.service.manager().recoveries().size(), "The card and navigation must not create or broadcast a recovery");
                fx(() -> {
                    assertFalse(((Button)pageLookup(stage.getScene(), "#createButton")).isDisable());
                    assertFalse(pageLookup(stage.getScene(), "#seedButton").isVisible()); return null;
                });
                var recovery = local.create(sarah.id()).recovery().orElseThrow();
                fx(() -> { ((AppShellController)shellLoader.getController()).showDashboard(); return null; }); drain(context);
                fx(() -> {
                    assertEquals("Active recovery", ((Label)pageLookup(stage.getScene(), "#recoveryHeading")).getText());
                    assertEquals("View recovery", ((Button)pageLookup(stage.getScene(), "#viewRecoveryButton")).getText());
                    ((Button)pageLookup(stage.getScene(), "#viewRecoveryButton")).fire(); return null;
                }); drain(context);
                assertEquals(recovery.recovery().id(), context.recoveryId);
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#calloutSummary")).getText().contains("Sarah Martinez")); return null;
                });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }
    @ParameterizedTest @CsvSource({"1366,768,light", "1600,900,light", "1366,768,dark", "1600,900,dark"})
    void restoredDevelopmentScreensShowRecordedFactsAndFitInsideCards(int width, int height, String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = DevelopmentWorkspace.open(directory.resolve("r2-layout"), Clock.systemUTC(), false).service();
            var local = context.service.local();
            var shift = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            local.reportCallout(shift, "Synthetic R2 visual check");
            var recovery = local.create(shift.id()).recovery().orElseThrow();
            context.recoveryId = recovery.recovery().id(); context.employeeId = "r1-jordan";
            context.offerId = recovery.offers().stream().filter(o -> o.employeeId().equals(context.employeeId)).findFirst().orElseThrow().id();
            context.scheduleDate = shift.window().start().atZone(DisplayText.ZONE).toLocalDate(); context.location = "Main Store";
            for (String file : List.of("dashboard-placeholder", "schedule-placeholder", "recoveries-placeholder", "recovery-detail",
                    "employees-placeholder", "employee-view-placeholder", "incoming-shift-offer")) {
                var view = loader(file);
                var stage = fx(() -> {
                    BorderPane shell = loader("app-shell").load();
                    Parent page = view.load(); ((BackendScreen)view.getController()).connect(context); shell.setCenter(page);
                    var scene = new Scene(shell, width, height);
                    for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                        scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                    var window = new javafx.stage.Stage(); window.setScene(scene); window.show(); return window;
                });
                try {
                    drain(context);
                    fx(() -> {
                        var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                        ScrollPane scroll = (ScrollPane)view.getNamespace().get("page");
                        var bounds = scroll.localToScene(scroll.getBoundsInLocal());
                        for (Node card : scroll.lookupAll(".card")) {
                            var cardBounds = card.localToScene(card.getBoundsInLocal());
                            assertTrue(cardBounds.getMinX() >= bounds.getMinX() - 1, file + " card clips on left");
                            assertTrue(cardBounds.getMaxX() <= bounds.getMaxX() + 1, file + " card clips on right");
                        }
                        for (Node table : scroll.lookupAll(".table-view")) {
                            var tableBounds = table.localToScene(table.getBoundsInLocal());
                            assertTrue(tableBounds.getMaxX() <= bounds.getMaxX() + 1, file + " table clips");
                        }
                        for (Node node : scroll.lookupAll(".table-cell")) {
                            if (node instanceof TableCell<?,?> cell && !cell.isEmpty()
                                    && cell.getGraphic() instanceof javafx.scene.text.Text text) {
                                assertTrue(text.getLayoutBounds().getHeight() + 16 <= cell.getHeight() + 1,
                                        file + " clips a wrapped value: " + text.getText());
                            }
                        }
                        if (file.equals("recoveries-placeholder")) {
                            assertTrue(((Label)view.getNamespace().get("selectedEmployee")).getText().contains("Sarah Martinez"));
                            String recipients = ((Label)view.getNamespace().get("selectedCandidate")).getText();
                            assertTrue(recipients.contains("Jordan Lee") && recipients.contains("Avery Thompson"));
                            assertFalse(((Node)view.getNamespace().get("seedButton")).isVisible());
                        }
                        if (file.equals("recovery-detail")) {
                            assertEquals(DisplayText.responseWindow(recovery.offers().getFirst()) + " · Respond by "
                                    + DisplayText.deadline(recovery.offers().getFirst().expiresAt()),
                                    ((Label)view.getNamespace().get("deadline")).getText());
                            assertEquals("Sarah Martinez", ((Label)view.getNamespace().get("shiftIdentity")).getText());
                            assertTrue(((Label)view.getNamespace().get("flowCallout")).getStyleClass().contains("flow-complete"));
                            assertTrue(((Label)view.getNamespace().get("flowCandidates")).getText().contains("2 eligible"));
                            assertEquals(1, ((TableView<?>)view.getNamespace().get("approvalTable")).getItems().size());
                            assertNull(view.getNamespace().get("acceptButton")); assertNull(view.getNamespace().get("declineButton"));
                        }
                        if (file.equals("incoming-shift-offer")) {
                            assertTrue(((Label)view.getNamespace().get("deadlineHint")).getText().contains(DisplayText.responseWindow(recovery.offers().getFirst())));
                            assertTrue(((Label)view.getNamespace().get("deadlineHint")).getText().contains(DisplayText.deadline(recovery.offers().getFirst().expiresAt())));
                            assertEquals("Covering for Sarah Martinez", ((Label)view.getNamespace().get("originalEmployee")).getText());
                            assertTrue(((Label)view.getNamespace().get("timeRemaining")).getText().matches("(?:[0-9]+h )?(?:[0-9]+m )?[0-9]+s remaining"));
                            assertNoTechnicalText(scroll.getContent());
                        }
                        if (file.equals("employee-view-placeholder")) {
                            assertNoEmployeeSwitchingDisclaimer(scroll.getContent());
                            assertEquals("Cashier", ((Label)view.getNamespace().get("employeeRole")).getText());
                            assertFalse(((Label)view.getNamespace().get("availabilityValue")).getText().contains("authentication"));
                            assertEquals(1, ((TableView<?>)view.getNamespace().get("upcomingShiftsTable")).getItems().size());
                            assertNoTechnicalText(scroll.getContent());
                        }
                        if (file.equals("schedule-placeholder")) {
                            String notice = ((Label)view.getNamespace().get("sourceNotice")).getText();
                            assertFalse(notice.contains("Employees, schedules and checked hours are synthetic"));
                            assertTrue(notice.contains("Each shift is listed once"));
                        }
                        writeSnapshot(scene, "r2-" + file + "-" + theme + "-" + width);
                        writeImage(scroll.getContent().snapshot(null, null), "r2-" + file + "-" + theme + "-" + width + "-content");
                        return null;
                    });
                } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
            }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"started", "ended", "write-failure"})
    void rejectedCalloutExplainsFailureAndSurvivesScheduleRefresh(String rejection) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            var workspace = DevelopmentWorkspace.open(directory.resolve("rejected-callout"), clock, false);
            context.service = workspace.service();
            var local = context.service.local();
            var shift = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            var before = local.records();
            if (rejection.equals("write-failure")) {
                try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + workspace.database()); var s = c.createStatement()) {
                    s.execute("CREATE TRIGGER fail_callout_save BEFORE UPDATE ON operational_catalog BEGIN SELECT RAISE(ABORT,'test write failure'); END");
                }
            } else clock.advance(java.time.Duration.between(clock.instant(),
                    rejection.equals("started") ? shift.window().start() : shift.window().end()));
            context.scheduleDate = shift.window().start().atZone(DisplayText.ZONE).toLocalDate();
            var view = loader("schedule-placeholder");
            var stage = fx(() -> {
                Parent page = view.load(); ((BackendScreen)view.getController()).connect(context);
                var window = new javafx.stage.Stage(); window.setScene(new Scene(page, 1366, 768)); window.show(); return window;
            });
            try {
                drain(context);
                var dialog = fillNextDialog(pane -> {
                    assertEquals("Confirm callout", ((Button)pane.lookupButton(ButtonType.OK)).getText());
                    assertFalse(((Button)pane.lookupButton(ButtonType.OK)).isDefaultButton());
                    assertTrue(pane.getHeight() < 650, "Short callout form should stay compact");
                    ((TextField)pane.lookup("#calloutNoteInput")).setText("Unable to cover scheduled shift");
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)view.getNamespace().get("scheduleTable");
                    table.getItems().stream().filter(s -> s.shift().id().equals(shift.id())).findFirst().ifPresent(table.getSelectionModel()::select);
                    ((Button)view.getNamespace().get("calloutButton")).fire(); return null;
                });
                assertTrue(dialog.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                String failure = fx(() -> ((Label)view.getNamespace().get("feedback")).getText());
                assertTrue(fx(() -> ((Label)view.getNamespace().get("feedback")).getStyleClass().contains("action-error")));
                if (rejection.equals("write-failure")) assertTrue(failure.contains("couldn't complete"), failure);
                else {
                    assertTrue(failure.contains(rejection.equals("started") ? "already started" : "already ended"), failure);
                    assertTrue(failure.contains("future scheduled shift"), failure);
                    assertTrue(failure.contains("new isolated development session"), failure);
                }
                // Invoke exactly the same refresh used by the five-second polling timer.
                fx(() -> {
                    var refresh = ScheduleController.class.getDeclaredMethod("refresh"); refresh.setAccessible(true);
                    refresh.invoke(view.getController()); return null;
                }); drain(context);
                fx(() -> {
                    var feedback = (Label)view.getNamespace().get("feedback");
                    assertEquals(failure, feedback.getText(), "Background polling must not erase an action failure");
                    assertTrue(feedback.isVisible()); assertTrue(feedback.isManaged());
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)view.getNamespace().get("scheduleTable");
                    assertEquals(OperationsSnapshot.Coverage.SCHEDULED, table.getSelectionModel().getSelectedItem().coverage());
                    return null;
                });
                assertEquals(before, local.records(), "Rejected callouts must not change records or assignment history");
                assertTrue(context.service.employee("r1-jordan").offers().isEmpty());
                assertTrue(context.service.manager().recoveries().stream().noneMatch(r -> r.recovery().shift().id().equals(shift.id())));
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    @Test void restoredControlsKeepCalloutRecipientsAcceptanceAndRestartConsistent() throws Exception {
        try (var context = new ApplicationContext()) {
            var seededClock = Clock.fixed(java.time.Instant.now(), java.time.ZoneOffset.UTC);
            var workspace = DevelopmentWorkspace.open(directory.resolve("r2-workflow"), seededClock, false);
            // Sarah's real workflow follows the sample stock recovery, with distinct event times.
            var clock = Clock.offset(seededClock, java.time.Duration.ofSeconds(1));
            context.service = ApplicationService.development(workspace.database(), clock);
            var shift = context.service.local().shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            context.scheduleDate = shift.window().start().atZone(DisplayText.ZONE).toLocalDate();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root, 1366, 768);
                for (String css : List.of("styles.css", "connected-ui.css", "incoming-shift-offer.css", "theme-light.css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                var shell = (AppShellController)shellLoader.getController(); shell.connect(context); shell.showSchedule(); return window;
            });
            try {
                drain(context);
                var callout = fillNextDialog(dialog -> {
                    ((TextField)dialog.lookup("#calloutNoteInput")).setText("Synthetic R2 end-to-end check");
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)pageLookup(stage.getScene(), "#scheduleTable");
                    table.getItems().stream().filter(s -> s.shift().id().equals(shift.id())).findFirst().ifPresent(table.getSelectionModel()::select);
                    ((Button)pageLookup(stage.getScene(), "#calloutButton")).fire(); return null;
                });
                assertTrue(callout.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                var calloutSaved = context.service.local().records().callouts().stream()
                        .filter(c -> c.originalShift().id().equals(shift.id())).findFirst().orElseThrow();
                assertEquals(shift, calloutSaved.originalShift());
                assertEquals(shift, context.service.local().records().shifts().stream().filter(s -> s.id().equals(shift.id())).findFirst().orElseThrow());
                assertTrue(context.service.manager().recoveries().stream().noneMatch(r -> r.recovery().shift().id().equals(shift.id())));
                assertTrue(context.service.employee("r1-jordan").offers().isEmpty(), "Callout alone must not send offers");
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#feedback")).getText().contains("Callout recorded"));
                    ((AppShellController)shellLoader.getController()).showSchedule(); return null;
                }); drain(context);
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<OperationsSnapshot.ScheduleItem>)pageLookup(stage.getScene(), "#scheduleTable");
                    var row = table.getItems().stream().filter(s -> s.shift().id().equals(shift.id())).findFirst().orElseThrow();
                    assertEquals(OperationsSnapshot.Coverage.UNCOVERED, row.coverage());
                    assertEquals("Sarah Martinez · Called out", table.getColumns().get(1).getCellData(row));
                    ((AppShellController)shellLoader.getController()).showDashboard(); return null;
                }); drain(context);
                fx(() -> {
                    String expectedUncovered = shift.window().start().atZone(DisplayText.ZONE).toLocalDate()
                            .equals(clock.instant().atZone(DisplayText.ZONE).toLocalDate()) ? "1" : "0";
                    assertEquals(expectedUncovered, ((Label)pageLookup(stage.getScene(), "#uncoveredCount")).getText());
                    assertEquals("Uncovered shift", ((Label)pageLookup(stage.getScene(), "#recoveryHeading")).getText());
                    assertTrue(((ListView<?>)pageLookup(stage.getScene(), "#activityList")).getItems().stream()
                            .anyMatch(e -> e.toString().contains("Sarah Martinez called out")));
                    ((AppShellController)shellLoader.getController()).showRecoveries(); return null;
                }); drain(context);
                var review = fillNextDialog(dialog -> ((Button)dialog.lookupButton(ButtonType.OK)).fire());
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#createButton")).fire(); return null; });
                assertTrue(review.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                var saved = context.service.manager().recoveries().stream().filter(v -> v.recovery().shift().id().equals(shift.id())).findFirst().orElseThrow();
                assertEquals(2, saved.offers().size()); assertTrue(context.service.employee("r1-marcus").offers().isEmpty());
                fx(() -> { ((AppShellController)shellLoader.getController()).showEmployeeViewPage(); return null; }); drain(context);
                fx(() -> {
                    @SuppressWarnings("unchecked") var selector = (ComboBox<com.shiftrepair.model.Employee>)pageLookup(stage.getScene(), "#availabilitySelector");
                    selector.getItems().stream().filter(e -> e.id().equals("r1-avery")).findFirst().ifPresent(selector::setValue); return null;
                }); drain(context);
                assertEquals("r1-avery", context.employeeId);
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#viewOfferButton")).fire(); return null; }); drain(context);
                fx(() -> {
                    assertEquals("Covering for Sarah Martinez", ((Label)pageLookup(stage.getScene(), "#originalEmployee")).getText());
                    ((Button)pageLookup(stage.getScene(), "#acceptButton")).fire();
                    ((Button)pageLookup(stage.getScene(), "#confirmAcceptButton")).fire(); return null;
                }); drain(context);
                fx(() -> {
                    assertEquals("Shift Accepted", ((Label)pageLookup(stage.getScene(), "#offerHeading")).getText());
                    assertFalse(pageLookup(stage.getScene(), "#responseActions").isVisible()); return null;
                });
                var reopened = DevelopmentWorkspace.open(directory.resolve("r2-workflow"), clock, false).service();
                var result = reopened.manager().recoveries().stream().filter(v -> v.recovery().id().equals(saved.recovery().id())).findFirst().orElseThrow();
                assertEquals(Optional.of("r1-avery"), result.assignment().orElseThrow().assignedEmployeeId());
                var rival = result.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
                assertEquals(com.shiftrepair.model.ShiftOffer.Status.CLOSED, rival.status());
                assertNotEquals(com.shiftrepair.service.RecoveryService.Code.ACCEPTED, reopened.respond("r1-jordan", rival.id(), true).code());
                assertTrue(reopened.employee("r1-avery").assignments().stream().anyMatch(s -> s.id().equals(shift.id())));
                fx(() -> { ((AppShellController)shellLoader.getController()).showDashboard(); return null; }); drain(context);
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#recoveryEmployee")).getText().contains("Sarah Martinez"));
                    assertTrue(((Label)pageLookup(stage.getScene(), "#pendingSummary")).getText().contains("Avery Thompson")); return null;
                });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }
    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void staleRecoveryCanBeReviewedAndHoursUpdatedWithoutAnotherCallout(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.now()));
            var workspace = DevelopmentWorkspace.open(directory.resolve("stale-recovery-ui"), clock, false);
            context.service = workspace.service(); var local = context.service.local();
            var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            clock.advance(java.time.Duration.ofMinutes(121));
            local.reportCallout(sarah, "Synthetic stale-hours recovery test");
            var recovery = local.create(sarah.id()).recovery().orElseThrow(); context.recoveryId = recovery.recovery().id();
            var originalRecords = local.records(); var eventsBefore = recovery.events();
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shellLoader.load(); var scene = new Scene(root,
                        theme.equals("light") ? 1280 : 1600, theme.equals("light") ? 850 : 900);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                var shell = (AppShellController)shellLoader.getController(); shell.connect(context); shell.showRecoveries(); return window;
            });
            try {
                drain(context);
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#feedback")).getText().contains("work-hour records need updating"));
                    assertTrue(((Button)pageLookup(stage.getScene(), "#createButton")).isDisable());
                    ((Button)pageLookup(stage.getScene(), "#viewRecoveryButton")).fire(); return null;
                }); drain(context);
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#feedback")).getText().contains("Review employee work hours"));
                    assertFalse(((Button)pageLookup(stage.getScene(), "#reviewCandidatesButton")).isDisable());
                    assertFalse(((Button)pageLookup(stage.getScene(), "#updateHoursButton")).isDisable());
                    @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)pageLookup(stage.getScene(), "#candidateTable");
                    var jordan = candidates.getItems().stream().filter(c -> c.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
                    assertEquals("Hours need updating", candidates.getColumns().get(3).getCellData(jordan));
                    writeSnapshot(stage.getScene(), "stale-hours-detail-" + theme);
                    writeImage(((ScrollPane)((BorderPane)stage.getScene().getRoot()).getCenter()).getContent().snapshot(null, null), "stale-hours-detail-" + theme + "-content");
                    return null;
                });
                var review = fillNextDialog(pane -> {
                    assertTrue(pane.getHeaderText().contains("No employee is currently eligible"));
                    assertEquals("Recheck candidates", ((Button)pane.lookupButton(ButtonType.OK)).getText());
                    assertFalse(((Button)pane.lookupButton(ButtonType.OK)).isDefaultButton());
                    snapshotDialog(pane, "recovery-confirmation-" + theme);
                    assertTrue(pane.lookupAll(".selection-title").stream().anyMatch(n -> n instanceof Label l && l.getText().startsWith("Hours need updating")));
                    assertTrue(pane.lookupAll(".label").stream().noneMatch(n -> n instanceof Label l && l.getText().contains("STALE_DATA")));
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#reviewCandidatesButton")).fire(); return null; });
                assertTrue(review.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                assertEquals(eventsBefore, local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId)).findFirst().orElseThrow().events());
                assertEquals(originalRecords, local.records()); assertTrue(local.employee("r1-jordan").offers().isEmpty());
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<com.shiftrepair.service.ScoringResult>)pageLookup(stage.getScene(), "#candidateTable");
                    table.getItems().stream().filter(c -> c.employeeId().equals("r1-jordan")).findFirst().ifPresent(table.getSelectionModel()::select);
                    ((Button)pageLookup(stage.getScene(), "#updateHoursButton")).fire(); return null;
                }); drain(context);
                fx(() -> { assertEquals("Jordan Lee", ((Label)pageLookup(stage.getScene(), "#selectedEmployee")).getText()); return null; });
                for (boolean confirm : List.of(false, true)) {
                    var hoursDialog = fillNextDialog(pane -> {
                        assertEquals("Update Employee Work Hours", pane.getHeaderText());
                        snapshotDialog(pane, "simplified-hours-" + theme);
                        assertTrue(pane.lookupAll(".label").stream().anyMatch(n -> n instanceof Label l
                                && l.getText().contains("Review candidates in Recovery Detail")));
                        ((TextField)pane.lookup("#actualHoursInput")).setText("12");
                        formDateTime(pane, "checkedThrough", clock.instant());
                        ((CheckBox)pane.lookup("#hoursAttestation")).setSelected(true);
                        ((Button)pane.lookupButton(confirm ? ButtonType.OK : ButtonType.CANCEL)).fire();
                    });
                    fx(() -> { ((Button)pageLookup(stage.getScene(), "#recordHoursButton")).fire(); return null; });
                    assertTrue(hoursDialog.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                    if (!confirm) { assertEquals(originalRecords, local.records()); assertTrue(local.employee("r1-jordan").offers().isEmpty()); }
                }
                var saved = local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId)).findFirst().orElseThrow();
                assertEquals(recovery.recovery().id(), saved.recovery().id()); assertEquals(2, local.manager().recoveries().size());
                assertTrue(saved.offers().isEmpty(), "Updating checked hours must not broadcast");
                assertTrue(RecoveryPresentation.newOfferCandidatesAvailable(saved));
                assertEquals(originalRecords.hours().stream().filter(h -> !h.employeeId().equals("r1-jordan")).toList(),
                        local.records().hours().stream().filter(h -> !h.employeeId().equals("r1-jordan")).toList());
                fx(() -> { ((AppShellController)shellLoader.getController()).showRecoveryDetail(); return null; }); drain(context);
                fx(() -> {
                    assertEquals("1", ((Label)pageLookup(stage.getScene(), "#eligibleCount")).getText());
                    return null;
                });
                var cancelledReview = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.CANCEL)).fire());
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#reviewCandidatesButton")).fire(); return null; });
                assertTrue(cancelledReview.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                assertTrue(local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId))
                        .findFirst().orElseThrow().offers().isEmpty(), "Cancelling current candidate review sends nothing");
                var confirmReview = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.OK)).fire());
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#reviewCandidatesButton")).fire(); return null; });
                assertTrue(confirmReview.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                var reopened = ApplicationService.development(workspace.database(), clock);
                var retained = reopened.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId)).findFirst().orElseThrow();
                assertEquals(1, retained.offers().size(), "Manager confirmation creates one new offer");
                assertTrue(retained.offers().stream().allMatch(o -> o.expiresAt().equals(
                        com.shiftrepair.service.OfferResponseWindowPolicy.deadline(o.createdAt(), o.shift().window().start()))));
                assertEquals(2, reopened.manager().recoveries().size());
                assertEquals(originalRecords.callouts(), reopened.local().records().callouts());
                assertEquals(originalRecords.shifts(), reopened.local().records().shifts());
                assertEquals(eventsBefore, retained.events().subList(0, eventsBefore.size()));
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }

    private void assertNoEmployeeSwitchingDisclaimer(Node node) {
        if (node instanceof Labeled label) assertNotEquals("Employee switching is not authentication.", label.getText());
        if (node instanceof ScrollPane scroll && scroll.getContent() != null) assertNoEmployeeSwitchingDisclaimer(scroll.getContent());
        else if (node instanceof Parent parent) parent.getChildrenUnmodifiable().forEach(this::assertNoEmployeeSwitchingDisclaimer);
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void managerRefinementsKeepPreviousLayoutsAndActualHoursWarnings(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.now()));
            context.service = DevelopmentWorkspace.open(directory.resolve("refinements"), clock, false).service();
            context.recoveryId = context.service.manager().recoveries().getFirst().recovery().id();
            // A saved session must continue warning about stale checked hours after the disclaimer is hidden.
            clock.advance(java.time.Duration.ofMinutes(121)); context.directoryEmployeeId = "r1-marcus";
            var records = context.service.local().records();
            for (String file : List.of("dashboard-placeholder", "recoveries-placeholder", "employees-placeholder", "recovery-detail")) {
                var view = loader(file);
                var stage = fx(() -> {
                    BorderPane shell = loader("app-shell").load(); Parent page = view.load();
                    ((BackendScreen)view.getController()).connect(context); shell.setCenter(page);
                    var scene = new Scene(shell, 1366, 768);
                    for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                        scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                    var window = new javafx.stage.Stage(); window.setScene(scene); window.show(); return window;
                });
                try {
                    drain(context);
                    fx(() -> {
                        var scene = stage.getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                        Label changed;
                        if (file.equals("recoveries-placeholder")) changed = scene.getRoot().lookupAll(".detail-label").stream()
                                .filter(n -> n instanceof Label l && l.getText().equals("Review shift coverage and recovery progress."))
                                .map(Label.class::cast).findFirst().orElseThrow();
                        else changed = (Label)view.getNamespace().get(file.equals("recovery-detail") ? "dataLabel" : "sourceNotice");
                        String text = changed.getText(); boolean visible = changed.isVisible();
                        if (!file.equals("recoveries-placeholder")) {
                            assertFalse(visible);
                            assertEquals(!file.equals("dashboard-placeholder"), changed.isManaged());
                        }
                        changed.setVisible(true);
                        if (file.equals("dashboard-placeholder")) changed.setText("Development sample data");
                        else if (file.equals("recoveries-placeholder")) changed.setText("Local workspace · offers are delivered in the app.");
                        scene.getRoot().applyCss(); scene.getRoot().layout();
                        var previous = new java.util.HashMap<Node,javafx.geometry.Bounds>();
                        for (Node card : scene.getRoot().lookupAll(".card")) previous.put(card, card.localToScene(card.getBoundsInLocal()));
                        changed.setText(text); changed.setVisible(visible);
                        scene.getRoot().applyCss(); scene.getRoot().layout();
                        for (var entry : previous.entrySet()) {
                            if (file.equals("dashboard-placeholder")) continue;
                            var after = entry.getKey().localToScene(entry.getKey().getBoundsInLocal());
                            assertEquals(entry.getValue().getMinX(), after.getMinX(), 1, file);
                            assertEquals(entry.getValue().getMinY(), after.getMinY(), 1, file);
                            assertEquals(entry.getValue().getWidth(), after.getWidth(), 1, file);
                            assertEquals(entry.getValue().getHeight(), after.getHeight(), 1, file);
                        }
                        if (file.equals("employees-placeholder")) {
                            assertTrue(((Label)view.getNamespace().get("verificationNotice")).getText().contains("Hours need updating"));
                            assertEquals("Unavailable", ((Label)view.getNamespace().get("selectedActualHours")).getText());
                            assertTrue(((Label)view.getNamespace().get("verificationNotice")).isVisible());
                        }
                        if (file.equals("recovery-detail")) {
                            var button = (Button)view.getNamespace().get("approvalButton");
                            assertTrue(button.isDisable()); assertTrue(button.isVisible()); assertTrue(button.isManaged());
                            var flow = (Label)view.getNamespace().get("flowOffer");
                            assertTrue(flow.getText().startsWith("Offers sent")); assertTrue(flow.getStyleClass().contains("flow-complete"));
                        }
                        writeImage(((ScrollPane)view.getRoot()).getContent().snapshot(null, null), "final-refinements-" + file + "-" + theme);
                        return null;
                    });
                } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
            }
            assertEquals(records, context.service.local().records());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void overtimeActionAllowsPendingAndExistingDecisionsButNotOrdinaryCandidatesOrClosedRecoveries(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.now()));
            context.service = DevelopmentWorkspace.open(directory.resolve("approval-refinements"), clock, false).service();
            var local = context.service.local();
            var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            clock.advance(java.time.Duration.ofSeconds(1)); local.reportCallout(sarah, "Synthetic overtime control regression");
            var recovery = local.create(sarah.id()).recovery().orElseThrow(); context.recoveryId = recovery.recovery().id();
            var view = loader("recovery-detail");
            var stage = fx(() -> {
                BorderPane shell = loader("app-shell").load(); Parent page = view.load();
                ((BackendScreen)view.getController()).connect(context); shell.setCenter(page);
                var scene = new Scene(shell, 1366, 768);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show(); return window;
            });
            try {
                drain(context);
                for (var decision : List.of(com.shiftrepair.model.OvertimeApproval.Decision.APPROVED, com.shiftrepair.model.OvertimeApproval.Decision.DENIED)) {
                    fx(() -> {
                        var button = (Button)view.getNamespace().get("approvalButton");
                        @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)view.getNamespace().get("candidateTable");
                        @SuppressWarnings("unchecked") var pending = (TableView<com.shiftrepair.service.ScoringResult>)view.getNamespace().get("approvalTable");
                        candidates.getItems().stream().filter(c -> c.employeeId().equals("r1-jordan")).findFirst().ifPresent(candidates.getSelectionModel()::select);
                        assertTrue(button.isDisable(), "An ordinary eligible candidate does not need an overtime decision");
                        var table = decision == com.shiftrepair.model.OvertimeApproval.Decision.APPROVED ? pending : candidates;
                        table.getItems().stream().filter(c -> c.employeeId().equals("r1-marcus")).findFirst().ifPresentOrElse(table.getSelectionModel()::select,
                                () -> fail("Existing overtime candidate must remain selectable"));
                        assertFalse(button.isDisable(), "A recorded approval must remain editable even after eligibility becomes ELIGIBLE");
                        return null;
                    });
                    clock.advance(java.time.Duration.ofSeconds(1));
                    var dialog = fillNextDialog(pane -> {
                        for (Node node : pane.lookupAll(".text-field")) if (node instanceof TextField input) {
                            if (input.getAccessibleText().equals("Additional overtime hours authorized")) input.setText("8");
                            else if (input.getAccessibleText().equals("Reason for decision")) input.setText("Synthetic manager review");
                        }
                        @SuppressWarnings("unchecked") var choice = (ComboBox<com.shiftrepair.model.OvertimeApproval.Decision>)pane.lookupAll(".combo-box").stream().findFirst().orElseThrow();
                        assertEquals("Review Overtime Approval", pane.getHeaderText());
                        assertTrue(pane.lookupAll(".label").stream().anyMatch(n -> n instanceof Label l && l.getText().contains("Marcus Johnson")));
                        snapshotDialog(pane, "simplified-overtime-" + theme);
                        choice.setValue(decision);
                        assertEquals(decision == OvertimeApproval.Decision.APPROVED ? "Approve overtime" : "Deny overtime",
                                ((Button)pane.lookupButton(ButtonType.OK)).getText());
                        ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    });
                    fx(() -> { ((Button)view.getNamespace().get("approvalButton")).fire(); return null; });
                    assertTrue(dialog.await(12, TimeUnit.SECONDS)); drain(context); drain(context);
                    assertEquals(decision, local.recoveryData().approvals().stream().filter(a -> a.employeeId().equals("r1-marcus"))
                            .max(java.util.Comparator.comparing(com.shiftrepair.model.OvertimeApproval::decidedAt)).orElseThrow().decision());
                }
                fx(() -> {
                    @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)view.getNamespace().get("candidateTable");
                    candidates.getItems().stream().filter(c -> c.employeeId().equals("r1-marcus")).findFirst().ifPresent(candidates.getSelectionModel()::select);
                    assertFalse(((Button)view.getNamespace().get("approvalButton")).isDisable(), "A denied decision must also remain editable");
                    assertTrue(((Label)view.getNamespace().get("flowOffer")).getText().startsWith("Offers sent")); return null;
                });
                var jordan = local.employee("r1-jordan").offers().stream().filter(o -> o.recoveryId().equals(context.recoveryId)).findFirst().orElseThrow();
                assertEquals(com.shiftrepair.service.RecoveryService.Code.ACCEPTED, local.respond("r1-jordan", jordan.id(), true).code());
                fx(() -> {
                    var refresh = RecoveryDetailController.class.getDeclaredMethod("refresh"); refresh.setAccessible(true); refresh.invoke(view.getController()); return null;
                }); drain(context);
                fx(() -> {
                    @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)view.getNamespace().get("candidateTable");
                    candidates.getItems().stream().filter(c -> c.employeeId().equals("r1-marcus")).findFirst().ifPresent(candidates.getSelectionModel()::select);
                    assertTrue(((Button)view.getNamespace().get("approvalButton")).isDisable());
                    assertTrue(((Label)view.getNamespace().get("flowOffer")).getStyleClass().contains("flow-complete")); return null;
                });
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); }
        }
    }
    private void assertEmployeeOfferHasNoDiagnostics(FXMLLoader incoming) {
        for (String removed : List.of("reasonsToggle", "reasonsBox", "coverageScore", "eligibilitySummary", "resetButton", "scheduleButton"))
            assertNull(incoming.getNamespace().get(removed), removed + " must be removed from the employee UI");
        assertEquals("Synthetic demo data", ((Label)incoming.getNamespace().get("demoLabel")).getText());
        Parent page = incoming.getRoot();
        assertNoTechnicalText(page);
    }

    @ParameterizedTest @ValueSource(strings = {"permitted", "stale"})
    void recoveryDetailWithoutActionableApprovalsUsesRecordedOfferEvents(String scenario) throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            context.service = DevelopmentWorkspace.open(directory.resolve("no-approval-action"), clock, false).service();
            var local = context.service.local();
            if (scenario.equals("permitted")) {
                var settings = local.records().settings();
                local.settings(new OperationalData.Settings(settings.weekStarts(), settings.threshold(), com.shiftrepair.model.OvertimePolicy.Mode.PERMITTED));
            } else clock.advance(java.time.Duration.ofMinutes(121));
            var sarah = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            local.reportCallout(sarah, "Synthetic offer-flow presentation regression");
            var saved = local.create(sarah.id()).recovery().orElseThrow(); context.recoveryId = saved.recovery().id();
            var view = loader("recovery-detail");
            var scene = fx(() -> { Parent page = view.load(); ((BackendScreen)view.getController()).connect(context); return new Scene(page); });
            try {
                drain(context);
                fx(() -> {
                    var button = (Button)view.getNamespace().get("approvalButton");
                    @SuppressWarnings("unchecked") var candidates = (TableView<com.shiftrepair.service.ScoringResult>)view.getNamespace().get("candidateTable");
                    assertTrue(((TableView<?>)view.getNamespace().get("approvalTable")).getItems().isEmpty());
                    for (var candidate : candidates.getItems()) {
                        candidates.getSelectionModel().select(candidate); assertTrue(button.isDisable());
                    }
                    var flow = (Label)view.getNamespace().get("flowOffer");
                    boolean event = saved.events().stream().anyMatch(e -> e.type() == com.shiftrepair.service.RecoveryView.EventType.OFFER_CREATED);
                    if (event) { assertTrue(flow.getText().startsWith("Offers sent")); assertTrue(flow.getStyleClass().contains("flow-current")); }
                    else { assertEquals("No offers sent", flow.getText()); assertTrue(flow.getStyleClass().contains("flow-next")); }
                    assertEquals(scenario.equals("permitted"), event);
                    return null;
                });
                assertEquals(saved.events(), local.manager().recoveries().stream().filter(v -> v.recovery().id().equals(context.recoveryId))
                        .findFirst().orElseThrow().events(), "Rendering must never fabricate offer events");
            } finally { fx(() -> { scene.setRoot(new StackPane()); return null; }); }
        }
    }
    private void assertNoTechnicalText(Node node) {
        if (node instanceof Labeled labeled) {
            String text = labeled.getText();
            for (String forbidden : List.of("Technical details", "Diagnostics", "Exact score", "Optional[", "Employee ID:", "Offer ID:", "Shift ID:", "Suitability", "MISSING_QUALIFICATION", "demo-jordan"))
                assertFalse(text != null && text.contains(forbidden), () -> "Employee UI exposes: " + text);
        }
        if (node instanceof ScrollPane scroll && scroll.getContent() != null) assertNoTechnicalText(scroll.getContent());
        else if (node instanceof Parent parent) parent.getChildrenUnmodifiable().forEach(this::assertNoTechnicalText);
    }
    private Node pageLookup(Scene scene, String selector) {
        var page = ((BorderPane)scene.getRoot()).getCenter();
        return page instanceof ScrollPane scroll ? scroll.getContent().lookup(selector) : page.lookup(selector);
    }
    private void drain(ApplicationContext context) throws Exception {
        var completed = new CountDownLatch(1);
        context.submit(() -> true, x -> completed.countDown(), e -> completed.countDown());
        assertTrue(completed.await(15, TimeUnit.SECONDS));
    }
    private CountDownLatch fillNextDialog(java.util.function.Consumer<DialogPane> fill) throws Exception {
        var filled = new CountDownLatch(1);
        fx(() -> {
            var timer = new javafx.animation.Timeline();
            int[] ticks = {0};
            timer.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(50), event -> {
                var dialog = List.copyOf(javafx.stage.Window.getWindows()).stream().filter(javafx.stage.Window::isShowing)
                        .map(w -> w.getScene().getRoot()).filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst();
                if (dialog.isPresent()) {
                    timer.stop();
                    Platform.runLater(() -> {
                    try {
                        fill.accept(dialog.get());
                        var error = (Label)dialog.get().lookup("#entryValidation");
                        if (error != null && !error.getText().isEmpty()) throw new AssertionError("Form validation: " + error.getText());
                    }
                    catch (Throwable error) { asynchronousErrors.add(error); ((Button)dialog.get().lookupButton(ButtonType.CANCEL)).fire(); }
                    finally { filled.countDown(); }
                    });
                } else if (++ticks[0] >= 200) { timer.stop(); filled.countDown(); asynchronousErrors.add(new AssertionError("Expected entry dialog did not open")); }
            }));
            timer.setCycleCount(javafx.animation.Animation.INDEFINITE); timer.play(); return null;
        });
        return filled;
    }
    @ParameterizedTest @CsvSource({"light,true", "light,false", "dark,true", "dark,false"})
    void scheduleOvertimeDialogRequiresExplicitDecisionAndShowsSavedOutcome(String theme, boolean approve) throws Exception {
        try (var context = new ApplicationContext()) {
            var path = directory.resolve("schedule-overtime-ui.db");
            context.service = new ApplicationService(path, Clock.systemUTC());
            var local = context.service.local(); var now = java.time.Instant.now();
            var settings = new OperationalData.Settings(now.atZone(DisplayText.ZONE).toLocalDate().minusDays(3).getDayOfWeek(),
                    new java.math.BigDecimal("40"), com.shiftrepair.model.OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED);
            local.settings(settings);
            var worker = new com.shiftrepair.model.Employee("overtime-worker", "Alex Rivera", com.shiftrepair.model.Employee.EmploymentStatus.ACTIVE,
                    ManualEntry.qualifications("ROLE:Cashier\nSKILL:Register"), new com.shiftrepair.model.Availability(List.of(settings.period(now))));
            local.saveEmployee(worker, null);
            local.recordHours(worker.id(), settings.period(now), new java.math.BigDecimal("39"), now);
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1366, 768);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showSchedule(); return window;
            });
            try {
                drain(context);
                var firstDialog = fillNextDialog(dialog -> {
                    @SuppressWarnings("unchecked") var assignee = (ComboBox<com.shiftrepair.model.Employee>)dialog.lookup("#assigneeInput");
                    assignee.setValue(worker);
                    @SuppressWarnings("unchecked") var location = (ComboBox<String>)dialog.lookup("#locationInput");
                    location.getEditor().setText("Main Store");
                    formDateTime(dialog, "start", now.plusSeconds(7200));
                    formDateTime(dialog, "end", now.plusSeconds(14400));
                    formQualifications(dialog, "requirementsInput", "addRequirement", "ROLE:Cashier", "SKILL:Register");
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#newShiftButton")).fire(); return null; });
                assertTrue(firstDialog.await(12, TimeUnit.SECONDS));
                var approvalDialog = fillNextDialog(dialog -> {
                    assertTrue(dialog.lookup("#scheduleOvertimeDecisionInput") instanceof ComboBox<?>);
                    assertEquals(3, dialog.lookupAll(".overtime-metric").size());
                    assertNotNull(dialog.lookup(".overtime-required"));
                    try { writeImage(dialog.snapshot(null, null), "schedule-overtime-" + theme + "-" + approve); }
                    catch (Exception error) { throw new RuntimeException(error); }
                    @SuppressWarnings("unchecked") var choice = (ComboBox<com.shiftrepair.model.ScheduleOvertimeDecision.Decision>)
                            dialog.lookup("#scheduleOvertimeDecisionInput");
                    choice.setValue(approve ? com.shiftrepair.model.ScheduleOvertimeDecision.Decision.APPROVED
                            : com.shiftrepair.model.ScheduleOvertimeDecision.Decision.DENIED);
                    assertEquals(approve ? "Approve overtime" : "Deny overtime",
                            ((Button)dialog.lookupButton(ButtonType.OK)).getText());
                    ((TextField)dialog.lookup("#scheduleOvertimeHoursInput")).setText("2");
                    ((TextField)dialog.lookup("#scheduleOvertimeReasonInput")).setText("Manager reviewed staffing need");
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                assertTrue(approvalDialog.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().scheduleDecisions().size() == 1);
                assertEquals(approve ? 1 : 0, local.records().shifts().size());
                assertEquals(approve ? com.shiftrepair.model.ScheduleOvertimeDecision.Decision.APPROVED
                        : com.shiftrepair.model.ScheduleOvertimeDecision.Decision.DENIED,
                        new ApplicationService(path, Clock.systemUTC()).local().records().scheduleDecisions().getFirst().decision());
                drain(context);
                if (!approve) fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#feedback")).getText().contains("No shift was saved"));
                    return null;
                });
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); }
        }
    }
    private void awaitRecord(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(50);
        assertTrue(condition.getAsBoolean());
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void standaloneFormsScheduleCalloutBroadcastAndAcceptanceWithoutDemoGeneration(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = new ApplicationService(directory.resolve("standalone-controls.db"), Clock.systemUTC());
            var local = context.service.local(); var now = java.time.Instant.now();
            // Keep this real-time form fixture safely inside its configured week, even on Sunday night.
            var settings = new OperationalData.Settings(now.atZone(DisplayText.ZONE).toLocalDate().minusDays(3).getDayOfWeek(), new java.math.BigDecimal("40"), com.shiftrepair.model.OvertimePolicy.Mode.MANAGER_APPROVAL_REQUIRED);
            local.settings(settings);
            var owner = new com.shiftrepair.model.Employee("scheduled-owner", "Sam Carter", com.shiftrepair.model.Employee.EmploymentStatus.ACTIVE,
                    ManualEntry.qualifications("ROLE:Cashier\nSKILL:Register"), new com.shiftrepair.model.Availability(List.of(settings.period(now))));
            local.saveEmployee(owner, null); local.recordHours(owner.id(), settings.period(now), java.math.BigDecimal.ZERO, now);
            var shellLoader = loader("app-shell");
            var stage = fx(() -> {
                Parent shell = shellLoader.load(); var scene = new Scene(shell, 1366, 768);
                for (String css : List.of("styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shellLoader.getController()).connect(context);
                ((AppShellController)shellLoader.getController()).showEmployees(); return window;
            });
            try {
                drain(context);
                var employeeDialog = fillNextDialog(dialog -> {
                    ((TextField)dialog.lookup("#employeeNameInput")).setText("Taylor Brooks");
                    formQualifications(dialog, "qualificationsInput", "addQualification", "ROLE:Cashier", "SKILL:Register");
                    formAvailability(dialog, settings.period(now).start(), settings.period(now).end());
                    snapshotDialog(dialog, "standalone-employee-form-" + theme);
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#addEmployeeButton")).fire(); return null; });
                assertTrue(employeeDialog.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.records().employees().size() == 2);
                var candidate = local.records().employees().stream().filter(e -> e.name().equals("Taylor Brooks")).findFirst().orElseThrow();
                local.recordHours(candidate.id(), settings.period(now), java.math.BigDecimal.ZERO, java.time.Instant.now());
                fx(() -> { ((AppShellController)shellLoader.getController()).showSchedule(); return null; }); drain(context);
                var start = now.plusSeconds(7200); var end = now.plusSeconds(14400);
                var shiftDialog = fillNextDialog(dialog -> {
                    @SuppressWarnings("unchecked") var employee = (ComboBox<com.shiftrepair.model.Employee>)dialog.lookup("#assigneeInput"); employee.setValue(owner);
                    @SuppressWarnings("unchecked") var location = (ComboBox<String>)dialog.lookup("#locationInput");
                    location.getEditor().setText("North Shop");
                    formDateTime(dialog, "start", start);
                    formDateTime(dialog, "end", end);
                    formQualifications(dialog, "requirementsInput", "addRequirement", "ROLE:Cashier", "SKILL:Register");
                    snapshotDialog(dialog, "standalone-shift-form-" + theme);
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#newShiftButton")).fire(); return null; });
                assertTrue(shiftDialog.await(12, TimeUnit.SECONDS)); awaitRecord(() -> local.records().shifts().size() == 1);
                drain(context);
                var calloutDialog = fillNextDialog(dialog -> {
                    ((TextField)dialog.lookup("#calloutNoteInput")).setText("Unable to cover scheduled shift");
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> {
                    ((TableView<?>)pageLookup(stage.getScene(), "#scheduleTable")).getSelectionModel().selectFirst();
                    ((Button)pageLookup(stage.getScene(), "#calloutButton")).fire(); return null;
                });
                assertTrue(calloutDialog.await(12, TimeUnit.SECONDS)); awaitRecord(() -> local.records().callouts().size() == 1); drain(context); drain(context);
                fx(() -> {
                    assertFalse(pageLookup(stage.getScene(), "#seedButton").isVisible());
                    assertFalse(pageLookup(stage.getScene(), "#newScenarioButton").isVisible()); return null;
                });
                var reviewDialog = fillNextDialog(dialog -> {
                    assertTrue(dialog.getHeaderText().contains("local in-app offers"));
                    assertTrue(dialog.lookupAll(".titled-pane").isEmpty());
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#createButton")).fire(); return null; });
                assertTrue(reviewDialog.await(12, TimeUnit.SECONDS)); awaitRecord(() -> !context.service.manager().recoveries().isEmpty()); drain(context); drain(context);
                var recovery = context.service.manager().recoveries().getFirst();
                assertEquals(1, recovery.offers().size());
                fx(() -> {
                    assertTrue(((Label)pageLookup(stage.getScene(), "#calloutSummary")).getText().contains("Sam Carter"));
                    context.employeeId = candidate.id(); context.offerId = recovery.offers().getFirst().id();
                    ((AppShellController)shellLoader.getController()).showIncomingShiftOffer(); return null;
                }); drain(context);
                fx(() -> {
                    assertNoTechnicalText(((ScrollPane)((BorderPane)stage.getScene().getRoot()).getCenter()).getContent());
                    ((Button)pageLookup(stage.getScene(), "#acceptButton")).fire();
                    ((Button)pageLookup(stage.getScene(), "#confirmAcceptButton")).fire(); return null;
                }); drain(context);
                assertEquals(candidate.id(), new ApplicationService(directory.resolve("standalone-controls.db"), Clock.systemUTC()).operations().shifts().getFirst().shift().assignedEmployeeId().orElseThrow());
                fx(() -> { writeSnapshot(stage.getScene(), "standalone-accepted-" + theme); return null; });
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); }
        }
    }
    private void snapshotDialog(DialogPane dialog, String name) {
        try { writeSnapshot(dialog.getScene(), name); }
        catch (Exception error) { throw new RuntimeException(error); }
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void consequentialDialogHasExplicitSafeActionsAndFitsDesktop(String theme) throws Exception {
        var stage = fx(() -> {
            var window = new javafx.stage.Stage();
            var scene = new Scene(new StackPane(), theme.equals("light") ? 1280 : 1600,
                    theme.equals("light") ? 850 : 900);
            for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
            window.setScene(scene); window.show(); return window;
        });
        try {
            var dialog = fx(() -> {
                var type = Class.forName("com.shiftrepair.controller.Dialogs");
                var factory = type.getDeclaredMethod("confirmation", Node.class, String.class, String.class, String.class, boolean.class);
                factory.setAccessible(true);
                var alert = (Alert) factory.invoke(null, stage.getScene().getRoot(), "Cancel recovery",
                        "Outstanding offers will be withdrawn. This decision will be recorded.", "Cancel recovery", true);
                alert.show(); return alert;
            });
            fx(() -> {
                var pane = dialog.getDialogPane();
                var action = (Button) pane.lookupButton(ButtonType.OK);
                var cancel = (Button) pane.lookupButton(ButtonType.CANCEL);
                assertEquals("Cancel recovery", action.getText());
                assertFalse(action.isDefaultButton());
                assertTrue(cancel.isCancelButton());
                assertEquals(stage, dialog.getOwner());
                assertTrue(pane.getWidth() < 650);
                assertTrue(pane.getHeight() < 400);
                snapshotDialog(pane, "action-confirmation-" + theme);
                cancel.fire();
                return null;
            });
            assertEquals(ButtonType.CANCEL, dialog.getResult());
        } finally { fx(() -> { stage.close(); return null; }); }
    }

    @Test void decliningAnOfferRequiresConfirmationAndCancelKeepsItPending() throws Exception {
        try (var context = new ApplicationContext()) {
            var clock = new ApplicationServiceTest.MutableClock();
            clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.now()));
            var workspace = DevelopmentWorkspace.open(directory.resolve("decline-confirmation"), clock, false);
            context.service = workspace.service();
            var local = context.service.local();
            var shift = local.shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
            local.reportCallout(shift, "Cannot cover scheduled shift");
            var sent = local.create(shift.id()).recovery().orElseThrow();
            var offer = sent.offers().stream().filter(o -> o.status() == ShiftOffer.Status.PENDING).findFirst().orElseThrow();
            context.employeeId = offer.employeeId(); context.offerId = offer.id();
            var loader = loader("app-shell");
            var stage = fx(() -> {
                Parent root = loader.load(); var scene = new Scene(root, 1280, 850);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-dark.css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)loader.getController()).connect(context);
                ((AppShellController)loader.getController()).showIncomingShiftOffer(); return window;
            });
            try {
                drain(context);
                var cancel = fillNextDialog(pane -> {
                    assertEquals("Decline offer", ((Button)pane.lookupButton(ButtonType.OK)).getText());
                    ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#declineButton")).fire(); return null; });
                assertTrue(cancel.await(12, TimeUnit.SECONDS));
                assertEquals(ShiftOffer.Status.PENDING, local.employee(offer.employeeId()).offers().stream()
                        .filter(o -> o.id().equals(offer.id())).findFirst().orElseThrow().status());
                var confirm = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.OK)).fire());
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#declineButton")).fire(); return null; });
                assertTrue(confirm.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> local.employee(offer.employeeId()).offers().stream()
                        .anyMatch(o -> o.id().equals(offer.id()) && o.status() == ShiftOffer.Status.DECLINED));
            } finally { fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; }); drain(context); }
        }
    }

    @Test void failedOperationShowsSafeMessageWithoutStorageDiagnostics() throws Exception {
        try (var context = new ApplicationContext()) {
            var label = new AtomicReference<Label>();
            var scene = fx(() -> {
                var feedback = new Label();
                label.set(feedback);
                var page = new javafx.scene.layout.VBox(feedback);
                var controller = new BackendScreen() {
                    protected Node root() { return page; }
                    protected Label message() { return feedback; }
                    protected void refresh() {
                        run(() -> { throw new IllegalStateException("SQL internal-offer-id C:/private/database.db"); }, value -> { });
                    }
                };
                controller.connect(context);
                return new Scene(page);
            });
            drain(context);
            fx(() -> {
                assertTrue(label.get().getText().contains("Refresh to check the current status"));
                assertFalse(label.get().getText().contains("SQL"));
                assertFalse(label.get().getText().contains("internal-offer-id"));
                assertFalse(label.get().getText().contains("database.db"));
                assertFalse(scene.getRoot().isDisable());
                scene.setRoot(new StackPane());
                return null;
            });
        }
    }

    @Test void candidateReviewUsesNamesAndGroupsEligibilityWithoutDiagnostics() throws Exception {
        var service = ApplicationService.demo(directory.resolve("review.db"), Clock.systemUTC());
        var demo = service.initializeDemo();
        var candidates = service.preview("demo-shift-1");
        fx(() -> {
            var review = CandidateReview.content(candidates, DisplayText.names(Optional.of(demo)));
            var body = (javafx.scene.layout.VBox)review.getContent();
            var headings = body.getChildren().stream().filter(Label.class::isInstance).map(Label.class::cast).map(Label::getText).toList();
            assertEquals(List.of("Eligible · 2", "Approval needed · 1", "Not eligible · 2"), headings);
            var cards = body.getChildren().stream().filter(javafx.scene.layout.VBox.class::isInstance)
                    .map(javafx.scene.layout.VBox.class::cast).toList();
            assertEquals(5, cards.size());
            assertEquals("Jordan Lee", ((Label)cards.getFirst().getChildren().getFirst()).getText());
            for (var card : cards) {
                assertEquals(3, card.getChildren().size());
                assertTrue(card.getChildren().stream().noneMatch(TitledPane.class::isInstance));
                assertFalse(((Label)card.getChildren().get(2)).getText().contains("MISSING_QUALIFICATION"));
            }
            var shell = new StackPane(review);
            shell.getStyleClass().addAll("app-shell", "candidate-dialog");
            var scene = new Scene(shell, 720, 620);
            for (String css : new String[]{"styles.css", "connected-ui.css", "theme-light.css"})
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/"+css).toExternalForm());
            scene.getRoot().applyCss(); scene.getRoot().layout();
            writeSnapshot(scene, "candidate-review-light");
            return null;
        });
    }

    private void writeSnapshot(Scene scene, String name) throws Exception {
        writeImage(scene.snapshot(null), name);
    }
    private void writeImage(WritableImage image, String name) throws Exception {
        var output = Path.of("target", "ui-review", name + ".png");
        Files.createDirectories(output.getParent());
        int w = (int)image.getWidth(), h = (int)image.getHeight();
        int[] pixels = new int[w*h];
        image.getPixelReader().getPixels(0,0,w,h,PixelFormat.getIntArgbInstance(),pixels,0,w);
        var buffered = new java.awt.image.BufferedImage(w,h,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        buffered.setRGB(0,0,w,h,pixels,0,w);
        javax.imageio.ImageIO.write(buffered,"png",output.toFile());
    }

    @Test void realEmployeeControlsAcceptOfferAndManagerDetailRefreshesCoveredStatus() throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = ApplicationService.demo(directory.resolve("controls.db"), Clock.systemUTC());
            context.service.initializeDemo();
            var created = context.service.create("demo-shift-1").recovery().orElseThrow();
            context.recoveryId = created.recovery().id();
            context.employeeId = "demo-jordan";
            var employee = loader("employee-view-placeholder");
            var scene = fx(() -> {
                Parent page = employee.load();
                ((BackendScreen)employee.getController()).connect(context);
                return new Scene(page);
            });
            drain(context);
            fx(() -> {
                assertNotNull(context.offerId);
                assertFalse(((Button)employee.getNamespace().get("viewOfferButton")).isDisable());
                assertEquals(0, ((TableView<?>)employee.getNamespace().get("upcomingShiftsTable")).getItems().size());
                assertEquals("1 pending", ((Label)employee.getNamespace().get("offerStatus")).getText());
                assertEquals("Jordan Lee", ((Label)employee.getNamespace().get("employeeName")).getText());
                assertEquals(0, ((ComboBox<?>)employee.getNamespace().get("historySelector")).getItems().size());
                return null;
            });
            var incoming = loader("incoming-shift-offer");
            fx(() -> {
                Parent page = incoming.load();
                ((BackendScreen)incoming.getController()).connect(context);
                scene.setRoot(page);
                return null;
            });
            drain(context);
            fx(() -> {
                assertEmployeeOfferHasNoDiagnostics(incoming);
                ((Button)incoming.getNamespace().get("acceptButton")).fire();
                assertTrue(((Node)incoming.getNamespace().get("confirmationBox")).isVisible());
                ((Button)incoming.getNamespace().get("confirmAcceptButton")).fire();
                return null;
            });
            drain(context);
            fx(() -> {
                assertEquals("Accepted", ((Label)incoming.getNamespace().get("offerStatus")).getText());
                assertEquals("Shift Accepted", ((Label)incoming.getNamespace().get("offerHeading")).getText());
                assertEquals("You have successfully been assigned this shift.", ((Label)incoming.getNamespace().get("responseMessage")).getText());
                assertEquals("Assignment confirmed", ((Label)incoming.getNamespace().get("timeRemaining")).getText());
                assertEmployeeOfferHasNoDiagnostics(incoming);
                assertFalse(((Node)incoming.getNamespace().get("responseActions")).isVisible());
                assertTrue(((Button)incoming.getNamespace().get("doneButton")).isVisible());
                return null;
            });
            // Reopen the isolated database to check durable assignment and competing-offer protection.
            var reopened = ApplicationService.demo(directory.resolve("controls.db"), Clock.systemUTC());
            var saved = reopened.manager().recoveries().stream()
                    .filter(v -> v.recovery().id().equals(context.recoveryId)).findFirst().orElseThrow();
            assertEquals("demo-jordan", saved.assignment().orElseThrow().assignedEmployeeId().orElseThrow());
            var rival = saved.offers().stream().filter(o -> !o.employeeId().equals("demo-jordan")).findFirst().orElseThrow();
            assertEquals(com.shiftrepair.model.ShiftOffer.Status.CLOSED, rival.status());
            assertNotEquals(com.shiftrepair.service.RecoveryService.Code.ACCEPTED,
                    reopened.respond(rival.employeeId(), rival.id(), true).code());
            var detail = loader("recovery-detail");
            fx(() -> {
                Parent page = detail.load();
                ((BackendScreen)detail.getController()).connect(context);
                scene.setRoot(page);
                return null;
            });
            drain(context);
            fx(() -> {
                assertEquals("Covered — employee accepted", ((Label)detail.getNamespace().get("recoveryStatus")).getText());
                assertEquals(1, ((TableView<?>)detail.getNamespace().get("approvalTable")).getItems().size());
                assertTrue(((Label)detail.getNamespace().get("flowResult")).getText().contains("Jordan Lee"));
                assertTrue(((Button)detail.getNamespace().get("cancelButton")).isDisable());
                assertNull(detail.getNamespace().get("diagnosticsText"));
                assertTrue(((Label)detail.getNamespace().get("flowResult")).getText().contains("Jordan Lee"));
                scene.setRoot(new StackPane());
                return null;
            });
            var afterAcceptance = loader("employee-view-placeholder");
            fx(() -> {
                Parent page = afterAcceptance.load();
                ((BackendScreen)afterAcceptance.getController()).connect(context);
                scene.setRoot(page);
                return null;
            });
            drain(context);
            fx(() -> {
                assertEquals("0 pending", ((Label)afterAcceptance.getNamespace().get("offerStatus")).getText());
                assertEquals(0, ((ComboBox<?>)afterAcceptance.getNamespace().get("offerSelector")).getItems().size());
                assertEquals(1, ((ComboBox<?>)afterAcceptance.getNamespace().get("historySelector")).getItems().size());
                assertEquals(1, ((TableView<?>)afterAcceptance.getNamespace().get("upcomingShiftsTable")).getItems().size());
                scene.setRoot(new StackPane());
                return null;
            });
        }
    }

    @ParameterizedTest @CsvSource({"1366,768,light", "1600,900,light", "1366,768,dark", "1600,900,dark"})
    void connectedScreensFitDesktopViewportsAndRenderBothThemes(int width, int height, String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = ApplicationService.demo(directory.resolve("layout.db"), Clock.systemUTC());
            context.service.initializeDemo();
            var recovery = context.service.create("demo-shift-1").recovery().orElseThrow();
            context.recoveryId = recovery.recovery().id(); context.employeeId = "demo-jordan";
            context.offerId = recovery.offers().stream().filter(o -> o.employeeId().equals(context.employeeId)).findFirst().orElseThrow().id();
            if (theme.equals("dark")) context.service.respond(context.employeeId, context.offerId, true);
            for (String file : new String[]{"dashboard-placeholder", "schedule-placeholder", "employees-placeholder",
                    "recoveries-placeholder", "recovery-detail", "employee-view-placeholder", "incoming-shift-offer"}) {
                var view = loader(file);
                var scene = fx(() -> {
                    BorderPane shell = loader("app-shell").load();
                    Parent page = view.load();
                    ((BackendScreen)view.getController()).connect(context);
                    shell.setCenter(page);
                    var result = new Scene(shell, width, height);
                    for (String css : new String[]{"styles.css", "incoming-shift-offer.css", "connected-ui.css", "theme-" + theme + ".css"})
                        result.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                    return result;
                });
                drain(context);
                fx(() -> {
                    scene.getRoot().applyCss(); scene.getRoot().layout();
                    ScrollPane scroll = (ScrollPane)view.getNamespace().get("page");
                    assertTrue(scroll.getViewportBounds().getWidth() > 800, file);
                    assertTrue(scroll.getContent().getLayoutBounds().getWidth() <= scroll.getViewportBounds().getWidth() + 1,
                            file + " must not overflow its horizontal viewport");
                    assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, scroll.getVbarPolicy());
                    if (file.equals("incoming-shift-offer")) {
                        assertEmployeeOfferHasNoDiagnostics(view);
                        var card = (javafx.scene.layout.Region)view.getNamespace().get("offerCard");
                        assertTrue(card.getWidth() <= 860.5, "Offer card must remain width-constrained");
                        assertTrue(card.getWidth() > 600, "Offer card should use the available desktop space");
                    }
                    if (file.equals("employee-view-placeholder")) assertNoTechnicalText(scroll.getContent());
                    assertTrue(scroll.lookupAll(".titled-pane").isEmpty(), "Normal workflows must not contain diagnostics panels");
                    if ((width == 1366 && theme.equals("light")) || (width == 1600 && theme.equals("dark"))) {
                        writeSnapshot(scene, file + "-" + theme + "-" + width);
                        writeImage(scroll.getContent().snapshot(null, null), file + "-" + theme + "-" + width + "-content");
                    }
                    for (Node node : scroll.lookupAll(".table-cell")) {
                        if (node instanceof TableCell<?,?> cell && !cell.isEmpty() && cell.getText() != null
                                && cell.lookup(".text") instanceof javafx.scene.text.Text text) {
                            assertEquals(cell.getText(), text.getText(), file + " has a truncated table value");
                        }
                    }
                    for (Node node : scroll.lookupAll(".table-row-cell")) {
                        if (node instanceof TableRow<?> row && !row.isEmpty())
                            assertTrue(row.getHeight() < 140, file + " has an oversized synthetic-data row");
                    }
                    scene.setRoot(new StackPane());
                    return null;
                });
            }
        }
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void withdrawnOfferExplainsCoveredVersusCancelledAndDisablesResponses(boolean covered) throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = ApplicationService.demo(directory.resolve("closed.db"), Clock.systemUTC());
            context.service.initializeDemo();
            var created = context.service.create("demo-shift-1").recovery().orElseThrow();
            context.employeeId = "demo-priya";
            context.offerId = created.offers().stream().filter(o -> o.employeeId().equals("demo-priya")).findFirst().orElseThrow().id();
            if (covered) {
                var winner = created.offers().stream().filter(o -> o.employeeId().equals("demo-jordan")).findFirst().orElseThrow();
                context.service.respond("demo-jordan", winner.id(), true);
            } else context.service.cancel(created.recovery().id());
            var incoming = loader("incoming-shift-offer");
            var scene = fx(() -> {
                Parent page = incoming.load();
                ((BackendScreen)incoming.getController()).connect(context);
                return new Scene(page);
            });
            drain(context);
            fx(() -> {
                assertEquals("Withdrawn", ((Label)incoming.getNamespace().get("offerStatus")).getText());
                assertTrue(((Label)incoming.getNamespace().get("responseMessage")).getText()
                        .contains(covered ? "already covered" : "manager cancelled"));
                assertTrue(((Button)incoming.getNamespace().get("acceptButton")).isDisable());
                assertTrue(((Button)incoming.getNamespace().get("declineButton")).isDisable());
                scene.setRoot(new StackPane());
                return null;
            });
        }
    }
    @Test void allIntegratedFxmlScreensLoadWithExistingStylesAndHandlers() throws Exception {
        fx(() -> {
            for (String file : new String[]{"dashboard-placeholder", "schedule-placeholder", "employees-placeholder",
                    "recoveries-placeholder", "recovery-detail", "employee-view-placeholder", "incoming-shift-offer", "app-shell"}) {
                assertNotNull(loader(file).load(), file);
            }
            return null;
        });
    }
    @Test void contextExecutesIoOffFxAndDeliversBothSuccessAndFailureOnFx() throws Exception {
        try (var context = new ApplicationContext()) {
            var done = new CountDownLatch(2);
            var failure = new AtomicReference<Throwable>();
            fx(() -> {
                context.submit(() -> !Platform.isFxApplicationThread(), offFx -> {
                    if (!offFx || !Platform.isFxApplicationThread()) failure.set(new AssertionError("Wrong callback thread"));
                    done.countDown();
                }, error -> { failure.set(error); done.countDown(); });
                context.submit(() -> { throw new IllegalStateException("synthetic IO failure"); }, ignored -> {
                    failure.set(new AssertionError("Unexpected success")); done.countDown();
                }, error -> {
                    if (!Platform.isFxApplicationThread() || !error.getMessage().equals("synthetic IO failure")) failure.set(error);
                    done.countDown();
                });
                return null;
            });
            assertTrue(done.await(15, TimeUnit.SECONDS));
            assertNull(failure.get());
        }
    }
    @Test void identitySwitchDuringQuietRefreshIsNotOverwrittenByOldEmployeeSnapshot() throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = ApplicationService.demo(directory.resolve("switch.db"), Clock.systemUTC());
            context.service.initializeDemo(); context.service.create("demo-shift-1");
            context.employeeId = "demo-jordan";
            var view = loader("employee-view-placeholder");
            var scene = fx(() -> {
                Parent page = view.load(); ((BackendScreen)view.getController()).connect(context);
                return new Scene(page);
            });
            drain(context);
            var release = new CountDownLatch(1);
            context.submit(() -> {
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return true;
            }, ignored -> {}, error -> {});
            fx(() -> {
                Parent page = scene.getRoot(); scene.setRoot(new StackPane()); scene.setRoot(page);
                assertFalse(page.isDisable(), "Routine refresh must not disable the entire screen");
                var selector = (ComboBox<?>)view.getNamespace().get("availabilitySelector");
                selector.getSelectionModel().select(1);
                return null;
            });
            release.countDown();
            drain(context); drain(context);
            fx(() -> {
                assertEquals("demo-priya", context.employeeId);
                assertEquals("Priya Patel", ((Label)view.getNamespace().get("employeeName")).getText());
                scene.setRoot(new StackPane());
                return null;
            });
        }
    }

    @Test void actualNavigationRefreshesDashboardScheduleAndDirectoryAfterEmployeeAcceptance() throws Exception {
        try (var context=new ApplicationContext()) {
            context.service=ApplicationService.demo(directory.resolve("navigation.db"),Clock.systemUTC());
            context.service.initializeDemo();
            var target=context.service.manager().demo().orElseThrow().positions().getFirst().shift();
            context.scheduleDate=target.window().start().atZone(DisplayText.ZONE).toLocalDate();
            var shellLoader=loader("app-shell");
            var scene=fx(() -> {
                Parent root=shellLoader.load(); var result=new Scene(root,1366,768);
                ((AppShellController)shellLoader.getController()).connect(context);
                return result;
            });
            drain(context);
            fx(() -> {
                assertFalse(((Label)pageLookup(scene, "#currentDate")).getText().contains("2025"));
                assertFalse(((Label)pageLookup(scene, "#totalCount")).getText().equals("—"));
                ((AppShellController)shellLoader.getController()).showSchedule();
                return null;
            });
            drain(context);
            var created=context.service.create(target.id()).recovery().orElseThrow();
            fx(() -> { ((AppShellController)shellLoader.getController()).showSchedule(); return null; });
            drain(context);
            fx(() -> {
                var rows=((TableView<?>)pageLookup(scene, "#scheduleTable")).getItems();
                var row=rows.stream().map(OperationsSnapshot.ScheduleItem.class::cast).filter(s -> s.shift().id().equals(target.id())).findFirst().orElseThrow();
                assertEquals(OperationsSnapshot.Coverage.RECOVERING,row.coverage());
                context.employeeId="demo-jordan";
                context.offerId=created.offers().stream().filter(o -> o.employeeId().equals(context.employeeId)).findFirst().orElseThrow().id();
                ((AppShellController)shellLoader.getController()).showIncomingShiftOffer();
                return null;
            });
            drain(context);
            fx(() -> {
                ((Button)pageLookup(scene, "#acceptButton")).fire();
                ((Button)pageLookup(scene, "#confirmAcceptButton")).fire();
                return null;
            });
            drain(context);
            fx(() -> { ((AppShellController)shellLoader.getController()).showDashboard(); return null; });
            drain(context);
            var expected=context.service.operations();
            fx(() -> {
                assertEquals("Covered — employee accepted",((Label)pageLookup(scene, "#recoveryStatus")).getText());
                assertEquals(""+expected.day(expected.today(),context.location).metrics().covered(),((Label)pageLookup(scene, "#coveredCount")).getText());
                ((AppShellController)shellLoader.getController()).showSchedule();
                return null;
            });
            drain(context);
            fx(() -> {
                var rows=((TableView<?>)pageLookup(scene, "#scheduleTable")).getItems();
                var row=rows.stream().map(OperationsSnapshot.ScheduleItem.class::cast).filter(s -> s.shift().id().equals(target.id())).findFirst().orElseThrow();
                assertEquals("demo-jordan",row.shift().assignedEmployeeId().orElseThrow());
                assertEquals(OperationsSnapshot.Coverage.COVERED,row.coverage());
                ((AppShellController)shellLoader.getController()).showEmployees();
                return null;
            });
            drain(context);
            fx(() -> {
                ((TextField)pageLookup(scene, "#searchField")).setText("Jordan");
                assertEquals(1,((TableView<?>)pageLookup(scene, "#employeeTable")).getItems().size());
                assertEquals("4 h",((Label)pageLookup(scene, "#selectedHours")).getText());
                assertEquals("4 h",((Label)pageLookup(scene, "#selectedActualHours")).getText());
                ((AppShellController)shellLoader.getController()).showDashboard();
                ((AppShellController)shellLoader.getController()).showEmployees();
                return null;
            });
            drain(context);
            fx(() -> {
                assertEquals("Jordan",((TextField)pageLookup(scene, "#searchField")).getText());
                assertEquals("Jordan Lee",((Label)pageLookup(scene, "#selectedEmployee")).getText());
                scene.setRoot(new StackPane()); return null;
            });
            context.service=ApplicationService.demo(directory.resolve("navigation.db"),Clock.systemUTC());
            assertEquals(1,context.service.employee("demo-jordan").assignments().size());
            assertEquals(1,context.service.manager().recoveries().size());
        }
    }
    @Test void managerScreenRefreshesPersistentStateAndDetachedScreenDiscardsLateResults() throws Exception {
        try (var context = new ApplicationContext()) {
            context.service = ApplicationService.demo(directory.resolve("fx.db"), Clock.systemUTC());
            context.service.initializeDemo();
            context.service.create("demo-shift-1");
            var loader = loader("recoveries-placeholder");
            var scene = fx(() -> {
                Parent page = loader.load();
                ((BackendScreen) loader.getController()).connect(context);
                return new Scene(page);
            });
            var barrier = new CountDownLatch(1);
            context.submit(() -> true, ignored -> barrier.countDown(), error -> barrier.countDown());
            assertTrue(barrier.await(15, TimeUnit.SECONDS));
            fx(() -> {
                TableView<?> table = (TableView<?>) loader.getNamespace().get("recoveryTable");
                assertEquals(1, table.getItems().size());
                assertFalse(scene.getRoot().isDisable());
                scene.setRoot(new StackPane());
                return null;
            });
            // Block IO, reattach then detach the page before its refresh can finish.
            var release = new CountDownLatch(1);
            context.submit(() -> { try { release.await(10,TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return true; }, x -> {}, e -> {});
            fx(() -> {
                scene.setRoot((Parent) loader.getNamespace().get("page"));
                scene.setRoot(new StackPane());
                ((Label)loader.getNamespace().get("feedback")).setText("Detached sentinel");
                return null;
            });
            release.countDown();
            var finished = new CountDownLatch(1);
            context.submit(() -> true, x -> finished.countDown(), e -> finished.countDown());
            assertTrue(finished.await(15, TimeUnit.SECONDS));
            fx(() -> {
                assertEquals("Detached sentinel", ((Label)loader.getNamespace().get("feedback")).getText());
                return null;
            });
        }
    }

    @Test void authenticatedScreensRenderAndKeepEmployeeIdentityScoped() throws Exception {
        try (var context = new ApplicationContext()) {
            Path database = directory.resolve("phase-c-ui.db");
            context.service = new ApplicationService(database, Clock.systemUTC());
            context.auth = new AuthService(database, Clock.systemUTC());
            var setup = loader("auth");
            Scene setupScene = fx(() -> {
                Parent page = setup.load();
                Scene scene = new Scene(page, 780, 630);
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/auth.css").toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(scene);
                ((AuthController)setup.getController()).connect(context, session -> context.session = session);
                scene.getRoot().applyCss(); scene.getRoot().layout();
                assertNotNull(page.lookup("#managerName"));
                writeSnapshot(scene, "phase-c-manager-setup");
                return scene;
            });
            fx(() -> {
                ((TextField)setupScene.lookup("#managerName")).setText("Local Owner");
                ((TextField)setupScene.lookup("#managerUsername")).setText("owner");
                ((PasswordField)setupScene.lookup("#managerPassword")).setText("Long-Private-Passphrase!");
                ((PasswordField)setupScene.lookup("#confirmPassword")).setText("Long-Private-Passphrase!");
                ((Button)setupScene.lookup("#authSubmit")).fire();
                return null;
            });
            drain(context);
            assertNotNull(context.session);
            assertEquals(com.shiftrepair.persistence.AccountStore.Role.MANAGER, context.session.role());
            context.service = context.auth.managerApplication(context.session);
            var employee = new Employee("phase-c-worker", "Casey Rivera", Employee.EmploymentStatus.ACTIVE,
                    Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Cashier"), Optional.empty())),
                    new Availability(List.of()));
            context.auth.manager(context.session).saveEmployee(employee, null);
            context.auth.manager(context.session).createEmployeeAccount("casey", employee.name(), employee.id(),
                    "Long-Employee-Passphrase!".toCharArray());
            var manager = loader("app-shell");
            Scene managerScene = fx(() -> {
                Parent page = manager.load();
                Scene scene = new Scene(page, 1280, 850);
                for (String css : new String[]{"styles.css", "connected-ui.css"})
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(scene);
                ((AppShellController)manager.getController()).connect(context);
                assertEquals("Local Owner", ((MenuButton)scene.lookup("#accountMenu")).getText());
                assertFalse(scene.lookup("#employeeViewButton").isVisible());
                return scene;
            });
            drain(context);
            fx(() -> {
                managerScene.getRoot().applyCss(); managerScene.getRoot().layout();
                writeSnapshot(managerScene, "phase-c-manager-dashboard");
                com.shiftrepair.theme.ThemeManager.toggle(managerScene);
                managerScene.getRoot().applyCss(); managerScene.getRoot().layout();
                writeSnapshot(managerScene, "phase-c-manager-dashboard-light-1280");
                com.shiftrepair.theme.ThemeManager.toggle(managerScene);
                ((AppShellController)manager.getController()).showAccounts();
                return null;
            });
            drain(context);
            fx(() -> {
                managerScene.getRoot().applyCss(); managerScene.getRoot().layout();
                writeSnapshot(managerScene, "phase-c-manager-accounts");
                assertNotNull(managerScene.lookup("#accountTable"));
                return null;
            });
            var oldManager = context.session;
            context.auth.logout(oldManager);
            assertThrows(SecurityException.class, () -> context.auth.manager(oldManager).records());
            context.session = context.auth.login("casey", "Long-Employee-Passphrase!".toCharArray()).orElseThrow();
            context.service = null;
            var workspace = loader("employee-workspace");
            Scene employeeScene = fx(() -> {
                Parent page = workspace.load();
                Scene scene = new Scene(page, 1280, 850);
                for (String css : new String[]{"styles.css", "connected-ui.css"})
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(scene);
                ((EmployeeWorkspaceController)workspace.getController()).connect(context);
                assertNull(scene.lookup("#employeeSelector"));
                assertNull(scene.lookup("#dashboardButton"));
                return scene;
            });
            drain(context);
            fx(() -> {
                employeeScene.getRoot().applyCss(); employeeScene.getRoot().layout();
                writeSnapshot(employeeScene, "phase-c-employee-workspace");
                com.shiftrepair.theme.ThemeManager.toggle(employeeScene);
                employeeScene.getRoot().applyCss(); employeeScene.getRoot().layout();
                writeSnapshot(employeeScene, "phase-c-employee-workspace-light-1280");
                com.shiftrepair.theme.ThemeManager.toggle(employeeScene);
                assertEquals("Casey Rivera", ((Label)employeeScene.lookup("#profileName")).getText());
                assertTrue(((Button)employeeScene.lookup("#acceptButton")).isDisabled());
                return null;
            });
            assertThrows(SecurityException.class, () -> context.auth.manager(context.session));
            fx(() -> { employeeScene.setRoot(new StackPane()); managerScene.setRoot(new StackPane()); return null; });
        }
    }

    @Test void loginRendersInBothThemesAndInvalidAttemptKeepsUsername() throws Exception {
        try (var context = new ApplicationContext()) {
            Path database = directory.resolve("phase-c-login.db");
            new ApplicationService(database, Clock.systemUTC());
            context.auth = new AuthService(database, Clock.systemUTC());
            context.auth.createInitialManager("owner", "Local Owner", "Long-Private-Passphrase!".toCharArray());
            var login = loader("auth");
            Scene scene = fx(() -> {
                Parent page = login.load();
                Scene result = new Scene(page, 780, 480);
                result.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/auth.css").toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(result);
                ((AuthController)login.getController()).connect(context, session -> context.session = session);
                result.getRoot().applyCss(); result.getRoot().layout();
                assertTrue(((Button)result.lookup("#authSubmit")).isDefaultButton());
                return result;
            });
            var stage = fx(() -> {
                var window = new javafx.stage.Stage();
                window.setScene(scene); window.show();
                return window;
            });
            var original = com.shiftrepair.theme.ThemeManager.getCurrentMode();
            try {
                for (var theme : com.shiftrepair.theme.ThemeManager.Mode.values()) {
                    fx(() -> {
                        if (com.shiftrepair.theme.ThemeManager.getCurrentMode() != theme)
                            ((Button)scene.lookup(".auth-link")).fire();
                        scene.getRoot().applyCss(); scene.getRoot().layout();
                        writeSnapshot(scene, "phase-c-login-" + theme.name().toLowerCase());
                        return null;
                    });
                }
                fx(() -> {
                    ((TextField)scene.lookup("#username")).setText("owner");
                    ((PasswordField)scene.lookup("#password")).setText("Wrong-Private-Password!");
                    ((Button)scene.lookup("#authSubmit")).fire();
                    return null;
                });
                drain(context);
                fx(() -> {
                    assertEquals("owner", ((TextField)scene.lookup("#username")).getText());
                    assertEquals("", ((PasswordField)scene.lookup("#password")).getText());
                    assertTrue(((Label)scene.lookup("#authError")).getText().contains("Sign-in failed"));
                    scene.getRoot().applyCss(); scene.getRoot().layout();
                    writeSnapshot(scene, "phase-c-login-error");
                    return null;
                });
                fx(() -> {
                    ((PasswordField)scene.lookup("#password")).setText("Long-Private-Passphrase!");
                    ((Button)scene.lookup("#authSubmit")).fire();
                    return null;
                });
                drain(context);
                assertNotNull(context.session);
                assertEquals(com.shiftrepair.persistence.AccountStore.Role.MANAGER, context.session.role());
            } finally {
                fx(() -> {
                    if (com.shiftrepair.theme.ThemeManager.getCurrentMode() != original)
                        com.shiftrepair.theme.ThemeManager.toggle(scene);
                    stage.close();
                    return null;
                });
            }
        }
    }

    @Test void authenticatedEmployeeOfferScreenShowsOnlyOwnActionableOffer() throws Exception {
        Path workspacePath = directory.resolve("phase-c-offer-workspace");
        var opened = DevelopmentWorkspace.open(workspacePath, Clock.systemUTC(), false);
        var auth = AuthService.development(opened.database(), Clock.systemUTC());
        var manager = auth.login("dev-manager", "Development-Manager-Only!".toCharArray()).orElseThrow();
        var jordan = auth.login("dev-r1-jordan", "Development-Employee-Only!".toCharArray()).orElseThrow();
        var target = auth.manager(manager).records().shifts().stream()
                .filter(shift -> shift.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        auth.manager(manager).reportCallout(target, "Synthetic absence");
        var recovery = auth.manager(manager).createRecovery(target.id()).recovery().orElseThrow();
        var jordanOffer = recovery.offers().stream().filter(offer -> offer.employeeId().equals("r1-jordan"))
                .findFirst().orElseThrow();
        try (var context = new ApplicationContext()) {
            context.auth = auth;
            context.session = jordan;
            var workspace = loader("employee-workspace");
            Scene scene = fx(() -> {
                Parent root = workspace.load();
                Scene result = new Scene(root, 1600, 900);
                for (String css : new String[]{"styles.css", "connected-ui.css"})
                    result.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(result);
                ((EmployeeWorkspaceController)workspace.getController()).connect(context);
                return result;
            });
            javafx.stage.Stage employeeStage = fx(() -> {
                javafx.stage.Stage stage = new javafx.stage.Stage();
                stage.setScene(scene);
                stage.show();
                return stage;
            });
            drain(context);
            fx(() -> {
                scene.getRoot().applyCss(); scene.getRoot().layout();
                ((Button)scene.lookup("#offersButton")).fire();
                var choices = (javafx.scene.layout.FlowPane)scene.lookup("#offerRows");
                assertEquals(1, choices.getChildren().size());
                assertTrue(((Button)choices.getChildren().getFirst()).getText().contains("Cashier"));
                assertFalse(((Button)scene.lookup("#acceptButton")).isDisabled());
                assertTrue(((Label)scene.lookup("#deadline")).getText().contains("Respond by"));
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-offer-dark-1600");
                ((Button)scene.lookup("#scheduleButton")).fire();
                ((javafx.scene.control.DatePicker)scene.lookup("#scheduleDaySelector"))
                        .setValue(jordanOffer.shift().window().start().atZone(DisplayText.ZONE).toLocalDate());
                assertEquals("My Schedule", ((Label)scene.lookup("#pageTitle")).getText());
                assertTrue(scene.lookup("#schedulePage").isVisible());
                assertFalse(scene.lookup("#offersPage").isVisible());
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-schedule-dark-1600");
                ((Button)scene.lookup("#detailsButton")).fire();
                assertEquals("Jordan Lee", ((Label)scene.lookup("#detailsName")).getText());
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-details-dark-1600");
                com.shiftrepair.theme.ThemeManager.toggle(scene);
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-details-light-1600");
                ((Button)scene.lookup("#scheduleButton")).fire();
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-schedule-light-1600");
                ((Button)scene.lookup("#offersButton")).fire();
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                writeSnapshot(scene, "phase-c-employee-offer-light-1600");
                com.shiftrepair.theme.ThemeManager.toggle(scene);
                return null;
            });
            var confirmation = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.OK)).fire());
            fx(() -> { ((Button)scene.lookup("#acceptButton")).fire(); return null; });
            assertTrue(confirmation.await(12, TimeUnit.SECONDS));
            awaitRecord(() -> auth.employee(jordan).snapshot().offers().stream()
                    .anyMatch(o -> o.id().equals(jordanOffer.id()) && o.status() == ShiftOffer.Status.ACCEPTED));
            Thread.sleep(5500);
            drain(context);
            fx(() -> {
                scene.getRoot().applyCss(); scene.getRoot().layout();
                writeSnapshot(scene, "phase-c-employee-offer-accepted-dark-1600");
                employeeStage.close();
                scene.setRoot(new StackPane());
                for (String timerField : new String[]{"refreshTimer", "countdownTimer"}) {
                    var field = EmployeeWorkspaceController.class.getDeclaredField(timerField);
                    field.setAccessible(true);
                    assertEquals(javafx.animation.Animation.Status.STOPPED,
                            ((javafx.animation.Timeline)field.get(workspace.getController())).getStatus());
                }
                return null;
            });
        }
        assertThrows(SecurityException.class, () -> auth.manager(jordan));
    }

    @Test void authenticatedEmployeeDeclineLeavesOtherRecipientsPending() throws Exception {
        var opened = DevelopmentWorkspace.open(directory.resolve("phase-c-employee-decline"), Clock.systemUTC(), false);
        var auth = AuthService.development(opened.database(), Clock.systemUTC());
        var manager = auth.login("dev-manager", "Development-Manager-Only!".toCharArray()).orElseThrow();
        var jordan = auth.login("dev-r1-jordan", "Development-Employee-Only!".toCharArray()).orElseThrow();
        var target = auth.manager(manager).records().shifts().stream()
                .filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        auth.manager(manager).reportCallout(target, "Synthetic absence");
        var sent = auth.manager(manager).createRecovery(target.id()).recovery().orElseThrow();
        var jordanOffer = sent.offers().stream().filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        var other = sent.offers().stream().filter(o -> !o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        try (var context = new ApplicationContext()) {
            context.auth = auth; context.session = jordan;
            var loader = loader("employee-workspace");
            var stage = fx(() -> {
                Parent root = loader.load();
                var scene = new Scene(root, 1280, 850);
                for (String css : new String[]{"styles.css", "connected-ui.css"})
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(scene);
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((EmployeeWorkspaceController)loader.getController()).connect(context);
                return window;
            });
            try {
                drain(context);
                fx(() -> { ((Button)stage.getScene().lookup("#offersButton")).fire(); return null; });
                var confirmation = fillNextDialog(pane -> ((Button)pane.lookupButton(ButtonType.OK)).fire());
                fx(() -> { ((Button)stage.getScene().lookup("#declineButton")).fire(); return null; });
                assertTrue(confirmation.await(12, TimeUnit.SECONDS));
                awaitRecord(() -> auth.employee(jordan).snapshot().offers().stream()
                        .anyMatch(o -> o.id().equals(jordanOffer.id()) && o.status() == ShiftOffer.Status.DECLINED));
                assertTrue(auth.manager(manager).managerSnapshot().recoveries().stream()
                        .flatMap(v -> v.offers().stream())
                        .anyMatch(o -> o.id().equals(other.id()) && o.status() == ShiftOffer.Status.PENDING));
                drain(context);
                fx(() -> {
                    assertTrue(((Button)stage.getScene().lookup("#acceptButton")).isDisabled());
                    writeSnapshot(stage.getScene(), "phase-c-employee-offer-declined-1280");
                    return null;
                });
            } finally {
                fx(() -> { stage.close(); stage.getScene().setRoot(new StackPane()); return null; });
            }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"light", "dark"})
    void accountDialogsUseReadableThemeAndValidateBeforeClosing(String theme) throws Exception {
        try (var context = new ApplicationContext()) {
            Path database = directory.resolve("account-dialogs-" + theme + ".db");
            new ApplicationService(database, Clock.systemUTC());
            context.auth = new AuthService(database, Clock.systemUTC());
            context.session = context.auth.createInitialManager("owner", "Local Owner",
                    "Long-Private-Passphrase!".toCharArray());
            context.service = context.auth.managerApplication(context.session);
            var employee = new Employee("dialog-employee", "Daniel Carter", Employee.EmploymentStatus.ACTIVE,
                    Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Cashier"), Optional.empty())),
                    new Availability(List.of()));
            context.auth.manager(context.session).saveEmployee(employee, null);
            var shell = loader("app-shell");
            var stage = fx(() -> {
                Parent root = shell.load();
                Scene scene = new Scene(root, theme.equals("light") ? 1280 : 1600, theme.equals("light") ? 850 : 900);
                for (String css : List.of("styles.css", "connected-ui.css", "theme-" + theme + ".css"))
                    scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/" + css).toExternalForm());
                var window = new javafx.stage.Stage(); window.setScene(scene); window.show();
                ((AppShellController)shell.getController()).connect(context);
                ((AppShellController)shell.getController()).showAccounts();
                return window;
            });
            try {
                drain(context);
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (TableView<?>)pageLookup(stage.getScene(), "#accountTable");
                    table.getSelectionModel().selectFirst();
                    return null;
                });
                var create = fillNextDialog(pane -> {
                    pane.applyCss(); pane.layout();
                    var fieldLabel = (Label)pane.lookup(".account-field-label");
                    assertNotNull(fieldLabel);
                    assertEquals(javafx.scene.paint.Color.web(theme.equals("dark") ? "#F5F1E8" : "#20242B"),
                            fieldLabel.getTextFill());
                    assertTrue(pane.lookupButton(ButtonType.OK).getStyleClass().contains("primary-button"));
                    assertTrue(pane.lookupButton(ButtonType.CANCEL).getStyleClass().contains("secondary-button"));
                    for (var node : java.util.List.of(fieldLabel, pane.lookup(".account-helper"),
                            pane.lookupButton(ButtonType.OK), pane.lookupButton(ButtonType.CANCEL))) {
                        var bounds = node.localToScene(node.getBoundsInLocal());
                        assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= pane.getScene().getWidth()
                                        && bounds.getMinY() >= 0 && bounds.getMaxY() <= pane.getScene().getHeight(),
                                "Account dialog control extends beyond its scene: " + bounds);
                    }
                    snapshotDialog(pane, "phase-c2-create-account-" + theme);
                    var password = (PasswordField)pane.lookup("#accountPassword");
                    var confirm = (PasswordField)pane.lookup("#accountConfirm");
                    password.setText("short"); confirm.setText("short");
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    assertTrue(((Label)pane.lookup("#accountValidation")).getText().contains("12 characters"));
                    password.setText("Long-Employee-Passphrase!");
                    confirm.setText("Long-Employee-Passphrase!");
                    var retry = new javafx.animation.PauseTransition(javafx.util.Duration.millis(200));
                    retry.setOnFinished(event -> ((Button)pane.lookupButton(ButtonType.OK)).fire()); retry.play();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#createButton")).fire(); return null; });
                assertTrue(create.await(12, TimeUnit.SECONDS));
                drain(context);
                assertTrue(context.auth.manager(context.session).accounts().stream()
                        .anyMatch(a -> a.employeeId().orElse("").equals(employee.id())),
                        () -> "Account creation feedback: " + ((Label)pageLookup(stage.getScene(), "#feedback")).getText());
                Thread.sleep(250);
                fx(() -> null);

                var reset = fillNextDialog(pane -> {
                    pane.applyCss(); pane.layout();
                    assertNotNull(pane.lookup(".account-helper"));
                    snapshotDialog(pane, "phase-c2-reset-account-" + theme);
                    var password = (PasswordField)pane.lookup("#accountPassword");
                    var confirm = (PasswordField)pane.lookup("#accountConfirm");
                    password.setText("Another-Employee-Passphrase!");
                    confirm.setText("different");
                    ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    assertTrue(((Label)pane.lookup("#accountValidation")).getText().contains("match"));
                    confirm.setText("Another-Employee-Passphrase!");
                    var retry = new javafx.animation.PauseTransition(javafx.util.Duration.millis(200));
                    retry.setOnFinished(event -> ((Button)pane.lookupButton(ButtonType.OK)).fire()); retry.play();
                });
                fx(() -> { ((Button)pageLookup(stage.getScene(), "#resetButton")).fire(); return null; });
                assertTrue(reset.await(12, TimeUnit.SECONDS)); Thread.sleep(450); drain(context);
                boolean dialogStillOpen = fx(() -> javafx.stage.Window.getWindows().stream()
                        .anyMatch(w -> w.isShowing() && w.getScene().getRoot() instanceof DialogPane));
                assertTrue(context.auth.login("daniel.carter", "Another-Employee-Passphrase!".toCharArray()).isPresent(),
                        () -> "Reset feedback: " + ((Label)pageLookup(stage.getScene(), "#feedback")).getText()
                                + "; dialog open=" + dialogStillOpen);

                for (boolean disable : new boolean[]{true, false}) {
                    var toggle = fillNextDialog(pane -> {
                        assertTrue(pane.lookupButton(ButtonType.CANCEL).getStyleClass().contains("secondary-button"));
                        snapshotDialog(pane, "phase-c2-" + (disable ? "disable" : "enable") + "-account-" + theme);
                        ((Button)pane.lookupButton(ButtonType.OK)).fire();
                    });
                    fx(() -> { ((Button)pageLookup(stage.getScene(), "#toggleButton")).fire(); return null; });
                    assertTrue(toggle.await(12, TimeUnit.SECONDS));
                    awaitRecord(() -> context.auth.manager(context.session).accounts().stream()
                            .filter(a -> a.employeeId().orElse("").equals(employee.id()))
                            .anyMatch(a -> a.disabled() == disable));
                    drain(context);
                }
            } finally { fx(() -> { stage.getScene().setRoot(new StackPane()); stage.close(); return null; }); }
        }
    }

    @Test void populatedLegacyWorkspaceShowsExplicitBackupEnrollmentInsteadOfOpenSignup() throws Exception {
        try (var context = new ApplicationContext()) {
            Path database = directory.resolve("phase-c-legacy.db");
            var legacy = new ApplicationService(database, Clock.systemUTC());
            legacy.local().saveEmployee(new Employee("legacy-worker", "Existing Worker", Employee.EmploymentStatus.ACTIVE,
                    Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Cashier"), Optional.empty())),
                    new Availability(List.of())), null);
            context.auth = new AuthService(database, Clock.systemUTC());
            assertEquals(com.shiftrepair.persistence.AccountStore.Initialization.LEGACY_POPULATED,
                    context.auth.initialization());
            var enrollment = loader("auth");
            fx(() -> {
                Parent root = enrollment.load();
                Scene scene = new Scene(root, 780, 630);
                scene.getStylesheets().add(getClass().getResource("/com/shiftrepair/css/auth.css").toExternalForm());
                com.shiftrepair.theme.ThemeManager.apply(scene);
                ((AuthController)enrollment.getController()).connect(context, session -> context.session = session);
                scene.getRoot().applyCss(); scene.getRoot().layout();
                assertNotNull(scene.lookup("#backupPath"));
                assertNotNull(scene.lookup("#confirmationPhrase"));
                assertEquals("Back up and enroll", ((Button)scene.lookup("#authSubmit")).getText());
                writeSnapshot(scene, "phase-c-owner-enrollment");
                return null;
            });
            assertNull(context.session);
            assertEquals(com.shiftrepair.persistence.AccountStore.Initialization.LEGACY_POPULATED,
                    context.auth.initialization());
        }
    }

    @Test void actualNormalAppStartupOpensManagerSetupOnTemporaryDatabase() throws Exception {
        String oldMode = System.getProperty("shiftrepair.mode");
        String oldDatabase = System.getProperty("shiftrepair.database");
        System.setProperty("shiftrepair.mode", "operational");
        Path database = directory.resolve("actual-app-startup.db");
        System.setProperty("shiftrepair.database", database.toString());
        var app = new com.shiftrepair.App();
        javafx.stage.Stage stage = null;
        try {
            stage = fx(() -> {
                var window = new javafx.stage.Stage();
                app.start(window);
                return window;
            });
            var window = stage;
            boolean opened = false;
            for (int i = 0; i < 100 && !opened; i++) {
                opened = fx(() -> window.getScene() != null
                        && window.getScene().lookup("#managerName") != null);
                if (!opened) Thread.sleep(100);
            }
            assertTrue(opened, "The normal application should reach manager setup");
            fx(() -> {
                window.getScene().getRoot().applyCss(); window.getScene().getRoot().layout();
                writeSnapshot(window.getScene(), "phase-c-actual-normal-startup");
                return null;
            });
            assertTrue(Files.isRegularFile(database));
        } finally {
            if (stage != null) {
                var window = stage;
                fx(() -> { window.close(); app.stop(); return null; });
            }
            if (oldMode == null) System.clearProperty("shiftrepair.mode");
            else System.setProperty("shiftrepair.mode", oldMode);
            if (oldDatabase == null) System.clearProperty("shiftrepair.database");
            else System.setProperty("shiftrepair.database", oldDatabase);
        }
    }
}
