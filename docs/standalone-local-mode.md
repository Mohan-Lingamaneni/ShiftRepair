# Standalone local operation

The normal application uses manually maintained employee, availability, schedule,
callout and actual-hour records. No seed or scenario-generation action is required.
It is a local desktop application: manager and employee accounts authenticate against
the local SQLite database. Offers are visible only in this application's local store.

## Launch and first-time setup

To run from source, set `JAVA_HOME` to an installed JDK 27 (the Maven compile target remains Java 23):

```powershell
$env:JAVA_HOME = '<path to JDK 27>'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -Pnormal javafx:run
```

Normal mode stores durable records at `%LOCALAPPDATA%\ShiftRepair\shiftrepair-local.db`.
The first launch starts empty and asks for a manager account. Follow the Dashboard guidance: (1) set company hours
policy in Schedule; (2) add employees and qualifications in Employees; (3) enter their
availability; (4) record genuinely checked current-week hours when required; (5) create
shifts in Schedule; (6) report callouts and manage coverage. A manager can create employee
login accounts in Accounts. Reopening normal mode uses the same database. Account access
is local; no remote offers or employer-system data sync occur. A populated legacy
workspace requires explicit owner enrollment and a verified backup before login setup.

`mvn -Pdevelopment javafx:run` instead opens a separate, populated development
workspace under `%LOCALAPPDATA%\ShiftRepair\development`. The New Test Session control
and sample-data title appear only there. Neither mode imports the other's records.
Fresh development sessions use the synthetic manager login `dev-manager` /
`Development-Manager-Only!`. Fixture employees use `dev-<employee ID>` /
`Development-Employee-Only!`. Existing development sessions are not reseeded and may
require owner enrollment; see [the authentication guide](authentication-backend.md).
To present the current saved development workspace with the New Test Session control
hidden, run `mvn -Pdevelopment "-Dshiftrepair.presentation=true" javafx:run`.
The sample-data window title remains visible. Omit the flag or set it to `false`
to restore the control. An existing development session is required; Presentation Mode
refuses to create one or combine with `-Dshiftrepair.dev.new=true`. It does not change stored data;
do not add `-Dshiftrepair.dev.new=true` when reopening the current session.
Use `SHIFTREPAIR_DATABASE` only when intentionally selecting a separate database path.

## What previously blocked normal use

`ApplicationService` previously enumerated employees exclusively from `DemoCatalogStore`,
looked up recovery targets only in `DemoScenario.Position`, and exposed no operational
employee or schedule commands. There was no actual callout record or manager-entry
workflow. The new operational path does not call demo generators or use demo positions.
`RecoveryOpportunity` is a presentation input shared by both modes; domain employees,
qualifications, shifts, hours, policies, engines and recovery state are reused.

## Data separation and migration

Normal startup opens `%LOCALAPPDATA%\ShiftRepair\shiftrepair-local.db`. The previous
`shiftrepair.db` remains intact; it is not copied, reset, reclassified or imported.
Synthetic fixtures and their old records remain identifiable in explicit demo mode.
To open that historical demonstration workspace for one PowerShell session:

```powershell
$env:SHIFTREPAIR_MODE='demo'
mvn javafx:run
# Select normal mode again before the next operational launch:
$env:SHIFTREPAIR_MODE='operational'
```

`SHIFTREPAIR_DATABASE` or the `shiftrepair.database` JVM property may select an explicit
path. Keep modes on different paths. The normal app rejects a populated demo catalog
or legacy recovery records without operational provenance. Demo mode rejects an
operational catalog. Rejection preserves existing data rather than attempting conversion.
The `shiftrepair.mode` JVM property also supports explicit `demo` selection.

The operational catalog is a version 1 singleton typed JSON payload. The core recovery
SQLite recovery schema is version 3. The v1-to-v2 migration preserved accepted-offer
assignments and added distinct manager-recorded assignment sources and closed-unfilled
history; the additive v2-to-v3 migration added local accounts. Existing operational
catalog records and overtime decisions remain compatible.
Existing empty core databases can upgrade. Unknown/corrupt versions or payloads fail
closed; no automatic data reset is provided. No new dependencies were introduced.

Operational commands and recovery commands use the same SQLite connection and commit.
For example, an availability correction, updated authoritative candidate facts and
withdrawal of an invalid offer either all commit or all roll back. History is append
only through the application; corrections retain before values. A fault-injection test
checks rollback after offer changes but before saving the operational payload.

## Manager workflows

- **Employees → Add employee / Edit employee:** maintain name, active status, roles,
  skills/certifications and dated availability windows. Qualifications match exact
  company-defined names. Optional certification expiry dates are inclusive. An empty
  availability list means unavailable. Duplicate/conflicting qualification entries
  and invalid intervals are rejected. Existing future assignments must remain valid.
- **Schedule → Company hours policy:** explicitly choose the workweek's starting day
  at midnight in America/Chicago, regular-hour threshold and overtime mode. No universal
  40-hour rule is assumed. Active recoveries freeze policy; changing a workweek boundary
  after hours exist is blocked to preserve accounting-period meaning.
- **Employees → Record checked actual hours:** manually attest a reliable actual total
  from the current workweek's start through an explicit cutoff. Nothing assumes zero
  hours, an external verification, attendance, or synchronization. Negative hours,
  impossible totals, future/backward cutoffs and wrong periods are rejected. Previous
  accounting periods and corrections remain retained. This is not a time clock.
  Saving checked hours rechecks active recoveries and withdraws offers that are no longer
  safe. It does not create new offers. Managers review current candidates in Recovery
  Detail and confirm before any newly eligible employee receives an offer.
- **Schedule → Schedule shift / Correct selected shift:** enter assignment, location,
  role/other required qualifications and actual start/end dates and times. Current-week
  scheduling uses the eligibility engine and recently checked actual hours. Later-week
  planning checks scheduled hours and the same employee, qualification, availability,
  conflict and overtime requirements without claiming future actual hours are verified.
  Recovery offers still require valid target-week checked hours. Overlapping shifts,
  invalid references, missing qualifications, incomplete availability and unsafe
  overtime assignments are blocked without the explicit scheduling decision described
  below. Corrections require the displayed record still
  to match and retain before values. Historical recovery-source shifts cannot be edited
  in place; callout and recovered shifts are also protected.
- **Schedule → Report Callout:** select an assigned shift and confirm a short note.
  The complete expected assignment is checked again in the transaction. An immutable
  callout retains the original assigned shift, timestamp, note, local manager attribution
  and company-policy snapshot. The current position becomes uncovered. No offers are
  sent yet. Recoveries also provides a link to this Schedule action.
  An existing assigned shift may be called out before its company workweek begins.
  The recovery is saved with no offers while target-week checked hours are unavailable;
  Recovery Detail shows Awaiting work-hour verification. Once that workweek begins,
  managers record genuinely verified hours, review candidates and explicitly confirm
  offers. The shift must still fit entirely within its configured workweek. New shifts
  may be planned in later workweeks without fabricating target-week actual hours.
- **Recoveries → Review candidates:** review the existing eligibility/scoring results.
  The absent original employee is excluded. Confirm sending simultaneous local offers
  to fully eligible candidates. Approval-required candidates remain conditional and
  receive no offer. Duplicate callouts and duplicate active recoveries are blocked.
- **Recovery detail → Record overtime decision:** select a conditional employee and
  record an explicit allowance, approval/denial and reason. The existing immutable
  approval ledger and expiry/scope/authority rules apply. Decisions do not add worked
  hours. Saving the decision rechecks active offers but sends no new offer; use Review
  candidates and confirm to offer to a newly approved employee.
- **Recovery detail → Update checked hours:** opens the existing Employees screen;
  selecting a candidate first preselects that employee. Record only genuinely checked
  actual hours, not scheduled hours. Neither navigation nor restarting renews verification.
- **Recovery detail → Review candidates:** previews current authoritative eligibility and
  scores for the same saved recovery. Opening or cancelling the review sends no offers.
  Confirming reevaluates again using current records and may offer to fully eligible,
  previously unoffered employees. Conditional overtime still requires a separate valid
  decision. Expired/declined/withdrawn offers are not silently reissued. Closed requests
  and already-started shifts cannot use this action. No new callout or duplicate recovery
  is created. Stale-hours warnings identify outdated verification rather than missing skills.
- **Recovery detail → Record manual coverage:** choose an eligible employee who genuinely
  agreed outside the app, enter how coverage was confirmed, then confirm. Eligibility,
  checked hours and overtime approval are checked again inside the SQLite transaction.
  The assignment is recorded as `MANAGER_RECORDED`; no offer is accepted or invented.
  Pending offers are withdrawn, while declined and expired offers remain in history.
- **Recovery detail → Close as unfilled:** enter a reason and confirm. The terminal
  `CLOSED_UNFILLED` state records the manager decision in append-only history and
  leaves the shift uncovered. It differs from cancellation and cannot receive offers.
  The historical v1-to-v2 migration preserved accepted-offer assignments.

Authenticated Employee workspace includes ordinary scheduled shifts and accepted coverage
assignments, with dates, role, location and status. Incoming offers and accepted
confirmations show no employee suitability scores or diagnostics.
The first valid acceptance persists the replacement and closes competing offers in the
existing transaction. Dashboard, Schedule and employee views read the same authoritative
assignment overlay; the original callout association remains visible to managers.

## Hours and conservative behavior

Scheduled totals are computed from dated assignments clipped to the explicit accounting
period. Actual hours remain separately recorded facts. Existing engine semantics use
actual hours through the cutoff, reserve all unverified elapsed time conservatively,
and then add future scheduled work and the target. Past scheduled work is not counted
again as actual work. Reading a screen or editing a name never refreshes actual-hour
verification. The current local snapshot-age limit is two hours; approval validity is
one hour. These are explicit local policy defaults, not employment-law claims. Offer
response windows depend on the time remaining before each shift and scoring weights remain the provisional example.
Existing saved configurations and offer deadlines are preserved.

Missing/stale actual hours are marked in Employees and block recovery eligibility.
Current-week schedule entry also requires a fully eligible result. Later-week planning
uses scheduled hours only and does not create a verified-actual-hours record. Neither
path bypasses overtime approval protections.

## Evaluation walkthrough

See [USER_GUIDE.md](USER_GUIDE.md) for the current, date-independent Normal Mode setup
and the separate synthetic Development Mode demonstration. Normal Mode has authenticated
manager and employee accounts and no default fixture. Never attest zero checked hours
merely because the true total is unknown.

## Current limits and production decisions

- One local workspace and store timezone (America/Chicago). Manager and employee actions
  require local account authentication; there is no remote identity provider.
- Schedule assignment and recovery require the target to fit inside one configured
  accounting week. Cross-workweek shifts must be split; ongoing/partially
  started callouts need a separately designed remaining-coverage workflow.
- One callout per scheduled position. A second callout by a replacement and unrestricted
  historical schedule corrections require explicit follow-up design; history is never
  silently rewritten. A cancelled recovery can be reviewed and restarted for its same
  still-future callout.
- Scheduling overtime under manager-approval-required policy uses a separate explicit
  manager decision. Recovery overtime approval remains a different decision and later
  recovery offers still require valid checked-hour evidence.
- Roles, skills, certification expiries and availability use simple local entry formats.
  No recurring availability editor, external HR adapter, legal-rule library, deletion,
  bulk import, notification delivery, payroll or timekeeping subsystem is included.
- Genuine offer/response history is not fabricated for scoring. New manual candidates
  receive the existing transparent missing-history treatment. Scoring formulas and
  simultaneous-offer behavior are unchanged.
- Before production work: decide remote identity integration, trusted hours provenance
  and freshness policy, timezone/workweek requirements, safe correction/supersession
  rules, repeated callouts, backup/recovery, data protection, scale, legal review and
  eventual notification/integration contracts. Simultaneous local offers do not imply
  a production multi-device service or settle future distribution-policy decisions.

## Verification

Use JDK 27 on this laptop with the unchanged Java release 23 target:
`mvn -B clean test`. All prior demo regression fixtures now explicitly select demo
mode. New tests use temporary databases only, including real JavaFX entry dialogs,
callout review, offer confirmation, acceptance, restart, concurrent acceptance,
history, overtime restrictions, additive migration, corrupt data, mode separation and
fault-injected transaction rollback. Ignored `target/ui-review` contains rendered UI
snapshots; no test resets or seeds the user's databases.

The exact file manifest for this change is recorded below.

## Historical implementation notes: regular scheduling overtime decisions (Fix #6C)

Scheduling uses complete recorded assignments in the target store-local workweek. For a
current workweek it also uses the EligibilityEngine's conservative checked-hour
projection; later workweeks use scheduled commitments only and never manufacture
verified actual hours. A proposal exceeding the company limit under
`MANAGER_APPROVAL_REQUIRED` opens a separate manager decision after the shift form.
The manager must choose Approve or Deny, enter a reason, and, for approval,
authorize at least the projected excess hours. Cancel saves neither a decision nor
a shift. A denial records only the decision. Approval and shift save occur in one
SQLite transaction after the proposal, policy, staff records and recovery state are
rechecked. A decision belongs to that exact proposed shift and is never reused for
another shift or correction. Existing recovery-specific overtime approvals remain
separate, and later recovery offers still require verified work hours.

The final check recalculates the current-week projection at transaction time. Elapsed
time after the manager opens the dialog can increase the reserved unverified hours.
Approval succeeds only if the explicitly entered allowance covers the fresh minimum;
otherwise the shift and decision are not saved, and the manager must review and
authorize the newly displayed minimum. Newly stale checked hours still block saving.

Scheduling decisions are immutable append-only entries in the version 1 operational
catalog JSON payload. Old catalog payloads without this field load with an empty
decision list. The core recovery schema has since advanced to version 3 for accounts.
Changes to company policy that would leave future scheduled work over the
new threshold are rejected until the schedule is corrected.

The scheduling form styling is scoped to local entry dialogs; existing screen styling
is preserved. Run the current full suite with `mvn -B clean test`.

- `README.md`
- `docs/standalone-local-mode.md`
- `src/main/java/com/shiftrepair/App.java`
- `src/main/java/com/shiftrepair/application/ApplicationContext.java`
- `src/main/java/com/shiftrepair/application/ApplicationService.java`
- `src/main/java/com/shiftrepair/application/DisplayText.java`
- `src/main/java/com/shiftrepair/application/ManualEntry.java`
- `src/main/java/com/shiftrepair/application/OperationalData.java`
- `src/main/java/com/shiftrepair/application/OperationalService.java`
- `src/main/java/com/shiftrepair/application/OperationsSnapshot.java`
- `src/main/java/com/shiftrepair/application/RecoveryOpportunity.java`
- `src/main/java/com/shiftrepair/application/UserInputException.java`
- `src/main/java/com/shiftrepair/controller/BackendScreen.java`
- `src/main/java/com/shiftrepair/controller/EmployeeViewController.java`
- `src/main/java/com/shiftrepair/controller/EmployeesController.java`
- `src/main/java/com/shiftrepair/controller/IncomingShiftOfferController.java`
- `src/main/java/com/shiftrepair/controller/LocalForms.java`
- `src/main/java/com/shiftrepair/controller/RecoveriesController.java`
- `src/main/java/com/shiftrepair/controller/RecoveryDetailController.java`
- `src/main/java/com/shiftrepair/controller/ScheduleController.java`
- `src/main/java/com/shiftrepair/persistence/DemoCatalogStore.java`
- `src/main/java/com/shiftrepair/persistence/OperationalStore.java`
- `src/main/java/com/shiftrepair/persistence/SqliteRecoveryStore.java`
- `src/main/resources/com/shiftrepair/fxml/employee-view-placeholder.fxml`
- `src/main/resources/com/shiftrepair/css/theme-dark.css`
- `src/main/resources/com/shiftrepair/css/theme-light.css`
- `src/main/resources/com/shiftrepair/fxml/employees-placeholder.fxml`
- `src/main/resources/com/shiftrepair/fxml/recoveries-placeholder.fxml`
- `src/main/resources/com/shiftrepair/fxml/recovery-detail.fxml`
- `src/main/resources/com/shiftrepair/fxml/schedule-placeholder.fxml`
- `src/test/java/com/shiftrepair/application/ApplicationServiceTest.java`
- `src/test/java/com/shiftrepair/application/FxApplicationIntegrationTest.java`
- `src/test/java/com/shiftrepair/application/ManualEntryTest.java`
- `src/test/java/com/shiftrepair/application/OperationsIntegrationTest.java`
- `src/test/java/com/shiftrepair/application/StandaloneApplicationTest.java`
