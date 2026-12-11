package com.shiftrepair.persistence;

import com.shiftrepair.application.OperationalData;
import java.nio.file.Path;
import java.sql.*;
import java.util.function.Function;

/** Versioned additive application migration. Existing core v1 tables and records are preserved. */
public final class OperationalStore {
    private final SqliteRecoveryStore core;
    private final JsonCodec json = new JsonCodec();
    public OperationalStore(Path database) {
        this(database, false);
    }
    public OperationalStore(Path database, boolean development) {
        core = new SqliteRecoveryStore(database);
        core.unitOfWork(c -> {
            try (var s = c.createStatement()) {
                try (var r = s.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='development_workspace'")) {
                    if (r.next() && r.getInt(1) != 0 && !development)
                        throw new IllegalArgumentException("Development records require the explicit development launcher.");
                }
                boolean initialized;
                try (var r = s.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='operational_catalog'")) {
                    initialized = r.next() && r.getInt(1) != 0;
                }
                // Never reinterpret legacy recoveries or any synthetic catalog as operational data.
                try (var r = s.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='application_demo_catalog'")) {
                    if (r.next() && r.getInt(1) != 0) {
                        try (var check = c.createStatement(); var rows = check.executeQuery("SELECT count(*) FROM application_demo_catalog")) {
                            if (rows.next() && rows.getInt(1) != 0) throw new IllegalArgumentException("This database contains synthetic data. Open it in explicit demo mode; choose a separate operational database.");
                        }
                    }
                }
                if (!initialized) {
                    try (var r = s.executeQuery("SELECT count(*) FROM recoveries")) {
                        if (r.next() && r.getInt(1) != 0) throw new IllegalArgumentException("Existing recovery data has no operational provenance. Preserve this database and use a separate operational database.");
                    }
                    s.execute("CREATE TABLE operational_catalog(id INTEGER PRIMARY KEY CHECK(id=1), version INTEGER NOT NULL CHECK(version=1), payload TEXT NOT NULL)");
                    try (var insert = c.prepareStatement("INSERT INTO operational_catalog VALUES(1,1,?)")) {
                        insert.setString(1, json.write(OperationalData.empty())); insert.executeUpdate();
                    }
                }
                read(c); // Fail closed for missing, malformed or newer payloads; never reset.
                return null;
            } catch (SQLException error) { throw new PersistenceException("Cannot migrate operational records", error); }
        });
    }

    public final class Transaction {
        public OperationalData data;
        public final RecoveryStore recoveries;
        public boolean accountsPresent() {
            try (var s = connection.createStatement(); var rows = s.executeQuery("SELECT count(*) FROM accounts")) {
                rows.next(); return rows.getInt(1) != 0;
            } catch (SQLException error) { throw new PersistenceException("Cannot inspect account access", error); }
        }
        public void requireAccount(String accountId, String role, java.time.Instant updatedAt) {
            try (var query = connection.prepareStatement("SELECT role,disabled,updated_at FROM accounts WHERE id=?")) {
                query.setString(1, accountId);
                try (var row = query.executeQuery()) {
                    if (!row.next() || !role.equals(row.getString(1)) || row.getInt(2) != 0
                            || !updatedAt.toString().equals(row.getString(3)))
                        throw new SecurityException("Session is no longer valid");
                }
            } catch (SQLException error) { throw new PersistenceException("Cannot verify account access", error); }
        }
        private final Connection connection;
        private Transaction(Connection c) {
            connection = c;
            data = read(c);
            recoveries = new RecoveryStore() {
                public <T> T transact(Function<RecoveryState, Change<T>> operation) { return core.transactOn(c, operation); }
            };
        }
    }
    public <T> T transact(Function<Transaction, T> operation) {
        return core.unitOfWork(c -> {
            var tx = new Transaction(c);
            var previous = tx.data;
            T result = operation.apply(tx);
            if (!previous.equals(tx.data)) {
                if (tx.data.history().size() < previous.history().size()
                        || !tx.data.history().subList(0, previous.history().size()).equals(previous.history())
                        || tx.data.callouts().size() < previous.callouts().size()
                        || !tx.data.callouts().subList(0, previous.callouts().size()).equals(previous.callouts())
                        || tx.data.scheduleDecisions().size() < previous.scheduleDecisions().size()
                        || !tx.data.scheduleDecisions().subList(0, previous.scheduleDecisions().size()).equals(previous.scheduleDecisions()))
                    throw new IllegalArgumentException("Operational history is append only");
                try (var save = c.prepareStatement("UPDATE operational_catalog SET payload=? WHERE id=1")) {
                    save.setString(1, json.write(tx.data)); save.executeUpdate();
                } catch (SQLException error) { throw new PersistenceException("Cannot save operational records", error); }
            }
            return result;
        });
    }
    private OperationalData read(Connection c) {
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT version,payload FROM operational_catalog WHERE id=1")) {
            if (!r.next() || r.getInt(1) != 1) throw new PersistenceException("Unsupported operational schema; data was preserved");
            return json.read(r.getString(2), OperationalData.class);
        } catch (SQLException error) { throw new PersistenceException("Cannot read operational records", error); }
    }
}
