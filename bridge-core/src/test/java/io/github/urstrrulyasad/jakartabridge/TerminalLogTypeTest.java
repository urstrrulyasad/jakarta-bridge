package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import java.nio.file.*;
import java.util.List;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class TerminalLogTypeTest {
    @TempDir Path dir;
    private static final String NAME = "javax.servlet.http.HttpServletRequest";
    private static final String LOG = "org/apache/commons/logging/Log";

    Path fixture(String builder, String message, boolean typed, String variant) throws Exception {
        var w = new ClassWriter(0);
        w.visit(V17, ACC_PUBLIC | ACC_ABSTRACT, "app/Wrapper", null, "java/lang/Object",
                typed ? new String[]{NAME.replace('.', '/')} : null);
        var m = w.visitMethod(ACC_PUBLIC | ACC_STATIC, "warn", "(L" + LOG + ";Ljava/lang/String;)V", null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD,0);
        m.visitTypeInsn(NEW,builder); m.visitInsn(DUP);
        m.visitMethodInsn(INVOKESPECIAL,builder,"<init>","()V",false);
        if (variant.equals("alias")) { m.visitVarInsn(ASTORE,2); m.visitVarInsn(ALOAD,2); }
        String append = "(Ljava/lang/String;)L" + builder + ";";
        int prior = variant.equals("tooLong") ? 17 : 1;
        for(int i=0;i<prior;i++) {
            m.visitVarInsn(ALOAD,1);
            m.visitMethodInsn(INVOKEVIRTUAL,builder,"append",append,false);
        }
        m.visitLdcInsn(message);
        if (variant.equals("label")) {
            Label l = new Label(); m.visitLabel(l); m.visitLineNumber(2,l);
        }
        m.visitMethodInsn(INVOKEVIRTUAL,builder,"append",append,false);
        m.visitMethodInsn(INVOKEVIRTUAL,builder,"toString","()Ljava/lang/String;",false);
        if (variant.equals("escape")) { m.visitInsn(DUP); m.visitVarInsn(ASTORE,2); }
        m.visitMethodInsn(INVOKEINTERFACE,variant.equals("sink") ? "app/Other" : LOG,
                "debug","(Ljava/lang/Object;)V",true);
        m.visitInsn(RETURN); m.visitMaxs(5,3); m.visitEnd(); w.visitEnd();
        Path p = Files.createTempFile(dir, "fixture-", ".jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(p))) {
            zip.putNextEntry(new ZipEntry("app/Wrapper.class")); zip.write(w.toByteArray()); zip.closeEntry();
        }
        return p;
    }

    @Test void terminalNameMigratesOnlyAtExactFreshCommonsLoggingSink() throws Exception {
        var bridge = new JakartaBridge();
        for (String builder : List.of("java/lang/StringBuffer","java/lang/StringBuilder")) {
            Path input = fixture(builder," not defined for "+NAME,true,"good");
            var before = bridge.scan(input);
            assertTrue(before.eligible(),before.blockers().toString());
            assertTrue(before.mappings().contains("Terminal logging type name: "+NAME+" -> jakarta.servlet.http.HttpServletRequest"));
            Path output = Files.createTempDirectory(dir,"out-").resolve("migrated.jar");
            bridge.transform(input,output);
            assertTrue(bridge.scan(output).eligible());
            assertTrue(bridge.scan(output).mappings().isEmpty());
            assertTrue(new LinkageVerifier().verify(output,List.of()).missing().contains(
                    "Missing Jakarta class: jakarta/servlet/http/HttpServletRequest"));
        }
    }

    @Test void refusesUnprovenTypeAliasesOtherSinksControlFlowAndNonterminalTokens() throws Exception {
        var b = new JakartaBridge();
        for (String variant : List.of("alias","escape","sink","label","tooLong")) {
            Path input = fixture("java/lang/StringBuffer"," not defined for "+NAME,true,variant);
            assertFalse(b.scan(input).eligible(),variant);
            assertThrows(java.io.IOException.class, () -> b.transform(input,dir.resolve("forbidden.jar")));
        }
        for (String message : List.of(" not defined for "+NAME+" end",
                " not defined for "+NAME+";", " prefix javax.servlet.ServletRequest and "+NAME,
                " not defined for javax.servlet.ServletRequest")) {
            Path input = fixture("java/lang/StringBuffer",message,true,"good");
            assertFalse(b.scan(input).eligible(),message);
        }
        assertFalse(b.scan(fixture("java/lang/StringBuffer"," not defined for "+NAME,false,"good")).eligible());
    }
}
