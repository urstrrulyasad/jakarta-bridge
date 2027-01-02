package io.github.urstrrulyasad.jakartabridge;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** A single exact Servlet API documentation reference; never changes schema rules. */
final class XsdDocumentation {
    private static final String OLD = "\"javax.servlet.ServletOutputStream\"";
    private static final String TARGET = "\"jakarta.servlet.ServletOutputStream\"";
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private XsdDocumentation() {}

    static byte[] rewrite(byte[] input, Set<String> mappings) {
        if (input.length > 256 * 1024) throw unsupported();
        try {
            String xml = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(input)).toString();
            Element root = TagLibraryDescriptor.parse(input);
            if (!is(root, "schema")) throw unsupported();
            int occurrences = count(xml, OLD);
            if (occurrences == 0 || occurrences != documented(root)) throw unsupported();
            byte[] output = xml.replace(OLD, TARGET).getBytes(StandardCharsets.UTF_8);
            Element migrated = TagLibraryDescriptor.parse(output);
            rejectLegacy(migrated);
            mappings.add("XSD documentation type: javax.servlet.ServletOutputStream -> jakarta.servlet.ServletOutputStream");
            return output;
        } catch (Exception failure) {
            throw unsupported();
        }
    }

    private static boolean is(Node node, String local) {
        return node != null && XSD.equals(node.getNamespaceURI()) && local.equals(node.getLocalName());
    }

    private static int documented(Node node) {
        int count = 0;
        if (node.getNodeType() == Node.CDATA_SECTION_NODE) {
            Node parent = node.getParentNode();
            if (is(parent, "documentation") && is(parent.getParentNode(), "annotation")
                    && parent.getParentNode().getParentNode() != null
                    && XSD.equals(parent.getParentNode().getParentNode().getNamespaceURI()))
                count = count(node.getNodeValue(), OLD);
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            count += documented(child);
        return count;
    }

    private static void rejectLegacy(Node node) {
        if (node.getNodeValue() != null && legacy(node.getNodeValue())) throw unsupported();
        if (node.hasAttributes()) {
            var attributes = node.getAttributes();
            for (int i = 0; i < attributes.getLength(); i++)
                if (legacy(attributes.item(i).getNodeValue())) throw unsupported();
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            rejectLegacy(child);
    }

    private static boolean legacy(String value) {
        return NamespaceRules.containsLegacy(value) || value.contains("java.sun.com/xml/ns/j2ee")
                || value.contains("java.sun.com/xml/ns/javaee") || value.contains("xmlns.jcp.org/xml/ns/javaee")
                || value.contains("java.sun.com/xml/ns/persistence") || value.contains("xmlns.jcp.org/xml/ns/persistence");
    }

    private static int count(String value, String token) {
        int count = 0, index = 0;
        while ((index = value.indexOf(token, index)) >= 0) {
            count++;
            index += token.length();
        }
        return count;
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported XSD documentation reference");
    }
}
