package io.github.urstrrulyasad.jakartabridge.gradle;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public final class BridgePlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        BridgeExtension options = project.getExtensions().create("jakartaBridge", BridgeExtension.class);
        options.getFailOnBlockers().convention(false);
        project.getPluginManager().withPlugin("java", ignored -> options.getScanClasspath()
                .convention((Object) project.getConfigurations().getByName("runtimeClasspath")));
        project.getTasks().register("jakartaBridgeScan", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("verification");
            task.setDescription("Scan resolved JAR dependencies without transformation or class loading");
            task.doLast(t -> scan(t, options));
        });
        project.getTasks().register("jakartaBridgeMigrate", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("jakarta bridge");
            task.setDescription("Migrate one explicitly selected input JAR after checking Jakarta linkage");
            task.doLast(t -> migrate(t, options));
        });
        project.getTasks().register("jakartaBridgeVerify", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("verification");
            task.setDescription("Statically verify the explicitly selected output JAR against target libraries");
            task.doLast(t -> verify(t, options));
        });
    }

    private static Path require(RegularFileProperty property, String name) {
        if (!property.isPresent()) throw new GradleException("Configure jakartaBridge." + name);
        return property.get().getAsFile().toPath().toAbsolutePath().normalize();
    }

    private static List<Path> jars(FileCollection collection, boolean strict) throws IOException {
        List<Path> paths = collection.getFiles().stream().map(file -> file.toPath().toAbsolutePath().normalize())
                .filter(path -> strict || path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                .distinct().sorted().toList();
        if (paths.size() > 256) throw new IOException("JAR count limit exceeded");
        for (Path path : paths) {
            if (!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Expected a local regular JAR: " + path);
        }
        return paths;
    }

    private static void scan(Task task, BridgeExtension options) {
        try {
            List<Path> dependencies = jars(options.getScanClasspath(), false);
            boolean blocked = false;
            var bridge = new JakartaBridge();
            task.getLogger().lifecycle("JakartaBridge scanning {} resolved JAR(s); non-JAR artifacts excluded", dependencies.size());
            for (Path jar : dependencies) {
                var report = bridge.scan(jar);
                task.getLogger().lifecycle("{} sha256={} classes={} changedClasses={} eligible={}",
                        jar.getFileName(), report.sha256(), report.classes(), report.changedClasses(), report.eligible());
                report.mappings().forEach(m -> task.getLogger().lifecycle("  mapping: {}", m));
                report.blockers().forEach(m -> task.getLogger().warn("  blocker: {}", m));
                blocked |= !report.eligible();
            }
            if (blocked && options.getFailOnBlockers().get()) throw new GradleException("JakartaBridge found blocked archives");
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge dependency scan failed: " + failure.getMessage(), failure);
        }
    }

    private static void migrate(Task task, BridgeExtension options) {
        Path input = require(options.getInputJar(), "inputJar");
        Path output = require(options.getOutputJar(), "outputJar");
        try {
            List<Path> targets = jars(options.getTargetClasspath(), true);
            // Inputs and output must be JARs. Publishing to any existing file is forbidden by core.
            if (!input.toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !output.toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Expected input and output JARs");
            if (output.getParent() == null) throw new IOException("Output directory required");
            Files.createDirectories(output.getParent());
            var result = new JakartaBridge().migrate(input, output, targets);
            task.getLogger().lifecycle("Migrated {} -> {} sha256={} (static Jakarta checks passed, behavioral compatibility unverified)",
                    input.getFileName(), output.getFileName(), result.outputSha256());
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge migration refused: " + failure.getMessage(), failure);
        }
    }

    private static void verify(Task task, BridgeExtension options) {
        Path output = require(options.getOutputJar(), "outputJar");
        try {
            var report = new LinkageVerifier().verify(output, jars(options.getTargetClasspath(), true));
            report.missing().forEach(m -> task.getLogger().warn("  {}", m));
            if (!report.passed()) throw new GradleException("JakartaBridge static linkage checks failed");
            task.getLogger().lifecycle("Static Jakarta checks passed for {}; behavioral compatibility unverified", output.getFileName());
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge verification refused: " + failure.getMessage(), failure);
        }
    }
}
