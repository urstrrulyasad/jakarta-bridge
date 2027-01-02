package io.github.urstrrulyasad.jakartabridge;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Shared build-adapter reporting. No dependency resolution, class loading or modification. */
public final class ScanInventory {
    private ScanInventory() {}

    /** The caller supplies a path-free display coordinate. Null jar denotes missing input. */
    public record Input(String coordinate, String scope, Path jar) {
        public Input {
            if (coordinate == null || coordinate.isBlank() || scope == null || scope.isBlank())
                throw new IllegalArgumentException("Dependency identity required");
        }
    }
    public enum Action { NO_MAPPING, MIGRATE, REVIEW, INCOMPLETE }
    /** An INCOMPLETE result has no report. */
    public record Row(Input input, Action action, JakartaBridge.Report report) {}
    public record Summary(int noMapping, int migrate, int review, int incomplete, int excluded, int nonJar) {
        public boolean requiresReview() { return migrate + review + incomplete != 0; }
    }

    /** Stream one row at a time. A null output is log-only. Do not log untrusted local paths. */
    public static Summary scan(Collection<Input> inputs, String scope, int excluded, int nonJar,
                               Path output, Consumer<Row> listener) throws IOException {
        if (scope == null || scope.isBlank() || excluded < 0 || nonJar < 0)
            throw new IllegalArgumentException("Invalid inventory metadata");
        Objects.requireNonNull(listener);
        if (output == null) return inspect(inputs, scope, excluded, nonJar, Writer.nullWriter(), listener, false);
        Path dest = output.toAbsolutePath().normalize();
        if (!Files.isDirectory(dest.getParent()) || Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("scanReport must be a new file in an existing directory");
        Path staging = Files.createTempFile(dest.getParent(), ".jakarta-scan-", ".tmp");
        try {
            Summary summary;
            try (var writer = Files.newBufferedWriter(staging)) {
                summary = inspect(inputs, scope, excluded, nonJar, writer, listener, true);
            }
            // Race-free create without replacing or following any destination link.
            Files.createLink(dest, staging);
            return summary;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static Summary inspect(Collection<Input> inputs, String filter, int excluded, int nonJar,
                                   Writer out, Consumer<Row> listener, boolean reporting) throws IOException {
        int clean=0, migrate=0, review=0, incomplete=0;
        var bridge = new JakartaBridge();
        var first = new HashMap<String,String>();
        out.write("{\"schemaVersion\":1,\"scanScope\":" + quote(filter) + ",\"artifacts\":[");
        boolean comma = false;
        for (var input : inputs.stream().sorted(Comparator.comparing(Input::coordinate)
                .thenComparing(Input::scope)).toList()) {
            String id = input.coordinate(), scope = input.scope();
            JakartaBridge.Report report = null;
            if (input.jar() != null && Files.isRegularFile(input.jar(), LinkOption.NOFOLLOW_LINKS)) {
                try { report = bridge.scan(input.jar()); }
                catch (IOException | RuntimeException ignored) {
                    // Never copy exception details, which can include the absolute input path.
                }
            }
            Action action;
            if (report == null) { action = Action.INCOMPLETE; incomplete++; }
            else if (!report.eligible()) { action = Action.REVIEW; review++; }
            else if (!report.mappings().isEmpty()) { action = Action.MIGRATE; migrate++; }
            else { action = Action.NO_MAPPING; clean++; }
            listener.accept(new Row(input, action, report));
            if (!reporting) continue;
            if (comma) out.write(",");
            comma = true;
            out.write("\n{\"coordinate\":" + quote(id) + ",\"scope\":" + quote(scope)
                    + ",\"action\":" + quote(action.name()));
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
