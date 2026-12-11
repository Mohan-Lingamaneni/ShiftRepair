package com.shiftrepair.application;

import com.shiftrepair.model.Employee;
import com.shiftrepair.persistence.AccountStore;
import com.shiftrepair.persistence.AccountStore.Account;
import com.shiftrepair.persistence.AccountStore.Role;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Local authenticated sessions. The UI is connected in Phase C; no role is caller-supplied. */
public final class AuthService {
    public record Session(String token, String accountId, Role role, String displayName,
                          Optional<String> employeeId, java.time.Instant accountUpdatedAt) { }
    private final AccountStore accounts;
    private final PasswordHasher passwords;
    private final Path database;
    private final Clock clock;
    private final boolean development;
    private final ConcurrentHashMap<String, String> sessions = new ConcurrentHashMap<>();

    public AuthService(Path database, Clock clock) {
        this(database, clock, new PasswordHasher(), false);
    }
    public AuthService(Path database, Clock clock, PasswordHasher passwords) {
        this(database, clock, passwords, false);
    }
    public static AuthService development(Path database, Clock clock) {
        return new AuthService(database, clock, new PasswordHasher(), true);
    }
    private AuthService(Path database, Clock clock, PasswordHasher passwords, boolean development) {
        this.database = Objects.requireNonNull(database);
        this.clock = Objects.requireNonNull(clock);
        this.development = development;
        this.accounts = new AccountStore(database, clock);
        this.passwords = Objects.requireNonNull(passwords);
    }
    public AccountStore.Initialization initialization() { return accounts.initialization(); }
    public Session createInitialManager(String username, String name, char[] password) {
        Account account = accounts.createInitialManager(username, name, passwords.hash(password));
        return open(account);
    }
    public Session enrollLegacyOwner(String username, String name, char[] password, Path backup, String confirmation) {
        Account account = accounts.enrollLegacyOwner(username, name, passwords.hash(password), backup, confirmation);
        return open(account);
    }
    public Optional<Session> login(String username, char[] password) {
        try { return accounts.verifyLogin(username, password, passwords).map(this::open); }
        catch (IllegalArgumentException error) { return Optional.empty(); }
    }
    public void logout(Session session) {
        if (session != null) sessions.remove(session.token(), session.accountId());
    }
    public void logoutAll(Session session) {
        Account account = require(session);
        sessions.entrySet().removeIf(e -> e.getValue().equals(account.id()));
    }
    public ManagerAccess manager(Session session) { requireRole(session, Role.MANAGER); return new ManagerAccess(session); }
    public EmployeeAccess employee(Session session) { requireRole(session, Role.EMPLOYEE); return new EmployeeAccess(session); }
    public ApplicationService managerApplication(Session session) {
        return ApplicationService.authenticatedManager(manager(session).operations(), clock, development);
    }
    void validate(Session session, Role role) { requireRole(session, role); }

    public final class ManagerAccess {
        private final Session session;
        private final OperationalService authorizedOperations;
        private ManagerAccess(Session session) {
            this.session = session;
            this.authorizedOperations = new OperationalService(database, clock, development, AuthService.this, session, Role.MANAGER);
        }
        private OperationalService operations() { requireRole(session, Role.MANAGER); return authorizedOperations; }
        public OperationalData records() { return operations().records(); }
        public OperationsSnapshot snapshot() { return operations().operations(); }
        public ApplicationService.ManagerSnapshot managerSnapshot() { return operations().manager(); }
        public Employee saveEmployee(Employee value, Employee expected) { return operations().saveEmployee(value, expected); }
        public com.shiftrepair.model.Shift saveShift(com.shiftrepair.model.Shift value, com.shiftrepair.model.Shift expected) {
            return operations().saveShift(value, expected);
        }
        public OperationalService.ScheduleAssessment assessShift(com.shiftrepair.model.Shift value, com.shiftrepair.model.Shift expected) {
            return operations().assessShift(value, expected);
        }
        public OperationalService.ScheduleDecisionResult decideShift(OperationalService.ScheduleAssessment reviewed,
                com.shiftrepair.model.ScheduleOvertimeDecision.Decision choice, java.math.BigDecimal hours, String reason) {
            return operations().decideShift(reviewed, choice, hours, reason);
        }
        public void setCompanyPolicy(OperationalData.Settings settings) { operations().settings(settings); }
        public void recordHours(String employeeId, com.shiftrepair.model.TimeWindow period, java.math.BigDecimal actual, java.time.Instant through) {
            operations().recordHours(employeeId, period, actual, through);
        }
        public OperationalData.Callout reportCallout(com.shiftrepair.model.Shift shift, String reason) {
            return operations().reportCallout(shift, reason);
        }
        public java.util.List<com.shiftrepair.service.ScoringResult> preview(String shiftId) { return operations().preview(shiftId); }
        public com.shiftrepair.service.RecoveryService.Result createRecovery(String shiftId) { return operations().create(shiftId); }
        public java.util.List<com.shiftrepair.service.ScoringResult> previewRecovery(String id) { return operations().previewRecovery(id); }
        public com.shiftrepair.service.RecoveryService.Result reevaluateRecovery(String id) { return operations().reevaluateRecovery(id); }
        public com.shiftrepair.service.RecoveryService.Result cancelRecovery(String id) { return operations().cancel(id); }
        public com.shiftrepair.service.RecoveryService.Result manualCover(String id, String employeeId, String reason) {
            return operations().manualCover(id, employeeId, reason);
        }
        public com.shiftrepair.service.RecoveryService.Result closeUnfilled(String id, String reason) { return operations().closeUnfilled(id, reason); }
        public com.shiftrepair.service.RecoveryService.Result recordApproval(String recoveryId, String employeeId,
                java.math.BigDecimal hours, com.shiftrepair.model.OvertimeApproval.Decision decision, String reason) {
            return operations().recordApproval(recoveryId, employeeId, hours, decision, reason);
        }
        public Account createEmployeeAccount(String username, String name, String employeeId, char[] password) {
            requireRole(session, Role.MANAGER);
            return accounts.create(session.accountId(), username, name, Role.EMPLOYEE, employeeId, passwords.hash(password));
        }
        public Account createManagerAccount(String username, String name, char[] password) {
            requireRole(session, Role.MANAGER);
            return accounts.create(session.accountId(), username, name, Role.MANAGER, null, passwords.hash(password));
        }
        public void setDisabled(String accountId, boolean disabled) {
            requireRole(session, Role.MANAGER); accounts.setDisabled(session.accountId(), accountId, disabled);
            if (disabled) sessions.entrySet().removeIf(e -> e.getValue().equals(accountId));
        }
        public void resetPassword(String accountId, char[] password) {
            requireRole(session, Role.MANAGER); accounts.resetPassword(session.accountId(), accountId, passwords.hash(password));
            sessions.entrySet().removeIf(e -> e.getValue().equals(accountId));
        }
        public java.util.List<AccountStore.AccountSummary> accounts() {
            requireRole(session, Role.MANAGER); return AuthService.this.accounts.list(session.accountId());
        }
    }

    public final class EmployeeAccess {
        private final Session session;
        private final OperationalService authorizedOperations;
        private EmployeeAccess(Session session) {
            this.session = session;
            this.authorizedOperations = new OperationalService(database, clock, development, AuthService.this, session, Role.EMPLOYEE);
        }
        private String employeeId() { return requireRole(session, Role.EMPLOYEE).employeeId().orElseThrow(); }
        public Employee profile() {
            String id = employeeId();
            return authorizedOperations.records().employees().stream().filter(e -> e.id().equals(id)).findFirst()
                    .orElseThrow(() -> new SecurityException("Linked employee is unavailable"));
        }
        public ApplicationService.EmployeeSnapshot snapshot() { return authorizedOperations.employee(employeeId()); }
        public java.util.List<OperationalData.Hours> checkedHours() {
            String id = employeeId();
            return authorizedOperations.records().hours().stream().filter(h -> h.employeeId().equals(id)).toList();
        }
        public Optional<OperationalData.Settings> companyHoursPolicy() {
            employeeId();
            return Optional.ofNullable(authorizedOperations.records().settings());
        }
        public com.shiftrepair.service.RecoveryService.Result respond(String offerId, boolean accept) {
            return authorizedOperations.respond(employeeId(), offerId, accept);
        }
    }
    private Session open(Account account) {
        String token = UUID.randomUUID().toString();
        sessions.put(token, account.id());
        return new Session(token, account.id(), account.role(), account.displayName(), account.employeeId(), account.updatedAt());
    }
    private Account require(Session session) {
        if (session == null || !Objects.equals(sessions.get(session.token()), session.accountId()))
            throw new SecurityException("Sign in is required");
        Account account = accounts.findById(session.accountId()).orElseThrow(() -> new SecurityException("Account is unavailable"));
        if (account.disabled() || account.role() != session.role() || !account.displayName().equals(session.displayName())
                || !account.employeeId().equals(session.employeeId())
                || !account.updatedAt().equals(session.accountUpdatedAt()))
            throw new SecurityException("Session is no longer valid");
        return account;
    }
    private Account requireRole(Session session, Role role) {
        Account account = require(session);
        if (account.role() != role) throw new SecurityException("This action requires " + role + " access");
        return account;
    }
}
