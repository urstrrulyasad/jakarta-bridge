package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class TagLibraryDescriptorTest {
    @TempDir Path dir;
    private static final String HEADER = """
        <?xml version="1.0" encoding="UTF-8"?>
        <taglib xmlns="http://java.sun.com/xml/ns/j2ee"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
            xsi:schemaLocation="http://java.sun.com/xml/ns/j2ee https://java.sun.com/xml/ns/j2ee/web-jsptaglibrary_2_0.xsd"
            version="2.0">
        """;
    private static final String BODY = """
        <description>Sample &amp; description</description>
        <tlib-version>4.0</tlib-version><short-name>sample</short-name><uri>http://example.test/tags</uri>
        <!-- retained comment -->
        <tag><name>sample</name><tag-class>example.Tag</tag-class><body-content>JSP</body-content>
            <variable><name-given>item</name-given><variable-class>java.lang.Object</variable-class></variable>
            <attribute><name>id</name><required>true</required><rtexprvalue>true</rtexprvalue>
                <type>java.lang.String</type></attribute>
        </tag>
        <function><name>sampleFunction</name><function-class>example.Tag</function-class>
            <function-signature>java.lang.String run()</function-signature></function>
        </taglib>
        """;

    private Path archive(String xml) throws IOException {
        Path path = Files.createTempFile(dir, "tld-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry("META-INF/sample.tld"));
            out.write(xml.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            var writer = new ClassWriter(0);
            writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Tag", null, "java/lang/Object", null);
            writer.visitEnd();
            out.putNextEntry(new ZipEntry("example/Tag.class"));
            out.write(writer.toByteArray());
            out.closeEntry();
        }
        return path;
    }

    @Test void changesOnlyTheSharedDescriptorSchemaAndPreservesMetadata() throws Exception {
        Path input = archive(HEADER + BODY), output = dir.resolve("out.jar");
        var bridge = new JakartaBridge();
        var hash = JakartaBridge.sha256(input);
        var scan = bridge.scan(input);
        assertTrue(scan.eligible(), scan.blockers().toString());
        assertTrue(scan.mappings().contains("TLD schema: JSP 2.0 -> Jakarta Server Pages 3.0"));
        bridge.transform(input, output);
        assertEquals(hash, JakartaBridge.sha256(input));
        try (var zip = new ZipFile(output.toFile())) {
            String xml = new String(zip.getInputStream(zip.getEntry("META-INF/sample.tld")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.endsWith(BODY));
            assertTrue(xml.contains("xmlns=\"https://jakarta.ee/xml/ns/jakartaee\""));
            assertTrue(xml.contains("https://jakarta.ee/xml/ns/jakartaee/web-jsptaglibrary_3_0.xsd"));
            assertTrue(xml.contains("version=\"3.0\""));
        }
        assertTrue(bridge.scan(output).mappings().isEmpty());
        assertTrue(new LinkageVerifier().verify(output, java.util.List.of()).passed());
    }

    @Test void unsupportedOrUnsafeDescriptorsRemainBlocked() throws Exception {
        String[] failures = {
            HEADER.replace("<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE taglib [<!ENTITY xxe SYSTEM \"file:///unavailable\">]>") + BODY,
            HEADER + BODY.replace("Sample &amp; description", "&unknown;"),
            HEADER + BODY.replace("<tag><name>", "<tag xmlns=\"http://example.test/other\"><name>"),
            HEADER + BODY.replace("<tag><name>", "<tag><tag-extension>unknown</tag-extension><name>"),
            HEADER + BODY.replace("example.Tag", "example.Missing"),
            HEADER + BODY.replace("java.lang.String", "javax.servlet.ServletRequest"),
            HEADER + BODY.replace("java.lang.String", "jav&#97;x.servlet.ServletRequest"),
            HEADER + BODY.replace("<tlib-version>4.0</tlib-version>", "<tlib-version>" + "1.".repeat(10_000) + "1</tlib-version>"),
            HEADER.replace("version=\"2.0\"", "version=\"2.1\"") + BODY,
            HEADER + BODY.replace("<body-content>JSP</body-content>", ""),
            HEADER + BODY.replace("<required>true</required>", "<required>maybe</required>"),
            HEADER + BODY.replace("<name>sample</name>", "<name>sample</name><name>other</name>")
        };
        var bridge = new JakartaBridge();
        for (int i = 0; i < failures.length; i++) {
            Path input = archive(failures[i]), output = dir.resolve("blocked-" + i + ".jar");
            assertFalse(bridge.scan(input).eligible(), "case " + i);
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
    }
}
