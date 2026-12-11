package com.shiftrepair.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

/** Percent weights must sum to exactly 100. Availability fields remain for saved configuration compatibility. */
public record ScoringConfig(BigDecimal availabilityWeight, BigDecimal workloadWeight,
                            BigDecimal fairnessWeight, BigDecimal responseWeight,
                            Duration availabilityBuffer, Duration historyLookback) {
    public ScoringConfig {
        availabilityWeight = weight(availabilityWeight);
        workloadWeight = weight(workloadWeight);
        fairnessWeight = weight(fairnessWeight);
        responseWeight = weight(responseWeight);
        if (availabilityWeight.add(workloadWeight).add(fairnessWeight).add(responseWeight)
                .compareTo(BigDecimal.valueOf(100)) != 0) {
            throw new IllegalArgumentException("Percentage weights must sum to exactly 100");
        }
        Objects.requireNonNull(availabilityBuffer, "availabilityBuffer");
        Objects.requireNonNull(historyLookback, "historyLookback");
        if (availabilityBuffer.isNegative() || historyLookback.isNegative() || historyLookback.isZero()) {
            throw new IllegalArgumentException("Buffer must be nonnegative and history lookback must be positive");
        }
    }

    public static ScoringConfig provisionalExample() {
        return new ScoringConfig(BigDecimal.ZERO, BigDecimal.valueOf(45),
                BigDecimal.valueOf(35), BigDecimal.valueOf(20), Duration.ZERO, Duration.ofDays(28));
    }

    /** Weights for new evaluations; historical four-factor configurations are never rewritten. */
    public ScoringConfig withoutAvailability() {
        if (availabilityWeight.signum() == 0) return this;
        if (availabilityWeight.compareTo(BigDecimal.valueOf(30)) == 0
                && workloadWeight.compareTo(BigDecimal.valueOf(30)) == 0
                && fairnessWeight.compareTo(BigDecimal.valueOf(25)) == 0
                && responseWeight.compareTo(BigDecimal.valueOf(15)) == 0) {
            return new ScoringConfig(BigDecimal.ZERO, BigDecimal.valueOf(45), BigDecimal.valueOf(35),
                    BigDecimal.valueOf(20), Duration.ZERO, historyLookback);
        }
        BigDecimal remaining = workloadWeight.add(fairnessWeight).add(responseWeight);
        if (remaining.signum() == 0) {
            return new ScoringConfig(BigDecimal.ZERO, BigDecimal.valueOf(45), BigDecimal.valueOf(35),
                    BigDecimal.valueOf(20), Duration.ZERO, historyLookback);
        }
        BigDecimal workload = workloadWeight.multiply(BigDecimal.valueOf(100)).divide(remaining, 12, java.math.RoundingMode.HALF_UP);
        BigDecimal fairness = fairnessWeight.multiply(BigDecimal.valueOf(100)).divide(remaining, 12, java.math.RoundingMode.HALF_UP);
        return new ScoringConfig(BigDecimal.ZERO, workload, fairness,
                BigDecimal.valueOf(100).subtract(workload).subtract(fairness), Duration.ZERO, historyLookback);
    }

    private static BigDecimal weight(BigDecimal value) {
        Objects.requireNonNull(value, "weight");
        if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("Weights must be between 0 and 100");
        }
        return value.stripTrailingZeros();
    }
}
