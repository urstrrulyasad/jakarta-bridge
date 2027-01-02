package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class ExceptionDiagnosticNamesTest {
    @TempDir Path directory;
    private static final String LEGACY = "javax.persistence.EntityManagerFactory";
    private static final String TARGET = "jakarta.persistence.EntityManagerFactory";
    private static final String MESSAGE = "] must use [" + LEGACY + "] and preserve [javax.sql.DataSource]";
    private static final String BUILDER = "java/lang/StringBuilder";
    private static final String EXCEPTION = "java/lang/IllegalStateException";
    private static final String STRING_APPEND = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";

    private enum Variant { NORMAL, CAST_EVIDENCE, INSTANCEOF_EVIDENCE, NO_EVIDENCE, STORED_BUILDER, LABEL, JUMP, EXTRA_CALL,
        NON_TERMINAL, NON_THROW, OTHER_USE, CUSTOM_EXCEPTION, OTHER_CONSUMER }

    private byte[] fixture(String message, Variant variant) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(V17, ACC_PUBLIC, "app/Client", null, "java/lang/Object", null);
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "report",
                "(Ljava/lang/Object;Ljava/lang/Throwable;)V", null, null);
        method.visitCode();
        if (variant == Variant.CAST_EVIDENCE || variant == Variant.INSTANCEOF_EVIDENCE) {
            method.visitVarInsn(ALOAD, 0);
            method.visitTypeInsn(variant == Variant.CAST_EVIDENCE ? CHECKCAST : INSTANCEOF,
                    LEGACY.replace('.', '/'));
            method.visitInsn(POP);
        } else if (variant != Variant.NO_EVIDENCE) {
            method.visitLdcInsn(Type.getObjectType(LEGACY.replace('.', '/')));
            method.visitInsn(POP);
        }
        String exception = variant == Variant.CUSTOM_EXCEPTION ? "app/CustomException" : EXCEPTION;
        method.visitTypeInsn(NEW, exception);
        method.visitInsn(DUP);
        method.visitTypeInsn(NEW, BUILDER);
        method.visitInsn(DUP);
        method.visitMethodInsn(INVOKESPECIAL, BUILDER, "<init>", "()V", false);
        if (variant == Variant.STORED_BUILDER) {
            method.visitVarInsn(ASTORE, 2);
            method.visitVarInsn(ALOAD, 2);
        }
        method.visitLdcInsn("Interface [");
        method.visitMethodInsn(INVOKEVIRTUAL, BUILDER, "append", STRING_APPEND, false);
        method.visitVarInsn(ALOAD, 0);
        method.visitMethodInsn(INVOKEVIRTUAL, BUILDER, "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
        method.visitLdcInsn(message);
        if (variant == Variant.LABEL) {
            Label label = new Label();
            method.visitLabel(label);
            method.visitLineNumber(42, label);
        }
        if (variant == Variant.JUMP) {
            Label label = new Label();
            method.visitJumpInsn(GOTO, label);
            method.visitLabel(label);
        }
        if (variant == Variant.OTHER_CONSUMER) {
            method.visitMethodInsn(INVOKESTATIC, "app/Client", "consume", "(Ljava/lang/String;)Ljava/lang/String;", false);
        }
        method.visitMethodInsn(INVOKEVIRTUAL, BUILDER, "append", STRING_APPEND, false);
        if (variant == Variant.EXTRA_CALL)
            method.visitMethodInsn(INVOKESTATIC, "app/Client", "touch", "()V", false);
        if (variant == Variant.NON_TERMINAL) {
            method.visitLdcInsn("!");
            method.visitMethodInsn(INVOKEVIRTUAL, BUILDER, "append", STRING_APPEND, false);
        }
        method.visitMethodInsn(INVOKEVIRTUAL, BUILDER, "toString", "()Ljava/lang/String;", false);
        method.visitVarInsn(ALOAD, 1);
        method.visitMethodInsn(INVOKESPECIAL, exception, "<init>", "(Ljava/lang/String;Ljava/lang/Throwable;)V", false);
        if (variant == Variant.NON_THROW) {
            method.visitInsn(POP);
            method.visitInsn(RETURN);
        } else method.visitInsn(ATHROW);
        method.visitMaxs(0, 0);
        method.visitEnd();
        if (variant == Variant.OTHER_USE) {
            method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", "()Ljava/lang/String;", null, null);
            method.visitCode();
            method.visitLdcInsn(message);
            method.visitInsn(ARETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private Path jar(Map<String, byte[]> entries) throws IOException {
        Path path = Files.createTempFile(directory, "fixture-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return path;
    }

    private Path candidate(String message, Variant variant) throws IOException {
        return jar(Map.of("app/Client.class", fixture(message, variant)));
    }

    @Test void thrownBuiltInExceptionChangesOnlyProvenNamesAndRetainsRealLinkageGate() throws Exception {
        Path input = candidate(MESSAGE, Variant.NORMAL);
        Path output = directory.resolve("transformed.jar");
        var bridge = new JakartaBridge();
        var scan = bridge.scan(input);
        assertTrue(scan.eligible(), scan.blockers().toString());
        assertTrue(scan.mappings().contains("Bracketed exception type name: " + LEGACY + " -> " + TARGET));
        String originalHash = JakartaBridge.sha256(input);
        bridge.transform(input, output);
        assertEquals(originalHash, JakartaBridge.sha256(input));
        assertTrue(bridge.scan(output).mappings().isEmpty());
        var literals = new ArrayList<Object>();
        new ClassReader(Archive.read(output).get(0).data()).accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                        String signature, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitLdcInsn(Object value) { literals.add(value); }
                };
            }
        }, 0);
        assertTrue(literals.contains(MESSAGE.replace(LEGACY, TARGET)));
        assertFalse(literals.contains(MESSAGE));
        assertTrue(literals.contains(Type.getObjectType(TARGET.replace('.', '/'))));
        var verifier = new LinkageVerifier();
        assertTrue(verifier.verify(output, List.of()).missing().contains(
                "Missing Jakarta class: " + TARGET.replace('.', '/')));
        var target = new ClassWriter(0);
        target.visit(V17, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, TARGET.replace('.', '/'),
                null, "java/lang/Object", null);
        target.visitEnd();
        assertTrue(verifier.verify(output, List.of(jar(Map.of(
                TARGET.replace('.', '/') + ".class", target.toByteArray())))).passed());
    }

    @Test void directTypeInstructionsProvideIndependentExceptionEvidenceButRemainLinkageChecked() throws Exception {
        for (Variant variant : List.of(Variant.CAST_EVIDENCE, Variant.INSTANCEOF_EVIDENCE)) {
            Path input = candidate(MESSAGE, variant);
            var bridge = new JakartaBridge();
            var scan = bridge.scan(input);
            assertTrue(scan.eligible(), scan.blockers().toString());
            assertTrue(scan.mappings().contains("Bracketed exception type name: " + LEGACY + " -> " + TARGET));
            Path output = directory.resolve(variant.name() + ".jar");
            bridge.transform(input, output);
            assertTrue(bridge.scan(output).mappings().isEmpty());
            assertTrue(new LinkageVerifier().verify(output, List.of()).missing().contains(
                    "Missing Jakarta class: " + TARGET.replace('.', '/')));
        }
    }

    @Test void escapedOrAmbiguousDiagnosticStringsAreNeverApproved() throws Exception {
        var bridge = new JakartaBridge();
        for (Variant variant : Variant.values()) {
            if (variant == Variant.NORMAL || variant == Variant.CAST_EVIDENCE
                    || variant == Variant.INSTANCEOF_EVIDENCE) continue;
            Path input = candidate(MESSAGE, variant);
            assertFalse(bridge.scan(input).eligible(), variant.name());
            Path output = directory.resolve(variant.name() + ".jar");
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
        for (String message : List.of("Unquoted " + LEGACY,
                MESSAGE + " [javax.persistence.Unknown]", MESSAGE + " javax.persistence.Unknown",
                "Not a type [" + LEGACY + ".suffix]")) {
            Path input = candidate(message, Variant.NORMAL);
            assertFalse(bridge.scan(input).eligible(), message);
        }
    }
}
