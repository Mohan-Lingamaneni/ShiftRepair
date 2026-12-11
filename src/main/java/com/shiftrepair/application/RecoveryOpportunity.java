package com.shiftrepair.application;

import com.shiftrepair.model.Shift;
import com.shiftrepair.service.*;
import java.util.List;

/** Read-only candidate-review input for an explicitly uncovered position, regardless of source. */
public record RecoveryOpportunity(Shift shift, EligibilityPolicy policy, List<ScoringRequest> candidates,
                                  RecoveryConfig config) {
    public RecoveryOpportunity { candidates = List.copyOf(candidates); }
}
