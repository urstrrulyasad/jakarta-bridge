package io.github.urstrrulyasad.jakartabridge;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/** Migrate standard Bean Validation bundle keys without changing translated message bytes. */
final class ValidationMessageBundle {
    private static final int MAX_BYTES = 256 * 1024;
    private static final Pattern FILE = Pattern.compile("ValidationMessages(?:_[A-Za-z0-9]{1,16}){0,3}\\.properties");
    private static final Pattern KEY = Pattern.compile(
            "\\A([ \\t\\f]*)(javax\\.validation\\.constraints\\.[A-Za-z]+\\.message)(?=[ \\t\\f]*[=:])");
    private ValidationMessageBundle() {}

    static boolean matches(String path) {
        return FILE.matcher(path.substring(path.lastIndexOf('/') + 1)).matches();
    }

    static byte[] rewrite(byte[] bytes, Set<String> mappings) {
        if (bytes.length > MAX_BYTES) throw unsupported();
        try {
            var original = parse(bytes);
            if (!original.legacy) return bytes;
            if (original.duplicate) throw unsupported();
            // Properties can be encoded as Latin-1 or UTF-8 (ResourceBundle on
            // newer JDKs). This reversible byte view changes ASCII keys only.
            String raw = new String(bytes, StandardCharsets.ISO_8859_1);
            var result = new StringBuilder(raw.length() + 256);
            Set<String> changes = new HashSet<>();
            for (int start = 0; start < raw.length();) {
                int end = start;
                while (end < raw.length() && raw.charAt(end) != '\r' && raw.charAt(end) != '\n') end++;
                String line = raw.substring(start, end);
                int backslashes = 0;
                for (int i = line.length() - 1; i >= 0 && line.charAt(i) == '\\'; i--) backslashes++;
                if ((backslashes & 1) != 0) throw unsupported(); // uncertain physical/logical key boundary
                var key = KEY.matcher(line);
                if (key.find()) {
                    String from = key.group(2);
                    String to = NamespaceRules.validationBundleKey(from);
                    if (!from.equals(to)) {
                        line = line.substring(0, key.start(2)) + to + line.substring(key.end(2));
                        changes.add("Validation bundle key: " + from + " -> " + to);
                    }
                }
                result.append(line);
                while (end < raw.length() && (raw.charAt(end) == '\r' || raw.charAt(end) == '\n'))
                    result.append(raw.charAt(end++));
                start = end;
            }
            if (changes.isEmpty()) throw unsupported();
            byte[] output = result.toString().getBytes(StandardCharsets.ISO_8859_1);
            var migrated = parse(output);
            if (migrated.legacy || migrated.duplicate || !expected(original).equals(migrated))
                throw unsupported();
            // A second semantic comparison covers ResourceBundle's UTF-8 path.
            // Invalid UTF-8 leaves only the ISO-8859-1 interpretation relevant.
            String beforeUtf8 = utf8(bytes);
            String afterUtf8 = utf8(output);
            if ((beforeUtf8 == null) != (afterUtf8 == null)) throw unsupported();
            if (beforeUtf8 != null) {
                var before = new TrackedProperties();
                before.load(new StringReader(beforeUtf8));
                var after = new TrackedProperties();
                after.load(new StringReader(afterUtf8));
                if (before.duplicate || after.duplicate || after.legacy || !expected(before).equals(after))
                    throw unsupported();
            }
            mappings.addAll(changes);
            return output;
        } catch (Exception failure) {
            throw unsupported();
        }
    }

    private static TrackedProperties parse(byte[] bytes) throws java.io.IOException {
        var result = new TrackedProperties();
        result.load(new ByteArrayInputStream(bytes));
        return result;
    }

    private static Map<Object, Object> expected(Properties original) {
        Map<Object, Object> result = new HashMap<>();
        for (var entry : original.entrySet()) {
            String key = NamespaceRules.validationBundleKey((String) entry.getKey());
            if (result.put(key, entry.getValue()) != null) throw unsupported();
        }
        return result;
    }

    private static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** Record duplicate keys and decoded legacy content, including entries overwritten later. */
    private static final class TrackedProperties extends Properties {
        boolean duplicate, legacy;
        @Override public synchronized Object put(Object key, Object value) {
            duplicate |= containsKey(key);
            legacy |= legacyValue((String) key) || legacyValue((String) value);
            return super.put(key, value);
        }
    }

    private static boolean legacyValue(String value) {
        return NamespaceRules.containsLegacy(value) || value.contains("java.sun.com/xml/ns/j2ee")
                || value.contains("java.sun.com/xml/ns/javaee") || value.contains("xmlns.jcp.org/xml/ns/javaee")
                || value.contains("java.sun.com/xml/ns/persistence") || value.contains("xmlns.jcp.org/xml/ns/persistence");
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported validation message bundle");
    }
}
