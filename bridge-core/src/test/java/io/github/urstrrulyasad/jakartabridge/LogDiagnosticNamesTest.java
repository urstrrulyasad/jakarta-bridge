package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class LogDiagnosticNamesTest {
    @TempDir Path dir;
    private static final String MESSAGE = "Found 'javax.servlet.ServletRequest' (JDBC 'javax.sql.DataSource' unchanged)";

    private byte[] fixture(String message, boolean evidence, boolean otherUse,
                           String loggerOwner, String loggerDescriptor, boolean label) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "sample/Bean", null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "log",
                "(L" + loggerOwner + ";)V", null, null);
        method.visitCode();
        if (evidence) {
            method.visitLdcInsn("javax.servlet.ServletRequest");
            method.visitInsn(Opcodes.POP);
        }
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitLdcInsn(message);
        if (label) {
            Label separate = new Label();
            method.visitLabel(separate);
            method.visitLineNumber(10, separate);
        }
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, loggerOwner, "trace", loggerDescriptor, true);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(2, 1);
        method.visitEnd();
        if (otherUse) {
            method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "value", "()Ljava/lang/String;", null, null);
            method.visitCode();
            method.visitLdcInsn(message);
            method.visitInsn(Opcodes.ARETURN);
            method.visitMaxs(1, 0);
            method.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private Path jar(Map<String, byte[]> entries) throws IOException {
        Path path = Files.createTempFile(dir, "api-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return path;
    }

    private Path candidate(String message, boolean evidence, boolean otherUse, String owner, String descriptor)
            throws IOException {
        return jar(Map.of("sample/Bean.class", fixture(message, evidence, otherUse, owner, descriptor, false)));
    }

    @Test void directDiagnosticWithSeparateTypeEvidenceMigratesAndStillRequiresTarget() throws Exception {
        Path input = candidate(MESSAGE, true, false, "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V");
        Path output = dir.resolve("output.jar");
        var bridge = new JakartaBridge();
        var scan = bridge.scan(input);
        assertTrue(scan.eligible(), scan.blockers().toString());
        assertEquals(1, scan.changedClasses());
        assertTrue(scan.mappings().contains("Quoted logging type name: javax.servlet.ServletRequest -> jakarta.servlet.ServletRequest"));
        bridge.transform(input, output);
        assertTrue(bridge.scan(output).mappings().isEmpty());
        var report = new LinkageVerifier().verify(output, List.of());
        assertFalse(report.passed());
        assertTrue(report.missing().contains("Missing Jakarta class: jakarta/servlet/ServletRequest"));
        var target = new ClassWriter(0);
        target.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "jakarta/servlet/ServletRequest", null, "java/lang/Object", null);
        target.visitEnd();
        assertTrue(new LinkageVerifier().verify(output, List.of(
                jar(Map.of("jakarta/servlet/ServletRequest.class", target.toByteArray())))).passed());
        byte[] bytes = Archive.read(output).get(0).data();
        String constantPool = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(constantPool.contains("Found 'jakarta.servlet.ServletRequest' (JDBC 'javax.sql.DataSource' unchanged)"));
        assertFalse(constantPool.contains(MESSAGE));
    }

    @Test void unsupportedContextsAndUnprovenTypesAreStillBlocked() throws Exception {
        var bridge = new JakartaBridge();
        List<Path> candidates = List.of(
                candidate(MESSAGE, false, false, "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V"),
                candidate(MESSAGE, true, true, "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V"),
                candidate(MESSAGE, true, false, "sample/Log", "(Ljava/lang/Object;)V"),
                candidate(MESSAGE, true, false, "org/apache/commons/logging/Log", "(Ljava/lang/String;)V"),
                candidate(MESSAGE + " 'javax.servlet.ServletResponse'", true, false,
                        "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V"),
                candidate("Unquoted javax.servlet.ServletRequest", true, false,
                        "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V"),
                jar(Map.of("sample/Bean.class", fixture(MESSAGE, true, false,
                        "org/apache/commons/logging/Log", "(Ljava/lang/Object;)V", true)))
        );
        for (Path input : candidates) {
            assertFalse(bridge.scan(input).eligible(), input.toString());
            Path output = dir.resolve(input.getFileName() + ".out");
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
    }
}
