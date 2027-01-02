package io.github.urstrrulyasad.jakartabridge.maven;
import io.github.urstrrulyasad.jakartabridge.*;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;
import java.io.File;
/** Verify Jakarta references using resolved compile/runtime dependency JARs (including provided APIs) and the running JDK. */
@Mojo(name="verify", requiresDependencyResolution=ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe=true)
public final class VerifyMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}",readonly=true,required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.input",required=true) private File input;
    public void execute() throws MojoExecutionException, MojoFailureException {
        try {
            var cp = ResolvedClasspath.production(project, input.toPath());
            var r=new LinkageVerifier().verify(input.toPath(), cp);
            r.missing().forEach(x -> getLog().error(x));
            if(!r.passed()) throw new MojoFailureException("Static Jakarta linkage check failed");
        } catch(MojoFailureException e) { throw e; }
        catch(Exception e) { throw new MojoExecutionException("Verification failed",e); }
    }
}
