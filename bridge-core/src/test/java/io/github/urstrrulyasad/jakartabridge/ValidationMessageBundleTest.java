package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class ValidationMessageBundleTest {
    @TempDir Path directory;
    private static final String OLD = "javax.validation.constraints.NotNull.message";
    private static final String TARGET = "jakarta.validation.constraints.NotNull.message";

    private Path jar(Map<String, byte[]> entries) throws IOException {
        Path path = Files.createTempFile(directory, "validation-", ".jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return path;
    }

    @Test void exactDefaultKeysChangeWithoutAlteringTranslationEncodingOrOtherValues() throws Exception {
        var bridge = new JakartaBridge();
        for (Charset charset : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
            String original = "# Café comment\r\n  " + OLD + " = Café {value} true\r\n"
                    + "custom=\\u00e9\njavax.sql.DataSource: retained\r\n"
                    + "javax.validation.constraints.Size.message = length {min} to {max}\r\n";
            Path input = jar(Map.of("org/example/ValidationMessages_fr_FR.properties", original.getBytes(charset)));
            Path output = directory.resolve("translated-" + charset.name() + ".jar");
            String hash = JakartaBridge.sha256(input);
            var scan = bridge.scan(input);
            assertTrue(scan.eligible(), scan.blockers().toString());
            assertTrue(scan.mappings().contains("Validation bundle key: " + OLD + " -> " + TARGET));
            bridge.transform(input, output);
            assertEquals(hash, JakartaBridge.sha256(input));
            assertArrayEquals(original.replace(OLD, TARGET).replace("javax.validation.constraints.Size.message",
                    "jakarta.validation.constraints.Size.message").getBytes(charset), Archive.read(output).get(0).data());
            assertTrue(bridge.scan(output).eligible());
            assertTrue(bridge.scan(output).mappings().isEmpty());
            assertTrue(new LinkageVerifier().verify(output, List.of()).passed());
        }
    }

    @Test void unsupportedBundlesRemainBlockedWithoutOutput() throws Exception {
        var bridge = new JakartaBridge();
        for (String text : List.of(
                OLD + "=legacy\n" + TARGET + "=modern\n",
                OLD + "=one\n" + OLD + "=two\n",
                "jav\\u0061x.validation.constraints.NotNull.message=escaped\n",
                OLD + "=first\\\ncontinued\n",
                "custom=first\\\n" + OLD + "=not a physical key\n",
                OLD + "=literal javax.validation.constraints.Unknown.message\n",
                OLD + "=encoded jav\\u0061x.validation.constraints.Unknown.message\n",
                OLD + ".suffix=unknown property\n",
                OLD + "=contains " + OLD + "\n",
                OLD + "=bad escape \\u0xx0\n"
        )) {
            Path input = jar(Map.of("ValidationMessages.properties", text.getBytes(StandardCharsets.ISO_8859_1)));
            assertFalse(bridge.scan(input).eligible(), text);
            Path output = directory.resolve(input.getFileName() + ".out");
            assertThrows(IOException.class, () -> bridge.transform(input, output));
            assertFalse(Files.exists(output));
        }
        Path unrelated = jar(Map.of("other.properties", (OLD + "=unrelated").getBytes(StandardCharsets.UTF_8)));
        assertFalse(bridge.scan(unrelated).eligible());
    }

    @Test void exactAnnotationAndStringTemplatesAreNotMistakenForClasses() throws Exception {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Client", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY", "Ljava/lang/String;", null, "{" + OLD + "}").visitEnd();
        AnnotationVisitor annotation = writer.visitAnnotation("Ljavax/validation/constraints/NotNull;", true);
        annotation.visit("message", "{" + OLD + "}");
        annotation.visitEnd();
        writer.visitEnd();
        Path input = jar(Map.of("app/Client.class", writer.toByteArray()));
        Path output = directory.resolve("class.jar");
        var bridge = new JakartaBridge();
        assertTrue(bridge.scan(input).eligible());
        bridge.transform(input, output);
        var values = new ArrayList<Object>();
        new ClassReader(Archive.read(output).get(0).data()).accept(new ClassVisitor(ASM9) {
            @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                values.add(v); return null;
            }
            @Override public AnnotationVisitor visitAnnotation(String d, boolean visible) {
                return new AnnotationVisitor(ASM9) {
                    @Override public void visit(String name, Object value) { values.add(value); }
                };
            }
        }, 0);
        assertEquals(List.of("{" + TARGET + "}", "{" + TARGET + "}"), values);
        assertEquals(List.of("Missing Jakarta class: jakarta/validation/constraints/NotNull"),
                new ArrayList<>(new LinkageVerifier().verify(output, List.of()).missing()));
    }

    @Test void bareStringReferencesAndMalformedTemplatesRetainOrdinaryChecks() throws Exception {
        var bridge = new JakartaBridge();
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Bare", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY", "Ljava/lang/String;", null, OLD).visitEnd();
        writer.visitEnd();
        Path input = jar(Map.of("app/Bare.class", writer.toByteArray()));
        Path output = directory.resolve("bare.jar");
        bridge.transform(input, output);
        assertTrue(new LinkageVerifier().verify(output, List.of()).missing().contains(
                "Missing Jakarta class: " + TARGET.replace('.', '/')));
        for (String malformed : List.of("{" + OLD, OLD + "}", "prefix {" + OLD + "}",
                "{" + OLD + "} suffix", "{{" + OLD + "}}")) {
            var fixture = new ClassWriter(0);
            fixture.visit(V17, ACC_PUBLIC, "app/BadTemplate", null, "java/lang/Object", null);
            fixture.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY", "Ljava/lang/String;", null, malformed).visitEnd();
            fixture.visitEnd();
            assertFalse(bridge.scan(jar(Map.of("app/BadTemplate.class", fixture.toByteArray()))).eligible(), malformed);
        }
    }

    @Test void unrelatedModernBundlesRemainByteIdentical() throws Exception {
        byte[] modern = ("# Café\n" + TARGET + "=modern\nother=one\nother=two\n")
                .getBytes(StandardCharsets.UTF_8);
        Path input = jar(Map.of("ValidationMessages.properties", modern));
        Path output = directory.resolve("modern.jar");
        var bridge = new JakartaBridge();
        assertTrue(bridge.scan(input).mappings().isEmpty());
        bridge.transform(input, output);
        assertArrayEquals(modern, Archive.read(output).get(0).data());
    }

    @Test void nearMissAndExactTypeDescriptorsRemainLinkedAsActualClasses() throws Exception {
        for (String literal : List.of(TARGET, TARGET + "_extra", TARGET.replace('.', '/'), "[L" + TARGET + ";",
                "L" + TARGET.replace('.', '/') + ";", "jakarta.validation.constraints.NotNull", "jakarta.validation.constraints.Unknown.message")) {
            var writer = new ClassWriter(0);
            writer.visit(V17, ACC_PUBLIC, "app/Fixture", null, "java/lang/Object", null);
            writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY", "Ljava/lang/String;", null, literal).visitEnd();
            writer.visitEnd();
            assertFalse(new LinkageVerifier().verify(jar(Map.of("app/Fixture.class", writer.toByteArray())), List.of()).passed(), literal);
        }
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Fixture", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY", "Ljava/lang/String;", null, TARGET).visitEnd();
        writer.visitField(ACC_PUBLIC, "TYPE", "L" + TARGET.replace('.', '/') + ";", null, null).visitEnd();
        writer.visitEnd();
        assertTrue(new LinkageVerifier().verify(jar(Map.of("app/Fixture.class", writer.toByteArray())), List.of())
                .missing().contains("Missing Jakarta class: " + TARGET.replace('.', '/')));
    }
}
