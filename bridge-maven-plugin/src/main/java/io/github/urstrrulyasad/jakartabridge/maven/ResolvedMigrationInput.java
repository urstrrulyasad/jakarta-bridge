package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.project.MavenProject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** A reviewed resolved production module, snapshotted before migration. The graph is unchanged. */
final class ResolvedMigrationInput implements AutoCloseable {
    private static final Set<String> PRODUCTION = Set.of("compile", "runtime", "provided", "system");
    private static final long MAX_JAR = 128L * 1024 * 1024;
    private static final long MAX_TARGET_BYTES = 256L * 1024 * 1024;
    private static final int MAX_ARTIFACTS = 4096;
    private static final int MAX_TARGETS = 256;

    private final String coordinate, sha256, scope;
    private final Path directory, snapshot;
    private final List<Path> targets;

    private ResolvedMigrationInput(String coordinate, String sha256, String scope,
                                   Path directory, Path snapshot, List<Path> targets) {
        this.coordinate = coordinate;
        this.sha256 = sha256;
        this.scope = scope;
        this.directory = directory;
        this.snapshot = snapshot;
        this.targets = List.copyOf(targets);
    }

    String coordinate() { return coordinate; }
    String sha256() { return sha256; }
    String scope() { return scope; }
    Path snapshot() { return snapshot; }
    List<Path> targets() { return targets; }

    private static String id(Artifact artifact) {
        return artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getType() + ":"
                + Objects.toString(artifact.getClassifier(), "") + ":" + artifact.getVersion();
    }

    private static boolean isJar(Artifact artifact) {
        var handler = artifact.getArtifactHandler();
        return "jar".equals(artifact.getType()) || "test-jar".equals(artifact.getType())
                || (handler != null && "jar".equalsIgnoreCase(handler.getExtension()))
                || (artifact.getFile() != null && artifact.getFile().getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
    }

    static ResolvedMigrationInput select(MavenProject project, Path explicit, String coordinate, String reviewed)
            throws IOException {
        if (coordinate == null && reviewed == null) return null;
        if (explicit != null) throw new IOException("Choose jakartaBridge.input or jakartaBridge.inputCoordinate, not both");
        if (coordinate == null || !coordinate.matches("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]*:[A-Za-z0-9_.-]+")
                || reviewed == null || !reviewed.matches("[0-9a-fA-F]{64}"))
            throw new IOException("Exact jakartaBridge.inputCoordinate group:artifact:type:classifier:version and reviewed jakartaBridge.inputSha256 required");
        String expected = reviewed.toLowerCase(Locale.ROOT);
        var artifacts = project.getArtifacts();
        if (artifacts.size() > MAX_ARTIFACTS) throw new IOException("Resolved artifact count limit exceeded");
        Set<String> seen = new HashSet<>();
        List<Path> targets = new ArrayList<>();
        Path original = null;
        String scope = null;
        long total = 0;
        for (Artifact artifact : artifacts) {
            if ("test".equals(artifact.getScope())) continue;
            String id = id(artifact);
            if (artifact.getScope() == null || !PRODUCTION.contains(artifact.getScope()))
                throw new IOException("Unknown resolved dependency scope: " + id);
            if (!seen.add(id)) throw new IOException("Duplicate resolved dependency coordinate: " + id);
            boolean selected = coordinate.equals(id);
            if (!isJar(artifact)) {
                var handler = artifact.getArtifactHandler();
                if (selected || handler == null || handler.isAddedToClasspath())
                    throw new IOException("Unsupported non-JAR production dependency: " + id);
                continue;
            }
            var file = artifact.getFile();
            Path path = file == null ? null : file.toPath().toAbsolutePath().normalize();
            if (path == null || !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_JAR)
                throw new IOException("Production dependency is not a bounded local regular JAR: " + id);
            if (selected) {
                if ("system".equals(artifact.getScope()))
                    throw new IOException("Resolved module input cannot use a system-path dependency");
                original = path;
                scope = artifact.getScope();
            } else {
                long size = Files.size(path);
                if (targets.size() == MAX_TARGETS || size > MAX_TARGET_BYTES - total)
                    throw new IOException("Resolved production target classpath size limit exceeded");
                total += size;
                targets.add(path);
            }
        }
        if (original == null) throw new IOException("Input coordinate is not one resolved production JAR: " + coordinate);
        Path directory = Files.createTempDirectory("jb-maven-resolved-");
        Path snapshot = directory.resolve("input.jar");
        boolean complete = false;
        try {
            long count = 0;
            try (var in = Files.newInputStream(original, LinkOption.NOFOLLOW_LINKS);
                 var out = Files.newOutputStream(snapshot, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if ((count += n) > MAX_JAR) throw new IOException("Resolved module exceeds JAR size limit");
                    out.write(buffer, 0, n);
                }
            }
            if (!expected.equals(JakartaBridge.sha256(snapshot)))
                throw new IOException("Resolved input SHA-256 differs from reviewed jakartaBridge.inputSha256");
            for (Path target : targets) {
                if (Files.isSameFile(original, target)
                        || (Files.size(target) == count && expected.equals(JakartaBridge.sha256(target))))
                    throw new IOException("Original resolved input remains on production target classpath under another coordinate");
            }
            var result = new ResolvedMigrationInput(coordinate, expected, scope, directory, snapshot, targets);
            complete = true;
            return result;
        } finally {
            if (!complete) {
                try { Files.deleteIfExists(snapshot); }
                finally { Files.deleteIfExists(directory); }
            }
        }
    }

    @Override public void close() throws IOException {
        try { Files.deleteIfExists(snapshot); }
        finally { Files.deleteIfExists(directory); }
    }
}
