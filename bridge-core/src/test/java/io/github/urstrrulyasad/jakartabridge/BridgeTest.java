package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class BridgeTest {
    @TempDir Path dir;
    private Path jar(String name, Map<String,byte[]> entries) throws IOException {
        Path p=dir.resolve(name);
        try(var out=new ZipOutputStream(Files.newOutputStream(p))) {
            for(var e:entries.entrySet()) { out.putNextEntry(new ZipEntry(e.getKey())); out.write(e.getValue()); out.closeEntry(); }
        } return p;
    }
    private byte[] legacy(String stringConstant) {
        ClassWriter w=new ClassWriter(0);
        w.visit(Opcodes.V17,Opcodes.ACC_PUBLIC,"example/Legacy",null,"java/lang/Object",null);
        w.visitField(Opcodes.ACC_PUBLIC,"source","Ljavax/sql/DataSource;",null,null).visitEnd();
        w.visitField(Opcodes.ACC_PUBLIC,"tx","Ljavax/transaction/xa/XAResource;",null,null).visitEnd();
        w.visitField(Opcodes.ACC_PUBLIC,"request","Ljavax/servlet/ServletRequest;",null,null).visitEnd();
        w.visitAnnotation("Ljavax/annotation/PostConstruct;",true).visitEnd();
        var m=w.visitMethod(Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC,"get","(Ljavax/servlet/ServletRequest;)Ljava/lang/String;",null,null);
        m.visitCode(); m.visitVarInsn(Opcodes.ALOAD,0); m.visitLdcInsn("q");
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE,"javax/servlet/ServletRequest","getParameter","(Ljava/lang/String;)Ljava/lang/String;",true);
        m.visitInsn(Opcodes.ARETURN); m.visitMaxs(2,1); m.visitEnd();
        var f=w.visitField(Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC|Opcodes.ACC_FINAL,"REFLECTION","Ljava/lang/String;",null,stringConstant); f.visitEnd();
        w.visitEnd(); return w.toByteArray();
    }
    private byte[] target(boolean hasMethod) {
        ClassWriter w=new ClassWriter(0);
        w.visit(Opcodes.V17,Opcodes.ACC_PUBLIC|Opcodes.ACC_INTERFACE|Opcodes.ACC_ABSTRACT,"jakarta/servlet/ServletRequest",null,"java/lang/Object",null);
        if(hasMethod) w.visitMethod(Opcodes.ACC_PUBLIC|Opcodes.ACC_ABSTRACT,"getParameter","(Ljava/lang/String;)Ljava/lang/String;",null,null).visitEnd();
        w.visitEnd(); return w.toByteArray();
    }
    private byte[] annotation() {
        ClassWriter w=new ClassWriter(0);
        w.visit(Opcodes.V17,Opcodes.ACC_PUBLIC|Opcodes.ACC_INTERFACE|Opcodes.ACC_ABSTRACT|Opcodes.ACC_ANNOTATION,"jakarta/annotation/PostConstruct",null,"java/lang/Object",new String[]{"java/lang/annotation/Annotation"});
        w.visitEnd(); return w.toByteArray();
    }
    @Test void javaSePreservation() {
        for(String n:List.of("javax/sql/DataSource","javax/crypto/Cipher","javax/net/ssl/SSLContext","javax/naming/Context","javax/xml/parsers/DocumentBuilder","javax/transaction/xa/XAResource","javax/annotation/processing/Processor","javax/annotation/Nullable","javax/swing/JFrame","javax/servletish/Foo"))
            assertEquals(n,NamespaceRules.internalName(n));
        assertEquals("jakarta/persistence/Entity",NamespaceRules.internalName("javax/persistence/Entity"));
        assertEquals("jakarta/annotation/Resource$AuthenticationType",NamespaceRules.internalName("javax/annotation/Resource$AuthenticationType"));
    }
    @Test void authorizationMigrationKeepsJavaSeSecurityTypes() throws Exception {
        String legacy = "javax/security/jacc/PolicyContext";
        String migrated = "jakarta/security/jacc/PolicyContext";
        var source = new ClassWriter(0);
        source.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Auth", null, "java/lang/Object", null);
        source.visitField(Opcodes.ACC_PUBLIC, "context", "L" + legacy + ";", null, null).visitEnd();
        source.visitField(Opcodes.ACC_PUBLIC, "subject", "Ljavax/security/auth/Subject;", null, null).visitEnd();
        source.visitField(Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "TYPE", "Ljava/lang/String;", null,
                "javax.security.jacc.PolicyContext").visitEnd();
        source.visitEnd();
        var input = jar("auth.jar", Map.of("example/Auth.class", source.toByteArray()));
        var bridge = new JakartaBridge();
        var verifier = new LinkageVerifier();
        assertEquals(1, bridge.scan(input).changedClasses());
        assertFalse(verifier.verify(input, List.of()).passed());

        Path output = dir.resolve("auth-migrated.jar");
        bridge.transform(input, output);
        assertEquals(0, bridge.scan(output).changedClasses());
        assertTrue(verifier.verify(output, List.of()).missing().contains("Missing Jakarta class: " + migrated));
        var api = new ClassWriter(0);
        api.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, migrated, null, "java/lang/Object", null);
        api.visitEnd();
        var cp = jar("jacc.jar", Map.of(migrated + ".class", api.toByteArray()));
        assertTrue(verifier.verify(output, List.of(cp)).passed());
        var fields = new HashMap<String, String>();
        new ClassReader(Archive.read(output).get(0).data()).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public FieldVisitor visitField(int access, String name, String descriptor,
                                                    String signature, Object value) {
                fields.put(name, value == null ? descriptor : value.toString());
                return null;
            }
        }, 0);
        assertEquals(Map.of("context", "L" + migrated + ";", "subject", "Ljavax/security/auth/Subject;",
                "TYPE", "jakarta.security.jacc.PolicyContext"), fields);
        assertEquals("javax.security.jaccidental.Type", NamespaceRules.binaryName("javax.security.jaccidental.Type"));
        assertEquals("jakarta.security.auth.message.MessageInfo",
                NamespaceRules.binaryName("javax.security.auth.message.MessageInfo"));
    }
    @Test void transformerPreservesInputAndIsDeterministic() throws Exception {
        var input=jar("legacy.jar",Map.of("example/Legacy.class",legacy("javax.servlet.ServletRequest")));
        var bridge=new JakartaBridge(); var hash=JakartaBridge.sha256(input);
        var r=bridge.scan(input); assertEquals(1,r.changedClasses()); assertTrue(r.eligible());
        Path first=dir.resolve("first.jar"),second=dir.resolve("second.jar");
        bridge.transform(input,first); bridge.transform(input,second);
        assertEquals(hash,JakartaBridge.sha256(input)); assertEquals(JakartaBridge.sha256(first),JakartaBridge.sha256(second));
        assertEquals(0,bridge.scan(first).changedClasses());
        var bytes=Archive.read(first).get(0).data(); var constantPool=new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(constantPool.contains("jakarta/servlet/ServletRequest")); assertTrue(constantPool.contains("jakarta.servlet.ServletRequest"));
        assertTrue(constantPool.contains("javax/sql/DataSource")); assertTrue(constantPool.contains("javax/transaction/xa/XAResource"));
        assertFalse(constantPool.contains("javax/servlet/ServletRequest"));
    }
    @Test void missingClassAndMethodDetected() throws Exception {
        var input=jar("input.jar",Map.of("example/Legacy.class",legacy("javax.servlet.ServletRequest")));
        Path migrated=dir.resolve("migrated.jar"); new JakartaBridge().transform(input,migrated);
        var verifier=new LinkageVerifier(); assertFalse(verifier.verify(migrated,List.of()).passed());
        var incomplete=jar("incomplete.jar",Map.of("jakarta/servlet/ServletRequest.class",target(false),"jakarta/annotation/PostConstruct.class",annotation()));
        assertTrue(verifier.verify(migrated,List.of(incomplete)).missing().stream().anyMatch(s->s.contains("Missing Jakarta method")));
        var good=jar("good.jar",Map.of("jakarta/servlet/ServletRequest.class",target(true),"jakarta/annotation/PostConstruct.class",annotation()));
        assertTrue(verifier.verify(migrated,List.of(good)).passed());
        assertThrows(IOException.class,()->verifier.verify(migrated,List.of(good,incomplete)));
    }
    @Test void oneCallMigrationPublishesOnlyValidatedJar() throws Exception {
        var original=jar("one.jar",Map.of("example/Legacy.class",legacy("javax.servlet.ServletRequest")));
        Path out=dir.resolve("migrated.jar");
        var bridge=new JakartaBridge();
        assertThrows(IOException.class,()->bridge.migrate(original,out,List.of()));
        assertFalse(Files.exists(out));
        var cp=jar("api.jar",Map.of("jakarta/servlet/ServletRequest.class",target(true),"jakarta/annotation/PostConstruct.class",annotation()));
        var result=bridge.migrate(original,out,List.of(cp));
        assertTrue(result.findings().passed()); assertEquals(result.outputSha256(),JakartaBridge.sha256(out));
    }
    @Test void serviceDescriptorMigration() throws Exception {
        var input=jar("service.jar",Map.of("META-INF/services/javax.servlet.ServletContainerInitializer","example.Init\n".getBytes()));
        Path out=dir.resolve("out.jar"); new JakartaBridge().transform(input,out);
        assertEquals("META-INF/services/jakarta.servlet.ServletContainerInitializer",Archive.read(out).get(0).name());
    }
    @Test void traversalRejected() throws Exception {
        for(String n:List.of("../escape","/absolute","a/../../escape","a\\escape","C:/escape","a//b")) {
            var input=jar(UUID.randomUUID()+".jar",Map.of(n,new byte[]{1}));
            assertThrows(IOException.class,()->new JakartaBridge().scan(input));
        }
        assertFalse(Files.exists(dir.getParent().resolve("escape")));
    }
    @Test void signedJarAndDigestManifestRejected() throws Exception {
        for(var entries:List.of(Map.of("META-INF/TEST.SF",new byte[]{1}),Map.of("META-INF/TEST.RSA",new byte[]{1}),Map.of("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\n\r\nName: x\r\nSHA-256-Digest: aa\r\n\r\n".getBytes()))) {
            var input=jar(UUID.randomUUID()+".jar",entries); Path out=dir.resolve("out.jar");
            assertFalse(new JakartaBridge().scan(input).eligible());
            assertThrows(IOException.class,()->new JakartaBridge().transform(input,out)); assertFalse(Files.exists(out));
        }
    }
    @Test void duplicateAndCorruptZipRejected() throws Exception {
        Path duplicate=jar("duplicate.jar",Map.of("aaaa",new byte[]{1},"bbbb",new byte[]{2}));
        byte[] bytes=Files.readAllBytes(duplicate);
        for(int i=0;i+4<=bytes.length;i++) {
            if(bytes[i]=='b'&&bytes[i+1]=='b'&&bytes[i+2]=='b'&&bytes[i+3]=='b')
                for(int j=0;j<4;j++)bytes[i+j]='a';
        }
        Files.write(duplicate,bytes);
        assertThrows(IOException.class,()->new JakartaBridge().scan(duplicate));
        Path corrupt=jar("crc.jar",Map.of("payload",new byte[]{1,2,3}));
        bytes=Files.readAllBytes(corrupt);
        for(int i=0;i+20<bytes.length;i++)
            if(bytes[i]==0x50&&bytes[i+1]==0x4b&&bytes[i+2]==0x01&&bytes[i+3]==0x02) {bytes[i+16]^=1;break;}
        Files.write(corrupt,bytes);
        assertThrows(IOException.class,()->new JakartaBridge().scan(corrupt));
    }
    @Test void oldXmlSchemaBlocked() throws Exception {
        var old=jar("schema.jar",Map.of("META-INF/web.xml","<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\"/>".getBytes()));
        assertFalse(new JakartaBridge().scan(old).eligible());
    }
    @Test void compressionBombRejected() throws Exception {
        var input=jar("bomb.jar",Map.of("payload",new byte[2*1024*1024]));
        assertThrows(IOException.class,()->new JakartaBridge().scan(input));
    }
    @Test void unsupportedLayoutsAndMalformedClassesFailClosed() throws Exception {
        for(String name:List.of("BOOT-INF/lib/old.jar","META-INF/versions/17/demo.class","module-info.class","bad.class","META-INF/INDEX.LIST")) {
            var input=jar(UUID.randomUUID()+".jar",Map.of(name,new byte[]{1,2,3}));
            assertFalse(new JakartaBridge().scan(input).eligible());
        }
    }
    @Test void unknownResourcesAndAmbiguousStringsBlocked() throws Exception {
        var resource=jar("resource.jar",Map.of("config.xml","<type>javax.servlet.ServletRequest</type>".getBytes()));
        assertFalse(new JakartaBridge().scan(resource).eligible());
        var literal=jar("literal.jar",Map.of("example/Legacy.class",legacy("prefix javax.servlet.ServletRequest")));
        assertFalse(new JakartaBridge().scan(literal).eligible());
    }
    @Test void noOverwriteAndSymlinkRejected() throws Exception {
        var input=jar("legacy.jar",Map.of("example/Legacy.class",legacy("javax.servlet.ServletRequest")));
        var hash=JakartaBridge.sha256(input);
        var bridge=new JakartaBridge();
        assertThrows(IOException.class,()->bridge.transform(input,input));
        Path existing=dir.resolve("existing.jar"); Files.writeString(existing,"untouched");
        assertThrows(IOException.class,()->bridge.transform(input,existing)); assertEquals("untouched",Files.readString(existing));
        Path link=dir.resolve("link.jar"); Files.createSymbolicLink(link,input);
        assertThrows(IOException.class,()->bridge.transform(input,link)); assertEquals(hash,JakartaBridge.sha256(input));
    }
    @Test void collisionBlocked() throws Exception {
        var input=jar("collision.jar",Map.of("META-INF/services/javax.servlet.ServletContainerInitializer",new byte[0],"META-INF/services/jakarta.servlet.ServletContainerInitializer",new byte[0]));
        assertFalse(new JakartaBridge().scan(input).eligible());
    }
    @Test void apiDefinitionMigrationBlocked() throws Exception {
        var w=new ClassWriter(0); w.visit(Opcodes.V17,Opcodes.ACC_PUBLIC,"javax/servlet/Legacy",null,"java/lang/Object",null);w.visitEnd();
        var input=jar("api.jar",Map.of("javax/servlet/Legacy.class",w.toByteArray()));
        assertFalse(new JakartaBridge().scan(input).eligible());
    }
    @Test void noExecutionDuringScan() throws Exception {
        var w=new ClassWriter(0); w.visit(Opcodes.V17,Opcodes.ACC_PUBLIC,"example/Bomb",null,"java/lang/Object",null);
        var m=w.visitMethod(Opcodes.ACC_STATIC,"<clinit>","()V",null,null);
        m.visitCode(); m.visitTypeInsn(Opcodes.NEW,"java/lang/AssertionError");m.visitInsn(Opcodes.DUP);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL,"java/lang/AssertionError","<init>","()V",false);m.visitInsn(Opcodes.ATHROW);m.visitMaxs(2,0);m.visitEnd();w.visitEnd();
        var input=jar("init.jar",Map.of("example/Bomb.class",w.toByteArray()));
        assertTrue(new JakartaBridge().scan(input).eligible());
        new JakartaBridge().transform(input,dir.resolve("safe.jar"));
    }
}
