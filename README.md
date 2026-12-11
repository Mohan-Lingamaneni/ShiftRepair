# ShiftRepair

ShiftRepair is a local Windows desktop application for scheduling employees and recovering coverage when someone calls out. Managers maintain the staffing records, review qualified replacements, and send timed offers. Employees sign in to see their own schedule and respond to their own offers.

The application uses Java 23 language and class files, JavaFX 23, Maven, and SQLite. The Windows distribution bundles a JDK 27 runtime and the required libraries.

**Evaluating the project? Start with the [TA evaluation and user guide](docs/USER_GUIDE.md).** It gives first-time setup steps and two separate evaluation paths: an empty Normal Mode workspace and a repeatable synthetic Development Mode walkthrough.

## Run the portable Windows application

1. Extract or copy the **entire** `ShiftRepair` distribution folder to a writable location on a Windows 11 x64 computer.
2. Keep `ShiftRepair.exe`, `app`, and `runtime` together in that folder. The executable alone will not run.
3. Double-click `ShiftRepair.exe`. No separate Java, Maven, or VS Code installation is needed.

The packaged launcher starts **Normal Mode**. On a computer without a previous ShiftRepair workspace, it opens with an empty database and asks you to create the first manager account. **No sample accounts, employee records, schedules, or SQLite databases are included in the portable application.** The portable folder is an application image, not an installer; Windows may ask you to confirm that you trust an unsigned application.

## First-time setup

1. Create the initial manager account with your own username and password. The manager workspace opens immediately; sign in with that account on later launches. There are no default Normal Mode credentials.
2. Open **Schedule → Company hours policy**. Choose the company workweek start, regular-hours threshold, and overtime mode. These are company settings, not legal-compliance defaults.
3. Open **Employees**. Add employees, their employment status, roles, skills, certifications, and dated availability. Qualification fields accept new names; later forms suggest names already saved under the same type.
4. Record **genuinely checked actual hours** for the current workweek when the scheduling or recovery decision needs them. The manager must confirm the source and time of verification. Do not enter zero merely because the hours are unknown.
5. Open **Schedule** to create assigned shifts. Select an active, qualified employee whose availability covers the full shift. Correct a shift there if needed. Scheduling checks conflicts and projected hours; overtime may require a separate, recorded manager decision.
6. Open **Accounts** to create login accounts linked to existing employees. Give each employee their own initial credentials. Accounts can later be disabled, re-enabled, or have passwords reset by a manager.

The Dashboard provides compact setup guidance while the workspace has no employees or shifts.

## Use ShiftRepair

**Managers** can maintain employees, company policy, shifts, and accounts. In Schedule, select an assigned shift that has not started and choose **Report Callout**. The original assignment remains in the record while the shift becomes uncovered. Open the recovery, review current candidates, and explicitly confirm before sending offers. Candidate review alone does not send offers.

Eligibility checks active status, required qualifications and certifications, full-shift availability, schedule conflicts, checked-hour evidence, and overtime policy. Match scoring ranks candidates who pass those checks using workload balance (45%), fairness history (35%), and response history (20%); availability is a mandatory eligibility check, not a score factor. A candidate needing overtime approval remains conditional until the required manager decision is recorded.

Offers are delivered **inside this application** to eligible recipients at the same time. Each broadcast has one persisted response deadline, chosen from the time remaining before the shift. Refreshing or restarting does not extend it. The first valid acceptance assigns the replacement in a SQLite transaction and withdraws competing pending offers. Employees can decline. Managers can also record independently agreed manual coverage or close a recovery as unfilled, with auditable history.

**Employees** sign in to a personal workspace with Overview, My Schedule, Shift Offers, and My Details. They see only their linked employee record, assignments, and offers. An actionable offer shows its exact deadline and a live countdown; Accept and Decline act only on that employee's offer. A reported callout removes the original shift from the caller's current assignments, while managers retain its history.

## Saved data and returning later

Normal Mode stores its SQLite database at `%LOCALAPPDATA%\ShiftRepair\shiftrepair-local.db`. Close and reopen `ShiftRepair.exe` to use the same records and accounts. The database lives outside the portable application folder, so replacing the application folder does not intentionally reset it. Back up the database when the application is closed; keep any associated SQLite files together if copying while it is open. Do not delete the database to troubleshoot a startup problem.

Development sessions are separate under `%LOCALAPPDATA%\ShiftRepair\development` and never populate the Normal Mode database. An existing populated database upgrading to account storage requires the explicit owner-enrollment and backup process shown on screen; it is not treated as a new empty workspace.

## Build and run from source

Use Windows 11 x64, JDK 27, and Maven 3.9 or later. In PowerShell from the project root:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-27'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -B clean test
mvn -Pnormal javafx:run
```

`mvn -Pnormal javafx:run` launches the same persistent Normal Mode as the packaged executable. To build the portable application folder:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\package-windows.ps1
```

The script writes `target\windows distribution\ShiftRepair\ShiftRepair.exe` with adjacent `app` and `runtime` directories. Keep that entire folder when transferring the program.

**Development Mode requires this source project, JDK 27, and Maven; the packaged `ShiftRepair.exe` cannot switch into it.** To create a new, isolated synthetic session, run `mvn -Pdevelopment "-Dshiftrepair.dev.new=true" javafx:run`. To reopen the same selected session, run `mvn -Pdevelopment javafx:run`. Fresh development sessions contain clearly labeled sample data and test accounts; Normal Mode never receives them. Credentials and demonstration steps are in the [TA guide](docs/USER_GUIDE.md). Do not use test credentials for real staffing records.

## Source distribution

The source delivery needs `pom.xml`, `.gitignore`, `src/main`, `src/test`, `scripts`, this README, and relevant `docs` files. The `src/main/resources` tree contains FXML, CSS, and other application resources. Keep the complete portable `ShiftRepair` folder separately if submitting a runnable Windows build.

Exclude personal SQLite databases, saved development workspaces, credentials, local IDE settings such as `.vscode/settings.json`, Maven `target` intermediates other than the intended portable folder, temporary logs, and machine-specific configuration from a future submission ZIP. This README does not create that ZIP.

## Current limits

- ShiftRepair is a **local Windows desktop** application. Authentication protects application operations locally; it is not server-based identity verification or remote multi-device access.
- Offers appear inside the application. SMS, email, push notifications, cloud sync, payroll, time-clock, and external scheduling integrations are not implemented.
- Managers must maintain accurate qualifications, availability, schedules, and checked actual hours. Missing or stale hours can block recovery offers. Verified actual hours and future scheduled hours are distinct records.
- An overnight shift may span local dates, but scheduling across a company workweek boundary remains restricted. Future-week shift planning is supported within that boundary; future-week recovery offers still require valid target-week checked-hour evidence.
- Some server-side form rejections appear after a dialog closes, so a manager may need to reopen the form with corrected information.
- The Windows application is an unsigned portable folder rather than an installer. It has not been independently verified on a separate clean Windows computer.

See [docs/standalone-local-mode.md](docs/standalone-local-mode.md) for more detail on work-hour safeguards and local operation.
