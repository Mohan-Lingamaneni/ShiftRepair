package com.shiftrepair.persistence;

import com.shiftrepair.application.DemoScenario;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Append-only scenario catalog inside the existing singleton payload. Core SQL schema is unchanged. */
public final class DemoCatalogStore {
    public static final int MAX_SCENARIOS = 20;
    public static final Duration MIN_INTERVAL = Duration.ofMinutes(1);
    private final Path database;
    private final JsonCodec json = new JsonCodec();

    public record Entry(String requestId, DemoScenario scenario) {
        public Entry {
            if (requestId == null || requestId.isBlank()) throw new IllegalArgumentException("Scenario request ID required");
            Objects.requireNonNull(scenario);
        }
    }
    public record Catalog(int version, List<Entry> entries) {
        public Catalog {
            entries = List.copyOf(entries);
            if (version != 2 || entries.isEmpty() || entries.size() > MAX_SCENARIOS
                    || entries.stream().map(Entry::requestId).distinct().count() != entries.size())
                throw new IllegalArgumentException("Invalid or unsupported scenario catalog");
            var ids = new HashSet<String>();
            for (var entry : entries) {
                for (var position : entry.scenario().positions())
                    if (!ids.add(position.shift().id())) throw new IllegalArgumentException("Duplicate scenario shift");
            }
        }
    }

    public DemoCatalogStore(Path database) {
        this.database = database.toAbsolutePath().normalize();
        try (var c = connect(); var statement = c.createStatement()) {
            try (var rows = statement.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='operational_catalog'")) {
                if (rows.next() && rows.getInt(1) != 0) throw new IllegalArgumentException("This is an operational database. Use a separate database for synthetic demonstrations.");
            }
            statement.execute("CREATE TABLE IF NOT EXISTS application_demo_catalog "
                    + "(id INTEGER PRIMARY KEY CHECK(id=1), payload TEXT NOT NULL)");
        } catch (SQLException e) { throw new PersistenceException("Cannot initialize demo catalog", e); }
    }

    public Optional<DemoScenario> read() {
        var all = readAll();
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
    }

    public List<DemoScenario> readAll() {
        try (var c = connect()) {
            return readCatalog(c).stream().flatMap(v -> v.entries().stream()).map(Entry::scenario).toList();
        } catch (SQLException e) { throw new PersistenceException("Cannot read demo catalog", e); }
    }

    public DemoScenario initialize(Instant now) { return change(now, null); }

    /** Idempotency key belongs to one confirmed UI action and is reused on retry. */
    public DemoScenario createScenario(String requestId, Instant now) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 100)
            throw new IllegalArgumentException("A short nonblank scenario request ID is required");
        return change(now, requestId);
    }

    private DemoScenario change(Instant now, String requestId) {
        Objects.requireNonNull(now);
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("BEGIN IMMEDIATE");
            try {
                var previous = readCatalog(c);
                DemoScenario result;
                if (requestId == null && previous.isPresent()) {
                    result = previous.get().entries().getLast().scenario();
                } else if (requestId != null && previous.isPresent()
                        && previous.get().entries().stream().anyMatch(e -> e.requestId().equals(requestId))) {
                    result = previous.get().entries().stream().filter(e -> e.requestId().equals(requestId)).findFirst().orElseThrow().scenario();
                } else {
                    if (previous.isEmpty()) {
                        try (var rows = s.executeQuery("SELECT COUNT(*) FROM recoveries")) {
                            if (rows.next() && rows.getLong(1) != 0)
                                throw new IllegalStateException("Existing recoveries found. Demo seeding is disabled to avoid mixing records.");
                        }
                    } else {
                        var entries = previous.get().entries();
                        if (entries.size() >= MAX_SCENARIOS)
                            throw new IllegalStateException("Demo limit reached (20 scenarios). Existing history has been preserved.");
                        if (now.isBefore(entries.getLast().scenario().initializedAt().plus(MIN_INTERVAL)))
                            throw new IllegalStateException("Please wait one minute between demo scenarios. Existing data is unchanged.");
                    }
                    result = requestId == null ? DemoScenario.create(now) : DemoScenario.create(now, UUID.randomUUID().toString());
                    if (requestId == null) {
                        try (var insert = c.prepareStatement("INSERT INTO application_demo_catalog VALUES(1,?)")) {
                            insert.setString(1, json.write(result)); insert.executeUpdate();
                        }
                    } else {
                        var entries = new ArrayList<>(previous.map(Catalog::entries).orElse(List.of()));
                        entries.add(new Entry(requestId, result));
                        // The first explicit renewal migrates v1 JSON to v2, retaining the complete original scenario.
                        try (var save = c.prepareStatement("INSERT INTO application_demo_catalog VALUES(1,?) "
                                + "ON CONFLICT(id) DO UPDATE SET payload=excluded.payload")) {
                            save.setString(1, json.write(new Catalog(2, entries))); save.executeUpdate();
                        }
                    }
                }
                s.execute("COMMIT");
                return result;
            } catch (Exception e) {
                try { s.execute("ROLLBACK"); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        } catch (SQLException e) { throw new PersistenceException("Cannot create synthetic scenario; reload before retrying", e); }
    }

    private Optional<Catalog> readCatalog(Connection c) throws SQLException {
        try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT payload FROM application_demo_catalog WHERE id=1")) {
            if (!rows.next()) return Optional.empty();
            String payload = rows.getString(1);
            var tree = json.read(payload, JsonNode.class);
            if (!tree.has("version")) throw new PersistenceException("Missing demo catalog version; data was not reset");
            if (tree.get("version").asInt() == 1)
                return Optional.of(new Catalog(2, List.of(new Entry("legacy-initial", json.read(payload, DemoScenario.class)))));
            if (tree.get("version").asInt() != 2) throw new PersistenceException("Unsupported demo catalog version; data was not reset");
            return Optional.of(json.read(payload, Catalog.class));
        }
    }

    private Connection connect() throws SQLException {
        var c = DriverManager.getConnection("jdbc:sqlite:" + database);
        try (var s = c.createStatement()) {
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA synchronous=FULL");
        } catch (SQLException e) { c.close(); throw e; }
        return c;
    }
}
