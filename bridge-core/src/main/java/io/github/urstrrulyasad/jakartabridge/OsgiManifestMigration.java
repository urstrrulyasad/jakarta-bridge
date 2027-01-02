package io.github.urstrrulyasad.jakartabridge;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

/** Only those unversioned package imports independently evidenced by migrated structural types. */
final class OsgiManifestMigration {
    private static final int MAX_BYTES = 128 * 1024;
    private static final int MAX_CLAUSES = 4096;
    private OsgiManifestMigration() {}

    private record Line(int end, String value, String newline) {}
    private record Header(int start, int end, String name, String value) {}

    static byte[] rewrite(byte[] bytes, Manifest original, Set<String> packages, Set<String> mappings)
            throws IOException {
        if (bytes.length > MAX_BYTES || !original.getEntries().isEmpty()) throw unsupported();
        var expected = new Attributes(original.getMainAttributes());
        if (!"1.0".equals(expected.getValue("Manifest-Version"))
                || !"2".equals(expected.getValue("Bundle-ManifestVersion"))
                || expected.getValue("Bundle-SymbolicName") == null) throw unsupported();

        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        // Parse physical lines as bytes, then decode joined header values strictly,
        // including valid UTF-8 sequences that span a continuation boundary.
        int pos = 0;
        String newline = null;
        var physical = new HashMap<Attributes.Name, Header>();
        boolean terminated = false;
        while (pos < raw.length()) {
            int start = pos;
            Line line = line(raw, pos);
            if (newline == null) newline = line.newline;
            if (!newline.equals(line.newline)) throw unsupported();
            pos = line.end;
            if (line.value.isEmpty()) {
                terminated = true;
                // No named sections, nor any unrecognized data after the main section.
                while (pos < raw.length()) {
                    Line trailing = line(raw, pos);
                    if (!trailing.value.isEmpty() || !newline.equals(trailing.newline)) throw unsupported();
                    pos = trailing.end;
                }
                break;
            }
            int colon = line.value.indexOf(": ");
            if (colon <= 0 || line.value.startsWith(" ")) throw unsupported();
            String name = line.value.substring(0, colon);
            Attributes.Name key = new Attributes.Name(name);
            var value = new StringBuilder(line.value.substring(colon + 2));
            while (pos < raw.length() && raw.charAt(pos) == ' ') {
                Line continuation = line(raw, pos);
                if (!newline.equals(continuation.newline) || continuation.value.length() < 2) throw unsupported();
                value.append(continuation.value.substring(1));
                pos = continuation.end;
            }
            String decoded = StandardCharsets.UTF_8.newDecoder().decode(
                    ByteBuffer.wrap(value.toString().getBytes(StandardCharsets.ISO_8859_1))).toString();
            if (decoded.chars().anyMatch(Character::isISOControl)
                    || physical.put(key, new Header(start, pos, name, decoded)) != null
                    || !decoded.equals(expected.getValue(key))) throw unsupported();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("digest") || lower.equals("signature-version")) throw unsupported();
            if (!key.equals(new Attributes.Name("Import-Package"))
                    && JakartaBridge.legacyResourceText(decoded)) throw unsupported();
        }
        if (!terminated || physical.size() != expected.size()) throw unsupported();

        var key = new Attributes.Name("Import-Package");
        Header imports = physical.get(key);
        if (imports == null || !StandardCharsets.US_ASCII.newEncoder().canEncode(imports.value)) throw unsupported();
        List<String> clauses = OsgiImportReview.split(imports.value, ',');
        if (clauses.isEmpty() || clauses.size() > MAX_CLAUSES) throw unsupported();
        var seen = new HashSet<String>();
        var outputSeen = new HashSet<String>();
        var changes = new TreeSet<String>();
        var rewritten = new ArrayList<String>();
        for (String clause : clauses) {
            List<String> parts = OsgiImportReview.split(clause, ';');
            if (parts.isEmpty()) throw unsupported();
            String name = parts.get(0).trim();
            if (!NamespaceRules.validBinaryName(name) || !seen.add(name) || name.equals("javax.annotation"))
                throw unsupported();
            String mapped = NamespaceRules.binaryName(name);
            if (!mapped.equals(name)) {
                if (parts.size() != 1 || !packages.contains(name)) throw unsupported();
                int offset = clause.indexOf(name);
                rewritten.add(clause.substring(0, offset) + mapped + clause.substring(offset + name.length()));
                changes.add("OSGi unversioned import: " + name + " -> " + mapped);
            } else {
                // Preserve other versioned clauses exactly, but require our small,
                // unambiguous grammar rather than guessing arbitrary directive semantics.
                Set<String> parameters = new HashSet<>();
                for (int i = 1; i < parts.size(); i++) {
                    String parameter = parts.get(i).trim();
                    int equal = parameter.indexOf('=');
                    if (equal < 1) throw unsupported();
                    String attribute = parameter.substring(0, equal).trim();
                    String value = parameter.substring(equal + 1).trim();
                    if (!parameters.add(attribute)) throw unsupported();
                    if (attribute.equals("resolution:")) {
                        if (!value.equals("optional") && !value.equals("mandatory")) throw unsupported();
                    } else if (Set.of("version", "version:Version", "specification-version").contains(attribute)) {
                        if (!OsgiImportReview.validVersion(value)) throw unsupported();
                        if (!parameters.add("version-already-specified")) throw unsupported();
                    } else throw unsupported();
                }
                rewritten.add(clause);
            }
            if (!outputSeen.add(mapped)) throw unsupported();
        }
        if (changes.isEmpty()) return bytes;
        String value = String.join(",", rewritten);
        if (JakartaBridge.legacyResourceText(value)) throw unsupported();
        // Import-Package is ASCII here; physical line width is byte width.
        // Preserve all bytes outside the single header and its continuation lines.
        String folded = fold(imports.name + ": " + value, newline);
        byte[] output = (raw.substring(0, imports.start) + folded + raw.substring(imports.end))
                .getBytes(StandardCharsets.ISO_8859_1);
        if (output.length > MAX_BYTES) throw unsupported();
        var actual = new Manifest(new ByteArrayInputStream(output));
        expected.put(key, value);
        if (!actual.getEntries().isEmpty() || !actual.getMainAttributes().equals(expected)) throw unsupported();
        mappings.addAll(changes);
        return output;
    }

    private static String fold(String text, String newline) {
        var result = new StringBuilder(text.length() + 64);
        int offset = 0;
        while (offset < text.length()) {
            int width = offset == 0 ? 70 : 69;
            int end = Math.min(text.length(), offset + width);
            if (offset != 0) result.append(' ');
            result.append(text, offset, end).append(newline);
            offset = end;
        }
        return result.toString();
    }

    private static Line line(String raw, int start) throws IOException {
        int end = raw.indexOf('\n', start);
        if (end < 0) throw unsupported();
        int contentEnd = end > start && raw.charAt(end - 1) == '\r' ? end - 1 : end;
        String value = raw.substring(start, contentEnd);
        if (value.length() > 72 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0) throw unsupported();
        return new Line(end + 1, value, contentEnd == end ? "\n" : "\r\n");
    }

    private static IOException unsupported() { return new IOException("Unsupported OSGi manifest"); }
}
