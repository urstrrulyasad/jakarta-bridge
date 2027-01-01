package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

class ScanInventoryTest {
    @TempDir Path root;

    @Test void partialListenerFailureDoesNotPublish() throws Exception {
        Path report = root.resolve("report.json");
        var missing = new ScanInventory.Input("missing","test",null);
        assertThrows(IllegalStateException.class, () ->
                ScanInventory.scan(List.of(missing),"all",0,0,report,row -> {
                    assertEquals(ScanInventory.Action.INCOMPLETE,row.action());
                    assertNull(row.report());
                    throw new IllegalStateException();
                }));
        try (var paths = Files.list(root)) { assertEquals(0,paths.count()); }
    }

    @Test void publishDoesNotReplaceRacingDestination() throws Exception {
        Path report = root.resolve("report.json");
        var missing = new ScanInventory.Input("missing","test",null);
        assertThrows(FileAlreadyExistsException.class, () ->
                ScanInventory.scan(List.of(missing),"all",0,0,report,row ->
                        assertDoesNotThrow(() -> Files.writeString(report,"other writer", StandardOpenOption.CREATE_NEW))));
        assertEquals("other writer",Files.readString(report));
        try (var paths = Files.list(root)) { assertEquals(1,paths.count()); }
    }

    @Test void identicalBasenamesRemainDistinctAndDetailsAreBounded() throws Exception {
        Path jar = root.resolve("secret-cache.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
            for (int i=0;i<101;i++) {
                output.putNextEntry(new JarEntry("META-INF/signer" + i + ".SF"));
                output.closeEntry();
            }
        }
        Path report = root.resolve("inventory.json");
        var rows = new ArrayList<ScanInventory.Row>();
        var first = new ScanInventory.Input("jar:001:utils.jar","scanClasspath",jar);
        var last = new ScanInventory.Input("jar:002:utils.jar","scanClasspath",jar);
        var summary = ScanInventory.scan(List.of(last,first),"scanClasspath",0,1,report,rows::add);
        assertEquals(2,summary.review());
        assertEquals(1,summary.nonJar());
        assertEquals(first,rows.get(0).input());
        assertEquals(101,rows.get(0).report().blockers().size());
        String text = Files.readString(report);
        assertTrue(text.contains("\"sameContentAs\":\"jar:001:utils.jar\""));
        assertTrue(text.contains("\"blockersCount\":101"));
        assertEquals(200,text.split("Signed JAR:",-1).length-1);
        assertFalse(text.contains("secret-cache"));
    }
}
