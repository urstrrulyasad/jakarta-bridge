package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Real, test-scope API JARs; never loads or executes the transformed classes. */
class ApiCompatibilityMatrixTest {
    @TempDir Path directory;

    private record Pair(Class<?> fixture, Class<?> legacy, Class<?> target) {}

    @TestFactory Stream<DynamicTest> apiPairs() {
        return Stream.of(
            new Pair(MatrixServlet.class, javax.servlet.ServletRequest.class, jakarta.servlet.ServletRequest.class),
            new Pair(MatrixAnnotation.class, javax.annotation.PostConstruct.class, jakarta.annotation.PostConstruct.class),
            new Pair(MatrixPersistence.class, javax.persistence.EntityManager.class, jakarta.persistence.EntityManager.class),
            new Pair(MatrixValidation.class, javax.validation.Validator.class, jakarta.validation.Validator.class),
            new Pair(MatrixTransaction.class, javax.transaction.UserTransaction.class, jakarta.transaction.UserTransaction.class),
            new Pair(MatrixInject.class, javax.inject.Provider.class, jakarta.inject.Provider.class)
        ).map(pair -> DynamicTest.dynamicTest(pair.legacy.getName() + " -> " + pair.target.getName(),
                () -> checkPair(pair)));
    }

    private void checkPair(Pair pair) throws Exception {
        String entry = pair.fixture.getName().replace('.', '/') + ".class";
        String legacy = pair.legacy.getName().replace('.', '/');
        String target = pair.target.getName().replace('.', '/');
        Path source = directory.resolve(pair.fixture.getSimpleName() + ".jar");
        Path output = directory.resolve(pair.fixture.getSimpleName() + "-jakarta.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(source));
             var in = pair.fixture.getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(in);
            out.putNextEntry(new ZipEntry(entry));
            in.transferTo(out);
            out.closeEntry();
        }
        var bridge = new JakartaBridge();
        var verifier = new LinkageVerifier();
        var scan = bridge.scan(source);
        assertTrue(scan.eligible(), scan.blockers().toString());
        assertEquals(1, scan.changedClasses());
        String hash = JakartaBridge.sha256(source);
        assertFalse(verifier.verify(source, List.of(apiJar(pair.legacy))).passed());
        bridge.transform(source, output);
        assertEquals(hash, JakartaBridge.sha256(source));
        assertEquals(0, bridge.scan(output).changedClasses());
        var missing = verifier.verify(output, List.of(apiJar(pair.legacy)));
        assertTrue(missing.missing().contains("Missing Jakarta class: " + target), missing.toString());
        var good = verifier.verify(output, List.of(apiJar(pair.target)));
        assertTrue(good.passed(), good.toString());
        // Inspect exact type descriptors rather than loading transformed code.
        try (var jar = new java.util.zip.ZipFile(output.toFile())) {
            byte[] bytes = jar.getInputStream(jar.getEntry(entry)).readAllBytes();
            var pool = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            assertTrue(pool.contains(target), pool);
            assertFalse(pool.contains(legacy));
            assertTrue(pool.contains("javax/sql/DataSource"));
            assertTrue(pool.contains("javax/transaction/xa/XAResource"));
            assertTrue(pool.contains("javax/annotation/processing/Processor"));
        }
    }

    private static Path apiJar(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}

// Separate classes ensure each archive exercises just one migrated API family
// alongside unchanged Java SE references.
class MatrixServlet {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    String parameter(javax.servlet.ServletRequest request) { return request.getParameter("key"); }
}
class MatrixAnnotation {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    @javax.annotation.PostConstruct public void init() {}
}
class MatrixPersistence {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    void flush(javax.persistence.EntityManager manager) { manager.flush(); }
}
class MatrixValidation {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    java.util.Set<?> validate(javax.validation.Validator validator, Object bean) { return validator.validate(bean); }
}
class MatrixTransaction {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    int status(javax.transaction.UserTransaction transaction) throws javax.transaction.SystemException {
        return transaction.getStatus();
    }
}
class MatrixInject {
    javax.sql.DataSource ds; javax.transaction.xa.XAResource xa; javax.annotation.processing.Processor processor;
    Object provide(javax.inject.Provider<?> provider) { return provider.get(); }
}
