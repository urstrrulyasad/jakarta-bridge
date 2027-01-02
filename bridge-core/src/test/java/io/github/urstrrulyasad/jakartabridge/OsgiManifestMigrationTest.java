package io.github.urstrrulyasad.jakartabridge;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.Manifest;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import static org.junit.jupiter.api.Assertions.*;

class OsgiManifestMigrationTest {
    @TempDir Path directory;
    private static final String HEAD = "Manifest-Version: 1.0\r\nBundle-ManifestVersion: 2\r\n"
            + "Bundle-SymbolicName: example.bundle\r\n";
    private static final String TAIL = "Bundle-Description: Café preserved\r\n"
            + "Export-Package: example;version=\"1.0\"\r\n\r\n";

    private static byte[] client(boolean structural) {
        var w = new ClassWriter(0);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Client", null, "java/lang/Object", null);
        if (structural) {
            w.visitField(Opcodes.ACC_PUBLIC, "request", "Ljavax/servlet/ServletRequest;", null, null).visitEnd();
            w.visitField(Opcodes.ACC_PUBLIC, "http", "Ljavax/servlet/http/HttpServletRequest;", null, null).visitEnd();
        } else {
            w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                    "name", "Ljava/lang/String;", null, "javax.servlet.ServletRequest").visitEnd();
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private Path input(String manifest, boolean structural, boolean signed) throws IOException {
        Path path = Files.createTempFile(directory, "bundle-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            // Manifest first on purpose; evidence must not depend on ZIP ordering.
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write(manifest.getBytes(StandardCharsets.UTF_8)); out.closeEntry();
            out.putNextEntry(new ZipEntry("example/Client.class"));
            out.write(client(structural)); out.closeEntry();
            if (signed) {
                out.putNextEntry(new ZipEntry("META-INF/EXAMPLE.SF")); out.write(1); out.closeEntry();
            }
        }
        return path;
    }

    @Test void provenPlainImportsMigrateWhileNonlegacyHeadersAndConstraintsArePreserved() throws Exception {
        String importHeader = "Import-Package: javax.serv\r\n let,javax.servlet.http,example;version=\"[1,2)\",\r\n"
                + " javax.naming\r\n";
        Path input = input(HEAD + importHeader + TAIL, true, false);
        Path output = directory.resolve("migrated.jar");
        var bridge = new JakartaBridge();
        String digest = JakartaBridge.sha256(input);
        var report = bridge.scan(input);
        assertTrue(report.eligible(), report.blockers().toString());
        assertTrue(report.mappings().contains("OSGi unversioned import: javax.servlet -> jakarta.servlet"));
        assertTrue(report.mappings().contains("OSGi unversioned import: javax.servlet.http -> jakarta.servlet.http"));
        bridge.transform(input, output);
        assertEquals(digest, JakartaBridge.sha256(input));
        byte[] bytes = Archive.read(output).stream().filter(e -> e.name().equals("META-INF/MANIFEST.MF"))
                .findFirst().orElseThrow().data();
        String text = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(text.startsWith(HEAD)); assertTrue(text.endsWith(TAIL));
        var expected = new Manifest(new ByteArrayInputStream((HEAD + importHeader + TAIL).getBytes(StandardCharsets.UTF_8)));
        expected.getMainAttributes().putValue("Import-Package",
                "jakarta.servlet,jakarta.servlet.http,example;version=\"[1,2)\",javax.naming");
        assertEquals(expected.getMainAttributes(), new Manifest(new ByteArrayInputStream(bytes)).getMainAttributes());
        for (String line : text.split("\r\n", -1))
            assertTrue(line.getBytes(StandardCharsets.UTF_8).length <= 72);
        assertTrue(bridge.scan(output).eligible());
        assertTrue(bridge.scan(output).mappings().isEmpty());
        assertFalse(new LinkageVerifier().verify(output, List.of()).passed());
    }

    @Test void utf8ContinuationBytesArePreservedAndMalformedInputIsRefused() throws Exception {
        String prefix = HEAD + "Import-Package: javax.servlet\r\n";
        byte[] raw = (prefix + "Bundle-Description: Caf" + (char) 0xc3 + "\r\n "
                + (char) 0xa9 + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
        var original = new Manifest(new ByteArrayInputStream(raw));
        assertEquals("Café", original.getMainAttributes().getValue("Bundle-Description"));
        var mappings = new TreeSet<String>();
        byte[] migrated = OsgiManifestMigration.rewrite(raw, original, Set.of("javax.servlet"), mappings);
        assertArrayEquals((prefix.replace("javax.servlet", "jakarta.servlet") + "Bundle-Description: Caf"
                + (char) 0xc3 + "\r\n " + (char) 0xa9 + "\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1), migrated);
        assertEquals(Set.of("OSGi unversioned import: javax.servlet -> jakarta.servlet"), mappings);
        raw[raw.length - 5] = (byte) 0xff;
        var malformed = new Manifest(new ByteArrayInputStream(raw));
        assertThrows(IOException.class, () -> OsgiManifestMigration.rewrite(raw, malformed,
                Set.of("javax.servlet"), new TreeSet<>()));
    }

    @Test void ambiguousOrUnprovenImportsNeverBecomeEligible() throws Exception {
        var bridge = new JakartaBridge();
        for (String header : List.of(
                "javax.servlet;version=\"[3,4)\"",
                "javax.servlet;resolution:=optional",
                "javax.servlet;javax.servlet.http",
                "javax.servlet,javax.servlet",
                "javax.servlet,jakarta.servlet",
                "javax.servlet,javax.annotation",
                "javax.servlet.*",
                "javax.servlet,javax.servlet.Unknown",
                "javax.servlet,example;unknown:=something",
                "javax.servlet,example;version=\"unterminated",
                "javax.servlet,example;version=1;specification-version=1",
                "javax.servlet," + "a".repeat(71))) {
            Path jar = input(HEAD + "Import-Package: " + header + "\r\n" + TAIL, true, false);
            assertFalse(bridge.scan(jar).eligible(), header);
            assertThrows(IOException.class, () -> bridge.transform(jar, directory.resolve("forbidden.jar")));
            assertFalse(Files.exists(directory.resolve("forbidden.jar")));
        }
        for (String manifest : List.of(
                HEAD + "Import-Package: javax.servlet\r\nImport-Package: javax.servlet\r\n" + TAIL,
                HEAD + "Import-Package: javax.servlet\r\n" + TAIL + "Name: example/Client.class\r\nX: Y\r\n\r\n",
                HEAD + "Import-Package: javax.servlet\r\n" + "Signature-Version: 1.0\r\n" + TAIL,
                HEAD + "Import-Package: javax.servlet\r\n" + "SHA-256-Digest: value\r\n" + TAIL,
                HEAD + "Import-Package: javax.servlet\r\n" + "Multi-Release: true\r\n" + TAIL,
                HEAD + "Import-Package: javax.servlet\r\n" + "DynamicImport-Package: javax.servlet\r\n" + TAIL,
                HEAD + "Import-Package: javax.servlet\r\n" + "Export-Package: example;uses:=\"javax.servlet\"\r\n\r\n",
                HEAD + "Import-Package: javax.servlet\n" + TAIL)) {
            Path jar = input(manifest, true, false);
            assertFalse(bridge.scan(jar).eligible(), manifest);
        }
        Path unproven = input(HEAD + "Import-Package: javax.servlet\r\n" + TAIL, false, false);
        assertFalse(bridge.scan(unproven).eligible());
        Path signed = input(HEAD + "Import-Package: javax.servlet\r\n" + TAIL, true, true);
        assertFalse(bridge.scan(signed).eligible());
        assertTrue(bridge.scan(signed).mappings().stream().noneMatch(m -> m.startsWith("OSGi")));
    }
}
