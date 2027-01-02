package io.github.urstrrulyasad.jakartabridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Byte-preserving recognition of the exact historical Servlet 2.3 DTD declaration grammar. */
final class HistoricalServletDtd {
    private static final int MAX_BYTES = 64 * 1024, MAX_DECLARATION = 4096;
    // Fingerprint of approved Servlet 6.0.0 / 6.1.0 bundled web-app_2_3.dtd:
    // exact ordered ELEMENT/ATTLIST declaration text, XML whitespace runs
    // collapsed outside literals (the approved grammar has no quoted literals).
    private static final String GRAMMAR = "0f9b2a025cb77105c5bc705c7052356770b74845b72e0bec7f0a1ed60a753354";
    private static final Pattern LEGACY_COMMENT_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9_$./])javax\\.jms\\.Queue(?![A-Za-z0-9_$./])");
    private HistoricalServletDtd() {}

    static boolean recognizes(String entry, byte[] bytes) {
        if (!(entry.equals("web-app_2_3.dtd") || entry.endsWith("/web-app_2_3.dtd"))
                || bytes.length == 0 || bytes.length > MAX_BYTES) return false;
        for (byte b : bytes) {
            int c = b & 255;
            if (!(c >= 32 && c <= 126) && !space(c)) return false;
        }
        String text = new String(bytes, StandardCharsets.US_ASCII);
        int pos = 0, elements = 0, attributes = 0;
        boolean recognizedLegacyComment = false;
        StringBuilder declarations = new StringBuilder();
        while (pos < text.length()) {
            if (space(text.charAt(pos))) { pos++; continue; }
            if (text.startsWith("<!--", pos)) {
                int end = text.indexOf("-->", pos + 4);
                if (end < 0) return false;
                String comment = text.substring(pos + 4, end);
                if (comment.contains("--") || comment.endsWith("-")) return false;
                var candidate = LEGACY_COMMENT_TOKEN.matcher(comment);
                if (candidate.find()) recognizedLegacyComment = true;
                if (JakartaBridge.legacyResourceText(candidate.replaceAll(""))) return false;
                pos = end + 3;
                continue;
            }
            int keywordEnd;
            if (text.startsWith("<!ELEMENT", pos)) {
                keywordEnd = pos + "<!ELEMENT".length();
                if (++elements > 77) return false;
            } else if (text.startsWith("<!ATTLIST", pos)) {
                keywordEnd = pos + "<!ATTLIST".length();
                if (++attributes > 77) return false;
            } else return false;
            if (keywordEnd == text.length() || !space(text.charAt(keywordEnd))) return false;
            int end = text.indexOf('>', keywordEnd + 1);
            if (end < 0 || end - pos > MAX_DECLARATION) return false;
            // No quotes, entity references/declarations, parameter entities,
            // conditional sections, other markup, or external identifiers.
            var declaration = new StringBuilder(end - pos + 1);
            declaration.append(text, pos, keywordEnd);
            boolean pendingSpace = false;
            for (int i = keywordEnd; i < end; i++) {
                char c = text.charAt(i);
                if (space(c)) { pendingSpace = true; continue; }
                if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || "_-#?*+|,()".indexOf(c) >= 0)) return false;
                if (pendingSpace) declaration.append(' ');
                pendingSpace = false;
                declaration.append(c);
            }
            if (pendingSpace) declaration.append(' ');
            declaration.append('>');
            if (JakartaBridge.legacyResourceText(declaration.toString())) return false;
            if (!declarations.isEmpty()) declarations.append(' ');
            declarations.append(declaration);
            pos = end + 1;
        }
        if (elements != 77 || attributes != 77 || !recognizedLegacyComment) return false;
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(declarations.toString().getBytes(StandardCharsets.US_ASCII)));
            return GRAMMAR.equals(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean space(int c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }
}
