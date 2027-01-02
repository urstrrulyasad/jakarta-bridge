# Jakarta callback checks

Frameworks can call a library even when the calling code is not in its JAR.
For example, a servlet container invokes a filter's lifecycle methods. Simply
checking the library's own method calls cannot detect an abstract
method added to the target API that the migrated library does not implement.

Build the development sources and use the target application's resolved API
JARs. The published 0.1.0 preview does not contain this check.

    java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar migrate legacy-filter.jar candidate.jar jakarta.servlet-api.jar --json

The verifier inspects concrete implementations of Jakarta supertypes, their
in-archive descendants, and relevant service providers. It matches public
instance methods by name and exact JVM descriptor, including inherited class
implementations. The most specific interface declarations decide whether a
unique default implementation remains. An abstract redeclaration can mask an
older default. An interface callback requires a concrete public instance
method or a unique applicable default.

For public or protected abstract methods on a Jakarta superclass, the
nearest non-private class declaration must supply a concrete instance
method with sufficient visibility. A default interface method cannot fill
a missing abstract superclass method. Abstract adapters can defer the
contract to concrete subclasses.

For example, a Servlet 3.0 ServletInputStream subclass implementing only
read() can be renamed successfully but fail with AbstractMethodError when
a Jakarta container calls isReady(). The verified migration now reports
the missing isReady(), isFinished() and setReadListener(...) methods before
publishing. Implement the target contract and test asynchronous behavior;
the bridge never generates placeholder methods.

For a synthetic target interface with an added method, a failed migration
returns exit code 2 and a report like:

    {"schemaVersion":1,"command":"migrate","error":"linkage_failed","linkagePassed":false,"missing":["Unresolved Jakarta callback: app/Handler -> jakarta/servlet/Callback.onEvent()V"]}

No candidate is written. The Java API throws JakartaBridge.LinkageFailure,
a subtype of IOException. Call missing() on it to obtain the same list. The
standalone verify command retains exit 1 for a completed negative check.
Review class and method names before sharing reports.

If a callback is unresolved, first supply the complete target API and relevant
parent classes. If the descriptor has changed or the target contract added a
method, update and recompile the implementation or select a compatible library.
The tool does not synthesize a default body or guess what the framework expects.

## Scope

This check is conservative. It covers public instance contracts declared in
Jakarta interfaces reachable through the inspected hierarchy. It does not
discover every external subclass, model arbitrary framework reflection, check
package-private or non-Jakarta superclass contracts, or certify runtime behavior. Missing parent
dependencies may leave an implementation unresolved. A hierarchy is limited
to 128 types per implementation and the check uses a bounded inspection budget.

The integration fixture compiles a filter against javax.servlet, migrates it,
then calls init, doFilter and destroy through the actual Jakarta Servlet
interface using synthetic requests. This test loads only the known fixture;
the verifier does not instantiate application code. Run the Maven reactor
with a supported JDK and the desired Spring Boot BOM version, for example:

    mvn -B -ntp clean verify -Dspring-boot.version=4.2.1

## Distinguish an input blocker from failed linkage

When the input scan completes but refuses transformation, both transform
and migrate return exit 2. With --json the error is transformation_blocked.
The report includes command, inputSha256, eligible=false and the same
blockers that scan found. linkagePassed is null because no linkage check
ran. There is no output digest. The Java exception is
JakartaBridge.TransformationBlocked (an IOException); use inputSha256()
and blockers() to inspect the original scan without reopening the input.

For example, a signature marker calls for manual artifact review, not a
different target classpath. Do not remove signatures to force a conversion.
Review archive entry names before sharing a report. Generic I/O failures
continue to return operation_failed without system paths or exception text.

## Multi-release target libraries

The verifier reads target dependencies using the [JDK JarFile runtime
view](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/jar/JarFile.html).
This matters when an API or superclass has a different implementation under
META-INF/versions. An eligible versioned class can supply a default method
or make it unavailable. A plain ZIP lookup would always check the base class.

Run verification separately under **each deployment JDK** using its resolved
libraries and matching multi-release settings. A Java 17 pass does not cover
Java 21. This does not change the rule for the library being transformed:
multi-release migration inputs are still blocked. The verifier does not follow
manifest Class-Path entries or load application classes. Supply the target
classpath explicitly. A successful check is not a publisher trust decision.

## Class file compatibility

Use **verify** or **migrate** on the actual deployment Java version.
An application compiled for Java 17 can still depend on a target API built
for Java 21. Conversely, a Java 21 implementation can use an older API.
In both cases Java 17 may fail at class loading even if all methods match.

Verification checks each migrated class and each dependency class it reads
against the [JVM class file version rules](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.1).
For instance, a finding containing "65.0, verification Java 17" means the
selected class requires a newer JVM. Choose a compatible artifact or recompile
the affected source for the target release. Preview classes are refused even
when the verifier was started with preview features enabled. The tool does not
rewrite version headers, examine every unused class in a dependency, check all
Java SE API availability, or guarantee future runtime compatibility.
