package com.shiftrepair.application;

import com.shiftrepair.model.*;
import com.shiftrepair.persistence.AccountStore;
import com.shiftrepair.persistence.SqliteRecoveryStore;
import com.shiftrepair.service.RecoveryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class AuthServiceTest {
    @TempDir Path directory;
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-23T15:00:00Z"), ZoneOffset.UTC);
    private static char[] password() { return "Long-Private-Passphrase!".toCharArray(); }
    private Path database() { return directory.resolve("accounts.db"); }
    private AuthService empty() { new ApplicationService(database(), clock); return new AuthService(database(), clock); }

    @Test void passwordsAreSaltedAndNeverStoredAsPlaintext() {
        var hasher = new PasswordHasher();
        var first = hasher.hash(password()); var second = hasher.hash(password());
        assertFalse(Arrays.equals(first.salt(), second.salt()));
        assertFalse(Arrays.equals(first.hash(), second.hash()));
        assertTrue(hasher.verify(password(), first));
        assertFalse(hasher.verify("Different-Password!".toCharArray(), first));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHasher(1000));
    }

    @Test void initialManagerIsAtomicAndCredentialsPersist() throws Exception {
        empty();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> new AuthService(database(), clock).createInitialManager("OwnerA", "First Owner", password()));
            var b = pool.submit(() -> new AuthService(database(), clock).createInitialManager("OwnerB", "Second Owner", password()));
            int succeeded = 0;
            for (var task : List.of(a, b)) try { task.get(); succeeded++; } catch (ExecutionException expected) { assertInstanceOf(SecurityException.class, expected.getCause()); }
            assertEquals(1, succeeded);
        }
        var restarted = new AuthService(database(), clock);
        assertEquals(AccountStore.Initialization.ALREADY_INITIALIZED, restarted.initialization());
        assertTrue(restarted.login("OWNERa", password()).isPresent() || restarted.login("OWNERb", password()).isPresent());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database());
             var s = c.createStatement(); var r = s.executeQuery("SELECT count(*),min(password_iterations),min(length(password_salt)) FROM accounts")) {
            assertTrue(r.next()); assertEquals(1, r.getInt(1)); assertTrue(r.getInt(2) >= 600000); assertTrue(r.getInt(3) >= 16);
        }
    }

    @Test void managerProvisioningAndEmployeeSessionAreSeparated() {
        var auth = empty();
        var manager = auth.createInitialManager("manager", "Manager", password());
        var employee = new Employee("worker", "Worker", Employee.EmploymentStatus.ACTIVE,
                Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Cashier"), Optional.empty())),
                new Availability(List.of()));
        auth.manager(manager).saveEmployee(employee, null);
        var login = auth.manager(manager).createEmployeeAccount("worker", "Worker", employee.id(), password());
        assertThrows(RuntimeException.class, () -> auth.manager(manager).createEmployeeAccount("other", "Other", employee.id(), password()));
        assertThrows(RuntimeException.class, () -> auth.manager(manager).createManagerAccount("WORKER", "Duplicate", password()));
        var worker = auth.login("worker", password()).orElseThrow();
        assertEquals(employee, auth.employee(worker).profile());
        assertTrue(auth.employee(worker).checkedHours().isEmpty());
        assertThrows(SecurityException.class, () -> auth.manager(worker));
        assertThrows(SecurityException.class, () -> auth.employee(manager));
        auth.logout(worker);
        assertThrows(SecurityException.class, () -> auth.employee(worker).profile());
        auth.manager(manager).setDisabled(login.id(), true);
        assertTrue(auth.login("worker", password()).isEmpty());
        auth.manager(manager).setDisabled(login.id(), false);
        assertTrue(auth.login("worker", password()).isPresent());
        var otherProcess = new AuthService(database(), clock);
        var olderSession = otherProcess.login("worker", password()).orElseThrow();
        auth.manager(manager).resetPassword(login.id(), "Another-Long-Password!".toCharArray());
        assertThrows(SecurityException.class, () -> otherProcess.employee(olderSession).profile());
        assertTrue(auth.login("worker", password()).isEmpty());
        assertTrue(auth.login("worker", "Another-Long-Password!".toCharArray()).isPresent());
        assertThrows(IllegalArgumentException.class, () -> auth.manager(manager).setDisabled(manager.accountId(), true));
    }

    @Test void failedAttemptsExpireWithoutPermanentlyLockingSoleManager() {
        var auth = empty(); auth.createInitialManager("manager", "Manager", password());
        for (int i = 0; i < 5; i++) assertTrue(auth.login("manager", "Incorrect-Passphrase!".toCharArray()).isEmpty());
        assertTrue(auth.login("manager", password()).isEmpty());
        var later = new AuthService(database(), Clock.offset(clock, Duration.ofMinutes(16)));
        assertTrue(later.login("manager", password()).isPresent());
    }

    @Test void legacyEnrollmentRequiresConfirmationAndBackup() throws Exception {
        var old = new ApplicationService(database(), clock);
        var employee = new Employee("existing", "Existing Employee", Employee.EmploymentStatus.ACTIVE,
                Set.of(new EmployeeQualification(new Qualification(Qualification.Type.ROLE, "Cashier"), Optional.empty())),
                new Availability(List.of()));
        old.local().saveEmployee(employee, null);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("DROP TABLE accounts"); s.execute("PRAGMA user_version=2");
        }
        var auth = new AuthService(database(), clock);
        assertEquals(AccountStore.Initialization.LEGACY_POPULATED, auth.initialization());
        assertThrows(SecurityException.class, () -> auth.createInitialManager("owner", "Owner", password()));
        Path backup = directory.resolve("legacy-backup.db");
        assertThrows(SecurityException.class, () -> auth.enrollLegacyOwner("owner", "Owner", password(), backup, "no"));
        assertFalse(Files.exists(backup));
        var owner = auth.enrollLegacyOwner("owner", "Owner", password(), backup, "ENROLL EXISTING WORKSPACE");
        assertEquals(AccountStore.Role.MANAGER, owner.role());
        assertTrue(Files.isRegularFile(backup));
        assertEquals(employee, auth.manager(owner).records().employees().getFirst());
        assertThrows(SecurityException.class, () -> new ApplicationService(database(), clock).local().records());
        assertThrows(SecurityException.class, () -> auth.enrollLegacyOwner("second", "Second", password(), directory.resolve("other.db"), "ENROLL EXISTING WORKSPACE"));
    }

    @Test void failedV2ToV3MigrationRollsBackAndRetries() throws Exception {
        new SqliteRecoveryStore(database());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            s.execute("DROP TABLE accounts"); s.execute("PRAGMA user_version=2");
            s.execute("CREATE TABLE accounts(blocker TEXT)");
        }
        assertThrows(RuntimeException.class, () -> new SqliteRecoveryStore(database()));
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement()) {
            try (var r = s.executeQuery("PRAGMA user_version")) { assertTrue(r.next()); assertEquals(2, r.getInt(1)); }
            s.execute("DROP TABLE accounts");
        }
        new SqliteRecoveryStore(database());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = c.createStatement(); var r = s.executeQuery("PRAGMA user_version")) {
            assertTrue(r.next()); assertEquals(3, r.getInt(1));
        }
    }

    @Test void developmentAccountsCannotReadOrAnswerAnotherEmployeesOffer() throws Exception {
        Path workspace = directory.resolve("development");
        var opened = DevelopmentWorkspace.open(workspace, clock, false);
        var auth = AuthService.development(opened.database(), clock);
        var manager = auth.login("dev-manager", "Development-Manager-Only!".toCharArray()).orElseThrow();
        var jordan = auth.login("dev-r1-jordan", "Development-Employee-Only!".toCharArray()).orElseThrow();
        var noah = auth.login("dev-r1-noah", "Development-Employee-Only!".toCharArray()).orElseThrow();
        assertEquals("r1-jordan", jordan.employeeId().orElseThrow());
        var shift = auth.manager(manager).records().shifts().stream()
                .filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        var callout = auth.manager(manager).reportCallout(shift, "Synthetic absence");
        assertEquals(manager.accountId(), callout.managerId());
        var created = auth.manager(manager).createRecovery(shift.id());
        assertEquals(manager.accountId(), created.recovery().orElseThrow().recovery().requestedById());
        var offer = created.recovery().orElseThrow().offers().stream()
                .filter(o -> o.employeeId().equals("r1-jordan")).findFirst().orElseThrow();
        assertTrue(auth.employee(jordan).snapshot().offers().stream().anyMatch(o -> o.id().equals(offer.id())));
        assertTrue(auth.employee(noah).snapshot().offers().stream().noneMatch(o -> o.id().equals(offer.id())));
        assertEquals(RecoveryService.Code.NOT_OFFERED, auth.employee(noah).respond(offer.id(), true).code());
        assertEquals(RecoveryService.Code.ACCEPTED, auth.employee(jordan).respond(offer.id(), true).code());
        // Model a saved v2 workspace with real assignment history on a private copy.
        var before = opened.service().manager().recoveries();
        Path legacy = directory.resolve("historical-v2.db");
        Files.copy(opened.database(), legacy);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + legacy); var s = c.createStatement()) {
            s.execute("DROP TABLE accounts"); s.execute("PRAGMA user_version=2");
        }
        var migrated = AuthService.development(legacy, clock);
        assertEquals(AccountStore.Initialization.LEGACY_POPULATED, migrated.initialization());
        assertEquals(before, ApplicationService.development(legacy, clock).manager().recoveries());
    }

    @Test void reportedCalloutRemovesOnlyActiveAssignmentAndPreservesHistoricalShift() throws Exception {
        var opened = DevelopmentWorkspace.open(directory.resolve("sarah-callout"), clock, false);
        var auth = AuthService.development(opened.database(), clock);
        var manager = auth.login("dev-manager", "Development-Manager-Only!".toCharArray()).orElseThrow();
        var sarah = auth.login("dev-r1-sarah", "Development-Employee-Only!".toCharArray()).orElseThrow();
        var original = auth.manager(manager).records().shifts().stream()
                .filter(s -> s.id().equals("r1-shift-sarah")).findFirst().orElseThrow();
        assertTrue(auth.employee(sarah).snapshot().assignments().stream().anyMatch(s -> s.id().equals(original.id())));

        auth.manager(manager).reportCallout(original, "Synthetic absence");
        assertTrue(auth.employee(sarah).snapshot().assignments().stream().noneMatch(s -> s.id().equals(original.id())));
        assertTrue(auth.manager(manager).records().shifts().stream().anyMatch(s -> s.equals(original)));
        assertTrue(auth.manager(manager).records().callouts().stream()
                .anyMatch(c -> c.originalShift().equals(original)));

        var reopened = AuthService.development(opened.database(), clock);
        var sarahAgain = reopened.login("dev-r1-sarah", "Development-Employee-Only!".toCharArray()).orElseThrow();
        assertTrue(reopened.employee(sarahAgain).snapshot().assignments().stream()
                .noneMatch(s -> s.id().equals(original.id())));
    }
}
