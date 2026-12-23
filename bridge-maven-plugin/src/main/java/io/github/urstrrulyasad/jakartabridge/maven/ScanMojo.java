package io.github.urstrrulyasad.jakartabridge.maven;
import io.github.urstrrulyasad.jakartabridge.*;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.*;
import org.apache.maven.project.MavenProject;
import java.io.*;
import java.nio.file.*;
/** Reports candidate and blocked JARs in the resolved Maven dependency graph. */
@Mojo(name="scan", requiresDependencyResolution=ResolutionScope.TEST, threadSafe=true)
public final class ScanMojo extends AbstractMojo {
    @Parameter(defaultValue="${project}", readonly=true, required=true) private MavenProject project;
    @Parameter(property="jakartaBridge.failOnLegacy", defaultValue="false") private boolean failOnLegacy;
    public void execute() throws MojoExecutionException, MojoFailureException {
        boolean flagged=false;
        for (var artifact : project.getArtifacts()) {
            File file=artifact.getFile();
            if (file==null || !file.isFile() || !file.getName().endsWith(".jar")) continue;
            try {
                var report=new JakartaBridge().scan(file.toPath());
                if (!report.mappings().isEmpty() || !report.eligible()) {
                    flagged=true;
                    getLog().info(artifact + " candidates=" + report.changedClasses() + " blockers=" + report.blockers());
                    report.mappings().forEach(m -> getLog().info("  " + m));
                }
            } catch(IOException|RuntimeException e) {
                flagged=true; getLog().warn(artifact + ": scan could not complete: " + e.getMessage());
            }
        }
        if (flagged && failOnLegacy) throw new MojoFailureException("Legacy or unsupported dependencies require review");
    }
}
