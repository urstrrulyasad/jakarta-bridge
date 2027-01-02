package io.github.urstrrulyasad.jakartabridge.maven;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.io.File;
import java.io.IOException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;

/** Create a new artifact only after verifying against the resolved application API classpath. */
@Mojo(name="migrate", requiresDependencyResolution=ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe=true)
public final class MigrateMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}", readonly=true, required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.input") private File input;
    @Parameter(property="jakartaBridge.inputCoordinate") private String inputCoordinate;
    @Parameter(property="jakartaBridge.inputSha256") private String inputSha256;
    @Parameter(property="jakartaBridge.output", required=true) private File output;

    @Override public void execute() throws MojoExecutionException {
        try (var selected = ResolvedMigrationInput.select(project, input == null ? null : input.toPath(),
                inputCoordinate, inputSha256)) {
            if (selected == null && input == null)
                throw new IOException("Configure jakartaBridge.input or exact jakartaBridge.inputCoordinate and jakartaBridge.inputSha256");
            var cp = selected == null ? ResolvedClasspath.production(project, input.toPath()) : selected.targets();
            var result = new JakartaBridge().migrate(selected == null ? input.toPath() : selected.snapshot(), output.toPath(), cp);
            if (selected != null) getLog().info("Resolved input " + selected.coordinate() + " SHA-256 "
                    + selected.sha256() + " (" + selected.scope() + "; dependency graph unchanged)");
            getLog().info("Static linkage passed. Input SHA-256 " + result.report().sha256()
                    + "; output SHA-256 " + result.outputSha256());
        } catch (Exception e) {
            throw new MojoExecutionException("Migration failed; check input eligibility, target dependencies and output path", e);
        }
    }
}
