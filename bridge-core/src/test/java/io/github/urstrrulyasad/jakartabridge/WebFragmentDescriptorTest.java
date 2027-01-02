package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class WebFragmentDescriptorTest {
    @TempDir Path directory;
    private static final String ROOT = """
        <web-fragment xmlns="http://java.sun.com/xml/ns/javaee"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://java.sun.com/xml/ns/javaee https://java.sun.com/xml/ns/javaee/web-fragment_3_0.xsd"
          version="3.0" metadata-complete="true">
        """;
    private static final String BODY = """
          <!-- Café: keep exact comment bytes -->
          <name>sample_web</name>
          <distributable/>
        </web-fragment>
        """;

    private Path jar(byte[] descriptor) throws IOException {
        Path path = Files.createTempFile(directory, "fragment-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry("META-INF/web-fragment.xml"));
            out.write(descriptor);
            out.closeEntry();
        }
        return path;
    }

    @Test void migratesSupportedHeadersAndPreservesCharsetBodyAndMetadataPolicy() throws Exception {
        var bridge = new JakartaBridge();
        var verifier = new LinkageVerifier();
        for (Charset charset : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
            for (boolean https : List.of(true, false)) {
                String declaration = "<?xml version=\"1.0\" encoding=\"" + charset.name() + "\"?>\r\n";
                String sourceHeader = https ? ROOT : ROOT.replace("https://java.sun.com", "http://java.sun.com");
                String original = declaration + sourceHeader + BODY;
                Path input = jar(original.getBytes(charset));
                Path output = directory.resolve(charset.name() + "-" + https + ".jar");
                String digest = JakartaBridge.sha256(input);
                var report = bridge.scan(input);
                assertTrue(report.eligible(), report.blockers().toString());
                assertEquals(0, report.changedClasses());
                assertTrue(report.mappings().contains(
                        "Web-fragment schema: Servlet 3.0 -> Jakarta Servlet 5.0 (metadata-complete=true)"));
                bridge.transform(input, output);
                assertEquals(digest, JakartaBridge.sha256(input));
                String expected = declaration + sourceHeader
                        .replace("https://java.sun.com/xml/ns/javaee/web-fragment_3_0.xsd",
                                "https://jakarta.ee/xml/ns/jakartaee/web-fragment_5_0.xsd")
                        .replace("http://java.sun.com/xml/ns/javaee/web-fragment_3_0.xsd",
                                "https://jakarta.ee/xml/ns/jakartaee/web-fragment_5_0.xsd")
                        .replace("http://java.sun.com/xml/ns/javaee", "https://jakarta.ee/xml/ns/jakartaee")
                        .replace("version=\"3.0\"", "version=\"5.0\"") + BODY;
                try (var zip = new ZipFile(output.toFile())) {
                    assertArrayEquals(expected.getBytes(charset),
                            zip.getInputStream(zip.getEntry("META-INF/web-fragment.xml")).readAllBytes());
                }
                assertTrue(bridge.scan(output).eligible());
                assertTrue(bridge.scan(output).mappings().isEmpty());
                assertTrue(verifier.verify(output, List.of()).passed());
            }
        }
    }

    @Test void servlet4WithPrologCommentsPreservesEveryByteOutsideTheRootHeader() throws Exception {
        String old4 = ROOT.replace("https://java.sun.com", "http://xmlns.jcp.org")
                .replace("http://java.sun.com", "http://xmlns.jcp.org")
                .replace("web-fragment_3_0.xsd", "web-fragment_4_0.xsd")
                .replace("version=\"3.0\"", "version=\"4.0\"");
        for (Charset charset : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
            String prolog = "<?xml version=\"1.0\" encoding=\"" + charset.name()
                    + "\"?>\r\n<!-- Café: <web-fragment decoy> -->\r\n<!-- Second comment -->\n";
            Path input = jar((prolog + old4 + BODY).getBytes(charset));
            Path output = directory.resolve("servlet4-" + charset.name() + ".jar");
            var bridge = new JakartaBridge();
            var report = bridge.scan(input);
            assertTrue(report.eligible(), report.blockers().toString());
            assertTrue(report.mappings().contains(
                    "Web-fragment schema: Servlet 4.0 -> Jakarta Servlet 5.0 (metadata-complete=true)"));
            bridge.transform(input, output);
            String expected = prolog + old4.replace("web-fragment_4_0.xsd", "web-fragment_5_0.xsd")
                    .replace("http://xmlns.jcp.org/xml/ns/javaee", "https://jakarta.ee/xml/ns/jakartaee")
                    .replace("version=\"4.0\"", "version=\"5.0\"") + BODY;
            assertArrayEquals(expected.getBytes(charset), Archive.read(output).get(0).data());
            assertTrue(bridge.scan(output).eligible());
            assertTrue(bridge.scan(output).mappings().isEmpty());
            assertTrue(new LinkageVerifier().verify(output, List.of()).passed());
        }
        var bridge = new JakartaBridge();
        for (String xml : List.of(
                "<!--" + old4 + "-->" + old4.replace("version=\"4.0\"", "version=\"3.0\"") + BODY,
                old4.replace("web-fragment_4_0.xsd", "web-fragment_3_0.xsd") + BODY,
                "<!-- bad -- comment -->" + old4 + BODY,
                "<?unknown not-xml?>" + old4 + BODY,
                old4 + BODY.replace("<distributable/>", "<ordering/>"),
                old4.replace("metadata-complete=\"true\"", "metadata-complete=\"false\"") + BODY,
                old4.replace("xmlns.jcp.org", "example.test") + BODY)) {
            Path input = jar(xml.getBytes(StandardCharsets.UTF_8));
            Path output = directory.resolve(input.getFileName() + ".forbidden");
            assertFalse(bridge.scan(input).eligible(), xml);
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
    }

    @Test void absenceOfDistributableAndDefaultUTF8ArePreserved() throws Exception {
        String body = BODY.replace("  <distributable/>\n", "");
        Path input = jar((ROOT + body).getBytes(StandardCharsets.UTF_8));
        Path output = directory.resolve("named-only.jar");
        new JakartaBridge().transform(input, output);
        try (var zip = new ZipFile(output.toFile())) {
            String text = new String(zip.getInputStream(zip.getEntry("META-INF/web-fragment.xml")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertTrue(text.endsWith(body));
            assertFalse(text.contains("distributable"));
            assertFalse(text.startsWith("<?xml"));
        }
    }

    @Test void unsupportedMetadataAndDescriptorStructuresRemainBlocked() throws Exception {
        String[] invalid = {
                ROOT.replace("metadata-complete=\"true\"", "metadata-complete=\"false\"") + BODY,
                ROOT.replace(" metadata-complete=\"true\"", "") + BODY,
                ROOT.replace("version=\"3.0\"", "version=\"3.1\"") + BODY,
                ROOT.replace("web-fragment_3_0.xsd", "web-fragment_3_1.xsd") + BODY,
                ROOT.replace("https://java.sun.com", "https://example.test") + BODY,
                ROOT.replace("metadata-complete=\"true\"", "metadata-complete=\"true\" id=\"fragment\"") + BODY,
                ROOT + BODY.replace("<name>sample_web</name>", "<name>one</name><name>two</name>"),
                ROOT + BODY.replace("<name>sample_web</name>", "<name>bad.name</name>"),
                ROOT + BODY.replace("<name>sample_web</name>", "<name>jav&#97;x.servlet.Request</name>"),
                ROOT.replace("java.sun.com/xml/ns/javaee", "j&#97;va.sun.com/xml/ns/javaee") + BODY,

                ROOT + BODY.replace("<name>sample_web</name>", "<name xmlns=\"http://example.test\">sample_web</name>"),
                ROOT + BODY.replace("<name>sample_web</name>", "<name id=\"other\">sample_web</name>"),
                ROOT + BODY.replace("<name>sample_web</name>", "<name>" + "a".repeat(129) + "</name>"),
                ROOT + BODY.replace("<distributable/>", "<distributable>yes</distributable>"),
                ROOT + BODY.replace("<distributable/>", "<distributable>\u2003</distributable>"),
                ROOT + BODY.replace("<distributable/>", "<distributable/><ordering><before><others/></before></ordering>"),
                ROOT + BODY.replace("<distributable/>", "<distributable/><servlet><servlet-name>app</servlet-name></servlet>"),
                ROOT + BODY.replace("<distributable/>", "<distributable/><security-constraint/>"),
                ROOT + BODY.replace("<distributable/>", "<distributable/><listener/>"),
                ROOT + BODY.replace("<distributable/>", "<distributable/><?instruction external?>"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE web-fragment [<!ENTITY external SYSTEM \"file:///not-readable\">]>"
                        + ROOT + BODY.replace("sample_web", "&external;"),
                "<?xml version=\"1.0\" encoding=\"windows-1252\"?>" + ROOT + BODY
        };
        var bridge = new JakartaBridge();
        for (String xml : invalid) {
            Path input = jar(xml.getBytes(StandardCharsets.UTF_8));
            Path output = directory.resolve(input.getFileName() + ".out");
            assertFalse(bridge.scan(input).eligible(), xml);
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
        // Declared UTF-8 but invalid UTF-8 comment bytes must not be silently normalized.
        Path badUtf8 = jar(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + ROOT + BODY)
                .getBytes(StandardCharsets.ISO_8859_1));
        assertFalse(bridge.scan(badUtf8).eligible());
    }

    @Test void existingModernFragmentIsNotRewrittenOrRestrictedToTheLegacySubset() throws Exception {
        String modern = (ROOT + BODY).replace("https://java.sun.com/xml/ns/javaee/web-fragment_3_0.xsd",
                        "https://jakarta.ee/xml/ns/jakartaee/web-fragment_5_0.xsd")
                .replace("http://java.sun.com/xml/ns/javaee", "https://jakarta.ee/xml/ns/jakartaee")
                .replace("version=\"3.0\"", "version=\"5.0\"")
                .replace("metadata-complete=\"true\"", "metadata-complete=\"false\"")
                .replace("<distributable/>", "<distributable/><ordering><before><others/></before></ordering>");
        Path input = jar(modern.getBytes(StandardCharsets.UTF_8));
        var bridge = new JakartaBridge();
        assertTrue(bridge.scan(input).eligible());
        assertTrue(bridge.scan(input).mappings().isEmpty());
        Path output = directory.resolve("modern.jar");
        bridge.transform(input, output);
        assertArrayEquals(Archive.read(input).get(0).data(), Archive.read(output).get(0).data());
    }

    @Test void malformedOrAmbiguousFragmentsRequireReviewEvenWithoutLiteralLegacyText() throws Exception {
        String modern = (ROOT + BODY).replace("https://java.sun.com/xml/ns/javaee/web-fragment_3_0.xsd",
                        "https://jakarta.ee/xml/ns/jakartaee/web-fragment_5_0.xsd")
                .replace("http://java.sun.com/xml/ns/javaee", "https://jakarta.ee/xml/ns/jakartaee")
                .replace("version=\"3.0\"", "version=\"5.0\"");
        var bridge = new JakartaBridge();
        for (String xml : List.of(
                modern.replace("</web-fragment>", ""),
                modern.replace("https://jakarta.ee/xml/ns/jakartaee", "https://example.test"),
                modern.replace("web-fragment", "unrelated"),
                modern.replace("sample_web", "jav&#97;x.servlet.ServletRequest"),
                "<?xml version=\"1.0\" encoding=\"windows-1252\"?>" + modern,
                modern.replace("Café: keep exact comment bytes", "x".repeat(256 * 1024)))) {
            Path input = jar(xml.getBytes(StandardCharsets.UTF_8));
            assertFalse(bridge.scan(input).eligible());
        }
    }

    @Test void unrelatedJarsCannotUseDescriptorSupportToBypassOriginalBlockers() throws Exception {
        Path input = Files.createTempFile(directory, "signed-fragment-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(input))) {
            out.putNextEntry(new ZipEntry("META-INF/web-fragment.xml"));
            out.write((ROOT + BODY).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("META-INF/TEST.SF"));
            out.write(1);
            out.closeEntry();
        }
        var bridge = new JakartaBridge();
        assertFalse(bridge.scan(input).eligible());
        assertTrue(bridge.scan(input).blockers().stream().anyMatch(b -> b.contains("Signed")));
        assertThrows(IOException.class, () -> bridge.transform(input, directory.resolve("forbidden.jar")));
    }
}
