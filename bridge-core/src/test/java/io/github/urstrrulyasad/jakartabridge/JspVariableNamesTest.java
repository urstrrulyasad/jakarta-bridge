package io.github.urstrrulyasad.jakartabridge;

import java.nio.file.*;
import java.util.List;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class JspVariableNamesTest {
    @TempDir Path dir;

    Path fixture(boolean local, boolean escape, boolean actualTag, String value) throws Exception {
        var writer = new ClassWriter(0);
        String pkg = "javax/servlet/jsp/tagext/";
        writer.visit(V17, ACC_PUBLIC, "app/Tag", null, actualTag ? pkg + "TagExtraInfo" : "java/lang/Object", null);
        var m = writer.visitMethod(ACC_PUBLIC, "getVariableInfo",
                "(L" + pkg + "TagData;)[L" + pkg + "VariableInfo;", null, null);
        m.visitCode();
        if (local) {
            m.visitLdcInsn(value); m.visitVarInsn(ASTORE, 2);
            if (escape) { m.visitVarInsn(ALOAD, 2); m.visitInsn(POP); }
        }
        m.visitTypeInsn(NEW, pkg + "VariableInfo");
        m.visitInsn(DUP);
        m.visitLdcInsn("id");
        if (local) m.visitVarInsn(ALOAD, 2); else m.visitLdcInsn(value);
        m.visitInsn(ICONST_1); m.visitInsn(ICONST_1);
        m.visitMethodInsn(INVOKESPECIAL, pkg + "VariableInfo", "<init>", "(Ljava/lang/String;Ljava/lang/String;ZI)V", false);
        m.visitInsn(POP); m.visitInsn(ACONST_NULL); m.visitInsn(ARETURN);
        m.visitMaxs(6, 3); m.visitEnd(); writer.visitEnd();
        Path file = Files.createTempFile(dir, "tag-", ".jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("app/Tag.class")); zip.write(writer.toByteArray()); zip.closeEntry();
        }
        return file;
    }

    @Test void directAndDedicatedLocalArrayTypeRewrittenAndElementVerified() throws Exception {
        var bridge = new JakartaBridge();
        for (boolean local : List.of(true,false)) {
            Path input = fixture(local,false,true,"javax.servlet.http.Cookie[][]");
            var report = bridge.scan(input);
            assertTrue(report.eligible(),report.blockers().toString());
            assertTrue(report.mappings().contains("JSP VariableInfo array type: javax.servlet.http.Cookie[][] -> jakarta.servlet.http.Cookie[][]"));
            Path output = dir.resolve("migrated-"+local+".jar");
            bridge.transform(input,output);
            assertTrue(bridge.scan(output).mappings().isEmpty());
            assertTrue(new LinkageVerifier().verify(output,List.of()).missing()
                    .contains("Missing Jakarta class: jakarta/servlet/http/Cookie"));
        }
    }

    @Test void javaSeSourceArrayNamesRemainUnchanged() throws Exception {
        Path input = fixture(true,false,true,"javax.sql.DataSource[]");
        Path output = dir.resolve("preserved.jar");
        var bridge = new JakartaBridge();
        assertTrue(bridge.scan(input).eligible());
        bridge.transform(input,output);
        var reader = new ClassReader(Archive.read(output).get(0).data());
        var values = new java.util.ArrayList<Object>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int a,String n,String d,String s,String[] e) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitLdcInsn(Object v) { values.add(v); }
                };
            }
        },0);
        assertTrue(values.contains("javax.sql.DataSource[]"));
        assertFalse(values.contains("jakarta.sql.DataSource[]"));
    }

    @Test void escapedLocalWrongClassAndMalformedNamesStayBlocked() throws Exception {
        var bridge = new JakartaBridge();
        for (Path input : List.of(fixture(true,true,true,"javax.servlet.http.Cookie[]"),
                fixture(false,false,false,"javax.servlet.http.Cookie[]"),
                fixture(true,false,true,"javax.servlet.http.Cookie[] extra"),
                fixture(false,false,true,"javax.servlet.http.Cookie["))) {
            assertFalse(bridge.scan(input).eligible());
            assertThrows(java.io.IOException.class, () -> bridge.transform(input, dir.resolve("forbidden.jar")));
        }
    }
}
