# ShiftRepair

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="showcase/assets/hero-dark.svg">
  <img src="showcase/assets/hero-light.svg" alt="A shift falls through. Coverage follows.">
</picture>

Recover shift coverage after a callout. Managers review eligible replacements and send timed offers. Employees sign in to see their shifts and respond inside the app.

**[Download for Windows](https://github.com/Mohan-Lingamaneni/ShiftRepair/releases/download/v1.0.0/ShiftRepair-v1.0.0-windows-x64.zip)** · **[Live product showcase](https://mohan-lingamaneni.github.io/ShiftRepair/)** · [Releases](https://github.com/Mohan-Lingamaneni/ShiftRepair/releases)

[Product tour](#product-tour) · [How it works](#how-it-works) · [Engineering](#engineering) · [Getting started](#getting-started)

**Windows 11 x64** · **JavaFX 23** · **SQLite** · **662 tests passed** in the verified final regression run

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="showcase/assets/recovery-pending-dark.jpg">
  <img src="showcase/assets/dashboard-light.jpg" alt="ShiftRepair manager workspace showing recovery activity and shift coverage using sample data">
</picture>

*Development Mode captures. In dark mode, Recovery Detail shows candidates and pending offers. In light mode, the Dashboard shows completed recovery activity alongside the schedule.*

## Product tour

| Staffing records | Candidate review |
| --- | --- |
| [![Employee directory with qualifications and availability](showcase/assets/employees.jpg)](showcase/assets/employees.jpg) | [![Candidate review with eligibility and overtime approval groups](showcase/assets/candidate-review.jpg)](showcase/assets/candidate-review.jpg) |
| See an employee’s qualifications, declared availability, and work-hour evidence alongside the roster. | Review who qualifies and who needs overtime approval before confirming a broadcast. |

| Employee response | Confirmed coverage |
| --- | --- |
| [![Employee offer with deadline and response controls](showcase/assets/employee-offer-dark.jpg)](showcase/assets/employee-offer-dark.jpg) | [![Recovery detail showing a covered shift](showcase/assets/recovery-covered.jpg)](showcase/assets/recovery-covered.jpg) |
| The employee sees their own offer, the response deadline, and the available actions. | The accepted offer assigns the replacement, and the recovery record preserves the outcome. |

[See the manager’s view while simultaneous offers are pending](showcase/assets/recovery-pending-dark.jpg).

## How it works

![Callout, eligibility checks, candidate ranking, simultaneous offers, first valid acceptance, confirmed coverage](showcase/assets/recovery-workflow.svg)

To receive an offer, a candidate must be active, meet the shift’s qualifications, be available for the full shift, have no scheduling conflict, and satisfy work-hour and overtime checks. A manager explicitly confirms the broadcast.

| Scoring factor | Weight |
| --- | ---: |
| Workload | 45% |
| Fairness | 35% |
| Response history | 20% |

Scoring helps the manager review candidates. Eligible recipients can receive offers simultaneously, and the first valid acceptance determines who covers the shift.

## Engineering

- **Desktop and persistence.** Java 23 target, JavaFX 23, and SQLite. Accounts and recovery history use relational tables. Live staffing and scheduling records use a JSON-backed operational catalog.
- **Authorization.** Manager and employee operations use authenticated sessions. Employees can see and respond to their own offers.
- **Assignments.** Acceptance records the winning assignment and withdraws competing pending offers in one SQLite transaction. Managers can also record independently agreed coverage or close a recovery as unfilled.
- **Staffing controls.** Verified actual hours are separate from projected scheduled hours. Overtime policy is configurable. Offer deadlines reflect the time until the shift and remain fixed once saved.
- **Workspace modes.** Normal Mode uses a persistent local workspace. Development Mode uses separate databases and synthetic demo accounts. Offers are delivered inside the local application.

<details>
<summary>Class diagram</summary>

[![ShiftRepair class diagram](showcase/assets/class-diagram.svg)](showcase/assets/class-diagram.svg)

</details>

<details>
<summary>SQLite entity relationship diagram and constraints</summary>

[![ShiftRepair entity relationship diagram](showcase/assets/erd.svg)](showcase/assets/erd.svg)

[Read the D1–D4 constraint reference](showcase/assets/erd-constraints.pdf).

</details>

### Testing

The verified final regression run on JDK 27 completed with **662 passed, 0 failures, 0 errors, and 0 skipped**. The portable build also passed an isolated Normal Mode first-launch and account persistence check.

## Getting started

### Portable Windows application

[Download the portable build](https://github.com/Mohan-Lingamaneni/ShiftRepair/releases/tag/v1.0.0) for Windows 11 x64 and extract the entire ZIP. Keep `ShiftRepair.exe`, `app/`, and `runtime/` together. The unsigned executable uses its bundled Java 27 runtime and requires no separate Java, Maven, or IDE installation. Source build instructions follow below.

On a fresh computer, Normal Mode opens an empty workspace and prompts you to create the first manager account. Records persist under `%LOCALAPPDATA%\ShiftRepair\shiftrepair-local.db`. The [user guide](docs/USER_GUIDE.md) covers company policy, employees and accounts, schedules, and a recovery walkthrough.

### Build from source

Install JDK 27 and Maven 3.9 or later, then run from the project root in PowerShell.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-27'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -B clean test
mvn -Pnormal javafx:run
```

To build the portable distribution, run:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\package-windows.ps1
```

The resulting app folder is `target\windows distribution\ShiftRepair`.

### Optional Development Mode

Start a fresh synthetic session with `mvn -Pdevelopment "-Dshiftrepair.dev.new=true" javafx:run`. Run `mvn -Pdevelopment javafx:run` to reopen the current development session. See the [user guide](docs/USER_GUIDE.md) for demo sign-in instructions and [standalone operation notes](docs/standalone-local-mode.md) for storage and policy details.

## Team

Mohana Sai Lingamaneni · Aashka Kasubaga · Gian Amador · Nabil Ahmed
