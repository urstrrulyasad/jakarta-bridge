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
}
