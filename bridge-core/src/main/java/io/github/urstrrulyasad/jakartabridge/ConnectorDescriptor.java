package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Minimal Connector 1.5 local resource-adapter bean descriptor shared with Connectors 2.0. */
final class ConnectorDescriptor {
    private static final String OLD = "http://java.sun.com/xml/ns/j2ee";
    private static final String TARGET = "https://jakarta.ee/xml/ns/jakartaee";
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final int MAX_BYTES = 256 * 1024;
    private static final Pattern ROOT = Pattern.compile(
            "\\A(?:<\\?xml\\s+version=\"1\\.0\"\\s+encoding=\"UTF-8\"\\s*\\?>)?\\s*<connector\\s+"
                    + "xmlns=\"" + Pattern.quote(OLD) + "\"\\s+xmlns:xsi=\"" + Pattern.quote(XSI) + "\"\\s+xsi:schemaLocation=\""
                    + Pattern.quote(OLD) + "\\s+https?://java\\.sun\\.com/xml/ns/j2ee/connector_1_5\\.xsd\""
                    + "\\s+version=\"1\\.5\"\\s*>");
    private ConnectorDescriptor() {}

    static byte[] rewrite(byte[] bytes, List<Archive.Entry> source, Set<String> mappings) {
        if (bytes.length > MAX_BYTES) throw unsupported();
        try {
            String xml = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var rootToken = ROOT.matcher(xml);
            if (!rootToken.find()) throw unsupported();
            check(TagLibraryDescriptor.parse(bytes), source, OLD);
            int start = xml.indexOf("<connector");
            String header = xml.substring(start, rootToken.end());
            // Connector 2.0 schema requires treating pre-1.6 descriptors as
            // metadata-complete. Explicitly retain that behavior after the version change.
            String migratedHeader = header.replace(OLD, TARGET)
                    .replace("https://java.sun.com/xml/ns/j2ee/connector_1_5.xsd",
                            TARGET + "/connector_2_0.xsd")
                    .replace(TARGET + "/connector_1_5.xsd", TARGET + "/connector_2_0.xsd")
                    .replace("version=\"1.5\"", "version=\"2.0\" metadata-complete=\"true\"");
            byte[] output = (xml.substring(0, start) + migratedHeader + xml.substring(rootToken.end()))
                    .getBytes(StandardCharsets.UTF_8);
            Element migrated = TagLibraryDescriptor.parse(output);
            if (!"true".equals(migrated.getAttribute("metadata-complete"))) throw unsupported();
            check(migrated, source, TARGET);
            mappings.add("Connector schema: JCA 1.5 -> Jakarta Connectors 2.0 (metadata-complete=true)");
            return output;
        } catch (Exception failure) {
            throw unsupported();
        }
    }

    private static void check(Element root, List<Archive.Entry> source, String namespace) {
        require(root, "connector", namespace, true);
        var top = children(root);
        if (top.size() != 4) throw unsupported();
        text(top.get(0), "vendor-name", namespace, false);
        text(top.get(1), "eis-type", namespace, false);
        text(top.get(2), "resourceadapter-version", namespace, false);
        Element adapter = top.get(3);
        require(adapter, "resourceadapter", namespace, false);
        var elements = children(adapter);
        if (elements.isEmpty()) throw unsupported();
        String implementation = text(elements.get(0), "resourceadapter-class", namespace, false);
        if (!NamespaceRules.validBinaryName(implementation)) throw unsupported();

        Set<String> setters = new HashSet<>();
        for (int i = 1; i < elements.size(); i++) {
            Element property = elements.get(i);
            require(property, "config-property", namespace, false);
            var parts = children(property);
            if (parts.size() < 2 || parts.size() > 3) throw unsupported();
            String name = text(parts.get(0), "config-property-name", namespace, false);
            if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*")) throw unsupported();
            if (!text(parts.get(1), "config-property-type", namespace, false).equals("java.lang.String"))
                throw unsupported();
            if (parts.size() == 3) text(parts.get(2), "config-property-value", namespace, true);
            String setter = "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            if (!setters.add(setter)) throw unsupported();
        }
        requireLocalAdapter(implementation, source, setters);
    }

    private static void requireLocalAdapter(String implementation, List<Archive.Entry> source, Set<String> setters) {
        String internal = implementation.replace('.', '/');
        var entry = source.stream().filter(item -> item.name().equals(internal + ".class"))
                .findFirst().orElseThrow(ConnectorDescriptor::unsupported);
        ClassReader reader = new ClassReader(entry.data());
        int access = reader.getAccess();
        if (!reader.getClassName().equals(internal) || (access & Opcodes.ACC_PUBLIC) == 0
                || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) != 0
                || java.util.Arrays.stream(reader.getInterfaces()).noneMatch(iface ->
                iface.equals("javax/resource/spi/ResourceAdapter") || iface.equals("jakarta/resource/spi/ResourceAdapter")))
            throw unsupported();
        Set<String> required = new HashSet<>(setters);
        required.add("<init>");
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int flags, String name, String descriptor,
                                                        String signature, String[] exceptions) {
                if ((flags & Opcodes.ACC_PUBLIC) != 0 && (flags & Opcodes.ACC_STATIC) == 0
                        && descriptor.equals(name.equals("<init>") ? "()V" : "(Ljava/lang/String;)V"))
                    required.remove(name);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!required.isEmpty()) throw unsupported();
    }

    private static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.COMMENT_NODE) continue;
            if (node.getNodeType() == Node.TEXT_NODE && node.getNodeValue().isBlank()) continue;
            if (!(node instanceof Element child)) throw unsupported();
            result.add(child);
        }
        return result;
    }

    private static String text(Element element, String local, String namespace, boolean empty) {
        require(element, local, namespace, false);
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() != Node.TEXT_NODE && node.getNodeType() != Node.CDATA_SECTION_NODE
                    && node.getNodeType() != Node.COMMENT_NODE) throw unsupported();
        String value = element.getTextContent().trim();
        if ((!empty && value.isEmpty()) || value.length() > 1024 || NamespaceRules.containsLegacy(value)
                || value.contains("java.sun.com/xml/ns/") || value.contains("xmlns.jcp.org/xml/ns/"))
            throw unsupported();
        return value;
    }

    private static void require(Element element, String local, String namespace, boolean root) {
        if (!namespace.equals(element.getNamespaceURI()) || !local.equals(element.getLocalName())
                || element.getPrefix() != null || (!root && element.hasAttributes())) throw unsupported();
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported resource adapter descriptor");
    }
}
