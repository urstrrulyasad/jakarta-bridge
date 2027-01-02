package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.MultiReleaseInventory;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import static org.objectweb.asm.Opcodes.*;
import static org.junit.jupiter.api.Assertions.*;

class MultiReleaseInventoryTest {
    @TempDir Path dir;
    static final String MR = "META-INF/versions/";

    private static byte[] type(String name, int version, String reference) {
        var writer = new ClassWriter(0);
        writer.visit(version, ACC_PUBLIC, name, null, "java/lang/Object", null);
        if (reference != null) writer.visitField(ACC_PUBLIC, "field", "L" + reference + ";", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private Path fixture(boolean multiRelease) throws IOException {
        var files = new LinkedHashMap<String,byte[]>();
        files.put("META-INF/MANIFEST.MF", ("Manifest-Version: 1.0\r\nMulti-Release: " + multiRelease + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        files.put("x/Client.class", type("x/Client", V1_8, "javax/servlet/ServletRequest"));
        files.put(MR + "21/x/Client.class", type("x/Client", V21, "javax/mail/Message"));
        files.put(MR + "17/x/Client.class", type("x/Client", V17, "javax/validation/Validator"));
        files.put(MR + "11/x/Client.class", type("x/Client", V11, "javax/inject/Inject"));
        files.put(MR + "22/x/Client.class", type("x/Client", V22, "javax/persistence/Entity"));
        files.put("x/Base.class", type("x/Base", V1_8, null));
        files.put(MR + "11/x/Added.class", type("x/Added", V11, null));
        files.put(MR + "21/x/Only21.class", type("x/Only21", V21, null));
        files.put(MR + "8/x/TooOld.class", type("x/TooOld", V1_8, null));
        files.put(MR + "bogus/x/NotVersion.class", type("x/NotVersion", V17, null));
        files.put("META-INF/services/x.Service", "x.Base\n".getBytes(StandardCharsets.UTF_8));
        // No version-specific service metadata may override META-INF.
        files.put(MR + "17/META-INF/services/javax.servlet.Filter", "x.Base\n".getBytes(StandardCharsets.UTF_8));
        files.put("META-INF/SIG-FAKE", new byte[]{1});
        Path jar = dir.resolve("sample.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue()); zip.closeEntry();
            }
        }
        return jar;
    }

    private static MultiReleaseInventory.SelectedClass selected(MultiReleaseInventory inventory, String name) {
        return inventory.classes().stream().filter(row -> row.entry().equals(name)).findFirst().orElseThrow();
    }

    @Test void explicitJava17And21UseJdkSelectionRegardlessOfHost() throws Exception {
        Path jar = fixture(true);
        String hash = JakartaBridge.sha256(jar);
        var seventeen = MultiReleaseInventory.inspect(jar, 17);
        var twentyOne = MultiReleaseInventory.inspect(jar, 21);
        for (var inventory : List.of(seventeen, twentyOne)) {
            assertEquals(hash, inventory.sha256());
            assertTrue(inventory.multiRelease());
            int target = inventory.targetJava();
            assertEquals(new MultiReleaseInventory.SelectedClass("x/Client.class",
                    MR + target + "/x/Client.class", target, target + 44, 0), selected(inventory, "x/Client.class"));
            assertEquals(0, selected(inventory, "x/Base.class").version());
            assertEquals(11, selected(inventory, "x/Added.class").version());
            assertFalse(inventory.classes().stream().anyMatch(row -> row.entry().contains("NotVersion")));
            assertEquals(8, selected(inventory, "x/TooOld.class").version());
            assertTrue(inventory.effectiveReport().blockers().stream()
                    .anyMatch(s -> s.contains("Nonstandard selected multi-release version")));
            try (var jdk = new JarFile(jar.toFile(), false, ZipFile.OPEN_READ, Runtime.Version.parse("" + target))) {
                for (var row : inventory.classes()) assertEquals(jdk.getJarEntry(row.entry()).getRealName(), row.source());
            }
            assertTrue(inventory.effectiveReport().blockers().stream().anyMatch(s -> s.contains("Signed JAR")));
            assertFalse(inventory.effectiveReport().eligible());
            assertFalse(inventory.effectiveReport().mappings().stream().anyMatch(s -> s.contains("servlet/Filter")));
        }
        assertEquals(List.of("x/Added.class", "x/Base.class", "x/Client.class", "x/TooOld.class"),
                seventeen.classes().stream().map(MultiReleaseInventory.SelectedClass::entry).toList());
        assertEquals(List.of("x/Added.class", "x/Base.class", "x/Client.class", "x/Only21.class", "x/TooOld.class"),
                twentyOne.classes().stream().map(MultiReleaseInventory.SelectedClass::entry).toList());
        assertTrue(seventeen.effectiveReport().mappings().contains("javax/validation/Validator -> jakarta/validation/Validator"));
        assertFalse(seventeen.effectiveReport().mappings().stream().anyMatch(s -> s.contains("javax/mail")));
        assertTrue(twentyOne.effectiveReport().mappings().contains("javax/mail/Message -> jakarta/mail/Message"));
        assertFalse(twentyOne.effectiveReport().mappings().stream().anyMatch(s -> s.contains("javax/validation")));
        assertFalse(new JakartaBridge().scan(jar).eligible());
        assertThrows(IOException.class, () -> new JakartaBridge().transform(jar, dir.resolve("must-not-exist.jar")));
        assertFalse(Files.exists(dir.resolve("must-not-exist.jar")));
        assertEquals(hash, JakartaBridge.sha256(jar));
    }

    @Test void nonMultiReleaseManifestIgnoresVersionDirectories() throws Exception {
        Path jar = fixture(false);
        var inventory = MultiReleaseInventory.inspect(jar, 21);
        assertFalse(inventory.multiRelease());
        assertEquals(List.of("x/Base.class","x/Client.class"), inventory.classes().stream()
                .map(MultiReleaseInventory.SelectedClass::entry).toList());
        assertEquals(0, selected(inventory, "x/Client.class").version());
        assertTrue(inventory.effectiveReport().mappings().contains("javax/servlet/ServletRequest -> jakarta/servlet/ServletRequest"));
        assertFalse(new JakartaBridge().scan(jar).eligible()); // physical unsupported version paths remain blocked.
    }

    @Test void explicitTargetRejectsTooNewPreviewAndModuleHeaders() throws Exception {
        Path jar = dir.resolve("headers.jar");
        var files = Map.of("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".getBytes(StandardCharsets.UTF_8),
                MR + "17/x/New.class", type("x/New", V21, null),
                "x/Preview.class", type("x/Preview", V17 | V_PREVIEW, null),
                "module-info.class", type("module-info", V17, null));
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue()); zip.closeEntry();
            }
        }
        var earlier = MultiReleaseInventory.inspect(jar, 17);
        assertTrue(earlier.effectiveReport().blockers().stream().anyMatch(s -> s.contains("x/New.class (65.0)")));
        assertTrue(earlier.effectiveReport().blockers().stream().anyMatch(s -> s.contains("x/Preview.class (61.65535)")));
        assertTrue(earlier.effectiveReport().blockers().stream().anyMatch(s -> s.contains("module-info.class")));
        assertFalse(MultiReleaseInventory.inspect(jar, 21).effectiveReport().blockers().stream()
                .anyMatch(s -> s.contains("x/New.class (65.0)")));
        assertFalse(new JakartaBridge().scan(jar).eligible());
    }

    @Test void oversizedInventoryFailsWithoutPartialRows() throws Exception {
        Path jar = dir.resolve("large.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < 2300; i++) {
                String name = "x/" + "a".repeat(980) + i;
                zip.putNextEntry(new ZipEntry(name + ".class"));
                zip.write(type(name, V17, null)); zip.closeEntry();
            }
        }
        IOException error = assertThrows(IOException.class, () -> MultiReleaseInventory.inspect(jar, 17));
        assertEquals("Multi-release report exceeds limit", error.getMessage());
        var json = new ByteArrayOutputStream();
        assertEquals(2, Main.run(new String[]{"mr-inventory", jar.toString(), "17", "--json"},
                new PrintStream(json), System.err));
        assertEquals("{\"schemaVersion\":1,\"error\":\"operation_failed\"}", json.toString().trim());
    }

    @Test void cliShowsSelectedPathAndFailsClosedForInvalidTargetOrArchive() throws Exception {
        Path jar = fixture(true);
        var json = new ByteArrayOutputStream();
        assertEquals(1, Main.run(new String[]{"mr-inventory",jar.toString(),"21","--json"},new PrintStream(json),System.err));
        String output = json.toString();
        assertTrue(output.contains("\"targetJava\":21,\"multiRelease\":true"));
        assertTrue(output.contains("\"needsReview\":true"));
        assertTrue(output.contains("\"source\":\"META-INF/versions/21/x/Client.class\",\"version\":21,\"major\":65"));
        assertTrue(output.contains("\"linkagePassed\":null"));
        assertFalse(output.contains(dir.toString()));
        var text = new ByteArrayOutputStream();
        assertEquals(1, Main.run(new String[]{"mr-inventory",jar.toString(),"17"},new PrintStream(text),System.err));
        assertTrue(text.toString().contains("x/Client.class <- META-INF/versions/17/x/Client.class"));
        assertEquals(2, Main.run(new String[]{"mr-inventory",jar.toString(),"18"},System.out,System.err));
        Files.writeString(jar, "not an archive");
        var invalid = new ByteArrayOutputStream();
        assertEquals(2, Main.run(new String[]{"mr-inventory",jar.toString(),"17","--json"},new PrintStream(invalid),System.err));
        assertEquals("{\"schemaVersion\":1,\"error\":\"operation_failed\"}", invalid.toString().trim());
    }
}
