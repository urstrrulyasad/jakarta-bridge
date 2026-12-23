package io.github.urstrrulyasad.jakartabridge.maven;
import io.github.urstrrulyasad.jakartabridge.*;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import java.io.File;
/** Explicit, non-destructive transformation. The original dependency graph is not modified. */
@Mojo(name="transform", threadSafe=true, requiresProject=false)
public final class TransformMojo extends AbstractMojo {
    @Parameter(property="jakartaBridge.input", required=true) private File input;
    @Parameter(property="jakartaBridge.output", required=true) private File output;
    public void execute() throws MojoExecutionException {
        try {
            var r=new JakartaBridge().transform(input.toPath(),output.toPath());
            getLog().info("Transformed " + r.changedClasses() + " classes; input SHA-256 " + r.sha256());
            getLog().info("Output SHA-256 " + JakartaBridge.sha256(output.toPath()));
        } catch(Exception e) { throw new MojoExecutionException("Transformation rejected",e); }
    }
}
