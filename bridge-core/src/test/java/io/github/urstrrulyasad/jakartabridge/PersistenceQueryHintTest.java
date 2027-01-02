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

class PersistenceQueryHintTest {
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

    @Test void exactStandardPropertiesAreMigratedAndNotTreatedAsClasses() throws IOException {
        for (String suffix : List.of(
        "bean.manager", "cache.retrieveMode", "cache.storeMode",
        "database-major-version", "database-minor-version", "database-product-name",
        "fetchgraph", "jdbc.driver", "jdbc.password",
        "jdbc.url", "jdbc.user", "jtaDataSource",
        "loadgraph", "lock.scope", "lock.timeout",
        "nonJtaDataSource", "provider", "query.timeout",
        "schema-generation.connection", "schema-generation.create-database-schemas", "schema-generation.create-script-source",
        "schema-generation.create-source", "schema-generation.database.action", "schema-generation.drop-script-source",
        "schema-generation.drop-source", "schema-generation.scripts.action", "schema-generation.scripts.create-target",
        "schema-generation.scripts.drop-target", "sharedCache.mode", "sql-load-script-source",
        "transactionType", "validation.factory", "validation.group.pre-persist",
        "validation.group.pre-remove", "validation.group.pre-update", "validation.mode"
        )) {
            String legacy = "javax.persistence." + suffix;
            String modern = "jakarta.persistence." + suffix;
            Path input = fixture(legacy, null);
            String label = "query.timeout".equals(suffix) ? "Persistence query hint: " : "Persistence property: ";
            assertTrue(bridge.scan(input).mappings().contains(label + legacy + " -> " + modern));
            assertFalse(verifier.verify(input, List.of()).passed());
            Path migrated = dir.resolve(suffix + ".jar");
            bridge.transform(input, migrated);
            assertTrue(bridge.scan(migrated).mappings().isEmpty());
            assertTrue(verifier.verify(migrated, List.of()).passed());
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
        for (String literal : List.of("jakarta.persistence.query.timeout_extra",
                "jakarta/persistence/query/timeout", "[Ljakarta.persistence.query.timeout;",
                "Ljakarta/persistence/query/timeout;", "jakarta.persistence.query.Timeout",
                "jakarta.persistence.Query", "jakarta.persistence.query.other.timeout",
                "jakarta.persistence.lock.timeout_extra")) {
            assertFalse(verifier.verify(fixture(literal, null), List.of()).passed(), literal);
        }
        for (String suffix : List.of("create-database-schemas", "schema-generation-connection",
                "validation.group.", "schema-generation.scripts.unknown-action")) {
            assertFalse(NamespaceRules.jakartaPersistenceProperty("jakarta.persistence." + suffix));
            assertFalse(bridge.scan(fixture("javax.persistence." + suffix, null)).eligible(), suffix);
        }
        Path typedLock = fixture("jakarta.persistence.lock.timeout", "Ljakarta/persistence/lock/timeout;");
        assertTrue(verifier.verify(typedLock, List.of()).missing().contains(
                "Missing Jakarta class: jakarta/persistence/lock/timeout"));
        Path typed = fixture("jakarta.persistence.query.timeout", "Ljakarta/persistence/query/timeout;");
        assertTrue(verifier.verify(typed, List.of()).missing().contains(
                "Missing Jakarta class: jakarta/persistence/query/timeout"));
        assertFalse(bridge.scan(fixture("prefix javax.persistence.query.timeout", null)).eligible());
        Path legacy = fixture("[Ljavax.persistence.query.timeout;", null);
        Path migrated = dir.resolve("array.jar");
        bridge.transform(legacy, migrated);
        assertTrue(verifier.verify(migrated, List.of()).missing().contains(
                "Missing Jakarta class: jakarta/persistence/query/timeout"));
    }
}
