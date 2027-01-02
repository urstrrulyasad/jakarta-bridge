package io.github.urstrrulyasad.jakartabridge.gradle;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** Local inputs only; neither resolved artifacts nor dependency configurations are replaced. */
public interface BridgeExtension {
    ConfigurableFileCollection getScanClasspath();
    ConfigurableFileCollection getTargetClasspath();
    RegularFileProperty getInputJar();
    RegularFileProperty getOutputJar();
    RegularFileProperty getScanReport();
    /** Independent inputs for the explicit structural closure task. */
    RegularFileProperty getClosureInputJar();
    ConfigurableFileCollection getClosureClasspath();
    RegularFileProperty getClosureReplacesJar();
    Property<String> getClosureReplacedSha256();
    Property<Boolean> getFailOnLegacy();
    Property<Boolean> getFailOnBlockers();
}
