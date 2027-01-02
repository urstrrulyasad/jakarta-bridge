package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

/** Structural fixtures only: no generated types are executed. */
class CallbackTest {
    @TempDir Path dir;
    private static final String CALLBACK = "jakarta/servlet/Callback";
    private static final String PARENT = "jakarta/servlet/Base";
    private static final String OLD = "javax/servlet/Callback";
    private static final String CLIENT = "app/Handler";
    private static final int INTERFACE = ACC_INTERFACE | ACC_ABSTRACT | ACC_PUBLIC;
    private static final int REQUIRED = ACC_PUBLIC | ACC_ABSTRACT;
    private static final String OBJECT = "java/lang/Object";

    private static ClassWriter type(String name, int access, String parent, String... interfaces) {
        var w = new ClassWriter(0);
        w.visit(V17, access, name, null, parent, interfaces);
        return w;
    }

    private static ClassWriter callback(ClassWriter w, int access) {
        var method = w.visitMethod(access, "onEvent", "()V", null, null);
        if ((access & ACC_ABSTRACT) == 0) {
            method.visitCode();
            method.visitInsn(RETURN);
            method.visitMaxs(0, 1);
        }
        method.visitEnd();
        return w;
    }

    private Path jar(ClassWriter... types) throws IOException {
        var file = Files.createTempFile(dir, "fixture", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (ClassWriter w : types) {
                var bytes = w.toByteArray();
                out.putNextEntry(new ZipEntry(new ClassReader(bytes).getClassName() + ".class"));
                out.write(bytes);
                out.closeEntry();
            }
        }
        return file;
    }

    private Path layeredApi(boolean enabled, int version, boolean baseAbstract) throws IOException {
        var file = Files.createTempFile(dir,"layered",".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write(("Manifest-Version: 1.0\r\nMulti-Release: " + enabled + "\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.closeEntry();
            for (boolean base : new boolean[]{true,false}) {
                String prefix = base ? "" : "META-INF/versions/" + version + "/";
                out.putNextEntry(new ZipEntry(prefix + CALLBACK + ".class"));
                out.write(callback(type(CALLBACK, INTERFACE, OBJECT),
                        base == baseAbstract ? REQUIRED : ACC_PUBLIC).toByteArray());
                out.closeEntry();
            }
        }
        return file;
    }

    @Test void usesRuntimeSelectedTargetApiNotSimplyTheRootEntry() throws Exception {
        Path input = jar(type(CLIENT, ACC_PUBLIC, OBJECT, OLD));
        Path output = dir.resolve("layered-output.jar");
        var failure = assertThrows(JakartaBridge.LinkageFailure.class, () -> new JakartaBridge()
                .migrate(input,output,List.of(layeredApi(true,17,false))));
        assertTrue(failure.missing().stream().anyMatch(m -> m.contains("Callback.onEvent()V")));
        assertFalse(Files.exists(output));
        var migrated = jar(type(CLIENT, ACC_PUBLIC, OBJECT, CALLBACK));
        var verifier = new LinkageVerifier();
        // A versioned default can also make a previously abstract contract valid.
        assertTrue(verifier.verify(migrated,List.of(layeredApi(true,17,true))).passed());
        assertTrue(verifier.verify(migrated,List.of(layeredApi(false,17,false))).passed());
        assertTrue(verifier.verify(migrated,List.of(layeredApi(true,99,false))).passed());
        assertEquals(java.util.jar.JarFile.runtimeVersion().feature() < 21,
                verifier.verify(migrated,List.of(layeredApi(true,21,false))).passed());
    }

    private static ClassWriter versioned(int version, String name, int flags, String... interfaces) {
        var w = new ClassWriter(0);
        w.visit(version, flags, name, null, OBJECT, interfaces);
        return w;
    }

    @Test void deploymentJdkChecksBothClassesAndResolvedApiButNotUnusedDependencies() throws Exception {
        var verifier = new LinkageVerifier();
        Path normal = jar(type(CLIENT, ACC_PUBLIC, OBJECT, CALLBACK));
        Path newer = jar(versioned(V21, CLIENT, ACC_PUBLIC, CALLBACK));
        Path api17 = jar(type(CALLBACK, INTERFACE, OBJECT));
        Path api21 = jar(versioned(V21, CALLBACK, INTERFACE));
        boolean compatible = Runtime.version().feature() >= 21;
        assertEquals(compatible, verifier.verify(newer, List.of(api17)).passed());
        assertEquals(compatible, verifier.verify(normal, List.of(api21)).passed());
        Path mixed = jar(type(CALLBACK, INTERFACE, OBJECT),
                versioned(V17 | V_PREVIEW, "unused/Preview", ACC_PUBLIC));
        assertTrue(verifier.verify(normal, List.of(mixed)).passed());
    }

    @Test void unsupportedVersionsBlockPublicationWithAClassSpecificFinding() throws Exception {
        var legacy = jar(type(CLIENT, ACC_PUBLIC, OBJECT, OLD));
        Path out = dir.resolve("callback-output.jar");
        for (int version : new int[]{V17 | V_PREVIEW, V17 | (1 << 16)}) {
            Path target = jar(versioned(version, CALLBACK, INTERFACE));
            var failure = assertThrows(JakartaBridge.LinkageFailure.class,
                    () -> new JakartaBridge().migrate(legacy, out, List.of(target)));
            assertTrue(failure.missing().stream().anyMatch(message ->
                    message.contains(CALLBACK + " (61." + (version >>> 16) + ", verification Java ")));
            assertFalse(Files.exists(out));
        }
        Path preview = jar(versioned(V17 | V_PREVIEW, CLIENT, ACC_PUBLIC, OLD));
        var failure = assertThrows(JakartaBridge.LinkageFailure.class, () -> new JakartaBridge().migrate(
                preview, out, List.of(jar(type(CALLBACK, INTERFACE, OBJECT)))));
        assertTrue(failure.missing().stream().anyMatch(m -> m.contains("Preview bytecode not supported: " + CLIENT)));
        assertFalse(Files.exists(out));
    }

    @Test void addedCallbackBlocksMigrationEvenWithoutInvocation() throws Exception {
        Path api = jar(callback(type(CALLBACK, INTERFACE, OBJECT), REQUIRED));
        Path input = jar(type(CLIENT, ACC_PUBLIC, OBJECT, OLD));
        Path output = dir.resolve("result.jar");
        var failure = assertThrows(IOException.class,
                () -> new JakartaBridge().migrate(input, output, List.of(api)));
        assertTrue(failure.getMessage().contains("Unresolved Jakarta callback: " + CLIENT + " -> " + CALLBACK + ".onEvent()V"));
        assertFalse(Files.exists(output));
        assertTrue(Files.isRegularFile(input));
    }

    @Test void onlyPublicConcreteInstanceMethodsSatisfyTheContract() throws Exception {
        Path api = jar(callback(type(CALLBACK, INTERFACE, OBJECT), REQUIRED));
        for (int flags : new int[]{ACC_PUBLIC, ACC_PUBLIC|ACC_STATIC, ACC_PROTECTED, ACC_PRIVATE, 0}) {
            var client = callback(type(CLIENT, ACC_PUBLIC, OBJECT, CALLBACK), flags);
            var result = new LinkageVerifier().verify(jar(client), List.of(api));
            assertEquals(flags == ACC_PUBLIC, result.passed(), "access " + flags);
        }
    }

    @Test void abstractAdapterDefersToConcreteDescendantsAndCanImplementForThem() throws Exception {
        var api = jar(type(CALLBACK, INTERFACE, OBJECT, PARENT),
                callback(type(PARENT, INTERFACE, OBJECT), REQUIRED));
        var base = type("app/Adapter", ACC_PUBLIC | ACC_ABSTRACT, OBJECT, CALLBACK);
        var child = type(CLIENT, ACC_PUBLIC, "app/Adapter");
        var verifier = new LinkageVerifier();
        assertTrue(verifier.verify(jar(base), List.of(api)).passed());
        assertFalse(verifier.verify(jar(base, child), List.of(api)).passed());
        callback(base, ACC_PUBLIC);
        assertTrue(verifier.verify(jar(base, child), List.of(api)).passed());
    }

    @Test void inheritedDefaultCanBeOverriddenOrMadeAbstract() throws Exception {
        var parent = callback(type(PARENT, INTERFACE, OBJECT), ACC_PUBLIC);
        var input = jar(type(CLIENT, ACC_PUBLIC, OBJECT, CALLBACK));
        var verifier = new LinkageVerifier();
        var sub = type(CALLBACK, INTERFACE, OBJECT, PARENT);
        assertTrue(verifier.verify(input, List.of(jar(parent, sub))).passed());
        assertTrue(verifier.verify(input, List.of(jar(parent, callback(sub, ACC_PUBLIC)))).passed());
        var required = callback(type(CALLBACK, INTERFACE, OBJECT, PARENT), REQUIRED);
        assertFalse(verifier.verify(input, List.of(jar(parent, required))).passed());
    }

    @Test void twoUnrelatedDefaultsRequireAnExplicitOverride() throws Exception {
        var api = jar(callback(type(CALLBACK, INTERFACE, OBJECT), ACC_PUBLIC),
                      callback(type(PARENT, INTERFACE, OBJECT), ACC_PUBLIC));
        var input = type(CLIENT, ACC_PUBLIC, OBJECT, CALLBACK, PARENT);
        var verifier = new LinkageVerifier();
        assertFalse(verifier.verify(jar(input), List.of(api)).passed());
        assertTrue(verifier.verify(jar(callback(input, ACC_PUBLIC)), List.of(api)).passed());
    }

    @Test void superclassCallbackHonorsVisibilityAndRequiresConcreteInstanceMethod() throws Exception {
        var verifier = new LinkageVerifier();
        for (int visibility : new int[]{ACC_PUBLIC, ACC_PROTECTED}) {
            var api = jar(callback(type(PARENT, ACC_PUBLIC | ACC_ABSTRACT, OBJECT), visibility | ACC_ABSTRACT));
            for (int flags : new int[]{ACC_PUBLIC, ACC_PROTECTED, ACC_PRIVATE, 0, ACC_STATIC | ACC_PUBLIC}) {
                var handler = callback(type(CLIENT, ACC_PUBLIC, PARENT), flags);
                boolean valid = flags == ACC_PUBLIC || flags == ACC_PROTECTED && visibility == ACC_PROTECTED;
                assertEquals(valid,verifier.verify(jar(handler),List.of(api)).passed(),
                        "visibility=" + visibility + ", implementation=" + flags);
            }
        }
    }

    @Test void deferAbstractAdaptersButRejectMaskedImplementationsAndUnrelatedDefaults() throws Exception {
        var base = callback(type(PARENT, ACC_PUBLIC | ACC_ABSTRACT, OBJECT), REQUIRED);
        var api = jar(base, callback(type(CALLBACK, INTERFACE, OBJECT), ACC_PUBLIC));
        var verifier = new LinkageVerifier();
        var adapter = type("app/Adapter", ACC_PUBLIC | ACC_ABSTRACT, PARENT);
        assertTrue(verifier.verify(jar(adapter),List.of(api)).passed());
        var client = type(CLIENT,ACC_PUBLIC,"app/Adapter", CALLBACK);
        assertFalse(verifier.verify(jar(adapter,client),List.of(api)).passed());
        callback(adapter, ACC_PUBLIC);
        assertTrue(verifier.verify(jar(adapter,client),List.of(api)).passed());
        var intermediate = callback(type("app/Intermediate", ACC_PUBLIC | ACC_ABSTRACT, "app/Adapter"), REQUIRED);
        var concrete = type(CLIENT,ACC_PUBLIC,"app/Intermediate");
        assertFalse(verifier.verify(jar(adapter,intermediate,concrete),List.of(api)).passed());
        callback(concrete, ACC_PUBLIC);
        assertTrue(verifier.verify(jar(adapter,intermediate,concrete),List.of(api)).passed());
    }
}
