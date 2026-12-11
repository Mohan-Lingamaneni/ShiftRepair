package com.shiftrepair;

import com.shiftrepair.application.ApplicationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import static org.junit.jupiter.api.Assertions.*;

class AppStartupTest {
    @TempDir Path directory;

    @Test void failedNormalDatabaseOpenGivesPathAndSafeNextStep() throws Exception {
        Path invalidDatabase = directory.resolve("occupied-directory");
        Files.createDirectory(invalidDatabase);
        Files.writeString(invalidDatabase.resolve("keep.txt"), "keep");
        assertThrows(RuntimeException.class, () -> new ApplicationService(invalidDatabase, Clock.systemUTC()));
        String message = App.startupFailure(invalidDatabase, true);
        assertTrue(message.contains(invalidDatabase.toAbsolutePath().toString()));
        assertTrue(message.contains("read and write"));
        assertTrue(message.contains("not reset"));
        assertFalse(message.contains("SQLException"));
        assertEquals("keep", Files.readString(invalidDatabase.resolve("keep.txt")));
    }

    @Test void unavailableDefaultFolderDoesNotInventAPath() {
        String message = App.startupFailure(null, true);
        assertTrue(message.contains("local application data folder"));
        assertFalse(message.contains("null"));
    }

    @Test void developmentOverrideExplainsTheActualConfigurationErrorWithoutSuggestingDatabaseChanges() {
        String environment = App.developmentOverrideFailure(null, "C:\\unused\\workspace.db");
        assertTrue(environment.contains("SHIFTREPAIR_DATABASE"));
        assertTrue(environment.contains("Clear that variable"));
        assertTrue(environment.contains("not changed"));
        assertFalse(environment.contains("access permissions"));
        String property = App.developmentOverrideFailure("C:\\unused\\workspace.db", "C:\\other.db");
        assertTrue(property.contains("-Dshiftrepair.database"));
        assertTrue(property.contains("Remove that option"));
    }

    @Test void presentationRequiresAnExistingSessionAndNeverAllocatesOne() {
        assertNull(App.presentationModeFailure(false, true));
        assertTrue(App.presentationModeFailure(false, false).contains("existing development session"));
        assertTrue(App.presentationModeFailure(true, true).contains("Remove -Dshiftrepair.dev.new=true"));
        assertTrue(App.presentationModeFailure(true, false).contains("Remove -Dshiftrepair.dev.new=true"));
    }
}
