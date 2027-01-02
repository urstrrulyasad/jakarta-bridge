package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResolvedMigrationInputTest {
    @TempDir Path dir;
    private static final String ID = "example:old:jar::1";

    private Path fixture(String name, String contents) throws IOException {
        return Files.writeString(dir.resolve(name + ".jar"), contents);
    }

    private Artifact artifact(String name, String scope, Path path) {
        var artifact = new DefaultArtifact("example", name, "1", scope, "jar", null, new DefaultArtifactHandler("jar"));
        if (path != null) artifact.setFile(path.toFile());
        return artifact;
    }

    private MavenProject project(Artifact... artifacts) {
        var project = new MavenProject();
        project.setArtifacts(new LinkedHashSet<>(List.of(artifacts)));
        return project;
    }

    @Test void snapshotUsesReviewedBytesAndCleansUpWithoutChangingOriginal() throws Exception {
        Path original = fixture("old", "reviewed");
        Path api = fixture("api", "Jakarta API");
        String digest = JakartaBridge.sha256(original);
        var project = project(artifact("old", "runtime", original), artifact("api", "provided", api),
                artifact("test", "test", null));
        Path snapshot;
        try (var selected = ResolvedMigrationInput.select(project, null, ID, digest)) {
            snapshot = selected.snapshot();
            assertEquals(ID, selected.coordinate());
            assertEquals("runtime", selected.scope());
            assertEquals(digest, selected.sha256());
            assertEquals(List.of(api), selected.targets());
            assertFalse(Files.isSameFile(original, snapshot));
            assertEquals("reviewed", Files.readString(snapshot));
            // Deliberately mutate only this synthetic original after the private copy.
            Files.writeString(original, "changed");
            assertEquals(digest, JakartaBridge.sha256(snapshot));
        }
        assertFalse(Files.exists(snapshot));
        assertFalse(Files.exists(snapshot.getParent()));
        assertEquals("changed", Files.readString(original));
    }

    @Test void refusesIncompleteOrAmbiguousProductionTargets() throws Exception {
        Path input = fixture("old", "reviewed");
        Path duplicate = fixture("duplicate", "reviewed");
        String digest = JakartaBridge.sha256(input);
        for (Artifact bad : List.of(artifact("missing", "compile", null),
                artifact("exploded", "runtime", dir), artifact("unknown", "custom", input),
                artifact("alias", "runtime", input), artifact("copy", "provided", duplicate))) {
            assertThrows(IOException.class, () -> ResolvedMigrationInput.select(project(
                    artifact("old", "compile", input), bad), null, ID, digest));
        }
        assertThrows(IOException.class, () -> ResolvedMigrationInput.select(project(
                artifact("old", "system", input)), null, ID, digest));
        assertThrows(IOException.class, () -> ResolvedMigrationInput.select(project(
                artifact("old", "test", input)), null, ID, digest));
    }

    @Test void explicitFileModeDoesNotInspectResolvedModuleSelection() throws Exception {
        Path input = fixture("old", "reviewed");
        assertNull(ResolvedMigrationInput.select(project(artifact("bad", "custom", null)), input, null, null));
        assertThrows(IOException.class, () -> ResolvedMigrationInput.select(
                project(), input, ID, JakartaBridge.sha256(input)));
    }
}
