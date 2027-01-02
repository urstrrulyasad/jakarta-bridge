package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class BlockedReportTest {
    @TempDir Path root;

    @Test void reportOriginalBlockersWithoutPublishingOrClaimingLinkage() throws Exception {
        Path input = root.resolve("original.jar"), output = root.resolve("output.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(input))) {
            jar.putNextEntry(new JarEntry("META-INF/EXAMPLE.SF"));
            jar.write(1);
            jar.closeEntry();
            jar.putNextEntry(new JarEntry("META-INF/quoted\"é.RSA"));
            jar.write(2);
            jar.closeEntry();
        }
        byte[] before = Files.readAllBytes(input);
        var bridge = new JakartaBridge();
        var report = bridge.scan(input);
        var failure = assertThrows(JakartaBridge.TransformationBlocked.class,
                () -> bridge.migrate(input, output, List.of()));
        assertEquals(report.sha256(), failure.inputSha256());
        assertEquals(report.blockers(), failure.blockers());
        assertThrows(UnsupportedOperationException.class, () -> failure.blockers().clear());

        for (String command : List.of("transform", "migrate")) {
            var out = new ByteArrayOutputStream();
            var err = new ByteArrayOutputStream();
            assertEquals(2, Main.run(new String[]{command, input.toString(), output.toString(), "--json"},
                    new PrintStream(out), new PrintStream(err)));
            assertEquals(0, err.size());
            assertEquals("{\"schemaVersion\":1,\"command\":\"" + command
                    + "\",\"error\":\"transformation_blocked\",\"inputSha256\":\"" + report.sha256()
                    + "\",\"eligible\":false,\"blockers\":[\"Signed JAR: META-INF/EXAMPLE.SF\","
                    + "\"Signed JAR: META-INF/quoted\\\"\\u00e9.RSA\"],\"linkagePassed\":null}",
                    out.toString(StandardCharsets.US_ASCII).strip());
            assertArrayEquals(before, Files.readAllBytes(input));
            try (var files = Files.list(root)) {
                assertEquals(List.of(input), files.toList());
            }
        }
    }

    @Test void preserveGenericFailureAndExistingOutputOnIoError() throws Exception {
        Path input = root.resolve("missing.jar"), output = Files.writeString(root.resolve("old.jar"), "old");
        var bytes = new ByteArrayOutputStream();
        var stream = new PrintStream(bytes);
        assertEquals(2, Main.run(new String[]{"migrate", input.toString(), output.toString(), "--json"}, stream, stream));
        assertEquals("{\"schemaVersion\":1,\"error\":\"operation_failed\"}", bytes.toString().strip());
        assertEquals("old", Files.readString(output));
    }
}
