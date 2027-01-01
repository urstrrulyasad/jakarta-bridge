package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;

class SpringConditionsResourceTest {
    private static final String KEY = "example.Starter$Nested.ConditionalOnClass=";
    private static final String LEGACY = "javax.servlet.ServletRequest";
    private static final String TARGET = "jakarta.servlet.ServletRequest";
    @TempDir Path dir;
    private final JakartaBridge bridge = new JakartaBridge();

    private Path source(String file, String text) throws IOException {
        Path src = Files.createTempFile(dir,"source-", ".jar");
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17,Opcodes.ACC_PUBLIC,"example/Starter$Nested",null,"java/lang/Object",null);
        writer.visitEnd();
        try (var jar = new JarOutputStream(Files.newOutputStream(src))) {
            jar.putNextEntry(new JarEntry(file));
            jar.write(text.getBytes(ISO_8859_1));
            jar.closeEntry();
            jar.putNextEntry(new JarEntry("example/Starter$Nested.class"));
            jar.write(writer.toByteArray());
            jar.closeEntry();
        }
        return src;
    }

    @Test void resourceOnlyMappingsPreserveOrderJavaSeAndLineEndings() throws Exception {
        String data = "# generated\r\nexample.Starter$Nested=\r\n" + KEY + LEGACY
                + ",javax.transaction.xa.XAResource,javax.sql.DataSource,javax.annotation.PostConstruct,"
                + "javax.annotation.processing.Processor,javax.xml.parsers.DocumentBuilder";
        Path input = source(SpringConditions.FILE,data), output = dir.resolve("out.jar");
        String digest = JakartaBridge.sha256(input);
        var report = bridge.transform(input,output);
        assertEquals(Set.of(LEGACY+" -> "+TARGET,"javax.annotation.PostConstruct -> jakarta.annotation.PostConstruct"),
                report.mappings());
        assertEquals(0, report.changedClasses());
        assertEquals(digest, JakartaBridge.sha256(input));
        try (var jar = new JarFile(output.toFile())) {
            assertEquals(data.replace(LEGACY,TARGET).replace("javax.annotation.PostConstruct","jakarta.annotation.PostConstruct"),
                    new String(jar.getInputStream(jar.getJarEntry(SpringConditions.FILE)).readAllBytes(), ISO_8859_1));
        }
        assertTrue(bridge.scan(output).mappings().isEmpty());
        Path again = dir.resolve("again.jar");
        bridge.transform(output, again);
        assertEquals(-1,Files.mismatch(output,again));
    }

    @Test void ambiguousOrUnsupportedConditionsRefuseOutput() throws Exception {
        Path output = dir.resolve("output.jar");
        for (String metadata : List.of(
                KEY+LEGACY+","+TARGET, KEY+LEGACY+","+LEGACY, KEY+LEGACY+",",
                KEY+LEGACY+"\n"+KEY+"java.lang.String", KEY+LEGACY+"\nother.key="+LEGACY,
                KEY+"javax\\u002eservlet.ServletRequest", KEY+"javax.serv\\\nlet.ServletRequest",
                KEY+LEGACY+";anything", KEY+" "+LEGACY, KEY+"javax/servlet/ServletRequest",
                "example.Missing.ConditionalOnClass="+LEGACY, "example.Starter$Nested.Other="+LEGACY,
                KEY+LEGACY+"\n# javax.servlet.Other", KEY+LEGACY+"\nmalformed",
                KEY+LEGACY+",example.X".repeat(256))) {
            Path input = source(SpringConditions.FILE,metadata);
            var report = bridge.scan(input);
            assertFalse(report.eligible(),metadata);
            assertTrue(report.mappings().isEmpty());
            assertThrows(IOException.class,()->bridge.transform(input,output));
            assertFalse(Files.exists(output));
        }
    }

    @Test void otherResourcesDoNotBecomeGenericReplacementTargets() throws Exception {
        for (String file : List.of("META-INF/spring.factories","META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports",
                "config.properties","nested/"+SpringConditions.FILE)) {
            var report = bridge.scan(source(file,KEY+LEGACY));
            assertFalse(report.eligible());
            assertTrue(report.mappings().isEmpty());
        }
    }
}
