package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class ConnectorDescriptorTest {
    @TempDir Path directory;
    private static final String HEADER = """
        <?xml version="1.0" encoding="UTF-8"?>
        <connector xmlns="http://java.sun.com/xml/ns/j2ee"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://java.sun.com/xml/ns/j2ee https://java.sun.com/xml/ns/j2ee/connector_1_5.xsd"
          version="1.5">
        """;
    private static final String BODY = """
        <vendor-name>Sample &amp; Co</vendor-name>
        <eis-type>Connector</eis-type>
        <resourceadapter-version>1.0</resourceadapter-version>
        <resourceadapter>
          <!-- preserved -->
          <resourceadapter-class>app.Adapter</resourceadapter-class>
          <config-property>
            <config-property-name>Location</config-property-name>
            <config-property-type>java.lang.String</config-property-type>
            <config-property-value>META-INF/application.xml</config-property-value>
          </config-property>
        </resourceadapter>
        </connector>
        """;

    private Path jar(String descriptor, boolean adapterType, boolean setter) throws IOException {
        Path path = Files.createTempFile(directory, "connector-", ".jar");
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Adapter", null, "java/lang/Object",
                adapterType ? new String[]{"javax/resource/spi/ResourceAdapter"} : null);
        var init = writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
        if (setter) {
            var method = writer.visitMethod(ACC_PUBLIC, "setLocation", "(Ljava/lang/String;)V", null, null);
            method.visitCode();
            method.visitInsn(RETURN);
            method.visitMaxs(0, 2);
            method.visitEnd();
        }
        writer.visitEnd();
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("app/Adapter.class"));
            zip.write(writer.toByteArray());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("META-INF/ra.xml"));
            zip.write(descriptor.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return path;
    }

    @Test void minimalConnectorRetainsMetadataCompletenessAndBodyAndStillRequiresRealApi() throws Exception {
        Path source = jar(HEADER + BODY, true, true);
        Path output = directory.resolve("migrated.jar");
        var bridge = new JakartaBridge();
        String digest = JakartaBridge.sha256(source);
        var scan = bridge.scan(source);
        assertTrue(scan.eligible(), scan.blockers().toString());
        assertTrue(scan.mappings().contains(
                "Connector schema: JCA 1.5 -> Jakarta Connectors 2.0 (metadata-complete=true)"));
        bridge.transform(source, output);
        assertEquals(digest, JakartaBridge.sha256(source));
        try (var zip = new ZipFile(output.toFile())) {
            String xml = new String(zip.getInputStream(zip.getEntry("META-INF/ra.xml")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertTrue(xml.endsWith(BODY));
            assertTrue(xml.contains("https://jakarta.ee/xml/ns/jakartaee/connector_2_0.xsd"));
            assertTrue(xml.contains("version=\"2.0\" metadata-complete=\"true\""));
        }
        assertTrue(bridge.scan(output).mappings().isEmpty());
        assertTrue(new LinkageVerifier().verify(output, List.of()).missing().contains(
                "Missing Jakarta class: jakarta/resource/spi/ResourceAdapter"));
    }

    @Test void unsupportedConnectorShapesAndUnprovedLocalBeansStayBlocked() throws Exception {
        var bridge = new JakartaBridge();
        String[] invalid = {
                HEADER + BODY.replace("app.Adapter", "app.Missing"),
                HEADER + BODY.replace("</resourceadapter>", "<security-permission/>\n</resourceadapter>"),
                HEADER + BODY.replace("</resourceadapter>", "<outbound-resourceadapter/>\n</resourceadapter>"),
                HEADER + BODY.replace("java.lang.String", "java.lang.Object"),
                HEADER + BODY.replace("Location", "Unknown"),
                HEADER + BODY.replace("META-INF/application.xml", "jav&#97;x.resource.spi.ResourceAdapter"),
                HEADER + BODY.replace("<vendor-name>", "<vendor-name xmlns=\"http://example.test\">"),
                HEADER.replace("version=\"1.5\"", "version=\"1.5\" metadata-complete=\"false\"") + BODY,
                HEADER.replace("?>", "?><!DOCTYPE connector [<!ENTITY xxe SYSTEM \"file:///unavailable\">]>") + BODY,
                HEADER + BODY.replace("Sample &amp; Co", "&unknown;"),
                HEADER + BODY.replace("META-INF/application.xml", "a".repeat(1025))
        };
        for (String xml : invalid) {
            Path input = jar(xml, true, true);
            assertFalse(bridge.scan(input).eligible(), xml);
            Path output = directory.resolve(input.getFileName() + ".out");
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
        assertFalse(bridge.scan(jar(HEADER + BODY, false, true)).eligible());
        assertFalse(bridge.scan(jar(HEADER + BODY, true, false)).eligible());
    }
}
