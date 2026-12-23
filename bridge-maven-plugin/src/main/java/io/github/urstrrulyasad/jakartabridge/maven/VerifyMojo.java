package io.github.urstrrulyasad.jakartabridge.maven;
import io.github.urstrrulyasad.jakartabridge.*;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;
import java.io.File;
import java.nio.file.Path;
import java.util.*;
/** Verify Jakarta references using resolved dependency JARs and the running JDK. */
@Mojo(name="verify", requiresDependencyResolution=ResolutionScope.TEST, threadSafe=true)
public final class VerifyMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}",readonly=true,required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.input",required=true) private File input;
    public void execute() throws MojoExecutionException, MojoFailureException {
        try {
            var cp=new ArrayList<Path>();
            for(var a:project.getArtifacts()) if(a.getFile()!=null && a.getFile().isFile() && a.getFile().getName().endsWith(".jar")
                && !java.nio.file.Files.isSameFile(input.toPath(),a.getFile().toPath())) cp.add(a.getFile().toPath());
            var r=new LinkageVerifier().verify(input.toPath(), cp);
            r.missing().forEach(x -> getLog().error(x));
            if(!r.passed()) throw new MojoFailureException("Static Jakarta linkage check failed");
        } catch(MojoFailureException e) { throw e; }
        catch(Exception e) { throw new MojoExecutionException("Verification failed",e); }
    }
}
