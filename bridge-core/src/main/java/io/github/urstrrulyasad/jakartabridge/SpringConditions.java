package io.github.urstrrulyasad.jakartabridge;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Narrow reader for the plain class-list form emitted by Boot's metadata processor. */
final class SpringConditions {
    static final String FILE = "META-INF/spring-autoconfigure-metadata.properties";
    private static final String CONDITION = ".ConditionalOnClass";
    private SpringConditions() {}

    static byte[] rewrite(byte[] data, List<Archive.Entry> entries, Set<String> mappings) {
        if (data.length > 1024 * 1024) throw unsupported();
        String text = new String(data, StandardCharsets.ISO_8859_1);
        // Never let Java Properties escapes or continuations conceal a name.
        if (text.indexOf('\\') >= 0) throw unsupported();
        if (!NamespaceRules.containsLegacy(text)) return data;
        Set<String> classes = new HashSet<>();
        for (var entry : entries) if (entry.name().endsWith(".class")) classes.add(entry.name());
        Set<String> keys = new HashSet<>(), changes = new TreeSet<>();
        StringBuilder result = new StringBuilder(text.length());
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n',start);
            if (end < 0) end = text.length();
            int contentEnd = end > start && text.charAt(end-1) == '\r' ? end-1 : end;
            String line = text.substring(start,contentEnd);
            if (line.length() > 16_384 || line.indexOf('\r') >= 0) throw unsupported();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                result.append(line);
            } else {
                int separator = line.indexOf('=');
                if (separator <= 0) throw unsupported();
                String key = line.substring(0,separator);
                if (!NamespaceRules.validBinaryName(key) || !keys.add(key) || keys.size() > 8192)
                    throw unsupported();
                String value = line.substring(separator + 1);
                result.append(key).append('=');
                if (key.endsWith(CONDITION) && NamespaceRules.containsLegacy(value)) {
                    String owner = key.substring(0,key.length() - CONDITION.length());
                    if (!classes.contains(owner.replace('.','/') + ".class")) throw unsupported();
                    result.append(remap(value, changes));
                } else {
                    result.append(value);
                }
            }
            int next = end < text.length() ? end+1 : end;
            result.append(text, contentEnd, next);
            start = next;
        }
        // Unknown fields, legacy owners, comments and ambiguous text remain blockers.
        if (NamespaceRules.containsLegacy(result.toString())) throw unsupported();
        mappings.addAll(changes);
        return result.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String remap(String value, Set<String> changes) {
        String[] names = value.split(",",-1);
        if (names.length > 256) throw unsupported();
        Set<String> seen = new HashSet<>();
        StringJoiner result = new StringJoiner(",");
        for (String name : names) {
            if (!NamespaceRules.validBinaryName(name)) throw unsupported();
            String mapped = NamespaceRules.binaryName(name);
            if (!seen.add(mapped)) throw unsupported();
            if (!mapped.equals(name)) changes.add(name + " -> " + mapped);
            result.add(mapped);
        }
        return result.toString();
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported Spring Boot condition metadata");
    }
}
