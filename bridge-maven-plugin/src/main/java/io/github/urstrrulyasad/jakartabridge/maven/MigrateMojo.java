package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.File;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;

/** Create a new artifact only after verifying against the resolved application API classpath. */
@Mojo(name="migrate", requiresDependencyResolution=ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe=true)
public final class MigrateMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}", readonly=true, required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.input", required=true) private File input;
    @Parameter(property="jakartaBridge.output", required=true) private File output;

    @Override public void execute() throws MojoExecutionException {
        try {
            var cp = ResolvedClasspath.production(project, input.toPath());
            var result = new JakartaBridge().migrate(input.toPath(), output.toPath(), cp);
            getLog().info("Static linkage passed. Input SHA-256 " + result.report().sha256()
                    + "; output SHA-256 " + result.outputSha256());
        } catch (Exception e) {
            throw new MojoExecutionException("Migration failed; check input eligibility, target dependencies and output path", e);
        }
    }
}
