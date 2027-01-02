package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.BundleInventory;
import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import java.util.*;
import org.objectweb.asm.ClassWriter;
import static org.objectweb.asm.Opcodes.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BundleTest {
    @TempDir Path root;

    private static byte[] zip(String name, byte[] data) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(data);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static byte[] zip(Map<String,byte[]> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] type(String name) {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    @Test void duplicateOrdinaryClassEntriesAndOwnersAreSortedAcrossDirectLibraries() throws Exception {
        byte[] one = zip(Map.of("p/Unique.class", type("p/Unique"),
                "p/Shared.class", type("p/Shared"), "p/Another.class", type("p/Another"),
                "module-info.class", new byte[]{1}, "META-INF/versions/17/p/Versioned.class", new byte[]{1}));
        byte[] two = zip(Map.of("p/Shared.class", type("p/Shared"),
                "p/Another.class", type("p/Another"), "module-info.class", new byte[]{1},
                "META-INF/versions/17/p/Versioned.class", new byte[]{1},
                "nested.jar", zip("p/Unique.class", type("p/Unique"))));
        String boot = "BOOT-INF/lib/z.jar", war = "WEB-INF/lib/a\"b.jar", provided = "WEB-INF/lib-provided/a.jar";
        var entries = new LinkedHashMap<String,byte[]>();
        entries.put(war, two);
        entries.put(provided, two);
        entries.put(boot, one);
        // Neither outer app classes nor non-direct library paths are included.
        entries.put("BOOT-INF/classes/p/Unique.class", type("p/Unique"));
        entries.put("WEB-INF/lib/sub/a.jar", one);
        Path input = root.resolve("bundle.war");
        Files.write(input, zip(entries));
        byte[] original = Files.readAllBytes(input);
        var result = BundleInventory.inspect(input);
        var owners = List.of(boot, provided, war);
        assertEquals(Map.of("p/Shared.class", owners, "p/Another.class", owners), result.duplicateClasses());
        assertEquals(List.of("p/Another.class", "p/Shared.class"), new ArrayList<>(result.duplicateClasses().keySet()));
        assertEquals(List.of(war, provided, boot), result.libraries().stream().map(BundleInventory.Library::entry).toList());
        assertTrue(new BundleInventory(result.sha256(), result.libraries()).duplicateClasses().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.duplicateClasses().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.duplicateClasses().get("p/Shared.class").clear());
        var json = new ByteArrayOutputStream();
        assertEquals(1, Main.run(new String[]{"bundle", input.toString(), "--json"}, new PrintStream(json), System.err));
        String report = json.toString();
        assertTrue(report.contains("\"duplicateClasses\":[{\"entry\":\"p/Another.class\",\"owners\":[\"BOOT-INF/lib/z.jar\","
                + "\"WEB-INF/lib-provided/a.jar\",\"WEB-INF/lib/a\\\"b.jar\"]}"));
        assertFalse(report.contains(root.toString()));
        var text = new ByteArrayOutputStream();
        assertEquals(1, Main.run(new String[]{"bundle", input.toString()}, new PrintStream(text), System.err));
        assertTrue(text.toString().contains("Duplicate class entry: p/Shared.class in " + String.join(", ", owners)));
        assertArrayEquals(original, Files.readAllBytes(input));
        assertFalse(new JakartaBridge().scan(input).eligible());
        var reverse = new LinkedHashMap<String,byte[]>();
        var keys = new ArrayList<>(entries.keySet());
        Collections.reverse(keys);
        keys.forEach(key -> reverse.put(key, entries.get(key)));
        Files.write(input, zip(reverse));
        assertEquals(result.duplicateClasses(), BundleInventory.inspect(input).duplicateClasses());
        try (var files = Files.list(root)) { assertEquals(1, files.count()); }
    }

    @Test void ownerAssociationBudgetFailsClosedEvenWithoutDuplicates() throws Exception {
        var entries = new LinkedHashMap<String,byte[]>();
        for (int i = 0; i < 4300; i++) {
            String name = "p/Class" + i;
            entries.put(name + ".class", type(name));
        }
        Path input = root.resolve("large.jar");
        Files.write(input, zip("BOOT-INF/lib/" + "a".repeat(1000) + ".jar", zip(entries)));
        var failure = assertThrows(IOException.class, () -> BundleInventory.inspect(input));
        assertEquals("Bundle report exceeds limit", failure.getMessage());
        var json = new ByteArrayOutputStream();
        assertEquals(2, Main.run(new String[]{"bundle", input.toString(), "--json"}, new PrintStream(json), System.err));
        assertEquals("{\"schemaVersion\":1,\"error\":\"operation_failed\"}", json.toString().trim());
    }

    @Test void directLibrariesReportWithoutRepackingOrGrantingEligibility() throws Exception {
        byte[] lib = zip("META-INF/services/javax.servlet.Filter", "example.Filter\n".getBytes());
        Path input = root.resolve("demo.war");
        for (String prefix : new String[]{"BOOT-INF/lib/", "WEB-INF/lib/", "WEB-INF/lib-provided/"}) {
            byte[] bytes = zip(prefix + "a\"b.jar", lib);
            Files.write(input, bytes);
            var json = new ByteArrayOutputStream();
            assertEquals(1, Main.run(new String[]{"bundle",input.toString(),"--json"}, new PrintStream(json), System.err));
            assertTrue(json.toString().contains("\"needsReview\":true"));
            assertTrue(json.toString().contains(prefix + "a\\\"b.jar"));
            assertTrue(json.toString().contains("javax.servlet.Filter -> jakarta.servlet.Filter"));
            assertFalse(json.toString().contains(root.toString()));
            assertFalse(new JakartaBridge().scan(input).eligible());
            assertArrayEquals(bytes, Files.readAllBytes(input));
        }
        try (var files = Files.list(root)) { assertEquals(1, files.count()); }
    }

    @Test void noRecursiveExpansionOrSignedApproval() throws Exception {
        Path input = root.resolve("app.jar");
        for (String name : new String[]{"META-INF/SIG-ONE", "more.jar"}) {
            Files.write(input, zip("BOOT-INF/lib/a.jar", zip(name, new byte[]{1})));
            var inventory = BundleInventory.inspect(input);
            assertEquals(1, inventory.libraries().size());
            assertFalse(inventory.libraries().get(0).report().eligible());
        }
    }

    @Test void malformedOrUnsafeInputsFailWithoutPartialReport() throws Exception {
        Path input = root.resolve("app.jar");
        for (byte[] data : new byte[][]{zip("a.jar", new byte[0]), zip("BOOT-INF/lib/sub/a.jar", new byte[0]),
                zip("BOOT-INF/lib/a.jar", new byte[]{1}), zip("WEB-INF/lib/a.jar", zip("../file",new byte[0])),
                zip("WEB-INF/lib/a.jar", zip("file",new byte[2_000_000]))}) {
            Files.write(input, data);
            assertThrows(IOException.class, () -> BundleInventory.inspect(input));
            var json = new ByteArrayOutputStream();
            assertEquals(2, Main.run(new String[]{"bundle",input.toString(),"--json"}, new PrintStream(json), System.err));
            assertEquals("{\"schemaVersion\":1,\"error\":\"operation_failed\"}", json.toString().trim());
        }
    }
}
