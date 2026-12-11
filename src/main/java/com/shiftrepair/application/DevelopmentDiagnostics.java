package com.shiftrepair.application;

import com.shiftrepair.service.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Internal diagnostics only. Detailed records are opt-in via standard JUL FINE logging. */
public final class DevelopmentDiagnostics {
    private static final Logger LOG = Logger.getLogger("com.shiftrepair.diagnostics");
    private DevelopmentDiagnostics() { }

    public static void candidate(ScoringResult candidate) {
        LOG.fine(() -> "Candidate: " + candidate);
    }

    public static void offer(RecoveryView.Offer offer) {
        LOG.fine(() -> "Offer: " + offer);
    }

    public static void recovery(RecoveryView recovery) {
        LOG.fine(() -> "Recovery: " + recovery);
    }

    public static void result(RecoveryService.Result result) {
        LOG.fine(() -> "Operation result: " + result);
    }

    public static void failure(String operation, Throwable error) {
        LOG.log(Level.WARNING, "ShiftRepair operation failed: " + operation, error);
    }
}
