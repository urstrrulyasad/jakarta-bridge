package io.github.urstrrulyasad.jakartabridge.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.maven.project.MavenProject;

/** Keep test-only artifacts out even if a preceding lifecycle goal resolved test scope. */
final class ResolvedClasspath {
    private static final Set<String> PRODUCTION = Set.of("compile", "runtime", "provided", "system");
    private ResolvedClasspath() {}

    static List<Path> production(MavenProject project, Path input) throws IOException {
        var result = new ArrayList<Path>();
        for (var artifact : project.getArtifacts()) {
            if (artifact.getScope() == null || !PRODUCTION.contains(artifact.getScope())) continue;
            var file = artifact.getFile();
            if (file != null && file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar")
                    && !Files.isSameFile(input, file.toPath())) result.add(file.toPath());
        }
        return result;
    }
}
