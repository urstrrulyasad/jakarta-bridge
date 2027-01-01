package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

/** Synthetic bytecode fixtures are parsed, never loaded. */
class CompatibilityTest {
    @TempDir Path dir;
    private static final String API = "jakarta/servlet/Example";
    private static final String OLD = "javax/servlet/Example";
    private static final String CLIENT = "app/Client";
    private final JakartaBridge bridge = new JakartaBridge();
    private final LinkageVerifier verifier = new LinkageVerifier();

    private Path jar(Map<String,byte[]> files) throws IOException {
        Path file = Files.createTempFile(dir, "input-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : files.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    private static ClassWriter type(String name, int flags, String... interfaces) {
        var writer = new ClassWriter(0);
        writer.visit(V17, flags, name, null, "java/lang/Object", interfaces);
        return writer;
    }

    private static void constructor(ClassWriter writer, int access) {
        var init = writer.visitMethod(access, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
    }

    private Path target(ClassWriter writer) throws IOException {
        return jar(Map.of(API + ".class", writer.toByteArray()));
    }

    private Path transformed(ClassWriter client) throws IOException {
        Path file = dir.resolve("transformed.jar");
        bridge.transform(jar(Map.of(CLIENT + ".class", client.toByteArray())), file);
        return file;
    }

    @Test void reflectiveArrayNamesAndDescriptorsRequireTargetClasses() throws IOException {
        var client = type(CLIENT, ACC_PUBLIC);
        client.visitField(ACC_STATIC | ACC_FINAL, "array", "Ljava/lang/String;", null, "[[Ljavax.servlet.Example;").visitEnd();
        client.visitField(ACC_STATIC | ACC_FINAL, "descriptor", "Ljava/lang/String;", null, "Ljavax/servlet/Example;").visitEnd();
        client.visitField(ACC_STATIC | ACC_FINAL, "sql", "Ljava/lang/String;", null, "[Ljavax.sql.DataSource;").visitEnd();
        Path output = transformed(client);
        String bytes = new String(Archive.read(output).get(0).data(), StandardCharsets.ISO_8859_1);
        assertTrue(bytes.contains("[[Ljakarta.servlet.Example;"));
        assertTrue(bytes.contains("Ljakarta/servlet/Example;"));
        assertTrue(bytes.contains("[Ljavax.sql.DataSource;"));
        assertTrue(verifier.verify(output, List.of()).missing().contains("Missing Jakarta class: " + API));
        assertTrue(verifier.verify(output, List.of(target(type(API, ACC_PUBLIC)))).passed());
    }

    @Test void memberAndInterfaceCollisionsBlockOutput() throws IOException {
        var client = type(CLIENT, ACC_PUBLIC | ACC_ABSTRACT, API, OLD);
        for (String name : List.of(API, OLD)) {
            client.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "apply", "(L" + name + ";)V", null, null).visitEnd();
            client.visitField(ACC_PUBLIC, "ref", "L" + name + ";", null, null).visitEnd();
        }
        Path input = jar(Map.of(CLIENT + ".class", client.toByteArray()));
        var blockers = bridge.scan(input).blockers();
        for (String kind : List.of("interface", "field", "method"))
            assertTrue(blockers.stream().anyMatch(x -> x.contains(kind + " collision")));
        Path output = dir.resolve("blocked.jar");
        assertThrows(IOException.class, () -> bridge.transform(input, output));
        assertFalse(Files.exists(output));
    }

    @Test void serviceProvidersMustExistImplementServiceAndHavePublicConstructor() throws IOException {
        String descriptor = "META-INF/services/javax.servlet.Example";
        byte[] config = "  # javax.servlet.Example\r\n\tapp.Client  # adapter\r\n".getBytes(StandardCharsets.UTF_8);
        Path api = target(type(API, ACC_PUBLIC | ACC_ABSTRACT | ACC_INTERFACE));
        Path input = jar(Map.of(descriptor, config));
        Path output = dir.resolve("service.jar");
        assertThrows(IOException.class, () -> bridge.migrate(input, output, List.of(api)));
        assertFalse(Files.exists(output));
        for (int flags : List.of(ACC_PRIVATE, ACC_PUBLIC)) {
            var bad = flags == ACC_PRIVATE ? type(CLIENT, ACC_PUBLIC, API) : type(CLIENT, ACC_PUBLIC);
            constructor(bad, flags);
            Path cp = jar(Map.of(CLIENT + ".class", bad.toByteArray()));
            assertThrows(IOException.class, () -> bridge.migrate(input, output, List.of(api, cp)));
            assertFalse(Files.exists(output));
        }
        var provider = type(CLIENT, ACC_PUBLIC, OLD);
        constructor(provider, ACC_PUBLIC);
        var valid = jar(Map.of(descriptor, config, CLIENT + ".class", provider.toByteArray()));
        assertTrue(bridge.migrate(valid, output, List.of(api)).findings().passed());
        var service = Archive.read(output).stream().filter(e -> e.name().startsWith("META-INF/services/")).findFirst().orElseThrow();
        assertEquals("META-INF/services/jakarta.servlet.Example", service.name());
        assertArrayEquals(config, service.data());
        assertTrue(bridge.scan(output).mappings().isEmpty());
    }

    @Test void providerMappingsPreserveFormattingAndRejectInvalidNames() throws IOException {
        String descriptor = "META-INF/services/app.Service";
        var output = dir.resolve("services.jar");
        String config = "  javax.servlet.Example \t# javax.servlet.Example\r\n\r\n";
        bridge.transform(jar(Map.of(descriptor, config.getBytes(StandardCharsets.UTF_8))), output);
        assertEquals(config.replaceFirst("javax", "jakarta"), new String(Archive.read(output).get(0).data(), StandardCharsets.UTF_8));
        for (String bad : List.of(".example", "example.", "foo..Bar", "foo bar", "foo/Bar"))
            assertFalse(bridge.scan(jar(Map.of(descriptor, bad.getBytes(StandardCharsets.UTF_8)))).eligible());
    }

    @Test void rejectsChangedMemberKindsAccessAndMethodHandles() throws IOException {
        var client = type(CLIENT, ACC_PUBLIC);
        var method = client.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "()V", null, null);
        method.visitCode();
        method.visitMethodInsn(INVOKESTATIC, OLD, "start", "()V", false);
        method.visitLdcInsn(new Handle(H_INVOKESTATIC, OLD, "handle", "()V", false));
        method.visitInsn(POP);
        method.visitInsn(ICONST_0);
        method.visitFieldInsn(PUTSTATIC, OLD, "value", "I");
        method.visitInsn(RETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        Path migrated = transformed(client);
        var bad = type(API, ACC_PUBLIC | ACC_ABSTRACT);
        bad.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "start", "()V", null, null).visitEnd();
        bad.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_NATIVE, "handle", "()V", null, null).visitEnd();
        bad.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "value", "I", null, 1).visitEnd();
        var findings = verifier.verify(migrated, List.of(target(bad))).missing();
        assertTrue(findings.contains("Incompatible Jakarta static/instance method: " + API + ".start()V"));
        assertTrue(findings.contains("Inaccessible Jakarta method: " + API + ".handle()V from " + CLIENT));
        assertTrue(findings.contains("Write to final Jakarta field: " + API + ".valueI"));
        var good = type(API, ACC_PUBLIC);
        good.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_NATIVE, "start", "()V", null, null).visitEnd();
        good.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_NATIVE, "handle", "()V", null, null).visitEnd();
        good.visitField(ACC_PUBLIC | ACC_STATIC, "value", "I", null, null).visitEnd();
        assertTrue(verifier.verify(migrated, List.of(target(good))).passed());
    }

    @Test void interfaceInvocationChecksHierarchyAndDispatchKind() throws IOException {
        var client = type(CLIENT, ACC_PUBLIC);
        var m = client.visitMethod(ACC_PUBLIC | ACC_STATIC, "call", "(L" + OLD + ";)V", null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEINTERFACE, OLD, "test", "()V", true);
        m.visitInsn(RETURN);
        m.visitMaxs(1, 1);
        m.visitEnd();
        Path migrated = transformed(client);
        var changed = type(API, ACC_PUBLIC | ACC_ABSTRACT);
        changed.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "test", "()V", null, null).visitEnd();
        assertTrue(verifier.verify(migrated, List.of(target(changed))).missing()
                .contains("Incompatible Jakarta class/interface reference: " + API));
        String base = "jakarta/servlet/Parent";
        var parent = type(base, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT);
        parent.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "test", "()V", null, null).visitEnd();
        var child = type(API, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT, base);
        var cp = jar(Map.of(base + ".class", parent.toByteArray(), API + ".class", child.toByteArray()));
        assertTrue(verifier.verify(migrated, List.of(cp)).passed());
    }

    @Test void checksNestedFieldAnnotationClassValues() throws IOException {
        var client = type(CLIENT, ACC_PUBLIC);
        var field = client.visitField(ACC_PUBLIC, "flag", "Z", null, null);
        var annotation = field.visitAnnotation("Lapp/Annotation;", true);
        annotation.visit("type", Type.getObjectType(OLD));
        annotation.visitEnd();
        field.visitEnd();
        var migrated = transformed(client);
        assertTrue(verifier.verify(migrated, List.of()).missing().contains("Missing Jakarta class: " + API));
    }

    @Test @ResourceLock("java.util.TimeZone")
    void outputIsIdenticalAcrossTimeZones() throws IOException {
        Path input = jar(Map.of("resource", new byte[]{1, 2, 3}));
        TimeZone start = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
            bridge.transform(input, dir.resolve("a.jar"));
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
            bridge.transform(input, dir.resolve("b.jar"));
            assertEquals(-1, Files.mismatch(dir.resolve("a.jar"), dir.resolve("b.jar")));
        } finally { TimeZone.setDefault(start); }
    }
}
