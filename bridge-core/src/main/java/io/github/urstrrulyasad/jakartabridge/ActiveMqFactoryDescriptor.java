package io.github.urstrrulyasad.jakartabridge;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * The narrowly supported ActiveMQ FactoryFinder format, not a Java ServiceLoader descriptor.
 * Only already non-Jakarta class-valued properties are recognized; no property rewriting.
 */
final class ActiveMqFactoryDescriptor {
    private static final String PREFIX = ServiceDescriptor.PREFIX + "org/apache/activemq/";
    private static final Pattern PATH = Pattern.compile(
            "(?:broker|groups|transport|transport/discoveryagent|transport/logwriters|wireformat)/[a-z0-9]+(?:[+_-][a-z0-9]+)*");
    private static final String IMPLEMENTATION_PREFIX = "org.apache.activemq.";
    private static final int MAX_CONTENT = 8192;

    private ActiveMqFactoryDescriptor() {}

    static boolean matches(String name) {
        return name.startsWith(PREFIX) && name.length() <= PREFIX.length() + 96
                && PATH.matcher(name.substring(PREFIX.length())).matches();
    }

    static boolean valid(byte[] data) { return implementation(data) != null; }

    /** Exact validated implementation binary name, or null for unsupported bytes. */
    static String implementation(byte[] data) {
        if (data.length == 0 || data.length > MAX_CONTENT) return null;
        // An ASCII subset of Java Properties: literal characters and ordinary line endings only.
        for (byte value : data) {
            int c = Byte.toUnsignedInt(value);
            if ((c < 32 || c > 126) && c != '\t' && c != '\r' && c != '\n') return null;
            if (c == '\\') return null; // escape/continuation would require a different parser
        }
        String text = new String(data, StandardCharsets.US_ASCII).replace("\r\n", "\n");
        if (text.indexOf('\r') >= 0 || JakartaBridge.legacyResourceText(text)) return null;
        String found = null;
        for (String line : text.split("\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            // Properties.load accepts many aliases, separators and escaped keys; deliberately
            // accept only the observed single literal class=org.apache.activemq... form.
            if (found != null || !line.startsWith("class=")) return null;
            String implementation = line.substring("class=".length());
            if (!implementation.startsWith(IMPLEMENTATION_PREFIX)
                    || !NamespaceRules.validBinaryName(implementation)) return null;
            found = implementation;
        }
        return found;
    }
}
