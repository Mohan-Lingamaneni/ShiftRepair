# Local authentication and workspaces (Phases B and C)

SQLite schema v3 stores accounts and password credentials. Normal and Development Mode now open a JavaFX sign-in screen. A manager opens the existing management screens and an employee opens a personal workspace scoped to the linked employee record. Passwords are checked on a background queue so the interface stays responsive.

## New normal workspace

Opening a new normal database creates an empty operational catalog and schema v3. The app displays **Create manager account** only while there are no accounts, employees, shifts, or recoveries. Concurrent initial-manager requests serialize through SQLite; only one succeeds. No default manager credentials are created. Sign in to configure company hours, employees, availability, and shifts.

## Existing populated normal workspace

The v2-to-v3 migration adds an empty `accounts` table and leaves staffing and recovery records untouched. A populated workspace with no accounts displays **Enroll workspace owner**, never unrestricted initial-manager setup. Choose a new backup file, enter the exact phrase `ENROLL EXISTING WORKSPACE`, and create the manager credentials. The operation creates and verifies an SQLite backup before the single-use enrollment transaction. A failed or cancelled enrollment does not install credentials. Possession of the local database cannot prove ownership the way a central service can; this is a local owner procedure, not remote identity verification.

After enrollment, the manager signs in and can create employee logins from **Accounts**. Existing staffing identities are linked to account records; they are not duplicated. Existing recovery and offer history stays in place.

## Development workspaces

Only newly allocated development workspaces receive synthetic accounts. The manager username is `dev-manager` and password is `Development-Manager-Only!`. Each fixture employee uses username `dev-` followed by the employee record ID (for example, `dev-r1-sarah`) and password `Development-Employee-Only!`. These are deliberately synthetic local test credentials; they are never inserted into normal mode. Each account receives an independent random salt and password hash. Existing development workspaces are never reseeded; they require deliberate legacy owner enrollment and subsequent manager provisioning if authentication is desired. Presentation Mode uses the current Development session and hides the New Test Session control.

## Service boundary and limitations

`AuthService` issues immutable in-memory sessions. Manager screens use a session-bound application service; employee screens use employee-scoped reads and offer responses. Each operation checks the account, including disabled state and credential changes. Logout invalidates the session. New manager callouts, recoveries, hours attestations, and scheduling overtime decisions record the account ID. Historical records are not rewritten. Password resets and disablement invalidate active sessions, including sessions in another application process when they next access the account. Legacy operational calls are rejected once accounts exist in Normal Mode. The explicit synthetic demo mode remains for historical testing and does not constitute secure authentication. Direct code or database modification by someone who controls the local installation remains outside the protection of this local UI gate; there is no remote identity provider or external timekeeping integration.
