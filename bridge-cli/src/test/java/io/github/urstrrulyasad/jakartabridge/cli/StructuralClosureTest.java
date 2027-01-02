package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class StructuralClosureTest {
    @TempDir Path root;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private byte[] type(String name, String dependency) {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, name, null, "java/lang/Object", null);
        if (dependency != null) writer.visitField(ACC_PUBLIC, "dependency", "L" + dependency + ";", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private byte[] client(boolean unknownJdk) {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Client", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC, "api", "Lvendor/Api;", null, null).visitEnd();
        writer.visitField(ACC_PUBLIC, "database", "Ljavax/sql/DataSource;", null, null).visitEnd();
        writer.visitField(ACC_PUBLIC, "generic", "Ljava/util/List;", "Ljava/util/List<Lvendor/Generic;>;", null).visitEnd();
        if (unknownJdk) {
            writer.visitField(ACC_PUBLIC, "unknown", "Ljava/lang/DefinitelyMissing;", null, null).visitEnd();
            writer.visitField(ACC_PUBLIC, "unknownJavax", "Ljavax/servlet/Missing;", null, null).visitEnd();
        }
        var annotation = writer.visitAnnotation("Lvendor/Marker;", true);
        annotation.visit("value", Type.getObjectType("vendor/Literal"));
        annotation.visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "call", "()Lvendor/Result;", null,
                new String[]{"vendor/Failure"});
        method.visitCode();
        method.visitLdcInsn(new Handle(H_INVOKESTATIC, "vendor/Bootstrap", "make", "()Lvendor/Result;", false));
        method.visitInsn(POP);
        method.visitLdcInsn("vendor.DynamicOnly");
        method.visitInsn(POP);
        method.visitInsn(ACONST_NULL);
        method.visitInsn(ARETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        // A class initializer that would throw if any inspected class were initialized.
        method = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        method.visitCode();
        method.visitTypeInsn(NEW, "java/lang/AssertionError");
        method.visitInsn(DUP);
        method.visitMethodInsn(INVOKESPECIAL, "java/lang/AssertionError", "<init>", "()V", false);
        method.visitInsn(ATHROW);
        method.visitMaxs(2, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private Path jar(String filename, Map<String, byte[]> entries) throws IOException {
        Path path = root.resolve(filename);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return path;
    }

    private Path companion() throws IOException {
        Map<String, byte[]> entries = new TreeMap<>();
        for (String type : List.of("vendor/Api", "vendor/Generic", "vendor/Marker", "vendor/Literal",
                "vendor/Result", "vendor/Failure", "vendor/Bootstrap"))
            entries.put(type + ".class", type(type, type.equals("vendor/Api") ? "vendor/Transitive" : null));
        return jar("companion-private.jar", entries);
    }

    private int cli(String... args) {
        output.reset();
        return Main.run(args, new PrintStream(output), new PrintStream(OutputStream.nullOutputStream()));
    }

    private int closure(Path... inputs) {
        List<String> args = new ArrayList<>();
        args.add("closure");
        for (Path path : inputs) args.add(path.toString());
        args.add("--json");
        return cli(args.toArray(String[]::new));
    }

    @Test void missingAndSuppliedStructuralReferencesIncludeTransitiveCompanionsButNotArbitraryStrings()
            throws Exception {
        Path input = jar("client-private.jar", Map.of("app/Client.class", client(false)));
        assertEquals(1, closure(input));
        String first = output.toString();
        for (String missing : List.of("Api", "Generic", "Marker", "Literal", "Result", "Failure", "Bootstrap"))
            assertTrue(first.contains("\"type\":\"vendor/" + missing + "\""), first);
        assertTrue(first.contains("\"owner\":\"app/Client\""));
        assertFalse(first.contains("vendor/DynamicOnly"));
        assertFalse(first.contains("\"type\":\"javax/sql/DataSource\""));
        assertTrue(first.contains("\"closurePassed\":false"));
        assertTrue(first.contains("\"linkagePassed\":null"));
        assertFalse(first.contains("client-private.jar"));

        Path companion = companion();
        assertEquals(1, closure(input, companion));
        assertTrue(output.toString().contains("\"type\":\"vendor/Transitive\",\"referencedBy\":[{\"archive\":2,\"owner\":\"vendor/Api\"}]"));
        Path transitive = jar("last.jar", Map.of("vendor/Transitive.class", type("vendor/Transitive", null)));
        List<String> hashes = List.of(JakartaBridge.sha256(input), JakartaBridge.sha256(companion), JakartaBridge.sha256(transitive));
        assertEquals(0, closure(input, companion, transitive));
        String pass = output.toString();
        assertTrue(pass.contains("\"closurePassed\":true"));
        assertTrue(pass.contains("\"missing\":[],\"duplicates\":[]"));
        for (String hash : hashes) assertTrue(pass.contains(hash));
        assertEquals(hashes, List.of(JakartaBridge.sha256(input), JakartaBridge.sha256(companion), JakartaBridge.sha256(transitive)));
        try (var files = Files.list(root)) { assertEquals(3, files.count()); }
    }

    private int factories(Path... inputs) {
        List<String> args = new ArrayList<>();
        args.add("closure-factories");
        for (Path path : inputs) args.add(path.toString());
        args.add("--json");
        return cli(args.toArray(String[]::new));
    }

    @Test void explicitFactoryModeSeparatesMetadataFromStructuralReferencesAndRequiresSuppliedDefinition()
            throws Exception {
        String descriptor = "META-INF/services/org/apache/activemq/broker/xbean";
        String provider = "org/apache/activemq/xbean/XBeanBrokerFactory";
        Path input = jar("source.jar", Map.of("app/Client.class", type("app/Client", null),
                descriptor, ("# optional plugin\r\nclass=" + provider.replace('/', '.') + "\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertEquals(0, closure(input));
        String ordinary = output.toString();
        assertFalse(ordinary.contains("factoryReferences"));
        assertFalse(ordinary.contains(provider));
        assertEquals(1, factories(input));
        String missing = output.toString();
        assertTrue(missing.contains("\"structuralPassed\":true"));
        assertTrue(missing.contains("\"factoryPassed\":false"));
        assertTrue(missing.contains("\"closurePassed\":false"));
        assertTrue(missing.contains("\"missing\":[],\"duplicates\":[]"));
        assertTrue(missing.contains("\"archive\":1,\"descriptor\":\"" + descriptor +
                "\",\"implementation\":\"" + provider + "\",\"providerArchives\":[],\"status\":\"missing\""));
        Path companion = jar("plugin.jar", Map.of(provider + ".class", type(provider,null)));
        String inputHash = JakartaBridge.sha256(input), companionHash = JakartaBridge.sha256(companion);
        assertEquals(0, factories(input,companion));
        assertTrue(output.toString().contains("\"factoryPassed\":true"));
        assertTrue(output.toString().contains("\"providerArchives\":[2],\"status\":\"present\""));
        Path duplicate = jar("duplicate-plugin.jar", Map.of(provider + ".class", type(provider,"java/lang/String")));
        assertEquals(1, factories(input,companion,duplicate));
        assertTrue(output.toString().contains("\"providerArchives\":[2, 3],\"status\":\"ambiguous\""));
        assertEquals(inputHash, JakartaBridge.sha256(input)); assertEquals(companionHash, JakartaBridge.sha256(companion));
    }

    @Test void factoryModeRejectsMalformedRecognizedDescriptorsButDoesNotInterpretUnknownResources() throws Exception {
        String descriptor = "META-INF/services/org/apache/activemq/broker/xbean";
        int i = 0;
        for (String data : List.of("class=org.apache.activemq.Plugin\nclass=org.apache.activemq.Other",
                "class=javax.jms.Factory", "class:org.apache.activemq.Plugin",
                "class=org.apache.activemq.Plugin\\n", "other=org.apache.activemq.Plugin")) {
            Path input = jar("invalid-" + i++ + ".jar", Map.of("app/Client.class", type("app/Client",null),
                    descriptor, data.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            assertEquals(0, closure(input)); // preserve existing bytecode-only contract
            assertEquals(2, factories(input));
            assertTrue(output.toString().contains("\"error\":\"operation_failed\""));
        }
        Path unrelated = jar("unrecognized.jar", Map.of("app/Client.class", type("app/Client",null),
                "META-INF/services/vendor.Api", "vendor.Plugin".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                "META-INF/services/org/apache/activemq/unknown/x", "class=org.apache.activemq.Plugin".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertEquals(0, factories(unrelated));
        assertTrue(output.toString().contains("\"factoryReferences\":[]"));
    }

    @Test void unknownPlatformNamesAreNotAutomaticallySatisfied() throws Exception {
        Path input = jar("unknown.jar", Map.of("app/Client.class", client(true)));
        assertEquals(1, closure(input));
        String report = output.toString();
        assertTrue(report.contains("\"type\":\"java/lang/DefinitelyMissing\""));
        assertTrue(report.contains("\"type\":\"javax/servlet/Missing\""));
        assertFalse(report.contains("\"type\":\"java/lang/Object\""));
        assertFalse(report.contains("\"type\":\"javax/sql/DataSource\""));
    }

    @Test void duplicatesIncludingActualJdkShadowsAreRefused() throws Exception {
        Path input = jar("first.jar", Map.of("app/Client.class", type("app/Client", "vendor/Api")));
        Path companion = jar("second.jar", Map.of("vendor/Api.class", type("vendor/Api", null)));
        Path duplicate = jar("third.jar", Map.of("vendor/Api.class", type("vendor/Api", "java/lang/String")));
        assertEquals(1, closure(input, companion, duplicate));
        assertTrue(output.toString().contains("\"duplicates\":[{\"type\":\"vendor/Api\",\"archives\":[2, 3],\"jdkModule\":null}]"));
        Path shadow = jar("shadow.jar", Map.of("java/lang/Object.class", type("java/lang/Object", null)));
        assertEquals(1, closure(input, companion, shadow));
        assertTrue(output.toString().contains("\"type\":\"java/lang/Object\",\"archives\":[3],\"jdkModule\":\"java.base\""));
        assertEquals(2, closure(input, companion, companion));
        Path invented = jar("invented.jar", Map.of("java/lang/DefinitelyMissing.class",
                type("java/lang/DefinitelyMissing", null)));
        assertEquals(2, closure(input, companion, invented));
        assertFalse(output.toString().contains("\"closurePassed\""));
    }

    @Test void malformedUnsupportedAndOversizedInputsFailClosed() throws Exception {
        Path valid = jar("valid.jar", Map.of("app/Client.class", type("app/Client", null)));
        Path mismatch = jar("wrong.jar", Map.of("app/Wrong.class", type("app/Client", null)));
        Path corrupt = jar("corrupt.jar", Map.of("app/Client.class", new byte[]{1, 2, 3}));
        Path multi = jar("mr.jar", Map.of("app/Client.class", type("app/Client", null),
                "META-INF/versions/21/app/Client.class", type("app/Client", null)));
        Path signed = jar("signed.jar", Map.of("app/Client.class", type("app/Client", null),
                "META-INF/TEST.SF", new byte[]{1}));
        Path nested = jar("nested.jar", Map.of("app/Client.class", type("app/Client", null),
                "nested.jar", new byte[]{1}));
        Path metadata = jar("metadata.jar", Map.of("README", new byte[]{1}));
        for (Path bad : List.of(mismatch, corrupt, multi, signed, nested, metadata, root.resolve("missing.jar"))) {
            assertEquals(2, closure(valid, bad), bad.toString());
            assertTrue(output.toString().contains("\"error\":\"operation_failed\""));
            assertFalse(output.toString().contains("\"closurePassed\""));
        }
        assertThrows(IOException.class, () -> StructuralClosure.inspect(Collections.nCopies(257, valid)));
    }
}
