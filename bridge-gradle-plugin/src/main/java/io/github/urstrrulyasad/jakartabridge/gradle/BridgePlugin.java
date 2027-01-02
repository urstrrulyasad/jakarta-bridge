package io.github.urstrrulyasad.jakartabridge.gradle;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.ArtifactCollection;
import java.util.HashMap;
import java.util.Map;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import io.github.urstrrulyasad.jakartabridge.ScanInventory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class BridgePlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        BridgeExtension options = project.getExtensions().create("jakartaBridge", BridgeExtension.class);
        options.getFailOnBlockers().convention(false);
        options.getFailOnLegacy().convention(false);
        options.getInputConfiguration().convention("runtimeClasspath");
        project.getPluginManager().withPlugin("java", ignored -> options.getScanClasspath()
                .convention((Object) project.getConfigurations().getByName("runtimeClasspath")));
        project.getPluginManager().withPlugin("java", ignored -> options.getClosureClasspath()
                .convention((Object) project.files(project.getConfigurations().getByName("compileClasspath"),
                        project.getConfigurations().getByName("runtimeClasspath"))));
        project.getTasks().register("jakartaBridgeClosure", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("verification");
            task.setDescription("Check structural class presence for the explicit input and companion JARs");
            task.doLast(t -> ClosureCheck.run(t, options));
        });
        project.getTasks().register("jakartaBridgeScan", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("verification");
            task.setDescription("Scan resolved JAR dependencies without transformation or class loading");
            task.doLast(t -> scan(t, options));
        });
        // Capture lazy artifact collections during project configuration, not
        // Project/Configuration objects from the executing task. Merely obtaining
        // the collections does not resolve either production classpath.
        Map<String, ArtifactCollection> inputArtifacts = new HashMap<>();
        project.afterEvaluate(evaluated -> {
            for (String name : ResolvedInput.PRODUCTION) {
                var configuration = evaluated.getConfigurations().findByName(name);
                if (configuration != null && configuration.isCanBeResolved())
                    inputArtifacts.put(name, configuration.getIncoming().getArtifacts());
            }
        });
        project.getTasks().register("jakartaBridgeMigrate", task -> {
            task.notCompatibleWithConfigurationCache("JakartaBridge resolves explicit local artifacts at execution time");
            task.setGroup("jakarta bridge");
            task.setDescription("Migrate one explicitly selected input JAR after checking Jakarta linkage");
            task.doLast(t -> migrate(t, options, inputArtifacts));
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

    private static List<Path> targetJars(FileCollection collection) throws IOException {
        List<Path> paths = collection.getFiles().stream().map(file -> file.toPath().toAbsolutePath().normalize())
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
            var inputs = new ArrayList<ScanInventory.Input>();
            int excluded = 0;
            // FileCollection can include local files without Maven metadata. Use the
            // resolved classpath order and basename, never absolute cache directories.
            for (var file : options.getScanClasspath().getFiles()) {
                if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) { excluded++; continue; }
                if (inputs.size() >= 256) throw new IOException("JAR count limit exceeded");
                String id = String.format(Locale.ROOT, "jar:%03d:%s", inputs.size()+1, file.getName());
                inputs.add(new ScanInventory.Input(id, "scanClasspath", file.toPath()));
            }
            Path reportPath = options.getScanReport().isPresent() ? require(options.getScanReport(), "scanReport") : null;
            var summary = ScanInventory.scan(inputs, "scanClasspath", 0, excluded, reportPath, row -> {
                var report = row.report();
                String id = row.input().coordinate();
                if (report == null) {
                    task.getLogger().warn("{} incomplete: missing, linked or unreadable JAR", id);
                    return;
                }
                task.getLogger().lifecycle("{} sha256={} classes={} changedClasses={} eligible={}",
                        id, report.sha256(), report.classes(), report.changedClasses(), report.eligible());
                report.mappings().forEach(m -> task.getLogger().lifecycle("  mapping: {}", m));
                report.blockers().forEach(m -> task.getLogger().warn("  blocker: {}", m));
            });
            task.getLogger().lifecycle("JakartaBridge scan: {}", summary);
            if (summary.incomplete() != 0) throw new GradleException("JakartaBridge dependency scan incomplete");
            if (options.getFailOnLegacy().get() && summary.requiresReview())
                throw new GradleException("Legacy or unsupported dependencies require review");
            if (options.getFailOnBlockers().get() && summary.review() != 0)
                throw new GradleException("JakartaBridge found blocked archives");
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge dependency scan failed: " + failure.getMessage(), failure);
        }
    }

    private static void migrate(Task task, BridgeExtension options, Map<String, ArtifactCollection> inputArtifacts) {
        Path output = require(options.getOutputJar(), "outputJar");
        try (ResolvedInput selected = ResolvedInput.select(inputArtifacts, options)) {
            Path input = selected == null ? require(options.getInputJar(), "inputJar") : selected.snapshot();
            List<Path> targets = targetJars(options.getTargetClasspath());
            // Inputs and output must be JARs. Publishing to any existing file is forbidden by core.
            if (!input.toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !output.toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || !Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Expected input and output JARs");
            if (selected != null) selected.checkTargets(targets);
            if (output.getParent() == null) throw new IOException("Output directory required");
            Files.createDirectories(output.getParent());
            var result = new JakartaBridge().migrate(input, output, targets);
            if (selected != null) task.getLogger().lifecycle("Resolved input {} SHA-256 {} ({})",
                    selected.coordinate(), selected.sha256(), selected.configuration());
            task.getLogger().lifecycle("Migrated {} -> {} sha256={} (static Jakarta checks passed, behavioral compatibility unverified)",
                    selected == null ? input.getFileName() : selected.coordinate(), output.getFileName(), result.outputSha256());
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge migration refused: " + failure.getMessage(), failure);
        }
    }

    private static void verify(Task task, BridgeExtension options) {
        Path output = require(options.getOutputJar(), "outputJar");
        try {
            var report = new LinkageVerifier().verify(output, targetJars(options.getTargetClasspath()));
            report.missing().forEach(m -> task.getLogger().warn("  {}", m));
            if (!report.passed()) throw new GradleException("JakartaBridge static linkage checks failed");
            task.getLogger().lifecycle("Static Jakarta checks passed for {}; behavioral compatibility unverified", output.getFileName());
        } catch (IOException failure) {
            throw new GradleException("JakartaBridge verification refused: " + failure.getMessage(), failure);
        }
    }
}
