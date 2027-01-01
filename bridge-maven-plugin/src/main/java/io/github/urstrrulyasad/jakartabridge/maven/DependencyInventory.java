package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.logging.Log;

/** One stable, path-independent row per selected resolved JAR, including unsuccessful scans. */
final class DependencyInventory {
    private DependencyInventory() {}

    record Summary(int noMapping, int migrate, int review, int incomplete, int excluded, int nonJar) {
        boolean requiresReview() { return migrate + review + incomplete != 0; }
    }

    static Summary scan(Collection<Artifact> artifacts, String scope, Path output, Log log) throws IOException {
        if (!Set.of("all", "production", "runtime").contains(scope))
            throw new IllegalArgumentException("scanScope must be all, production or runtime");
        if (output == null) return inspect(artifacts, scope, Writer.nullWriter(), log, false);
        Path dest = output.toAbsolutePath().normalize();
        if (!Files.isDirectory(dest.getParent()) || Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("scanReport must be a new file in an existing directory");
        Path staging = Files.createTempFile(dest.getParent(), ".jakarta-scan-", ".tmp");
        try {
            Summary summary;
            try (var writer = Files.newBufferedWriter(staging)) {
                summary = inspect(artifacts, scope, writer, log, true);
            }
            // Race-free create without replacing or following any destination link.
            Files.createLink(dest, staging);
            return summary;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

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

    private static Summary inspect(Collection<Artifact> artifacts, String filter, Writer out, Log log,
                                   boolean reporting) throws IOException {
        int clean=0, migrate=0, review=0, incomplete=0, excluded=0, nonJar=0;
        var bridge = new JakartaBridge();
        var first = new HashMap<String,String>();
        out.write("{\"schemaVersion\":1,\"scanScope\":" + quote(filter) + ",\"artifacts\":[");
        boolean comma = false;
        for (var a : artifacts.stream().sorted(Comparator.comparing(DependencyInventory::coordinate)
                .thenComparing(a -> Objects.toString(a.getScope(), "compile"))).toList()) {
            String scope = Objects.toString(a.getScope(), "compile");
            if (!included(filter, scope)) { excluded++; continue; }
            File file = a.getFile();
            boolean jar = file != null && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar");
            if (!jar && !"jar".equals(a.getType()) && !"test-jar".equals(a.getType())
                    && (a.getArtifactHandler() == null || !"jar".equals(a.getArtifactHandler().getExtension()))) {
                nonJar++; continue;
            }
            String id = coordinate(a);
            JakartaBridge.Report report = null;
            if (jar && file.isFile()) {
                try { report = bridge.scan(file.toPath()); }
                catch (IOException | RuntimeException ignored) {
                    // Exceptions can contain absolute local paths. Retain only a fixed diagnostic.
                }
            }
            String action;
            if (report == null) {
                action = "INCOMPLETE"; incomplete++;
                log.warn(id + " [" + scope + "]: JAR missing, not packaged or unreadable");
            } else {
                if (!report.eligible()) { action = "REVIEW"; review++; }
                else if (!report.mappings().isEmpty()) { action = "MIGRATE"; migrate++; }
                else { action = "NO_MAPPING"; clean++; }
                if (!action.equals("NO_MAPPING")) {
                    log.info(id + " [" + scope + "] " + action + " candidates=" + report.changedClasses()
                            + " blockers=" + report.blockers());
                    report.mappings().forEach(m -> log.info("  " + m));
                }
            }
            if (!reporting) continue;
            if (comma) out.write(",");
            comma = true;
            out.write("\n{\"coordinate\":" + quote(id) + ",\"scope\":" + quote(scope)
                    + ",\"action\":" + quote(action));
            if (report != null) {
                String duplicate = first.putIfAbsent(report.sha256(), id);
                out.write(",\"sha256\":" + quote(report.sha256()) + ",\"classes\":" + report.classes()
                        + ",\"changedClasses\":" + report.changedClasses());
                if (duplicate != null) out.write(",\"sameContentAs\":" + quote(duplicate));
                details(out, "mappings", report.mappings());
                details(out, "blockers", report.blockers());
            }
            out.write("}");
        }
        var result = new Summary(clean, migrate, review, incomplete, excluded, nonJar);
        out.write("\n],\"summary\":{\"noMapping\":" + clean + ",\"migrate\":" + migrate
                + ",\"review\":" + review + ",\"incomplete\":" + incomplete
                + ",\"excluded\":" + excluded + ",\"nonJar\":" + nonJar
                + ",\"requiresReview\":" + result.requiresReview() + "}}\n");
        return result;
    }

    private static void details(Writer out, String key, Collection<String> entries) throws IOException {
        out.write(",\"" + key + "Count\":" + entries.size() + ",\"" + key + "\":[");
        int count = 0;
        for (String entry : entries) {
            if (count == 100) break;
            if (count++ != 0) out.write(",");
            out.write(quote(entry.length() <= 1024 ? entry : entry.substring(0, 1024) + "…"));
        }
        out.write("]");
    }

    private static String quote(String value) {
        StringBuilder escaped = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '\\') escaped.append('\\').append(ch);
            else if (ch < 32 || Character.isSurrogate(ch)) escaped.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            else escaped.append(ch);
        }
        return escaped.append('"').toString();
    }
}
