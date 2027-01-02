package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.project.MavenProject;

/** Explicit candidate and strictly selected packaged production dependencies. */
final class ClosureClasspath {
    private static final Set<String> PRODUCTION = Set.of("compile", "runtime", "provided", "system");

    record Archive(String coordinate, Path path) {}
    record Replacement(String coordinate, Path path, String sha256) {}
    record Selection(List<Archive> archives, Replacement replacement) {
        Selection { archives = List.copyOf(archives); }

        List<Path> paths() { return archives.stream().map(Archive::path).toList(); }

        void verifyReplacement(StructuralClosure.Result result) throws IOException {
            if (replacement == null) return;
            if (!replacement.sha256().equals(JakartaBridge.sha256(replacement.path())))
                throw new IOException("Replaced dependency changed during closure check");
            if (result.inputs().stream().anyMatch(input -> input.sha256().equals(replacement.sha256())))
                throw new IOException("Replaced dependency bytes remain in the inspected classpath");
        }
    }

    private ClosureClasspath() {}

    private static String coordinate(Artifact artifact) {
        return artifact.getGroupId() + ":" + artifact.getArtifactId() + ":" + artifact.getType() + ":"
                + Objects.toString(artifact.getClassifier(), "") + ":" + artifact.getVersion();
    }

    private static boolean jarDependency(Artifact artifact) {
        var handler = artifact.getArtifactHandler();
        return "jar".equals(artifact.getType()) || "test-jar".equals(artifact.getType())
                || (handler != null && "jar".equalsIgnoreCase(handler.getExtension()))
                || (artifact.getFile() != null
                    && artifact.getFile().getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
    }

    static Selection select(MavenProject project, Path candidate, String replaces, String replacedSha256)
            throws IOException {
        boolean requested = replaces != null;
        if (requested != (replacedSha256 != null) || (requested && (replaces.isBlank()
                || !replacedSha256.matches("[0-9a-fA-F]{64}"))))
            throw new IOException("Specify both jakartaBridge.replaces and jakartaBridge.replacedSha256");
        Path input = candidate.toRealPath();
        if (!Files.isRegularFile(input)) throw new IOException("Closure input must be a regular JAR");
        String inputLabel = "explicit input";
        String inputCoordinate = null;
        List<Archive> dependencies = new ArrayList<>();
        Set<String> seenCoordinates = new HashSet<>();
        Replacement replacement = null;
        // Closure does not model runtime precedence; lexical coordinate order yields stable archive IDs.
        var artifacts = project.getArtifacts().stream()
                .sorted(Comparator.comparing(ClosureClasspath::coordinate)).toList();
        for (Artifact artifact : artifacts) {
            String scope = artifact.getScope();
            if ("test".equals(scope)) continue;
            String id = coordinate(artifact);
            if (scope == null || !PRODUCTION.contains(scope))
                throw new IOException("Unknown resolved dependency scope: " + id);
            if (!seenCoordinates.add(id))
                throw new IOException("Duplicate resolved dependency coordinate: " + id);
            if (!jarDependency(artifact)) {
                // Maven metadata-only dependencies are not Java classpath providers.
                // Refuse uncertain/non-JAR classpath entries rather than silently omitting them.
                var handler = artifact.getArtifactHandler();
                if (handler == null || handler.isAddedToClasspath())
                    throw new IOException("Unsupported non-JAR production classpath entry: " + id);
                continue;
            }
            var file = artifact.getFile();
            if (file == null || !file.isFile() || !file.getName().toLowerCase(Locale.ROOT).endsWith(".jar"))
                throw new IOException("Production dependency is not a packaged JAR: " + id);
            Path path = file.toPath().toRealPath();
            if (requested && id.equals(replaces)) {
                String expected = replacedSha256.toLowerCase(Locale.ROOT);
                if (Files.isSameFile(input, path) || !expected.equals(JakartaBridge.sha256(path))
                        || expected.equals(JakartaBridge.sha256(input)))
                    throw new IOException("Replacement must identify the exact original SHA-256 and distinct candidate bytes");
                replacement = new Replacement(id, path, expected);
                continue;
            }
            if (Files.isSameFile(input, path)) {
                if (inputCoordinate != null)
                    throw new IOException("Multiple resolved dependency coordinates identify the explicit input");
                inputCoordinate = id;
                continue;
            }
            dependencies.add(new Archive(id, path));
        }
        if (requested && replacement == null)
            throw new IOException("Replacement coordinate is not one resolved production JAR: " + replaces);
        if (replacement != null) {
            for (Archive dependency : dependencies)
                if (Files.isSameFile(dependency.path(), replacement.path()))
                    throw new IOException("Replaced dependency remains under another resolved coordinate");
        }
        if (inputCoordinate != null) inputLabel += " (resolved as " + inputCoordinate + ")";
        var archives = new ArrayList<Archive>();
        archives.add(new Archive(inputLabel, input));
        archives.addAll(dependencies);
        // Do not deduplicate different resolved archives by digest; ambiguity is a failure.
        return new Selection(archives, replacement);
    }
}
