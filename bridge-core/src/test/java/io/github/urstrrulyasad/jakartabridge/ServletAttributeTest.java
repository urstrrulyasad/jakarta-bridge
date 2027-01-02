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

class ServletAttributeTest {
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

    @Test void exactServletKeysAreMigratedAndNotTreatedAsClasses() throws IOException {
        for (String suffix : List.of("include.path_info", "include.servlet_path", "forward.mapping",
                "error.exception", "async.request_uri", "context.orderedLibs",
                "request.X509Certificate", "request.ssl_session_id",
                "jsp.jstl.fmt.locale", "jsp.jstl.fmt.fallbackLocale", "jsp.jstl.fmt.localizationContext",
                "jsp.jstl.fmt.timeZone", "jsp.jstl.sql.dataSource", "jsp.jstl.sql.maxRows")) {
            String legacy = "javax.servlet." + suffix;
            String modern = "jakarta.servlet." + suffix;
            Path input = fixture(legacy, null);
            assertTrue(bridge.scan(input).mappings().contains("Servlet attribute: " + legacy + " -> " + modern));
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
        for (String literal : List.of("jakarta.servlet.include.path_info_suffix",
                "jakarta/servlet/include/path_info", "[Ljakarta.servlet.include.path_info;",
                "jakarta.servlet.jsp.jstl.fmt.localeExtra", "jakarta.servlet.jsp.jstl.fmt.LocalizationContext",
                "jakarta.servlet.http.HttpServletRequest")) {
            assertFalse(verifier.verify(fixture(literal, null), List.of()).passed(), literal);
        }
        // Even exact attribute spelling in a JVM type descriptor is still a type reference.
        Path typed = fixture("jakarta.servlet.include.path_info", "Ljakarta/servlet/include/path_info;");
        assertTrue(verifier.verify(typed, List.of()).missing().contains(
                "Missing Jakarta class: jakarta/servlet/include/path_info"));
        assertFalse(bridge.scan(fixture("prefix javax.servlet.include.path_info", null)).eligible());
    }

    @Test void sslKeysNeverExemptDescriptorsOrNonExactStrings() throws IOException {
        for(String suffix : List.of("X509Certificate", "ssl_session_id")) {
            String legacy="javax.servlet.request."+suffix;
            String modern="jakarta.servlet.request."+suffix;
            String internal="jakarta/servlet/request/"+suffix;
            assertTrue(verifier.verify(fixture(modern,null),List.of()).passed());
            assertTrue(bridge.scan(fixture(modern,null)).mappings().isEmpty());
            for(String value : List.of(modern+"_suffix",internal,"[L"+modern+";","L"+internal+";",
                    modern.toUpperCase(java.util.Locale.ROOT))) {
                // Case-variant strings outside the Jakarta namespace are ordinary strings.
                if(value.startsWith("JAKARTA.")) {
                    assertTrue(bridge.scan(fixture(value,null)).mappings().isEmpty());
                } else {
                    assertFalse(NamespaceRules.jakartaServletAttribute(value));
                    assertFalse(verifier.verify(fixture(value,null),List.of()).passed(),value);
                }
            }
            for(String value : List.of(legacy+"_suffix",legacy.replace('.','/'),"[L"+legacy+";",
                    "prefix "+legacy)) {
                assertEquals(value,NamespaceRules.servletAttribute(value));
                assertFalse(verifier.verify(fixture(value,null),List.of()).passed(),value);
            }
            Path typed=fixture(legacy,"L"+legacy.replace('.','/')+";");
            Path migrated=dir.resolve("typed-"+suffix+".jar");
            bridge.transform(typed,migrated);
            assertTrue(verifier.verify(migrated,List.of()).missing().contains("Missing Jakarta class: "+internal));
            assertFalse(bridge.scan(fixture("prefix "+legacy,null)).eligible());
        }
    }
}
