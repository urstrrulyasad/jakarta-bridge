package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ServletCallbackCompatibilityTest {
    @TempDir Path dir;

    @Test void migratedFilterImplementsAndDispatchesRealJakartaCallbacks() throws Exception {
        String name = "io.github.urstrrulyasad.jakartabridge.it.LegacyFilter";
        String entry = name.replace('.', '/') + ".class";
        Path original = dir.resolve("legacy-filter.jar");
        Path output = dir.resolve("jakarta-filter.jar");
        try (var jar = new ZipOutputStream(Files.newOutputStream(original));
             var input = getClass().getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(input);
            jar.putNextEntry(new ZipEntry(entry));
            input.transferTo(jar);
            jar.closeEntry();
        }

        // The classpath uses the actual Jakarta Servlet API resolved by the Boot BOM.
        Path api = Path.of(Filter.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String originalSha = JakartaBridge.sha256(original);
        var migration = new JakartaBridge().migrate(original, output, List.of(api));
        assertTrue(migration.findings().passed());
        assertEquals(1, migration.report().changedClasses());
        assertEquals(originalSha, JakartaBridge.sha256(original));
        assertEquals(migration.outputSha256(), JakartaBridge.sha256(output));

        // Load only the known authored fixture. Delegation retains the real API's type identity.
        try (var loader = new URLClassLoader(new URL[]{output.toUri().toURL()}, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String n, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(n)) return super.loadClass(n, resolve);
                synchronized (getClassLoadingLock(n)) {
                    Class<?> c = findLoadedClass(n);
                    if (c == null) c = findClass(n);
                    if (resolve) resolveClass(c);
                    return c;
                }
            }
        }) {
            Class<?> fixture = Class.forName(name, false, loader);
            assertTrue(Filter.class.isAssignableFrom(fixture));
            assertFalse(javax.servlet.Filter.class.isAssignableFrom(fixture));
            Filter filter = (Filter) fixture.getDeclaredConstructor().newInstance();

            var attributes = new HashMap<String, Object>();
            FilterConfig config = (FilterConfig) Proxy.newProxyInstance(loader, new Class<?>[]{FilterConfig.class},
                    (proxy, method, args) -> {
                        if ("getInitParameter".equals(method.getName()) && "prefix".equals(args[0])) return "checked:";
                        throw new AssertionError("Unexpected config callback " + method.getName());
                    });
            ServletRequest request = (ServletRequest) Proxy.newProxyInstance(loader, new Class<?>[]{ServletRequest.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getParameter" -> {
                            assertEquals("q", args[0]);
                            yield "fixture";
                        }
                        case "setAttribute" -> {
                            attributes.put((String) args[0], args[1]);
                            yield null;
                        }
                        default -> throw new AssertionError("Unexpected request callback " + method.getName());
                    });
            ServletResponse response = (ServletResponse) Proxy.newProxyInstance(loader,
                    new Class<?>[]{ServletResponse.class},
                    (proxy, method, args) -> { throw new AssertionError("Unexpected response callback " + method.getName()); });
            AtomicInteger forwarded = new AtomicInteger();

            filter.init(config);
            filter.doFilter(request, response, (req, res) -> {
                assertSame(request, req);
                assertSame(response, res);
                forwarded.incrementAndGet();
            });
            assertEquals("checked:fixture", attributes.get("migration"));
            assertEquals(1, forwarded.get());
            filter.destroy();
            assertEquals(Boolean.TRUE, fixture.getMethod("destroyed").invoke(filter));
        }
    }
}
