package io.github.urstrrulyasad.jakartabridge.gradle;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.gradle.api.artifacts.ArtifactCollection;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** An exact selected module's reviewed bytes, privately snapshotted before migration. */
final class ResolvedInput implements AutoCloseable {
    private static final long MAX_JAR = 128L * 1024 * 1024;
    private static final long MAX_TARGET_BYTES = 256L * 1024 * 1024;
    private static final int MAX_RESOLVED_ARTIFACTS = 4096;
    static final Set<String> PRODUCTION = Set.of("compileClasspath", "runtimeClasspath");

    private final String coordinate, sha256, configuration;
    private final Path original, directory, snapshot;
    private final long size;

    private ResolvedInput(String coordinate, String sha256, String configuration, Path original,
                          Path directory, Path snapshot, long size) {
        this.coordinate = coordinate;
        this.sha256 = sha256;
        this.configuration = configuration;
        this.original = original;
        this.directory = directory;
        this.snapshot = snapshot;
        this.size = size;
    }

    String coordinate() { return coordinate; }
    String sha256() { return sha256; }
    String configuration() { return configuration; }
    Path snapshot() { return snapshot; }

    static ResolvedInput select(Map<String, ArtifactCollection> inputArtifacts, BridgeExtension options) throws IOException {
        String coordinate = options.getInputModuleCoordinate().getOrNull();
        String expected = options.getInputModuleSha256().getOrNull();
        if (coordinate == null && expected == null) return null; // existing explicit file mode
        if (options.getInputJar().isPresent())
            throw new IOException("Choose inputJar or inputModuleCoordinate, not both");
        if (coordinate == null || !coordinate.matches("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+")
                || expected == null || !expected.matches("[0-9a-fA-F]{64}"))
            throw new IOException("Exact inputModuleCoordinate group:artifact:version and reviewed inputModuleSha256 required");
        String hash = expected.toLowerCase(Locale.ROOT);
        String configuration = options.getInputConfiguration().get();
        if (!PRODUCTION.contains(configuration))
            throw new IOException("inputConfiguration must be compileClasspath or runtimeClasspath");
        var collection = inputArtifacts.get(configuration);
        if (collection == null)
            throw new IOException("Cannot resolve production input configuration " + configuration);
        var artifacts = collection.getArtifacts();
        if (artifacts.size() > MAX_RESOLVED_ARTIFACTS)
            throw new IOException("Resolved input artifact count limit");
        var matching = new ArrayList<ResolvedArtifactResult>();
        for (var artifact : artifacts) {
            if (artifact.getId().getComponentIdentifier() instanceof ModuleComponentIdentifier module
                    && coordinate.equals(module.getGroup() + ":" + module.getModule() + ":" + module.getVersion()))
                matching.add(artifact);
        }
        if (matching.size() != 1)
            throw new IOException("Expected exactly one resolved artifact for " + coordinate + " in "
                    + configuration + "; found " + matching.size());
        Path original = matching.get(0).getFile().toPath().toAbsolutePath().normalize();
        if (!original.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                || !Files.isRegularFile(original, LinkOption.NOFOLLOW_LINKS) || Files.size(original) > MAX_JAR)
            throw new IOException("Resolved module is not a bounded local regular JAR");
        Path directory = Files.createTempDirectory("jb-gradle-resolved-");
        Path snapshot = directory.resolve("input.jar");
        boolean complete = false;
        try {
            long count = 0;
            try (InputStream in = Files.newInputStream(original, LinkOption.NOFOLLOW_LINKS);
                 OutputStream out = Files.newOutputStream(snapshot, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1;) {
                    count += n;
                    if (count > MAX_JAR) throw new IOException("Resolved module exceeds JAR size limit");
                    out.write(buffer, 0, n);
                }
            }
            if (!hash.equals(JakartaBridge.sha256(snapshot)))
                throw new IOException("Resolved input SHA-256 differs from reviewed inputModuleSha256");
            // Migrate the validated private snapshot, never a cache path which
            // could change between the digest check and the core's first read.
            ResolvedInput result = new ResolvedInput(coordinate, hash, configuration, original, directory, snapshot, count);
            complete = true;
            return result;
        } finally {
            if (!complete) {
                try { Files.deleteIfExists(snapshot); }
                finally { Files.deleteIfExists(directory); }
            }
        }
    }

    void checkTargets(List<Path> targets) throws IOException {
        long total = 0;
        for (Path target : targets) {
            long targetSize = Files.size(target);
            if (targetSize > MAX_JAR || targetSize > MAX_TARGET_BYTES - total)
                throw new IOException("Resolved-input target classpath size limit");
            total += targetSize;
            if (Files.isSameFile(original, target)
                    || (targetSize == size && sha256.equals(JakartaBridge.sha256(target))))
                throw new IOException("Target classpath contains original resolved input; explicitly select target API JARs");
        }
    }

    @Override public void close() throws IOException {
        try { Files.deleteIfExists(snapshot); }
        finally { Files.deleteIfExists(directory); }
    }
}
