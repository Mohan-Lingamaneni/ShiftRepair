# ShiftRepair: TA evaluation guide

ShiftRepair has two evaluation paths. **Path 1: packaged Normal Mode** is a persistent, initially empty local staffing workspace. **Path 2: Development Mode from source** creates an isolated workspace with synthetic records and test accounts. Both use the same authenticated operational services. The portable executable cannot switch to Development Mode. Neither mode sends remote notifications or records clock-in/out time.

## Before Scheduling or Sending Offers — Required Setup

Set the company workweek policy, add employees with the qualifications and dated availability their shifts need, and keep **planned scheduled hours** separate from **checked actual hours already worked**. When current-week decisions require checked hours, a manager must check reliable records, enter the true total and the time verified through, and select the form's confirmation checkbox. Unknown hours are not zero. Evidence becomes stale after two hours; reopening ShiftRepair does not renew it. These restrictions are intentional safeguards, not application errors.

Future-workweek **shift planning** can use projected scheduled hours without claiming that future actual hours are verified. **Recovery offers** require valid checked-hour evidence for the *target shift's* company workweek, plus qualifications, full-shift availability, no conflicts, and compliance with overtime policy. A callout can still be recorded for follow-up when target-week evidence is unavailable. Once that week is current, verify real hours, return to the same recovery, review candidates, and explicitly confirm offers. Never enter invented hours or attest to a check that did not happen.

Our manual QA showed the distinction with a Saturday-start workweek: Daniel's **December 7, 2026** shift was rejected while in the current workweek because checked actual hours were missing. After his availability was updated, his **December 14** shift could be planned in a future workweek using projected hours. Its callout was recorded, but offers waited because the target workweek had not begun and its actual hours were not yet verifiable. These are **historical examples**, not dates for the TA to enter. Use future dates based on the day of evaluation.

## Path 1 — Packaged Normal Mode: run and set up

On Windows 11 x64, extract the complete portable `ShiftRepair` folder and open `ShiftRepair.exe`. Keep its `app` and `runtime` folders beside the executable. This starts **Normal Mode**, saves its data at `%LOCALAPPDATA%\ShiftRepair\shiftrepair-local.db`, and needs no separate Java installation. A fresh installation contains no sample accounts, employees, shifts, or SQLite database. Close and reopen the app to verify persistence. Do not delete saved data to resolve startup errors.

From source, use JDK 27 and Maven in PowerShell at the repository root:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-27'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -Pnormal javafx:run
```

## Normal Mode: start from an empty workspace

1. On first launch, enter your name, a unique username, and a password of at least 12 characters on **Create manager account**. Confirm the password and choose **Create manager**. There are no default Normal Mode credentials. Sign in as that manager on later launches.
2. In **Schedule**, configure **Company hours policy**: workweek start day, regular-hours threshold, and overtime mode. These settings govern later schedule and recovery decisions.
3. In **Employees**, choose **Add employee** and create active employees. Add each person's roles, skills, any required certifications, and dated availability covering intended shifts. For example, a Cashier shift can require `ROLE:Cashier` and `SKILL:Register`; a candidate must hold both. These are example names, not a fixed list. Qualification names are editable; once saved, names appear as suggestions under their own type. Select a record and use **Edit employee / availability** for corrections. To test replacement coverage, create at least two suitably qualified employees with availability covering the same future shift.
4. In **Accounts**, select an active employee row and choose **Create employee login**. Enter a unique username, an initial password of at least 12 characters, and confirmation; choose **Create login**. Repeat for each employee who should receive offers. This links an account to the existing staffing record. For access-control evaluation, select an account and try **Reset password**, **Disable access**, then **Enable access**. Confirm disable/enable when prompted. Resetting a password invalidates that account's existing sessions. Employees cannot see or respond to another employee's offers.
5. In **Employees**, select an employee and choose **Update employee work hours** for the current company workweek only when you have genuinely verified the record. Enter **Hours already worked this week**, set **Verified through** to the actual verification date and time, select **I confirm these hours were checked against reliable records**, then choose **Record checked hours**. Include all work since the workweek began. Unknown hours are not zero. Checks become stale after two hours and are not refreshed by reopening the app.
6. In **Schedule**, choose **Schedule shift**. Select an active, qualified employee, enter a location such as `Main Store`, choose dates and times *after the time you are evaluating*, and enter required qualifications. Ensure full-shift availability, no overlapping assignment, and valid workweek boundaries. A new workspace has no location in its filter until a shift at that location is saved. To fix a permitted existing shift, select it and choose **Correct selected shift**. Future-week scheduling can use projected scheduled hours without inventing future actual hours; current-week scheduling may need fresh checked hours. If **Schedule overtime decision** opens, review the projections, select a decision, and enter a sufficient authorized additional-hours allowance and reason when approving. This scheduling decision does not approve later recovery overtime.
7. Sign out, sign in as the scheduled employee, and check **Overview**, **My Schedule**, and **My Details** for that employee's own records. Sign back in as manager. Select an assigned shift that has **not started** in **Schedule**, choose **Report Callout**, enter a reason, and choose **Confirm callout**. Open **Recoveries**, select the request, choose **View recovery**, and then **Review candidates**. Inspect reasons for missing qualifications, availability, conflicts, stale or missing hours, and overtime. Ineligible employees are excluded. Previewing sends nothing; **Cancel** closes the dialog without offers. A callout with no eligible recipients can still be recorded for follow-up. After target-week hours are genuinely verified, reopen the same recovery and review candidates again. Scores are provisional decision support: 45% workload, 35% fairness history, and 20% response history among candidates who pass eligibility; availability is mandatory but has no scoring weight. A score never overrides an approval requirement.
8. If fully eligible recipients exist, choose **Send offers** in the manager's review dialog. This sends simultaneous **in-app** offers, each independently actionable, with one stored deadline for that broadcast; there is no SMS or push delivery. Sign out and sign in as a recipient. In **Shift Offers**, open the pending offer to see its exact deadline and countdown. Choose **Accept shift** and confirm, or choose **Decline**, before the deadline. Another recipient can see only their own offer. The first valid acceptance saves the assignment and withdraws competing pending offers; a decline leaves other pending offers available. Sign back in as manager to inspect the updated **Schedule**, **Dashboard**, and **Recovery Detail**. An expired offer cannot be accepted or extended by refresh or restart.

Recovery eligibility requires checked actual-hour evidence for the **shift's workweek**, even if future-week planning allowed the shift to be scheduled. If that week has not begun, the callout can be saved but offers wait. When the target week is current, a manager must verify real hours, then review candidates again and explicitly confirm. Missing or stale hours are separate from a qualification or availability failure. Overtime approval for recovery is separate from scheduling overtime approval. An employee needing recovery overtime approval receives no offer until the manager makes the required decision.

If all offers are declined or expire, **Recovery Detail** retains their history. The manager can review newly eligible candidates, record genuinely agreed manual coverage after validation, or close the recovery as unfilled. These actions do not invent an accepted offer.

### Additional manager outcomes and controls

1. **Recovery overtime approval:** In **Recovery Detail**, select a candidate under **Pending manager approval**, then choose **Review overtime approval**. Review the required additional hours, select an approval or denial decision, enter the authorized additional-hours allowance when approving, and give a reason. The decision is specific to this employee and shift. An approval alone sends no offer: choose **Review candidates** again and explicitly **Send offers** to any newly eligible employee who has not already received an offer. Scheduling overtime approval is separate from this recovery decision.
2. **Record manual coverage:** Select a **fully eligible** candidate in the candidate table first. **Record manual coverage** is disabled if no candidate is selected, the candidate is not fully eligible, the recovery is no longer active, or the shift has started. Pending offers alone do **not** disable it. Use this only after the employee genuinely agrees to cover the shift **outside the app**. In the dialog, describe how that agreement was confirmed and choose **Record coverage**. The service checks eligibility and overtime again, saves a manager-assigned outcome, and withdraws pending offers in the same transaction. It does not fabricate an accepted offer. Our manual QA opened this dialog but did **not** save an assignment; save and withdrawal are covered by automated tests.
3. **Close as unfilled:** If coverage cannot be arranged, choose **Close as unfilled** in **Recovery Detail**, enter a reason, and confirm. The shift remains uncovered; pending offers are withdrawn and the callout, earlier offers, declines, and other history remain recorded. This state does not mean covered.
4. **Cancel recovery:** If a recovery is no longer needed, choose **Cancel recovery** in **Recovery Detail** and confirm. Pending offers are withdrawn and cancellation remains in history. Cancellation is distinct from closing an uncovered shift as unfilled.

The manager **Dashboard** shows the selected date and location, shift totals, active recovery needs, schedule preview, and recent activity. **Recoveries** lists coverage requests; **Recovery Detail** shows candidates, approvals, offers, and history. Employees use **Overview**, **My Schedule**, **Shift Offers**, and **My Details** for their own records. Employee accounts cannot change company policy, approve overtime, schedule shifts, access manager screens, or answer another employee's offer.

Close and reopen `ShiftRepair.exe`, sign in again, and check that accounts, employee records, shifts, recoveries, offers, assignments, and history remain. The Normal Mode database lives outside the portable application folder. Back it up while the application is closed. If you have no reliable current-week worked-hours evidence, evaluate the intentional safety block in Normal Mode and use the synthetic path below for a complete offer sequence.

## Path 2 — Development Mode from source: synthetic walkthrough

Development Mode is **source-only**; the portable executable starts Normal Mode and cannot switch to Development Mode. Use the source project on Windows 11 x64 with JDK 27 and Maven 3.9 or later. In PowerShell at the project root, set `JAVA_HOME` to your installed JDK 27 and create a fresh isolated synthetic session:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-27'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -Pdevelopment "-Dshiftrepair.dev.new=true" javafx:run
```

This creates a new database under `%LOCALAPPDATA%\ShiftRepair\development` without replacing older sessions or the Normal Mode database. To reopen the **same selected** development session without creating a new one, run:

```powershell
mvn -Pdevelopment javafx:run
```

Fresh sessions contain eleven synthetic employees, schedules, and synthetic checked-hour records. Those records are valid only as local demonstration data, not evidence for real staff.

Fresh-session test credentials are:

| View | Username | Password |
| --- | --- | --- |
| Manager | `dev-manager` | `Development-Manager-Only!` |
| Employee | `dev-` followed by employee ID, such as `dev-r1-jordan` or `dev-r1-avery` | `Development-Employee-Only!` |

Use these credentials only with a **new** development session. Existing older sessions are not reseeded with accounts. The fixture and seeding are defined in `DevelopmentFixture` and `AccountStore`; see [authentication-backend.md](authentication-backend.md).

For a complete demonstration:

1. Sign in as `dev-manager`, open **Schedule**, and select Sarah Martinez's future assigned Cashier shift at Main Store. Its date is generated when the session is created; use the date shown in the application. Choose **Report Callout**, enter a clearly synthetic reason, and choose **Confirm callout**.
2. In **Recoveries**, open that recovery and choose **Review candidates**. In a fresh fixture, Jordan Lee and Avery Thompson are fully eligible; Marcus Johnson needs overtime approval. Choose **Send offers** to broadcast simultaneously to the fully eligible recipients.
3. Log out and sign in as `dev-r1-jordan` or `dev-r1-avery`. Open **Shift Offers** and accept or decline before the displayed deadline. Sign back in as manager to inspect coverage, the replacement in **Schedule**, recent **Dashboard** activity, and withdrawal of competing pending offers after acceptance.
4. For an **all-declined** result, use a separate new session, send Sarah's offers, sign in as each recipient in turn, and choose **Decline**. Return as manager to inspect the uncovered shift and saved offer history. For an **overtime** example, in a separate session select Marcus Johnson under **Pending manager approval**, record a sufficient explicit approval with a reason, then **Review candidates** again and confirm any new offer. The approval alone sends nothing.
5. Use other future sample shifts or separate new sessions to test **Record manual coverage** controls, **Close as unfilled**, and **Cancel recovery**. For manual coverage, select a fully eligible candidate and record only an independently confirmed agreement; our manual QA did not save one. For close-unfilled, enter a reason; for cancellation, confirm the warning. Check that each outcome remains in Recovery Detail history.
6. Close and reopen the **same** Development Mode session to check persistence. To repeat from a fresh state later, run the new-session command again. Older sessions remain saved.

Run this walkthrough soon after creating the session: synthetic checked-hour snapshots also expire after two hours. Restarting never refreshes them or moves the shifts. For another prompt demonstration, create another isolated session with `-Dshiftrepair.dev.new=true`; older sessions remain intact. The offer response window depends on time until the shift and the displayed persisted deadline is authoritative.

## If a candidate cannot receive an offer

- **No locations appear:** This is expected in an empty workspace. Enter a location when creating the first shift; it then appears in location filters.
- **Qualification suggestions are empty:** Type a new Role, Skill, or Certification name. It is saved under that type and suggested on later forms; the types remain distinct.
- **Future workweek:** Save the callout, wait until its workweek begins, record genuinely verified target-week hours in Employees, then review candidates and confirm offers. A future-week schedule alone is not verified actual work.
- **Current workweek, missing hours:** Check and record actual hours for that same workweek, then review again. Do not enter zero when the total is unknown.
- **Stale hours:** Check and record current evidence; merely reopening the app does not extend freshness.
- **Missing role, skill, certification, availability, or a shift conflict:** Correct the underlying staffing information only if the real facts support it. Candidate review will then show the new result.
- **Overtime approval required:** Select the candidate under **Pending manager approval**, review the requested allowance, and record an explicit recovery decision. Then review candidates and confirm any new offers. An approved scheduling decision does not approve a recovery offer.
- **Record manual coverage is disabled:** Select a fully eligible candidate in **Recovery Detail**. The recovery must be active and the shift must not have started. Pending offers alone do not block a separately agreed manual assignment.
- **Offer expired or shift started:** The saved deadline is not extended by refresh or restart. Choose another valid future shift or a new isolated Development session for a new demonstration.
- **Employee cannot see an offer or manager controls:** Confirm that the manager explicitly sent an offer to that employee and that the employee signed in with the account linked to their own record. Employee accounts cannot access manager actions or other employees' offers.
- **An older workspace reopens:** This is expected. Normal Mode always uses its saved local database; Development Mode without `-Dshiftrepair.dev.new=true` reopens the selected saved session.

Normal Mode remains an authenticated **local** application. It has no remote identity provider, SMS/email/push delivery, cloud sync, payroll, or time clock. An overnight shift can cross dates, but creating one across a configured company workweek boundary is restricted. The portable Windows build is unsigned. Our manual QA verified deadline/countdown display; offer expiration is covered by automated tests, not by waiting for an offer to expire manually. The full callout-to-acceptance sequence was manually verified in Development Mode, not end to end in Normal Mode.
