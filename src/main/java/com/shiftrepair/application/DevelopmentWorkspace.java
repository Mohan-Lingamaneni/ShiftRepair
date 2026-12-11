package com.shiftrepair.application;

import com.shiftrepair.persistence.SqliteRecoveryStore;
import org.sqlite.SQLiteConfig;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.UUID;
import java.io.IOException;
import static java.nio.file.StandardOpenOption.*;

/** Explicit development-only workspace selection. Never adopts or initializes an existing database. */
public final class DevelopmentWorkspace {
    private DevelopmentWorkspace() { }
    public record Opened(ApplicationService service, Path database, Instant seededAt) { }
    public static Path defaultDirectory() { return SqliteRecoveryStore.defaultDatabasePath().resolveSibling("development"); }
    public static Opened openDefault(Clock clock, boolean fresh) { return open(defaultDirectory(), clock, fresh); }

    public static Opened open(Path directory, Clock clock, boolean fresh) {
        directory = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(directory);
            if (Files.isSymbolicLink(directory)) throw new IllegalArgumentException("Workspace directory must not be a symbolic link");
            var pointer = directory.resolve("current-workspace");
            try (var channel = FileChannel.open(directory.resolve("workspace.lock"), CREATE, WRITE);
                 var lock = channel.tryLock()) {
                if (lock == null) throw new IllegalStateException("Another development launch is selecting a workspace");
                Path existing = null;
                Instant seeded = null;
                if (Files.exists(pointer, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(pointer)) throw new IllegalArgumentException("Invalid workspace pointer");
                    String filename = Files.readString(pointer).strip();
                    if (!filename.matches("r1-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.db"))
                        throw new IllegalArgumentException("Unrecognized workspace pointer; existing files preserved");
                    existing = directory.resolve(filename);
                    seeded = verify(existing);
                } else if (!fresh) {
                    try (var files = Files.list(directory)) {
                        if (files.anyMatch(p -> !p.getFileName().toString().equals("workspace.lock")))
                            throw new IllegalArgumentException("Unidentified workspace files preserved. Explicitly request a new isolated workspace.");
                    }
                }
                if (existing != null && !fresh) return new Opened(ApplicationService.development(existing, clock), existing, seeded);
                String id = UUID.randomUUID().toString();
                Path database = directory.resolve("r1-" + id + ".db");
                Files.createFile(database); // Exclusive allocation is the only entry into initialization.
                Instant now = clock.instant();
                DevelopmentFixture.populate(ApplicationService.development(database, Clock.fixed(now, ZoneOffset.UTC)), now);
                try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var s = connection.createStatement()) {
                    s.execute("CREATE TABLE development_workspace(id INTEGER PRIMARY KEY CHECK(id=1), format_version INTEGER NOT NULL, workspace_id TEXT NOT NULL, seeded_at TEXT NOT NULL)");
                    try (var insert = connection.prepareStatement("INSERT INTO development_workspace VALUES(1,1,?,?)")) {
                        insert.setString(1, id); insert.setString(2, now.toString()); insert.executeUpdate();
                    }
                }
                new com.shiftrepair.persistence.AccountStore(database, clock)
                        .seedDevelopmentAccounts(new PasswordHasher());
                // Publish only a completed fixture. Failed initialization is retained but never reopened/reseeded.
                var pending = directory.resolve("pointer-" + id + ".tmp");
                Files.writeString(pending, database.getFileName().toString(), CREATE_NEW, WRITE);
                Files.move(pending, pointer, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return new Opened(ApplicationService.development(database, clock), database, now);
            }
        } catch (IOException | SQLException error) {
            throw new IllegalStateException("Cannot open development workspace; existing files were preserved", error);
        }
    }

    private static Instant verify(Path database) throws SQLException, IOException {
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Missing or linked development database");
        var config = new SQLiteConfig();
        config.setReadOnly(true);
        try (var connection = config.createConnection("jdbc:sqlite:" + database);
             var s = connection.createStatement(); var rows = s.executeQuery("SELECT id,format_version,workspace_id,seeded_at FROM development_workspace")) {
            if (!rows.next() || rows.getInt(1) != 1 || rows.getInt(2) != 1
                    || !database.getFileName().toString().equals("r1-" + rows.getString(3) + ".db"))
                throw new IllegalArgumentException("Unrecognized development database; no records were initialized");
            Instant seeded = Instant.parse(rows.getString(4));
            if (rows.next()) throw new IllegalArgumentException("Invalid workspace provenance");
            return seeded;
        }
    }
}
