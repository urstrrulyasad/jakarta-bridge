package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class SelectedMembersTest {
    @TempDir Path dir;
    private static final String OWNER = "companion/Helper";
    private static final String CALLER = "app/Client";
    private static final String DESC = "(Ljava/lang/String;)Ljava/lang/String;";

    Path archive(ClassWriter writer, String name) throws IOException {
        Path path=Files.createTempFile(dir, "selected-", ".jar");
        try(var out=new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry(name+".class")); out.write(writer.toByteArray()); out.closeEntry();
        }
        return path;
    }

    Path client() throws IOException {
        ClassWriter w=new ClassWriter(0);
        w.visit(V17,ACC_PUBLIC,CALLER,null,"java/lang/Object",null);
        var m=w.visitMethod(ACC_PUBLIC|ACC_STATIC,"run","()V",null,null);
        m.visitCode();
        m.visitLdcInsn("test");
        m.visitMethodInsn(INVOKESTATIC,OWNER,"value",DESC,false);
        m.visitInsn(POP);
        m.visitFieldInsn(GETSTATIC,OWNER,"counter","I");
        m.visitInsn(POP);
        m.visitLdcInsn(new Handle(H_INVOKESTATIC,OWNER,"value",DESC,false));
        m.visitInsn(POP);
        m.visitInsn(RETURN); m.visitMaxs(1,0); m.visitEnd(); w.visitEnd();
        return archive(w,CALLER);
    }

    Path companion(int access, boolean method, boolean field, String parent) throws IOException {
        ClassWriter w=new ClassWriter(0);
        w.visit(V17,ACC_PUBLIC,OWNER,null,parent,null);
        if(method) {
            var m=w.visitMethod(access,"value",DESC,null,null);
            m.visitCode();m.visitLdcInsn("fixture");m.visitInsn(ARETURN);
            m.visitMaxs(1,(access & ACC_STATIC)!=0?1:2);m.visitEnd();
        }
        if(field)w.visitField(access,"counter","I",null,null).visitEnd();
        w.visitEnd();
        return archive(w,OWNER);
    }

    @Test void verifiesDirectPublicDeclarationsAndKeepsOrdinaryGateUnchanged() throws Exception {
        var client=client();
        var good=companion(ACC_PUBLIC|ACC_STATIC,true,true,"java/lang/Object");
        var bad=companion(ACC_PUBLIC|ACC_STATIC,false,false,"java/lang/Object");
        var verifier=new LinkageVerifier();
        var selected=verifier.verifySelectedMembers(client,List.of(good));
        assertTrue(selected.passed());
        assertEquals(2,selected.selectedReferences());
        assertEquals(0,selected.unselectedReferences());
        assertTrue(verifier.verify(client,List.of(bad)).passed());
        var missing=verifier.verifySelectedMembers(client,List.of(bad)).missing();
        assertTrue(missing.stream().anyMatch(s->s.contains(OWNER+".value "+DESC+" referenced by "+CALLER)));
        assertTrue(missing.stream().anyMatch(s->s.contains(OWNER+".counter I referenced by "+CALLER)));
        assertThrows(IOException.class,()->verifier.verifySelectedMembers(client,List.of(good,bad)));
        assertThrows(IOException.class,()->verifier.verifySelectedMembers(client,List.of()));
    }

    @Test void staticChangesAndNonPublicAccessAreRefused() throws Exception {
        var client=client();
        var verifier=new LinkageVerifier();
        var nonstatic=companion(ACC_PUBLIC,true,true,"java/lang/Object");
        assertTrue(verifier.verifySelectedMembers(client,List.of(nonstatic)).missing().stream()
                .anyMatch(s->s.contains("static/instance")));
        var hidden=companion(ACC_PRIVATE|ACC_STATIC,true,true,"java/lang/Object");
        assertTrue(verifier.verifySelectedMembers(client,List.of(hidden)).missing().stream()
                .anyMatch(s->s.contains("accessibility")));
        var inherited=companion(ACC_PUBLIC,false,false,"companion/Parent");
        assertTrue(verifier.verifySelectedMembers(client,List.of(inherited)).missing().stream()
                .anyMatch(s->s.contains("Unresolved selected companion direct declaration")));
    }
    @Test void descriptorAndOwnerKindChangesAreRefusedAndZeroScopeIsUnknown() throws Exception {
        var consumer=client();
        var verifier=new LinkageVerifier();
        var iface=new ClassWriter(0);
        iface.visit(V17,ACC_PUBLIC|ACC_INTERFACE|ACC_ABSTRACT,OWNER,null,"java/lang/Object",null);
        var method=iface.visitMethod(ACC_PUBLIC|ACC_STATIC,"value",DESC,null,null);
        method.visitCode();method.visitLdcInsn("fixture");method.visitInsn(ARETURN);method.visitMaxs(1,1);method.visitEnd();
        iface.visitField(ACC_PUBLIC|ACC_STATIC|ACC_FINAL,"counter","I",null,1).visitEnd();
        iface.visitEnd();
        assertTrue(verifier.verifySelectedMembers(consumer,List.of(archive(iface,OWNER))).missing().stream()
                .anyMatch(s->s.contains("class/interface")));
        var changed=new ClassWriter(0);
        changed.visit(V17,ACC_PUBLIC,OWNER,null,"java/lang/Object",null);
        var replacement=changed.visitMethod(ACC_PUBLIC|ACC_STATIC,"value","()Ljava/lang/String;",null,null);
        replacement.visitCode();replacement.visitLdcInsn("fixture");replacement.visitInsn(ARETURN);
        replacement.visitMaxs(1,0);replacement.visitEnd();
        changed.visitField(ACC_PUBLIC|ACC_STATIC,"counter","J",null,null).visitEnd();
        changed.visitEnd();
        assertEquals(2,verifier.verifySelectedMembers(consumer,List.of(archive(changed,OWNER))).missing().size());
        var unrelated=new ClassWriter(0);unrelated.visit(V17,ACC_PUBLIC,"other/Unused",null,"java/lang/Object",null);unrelated.visitEnd();
        var noScope=verifier.verifySelectedMembers(consumer,List.of(archive(unrelated,"other/Unused")));
        assertFalse(noScope.passed());
        assertEquals(0,noScope.selectedReferences());
        assertEquals(2,noScope.unselectedReferences());
    }

    @Test void selectedMigrationPublishesOnlyForVerifiedTargets() throws Exception {
        Path input=client(), output=dir.resolve("output.jar");
        Path good=companion(ACC_PUBLIC|ACC_STATIC,true,true,"java/lang/Object");
        Path wrong=companion(ACC_PUBLIC|ACC_STATIC,false,true,"java/lang/Object");
        var bridge=new JakartaBridge();
        var refused=bridge.migrateMembers(input,output,List.of(wrong));
        assertFalse(refused.findings().passed());
        assertNull(refused.outputSha256());
        assertFalse(Files.exists(output));
        assertThrows(IOException.class,()->bridge.migrateMembers(input,output,List.of(good,good)));
        assertThrows(IOException.class,()->bridge.migrateMembers(input,output,List.of(input)));
        assertThrows(IOException.class,()->bridge.migrateMembers(input,output,List.of()));
        assertFalse(Files.exists(output));
        var accepted=bridge.migrateMembers(input,output,List.of(good));
        assertTrue(accepted.findings().passed());
        assertEquals(2,accepted.findings().selectedReferences());
        assertEquals(List.of(JakartaBridge.sha256(good)),accepted.classpathSha256());
        assertEquals(JakartaBridge.sha256(input),accepted.report().sha256());
        assertEquals(JakartaBridge.sha256(output),accepted.outputSha256());
        assertThrows(IOException.class,()->bridge.migrateMembers(input,output,List.of(good)));
        assertEquals(JakartaBridge.sha256(output),accepted.outputSha256());
        try (var entries=Files.list(dir)) {
            assertEquals(4,entries.count());
        }
    }

    @Test void snapshotDetectsReplacedSourceAndCompanionAndCleansCopies() throws Exception {
        Path input=client(), good=companion(ACC_PUBLIC|ACC_STATIC,true,true,"java/lang/Object");
        for (Path changed:List.of(input,good)) {
            byte[] original=Files.readAllBytes(changed);
            try (var files=new MigrationSnapshots(dir)) {
                Path copy=files.capture(input), helper=files.capture(good);
                files.requireUnchanged();
                Files.write(changed,new byte[original.length]);
                assertArrayEquals(original,Files.readAllBytes(changed.equals(input)?copy:helper));
                assertThrows(IOException.class,files::requireUnchanged);
            } finally {
                Files.write(changed,original);
            }
        }
        try (var entries=Files.list(dir)) {
            assertEquals(2,entries.count());
        }
    }

    @Test void explicitRuntimeUsesSelectedLayerAndRejectsDefaultMode() throws Exception {
        int runtime=Runtime.version().feature();
        if (runtime != 17 && runtime != 21) return;
        var client=client();
        Path root=companion(ACC_PUBLIC|ACC_STATIC,true,true,"java/lang/Object");
        Path changed=companion(ACC_PUBLIC|ACC_STATIC,false,true,"java/lang/Object");
        Path mr=dir.resolve("versioned.jar");
        try(var out=new ZipOutputStream(Files.newOutputStream(mr));
            var base=new ZipFile(root.toFile());var overlay=new ZipFile(changed.toFile())) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.closeEntry();
            out.putNextEntry(new ZipEntry(OWNER+".class"));
            try(var in=base.getInputStream(base.getEntry(OWNER+".class"))) {in.transferTo(out);}
            out.closeEntry();
            out.putNextEntry(new ZipEntry("META-INF/versions/21/"+OWNER+".class"));
            try(var in=overlay.getInputStream(overlay.getEntry(OWNER+".class"))) {in.transferTo(out);}
            out.closeEntry();
        }
        var verifier=new LinkageVerifier();
        assertThrows(IOException.class,()->verifier.verifySelectedMembers(client,List.of(mr)));
        assertThrows(IOException.class,()->verifier.verifyTargetMembers(client,List.of(mr),runtime==17?21:17));
        var explicit=verifier.verifyTargetMembers(client,List.of(mr),runtime);
        assertEquals(2,explicit.selectedReferences());
        assertEquals(runtime==17,explicit.passed());
        if(runtime==21) assertTrue(explicit.missing().stream().anyMatch(m->m.contains(OWNER+".value")));
        var bridge=new JakartaBridge();
        Path output=dir.resolve("output.jar");
        byte[] original=Files.readAllBytes(client), companionBytes=Files.readAllBytes(mr);
        assertThrows(IOException.class,()->bridge.migrateMembers(client,output,List.of(mr)));
        assertThrows(IOException.class,()->bridge.migrateTargetMembers(client,output,List.of(mr),runtime==17?21:17));
        assertThrows(IOException.class,()->bridge.migrateTargetMembers(client,output,List.of(mr,mr),runtime));
        assertFalse(Files.exists(output));
        var migration=bridge.migrateTargetMembers(client,output,List.of(mr),runtime);
        assertEquals(explicit,migration.findings());
        assertEquals(List.of(JakartaBridge.sha256(mr)),migration.classpathSha256());
        assertEquals(JakartaBridge.sha256(client),migration.report().sha256());
        assertEquals(runtime==17,Files.exists(output));
        if(runtime==17) {
            assertEquals(JakartaBridge.sha256(output),migration.outputSha256());
            assertThrows(IOException.class,()->bridge.migrateTargetMembers(client,output,List.of(mr),runtime));
            assertEquals(JakartaBridge.sha256(output),migration.outputSha256());
        } else assertNull(migration.outputSha256());
        assertArrayEquals(original,Files.readAllBytes(client));
        assertArrayEquals(companionBytes,Files.readAllBytes(mr));
        try(var entries=Files.list(dir)) {
            assertFalse(entries.anyMatch(path->path.getFileName().toString().startsWith(".jakartabridge-")));
        }
    }
}
