package io.github.urstrrulyasad.jakartabridge;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Minimal named, metadata-complete Servlet 3.0/4.0 fragment shared with Servlet 5.0. */
final class WebFragmentDescriptor {
    private static final String OLD = "http://java.sun.com/xml/ns/javaee";
    private static final String JCP = "http://xmlns.jcp.org/xml/ns/javaee";
    private static final String TARGET = "https://jakarta.ee/xml/ns/jakartaee";
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final int MAX_BYTES = 256 * 1024;
    // The optional encoding declaration is intentionally restricted to these
    // two ASCII-compatible encodings. No inferred charset or BOM conversion.
    private static final Pattern XML_DECLARATION = Pattern.compile(
            "<\\?xml\\s+version=\"1\\.0\"\\s+encoding=\"(UTF-8|ISO-8859-1)\"\\s*\\?>");

    private static Pattern root(String namespace, String version) {
        return Pattern.compile("<web-fragment\\s+xmlns=\"" + Pattern.quote(namespace) + "\"\\s+xmlns:xsi=\""
                + Pattern.quote(XSI) + "\"\\s+xsi:schemaLocation=\"" + Pattern.quote(namespace)
                + "\\s+https?://" + Pattern.quote(namespace.substring("http://".length()))
                + "/web-fragment_" + version.replace('.', '_') + "\\.xsd\""
                + "\\s+version=\"" + Pattern.quote(version) + "\"\\s+metadata-complete=\"true\"\\s*>");
    }

    private static final Pattern ROOT_3 = root(OLD, "3.0");
    private static final Pattern ROOT_4 = root(JCP, "4.0");

    // Skip only bounded XML whitespace and complete comments. A root-like
    // token inside a comment must never be mistaken for the actual root.
    private static int rootStart(String raw, int start) {
        int pos = start;
        while (pos < raw.length()) {
            char c = raw.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') { pos++; continue; }
            if (!raw.startsWith("<!--", pos)) return pos;
            int end = raw.indexOf("-->", pos + 4);
            if (end < 0) throw unsupported();
            pos = end + 3;
        }
        throw unsupported();
    }

    private WebFragmentDescriptor() {}

    /**
     * The exact web-fragment path is security-relevant even without a literal
     * match. Oversized, malformed or unsupported encodings/namespaces require
     * review. Valid modern XML stays untouched unless it contains decoded
     * legacy references. This does not claim to validate all modern shapes.
     */
    static boolean requiresReview(byte[] bytes) {
        if (bytes.length > MAX_BYTES) return true;
        for (String encoding : List.of("UTF-8", "ISO-8859-1")) {
            try {
                Element root = TagLibraryDescriptor.parse(bytes, encoding);
                return !"web-fragment".equals(root.getLocalName())
                        || !TARGET.equals(root.getNamespaceURI()) || decodedLegacy(root);
            } catch (Exception ignored) {
                // Try the other explicitly supported encoding; never resolve external resources.
            }
        }
        return true;
    }

    private static boolean decodedLegacy(Node node) {
        if (node.getNodeValue() != null && legacy(node.getNodeValue())) return true;
        if (node.hasAttributes()) {
            var attributes = node.getAttributes();
            for (int i = 0; i < attributes.getLength(); i++)
                if (legacy(attributes.item(i).getNodeValue())) return true;
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            if (decodedLegacy(child)) return true;
        return false;
    }

    private static boolean legacy(String value) {
        return NamespaceRules.containsLegacy(value) || value.contains("java.sun.com/xml/ns/j2ee")
                || value.contains("java.sun.com/xml/ns/javaee") || value.contains("xmlns.jcp.org/xml/ns/javaee")
                || value.contains("java.sun.com/xml/ns/persistence") || value.contains("xmlns.jcp.org/xml/ns/persistence");
    }

    static byte[] rewrite(byte[] bytes, Set<String> mappings) {
        if (bytes.length > MAX_BYTES) throw unsupported();
        try {
            // Latin-1 is a reversible byte view, not a re-encoding of the XML.
            // The accepted ASCII header can be edited without touching any
            // bytes in the actual UTF-8 or Latin-1 document body.
            String raw = new String(bytes, StandardCharsets.ISO_8859_1);
            var declaration = XML_DECLARATION.matcher(raw);
            boolean declared = declaration.lookingAt();
            String encoding = declared ? declaration.group(1) : "UTF-8";
            int start = rootStart(raw, declared ? declaration.end() : 0);
            var token = ROOT_3.matcher(raw).region(start, raw.length());
            String old = OLD, version = "3.0";
            if (!token.lookingAt()) {
                token = ROOT_4.matcher(raw).region(start, raw.length());
                old = JCP;
                version = "4.0";
                if (!token.lookingAt()) throw unsupported();
            }
            check(TagLibraryDescriptor.parse(bytes, encoding), old, version);
            String schema = old.substring("http://".length()) + "/web-fragment_" + version.replace('.', '_') + ".xsd";
            String header = raw.substring(start, token.end())
                    .replace("https://" + schema, TARGET + "/web-fragment_5_0.xsd")
                    .replace("http://" + schema, TARGET + "/web-fragment_5_0.xsd")
                    .replace(old, TARGET)
                    .replace("version=\"" + version + "\"", "version=\"5.0\"");
            byte[] output = (raw.substring(0, start) + header + raw.substring(token.end()))
                    .getBytes(StandardCharsets.ISO_8859_1);
            check(TagLibraryDescriptor.parse(output, encoding), TARGET, "5.0");
            mappings.add("Web-fragment schema: Servlet " + version + " -> Jakarta Servlet 5.0 (metadata-complete=true)");
            return output;
        } catch (Exception failure) {
            throw unsupported();
        }
    }

    private static void check(Element root, String namespace, String version) {
        require(root, "web-fragment", namespace, true);
        if (!version.equals(root.getAttribute("version")) || !"true".equals(root.getAttribute("metadata-complete")))
            throw unsupported();
        List<Element> elements = new ArrayList<>();
        for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.COMMENT_NODE) continue;
            if (node.getNodeType() == Node.TEXT_NODE && xmlWhitespace(node.getNodeValue())) continue;
            if (!(node instanceof Element child)) throw unsupported();
            elements.add(child);
        }
        if (elements.size() < 1 || elements.size() > 2) throw unsupported();
        Element name = elements.get(0);
        require(name, "name", namespace, false);
        for (Node node = name.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() != Node.TEXT_NODE && node.getNodeType() != Node.CDATA_SECTION_NODE
                    && node.getNodeType() != Node.COMMENT_NODE) throw unsupported();
        String value = name.getTextContent().trim();
        if (value.length() > 128 || !value.matches("[A-Za-z_$][A-Za-z0-9_$]*")) throw unsupported();
        if (elements.size() == 2) {
            Element distributable = elements.get(1);
            require(distributable, "distributable", namespace, false);
            for (Node node = distributable.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeType() == Node.COMMENT_NODE) continue;
                if (node.getNodeType() == Node.TEXT_NODE && xmlWhitespace(node.getNodeValue())) continue;
                throw unsupported();
            }
        }
    }

    private static boolean xmlWhitespace(String value) {
        return value.chars().allMatch(c -> c == ' ' || c == '\t' || c == '\r' || c == '\n');
    }

    private static void require(Element element, String local, String namespace, boolean root) {
        if (!namespace.equals(element.getNamespaceURI()) || !local.equals(element.getLocalName())
                || element.getPrefix() != null || (!root && element.hasAttributes())) throw unsupported();
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported Servlet web-fragment descriptor");
    }
}
