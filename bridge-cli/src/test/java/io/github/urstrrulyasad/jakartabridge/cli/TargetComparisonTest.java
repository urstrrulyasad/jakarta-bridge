package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class TargetComparisonTest {
    @TempDir Path root;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    private Path jar(String file, String type, byte[] data) throws IOException {
        Path path = root.resolve(file);
        try (var output = new JarOutputStream(Files.newOutputStream(path))) {
            output.putNextEntry(new JarEntry(type + ".class"));
            output.write(data);
            output.closeEntry();
        }
        return path;
    }

    private Path input(boolean commonMissing) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Client", null, "java/lang/Object", null);
        if (commonMissing) writer.visitField(ACC_PUBLIC, "other", "Ljakarta/sample/Common;", null, null).visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "call", "()V", null, null);
        method.visitCode();
        method.visitMethodInsn(INVOKESTATIC, "jakarta/sample/Api", "run", "()V", false);
        method.visitInsn(RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        // Static linkage checks must not initialize or invoke customer code.
        var initializer = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        initializer.visitCode();
        initializer.visitTypeInsn(NEW, "java/lang/AssertionError");
        initializer.visitInsn(DUP);
        initializer.visitMethodInsn(INVOKESPECIAL, "java/lang/AssertionError", "<init>", "()V", false);
        initializer.visitInsn(ATHROW);
        initializer.visitMaxs(2, 0);
        initializer.visitEnd();
        writer.visitEnd();
        return jar("client-private.jar", "app/Client", writer.toByteArray());
    }

    private Path api(String name, String type, boolean member) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, type, null, "java/lang/Object", null);
        if (member) {
            var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "()V", null, null);
            method.visitCode();
            method.visitInsn(RETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        writer.visitEnd();
        return jar(name, type, writer.toByteArray());
    }

    private int cli(String... args) {
        bytes.reset();
        return Main.run(args, new PrintStream(bytes), new PrintStream(OutputStream.nullOutputStream()));
    }

    private int compare(Path input, Path left, Path right) {
        return cli("compare-targets", input.toString(), "--left", left.toString(),
                "--right", right.toString(), "--json");
    }

    @Test void independentTargetsReportMissingMembersAndStrictExitWithoutFallback() throws Exception {
        Path input = input(false);
        Path left = api("old-private.jar", "jakarta/sample/Api", false);
        Path right = api("new-private.jar", "jakarta/sample/Api", true);
        List<String> hashes = List.of(JakartaBridge.sha256(input), JakartaBridge.sha256(left), JakartaBridge.sha256(right));
        assertEquals(1, compare(input, left, right));
        String report = bytes.toString();
        assertTrue(report.contains("\"command\":\"compare-targets\""));
        assertTrue(report.contains("\"linkagePassed\":false"));
        assertTrue(report.contains("\"left\":{\"classpathSha256\":[\"" + hashes.get(1) + "\"],\"linkagePassed\":false"));
        assertTrue(report.contains("\"right\":{\"classpathSha256\":[\"" + hashes.get(2) + "\"],\"linkagePassed\":true"));
        assertTrue(report.contains("\"onlyLeft\":[\"Missing Jakarta method: jakarta/sample/Api.run()V\"]"));
        assertTrue(report.contains("\"onlyRight\":[],\"common\":[]"));
        assertTrue(report.contains("\"inputSha256\":\"" + hashes.get(0) + "\""));
        assertFalse(report.contains("private.jar"));
        assertFalse(report.contains("\"outputSha256\""));
        // Reversing the targets reverses the actual differences but still fails.
        assertEquals(1, compare(input, right, left));
        assertTrue(bytes.toString().contains("\"onlyRight\":[\"Missing Jakarta method: jakarta/sample/Api.run()V\"]"));
        assertEquals(0, compare(input, right, right));
        assertTrue(bytes.toString().contains("\"linkagePassed\":true"));
        assertEquals(hashes, List.of(JakartaBridge.sha256(input), JakartaBridge.sha256(left), JakartaBridge.sha256(right)));
        try (var entries = Files.list(root)) { assertEquals(3, entries.count()); }
    }

    @Test void distinctAndCommonFindingsAreSortedAndRemainSeparate() throws Exception {
        Path input = input(true);
        Path left = api("left.jar", "jakarta/sample/Api", false);
        Path right = api("right.jar", "jakarta/sample/Dummy", false);
        assertEquals(1, compare(input, left, right));
        String report = bytes.toString();
        assertTrue(report.contains("\"onlyLeft\":[\"Missing Jakarta method: jakarta/sample/Api.run()V\"]"));
        assertTrue(report.contains("\"onlyRight\":[\"Missing Jakarta class: jakarta/sample/Api\"]"));
        assertTrue(report.contains("\"common\":[\"Missing Jakarta class: jakarta/sample/Common\"]"));
        assertEquals(1, cli("compare-targets", input.toString(), "--left", left.toString(), "--right", right.toString()));
        assertTrue(bytes.toString().contains("Left target: FAIL"));
        assertTrue(bytes.toString().contains("Right target: FAIL"));
        assertTrue(bytes.toString().contains("No fallback or migration approval"));
    }

    @Test void eachTargetPreservesItsOwnMultiJarClasspathOrder() throws Exception {
        Path input = input(true);
        Path api = api("api.jar", "jakarta/sample/Api", true);
        Path common = api("common.jar", "jakarta/sample/Common", false);
        assertEquals(1, cli("compare-targets", input.toString(), "--left", api.toString(), common.toString(),
                "--right", api.toString(), "--json"));
        String report = bytes.toString();
        assertTrue(report.contains("\"left\":{\"classpathSha256\":[\"" + JakartaBridge.sha256(api)
                + "\",\"" + JakartaBridge.sha256(common) + "\"],\"linkagePassed\":true"));
        assertTrue(report.contains("\"right\":{\"classpathSha256\":[\"" + JakartaBridge.sha256(api)
                + "\"],\"linkagePassed\":false"));
        assertTrue(report.contains("\"onlyRight\":[\"Missing Jakarta class: jakarta/sample/Common\"]"));
    }

    @Test void rejectMissingSeparatorsInvalidArchivesAndRepeatedPaths() throws Exception {
        Path input = input(false), api = api("api.jar", "jakarta/sample/Api", true);
        String i = input.toString(), a = api.toString();
        assertEquals(2, cli("compare-targets", i, a, "--right", a));
        assertEquals(2, cli("compare-targets", i, "--left", "--right", a));
        assertEquals(2, cli("compare-targets", i, "--left", a, "--right"));
        assertEquals(2, cli("compare-targets", i, "--left", a, "--right", a, "--right", a));
        assertEquals(2, cli("compare-targets", i, "--left", a, "--right", a, "--json", a));
        assertEquals(2, cli("compare-targets", i, "--left", a, a, "--right", a));
        assertEquals(2, cli("compare-targets", i, "--left", i, "--right", a));
        assertEquals(2, compare(input, api, root.resolve("missing.jar")));
        Path invalid = Files.writeString(root.resolve("invalid.jar"), "not a zip");
        assertEquals(2, compare(input, api, invalid));
        assertFalse(bytes.toString().contains("\"linkagePassed\""));
        assertTrue(bytes.toString().contains("\"error\":\"operation_failed\""));
    }

    @Test void blockedArtifactStillFailsEvenWithBothTargets() throws Exception {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Legacy", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC, "legacy", "Ljavax/servlet/ServletRequest;", null, null).visitEnd();
        writer.visitEnd();
        Path legacy = jar("legacy.jar", "app/Legacy", writer.toByteArray());
        Path target = api("target.jar", "jakarta/servlet/ServletRequest", false);
        assertEquals(1, compare(legacy, target, target));
        assertTrue(bytes.toString().contains("\"common\":[\"Unmigrated reference: javax/servlet/ServletRequest -> jakarta/servlet/ServletRequest\"]"));
        assertTrue(bytes.toString().contains("\"linkagePassed\":false"));
    }
}
