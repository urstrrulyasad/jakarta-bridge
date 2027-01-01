package io.github.urstrrulyasad.jakartabridge;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** The flat classpath ServiceLoader grammar. Keep comments, whitespace and line endings intact. */
final class ServiceDescriptor {
    static final String PREFIX = "META-INF/services/";
    private ServiceDescriptor() {}

    static byte[] providers(byte[] data, UnaryOperator<String> map, Consumer<String> invalid)
            throws CharacterCodingException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        StringBuilder output = new StringBuilder();
        int copied = 0;
        int count = 0;
        for (int start = 0; start < text.length();) {
            int end = start;
            while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') end++;
            int first = start;
            while (first < end && whitespace(text.charAt(first))) first++;
            int last = first;
            while (last < end && text.charAt(last) != '#') last++;
            while (last > first && whitespace(text.charAt(last - 1))) last--;
            if (last > first) {
                if (++count > Archive.MAX_ENTRIES) {
                    invalid.accept("Excessive service providers");
                    break;
                }
                String provider = text.substring(first, last);
                if (!NamespaceRules.validBinaryName(provider)) {
                    invalid.accept("Invalid service provider");
                    break;
                }
                String replacement = map.apply(provider);
                if (!provider.equals(replacement)) {
                    output.append(text, copied, first).append(replacement);
                    copied = last;
                }
            }
            start = end + 1;
        }
        return copied == 0 ? data : output.append(text, copied, text.length()).toString().getBytes(StandardCharsets.UTF_8);
    }

    private static boolean whitespace(char c) { return c == ' ' || c == '\t'; }
}
