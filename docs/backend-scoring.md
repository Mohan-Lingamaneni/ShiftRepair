# ScoringEngine

Scoring is provisional manager decision support, never assignment authorization.
`ScoringEngine.score` first runs `EligibilityEngine`. Full-shift availability, active
employment, qualifications, schedule conflicts, verified hours and overtime policy
remain hard eligibility checks. Ineligible candidates have no score. Candidates
requiring overtime approval remain in a separate conditional ranking.

## Current formula

`Score = 0.45 W + 0.35 F + 0.20 R`, where all three factors are on a 0–100 scale:

| Factor | Weight | Definition |
|---|---:|---|
| Workload balance (W) | 45% | `100 × max(0, T − H) / T`; H is EligibilityEngine's projected hours including the target and T is the configured regular-hours limit. |
| Fairness history (F) | 35% | `100 / (1 + O + A)`; O is recorded offers and A is recorded coverage assignments in the configured lookback. |
| Response history (R) | 20% | `100 × timely responses / completed offers`, or 100 if there are no completed offers. Accepting and declining both count as responses. |

Each factor is rounded HALF_UP to six decimal places. Its contribution is the rounded
factor times its percentage weight divided by 100. Contributions are summed without
further rounding. Weights must be nonnegative and total exactly 100; outputs are
validated in the 0–100 range. The default history lookback is 28 days. Availability
is never a scoring factor: broader declared availability cannot raise a score.

Workload reuses EligibilityEngine's projection of verified actual hours, conservatively
reserved elapsed time, and future scheduled hours. It does not double-count past
scheduled and actual hours. At or above T, W is zero; permitted or approved overtime
does not become ineligible through scoring.

Only supplied genuine history is used. Missing or invalid history gives F and R equal
full credit with a visible data-status indicator. Pending offers do not count as
missed responses. This avoids penalizing newcomers but may favor unknown history over
known imperfect history; managers should review data coverage. Fairness counts an
offer and a resulting assignment separately. These formulas remain provisional and
need policy and data-quality review before production use.

## Saved-data compatibility

Older SQLite rows contain four-factor scores and configurations with an availability
weight and buffer. Their saved candidate and offer scores remain readable and are
not recalculated or rewritten. The legacy factor enum and configuration fields are
retained solely to deserialize those rows. New evaluations produce only W, F and R.

The former default 30/30/25/15 configuration maps to 45/35/20 on reevaluation.
Other saved custom configurations redistribute their remaining W/F/R weights
proportionally; the response weight receives any decimal rounding remainder. If all
remaining weights are zero, reevaluation uses 45/35/20. The persisted configuration
itself is not changed. New defaults use zero availability weight and 45/35/20.

Ranking sorts eligible and approval-required candidates separately by descending
score, then employee ID for a stable tie. The ID tie-breaker does not indicate greater
suitability. Scoring does not determine simultaneous offer recipients or override
overtime approval, offer deadlines, acceptance validation, or assignment transactions.
