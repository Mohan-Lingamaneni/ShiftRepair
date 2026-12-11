package com.shiftrepair.controller;

import com.shiftrepair.application.ApplicationContext;
import com.shiftrepair.application.DevelopmentDiagnostics;
import javafx.animation.*;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.util.Duration;
import java.util.function.*;

/** Screen-scoped modest polling. Detached screens cannot render late IO results. */
public abstract class BackendScreen {
    protected ApplicationContext context;
    private Timeline polling;
    private boolean active;
    protected boolean busy;
    private long generation;
    private boolean loaded;
    protected abstract Node root();
    protected abstract Label message();
    protected abstract void refresh();

    public final void connect(ApplicationContext context) {
        this.context = context;
        message().visibleProperty().bind(message().textProperty().isNotEmpty());
        message().managedProperty().bind(message().visibleProperty());
        polling = new Timeline(new KeyFrame(Duration.seconds(5), e -> { if (!busy) refresh(); }));
        polling.setCycleCount(Timeline.INDEFINITE);
        root().sceneProperty().addListener((o, previous, scene) -> {
            active = scene != null;
            generation++;
            polling.stop();
            if (active) { busy = false; refresh(); polling.play(); }
        });
    }

    protected final <T> void run(Supplier<T> operation, Consumer<T> render) {
        execute(operation, render, true);
    }

    protected final <T> void runRefresh(Supplier<T> operation, Consumer<T> render) {
        execute(operation, render, !loaded);
    }

    private <T> void execute(Supplier<T> operation, Consumer<T> render, boolean showLoading) {
        if (!active || busy) return;
        busy = true;
        if (showLoading) {
            root().setDisable(true);
            message().setText("Loading...");
        }
        long request = generation;
        context.submit(operation, result -> {
            if (!active || request != generation) return;
            busy = false;
            loaded = true;
            root().setDisable(false);
            // Quiet polling updates data without erasing the last action's feedback.
            if (showLoading) message().setText("");
            message().getStyleClass().remove("action-error");
            render.accept(result);
        }, error -> {
            DevelopmentDiagnostics.failure(getClass().getSimpleName(), error);
            if (!active || request != generation) return;
            if (context.auth != null && (error instanceof SecurityException || error.getCause() instanceof SecurityException)) {
                if (context.logoutAction != null) context.logoutAction.run();
                return;
            }
            busy = false;
            root().setDisable(false);
            message().setText(com.shiftrepair.application.DisplayText.failure(error));
            if (!message().getStyleClass().contains("action-error")) message().getStyleClass().add("action-error");
            message().setFocusTraversable(true);
            message().requestFocus();
            javafx.application.Platform.runLater(() -> {
                javafx.scene.Parent parent = message().getParent();
                while (parent != null) {
                    if (parent instanceof ScrollPane scroll) { scroll.setVvalue(1); break; }
                    parent = parent.getParent();
                }
            });
        });
    }

    protected AppShellController shell() {
        return (AppShellController) root().getScene().getRoot().getUserData();
    }
}
