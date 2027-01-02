package io.github.urstrrulyasad.jakartabridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded diagnostics for version-constrained legacy OSGi imports. */
final class OsgiImportReview {
    private static final int MAX_HEADER = 131_072;
    private static final int MAX_DIAGNOSTICS = 64;
    // Deliberately narrower than the OSGi grammar: quote-free version or a
    // quoted simple interval. Unknown syntax still receives the generic blocker.
    private static final String VERSION = "[0-9]+(?:\\.[0-9]+){0,2}(?:\\.[A-Za-z0-9_-]+)?";
    private static final Pattern VERSION_VALUE = Pattern.compile(
            VERSION + "|[\\[(]" + VERSION + "," + VERSION + "[\\])]");
    private OsgiImportReview() {}

    static void explain(String header, Set<String> blockers) {
        if (header == null || header.length() > MAX_HEADER) return;
        List<String> clauses = split(header, ',');
        if (clauses.isEmpty()) return;
        int count = 0;
        for (String clause : clauses) {
            List<String> parts = split(clause, ';');
            if (parts.size() < 2) continue;
            String name = parts.get(0).trim();
            if (!NamespaceRules.validBinaryName(name)
                    || (NamespaceRules.binaryName(name).equals(name) && !name.equals("javax.annotation"))) continue;
            String version = null;
            int versionCount = 0;
            for (int i = 1; i < parts.size(); i++) {
                String parameter = parts.get(i).trim();
                int equals = parameter.indexOf('=');
                if (equals < 0) continue;
                String key = parameter.substring(0, equals).trim();
                if (!key.equals("version") && !key.equals("version:Version")
                        && !key.equals("specification-version")) continue;
                versionCount++;
                String value = parameter.substring(equals + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\""))
                    value = value.substring(1, value.length() - 1);
                if (value.length() <= 128 && VERSION_VALUE.matcher(value).matches()) version = value;
            }
            if (versionCount == 1 && version != null) {
                blockers.add("OSGi import requires explicit target version review: " + name + " " + version);
                if (++count == MAX_DIAGNOSTICS) break;
            }
        }
    }

    static boolean validVersion(String value) {
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2)
            value = value.substring(1, value.length() - 1);
        return value.length() <= 128 && VERSION_VALUE.matcher(value).matches();
    }

    /** Quotes delimit OSGi ranges and directives containing commas/semicolons. */
    static List<String> split(String text, char delimiter) {
        List<String> result = new ArrayList<>();
        boolean quoted = false, escaped = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (quoted && c == '\\') { escaped = true; continue; }
            if (c == '"') quoted = !quoted;
            else if (!quoted && c == delimiter) {
                result.add(text.substring(start, i));
                start = i + 1;
            }
        }
        if (quoted || escaped) return List.of();
        result.add(text.substring(start));
        return result;
    }
}
