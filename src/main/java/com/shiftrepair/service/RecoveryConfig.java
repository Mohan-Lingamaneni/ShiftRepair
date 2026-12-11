package com.shiftrepair.service;

import java.time.Duration;
import java.util.Objects;

/** offerLifetime is retained for persisted v1 recoveries; new offers use OfferResponseWindowPolicy. */
public record RecoveryConfig(Duration offerLifetime, ScoringConfig scoring) {
    public RecoveryConfig {
        Objects.requireNonNull(offerLifetime, "offerLifetime");
        Objects.requireNonNull(scoring, "scoring");
        if (offerLifetime.isZero() || offerLifetime.isNegative()) {
            throw new IllegalArgumentException("Offer lifetime must be positive");
        }
    }
}
