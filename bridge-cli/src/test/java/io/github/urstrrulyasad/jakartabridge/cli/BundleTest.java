package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.BundleInventory;
import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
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
