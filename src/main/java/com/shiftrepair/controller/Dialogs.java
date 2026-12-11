package com.shiftrepair.controller;

import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;

/** Shared presentation for consequential actions; the service remains authoritative. */
final class Dialogs {
    private Dialogs() { }

    static Alert confirmation(Node owner, String title, String explanation, String action, boolean destructive) {
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, explanation, ButtonType.OK, ButtonType.CANCEL);
        dialog.setTitle(title);
        dialog.setHeaderText(explanation);
        dialog.setContentText(null);
        dialog.setGraphic(null);
        dialog.initOwner(owner.getScene().getWindow());
        style(dialog.getDialogPane(), owner);
        var confirm = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        confirm.setText(action);
        confirm.setDefaultButton(false);
        confirm.getStyleClass().add(destructive ? "danger-button" : "primary-button");
        var cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        cancel.getStyleClass().add("secondary-button");
        cancel.setDefaultButton(true);
        cancel.setCancelButton(true);
        return dialog;
    }

    static void style(DialogPane pane, Node owner) {
        pane.getStyleClass().addAll("app-shell", "candidate-dialog", "action-dialog");
        pane.getStylesheets().addAll(owner.getScene().getStylesheets());
        pane.setMinWidth(360);
        pane.setPrefWidth(500);
    }
}
