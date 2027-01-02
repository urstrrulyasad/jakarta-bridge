package io.github.urstrrulyasad.jakartabridge.gradle;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.file.RegularFileProperty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Independent opt-in structural presence check; no dependency configuration mutation. */
final class ClosureCheck {
    private static final int MAX_JARS = 256;

    private ClosureCheck() {}

    private record Replacement(Path path, String sha256) {}
    private record Selection(List<Path> paths, Replacement replacement) {
        Selection { paths = List.copyOf(paths); }

        void verifyReplacement(StructuralClosure.Result result) throws IOException {
            if (replacement == null) return;
            if (!replacement.sha256().equals(JakartaBridge.sha256(replacement.path())))
                throw new IOException("Replaced dependency changed during closure check");
            if (result.inputs().stream().anyMatch(input -> input.sha256().equals(replacement.sha256())))
                throw new IOException("Replaced dependency bytes remain in the inspected classpath");
        }
    }

    private static Path require(RegularFileProperty property, String name) throws IOException {
        if (!property.isPresent()) throw new IOException("Configure jakartaBridge." + name);
        return jar(property.get().getAsFile().toPath());
    }

    private static Path jar(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        if (!absolute.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")
                || !Files.isRegularFile(absolute, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected local regular JAR: " + safe(absolute.getFileName().toString()));
        return absolute.toRealPath();
    }

    private static Selection select(BridgeExtension options) throws IOException {
        Path input = require(options.getClosureInputJar(), "closureInputJar");
        boolean replacing = options.getClosureReplacesJar().isPresent();
        String expected = options.getClosureReplacedSha256().getOrNull();
        if (replacing != (expected != null) || (replacing && !expected.matches("[0-9a-fA-F]{64}")))
            throw new IOException("Specify both closureReplacesJar and the original closureReplacedSha256");

        var companions = options.getClosureClasspath().getFiles().stream()
                .map(file -> file.toPath().toAbsolutePath().normalize()).sorted().toList();
        // One extra pre-replacement path is allowed; core enforces the final aggregate limits.
        if (companions.size() + 1 - (replacing ? 1 : 0) > MAX_JARS)
            throw new IOException("Closure JAR count limit");

        Path replaced = replacing ? require(options.getClosureReplacesJar(), "closureReplacesJar") : null;
        var paths = new ArrayList<Path>();
        paths.add(input);
        Replacement replacement = null;
        for (Path companion : companions) {
            Path resolved = jar(companion);
            if (replacing && Files.isSameFile(replaced, resolved)) {
                if (replacement != null) throw new IOException("Multiple companion aliases identify the replacement");
                String sha256 = expected.toLowerCase(Locale.ROOT);
                if (Files.isSameFile(input, resolved) || !sha256.equals(JakartaBridge.sha256(resolved))
                        || sha256.equals(JakartaBridge.sha256(input)))
                    throw new IOException("Replacement must identify the exact original SHA-256 and distinct candidate bytes");
                replacement = new Replacement(resolved, sha256);
                continue;
            }
            // No digest- or realpath-based deduplication. Core refuses duplicates,
            // including an explicit input accidentally also provided as a companion.
            paths.add(resolved);
        }
        if (replacing && replacement == null)
            throw new IOException("closureReplacesJar is not exactly one resolved companion JAR");
        return new Selection(paths, replacement);
    }

    static void run(Task task, BridgeExtension options) {
        try {
            Selection selection = select(options);
            StructuralClosure.Result result = StructuralClosure.inspect(selection.paths());
            selection.verifyReplacement(result);
            var log = task.getLogger();
            if (selection.replacement() != null)
                log.lifecycle("Hypothetical replacement (graph unchanged): {} SHA-256 {}",
                        safe(selection.replacement().path().getFileName().toString()), selection.replacement().sha256());
            for (var item : result.inputs())
                log.lifecycle("Archive #{} {} SHA-256 {} classes={}", item.index(),
                        safe(selection.paths().get(item.index()-1).getFileName().toString()), item.sha256(), item.classes());
            log.lifecycle("Structural closure Java {}: reference types={}, resolved by archives={}, resolved by JDK={}",
                    result.javaFeature(), result.referenceTypes(), result.resolvedByArchives(), result.resolvedByJdk());
            for (var finding : result.missing()) {
                log.error("Missing structural class: {}", safe(finding.type()));
                for (var owner : finding.referencedBy())
                    log.error("  Archive #{} {}", owner.archive(), safe(owner.owner()));
            }
            for (var duplicate : result.duplicates())
                log.error("Duplicate structural class: {} archives={}{}", safe(duplicate.type()), duplicate.archives(),
                        duplicate.jdkModule() == null ? "" : " JDK module=" + safe(duplicate.jdkModule()));
            log.lifecycle("Structural class presence only; member linkage, migration eligibility and runtime behavior were not verified.");
            if (!result.passed()) throw new GradleException("Structural closure failed: " + result.missing().size()
                    + " missing types, " + result.duplicates().size() + " duplicate definitions");
            log.lifecycle("Structural closure passed (not migration approval).");
        } catch (IOException failure) {
            throw new GradleException("Cannot complete structural closure: " + safe(String.valueOf(failure.getMessage())), failure);
        }
    }

    private static String safe(String text) {
        return text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
    }
}
