package io.github.urstrrulyasad.jakartabridge;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Only the classic, namespace-qualified JSP 2.0 TLD subset shared with JSP 3.0. */
final class TagLibraryDescriptor {
    private static final String OLD = "http://java.sun.com/xml/ns/j2ee";
    private static final String TARGET = "https://jakarta.ee/xml/ns/jakartaee";
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final int MAX_BYTES = 256 * 1024;
    // Match only the exact root opening tag after an optional UTF-8 XML declaration.
    // The original remainder is preserved byte-for-byte.
    private static final Pattern ROOT = Pattern.compile(
            "\\A(?:<\\?xml\\s+version=\"1\\.0\"\\s+encoding=\"UTF-8\"\\s*\\?>)?\\s*<taglib\\s+"
            + "xmlns=\"" + Pattern.quote(OLD) + "\"\\s+xmlns:xsi=\"" + Pattern.quote(XSI) + "\"\\s+xsi:schemaLocation=\""
            + Pattern.quote(OLD) + "\\s+https?://java\\.sun\\.com/xml/ns/j2ee/web-jsptaglibrary_2_0\\.xsd\""
            + "\\s+version=\"2\\.0\"\\s*>");

    private TagLibraryDescriptor() {}

    static byte[] rewrite(byte[] bytes, List<Archive.Entry> source, Set<String> mappings) {
        if (bytes.length > MAX_BYTES) throw unsupported();
        try {
            String xml = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var rootToken = ROOT.matcher(xml);
            if (!rootToken.find()) throw unsupported();
            Element original = parse(bytes);
            if (!OLD.equals(original.getNamespaceURI()) || !"taglib".equals(original.getLocalName()))
                throw unsupported();
            Set<String> classes = new HashSet<>();
            for (var entry : source) if (entry.name().endsWith(".class")) classes.add(entry.name());
            check(original, classes, OLD);
            int start = xml.indexOf("<taglib");
            String header = xml.substring(start, rootToken.end());
            String migratedHeader = header.replace(OLD, TARGET)
                    .replace("https://java.sun.com/xml/ns/j2ee/web-jsptaglibrary_2_0.xsd",
                            TARGET + "/web-jsptaglibrary_3_0.xsd")
                    .replace("http://java.sun.com/xml/ns/j2ee/web-jsptaglibrary_2_0.xsd",
                            TARGET + "/web-jsptaglibrary_3_0.xsd")
                    .replace(TARGET + "/web-jsptaglibrary_2_0.xsd", TARGET + "/web-jsptaglibrary_3_0.xsd")
                    .replace("version=\"2.0\"", "version=\"3.0\"");
            byte[] output = (xml.substring(0, start) + migratedHeader + xml.substring(rootToken.end()))
                    .getBytes(StandardCharsets.UTF_8);
            // Reparse the result with the same restrictions. No remote schema resolution.
            check(parse(output), classes, TARGET);
            mappings.add("TLD schema: JSP 2.0 -> Jakarta Server Pages 3.0");
            return output;
        } catch (Exception failure) {
            throw unsupported();
        }
    }

    static Element parse(byte[] bytes) throws Exception {
        return parse(bytes, "UTF-8");
    }

    /** Same hardened parser for descriptors with an explicitly supported encoding. */
    static Element parse(byte[] bytes, String expectedEncoding) throws Exception {
        if (!Set.of("UTF-8", "ISO-8859-1").contains(expectedEncoding)) throw unsupported();
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "16");
        var parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new DefaultHandler() {
            @Override public void error(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
        });
        parser.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entity"); });
        var document = parser.parse(new ByteArrayInputStream(bytes));
        String actualEncoding = document.getXmlEncoding();
        if (actualEncoding == null ? !expectedEncoding.equals("UTF-8")
                : !actualEncoding.equalsIgnoreCase(expectedEncoding)) throw unsupported();
        for (Node node = document.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() != Node.ELEMENT_NODE && node.getNodeType() != Node.COMMENT_NODE)
                throw unsupported();
        return document.getDocumentElement();
    }

    private static void check(Element element, Set<String> classes, String namespace) {
        if (!namespace.equals(element.getNamespaceURI()) || element.getPrefix() != null) throw unsupported();
        String name = element.getLocalName();
        if (!name.equals("taglib") && element.hasAttributes()) throw unsupported();
        String[] order = switch (name) {
            case "taglib" -> new String[]{"description*", "tlib-version!", "short-name!", "uri", "tag*", "function*"};
            case "tag" -> new String[]{"description*", "name!", "tag-class!", "body-content!", "variable*", "attribute*", "dynamic-attributes"};
            case "attribute" -> new String[]{"description*", "name!", "required", "rtexprvalue", "type"};
            case "variable" -> new String[]{"description*", "name-given!", "variable-class", "declare", "scope"};
            case "function" -> new String[]{"description*", "name!", "function-class!", "function-signature!"};
            default -> null;
        };
        if (order == null) {
            for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
                if (child.getNodeType() != Node.TEXT_NODE && child.getNodeType() != Node.CDATA_SECTION_NODE
                        && child.getNodeType() != Node.COMMENT_NODE) throw unsupported();
            String value = element.getTextContent().trim();
            if (value.length() > (name.equals("description") ? 32_768 : 1024)
                    || NamespaceRules.containsLegacy(value) || value.contains("java.sun.com/xml/ns/j2ee")
                    || value.contains("java.sun.com/xml/ns/javaee") || value.contains("xmlns.jcp.org/xml/ns/javaee")
                    || value.contains("java.sun.com/xml/ns/persistence") || value.contains("xmlns.jcp.org/xml/ns/persistence"))
                throw unsupported();
            switch (name) {
                case "tag-class", "function-class" -> {
                    if (!NamespaceRules.validBinaryName(value) || !classes.contains(value.replace('.', '/') + ".class"))
                        throw unsupported();
                }
                case "type", "variable-class" -> {
                    if (!NamespaceRules.validBinaryName(value)) throw unsupported();
                }
                case "required", "rtexprvalue", "dynamic-attributes", "declare" -> {
                    if (!Set.of("true", "false", "yes", "no").contains(value)) throw unsupported();
                }
                case "body-content" -> {
                    if (!Set.of("JSP", "scriptless", "tagdependent", "empty").contains(value)) throw unsupported();
                }
                case "scope" -> {
                    if (!Set.of("NESTED", "AT_BEGIN", "AT_END").contains(value)) throw unsupported();
                }
                case "tlib-version" -> {
                    if (value.length() > 128 || !value.matches("[0-9]+(?:\\.[0-9]+)*")) throw unsupported();
                }
                case "name", "name-given", "short-name" -> {
                    if (!value.matches("[A-Za-z_$][A-Za-z0-9_$-]*")) throw unsupported();
                }
                case "function-signature", "uri" -> {
                    if (value.isEmpty()) throw unsupported();
                }
                default -> { if (!name.equals("description")) throw unsupported(); }
            }
            return;
        }
        int[] counts = new int[order.length];
        int position = 0;
        Set<String> uniqueNames = new HashSet<>();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.COMMENT_NODE) continue;
            if (node.getNodeType() == Node.TEXT_NODE && node.getNodeValue().isBlank()) continue;
            if (!(node instanceof Element child)) throw unsupported();
            String local = child.getLocalName();
            while (position < order.length && !local.equals(base(order[position]))) position++;
            if (position == order.length) throw unsupported();
            String rule = order[position];
            if (++counts[position] > 1 && !rule.endsWith("*")) throw unsupported();
            check(child, classes, namespace);
            if (Set.of("tag", "function", "attribute").contains(local)) {
                String id = ((Element) child.getElementsByTagNameNS(namespace, "name").item(0)).getTextContent().trim();
                if (!uniqueNames.add(local + ":" + id)) throw unsupported();
            }
            if (name.equals("attribute") && local.equals("type")
                    && counts[3] == 0) throw unsupported(); // type requires rtexprvalue
        }
        for (int i = 0; i < order.length; i++)
            if (order[i].endsWith("!") && counts[i] != 1) throw unsupported();
    }

    private static String base(String field) {
        return field.endsWith("*") || field.endsWith("!") ? field.substring(0, field.length() - 1) : field;
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported JSP tag library descriptor");
    }
}
