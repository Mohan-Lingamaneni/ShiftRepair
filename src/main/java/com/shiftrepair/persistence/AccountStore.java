package com.shiftrepair.persistence;

import com.shiftrepair.application.OperationalData;
import com.shiftrepair.application.PasswordHasher;
import com.shiftrepair.model.Employee;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Transactional account storage in the same v3 database as staffing and recoveries. */
public final class AccountStore {
    public enum Role { MANAGER, EMPLOYEE }
    public record Account(String id, String username, String displayName, Role role, Optional<String> employeeId,
                          boolean disabled, PasswordHasher.Credential credential, Instant createdAt, Instant updatedAt) { }
    public record AccountSummary(String id, String username, String displayName, Role role,
                                 Optional<String> employeeId, boolean disabled) { }
    public enum Initialization { EMPTY_NORMAL, LEGACY_POPULATED, ALREADY_INITIALIZED }
    private final Path database;
    private final SqliteRecoveryStore core;
    private final JsonCodec json = new JsonCodec();
    private final Clock clock;

    public AccountStore(Path database, Clock clock) {
        this.database = Objects.requireNonNull(database).toAbsolutePath().normalize();
        this.core = new SqliteRecoveryStore(database);
        this.clock = Objects.requireNonNull(clock);
    }
    public static String normalize(String username) {
        if (username == null) throw new IllegalArgumentException("Enter a username");
        String normalized = username.strip().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9][a-z0-9._-]{2,63}"))
            throw new IllegalArgumentException("Username must be 3–64 letters, digits, dots, dashes or underscores");
        return normalized;
    }
    public Initialization initialization() { return transaction(this::initializationOn); }
    public boolean hasAccounts() { return transaction(c -> count(c, "SELECT count(*) FROM accounts") != 0); }
    private Initialization initializationOn(Connection c) {
        if (count(c, "SELECT count(*) FROM accounts") != 0) return Initialization.ALREADY_INITIALIZED;
        OperationalData data = operationalData(c);
        boolean empty = data.equals(OperationalData.empty()) && count(c, "SELECT count(*) FROM recoveries") == 0;
        return empty ? Initialization.EMPTY_NORMAL : Initialization.LEGACY_POPULATED;
    }
    public Account createInitialManager(String username, String name, PasswordHasher.Credential credential) {
        return transaction(c -> {
            if (initializationOn(c) != Initialization.EMPTY_NORMAL)
                throw new SecurityException("Initial manager setup is available only for a new empty workspace");
            return insert(c, username, name, Role.MANAGER, null, credential);
        });
    }
    /** Only an exclusively allocated, fully seeded development workspace may use fixed synthetic credentials. */
    public void seedDevelopmentAccounts(PasswordHasher hasher) {
        transaction(c -> {
            if (count(c, "SELECT count(*) FROM development_workspace") != 1 || count(c, "SELECT count(*) FROM accounts") != 0)
                throw new SecurityException("Synthetic accounts require a fresh development workspace");
            var employees = operationalData(c).employees();
            if (employees.isEmpty()) throw new IllegalStateException("Seed staffing records before accounts");
            insert(c, "dev-manager", "Development Manager", Role.MANAGER, null,
                    hasher.hash("Development-Manager-Only!".toCharArray()));
            for (Employee employee : employees) {
                insert(c, "dev-" + employee.id(), employee.name(), Role.EMPLOYEE, employee.id(),
                        hasher.hash("Development-Employee-Only!".toCharArray()));
            }
            return null;
        });
    }
    /** Caller must explicitly confirm and provide a new path for an SQLite-consistent backup. */
    public Account enrollLegacyOwner(String username, String name, PasswordHasher.Credential credential,
                                     Path backup, String confirmation) {
        if (!"ENROLL EXISTING WORKSPACE".equals(confirmation))
            throw new SecurityException("Explicit owner enrollment confirmation is required");
        if (initialization() != Initialization.LEGACY_POPULATED)
            throw new SecurityException("This workspace does not need legacy enrollment");
        Path target = Objects.requireNonNull(backup).toAbsolutePath().normalize();
        if (target.equals(database) || Files.exists(target) || !Files.isDirectory(target.getParent()))
            throw new IllegalArgumentException("Choose a new backup file in an existing folder");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + database);
             PreparedStatement backupStatement = c.prepareStatement("VACUUM INTO ?")) {
            backupStatement.setString(1, target.toString());
            backupStatement.execute();
        } catch (SQLException error) { throw new PersistenceException("Cannot create a verified SQLite backup; no owner was enrolled", error); }
        if (!Files.isRegularFile(target)) throw new PersistenceException("Backup was not created; no owner was enrolled");
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:file:" + target.toUri().getRawPath() + "?mode=ro");
             var s = check.createStatement(); var rows = s.executeQuery("PRAGMA integrity_check")) {
            if (!rows.next() || !"ok".equalsIgnoreCase(rows.getString(1)))
                throw new PersistenceException("Backup integrity check failed; no owner was enrolled");
        } catch (SQLException error) { throw new PersistenceException("Cannot verify the SQLite backup; no owner was enrolled", error); }
        return transaction(c -> {
            if (initializationOn(c) != Initialization.LEGACY_POPULATED)
                throw new SecurityException("Owner enrollment has already completed");
            return insert(c, username, name, Role.MANAGER, null, credential);
        });
    }
    public Account create(String actorId, String username, String name, Role role, String employeeId,
                          PasswordHasher.Credential credential) {
        return transaction(c -> {
            requireManager(c, actorId);
            if (role == Role.EMPLOYEE) {
                Employee employee = operationalData(c).employees().stream()
                        .filter(e -> e.id().equals(employeeId)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Link an existing employee"));
                if (employee.status() != Employee.EmploymentStatus.ACTIVE)
                    throw new IllegalArgumentException("Employee account requires active employment");
            }
            return insert(c, username, name, role, employeeId, credential);
        });
    }
    public Optional<Account> findByUsername(String username) {
        String normalized = normalize(username);
        return transaction(c -> find(c, "SELECT * FROM accounts WHERE username_normalized=?", normalized));
    }
    public Optional<Account> findById(String id) {
        return transaction(c -> find(c, "SELECT * FROM accounts WHERE id=?", id));
    }
    public java.util.List<AccountSummary> list(String actorId) {
        return transaction(c -> {
            requireManager(c, actorId);
            var result = new java.util.ArrayList<AccountSummary>();
            try (var q = c.prepareStatement("SELECT id,username_normalized,display_name,role,employee_id,disabled FROM accounts ORDER BY username_normalized");
                 var rows = q.executeQuery()) {
                while (rows.next()) result.add(new AccountSummary(rows.getString(1), rows.getString(2), rows.getString(3),
                        Role.valueOf(rows.getString(4)), Optional.ofNullable(rows.getString(5)), rows.getInt(6) != 0));
            } catch (SQLException error) { throw new PersistenceException("Cannot list accounts", error); }
            return java.util.List.copyOf(result);
        });
    }
    public void setDisabled(String actorId, String id, boolean disabled) {
        transaction(c -> {
            requireManager(c, actorId);
            Account target = find(c, "SELECT * FROM accounts WHERE id=?", id)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown account"));
            if (target.role() == Role.MANAGER && disabled
                    && count(c, "SELECT count(*) FROM accounts WHERE role='MANAGER' AND disabled=0") <= 1)
                throw new IllegalArgumentException("Cannot disable the last active manager");
            update(c, "UPDATE accounts SET disabled=?,updated_at=? WHERE id=?", disabled ? 1 : 0, nextUpdate(target.updatedAt()), id);
            return null;
        });
    }
    public void resetPassword(String actorId, String id, PasswordHasher.Credential credential) {
        transaction(c -> {
            requireManager(c, actorId);
            Account target = find(c, "SELECT * FROM accounts WHERE id=?", id)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown account"));
            update(c, "UPDATE accounts SET password_algorithm=?,password_iterations=?,password_salt=?,password_hash=?,updated_at=?,failed_attempts=0,locked_until=NULL WHERE id=?",
                    credential.algorithm(), credential.iterations(), credential.salt(), credential.hash(), nextUpdate(target.updatedAt()), id);
            return null;
        });
    }
    public Optional<Account> verifyLogin(String username, char[] password, PasswordHasher hasher) {
        String normalized = normalize(username);
        return transaction(c -> {
            var account = find(c, "SELECT * FROM accounts WHERE username_normalized=?", normalized);
            if (account.isEmpty()) return Optional.empty();
            var row = account.get();
            if (row.disabled()) return Optional.empty();
            Instant now = clock.instant();
            Instant locked = lockedUntil(c, row.id());
            if (locked != null && now.isBefore(locked)) return Optional.empty();
            if (hasher.verify(password, row.credential())) {
                if (row.role() == Role.EMPLOYEE && operationalData(c).employees().stream()
                        .noneMatch(e -> e.id().equals(row.employeeId().orElseThrow())
                                && e.status() == Employee.EmploymentStatus.ACTIVE)) return Optional.empty();
                update(c, "UPDATE accounts SET failed_attempts=0,locked_until=NULL WHERE id=?", row.id());
                return account;
            }
            int failures = failures(c, row.id()) + 1;
            Instant until = failures >= 5 ? now.plus(Duration.ofMinutes(15)) : null;
            update(c, "UPDATE accounts SET failed_attempts=?,locked_until=? WHERE id=?", failures >= 5 ? 0 : failures, until, row.id());
            return Optional.empty();
        });
    }
    private Account insert(Connection c, String username, String name, Role role, String employeeId,
                           PasswordHasher.Credential credential) {
        String normalized = normalize(username);
        if (name == null || name.isBlank() || name.length() > 120) throw new IllegalArgumentException("Enter a display name");
        if (role == null || (role == Role.EMPLOYEE) != (employeeId != null))
            throw new IllegalArgumentException("Employee accounts require exactly one linked employee");
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        update(c, "INSERT INTO accounts(id,username_normalized,display_name,role,employee_id,password_algorithm,password_iterations,password_salt,password_hash,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                id, normalized, name.strip(), role.name(), employeeId, credential.algorithm(), credential.iterations(),
                credential.salt(), credential.hash(), now, now);
        return find(c, "SELECT * FROM accounts WHERE id=?", id).orElseThrow();
    }
    private void requireManager(Connection c, String actorId) {
        if (actorId == null || find(c, "SELECT * FROM accounts WHERE id=?", actorId)
                .filter(a -> a.role() == Role.MANAGER && !a.disabled()).isEmpty())
            throw new SecurityException("Manager authentication required");
    }
    private OperationalData operationalData(Connection c) {
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT payload FROM operational_catalog WHERE id=1")) {
            if (!r.next()) throw new IllegalStateException("Operational catalog is unavailable");
            return json.read(r.getString(1), OperationalData.class);
        } catch (SQLException error) { throw new PersistenceException("Cannot read operational identity records", error); }
    }
    private Optional<Account> find(Connection c, String sql, String value) {
        try (var q = c.prepareStatement(sql)) {
            q.setString(1, value);
            try (var r = q.executeQuery()) {
                if (!r.next()) return Optional.empty();
                return Optional.of(new Account(r.getString("id"), r.getString("username_normalized"),
                        r.getString("display_name"), Role.valueOf(r.getString("role")),
                        Optional.ofNullable(r.getString("employee_id")), r.getInt("disabled") != 0,
                        new PasswordHasher.Credential(r.getString("password_algorithm"), r.getInt("password_iterations"),
                                r.getBytes("password_salt"), r.getBytes("password_hash")),
                        Instant.parse(r.getString("created_at")), Instant.parse(r.getString("updated_at"))));
            }
        } catch (SQLException error) { throw new PersistenceException("Cannot read account", error); }
    }
    private int count(Connection c, String sql) {
        try (var s = c.createStatement(); var r = s.executeQuery(sql)) { r.next(); return r.getInt(1); }
        catch (SQLException error) { throw new PersistenceException("Cannot inspect accounts", error); }
    }
    private int failures(Connection c, String id) {
        try (var q = c.prepareStatement("SELECT failed_attempts FROM accounts WHERE id=?")) {
            q.setString(1, id); try (var r = q.executeQuery()) { r.next(); return r.getInt(1); }
        } catch (SQLException error) { throw new PersistenceException("Cannot inspect login attempts", error); }
    }
    private Instant lockedUntil(Connection c, String id) {
        try (var q = c.prepareStatement("SELECT locked_until FROM accounts WHERE id=?")) {
            q.setString(1, id); try (var r = q.executeQuery()) { r.next(); String value = r.getString(1); return value == null ? null : Instant.parse(value); }
        } catch (SQLException error) { throw new PersistenceException("Cannot inspect account lock", error); }
    }
    private void update(Connection c, String sql, Object... values) {
        try (var q = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i] instanceof Instant instant ? instant.toString() : values[i];
                q.setObject(i + 1, value);
            }
            q.executeUpdate();
        } catch (SQLException error) { throw new PersistenceException("Cannot save account", error); }
    }
    private Instant nextUpdate(Instant previous) {
        Instant now = clock.instant();
        return now.isAfter(previous) ? now : previous.plusNanos(1);
    }
    private <T> T transaction(Function<Connection, T> operation) {
        try { return core.unitOfWork(operation); }
        catch (PersistenceException error) {
            if (error.getCause() instanceof SecurityException security) throw security;
            if (error.getCause() instanceof IllegalArgumentException invalid) throw invalid;
            throw error;
        }
    }
}
