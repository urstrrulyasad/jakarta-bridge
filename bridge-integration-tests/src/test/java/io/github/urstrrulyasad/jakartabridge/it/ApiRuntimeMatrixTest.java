package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Execute only the six project-owned fixtures, with Jakarta interfaces and local test doubles. */
class ApiRuntimeMatrixTest {
    private static final List<Class<?>> FIXTURES = List.of(MatrixServlet.class, MatrixAnnotation.class,
            MatrixPersistence.class, MatrixValidation.class, MatrixTransaction.class, MatrixInject.class);

    // No parent access to test classes, legacy API JARs or provider implementations.
    private static final class FixtureLoader extends ClassLoader {
        FixtureLoader() { super(getPlatformClassLoader()); }

        @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.startsWith("jakarta.")) return ApiRuntimeMatrixTest.class.getClassLoader().loadClass(name);
            throw new ClassNotFoundException(name);
        }

        void addFixture(Class<?> original, byte[] bytes) {
            assertTrue(FIXTURES.contains(original));
            defineClass(original.getName(), bytes, 0, bytes.length);
        }
    }

    private static final FixtureLoader migrated = new FixtureLoader();

    @BeforeAll static void transformFixtures(@TempDir Path directory) throws Exception {
        var classes = Path.of(ApiRuntimeMatrixTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var source = directory.resolve("fixtures.jar");
        var target = directory.resolve("migrated.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(source))) {
            for (var type : FIXTURES) {
                var entry = type.getName().replace('.', '/') + ".class";
                zip.putNextEntry(new ZipEntry(entry));
                Files.copy(classes.resolve(entry), zip);
                zip.closeEntry();
            }
        }
        var bridge = new JakartaBridge();
        assertEquals(FIXTURES.size(), bridge.scan(source).changedClasses());
        var originalHash = JakartaBridge.sha256(source);
        bridge.transform(source, target);
        assertEquals(originalHash, JakartaBridge.sha256(source));
        try (var zip = new ZipFile(target.toFile())) {
            for (var type : FIXTURES) {
                var entry = zip.getEntry(type.getName().replace('.', '/') + ".class");
                try (var in = zip.getInputStream(entry)) {
                    migrated.addFixture(type, in.readAllBytes());
                }
            }
        }
        assertThrows(ClassNotFoundException.class, () -> migrated.loadClass("javax.servlet.ServletRequest"));
    }

    private static Method method(Class<?> original, String name, Class<?>... parameters) throws Exception {
        var type = migrated.loadClass(original.getName());
        assertSame(migrated, type.getClassLoader());
        assertEquals(javax.sql.DataSource.class, type.getDeclaredField("ds").getType());
        assertEquals(javax.transaction.xa.XAResource.class, type.getDeclaredField("xa").getType());
        assertEquals(javax.annotation.processing.Processor.class, type.getDeclaredField("processor").getType());
        var method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static Object call(Method method, Object... args) throws Exception {
        var constructor = method.getDeclaringClass().getDeclaredConstructor();
        constructor.setAccessible(true);
        return method.invoke(constructor.newInstance(), args);
    }

    private static Object expectCall(Method expected, Object result, Object... arguments) {
        return Proxy.newProxyInstance(expected.getDeclaringClass().getClassLoader(),
                new Class<?>[]{expected.getDeclaringClass()}, (proxy, method, args) -> {
                    assertEquals(expected, method);
                    assertArrayEquals(arguments, args == null ? new Object[0] : args);
                    return result;
                });
    }

    @Test void requestParameter() throws Exception {
        var api = jakarta.servlet.ServletRequest.class;
        var request = expectCall(api.getMethod("getParameter", String.class), "response", "key");
        assertEquals("response", call(method(MatrixServlet.class, "parameter", api), request));
    }

    @Test void lifecycleAnnotation() throws Exception {
        var init = method(MatrixAnnotation.class, "init");
        assertNotNull(init.getDeclaredAnnotation(jakarta.annotation.PostConstruct.class));
        assertNull(call(init));
    }

    @Test void flushOnce() throws Exception {
        var api = jakarta.persistence.EntityManager.class;
        var calls = new java.util.ArrayList<Method>();
        var manager = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api},
                (proxy, method, args) -> { calls.add(method); return null; });
        assertNull(call(method(MatrixPersistence.class, "flush", api), manager));
        assertEquals(List.of(api.getMethod("flush")), calls);
    }

    @Test void validationForwardsBeanAndEmptyGroups() throws Exception {
        var api = jakarta.validation.Validator.class;
        var bean = new Object();
        var violations = Set.of("fixture");
        var validator = expectCall(api.getMethod("validate", Object.class, Class[].class),
                violations, bean, new Class<?>[0]);
        assertSame(violations, call(method(MatrixValidation.class, "validate", api, Object.class), validator, bean));
    }

    @Test void transactionStatusAndCheckedFailure() throws Exception {
        var api = jakarta.transaction.UserTransaction.class;
        var status = method(MatrixTransaction.class, "status", api);
        assertArrayEquals(new Class<?>[]{jakarta.transaction.SystemException.class}, status.getExceptionTypes());
        var getter = api.getMethod("getStatus");
        assertEquals(4, call(status, expectCall(getter, 4)));
        var failure = new jakarta.transaction.SystemException();
        var failing = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api},
                (proxy, method, args) -> { assertEquals(getter, method); throw failure; });
        var thrown = assertThrows(InvocationTargetException.class, () -> call(status, failing));
        assertSame(failure, thrown.getCause());
    }

    @Test void injectedObjectIdentity() throws Exception {
        var api = jakarta.inject.Provider.class;
        var value = new Object();
        assertSame(value, call(method(MatrixInject.class, "provide", api), expectCall(api.getMethod("get"), value)));
    }
}
