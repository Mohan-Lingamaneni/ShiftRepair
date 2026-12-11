package com.shiftrepair.application;

import com.shiftrepair.service.*;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import java.util.logging.*;
import static org.junit.jupiter.api.Assertions.*;

class DevelopmentDiagnosticsTest {
    @Test void optInLoggingRetainsFullEvaluationIdentifiersReasonsAndFailureCause() {
        var logger = Logger.getLogger("com.shiftrepair.diagnostics");
        var previousLevel = logger.getLevel();
        boolean previousParents = logger.getUseParentHandlers();
        var records = new ArrayList<LogRecord>();
        var handler = new Handler() {
            public void publish(LogRecord record) { records.add(record); }
            public void flush() { }
            public void close() { }
        };
        logger.addHandler(handler);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.FINE);
        try {
            var position = DemoScenario.create(Instant.parse("2026-10-23T14:00:00Z")).positions().getFirst();
            var engine = new ScoringEngine();
            var eligible = engine.score(position.candidates().getFirst(), position.config().scoring());
            var excluded = engine.score(position.candidates().get(3), position.config().scoring());
            DevelopmentDiagnostics.candidate(eligible);
            DevelopmentDiagnostics.candidate(excluded);
            assertTrue(records.getFirst().getMessage().contains(eligible.employeeId()));
            assertTrue(records.getFirst().getMessage().contains(eligible.overallScore().orElseThrow().toString()));
            assertTrue(records.getFirst().getMessage().contains(eligible.factors().toString()));
            assertTrue(records.get(1).getMessage().contains("MISSING_QUALIFICATION"));
            var error = new IllegalStateException("Internal storage diagnostic");
            DevelopmentDiagnostics.failure("Test operation", error);
            assertSame(error, records.getLast().getThrown());
            var result = new RecoveryService.Result(RecoveryService.Code.INVALID_REQUEST,
                    "Detailed internal request reason", Optional.empty(), Optional.empty());
            DisplayText.result(result);
            assertTrue(records.getLast().getMessage().contains(result.message()));
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
            logger.setUseParentHandlers(previousParents);
        }
    }
}
