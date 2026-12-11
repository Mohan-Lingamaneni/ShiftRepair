package com.shiftrepair.controller;

import com.shiftrepair.application.DisplayText;
import com.shiftrepair.application.DevelopmentDiagnostics;
import com.shiftrepair.service.*;
import com.shiftrepair.model.TimeWindow;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.*;
import java.time.Instant;

/** Presentation-only candidate review. IDs and exact engine output go only to developer logging. */
public final class CandidateReview {
    private CandidateReview() { }

    public static ScrollPane content(List<ScoringResult> candidates, Map<String, String> names) {
        return content(candidates, names, null, null);
    }

    public static ScrollPane content(List<ScoringResult> candidates, Map<String, String> names,
                                     TimeWindow targetWeek, Instant now) {
        var body = new VBox(16);
        body.getStyleClass().add("candidate-review");
        for (var status : EligibilityResult.Status.values()) {
            var group = candidates.stream().filter(c -> c.eligibility().status() == status).toList();
            if (group.isEmpty()) continue;
            var heading = new Label((group.stream().allMatch(DisplayText::needsTargetWeekHours)
                    ? targetWeek != null && now != null && targetWeek.start().isAfter(now)
                    ? "Future workweek — hours not yet verifiable" : "Awaiting work-hour verification"
                    : group.stream().allMatch(DisplayText::needsHoursUpdate) ? "Hours need updating" : DisplayText.eligibility(status)) + " · " + group.size());
            heading.getStyleClass().add("selection-title");
            heading.setWrapText(true);
            body.getChildren().add(heading);
            for (var candidate : group) {
                var name = new Label(DisplayText.employee(candidate.employeeId(), names));
                name.getStyleClass().add("selection-title");
                name.setWrapText(true);
                var score = new Label("Match score (provisional): " + DisplayText.score(candidate));
                score.setTooltip(new Tooltip("Scores help compare eligible employees; they do not guarantee coverage."));
                score.getStyleClass().add("detail-value");
                var summary = new Label(DisplayText.summary(candidate, targetWeek, now));
                summary.getStyleClass().add("detail-label");
                summary.setWrapText(true);
                summary.setMaxWidth(Double.MAX_VALUE);
                DevelopmentDiagnostics.candidate(candidate);
                var card = new VBox(8, name, score, summary);
                card.getStyleClass().addAll("card", "candidate-review-card");
                card.setMinWidth(0);
                body.getChildren().add(card);
            }
        }
        var scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportWidth(620);
        scroll.setPrefViewportHeight(450);
        scroll.getStyleClass().add("dashboard-scroll");
        return scroll;
    }
}
