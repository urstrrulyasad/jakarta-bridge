package io.github.urstrrulyasad.jakartabridge.maven;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;
import java.io.*;

/** Reports candidate and blocked JARs in the resolved Maven dependency graph. */
@Mojo(name="scan", requiresDependencyResolution=ResolutionScope.TEST, threadSafe=true)
public final class ScanMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}", readonly=true, required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.failOnLegacy", defaultValue="false") private boolean failOnLegacy;
    /** Filter the resolved graph: all, production (not test), or runtime (compile and runtime). */
    @Parameter(property="jakartaBridge.scanScope", defaultValue="all") private String scanScope;
    /** Optional new JSON report. The parent directory must already exist. */
    @Parameter(property="jakartaBridge.scanReport") private File scanReport;

    @Override public void execute() throws MojoExecutionException, MojoFailureException {
        try {
            var summary = DependencyInventory.scan(project.getArtifacts(), scanScope,
                    scanReport == null ? null : scanReport.toPath(), getLog());
            getLog().info("JakartaBridge scan: " + summary);
            if (failOnLegacy && summary.requiresReview())
                throw new MojoFailureException("Legacy or unsupported dependencies require review");
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Cannot complete dependency inventory: " + e.getMessage(), e);
        }
    }
}
