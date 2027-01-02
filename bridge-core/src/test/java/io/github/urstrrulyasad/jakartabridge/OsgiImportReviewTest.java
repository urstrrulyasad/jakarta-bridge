package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class OsgiImportReviewTest {
    @TempDir Path directory;

    @Test void versionedImportsAreReportedWithoutPublishingAReplacement() throws Exception {
        // Representative Wicket/CXF imports; range commas are not clause separators.
        String manifest = "Manifest-Version: 1.0\r\n"
                + "Bundle-ManifestVersion: 2\r\n"
                + "Import-Package: javax.servlet.http;version=\"[3.1,4)\",javax.security.auth,\r\n"
                + " javax.annotation;version=\"[1.2,2)\",javax.ws.rs;version=\"[2.1,3)\",\r\n"
                + " javax.transaction.xa;version=1.0,javax.sql;version=1.0\r\n"
                + "Export-Package: sample;version=\"1.0.0\";uses:=\"javax.servlet.http\"\r\n\r\n";
        Path input = directory.resolve("bundle.jar");
        Path output = directory.resolve("migrated.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(input))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write(manifest.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        var bridge = new JakartaBridge();
        String hash = JakartaBridge.sha256(input);
        var report = bridge.scan(input);
        assertFalse(report.eligible());
        assertTrue(report.blockers().contains("Legacy reference in manifest"));
        assertTrue(report.blockers().contains("Unmapped resource reference: META-INF/MANIFEST.MF"));
        assertTrue(report.blockers().contains("OSGi import requires explicit target version review: javax.servlet.http [3.1,4)"));
        assertTrue(report.blockers().contains("OSGi import requires explicit target version review: javax.annotation [1.2,2)"));
        assertTrue(report.blockers().contains("OSGi import requires explicit target version review: javax.ws.rs [2.1,3)"));
        assertFalse(report.blockers().stream().anyMatch(b -> b.contains("javax.sql") || b.contains("javax.transaction.xa")
                || b.contains("javax.security.auth")));
        assertThrows(IOException.class, () -> bridge.transform(input, output));
        assertFalse(Files.exists(output));
        assertEquals(hash, JakartaBridge.sha256(input));
    }

    @Test void diagnosticsSkipAmbiguousAndMalformedVersions() {
        Set<String> blockers = new TreeSet<>();
        OsgiImportReview.explain("javax.servlet;version=\"[3.1,4)\",javax.ws.rs;version=\"[2.1,3)\"", blockers);
        assertEquals(2, blockers.size());
        blockers.clear();
        for (String header : new String[] {
                "javax.servlet;version=\"[3.1,4)",
                "javax.servlet;version=1;specification-version=2",
                "javax.servlet;version=unknown",
                "javax.servlet.*;version=1",
                "javax.transaction.xa;version=1",
                "javax.annotation.processing;version=1",
                "javax.security.auth;version=1"
        }) OsgiImportReview.explain(header, blockers);
        assertTrue(blockers.isEmpty());
    }
}
