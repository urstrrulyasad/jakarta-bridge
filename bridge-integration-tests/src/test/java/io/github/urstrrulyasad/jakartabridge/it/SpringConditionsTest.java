package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;

class SpringConditionsTest {
    private static final String TYPE = "io.github.urstrrulyasad.jakartabridge.it.LegacyAutoConfiguration";
    private static final String METADATA = "META-INF/spring-autoconfigure-metadata.properties";
    private static final String IMPORTS = "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Consumer {}

    private static void add(JarOutputStream out, String path, byte[] data) throws IOException {
        out.putNextEntry(new JarEntry(path));
        out.write(data);
        out.closeEntry();
    }

    @Test void migratedConditionLoadsInActualBootWithoutLegacyServlet(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("starter.jar"), result = dir.resolve("jakarta.jar");
        String entry = TYPE.replace('.', '/') + ".class";
        String properties = TYPE + "=\n" + TYPE + ".ConditionalOnClass=javax.servlet.ServletRequest,javax.sql.DataSource\n";
        try (var out = new JarOutputStream(Files.newOutputStream(source));
             var in = getClass().getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(in);
            add(out, entry, in.readAllBytes());
            add(out, METADATA, properties.getBytes(ISO_8859_1));
            add(out, IMPORTS, (TYPE + "\n").getBytes(ISO_8859_1));
        }
        // Only this known synthetic starter is loaded; never execute arbitrary input.
        assertFalse(active(source));
        var bridge = new JakartaBridge();
        assertTrue(bridge.scan(source).eligible(), () -> "Should support generated Spring Boot conditions");
        var api = Path.of(jakarta.servlet.ServletRequest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var migration = bridge.migrate(source, result, List.of(api));
        assertEquals(1, migration.report().changedClasses());
        try (var jar = new JarFile(result.toFile())) {
            assertEquals(properties.replace("javax.servlet.", "jakarta.servlet."),
                    new String(jar.getInputStream(jar.getJarEntry(METADATA)).readAllBytes(), ISO_8859_1));
            assertEquals(TYPE + "\n",new String(jar.getInputStream(jar.getJarEntry(IMPORTS)).readAllBytes(), ISO_8859_1));
        }
        // Negative control: migrate only the bytecode, leaving the old index.
        // Boot must not discover this bean until the resource is corrected too.
        Path stale = dir.resolve("stale.jar");
        try (var jar = new JarFile(result.toFile());
             var out = new JarOutputStream(Files.newOutputStream(stale))) {
            add(out, entry, jar.getInputStream(jar.getJarEntry(entry)).readAllBytes());
            add(out, METADATA, properties.getBytes(ISO_8859_1));
            add(out, IMPORTS, jar.getInputStream(jar.getJarEntry(IMPORTS)).readAllBytes());
        }
        assertFalse(active(stale), "A stale index must filter the migrated starter");
        assertTrue(active(result));
    }

    private boolean active(Path jar) throws Exception {
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, getClass().getClassLoader()) {
            @Override public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(IMPORTS) || name.equals(METADATA) ? findResources(name) : super.getResources(name);
            }
            @Override public URL getResource(String name) {
                if (name.equals(TYPE.replace('.','/') + ".class")) return findResource(name);
                return super.getResource(name);
            }
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("javax.servlet.")) throw new ClassNotFoundException(name);
                if (!name.equals(TYPE)) return super.loadClass(name,resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> found = findLoadedClass(name);
                    if (found == null) found = findClass(name);
                    if (resolve) resolveClass(found);
                    return found;
                }
            }
        }; var context = new AnnotationConfigApplicationContext()) {
            context.setClassLoader(loader);
            context.register(Consumer.class);
            context.refresh();
            if (!context.containsBean("bridgeConditionMarker")) return false;
            assertEquals("activated",context.getBean("bridgeConditionMarker"));
            return true;
        }
    }
}
