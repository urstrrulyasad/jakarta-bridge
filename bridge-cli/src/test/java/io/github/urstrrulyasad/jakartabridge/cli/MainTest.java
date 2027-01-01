package io.github.urstrrulyasad.jakartabridge.cli;

import java.io.*;
import java.nio.file.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @TempDir Path root;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    private Path jar(String name, String type, boolean legacy) throws IOException {
        Path file = root.resolve(name);
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, type, null, "java/lang/Object", null);
        if (legacy) writer.visitField(Opcodes.ACC_PUBLIC,"request","Ljavax/servlet/ServletRequest;",null,null).visitEnd();
        writer.visitEnd();
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            jar.putNextEntry(new JarEntry(type + ".class"));
            jar.write(writer.toByteArray());
            jar.closeEntry();
        }
        return file;
    }
    private int cli(String... args) {
        bytes.reset();
        return Main.run(args, new PrintStream(bytes), new PrintStream(OutputStream.nullOutputStream()));
    }

    @Test void migrateRequiresValidClassPathAndPreservesInputs() throws Exception {
        Path original = jar("input.jar","sample/Legacy",true);
        String input = original.toString(), api = jar("api.jar","jakarta/servlet/ServletRequest",false).toString();
        byte[] before = Files.readAllBytes(original);
        Path out = root.resolve("output.jar");
        assertEquals(0,cli("scan",input,"--json"));
        assertTrue(bytes.toString().contains("\"changedClasses\":1"));
        assertEquals(2,cli("migrate",input,out.toString(),"--json"));
        assertFalse(Files.exists(out));
        assertTrue(bytes.toString().contains("\"error\":\"linkage_failed\""));
        assertTrue(bytes.toString().contains("\"linkagePassed\":false"));
        assertTrue(bytes.toString().contains("Missing Jakarta class: jakarta/servlet/ServletRequest"));
        assertFalse(bytes.toString().contains("outputSha256"));
        assertFalse(bytes.toString().contains(input));
        assertEquals(0,cli("migrate",input,out.toString(),api,"--json"));
        assertTrue(bytes.toString().contains("\"linkagePassed\":true"));
        assertFalse(bytes.toString().contains(input));
        byte[] published = Files.readAllBytes(out);
        assertEquals(2,cli("migrate",input,out.toString(),api));
        assertArrayEquals(before,Files.readAllBytes(original));
        assertArrayEquals(published,Files.readAllBytes(out));
        assertEquals(1,cli("verify",out.toString(),"--json"));
        assertEquals(0,cli("verify",out.toString(),api,"--json"));
        assertEquals(2,cli("migrate",input,"--json"));
    }
}
