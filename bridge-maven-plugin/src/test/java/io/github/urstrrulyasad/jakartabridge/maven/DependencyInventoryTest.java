package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.ScanInventory;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.apache.maven.artifact.*;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DependencyInventoryTest {
    @TempDir Path dir;
    private final SystemStreamLog log = new SystemStreamLog();

    private Artifact dependency(String name, String scope, Path path) {
        var a = new DefaultArtifact("example", name, "1", scope, "jar", null, new DefaultArtifactHandler("jar"));
        if (path != null) a.setFile(path.toFile());
        return a;
    }

    private Path jar(String name, String entry) throws IOException {
        Path path = dir.resolve(name);
        try (var out = new JarOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new JarEntry(entry));
            out.write("example.Handler\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return path;
    }

    @Test void orderIndependentAndPathFreeIncludingResourceOnlyMappings() throws Exception {
        var legacy = jar("local-secret.jar", "META-INF/services/javax.servlet.Filter");
        var blocked = jar("other.jar", "META-INF/quo\"ted.SF");
        var items = new ArrayList<>(List.of(dependency("b", "runtime", legacy),
                dependency("a", "compile", legacy), dependency("c", "test", blocked)));
        Path report = dir.resolve("first.json");
        assertEquals(new ScanInventory.Summary(0, 2, 1, 0, 0, 0),
                DependencyInventory.scan(items, "all", report, log));
        Collections.reverse(items);
        Path second = dir.resolve("second.json");
        DependencyInventory.scan(items, "all", second, log);
        assertEquals(-1, Files.mismatch(report, second));
        var text = Files.readString(report);
        assertTrue(text.contains("\"sameContentAs\":\"example:a:jar::1\""));
        assertTrue(text.contains("javax.servlet.Filter -> jakarta.servlet.Filter"));
        assertTrue(text.contains("quo\\\"ted.SF"));
        assertFalse(text.contains("local-secret"));
        assertFalse(text.contains(dir.toString()));
    }

    @Test void productionIncludesProvidedButNotTestsAndRuntimeExcludesBoth() throws Exception {
        var items = List.of(dependency("clean","compile",jar("clean.jar","notes")),
                dependency("provided","provided",jar("api.jar","META-INF/other.SF")),
                dependency("test","test",null));
        assertEquals(new ScanInventory.Summary(1,0,1,0,1,0),
                DependencyInventory.scan(items, "production", null, log));
        assertEquals(new ScanInventory.Summary(1,0,0,0,2,0),
                DependencyInventory.scan(items, "runtime", null, log));
        assertEquals(new ScanInventory.Summary(1,0,1,1,0,0),
                DependencyInventory.scan(items, "all", null, log));
        assertThrows(IllegalArgumentException.class, () -> DependencyInventory.scan(items, "typo", null, log));
    }

    @Test void productionLinkageFiltersAlreadyResolvedTestArtifactsAndInput() throws Exception {
        Path input = jar("input.jar", "notes");
        Path provided = jar("provided.jar", "notes");
        Path runtime = jar("runtime.jar", "notes");
        Path test = jar("test.jar", "notes");
        var project = new org.apache.maven.project.MavenProject();
        project.setArtifacts(new LinkedHashSet<>(List.of(
                dependency("provided", "provided", provided),
                dependency("runtime", "runtime", runtime),
                dependency("input", "compile", input),
                dependency("test", "test", test))));
        assertEquals(Set.of(provided, runtime),
                Set.copyOf(ResolvedClasspath.production(project, input)));
    }

    @Test void missingReactorAndUnreadableJarsAreNotClean() throws Exception {
        Path invalid = Files.writeString(dir.resolve("private.jar"), "invalid");
        var items = List.of(dependency("one","compile",dir), dependency("two","runtime",invalid),
                dependency("three","compile",null),dependency("four","compile",dir.resolve("absent.jar")));
        Path report = dir.resolve("report.json");
        var summary = DependencyInventory.scan(items, "all", report, log);
        assertTrue(summary.requiresReview());
        assertEquals(4, summary.incomplete());
        assertFalse(Files.readString(report).contains("private.jar"));
    }

    @Test void noOverwriteAndNoPartialOutput() throws Exception {
        Path existing = Files.writeString(dir.resolve("result"),"keep");
        assertThrows(IOException.class, () -> DependencyInventory.scan(List.of(), "all", existing, log));
        assertEquals("keep",Files.readString(existing));
        Path missing = dir.resolve("absent/report.json");
        assertThrows(IOException.class, () -> DependencyInventory.scan(List.of(), "all", missing, log));
        assertFalse(Files.exists(missing));
        var empty = dir.resolve("empty.json");
        assertFalse(DependencyInventory.scan(List.of(), "all", empty, log).requiresReview());
        try (var paths = Files.list(dir)) { assertEquals(2, paths.count()); }
    }
}
