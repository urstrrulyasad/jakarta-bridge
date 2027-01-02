package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import jakarta.servlet.ServletInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import static org.objectweb.asm.Opcodes.*;
import static org.junit.jupiter.api.Assertions.*;

class StreamCallbackTest {
    @TempDir Path dir;

    @Test void refusePreNonblockingStreamBeforePublishing() throws Exception {
        // Minimal Servlet 3.0 shape: read(), but no asynchronous stream callbacks.
        ClassWriter type = new ClassWriter(0);
        type.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "fixture/LegacyStream", null, "javax/servlet/ServletInputStream", null);
        var init = type.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL,"javax/servlet/ServletInputStream","<init>","()V",false);
        init.visitInsn(RETURN);
        init.visitMaxs(1,1);
        init.visitEnd();
        var read = type.visitMethod(ACC_PUBLIC, "read", "()I", null, null);
        read.visitCode();
        read.visitInsn(ICONST_M1);
        read.visitInsn(IRETURN);
        read.visitMaxs(1,1);
        read.visitEnd();
        type.visitEnd();
        Path input = dir.resolve("old.jar"), output = dir.resolve("converted.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(input))) {
            jar.putNextEntry(new JarEntry("fixture/LegacyStream.class"));
            jar.write(type.toByteArray());
            jar.closeEntry();
        }
        Path api = Path.of(ServletInputStream.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        byte[] before = Files.readAllBytes(input);
        var failure = assertThrows(JakartaBridge.LinkageFailure.class,
                () -> new JakartaBridge().migrate(input, output, List.of(api)));
        for (String callback : List.of("isReady()Z","isFinished()Z","setReadListener(Ljakarta/servlet/ReadListener;)V"))
            assertTrue(failure.missing().stream().anyMatch(f -> f.endsWith("jakarta/servlet/ServletInputStream." + callback)),
                    callback);
        assertFalse(Files.exists(output));
        assertArrayEquals(before,Files.readAllBytes(input));
    }
}
