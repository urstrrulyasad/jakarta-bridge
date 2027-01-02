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
    @Test void rollbackRequiresSavedDigestsAndNewDestination() throws Exception {
        Path original=jar("legacy.jar","sample/Legacy",true), generated=root.resolve("jakarta.jar");
        Path api=jar("api.jar","jakarta/servlet/ServletRequest",false), recovered=root.resolve("recovered.jar");
        assertEquals(0,cli("migrate",original.toString(),generated.toString(),api.toString(),"--json"));
        String report=bytes.toString();
        String inputDigest=io.github.urstrrulyasad.jakartabridge.JakartaBridge.sha256(original);
        String outputDigest=io.github.urstrrulyasad.jakartabridge.JakartaBridge.sha256(generated);
        assertTrue(report.contains(inputDigest)); assertTrue(report.contains(outputDigest));
        assertEquals(2,cli("rollback",original.toString(),generated.toString(),recovered.toString(),
                inputDigest,"0".repeat(64),"--json"));
        assertFalse(Files.exists(recovered));
        assertEquals(0,cli("rollback",original.toString(),generated.toString(),recovered.toString(),
                inputDigest,outputDigest,"--json"));
        assertTrue(bytes.toString().contains(inputDigest));
        assertEquals(-1, Files.mismatch(original,recovered));
        assertEquals(2,cli("rollback",original.toString(),generated.toString(),recovered.toString(),
                inputDigest,outputDigest));
        assertEquals(-1, Files.mismatch(original,recovered));
    }

    @Test void planKeepsOrderFlagsDuplicateOwnersAndOmitsPaths() throws Exception {
        var a = jar("private.jar", "sample/A", true);
        var b = jar("other.jar", "sample/A", false);
        assertEquals(1,cli("plan",a.toString(),b.toString(),"--json"));
        String json = bytes.toString();
        assertTrue(json.contains("\"needsReview\":true"));
        assertTrue(json.contains("\"index\":1,\"action\":\"MIGRATE\""));
        assertTrue(json.contains("\"index\":2,\"action\":\"NO_MAPPING\""));
        assertTrue(json.contains("\"entry\":\"sample/A.class\",\"inputs\":[1, 2]"));
        assertFalse(json.contains("private.jar"));
        assertEquals(0,cli("plan",a.toString(),"--json"));
        assertTrue(bytes.toString().contains("\"needsReview\":false"));
    }

    @Test void planReportsBlockedJarsAndRejectsInvalidInputs() throws Exception {
        var api = jar("old.jar", "javax/servlet/ServletRequest", false);
        assertEquals(1,cli("plan",api.toString(),"--json"));
        assertTrue(bytes.toString().contains("\"action\":\"REVIEW\""));
        assertEquals(1,cli("plan",api.toString()));
        assertTrue(bytes.toString().contains("BLOCKED:"));
        assertEquals(2,cli("plan",api.toString(),"missing.jar","--json"));
        assertFalse(bytes.toString().contains("artifacts"));
        assertThrows(IOException.class, () -> io.github.urstrrulyasad.jakartabridge.MigrationPlan
                .inspect(java.util.Collections.nCopies(257,api)));
    }

    @Test void migrateMembersRequiresCompanionEvidenceEvenWithValidJakartaApi() throws Exception {
        String input=jar("input.jar","sample/Legacy",true).toString();
        String api=jar("api.jar","jakarta/servlet/ServletRequest",false).toString();
        Path output=root.resolve("never.jar");
        assertEquals(2,cli("migrate-members",input,output.toString(),"--json"));
        assertEquals(1,cli("migrate-members",input,output.toString(),api,"--json"));
        String report=bytes.toString();
        assertTrue(report.contains("\"command\":\"migrate-members\""));
        assertTrue(report.contains("\"selectedMemberCheckPassed\":false"));
        assertTrue(report.contains("\"selectedReferences\":0"));
        assertFalse(report.contains("outputSha256"));
        assertFalse(report.contains(input));
        assertFalse(Files.exists(output));
    }

    @Test void migrateTargetMembersReportsRuntimeAndRefusesUnknownScope() throws Exception {
        int version=Runtime.version().feature();
        if(version!=17 && version!=21) return;
        String input=jar("input.jar","sample/Legacy",true).toString();
        String api=jar("api.jar","jakarta/servlet/ServletRequest",false).toString();
        Path output=root.resolve("never.jar");
        assertEquals(2,cli("migrate-target-members",input,output.toString(),"16",api,"--json"));
        assertEquals(2,cli("migrate-target-members",input,output.toString(),version==17?"21":"17",api,"--json"));
        assertEquals(2,cli("migrate-target-members",input,output.toString(),String.valueOf(version),"--json"));
        assertEquals(1,cli("migrate-target-members",input,output.toString(),String.valueOf(version),api,"--json"));
        assertTrue(bytes.toString().contains("\"command\":\"migrate-target-members\""));
        assertTrue(bytes.toString().contains("\"targetJava\":"+version));
        assertTrue(bytes.toString().contains("\"selectedMemberCheckPassed\":false"));
        assertTrue(bytes.toString().contains("\"classpathSha256\":["));
        assertFalse(bytes.toString().contains("outputSha256"));
        assertFalse(bytes.toString().contains(input));
        assertFalse(Files.exists(output));
    }
}
