package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.MavenPomReview;
import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PomReviewTest {
    @TempDir Path dir;
    private static final String ENTRY = "META-INF/maven/example/test/pom.xml";
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private Path jar(String entry, String xml) throws IOException {
        Path path = Files.createTempFile(dir, "private-", ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new JarEntry(entry));
            out.write(xml.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return path;
    }

    private int cli(String... args) {
        output.reset();
        return Main.run(args, new PrintStream(output), new PrintStream(OutputStream.nullOutputStream()));
    }

    @Test void reportsDeclarationContextAndPreservesBlockersWithoutEvaluatingPom() throws Exception {
        String xml = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <properties><secret>private-secret javax.portlet</secret></properties>
                  <dependencyManagement><dependencies><dependency>
                    <groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId>
                    <version>${servlet.version}</version>
                  </dependency></dependencies></dependencyManagement>
                  <dependencies><dependency>
                    <groupId>com.sun.mail</groupId><artifactId>javax.mail</artifactId><version>1.5.6</version><scope>provided</scope>
                    <exclusions><exclusion><groupId>javax.mail</groupId><artifactId>mail</artifactId></exclusion></exclusions>
                  </dependency></dependencies>
                  <profiles><profile><id>optional</id><dependencies><dependency>
                    <groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId><version>2.5</version><scope>test</scope>
                  </dependency></dependencies></profile></profiles>
                  <build><plugins><plugin><dependencies><dependency>
                    <groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId>
                  </dependency></dependencies></plugin></plugins></build>
                </project>
                """;
        Path source = jar(ENTRY, xml);
        String digest = JakartaBridge.sha256(source);
        var result = MavenPomReview.inspect(source);
        assertTrue(result.complete());
        assertEquals(digest, result.inputSha256());
        assertTrue(result.archiveBlockers().stream().anyMatch(s -> s.contains(ENTRY)));
        var refs = result.descriptors().get(0).references();
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("managed_dependency")
                && r.declaredVersion().equals("(nonliteral; not resolved)")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("declared_dependency")
                && r.artifactId().equals("javax.mail") && r.declaredScope().equals("provided")
                && r.guidance().contains("compatible implementation")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("exclusion") && r.artifactId().equals("mail")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("declared_dependency")
                && r.location().contains("profiles") && r.declaredScope().equals("test")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("plugin_dependency")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("legacy_metadata") && r.location().contains("secret")));

        assertEquals(1, cli("pom-review", source.toString(), "--json"));
        String json = output.toString();
        assertTrue(json.contains("\"needsReview\":true"));
        assertTrue(json.contains("\"complete\":true"));
        assertTrue(json.contains("\"archiveBlockers\""));
        assertFalse(json.contains("private-secret"));
        assertFalse(json.contains(source.toString()));
        assertFalse(json.contains("servlet.version"));
        assertEquals(1, cli("pom-review", source.toString()));
        assertTrue(output.toString().contains("not resolved dependencies"));
        assertEquals(1, cli("scan", source.toString(), "--json"));
        Path out = dir.resolve("out.jar");
        assertEquals(2, cli("transform", source.toString(), out.toString()));
        assertFalse(Files.exists(out));
        assertEquals(digest, JakartaBridge.sha256(source));
    }

    @Test void rejectsMalformedAndExternalXmlWithoutExposingEntityOrApprovingMigration() throws Exception {
        Path secret = dir.resolve("private.txt");
        Files.writeString(secret, "do-not-disclose-123");
        for (String xml : new String[]{
                "<!DOCTYPE project [<!ENTITY ext SYSTEM '" + secret.toUri() + "'>]><project>&ext;</project>",
                "<project><dependencies></project>", "<project xmlns='https://example.org/not-maven'/>",
                "<project>" + "<x>".repeat(25) + "</x>".repeat(25) + "</project>"}) {
            Path source = jar(ENTRY, xml);
            assertEquals(2, cli("pom-review", source.toString(), "--json"));
            String json = output.toString();
            assertTrue(json.contains("\"complete\":false"), json);
            assertTrue(json.contains("\"needsReview\":true"), json);
            assertFalse(json.contains("do-not-disclose"));
            assertFalse(json.contains(secret.toString()));
        }
    }

    @Test void foreignOrUnknownShapesAreNotMavenDeclarationsAndEmptyInventoryNeedsReview() throws Exception {
        Path source = jar(ENTRY, """
                <project xmlns="http://maven.apache.org/POM/4.0.0"><dependencies xmlns="">
                  <dependency><groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId></dependency>
                </dependencies></project>
                """);
        var refs = MavenPomReview.inspect(source).descriptors().get(0).references();
        assertTrue(refs.stream().noneMatch(r -> r.kind().endsWith("dependency")));
        assertTrue(refs.stream().anyMatch(r -> r.kind().equals("legacy_metadata")));
        Path noPom = jar("other.xml", "<project/>");
        assertEquals(1, cli("pom-review", noPom.toString(), "--json"));
        assertTrue(output.toString().contains("\"descriptors\":[]"));
        assertEquals(2, cli("pom-review", noPom.toString(), "unexpected", "--json"));
    }
}
