package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import java.io.File;
import java.io.IOException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;

/** Opt-in structural class-reference presence check; not member linkage or runtime approval. */
@Mojo(name = "closure", requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe = true)
public final class ClosureMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;
    @Parameter(property = "jakartaBridge.input", required = true)
    private File input;
    /** Optional exact resolved groupId:artifactId:type:classifier:version to omit for this view only. */
    @Parameter(property = "jakartaBridge.replaces")
    private String replaces;
    /** SHA-256 of the original resolved dependency being replaced, not the candidate. */
    @Parameter(property = "jakartaBridge.replacedSha256")
    private String replacedSha256;

    @Override public void execute() throws MojoExecutionException, MojoFailureException {
        try {
            var selection = ClosureClasspath.select(project, input.toPath(), replaces, replacedSha256);
            var result = StructuralClosure.inspect(selection.paths());
            selection.verifyReplacement(result);
            var log = getLog();
            if (selection.replacement() != null)
                log.info("Hypothetical replacement (graph unchanged): " + safe(selection.replacement().coordinate())
                        + " SHA-256 " + selection.replacement().sha256());
            for (var item : result.inputs())
                log.info("Archive #" + item.index() + " " + safe(selection.archives().get(item.index()-1).coordinate())
                        + " SHA-256 " + item.sha256() + " classes=" + item.classes());
            log.info("Structural closure Java " + result.javaFeature() + ": reference types=" + result.referenceTypes()
                    + ", resolved by archives=" + result.resolvedByArchives() + ", resolved by JDK=" + result.resolvedByJdk());
            for (var finding : result.missing()) {
                log.error("Missing structural class: " + safe(finding.type()));
                for (var owner : finding.referencedBy())
                    log.error("  Archive #" + owner.archive() + " " + safe(owner.owner()));
            }
            for (var duplicate : result.duplicates())
                log.error("Duplicate structural class: " + safe(duplicate.type()) + " archives=" + duplicate.archives()
                        + (duplicate.jdkModule() == null ? "" : " JDK module=" + safe(duplicate.jdkModule())));
            log.info("Structural class presence only; member linkage, migration eligibility and runtime behavior were not verified.");
            if (!result.passed()) throw new MojoFailureException("Structural closure failed: " + result.missing().size()
                    + " missing types, " + result.duplicates().size() + " duplicate definitions");
            log.info("Structural closure passed (not migration approval).");
        } catch (IOException | RuntimeException e) {
            throw new MojoExecutionException("Cannot complete structural closure: " + safe(String.valueOf(e.getMessage())), e);
        }
    }

    private static String safe(String value) {
        return value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
    }
}
