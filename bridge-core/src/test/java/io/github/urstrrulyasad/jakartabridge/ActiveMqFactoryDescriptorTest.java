package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ActiveMqFactoryDescriptorTest {
    @TempDir Path directory;
    private static final String PREFIX = "META-INF/services/org/apache/activemq/";
    private static final String CONTENT = "class=org.apache.activemq.transport.auto.AutoTcpTransportFactory";

    private Path jar(String name, byte[] data) throws IOException {
        Path path = Files.createTempFile(directory, "factory-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry(name));
            out.write(data);
            out.closeEntry();
        }
        return path;
    }

    @Test void knownFactoryPathsPreserveExactBytesAndAreNotJavaServiceProviders() throws Exception {
        for (String relative : List.of("broker/properties", "groups/simple", "transport/auto+nio+ssl",
                "transport/discoveryagent/static", "transport/logwriters/default", "wireformat/default")) {
            for (String newline : List.of("\r\n", "\n", "")) {
                byte[] data = ("# reviewed literal comment\r\n\r\n" + CONTENT + newline)
                        .getBytes(StandardCharsets.US_ASCII);
                Path input = jar(PREFIX + relative, data);
                var bridge = new JakartaBridge();
                var scan = bridge.scan(input);
                assertTrue(scan.eligible(), scan.blockers().toString());
                assertTrue(scan.mappings().isEmpty());
                Path output = directory.resolve(input.getFileName() + ".output.jar");
                bridge.transform(input, output);
                assertArrayEquals(data, Archive.read(output).get(0).data());
                assertTrue(new LinkageVerifier().verify(output, List.of()).passed());
            }
        }
    }

    @Test void unknownPathOrMalformedPropertiesCannotBypassExistingBlockers() throws Exception {
        var bridge = new JakartaBridge();
        for (String relative : List.of("unknown/foo", "transport/x/y", "transport/x++y",
                "transport/-bad", "transport/" + "a".repeat(100))) {
            Path input = jar(PREFIX + relative, CONTENT.getBytes(StandardCharsets.US_ASCII));
            assertFalse(bridge.scan(input).eligible(), relative);
            assertFalse(new LinkageVerifier().verify(input, List.of()).passed());
        }
        for (String malformed : List.of("", "# class absent", CONTENT + "\n" + CONTENT,
                CONTENT + "\ncustom=value", "class:org.apache.activemq.Factory",
                "class=javax.jms.ConnectionFactory", "class=jakarta.jms.ConnectionFactory",
                "class=org.apache.activemq.Factory\\u0000", "cla\\u0073s=org.apache.activemq.Factory",
                "# escaped\\\n" + CONTENT, "# javax.jms.ConnectionFactory\n" + CONTENT,
                CONTENT + " # trailing property text", CONTENT + "\r# lone carriage return",
                "# non-ASCII é\n" + CONTENT, "#" + "a".repeat(8192) + "\n" + CONTENT)) {
            Path input = jar(PREFIX + "transport/tcp", malformed.getBytes(StandardCharsets.UTF_8));
            var scan = bridge.scan(input);
            assertFalse(scan.eligible(), malformed);
            assertFalse(new LinkageVerifier().verify(input, List.of()).passed());
            Path output = directory.resolve(input.getFileName() + ".blocked.jar");
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
        Path generic = jar("META-INF/services/org.example.Service", CONTENT.getBytes(StandardCharsets.US_ASCII));
        assertFalse(bridge.scan(generic).eligible(), "ordinary ServiceLoader must reject class= syntax");
    }
}
