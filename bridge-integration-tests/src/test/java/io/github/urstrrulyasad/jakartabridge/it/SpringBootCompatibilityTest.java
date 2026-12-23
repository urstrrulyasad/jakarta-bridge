package io.github.urstrrulyasad.jakartabridge.it;

import io.github.urstrrulyasad.jakartabridge.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.*;
import org.springframework.context.annotation.*;
import org.springframework.context.support.GenericApplicationContext;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class SpringBootCompatibilityTest {
    @TempDir Path dir;
    @Configuration(proxyBeanMethods=false) static class Config {}
    @Test void actualSpringBootStartupAndJakartaLifecycle() throws Exception {
        String name="io.github.urstrrulyasad.jakartabridge.it.LegacyBean", entry=name.replace('.','/')+".class";
        Path original=dir.resolve("legacy.jar"), migrated=dir.resolve("migrated.jar");
        try(var out=new ZipOutputStream(Files.newOutputStream(original)); var in=getClass().getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(in); out.putNextEntry(new ZipEntry(entry)); in.transferTo(out);out.closeEntry();
        }
        var bridge=new JakartaBridge(); assertEquals(1,bridge.transform(original,migrated).changedClasses());
        var cp=List.of(Path.of(jakarta.annotation.PostConstruct.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                       Path.of(jakarta.servlet.ServletRequest.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        assertTrue(new LinkageVerifier().verify(migrated,cp).passed());
        // Child-first solely for the known, synthetic fixture. Never load user-provided JARs.
        try(var loader=new URLClassLoader(new URL[]{migrated.toUri().toURL()},getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String n,boolean resolve) throws ClassNotFoundException {
                if(!n.equals(name)) return super.loadClass(n,resolve);
                synchronized(getClassLoadingLock(n)) { Class<?> c=findLoadedClass(n); if(c==null)c=findClass(n);if(resolve)resolveClass(c);return c; }
            }
        }) {
            Class<?> beanType=Class.forName(name,false,loader);
            var app=new SpringApplication(Config.class);app.setWebApplicationType(WebApplicationType.NONE);
            app.setBannerMode(Banner.Mode.OFF);
            app.addInitializers(ctx->((GenericApplicationContext)ctx).registerBean("migratedBean",beanType));
            try(var context=app.run("--spring.main.log-startup-info=false")) {
                Object bean=context.getBean("migratedBean");
                assertEquals(true,beanType.getMethod("initialized").invoke(bean));
                assertNotNull(beanType.getMethod("init").getAnnotation(jakarta.annotation.PostConstruct.class));
                Object request=Proxy.newProxyInstance(loader,new Class[]{jakarta.servlet.ServletRequest.class},(p,m,a)->m.getName().equals("getParameter")?"works":null);
                assertEquals("works",beanType.getMethod("query",jakarta.servlet.ServletRequest.class).invoke(bean,request));
                assertEquals(javax.sql.DataSource.class,beanType.getMethod("dataSource").getReturnType());
            }
        }
        System.out.println("Verified Spring Boot " + SpringBootVersion.getVersion());
    }
}
