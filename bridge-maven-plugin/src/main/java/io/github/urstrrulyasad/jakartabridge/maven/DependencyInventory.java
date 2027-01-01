package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.ScanInventory;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.logging.Log;

/** One stable, path-independent row per selected resolved JAR, including unsuccessful scans. */
final class DependencyInventory {
    private DependencyInventory() {}

    private static boolean included(String filter, String scope) {
        return switch (filter) {
            case "production" -> !"test".equals(scope);
            case "runtime" -> "compile".equals(scope) || "runtime".equals(scope);
            default -> true;
        };
    }

    private static String coordinate(Artifact a) {
        return a.getGroupId() + ":" + a.getArtifactId() + ":" + a.getType() + ":"
                + Objects.toString(a.getClassifier(), "") + ":" + a.getVersion();
    }

    static ScanInventory.Summary scan(Collection<Artifact> artifacts, String scope, Path output, Log log)
            throws IOException {
        if (!Set.of("all", "production", "runtime").contains(scope))
            throw new IllegalArgumentException("scanScope must be all, production or runtime");
        var inputs = new ArrayList<ScanInventory.Input>();
        int nonJar = 0, excluded = 0;
        for (var a : artifacts) {
            String resolved = Objects.toString(a.getScope(), "compile");
            if (!included(scope, resolved)) { excluded++; continue; }
            File file = a.getFile();
            boolean jar = file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar");
            if (!jar && !"jar".equals(a.getType()) && !"test-jar".equals(a.getType())
                    && (a.getArtifactHandler() == null || !"jar".equals(a.getArtifactHandler().getExtension()))) {
                nonJar++; continue;
            }
            inputs.add(new ScanInventory.Input(coordinate(a), resolved, jar ? file.toPath() : null));
        }
        return ScanInventory.scan(inputs, scope, excluded, nonJar, output, row -> {
            String label = row.input().coordinate() + " [" + row.input().scope() + "]";
            var report = row.report();
            if (report == null) log.warn(label + ": JAR missing, not packaged or unreadable");
            else if (row.action() != ScanInventory.Action.NO_MAPPING) {
                log.info(label + " " + row.action() + " candidates=" + report.changedClasses()
                        + " blockers=" + report.blockers());
                report.mappings().forEach(m -> log.info("  " + m));
            }
        });
    }
}
