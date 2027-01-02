package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.apache.maven.artifact.*;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ClosureClasspathTest {
    @TempDir Path dir;

    Path fixture(String name, String text) throws IOException {
        return Files.writeString(dir.resolve(name + ".jar"), text);
    }

    Artifact artifact(String name, String scope, Path path) {
        var artifact = new DefaultArtifact("example", name, "1", scope, "jar", null, new DefaultArtifactHandler("jar"));
        if (path != null) artifact.setFile(path.toFile());
        return artifact;
    }

    MavenProject project(Artifact... artifacts) {
        var project = new MavenProject();
        project.setArtifacts(new LinkedHashSet<>(List.of(artifacts)));
        return project;
    }

    @Test void productionScopesSortedAndExactSameResolvedInputIncludedOnce() throws Exception {
        Path input = fixture("input", "candidate");
        Path provided = fixture("provided", "api");
        Path runtime = fixture("runtime", "runtime");
        Path system = fixture("system", "system");
        var selection = ClosureClasspath.select(project(
                artifact("z", "runtime", runtime), artifact("test", "test", null),
                artifact("same", "compile", input), artifact("p", "provided", provided),
                artifact("s", "system", system)), input, null, null);
        assertEquals(List.of(input, provided, system, runtime), selection.paths());
        assertTrue(selection.archives().get(0).coordinate().contains("example:same:jar::1"));
    }

    @Test void refusesUnpackagedUnknownAndMultipleResolvedInputAliases() throws Exception {
        Path input = fixture("input", "candidate");
        for (Artifact bad : List.of(artifact("missing", "compile", null),
                artifact("exploded", "runtime", dir), artifact("unknown", "custom", input)))
            assertThrows(IOException.class, () -> ClosureClasspath.select(project(bad), input, null, null));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project(
                artifact("one", "compile", input), artifact("two", "provided", input)), input, null, null));
    }

    @Test void explicitReplacementRequiresExactCoordinateHashAndDistinctBytes() throws Exception {
        Path input = fixture("input", "candidate");
        Path old = fixture("old", "original");
        Path api = fixture("api", "api");
        String id = "example:old:jar::1";
        String digest = JakartaBridge.sha256(old);
        MavenProject project = project(artifact("old", "compile", old), artifact("api", "provided", api));
        var selection = ClosureClasspath.select(project, input, id, digest);
        assertEquals(List.of(input, api), selection.paths());
        assertEquals(id, selection.replacement().coordinate());
        assertEquals(digest, selection.replacement().sha256());
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, input, id, null));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, input, null, digest));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, input, id, "f".repeat(64)));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, input, "example:other:jar::1", digest));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project(artifact("old", "test", old)), input, id, digest));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, old, id, digest));
        assertThrows(IOException.class, () -> ClosureClasspath.select(project, fixture("copy", "original"), id, digest));
    }

    @Test void replacementCannotLeaveAnotherAliasOrByteIdenticalCopy() throws Exception {
        Path input = fixture("input", "candidate");
        Path old = fixture("old", "original");
        Path copy = fixture("copy", "original");
        String digest = JakartaBridge.sha256(old);
        String id = "example:old:jar::1";
        assertThrows(IOException.class, () -> ClosureClasspath.select(project(
                artifact("old", "compile", old), artifact("other", "runtime", old)), input, id, digest));
        var selection = ClosureClasspath.select(project(
                artifact("old", "compile", old), artifact("other", "runtime", copy)), input, id, digest);
        assertEquals(List.of(input, copy), selection.paths());
        var result = new StructuralClosure.Result(17,
                List.of(new StructuralClosure.Input(1, JakartaBridge.sha256(input), 1),
                        new StructuralClosure.Input(2, digest, 1)),
                0, 0, 0, List.of(), List.of());
        assertThrows(IOException.class, () -> selection.verifyReplacement(result));
        var clean = new StructuralClosure.Result(17, List.of(result.inputs().get(0)), 0, 0, 0, List.of(), List.of());
        selection.verifyReplacement(clean);
        Files.writeString(old, "changed");
        assertThrows(IOException.class, () -> selection.verifyReplacement(clean));
    }
}
