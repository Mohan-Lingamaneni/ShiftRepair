package com.shiftrepair.application;

import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;

/** One application instance and one ordered IO queue. Authenticated identity is session-owned. */
public final class ApplicationContext implements AutoCloseable {
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "shiftrepair-database");
        thread.setDaemon(true);
        return thread;
    });
    public ApplicationService service;
    public AuthService auth;
    public AuthService.Session session;
    public Runnable logoutAction;
    public String employeeId;
    public String recoveryId;
    public String offerId;
    public String location;
    public java.time.LocalDate scheduleDate;
    public java.time.LocalDate dashboardDate;
    public String scheduleShiftId;
    public String employeeSearch = "";
    public String employeeRole = "All roles";
    public String directoryEmployeeId;
    public String scenarioRequestId;
    public String uncoveredShiftId;

    /** Startup only: locate the saved sample shift without changing its time or verification records. */
    public void selectDevelopmentScenario() {
        if (!service.developmentMode()) return;
        service.local().records().shifts().stream().filter(s -> s.id().equals("r1-shift-sarah")).findFirst().ifPresent(s -> {
            dashboardDate = s.window().start().atZone(DisplayText.ZONE).toLocalDate();
            scheduleDate = dashboardDate;
            location = s.locationId();
            scheduleShiftId = s.id();
        });
    }

    public <T> void submit(Supplier<T> task, Consumer<T> success, Consumer<Throwable> failure) {
        io.execute(() -> {
            try {
                T result = task.get();
                Platform.runLater(() -> success.accept(result));
            } catch (Exception e) {
                Platform.runLater(() -> failure.accept(e));
            }
        });
    }
    @Override public void close() { io.shutdown(); }
}
