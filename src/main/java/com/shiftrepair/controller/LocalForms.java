package com.shiftrepair.controller;

import com.shiftrepair.application.*;
import com.shiftrepair.model.*;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import java.time.format.DateTimeFormatter;

/** Small manager-entry dialogs. Parsing is local; all database work stays on ApplicationContext's IO queue. */
final class LocalForms {
    private LocalForms() { }
    private static final class Form {
        final VBox fields = new VBox(10);
        boolean concise;
        String confirmText;
        java.util.function.Consumer<Button> configureConfirm;
        double viewportHeight = 500;
        <T extends Node> T add(String label, T field) {
            var heading = new Label(label); heading.setWrapText(true); heading.getStyleClass().add("detail-label");
            heading.setLabelFor(field); field.setAccessibleText(label);
            if (field instanceof Labeled text) {
                text.setWrapText(true);
                if (field instanceof Label) field.getStyleClass().add("form-help");
            }
            if (field instanceof Region region) region.setMaxWidth(Double.MAX_VALUE);
            fields.getChildren().addAll(heading, field); return field;
        }
        TextField text(String label, String value) { return add(label, new TextField(value)); }
        TextArea area(String label, String value) { var a = add(label, new TextArea(value)); a.setPrefRowCount(3); a.setWrapText(true); return a; }
        <T> Optional<T> show(Node owner, String title, Supplier<T> parse) {
            var dialog = new Dialog<ButtonType>(); dialog.initOwner(owner.getScene().getWindow()); dialog.setTitle(title);
            dialog.setHeaderText(concise ? title : title + " · local manager action (not authenticated)");
            if (!concise) {
                var note = new Label("Changes are saved locally and may update active coverage offers. Confirm only records you are authorized to maintain.");
                note.getStyleClass().add("detail-label"); note.setWrapText(true);
                fields.getChildren().addFirst(note);
            }
            var error = new Label(); error.setWrapText(true); error.getStyleClass().add("detail-label");
            error.setId("entryValidation"); error.setFocusTraversable(true);
            error.managedProperty().bind(error.textProperty().isNotEmpty());
            error.visibleProperty().bind(error.managedProperty());
            fields.getChildren().add(error);
            var scroll = new ScrollPane(fields); scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER); scroll.setPrefViewportWidth(680);
            scroll.setPrefViewportHeight(Math.min(viewportHeight, Math.max(180, fields.getChildren().size() * 45.0)));
            fields.setPadding(new javafx.geometry.Insets(12)); scroll.getStyleClass().add("dashboard-scroll");
            dialog.getDialogPane().setContent(scroll);
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            dialog.getDialogPane().getStyleClass().addAll("app-shell", "candidate-dialog", "local-entry");
            dialog.getDialogPane().getStylesheets().addAll(owner.getScene().getStylesheets());
            dialog.getDialogPane().lookupButton(ButtonType.OK).getStyleClass().add("primary-button");
            dialog.getDialogPane().lookupButton(ButtonType.CANCEL).getStyleClass().add("secondary-button");
            var confirm = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
            confirm.setText(confirmText == null ? title : confirmText);
            confirm.setMinWidth(112);
            confirm.setDefaultButton(false);
            if (configureConfirm != null) configureConfirm.accept(confirm);
            if (title.equals("Close as unfilled")) confirm.getStyleClass().add("danger-button");
            var cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
            cancel.setDefaultButton(true);
            cancel.setCancelButton(true);
            var value = new java.util.concurrent.atomic.AtomicReference<T>();
            dialog.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, e -> {
                try { value.set(parse.get()); error.setText(""); }
                catch (RuntimeException invalid) {
                    error.setText(invalid instanceof UserInputException ? invalid.getMessage() : "Check the entered values. Names and roles are required; hours must be valid nonnegative numbers.");
                    scroll.setVvalue(1);
                    error.requestFocus();
                    e.consume();
                }
            });
            return dialog.showAndWait().filter(ButtonType.OK::equals).map(button -> value.get());
        }
    }
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("h:mm", Locale.US);
    private static final class DateTimeInput extends HBox {
        final DatePicker date = new DatePicker();
        final TextField time = new TextField();
        final ComboBox<String> period = new ComboBox<>();
        final Instant original;
        final LocalDate originalDate;
        final String originalTime, originalPeriod;
        DateTimeInput(String prefix, Instant initial) {
            super(8);
            original = initial;
            getStyleClass().add("form-date-time");
            date.setId(prefix + "Date"); time.setId(prefix + "Time"); period.setId(prefix + "Period");
            date.setPromptText("Date"); time.setPromptText("h:mm");
            period.getItems().setAll("AM", "PM"); period.setPromptText("AM/PM"); period.setPrefWidth(128);
            date.setPrefWidth(160); time.setPrefWidth(90);
            getChildren().addAll(date, time, period);
            if (initial != null) {
                var local = initial.atZone(DisplayText.ZONE);
                date.setValue(local.toLocalDate());
                time.setText(local.format(CLOCK));
                period.setValue(local.getHour() < 12 ? "AM" : "PM");
            }
            originalDate = date.getValue(); originalTime = time.getText(); originalPeriod = period.getValue();
        }
        Instant value(String label) {
            if (original != null && Objects.equals(date.getValue(), originalDate)
                    && Objects.equals(time.getText(), originalTime) && Objects.equals(period.getValue(), originalPeriod)) return original;
            return formInstant(date.getValue(), time.getText(), period.getValue(), label);
        }
    }
    static Instant formInstant(LocalDate date, String time, String period, String label) {
        if (date == null || time == null || time.isBlank() || period == null)
            throw new UserInputException("Complete the date, time and AM/PM for " + label + ".");
        var input = time.strip();
        if (!input.matches("(?:0?[1-9]|1[0-2]):[0-5][0-9]") || !(period.equals("AM") || period.equals("PM")))
            throw new UserInputException("Enter " + label + " time as h:mm, then choose AM or PM.");
        var parts = input.split(":");
        int hour = Integer.parseInt(parts[0]) % 12 + (period.equals("PM") ? 12 : 0);
        return ManualEntry.instant(date + "T" + LocalTime.of(hour, Integer.parseInt(parts[1])));
    }
    private static final class QualificationRows extends VBox {
        final List<QualificationRow> rows = new ArrayList<>();
        final Map<Qualification.Type, List<String>> names;
        final boolean requirements;
        QualificationRows(Set<EmployeeQualification> current, Collection<Qualification> catalog, boolean requirements) {
            super(8);
            this.requirements = requirements;
            this.names = qualificationSuggestions(catalog);
            getStyleClass().add("form-rows");
            var add = new Button("Add qualification"); add.setId(requirements ? "addRequirement" : "addQualification");
            add.getStyleClass().add("secondary-button"); add.setOnAction(e -> add(null));
            getChildren().add(add);
            current.stream().sorted(Comparator.comparing(q -> q.qualification().type() + q.qualification().code()))
                    .forEach(this::add);
        }
        void add(EmployeeQualification value) {
            var row = new QualificationRow(value, names, requirements);
            rows.add(row);
            row.remove.setOnAction(e -> { rows.remove(row); getChildren().remove(row); });
            getChildren().add(getChildren().size() - 1, row);
        }
        Set<EmployeeQualification> values() {
            var result = new LinkedHashSet<EmployeeQualification>();
            var seen = new HashSet<Qualification>();
            for (var row : rows) {
                if (row.type.getValue() == null || row.name.getEditor().getText().isBlank())
                    throw new UserInputException("Choose a qualification type and enter its name.");
                var qualification = new Qualification(row.type.getValue(), row.name.getEditor().getText().strip());
                if (!seen.add(qualification)) throw new UserInputException("Remove duplicate qualifications.");
                if (requirements && row.expiry.getValue() != null)
                    throw new UserInputException("Record certification expiry on the employee, not the shift.");
                var expires = row.expiry.getValue() != null
                        ? Optional.of(row.expiry.getValue().plusDays(1).atStartOfDay(DisplayText.ZONE).toInstant())
                        : Optional.<Instant>empty();
                result.add(new EmployeeQualification(qualification, expires));
            }
            return Set.copyOf(result);
        }
    }
    static Map<Qualification.Type, List<String>> qualificationSuggestions(Collection<Qualification> catalog) {
        var names = new EnumMap<Qualification.Type, List<String>>(Qualification.Type.class);
        for (var type : Qualification.Type.values())
            names.put(type, catalog.stream().filter(q -> q.type() == type)
                    .map(Qualification::code).distinct().sorted().toList());
        return names;
    }
    private static final class QualificationRow extends HBox {
        final ComboBox<Qualification.Type> type = new ComboBox<>();
        final ComboBox<String> name = new ComboBox<>();
        final DatePicker expiry = new DatePicker();
        final Button remove = new Button("Remove");
        QualificationRow(EmployeeQualification existing, Map<Qualification.Type, List<String>> names, boolean requirements) {
            super(8);
            getStyleClass().add("form-row");
            type.getItems().setAll(Qualification.Type.values()); type.setPromptText("Type"); type.setPrefWidth(150);
            type.setConverter(new StringConverter<>() {
                public String toString(Qualification.Type value) { return value == null ? "Choose type" : switch (value) {
                    case ROLE -> "Role"; case SKILL -> "Skill"; case CERTIFICATION -> "Certification"; }; }
                public Qualification.Type fromString(String text) { throw new UnsupportedOperationException(); }
            });
            name.setEditable(true); name.setPromptText("Qualification name");
            name.getEditor().setPromptText("Choose a type first");
            name.setPrefWidth(210); name.setMinWidth(190); HBox.setHgrow(name, Priority.ALWAYS);
            type.valueProperty().addListener((o,a,b) -> {
                var entered = name.getEditor().getText();
                name.getItems().setAll(b == null ? List.of() : names.getOrDefault(b, List.of()));
                name.getSelectionModel().clearSelection();
                name.getEditor().setText(entered);
                if (b != null) {
                    String kind = b.name().toLowerCase(Locale.ROOT);
                    name.getEditor().setPromptText(name.getItems().isEmpty()
                            ? "Type a new " + kind : "Choose or type " + kind);
                }
            });
            expiry.setPromptText("Expires"); expiry.setPrefWidth(128);
            boolean legacyExpiry = existing != null && existing.expiresAt().isPresent()
                    && existing.qualification().type() != Qualification.Type.CERTIFICATION;
            Runnable updateExpiry = () -> {
                boolean show = type.getValue() == Qualification.Type.CERTIFICATION
                        || legacyExpiry && existing.qualification().type() == type.getValue();
                expiry.setVisible(show); expiry.setManaged(show); expiry.setDisable(!show);
                if (!show) expiry.setValue(null);
            };
            type.valueProperty().addListener((o,a,b) -> updateExpiry.run());
            if (existing != null) {
                type.setValue(existing.qualification().type()); name.getEditor().setText(existing.qualification().code());
                existing.expiresAt().ifPresent(t -> expiry.setValue(t.minusNanos(1).atZone(DisplayText.ZONE).toLocalDate()));
            }
            updateExpiry.run();
            type.setId("qualificationType"); name.setId("qualificationName"); expiry.setId("qualificationExpiry");
            remove.setId("removeQualification"); remove.getStyleClass().add("secondary-button");
            remove.setMinWidth(92); remove.setPrefWidth(92);
            getChildren().addAll(type, name);
            if (!requirements) getChildren().add(expiry);
            getChildren().add(remove);
        }
    }
    private static final class AvailabilityRows extends VBox {
        final List<AvailabilityRow> rows = new ArrayList<>();
        AvailabilityRows(Availability current) {
            super(8); getStyleClass().add("form-rows");
            var add = new Button("Add availability window"); add.setId("addAvailability");
            add.getStyleClass().add("secondary-button"); add.setOnAction(e -> add(null));
            getChildren().add(add);
            current.windows().forEach(this::add);
        }
        void add(TimeWindow window) {
            var row = new AvailabilityRow(window); rows.add(row);
            row.remove.setOnAction(e -> { rows.remove(row); getChildren().remove(row); });
            getChildren().add(getChildren().size() - 1, row);
        }
        Availability value() {
            var windows = new ArrayList<TimeWindow>();
            for (var row : rows) {
                var first = row.start.value("availability start"); var last = row.end.value("availability end");
                if (!last.isAfter(first)) throw new UserInputException("Availability end must follow start; use the next date for overnight availability.");
                windows.add(new TimeWindow(first, last));
            }
            return new Availability(windows);
        }
    }
    private static final class AvailabilityRow extends VBox {
        final DateTimeInput start, end;
        final Button remove = new Button("Remove window");
        AvailabilityRow(TimeWindow window) {
            super(6); getStyleClass().add("form-row");
            start = new DateTimeInput("availabilityStart", window == null ? null : window.start());
            end = new DateTimeInput("availabilityEnd", window == null ? null : window.end());
            remove.setId("removeAvailability"); remove.getStyleClass().add("secondary-button");
            getChildren().addAll(new Label("From"), start, new Label("Until"), end, remove);
        }
    }
    private static Set<EmployeeQualification> requirements(Shift shift) {
        return shift.requiredQualifications().stream().map(q -> new EmployeeQualification(q, Optional.empty()))
                .collect(java.util.stream.Collectors.toSet());
    }
    static Optional<Employee> employee(Node owner, Employee existing, OperationalData data) {
        var form = new Form(); form.concise = true;
        var name = form.text("Employee name", existing == null ? "" : existing.name());
        name.setId("employeeNameInput");
        var active = form.add("Employment", new ComboBox<Employee.EmploymentStatus>());
        active.getItems().setAll(Employee.EmploymentStatus.values()); active.setValue(existing == null ? Employee.EmploymentStatus.ACTIVE : existing.status());
        var catalog = new ArrayList<Qualification>();
        data.employees().forEach(e -> e.qualifications().forEach(q -> catalog.add(q.qualification())));
        data.shifts().forEach(s -> catalog.addAll(s.requiredQualifications()));
        var qualifications = form.add("Roles, skills and certifications", new QualificationRows(
                existing == null ? Set.of() : existing.qualifications(), catalog, false));
        var availability = form.add("Availability (store local dates and times; empty means unavailable)",
                new AvailabilityRows(existing == null ? new Availability(List.of()) : existing.availability()));
        qualifications.setId("qualificationsInput"); availability.setId("availabilityInput");
        return form.show(owner, existing == null ? "Add employee" : "Edit employee", () -> {
            if (name.getText().isBlank()) throw new UserInputException("Enter the employee's name.");
            return new Employee(existing == null ? UUID.randomUUID().toString() : existing.id(), name.getText(), active.getValue(),
                    qualifications.values(), availability.value());
        });
    }
    static Optional<Shift> shift(Node owner, OperationalData data, Shift existing) {
        var form = new Form(); form.concise = true;
        var employee = form.add("Assigned employee", new ComboBox<Employee>());
        employee.setId("assigneeInput");
        employee.getItems().setAll(data.employees());
        employee.setConverter(new StringConverter<>() {
            public String toString(Employee value) { return value == null ? "" : value.name(); }
            public Employee fromString(String text) { throw new UnsupportedOperationException(); }
        });
        if (existing != null) data.employees().stream().filter(e -> existing.assignedEmployeeId().equals(Optional.of(e.id()))).findFirst().ifPresent(employee::setValue);
        var location = form.add("Location", new ComboBox<String>());
        location.setEditable(true);
        location.getItems().setAll(data.shifts().stream().map(Shift::locationId).distinct().sorted().toList());
        if (existing != null) location.getEditor().setText(existing.locationId());
        var start = form.add("Start · " + DisplayText.ZONE, new DateTimeInput("start", existing == null ? null : existing.window().start()));
        var end = form.add("End · " + DisplayText.ZONE + " (select next date for overnight)", new DateTimeInput("end", existing == null ? null : existing.window().end()));
        location.setId("locationInput"); start.setId("startInput"); end.setId("endInput");
        var duration = new Label("Choose start and end to see shift duration.");
        duration.getStyleClass().add("detail-label");
        form.fields.getChildren().add(duration);
        Runnable updateDuration = () -> {
            try {
                var first = start.value("shift start"); var last = end.value("shift end");
                duration.setText(last.isAfter(first) ? "Shift duration: " + Duration.between(first, last).toHoursPart()
                        + " h " + Duration.between(first, last).toMinutesPart() + " m" : "End must follow start.");
            } catch (RuntimeException ignored) { duration.setText("Choose valid start and end times to see duration."); }
        };
        for (var input : List.of(start, end)) {
            input.date.valueProperty().addListener((o,a,b) -> updateDuration.run());
            input.time.textProperty().addListener((o,a,b) -> updateDuration.run());
            input.period.valueProperty().addListener((o,a,b) -> updateDuration.run());
        }
        updateDuration.run();
        var catalog = new ArrayList<Qualification>();
        data.employees().forEach(e -> e.qualifications().forEach(q -> catalog.add(q.qualification())));
        data.shifts().forEach(s -> catalog.addAll(s.requiredQualifications()));
        var requirements = form.add("Required qualifications (employee must hold every requirement)",
                new QualificationRows(existing == null ? Set.of() : requirements(existing), catalog, true));
        requirements.setId("requirementsInput");
        return form.show(owner, existing == null ? "Schedule shift" : "Correct scheduled shift", () -> {
            if (employee.getValue() == null || location.getEditor().getText().isBlank()) throw new UserInputException("Choose an employee and enter a location.");
            var qualifications = requirements.values();
            var first = start.value("shift start"); var last = end.value("shift end");
            if (!last.isAfter(first)) throw new UserInputException("Shift end must be after its start. Choose the next date for overnight work.");
            return new Shift(existing == null ? UUID.randomUUID().toString() : existing.id(), location.getEditor().getText(), new TimeWindow(first, last),
                    qualifications.stream().map(EmployeeQualification::qualification).collect(java.util.stream.Collectors.toSet()), Optional.of(employee.getValue().id()));
        });
    }
    static Optional<OperationalData.Settings> policy(Node owner, OperationalData.Settings existing) {
        var form = new Form(); form.concise = true;
        form.viewportHeight = 310;
        form.confirmText = "Save policy";
        var start = form.add("Company workweek begins at midnight · " + DisplayText.ZONE, new ComboBox<DayOfWeek>());
        start.getItems().setAll(DayOfWeek.values()); if (existing != null) start.setValue(existing.weekStarts());
        start.setConverter(new StringConverter<>() {
            public String toString(DayOfWeek value) { return value == null ? "Choose day" : value.getDisplayName(java.time.format.TextStyle.FULL, Locale.US); }
            public DayOfWeek fromString(String text) { throw new UnsupportedOperationException(); }
        });
        var limit = form.text("Regular-hours threshold (hours per workweek)", existing == null ? "" : existing.threshold().toPlainString());
        var mode = form.add("Overtime policy", new ComboBox<OvertimePolicy.Mode>()); mode.getItems().setAll(OvertimePolicy.Mode.values());
        mode.setConverter(new StringConverter<>() {
            public String toString(OvertimePolicy.Mode value) { return value == null ? "Choose policy" : switch (value) {
                case PROHIBITED -> "Prohibited"; case MANAGER_APPROVAL_REQUIRED -> "Manager approval required"; case PERMITTED -> "Permitted"; }; }
            public OvertimePolicy.Mode fromString(String text) { throw new UnsupportedOperationException(); }
        });
        if (existing != null) mode.setValue(existing.overtimeMode());
        var explanation = new Label("Prohibited blocks excess hours. Approval required records an explicit manager decision. Permitted allows excess hours under company policy.");
        explanation.setWrapText(true); explanation.getStyleClass().add("detail-label"); form.fields.getChildren().add(explanation);
        return form.show(owner, "Company hours policy", () -> {
            if (start.getValue() == null || mode.getValue() == null) throw new UserInputException("Choose a workweek start and overtime policy.");
            try {
                var threshold = new BigDecimal(limit.getText().strip());
                if (threshold.signum() <= 0) throw new UserInputException("Enter a regular-hours threshold greater than zero.");
                return new OperationalData.Settings(start.getValue(), threshold, mode.getValue());
            }
            catch (NumberFormatException error) { throw new UserInputException("Enter a valid regular-hours threshold."); }
        });
    }
    record HoursEntry(java.math.BigDecimal actual, Instant through) { }
    static Optional<HoursEntry> hours(Node owner, String employeeName, TimeWindow workweek) {
        var form = new Form();
        form.concise = true; form.viewportHeight = 390; form.confirmText = "Record checked hours";
        var week = form.add("Employee and company workweek", new Label(employeeName + " · " + DisplayText.deadline(workweek.start())
                + " to " + DisplayText.deadline(workweek.end())));
        week.getStyleClass().add("detail-label");
        var note = new Label("Enter hours already worked, separate from scheduled hours. Saving checked hours rechecks active offers. Review candidates in Recovery Detail before sending any new offers.");
        note.setWrapText(true); note.getStyleClass().add("detail-label"); form.fields.getChildren().add(note);
        var actual = form.text("Hours already worked this week", "");
        var through = form.add("Verified through · " + DisplayText.ZONE, new DateTimeInput("checkedThrough", null));
        var confirm = form.add("Include all work since the company workweek began; never assume missing hours are zero.",
                new CheckBox("I confirm these hours were checked against reliable records"));
        actual.setId("actualHoursInput"); through.setId("checkedThroughInput"); confirm.setId("hoursAttestation");
        return form.show(owner, "Update Employee Work Hours", () -> {
            if (!confirm.isSelected()) throw new UserInputException("Confirm that the actual hours were checked against reliable records.");
            try {
                var value = new BigDecimal(actual.getText().strip());
                if (value.signum() < 0) throw new UserInputException("Hours already worked cannot be negative.");
                return new HoursEntry(value, through.value("verification"));
            } catch (NumberFormatException error) { throw new UserInputException("Enter numeric hours already worked."); }
        });
    }
    static Optional<String> callout(Node owner, String employee, Shift shift) {
        var form = new Form();
        form.concise = true; form.confirmText = "Confirm callout"; form.viewportHeight = 170;
        form.add("Scheduled employee: " + employee + " · " + DisplayText.shift(shift), new Label("The original assignment will be retained. This records the absence and opens candidate review; offers are sent only after confirmation."));
        var reason = form.text("Callout note (avoid private medical details)", "");
        reason.setId("calloutNoteInput");
        return form.show(owner, "Report Callout", () -> {
            if (reason.getText().isBlank()) throw new UserInputException("Enter a short callout note.");
            return reason.getText().strip();
        });
    }
    static Optional<String> manualCoverage(Node owner, String employee, Shift shift) {
        var form = new Form(); form.concise = true; form.confirmText = "Record coverage"; form.viewportHeight = 230;
        form.add(employee + " agreed to cover " + DisplayText.shift(shift),
                new Label("Record only a genuine agreement made outside ShiftRepair. Eligibility and overtime will be checked again before saving. Pending in-app offers will be withdrawn."));
        var reason = form.area("How was coverage confirmed?", "");
        return form.show(owner, "Record manual coverage", () -> {
            if (reason.getText().isBlank()) throw new UserInputException("Describe how this employee agreed to cover the shift.");
            return reason.getText().strip();
        });
    }
    static Optional<String> unfilledReason(Node owner, Shift shift) {
        var form = new Form(); form.concise = true; form.confirmText = "Close as unfilled"; form.viewportHeight = 230;
        form.add("Close " + DisplayText.shift(shift) + " without a replacement",
                new Label("The shift will remain uncovered. Pending offers will be withdrawn; existing offers and the callout will stay in history."));
        var reason = form.area("Reason coverage could not be arranged", "");
        return form.show(owner, "Close as unfilled", () -> {
            if (reason.getText().isBlank()) throw new UserInputException("Enter a reason for closing without coverage.");
            return reason.getText().strip();
        });
    }
    record ApprovalEntry(BigDecimal hours, OvertimeApproval.Decision decision, String reason) { }
    record ScheduleApprovalEntry(BigDecimal hours, ScheduleOvertimeDecision.Decision decision, String reason) { }
    /** The authorization minimum is always rounded upward for display and prefill. */
    static String displayHours(BigDecimal value, boolean minimum) {
        return value.setScale(2, minimum ? java.math.RoundingMode.CEILING : java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }
    private static VBox overtimeMetric(String title, String value, boolean required) {
        var label = new Label(title); label.getStyleClass().add("detail-label");
        var amount = new Label(value); amount.getStyleClass().add("overtime-metric-value");
        var card = new VBox(5, label, amount); card.getStyleClass().add("overtime-metric");
        if (required) card.getStyleClass().add("overtime-required");
        card.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(card, Priority.ALWAYS);
        return card;
    }
    static Optional<ScheduleApprovalEntry> scheduleApproval(Node owner, OperationalService.ScheduleAssessment assessment) {
        var form = new Form(); form.concise = true; form.confirmText = "Choose decision"; form.viewportHeight = 570;
        form.fields.setSpacing(12);
        var employee = new Label(assessment.employeeName());
        employee.getStyleClass().add("selection-title");
        var shift = new Label(DisplayText.role(assessment.proposed()) + " · " + DisplayText.shift(assessment.proposed()));
        shift.setWrapText(true); shift.getStyleClass().add("detail-label");
        var period = new Label("Workweek starts " + DisplayText.deadline(assessment.period().start())
                + " · Company threshold " + displayHours(assessment.settings().threshold(), false) + " h");
        period.setWrapText(true); period.getStyleClass().add("detail-label");
        var heading = new VBox(5, employee, shift, period);
        heading.getStyleClass().add("overtime-intro");
        var metrics = new HBox(10,
                overtimeMetric("Scheduled projection", displayHours(assessment.plannedHours(), false) + " h", false),
                overtimeMetric("Checked-hour projection", assessment.checkedProjection()
                        .map(v -> displayHours(v, false) + " h").orElse("Future week"), false),
                overtimeMetric("Minimum to authorize", displayHours(assessment.requiredOvertimeHours(), true) + " h", true));
        metrics.getStyleClass().add("overtime-metrics");
        var explanation = new Label("The minimum is rounded up for display. Your approval is checked again against exact current values before saving.");
        explanation.setWrapText(true); explanation.getStyleClass().add("overtime-explanation");
        var summary = new VBox(12, heading, metrics, explanation);
        summary.getStyleClass().add("overtime-summary");
        form.fields.getChildren().add(summary);
        var choice = form.add("Manager decision", new ComboBox<ScheduleOvertimeDecision.Decision>());
        choice.getItems().setAll(ScheduleOvertimeDecision.Decision.values());
        form.configureConfirm = button -> choice.valueProperty().addListener((o, old, selected) -> button.setText(
                selected == ScheduleOvertimeDecision.Decision.APPROVED ? "Approve overtime"
                        : selected == ScheduleOvertimeDecision.Decision.DENIED ? "Deny overtime" : "Choose decision"));
        choice.setConverter(new StringConverter<>() {
            public String toString(ScheduleOvertimeDecision.Decision value) { return value == null ? "Choose decision" : value == ScheduleOvertimeDecision.Decision.APPROVED ? "Approve shift" : "Deny shift"; }
            public ScheduleOvertimeDecision.Decision fromString(String value) { throw new UnsupportedOperationException(); }
        });
        var allowance = form.text("Additional hours authorized (approval only)", displayHours(assessment.requiredOvertimeHours(), true));
        var reason = form.text("Reason for decision", "");
        reason.setPromptText("Briefly explain the staffing decision");
        var decisionHelp = new Label("Approving saves this shift if the final check passes. Denying records the decision without adding the shift.");
        decisionHelp.setWrapText(true); decisionHelp.getStyleClass().add("overtime-explanation");
        form.fields.getChildren().add(decisionHelp);
        choice.setId("scheduleOvertimeDecisionInput"); allowance.setId("scheduleOvertimeHoursInput"); reason.setId("scheduleOvertimeReasonInput");
        return form.show(owner, "Schedule overtime decision", () -> {
            if (choice.getValue() == null || reason.getText().isBlank()) throw new UserInputException("Choose approve or deny and enter a reason.");
            BigDecimal hours = BigDecimal.ZERO;
            if (choice.getValue() == ScheduleOvertimeDecision.Decision.APPROVED) {
                try { hours = new BigDecimal(allowance.getText().strip()); }
                catch (NumberFormatException error) { throw new UserInputException("Enter a valid overtime allowance."); }
                if (hours.compareTo(assessment.requiredOvertimeHours()) < 0)
                    throw new UserInputException("Authorize at least the projected excess hours.");
            }
            return new ScheduleApprovalEntry(hours, choice.getValue(), reason.getText().strip());
        });
    }
    static Optional<ApprovalEntry> approval(Node owner, String employee, Shift shift) {
        var form = new Form();
        form.concise = true; form.confirmText = "Choose decision";
        form.add(employee + " · " + DisplayText.role(shift) + " · " + DisplayText.shift(shift),
                new Label("Review approval to work additional hours for this shift. Enter the overtime allowance you authorize, not hours already worked. Saving a decision rechecks active offers; review candidates before sending new offers.")).getStyleClass().add("detail-label");
        var hours = form.text("Additional overtime hours authorized", "");
        var decision = form.add("Decision", new ComboBox<OvertimeApproval.Decision>());
        decision.getItems().setAll(OvertimeApproval.Decision.values());
        form.configureConfirm = button -> decision.valueProperty().addListener((o, old, selected) -> button.setText(
                selected == OvertimeApproval.Decision.APPROVED ? "Approve overtime"
                        : selected == OvertimeApproval.Decision.DENIED ? "Deny overtime" : "Choose decision"));
        decision.setConverter(new StringConverter<>() {
            public String toString(OvertimeApproval.Decision value) { return value == null ? "Choose decision" : value == OvertimeApproval.Decision.APPROVED ? "Approve" : "Deny"; }
            public OvertimeApproval.Decision fromString(String value) { throw new UnsupportedOperationException(); }
        });
        hours.setId("overtimeHoursInput"); decision.setId("overtimeDecisionInput");
        var reason = form.text("Reason for decision", ""); reason.setId("overtimeReasonInput");
        return form.show(owner, "Review Overtime Approval", () -> {
            var value = new BigDecimal(hours.getText());
            if (value.signum() <= 0 || decision.getValue() == null || reason.getText().isBlank()) throw new UserInputException("Enter a positive overtime allowance, decision and reason.");
            return new ApprovalEntry(value, decision.getValue(), reason.getText());
        });
    }
}
