package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class RollbackTest {
    @TempDir Path dir;
    final JakartaBridge bridge = new JakartaBridge();

    Path original() throws IOException {
        Path input = dir.resolve("original.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(input))) {
            out.putNextEntry(new ZipEntry("sample.txt"));
            out.write(new byte[]{1,2,3});
            out.closeEntry();
        }
        return input;
    }
    @Test void exactRecoveryPreservesBothSources() throws IOException {
        Path original = original(), migrated = dir.resolve("migrated.jar"), recovered = dir.resolve("recovered.jar");
        var migration = bridge.migrate(original,migrated,List.of());
        var rollback = bridge.rollback(original,migrated,recovered,migration);
        assertEquals(-1, Files.mismatch(original,recovered));
        assertEquals(migration.report().sha256(), rollback.restoredSha256());
        assertEquals(migration.outputSha256(), JakartaBridge.sha256(migrated));
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,original,migration));
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,migrated,migration));
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration));
        assertEquals(-1, Files.mismatch(original,recovered));
    }

    @Test void rejectsChangedSourceAndInvalidDigestsWithoutOutput() throws IOException {
        Path original = original(), migrated = dir.resolve("migrated.jar"), recovered = dir.resolve("recovered.jar");
        var migration = bridge.migrate(original,migrated,List.of());
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,"bad",migration.outputSha256()));
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration.report().sha256(),"0".repeat(64)));
        byte[] originalBytes = Files.readAllBytes(original), migratedBytes = Files.readAllBytes(migrated);
        Files.writeString(original,"changed");
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration));
        Files.write(original,originalBytes);
        Files.writeString(migrated,"changed");
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration));
        Files.write(migrated,migratedBytes);
        assertFalse(Files.exists(recovered));
        try(var paths = Files.list(dir)) { assertEquals(2, paths.count()); }
        assertDoesNotThrow(() -> bridge.rollback(original,migrated,recovered,migration));
    }

    @Test void rejectsExistingDestinationAndSourceAlias() throws IOException {
        Path original = original(), migrated = dir.resolve("migrated.jar"), recovered = dir.resolve("recovered.jar");
        var migration = bridge.migrate(original,migrated,List.of());
        Files.writeString(recovered,"untouched");
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration));
        assertEquals("untouched",Files.readString(recovered));
        assertThrows(IOException.class, () -> bridge.rollback(original,original,dir.resolve("another.jar"),
                migration.report().sha256(),migration.report().sha256()));
        assertFalse(Files.exists(dir.resolve("another.jar")));
    }
    @Test void refusesSymbolicLinksIncludingDanglingDestination() throws IOException {
        Path original = original(), migrated = dir.resolve("migrated.jar"), recovered = dir.resolve("recovered.jar");
        var migration = bridge.migrate(original,migrated,List.of());
        Path originalAlias = dir.resolve("alias.jar");
        try { Files.createSymbolicLink(originalAlias,original); }
        catch(UnsupportedOperationException | IOException unavailable) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Platform cannot create symlinks");
        }
        Files.createSymbolicLink(recovered,dir.resolve("absent.jar"));
        assertThrows(IOException.class, () -> bridge.rollback(originalAlias,migrated,dir.resolve("another.jar"),migration));
        assertThrows(IOException.class, () -> bridge.rollback(original,migrated,recovered,migration));
        assertTrue(Files.isSymbolicLink(recovered));
        assertFalse(Files.exists(dir.resolve("absent.jar")));
    }
}
