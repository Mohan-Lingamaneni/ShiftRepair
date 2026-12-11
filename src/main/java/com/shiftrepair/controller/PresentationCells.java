package com.shiftrepair.controller;

import javafx.scene.control.*;

/** Wrapped table values remain readable as the desktop window narrows. */
final class PresentationCells {
    private PresentationCells() { }
    static <S> void badge(TableColumn<S, String> column) {
        column.setCellFactory(ignored -> new TableCell<>() {
            private final Label badge = new Label();
            { badge.setWrapText(true); badge.setMinWidth(0); badge.maxWidthProperty().bind(column.widthProperty().subtract(16)); }
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(null); setGraphic(empty || value == null ? null : badge);
                badge.setText(value);
                badge.getStyleClass().setAll("status-badge", style(value));
            }
        });
    }
    static String style(String text) {
        if (text == null) return "status-neutral";
        return switch (text) {
            case "Covered", "Covered by replacement", "Covered — employee accepted", "Covered — manager assigned", "Scheduled", "Active", "Available now", "Eligible", "Accepted" -> "status-success";
            case "Uncovered", "Cancelled", "Closed — unfilled", "Inactive", "Not eligible", "Declined", "All offers declined", "All offers expired", "No eligible replacements", "Coverage needed" -> "status-danger";
            case "Seeking coverage", "Recovery in progress", "Approval needed", "Needs manager review", "Awaiting response", "Hours need updating", "Awaiting responses", "Overtime approval needed" -> "status-warning";
            default -> "status-neutral";
        };
    }
    static void recoveryBadge(Label label, com.shiftrepair.model.RecoveryRequest.Status status) {
        label.getStyleClass().removeAll("status-warning", "status-success", "status-danger", "status-neutral");
        label.getStyleClass().add(status == com.shiftrepair.model.RecoveryRequest.Status.COVERED ? "status-success"
                : status == com.shiftrepair.model.RecoveryRequest.Status.CANCELLED
                        || status == com.shiftrepair.model.RecoveryRequest.Status.CLOSED_UNFILLED ? "status-danger" : "status-warning");
    }
    static <S> void wrap(TableColumn<S, String> column) {
        column.setCellFactory(ignored -> new TableCell<>() {
            private final javafx.scene.text.Text valueText = new javafx.scene.text.Text();
            {
                valueText.setTextOrigin(javafx.geometry.VPos.TOP);
                valueText.fontProperty().bind(fontProperty());
                valueText.fillProperty().bind(textFillProperty());
                valueText.wrappingWidthProperty().bind(javafx.beans.binding.Bindings.max(20, column.widthProperty().subtract(20)));
                prefHeightProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                        () -> Math.ceil(valueText.getLayoutBounds().getHeight()) + 20, valueText.layoutBoundsProperty()));
            }
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(null); valueText.setText(empty || value == null ? "" : value);
                setGraphic(empty || value == null ? null : valueText);
                setTooltip(empty || value == null ? null : new Tooltip(value));
            }
        });
    }
}
