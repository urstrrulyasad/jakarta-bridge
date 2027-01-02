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
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class BindingProviderPropertyTest {
    @TempDir Path dir;
    final JakartaBridge bridge = new JakartaBridge();
    final LinkageVerifier verifier = new LinkageVerifier();

    private Path fixture(String literal, String descriptor) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "app/Client", null, "java/lang/Object", null);
        writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "KEY",
                "Ljava/lang/String;", null, literal).visitEnd();
        if (descriptor != null) writer.visitField(ACC_PUBLIC, "type", descriptor, null, null).visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "literal", "()Ljava/lang/String;", null, null);
        method.visitCode();
        method.visitLdcInsn(literal);
        method.visitInsn(ARETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        Path file = Files.createTempFile(dir, "client-", ".jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("app/Client.class"));
            zip.write(writer.toByteArray());
            zip.closeEntry();
        }
        return file;
    }

    @Test void exactBindingProviderKeysAreMigratedAndNotTreatedAsClasses() throws IOException {
        for (String suffix : List.of("security.auth.username", "security.auth.password", "service.endpoint.address",
                "session.maintain", "soap.http.soapaction.use", "soap.http.soapaction.uri")) {
            String legacy = "javax.xml.ws." + suffix;
            String modern = "jakarta.xml.ws." + suffix;
            Path input = fixture(legacy, null);
            assertTrue(bridge.scan(input).mappings().contains("BindingProvider property: " + legacy + " -> " + modern));
            assertFalse(verifier.verify(input, List.of()).passed());
            Path migrated = dir.resolve(suffix + ".jar");
            bridge.transform(input, migrated);
            assertTrue(bridge.scan(migrated).mappings().isEmpty());
            assertTrue(verifier.verify(migrated, List.of()).passed());
            assertTrue(StructuralClosure.inspect(List.of(migrated)).passed());
            var values = new java.util.ArrayList<Object>();
            new ClassReader(Archive.read(migrated).get(0).data()).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                    values.add(v); return null;
                }
                @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitLdcInsn(Object v) { values.add(v); }
                    };
                }
            }, 0);
            assertEquals(List.of(modern, modern), values);
        }
    }

    @Test void nearMissAndRealClassReferencesRemainChecked() throws IOException {
        for (String literal : List.of("jakarta.xml.ws.session.maintain_extra",
                "jakarta/xml/ws/session/maintain", "[Ljakarta.xml.ws.session.maintain;",
                "Ljakarta/xml/ws/session/maintain;", "jakarta.xml.ws.security.auth.USERNAME",
                "jakarta.xml.ws.BindingProvider", "jakarta.xml.ws.EndpointReference",
                "jakarta.xml.ws.other.session.maintain")) {
            assertFalse(verifier.verify(fixture(literal, null), List.of()).passed(), literal);
        }
        for (String key : List.of("security.auth.username", "security.auth.password", "service.endpoint.address",
                "session.maintain", "soap.http.soapaction.use", "soap.http.soapaction.uri")) {
            // Exact property spelling in a JVM type descriptor is still a type reference.
            String type = "jakarta/xml/ws/" + key.replace('.', '/');
            Path typed = fixture("jakarta.xml.ws." + key, "L" + type + ";");
            assertTrue(verifier.verify(typed, List.of()).missing().contains(
                    "Missing Jakarta class: " + type));
            assertTrue(StructuralClosure.inspect(List.of(typed)).missing().stream()
                    .anyMatch(m -> m.type().equals(type)));
            assertFalse(bridge.scan(fixture("prefix javax.xml.ws." + key, null)).eligible());
            // The same spelling inside an internal or array name is not an exempt property.
            Path legacy = fixture("[Ljavax.xml.ws." + key + ";", null);
            Path migrated = dir.resolve("array-" + key + ".jar");
            bridge.transform(legacy, migrated);
            assertTrue(verifier.verify(migrated, List.of()).missing().contains(
                    "Missing Jakarta class: " + type));
        }
    }

    @Test void unrelatedValuesAndJavaSeReferencesStayUnchanged() throws IOException {
        for (String value : List.of("USERNAME_PROPERTY", "PASSWORD_PROPERTY", "javax.xml.namespace.QName")) {
            Path input = fixture(value, null);
            assertTrue(bridge.scan(input).mappings().isEmpty());
            assertTrue(verifier.verify(input, List.of()).passed());
            Path migrated = dir.resolve(value + ".jar");
            bridge.transform(input, migrated);
            assertArrayEquals(Archive.read(input).get(0).data(), Archive.read(migrated).get(0).data());
        }
    }
}
