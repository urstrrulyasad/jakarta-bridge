package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;
import io.github.urstrrulyasad.jakartabridge.MigrationPlan;
import io.github.urstrrulyasad.jakartabridge.MavenPomReview;
import io.github.urstrrulyasad.jakartabridge.BundleInventory;
import io.github.urstrrulyasad.jakartabridge.MultiReleaseInventory;
import io.github.urstrrulyasad.jakartabridge.StructuralClosure;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.stream.Collectors;

/** Explicit local inputs only. Never resolve remote dependencies or execute customer classes. */
public final class Main {
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        boolean json = args.length > 0 && "--json".equals(args[args.length-1]);
        int n = args.length - (json ? 1 : 0);
        if (n < 2 || Arrays.stream(args, 0, n).anyMatch(String::isBlank))
            return usage(err);
        boolean compare = "compare-targets".equals(args[0]);
        if (!compare && Arrays.stream(args, 0, n).anyMatch(s -> s.startsWith("--")))
            return usage(err);
        if (compare && args[1].startsWith("--")) return usage(err);
        var bridge = new JakartaBridge();
        Path input;
        try {
            input = Path.of(args[1]);
            return switch (args[0]) {
                case "mr-inventory" -> {
                    if (n != 3 || (!args[2].equals("17") && !args[2].equals("21"))) yield usage(err);
                    var inventory = MultiReleaseInventory.inspect(input, Integer.parseInt(args[2]));
                    printMultiRelease(out, inventory, json);
                    yield 1;
                }
                case "bundle" -> {
                    if (n != 2) yield usage(err);
                    var inventory = BundleInventory.inspect(input);
                    if (json) out.print("{\"schemaVersion\":1,\"command\":\"bundle\",\"needsReview\":true,"
                            + "\"inputSha256\":" + quote(inventory.sha256()) + ",\"libraries\":[");
                    else out.println("Direct library inventory only; manual review required. " + inventory.sha256());
                    boolean first = true;
                    for (var library : inventory.libraries()) {
                        var report = library.report();
                        if (json) {
                            if (!first) out.print(",");
                            out.print("{\"entry\":" + quote(library.entry()) + ",\"sha256\":" + quote(report.sha256())
                                    + ",\"classes\":" + report.classes() + ",\"changedClasses\":" + report.changedClasses()
                                    + ",\"mappings\":" + array(report.mappings()) + ",\"blockers\":" + array(report.blockers()) + "}");
                        } else {
                            out.println(safe(library.entry()) + " " + report.sha256());
                            report.mappings().forEach(m -> out.println("  " + safe(m)));
                            report.blockers().forEach(b -> out.println("  BLOCKED: " + safe(b)));
                        }
                        first = false;
                    }
                    if (json) {
                        out.print("],\"duplicateClasses\":[");
                        first = true;
                        for (var duplicate : inventory.duplicateClasses().entrySet()) {
                            if (!first) out.print(",");
                            out.print("{\"entry\":" + quote(duplicate.getKey())
                                    + ",\"owners\":" + array(duplicate.getValue()) + "}");
                            first = false;
                        }
                        out.println("]}");
                    } else {
                        inventory.duplicateClasses().forEach((name, owners) ->
                                out.println("Duplicate class entry: " + safe(name) + " in "
                                        + owners.stream().map(Main::safe).collect(Collectors.joining(", "))));
                    }
                    yield 1;
                }
                case "plan" -> {
                    var plan = MigrationPlan.inspect(Arrays.stream(args, 1, n).map(Path::of).toList());
                    printPlan(out, plan, json);
                    yield plan.needsReview() ? 1 : 0;
                }
                case "pom-review" -> {
                    if (n != 2) yield usage(err);
                    var review = MavenPomReview.inspect(input);
                    printPomReview(out, review, json);
                    yield review.complete() ? 1 : 2;
                }
                case "scan" -> {
                    if (n != 2) yield usage(err);
                    var report = bridge.scan(input);
                    print(out, "scan", report, null, json);
                    yield report.eligible() ? 0 : 1;
                }
                case "transform" -> {
                    if (n != 3) yield usage(err);
                    Path output = Path.of(args[2]);
                    var report = bridge.transform(input, output);
                    print(out, "transform", report, JakartaBridge.sha256(output), json);
                    yield 0;
                }
                case "migrate" -> {
                    if (n < 3) yield usage(err);
                    var cp = Arrays.stream(args, 3, n).map(Path::of).toList();
                    var result = bridge.migrate(input, Path.of(args[2]), cp);
                    print(out, "migrate", result.report(), result.outputSha256(), json);
                    yield 0;
                }
                case "migrate-target-members" -> {
                    if (n < 5 || (!args[3].equals("17") && !args[3].equals("21"))) yield usage(err);
                    int targetJava = Integer.parseInt(args[3]);
                    var cp = Arrays.stream(args, 4, n).map(Path::of).toList();
                    var migration = bridge.migrateTargetMembers(input, Path.of(args[2]), cp, targetJava);
                    printMembers(out, migration.findings(), migration, targetJava, json);
                    yield migration.findings().passed() ? 0 : 1;
                }
                case "migrate-members" -> {
                    if (n < 4) yield usage(err);
                    var cp = Arrays.stream(args, 3, n).map(Path::of).toList();
                    var migration = bridge.migrateMembers(input, Path.of(args[2]), cp);
                    printMembers(out, migration.findings(), migration, 0, json);
                    yield migration.findings().passed() ? 0 : 1;
                }
                case "rollback" -> {
                    if (n != 6) yield usage(err);
                    var result = bridge.rollback(input, Path.of(args[2]), Path.of(args[3]), args[4], args[5]);
                    if (json) out.println("{\"schemaVersion\":1,\"command\":\"rollback\",\"restoredSha256\":\""
                            + result.restoredSha256() + "\"}");
                    else out.println("Recovered an unchanged copy of the original. SHA-256: " + result.restoredSha256());
                    yield 0;
                }
                case "compare-targets" -> {
                    if (n < 6 || !"--left".equals(args[2])) yield usage(err);
                    int split = -1;
                    boolean valid = true;
                    for (int i = 3; i < n; i++) {
                        if ("--right".equals(args[i]) && split < 0) split = i;
                        else if (args[i].startsWith("--")) { valid = false; break; }
                    }
                    if (!valid || split < 4 || split == n - 1) yield usage(err);
                    var left = Arrays.stream(args, 3, split).map(Path::of).toList();
                    var right = Arrays.stream(args, split + 1, n).map(Path::of).toList();
                    var result = TargetComparison.compare(input, left, right);
                    printComparison(out, result, json);
                    yield result.passed() ? 0 : 1;
                }
                case "closure" -> {
                    var paths = Arrays.stream(args, 1, n).map(Path::of).toList();
                    var result = StructuralClosure.inspect(paths);
                    printClosure(out, result, null, json);
                    yield result.passed() ? 0 : 1;
                }
                case "closure-factories" -> {
                    var paths = Arrays.stream(args, 1, n).map(Path::of).toList();
                    var result = StructuralClosure.inspectFactories(paths);
                    printClosure(out, result.structural(), result, json);
                    yield result.passed() ? 0 : 1;
                }
                case "verify-target-members" -> {
                    if (n < 4 || (!args[2].equals("17") && !args[2].equals("21"))) yield usage(err);
                    int targetJava = Integer.parseInt(args[2]);
                    var cp = Arrays.stream(args, 3, n).map(Path::of).toList();
                    var result = new LinkageVerifier().verifyTargetMembers(input, cp, targetJava);
                    printMembers(out, result, null, targetJava, json);
                    yield result.passed() ? 0 : 1;
                }
                case "verify-members" -> {
                    if (n < 3) yield usage(err);
                    var cp = Arrays.stream(args, 2, n).map(Path::of).toList();
                    var result = new LinkageVerifier().verifySelectedMembers(input, cp);
                    printMembers(out, result, null, 0, json);
                    yield result.passed() ? 0 : 1;
                }
                case "verify" -> {
                    var cp = Arrays.stream(args, 2, n).map(Path::of).toList();
                    var result = new LinkageVerifier().verify(input, cp);
                    if (json) out.println("{\"schemaVersion\":1,\"command\":\"verify\",\"linkagePassed\":"
                            + result.passed() + ",\"missing\":" + array(result.missing()) + "}");
                    else {
                        result.missing().forEach(m -> out.println(safe(m)));
                        out.println(result.passed() ? "Static Jakarta linkage checks passed (not behavioral certification)."
                                : "Static Jakarta linkage checks failed.");
                    }
                    yield result.passed() ? 0 : 1;
                }
                default -> usage(err);
            };
        } catch (JakartaBridge.TransformationBlocked failure) {
            if (json) out.println("{\"schemaVersion\":1,\"command\":" + quote(args[0])
                    + ",\"error\":\"transformation_blocked\",\"inputSha256\":" + quote(failure.inputSha256())
                    + ",\"eligible\":false,\"blockers\":" + array(failure.blockers()) + ",\"linkagePassed\":null}");
            else err.println("JakartaBridge: " + safe(failure.getMessage()));
            return 2;
        } catch (JakartaBridge.LinkageFailure failure) {
            if (json) out.println("{\"schemaVersion\":1,\"command\":\"migrate\",\"error\":\"linkage_failed\","
                    + "\"linkagePassed\":false,\"missing\":" + array(failure.missing()) + "}");
            else err.println("JakartaBridge: " + safe(failure.getMessage()));
            return 2;
        } catch (Exception e) {
            if (json) out.println("{\"schemaVersion\":1,\"error\":\"operation_failed\"}");
            else err.println("JakartaBridge: " + safe(String.valueOf(e.getMessage())));
            return 2;
        }
    }

    private static int usage(PrintStream err) {
        err.println("Usage: mr-inventory INPUT.jar 17|21 | bundle APP.jar | plan INPUT.jar [MORE.jar ...] | pom-review INPUT.jar | scan INPUT.jar | transform INPUT.jar OUTPUT.jar | migrate INPUT.jar OUTPUT.jar [TARGET-API.jar ...] | migrate-members INPUT.jar NEW.jar COMPANION.jar [MORE.jar ...] | migrate-target-members INPUT.jar NEW.jar 17|21 COMPANION.jar [MORE.jar ...] | rollback ORIGINAL.jar MIGRATED.jar NEW.jar INPUT_SHA256 OUTPUT_SHA256 | verify OUTPUT.jar [TARGET-API.jar ...] | verify-members OUTPUT.jar COMPANION.jar [MORE.jar ...] | verify-target-members OUTPUT.jar 17|21 COMPANION.jar [MORE.jar ...] | closure INPUT.jar [COMPANION.jar ...] | closure-factories INPUT.jar [COMPANION.jar ...] | compare-targets OUTPUT.jar --left API.jar [MORE.jar ...] --right API.jar [MORE.jar ...] (append --json for structured output)");
        return 2;
    }

    private static void printClosure(PrintStream out, StructuralClosure.Result result,
                                     StructuralClosure.FactoryResult factoryResult, boolean json) {
        boolean passed = factoryResult == null ? result.passed() : factoryResult.passed();
        if (!json) {
            out.println("Structural class-reference closure on Java " + result.javaFeature());
            for (var input : result.inputs())
                out.println("#" + input.index() + " " + input.sha256() + " (" + input.classes() + " classes)");
            out.println("Referenced types: " + result.referenceTypes() + "; supplied: " + result.resolvedByArchives()
                    + "; resolved JDK image: " + result.resolvedByJdk());
            for (var missing : result.missing()) {
                out.println("Missing class: " + safe(missing.type()));
                for (var origin : missing.referencedBy())
                    out.println("  referenced by #" + origin.archive() + " " + safe(origin.owner()));
            }
            for (var duplicate : result.duplicates())
                out.println("Duplicate class: " + safe(duplicate.type()) + " archives " + duplicate.archives()
                        + (duplicate.jdkModule() == null ? "" : " and JDK " + safe(duplicate.jdkModule())));
            out.println(result.passed() ? "All inspected structural class references have unique definitions."
                    : "Structural closure failed; missing or ambiguous class definitions.");
            if (factoryResult != null) {
                out.println("Recognized ActiveMQ factory descriptors: " + factoryResult.factories().size());
                for (var factory : factoryResult.factories())
                    out.println("  #" + factory.archive() + " " + safe(factory.descriptor()) + ": "
                            + safe(factory.implementation()) + " " + factory.status() + " providers " + factory.providerArchives());
                out.println(factoryResult.factoryPassed() ? "All inspected factory class names have unique supplied definitions."
                        : "Factory class presence check failed.");
                out.println("All advertised recognized factories are required in this mode, even optional plugins.");
            }
            out.println("Read-only classpath evidence; not member linkage, module accessibility or runtime certification.");
            return;
        }
        out.print("{\"schemaVersion\":1,\"command\":" + quote(factoryResult == null ? "closure" : "closure-factories")
                + ",\"javaFeature\":" + result.javaFeature()
                + ",\"closurePassed\":" + passed + ",\"linkagePassed\":null,\"inputs\":[");
        boolean first = true;
        for (var input : result.inputs()) {
            if (!first) out.print(",");
            out.print("{\"index\":" + input.index() + ",\"sha256\":" + quote(input.sha256())
                    + ",\"classes\":" + input.classes() + "}");
            first = false;
        }
        out.print("],\"referenceTypes\":" + result.referenceTypes() + ",\"resolvedByArchives\":"
                + result.resolvedByArchives() + ",\"resolvedByJdk\":" + result.resolvedByJdk() + ",\"missing\":[");
        first = true;
        for (var missing : result.missing()) {
            if (!first) out.print(",");
            out.print("{\"type\":" + quote(missing.type()) + ",\"referencedBy\":[");
            boolean firstOwner = true;
            for (var origin : missing.referencedBy()) {
                if (!firstOwner) out.print(",");
                out.print("{\"archive\":" + origin.archive() + ",\"owner\":" + quote(origin.owner()) + "}");
                firstOwner = false;
            }
            out.print("]}");
            first = false;
        }
        out.print("],\"duplicates\":[");
        first = true;
        for (var duplicate : result.duplicates()) {
            if (!first) out.print(",");
            out.print("{\"type\":" + quote(duplicate.type()) + ",\"archives\":" + duplicate.archives()
                    + ",\"jdkModule\":" + (duplicate.jdkModule() == null ? "null" : quote(duplicate.jdkModule())) + "}");
            first = false;
        }
        out.print("]");
        if (factoryResult != null) {
            out.print(",\"structuralPassed\":" + result.passed() + ",\"factoryPassed\":"
                    + factoryResult.factoryPassed() + ",\"factoryReferences\":[");
            first = true;
            for (var factory : factoryResult.factories()) {
                if (!first) out.print(",");
                out.print("{\"archive\":" + factory.archive() + ",\"descriptor\":" + quote(factory.descriptor())
                        + ",\"implementation\":" + quote(factory.implementation())
                        + ",\"providerArchives\":" + factory.providerArchives()
                        + ",\"status\":" + quote(factory.status()) + "}");
                first = false;
            }
            out.print("]");
        }
        out.println("}");
    }

    private static void printComparison(PrintStream out, TargetComparison.Result result, boolean json) {
        if (json) {
            out.println("{\"schemaVersion\":1,\"command\":\"compare-targets\",\"inputSha256\":" + quote(result.inputSha256())
                    + ",\"linkagePassed\":" + result.passed()
                    + ",\"left\":" + comparisonTarget(result.left())
                    + ",\"right\":" + comparisonTarget(result.right())
                    + ",\"onlyLeft\":" + array(result.onlyLeft())
                    + ",\"onlyRight\":" + array(result.onlyRight())
                    + ",\"common\":" + array(result.common()) + "}");
        } else {
            out.println("Input SHA-256: " + result.inputSha256());
            printComparisonTarget(out, "Left", result.left());
            printComparisonTarget(out, "Right", result.right());
            out.println("Only left:");
            result.onlyLeft().forEach(finding -> out.println("  " + safe(finding)));
            out.println("Only right:");
            result.onlyRight().forEach(finding -> out.println("  " + safe(finding)));
            out.println("Common:");
            result.common().forEach(finding -> out.println("  " + safe(finding)));
            out.println(result.passed() ? "Both targets passed static linkage checks (not behavioral certification)."
                    : "At least one target failed static linkage checks. No fallback or migration approval.");
        }
    }

    private static String comparisonTarget(TargetComparison.Target target) {
        return "{\"classpathSha256\":" + array(target.classpathSha256())
                + ",\"linkagePassed\":" + target.findings().passed()
                + ",\"missing\":" + array(target.findings().missing()) + "}";
    }

    private static void printComparisonTarget(PrintStream out, String name, TargetComparison.Target target) {
        out.println(name + " target: " + (target.findings().passed() ? "PASS" : "FAIL"));
        for (int i = 0; i < target.classpathSha256().size(); i++)
            out.println("  SHA-256 #" + (i + 1) + ": " + target.classpathSha256().get(i));
        target.findings().missing().forEach(finding -> out.println("  " + safe(finding)));
    }

    private static void printMembers(PrintStream out, LinkageVerifier.SelectedFindings result,
                                     JakartaBridge.MemberMigration migration, int targetJava, boolean json) {
        if (json) {
            String command = migration == null
                    ? (targetJava != 0 ? "verify-target-members" : "verify-members")
                    : (targetJava != 0 ? "migrate-target-members" : "migrate-members");
            String receipt = migration == null ? "" :
                    ",\"inputSha256\":" + quote(migration.report().sha256())
                    + ",\"classpathSha256\":" + array(migration.classpathSha256())
                    + (migration.outputSha256() == null ? "" : ",\"outputSha256\":" + quote(migration.outputSha256()));
            out.println("{\"schemaVersion\":1,\"command\":" + quote(command) + receipt
                    + (targetJava == 0 ? "" : ",\"targetJava\":" + targetJava)
                    + ",\"selectedMemberCheckPassed\":" + result.passed()
                    + ",\"selectedReferences\":" + result.selectedReferences()
                    + ",\"unselectedReferences\":" + result.unselectedReferences()
                    + ",\"scope\":\"direct public declarations on explicitly supplied non-platform, non-Jakarta owners\",\"missing\":"
                    + array(result.missing()) + "}");
            return;
        }
        if (targetJava != 0) out.println("Target Java: " + targetJava);
        if (migration != null) {
            out.println("Input SHA-256: " + migration.report().sha256());
            migration.classpathSha256().forEach(digest -> out.println("Classpath SHA-256: " + digest));
            out.println(migration.outputSha256() == null ? "No output published." : "Output SHA-256: " + migration.outputSha256());
        }
        result.missing().forEach(m -> out.println(safe(m)));
        out.printf("Selected distinct member references: %d; outside supplied companion scope: %d%n",
                result.selectedReferences(), result.unselectedReferences());
        out.println(result.passed() ? "Jakarta and selected companion direct declaration checks passed."
                : "Jakarta or selected companion direct declaration checks failed or are unknown.");
        out.println("Not full JVM linkage or behavioral verification.");
    }

    private static void print(PrintStream out, String command, JakartaBridge.Report r, String digest, boolean json) {
        boolean verified = "migrate".equals(command);
        if (json) {
            out.println("{\"schemaVersion\":1,\"command\":\"" + command + "\",\"inputSha256\":\"" + r.sha256()
                    + "\",\"classes\":" + r.classes() + ",\"changedClasses\":" + r.changedClasses()
                    + ",\"eligible\":" + r.eligible() + ",\"mappings\":" + array(r.mappings())
                    + ",\"blockers\":" + array(r.blockers())
                    + (digest == null ? "" : ",\"outputSha256\":\"" + digest + "\"")
                    + ",\"linkagePassed\":" + (verified ? "true" : "null") + "}");
            return;
        }
        out.printf("Input SHA-256: %s%nClasses: %d; migration candidates: %d%n", r.sha256(), r.classes(), r.changedClasses());
        r.mappings().forEach(m -> out.println(safe(m)));
        r.blockers().forEach(b -> out.println("BLOCKED: " + safe(b)));
        if (digest != null) out.println("Output SHA-256: " + digest);
        if (verified) out.println("Static linkage checks passed. Run application regression tests before use.");
        else out.println(r.eligible() ? "No known layout/resource blockers (verify and test before use)." : "Manual review required.");
    }

    private static void printMultiRelease(PrintStream out, MultiReleaseInventory inventory, boolean json) {
        var report = inventory.effectiveReport();
        if (json) {
            out.print("{\"schemaVersion\":1,\"command\":\"mr-inventory\",\"needsReview\":true,\"targetJava\":"
                    + inventory.targetJava() + ",\"multiRelease\":" + inventory.multiRelease()
                    + ",\"inputSha256\":" + quote(inventory.sha256()) + ",\"classes\":[");
            boolean first = true;
            for (var item : inventory.classes()) {
                if (!first) out.print(",");
                out.print("{\"entry\":" + quote(item.entry()) + ",\"source\":" + quote(item.source())
                        + ",\"version\":" + item.version() + ",\"major\":" + item.major()
                        + ",\"minor\":" + item.minor() + "}");
                first = false;
            }
            out.println("],\"changedClasses\":" + report.changedClasses()
                    + ",\"mappings\":" + array(report.mappings()) + ",\"blockers\":" + array(report.blockers())
                    + ",\"linkagePassed\":null}");
        } else {
            out.println("Java " + inventory.targetJava() + " effective JAR inventory (multi-release="
                    + inventory.multiRelease() + "); manual review required. " + inventory.sha256());
            inventory.classes().forEach(item -> out.println(safe(item.entry()) + " <- " + safe(item.source())
                    + " (version=" + item.version() + ", class version=" + item.major() + "." + item.minor() + ")"));
            report.mappings().forEach(mapping -> out.println("  " + safe(mapping)));
            report.blockers().forEach(blocker -> out.println("  BLOCKED: " + safe(blocker)));
            out.println("Read-only view; no migration approval, signature, runtime or linkage certification.");
        }
    }

    private static void printPomReview(PrintStream out, MavenPomReview review, boolean json) {
        if (!json) {
            out.println("Embedded Maven declarations (not resolved dependencies); manual review required. " + review.inputSha256());
            review.archiveBlockers().forEach(blocker -> out.println("  BLOCKED: " + safe(blocker)));
            if (review.descriptors().isEmpty()) out.println("No embedded Maven POM entries found.");
            for (var descriptor : review.descriptors()) {
                out.println(safe(descriptor.entry()) + " (inspected=" + descriptor.inspected() + ")");
                if (descriptor.issue() != null) out.println("  " + safe(descriptor.issue()));
                for (var row : descriptor.references()) {
                    out.println("  " + safe(row.kind()) + " " + safe(row.location()));
                    if (row.groupId() != null)
                        out.println("    " + safe(row.groupId()) + ":" + safe(row.artifactId())
                                + ":" + safe(row.declaredVersion()) + " [scope: " + safe(row.declaredScope()) + "]");
                    out.println("    " + safe(row.guidance()));
                }
            }
            out.println("No dependency resolution, archive changes, migration approval or runtime certification.");
            return;
        }
        out.print("{\"schemaVersion\":1,\"command\":\"pom-review\",\"needsReview\":true,\"complete\":"
                + review.complete() + ",\"inputSha256\":" + quote(review.inputSha256())
                + ",\"archiveBlockers\":" + array(review.archiveBlockers()) + ",\"descriptors\":[");
        boolean first = true;
        for (var descriptor : review.descriptors()) {
            if (!first) out.print(",");
            first = false;
            out.print("{\"entry\":" + quote(descriptor.entry()) + ",\"inspected\":" + descriptor.inspected()
                    + ",\"mappedLegacyText\":" + descriptor.mappedLegacyText()
                    + ",\"issue\":" + nullableQuote(descriptor.issue()) + ",\"references\":[");
            boolean firstRow = true;
            for (var row : descriptor.references()) {
                if (!firstRow) out.print(",");
                firstRow = false;
                out.print("{\"location\":" + quote(row.location()) + ",\"kind\":" + quote(row.kind())
                        + ",\"groupId\":" + nullableQuote(row.groupId()) + ",\"artifactId\":" + nullableQuote(row.artifactId())
                        + ",\"declaredVersion\":" + nullableQuote(row.declaredVersion())
                        + ",\"declaredScope\":" + nullableQuote(row.declaredScope())
                        + ",\"guidance\":" + quote(row.guidance()) + "}");
            }
            out.print("]}");
        }
        out.println("]}");
    }

    private static String nullableQuote(String value) { return value == null ? "null" : quote(value); }

    private static void printPlan(PrintStream out, MigrationPlan plan, boolean json) {
        if (!json) {
            for (var item : plan.artifacts()) {
                out.printf("#%d %s %s%n", item.index(), item.action(), item.report().sha256());
                item.report().mappings().forEach(m -> out.println("  " + safe(m)));
                item.report().blockers().forEach(b -> out.println("  BLOCKED: " + safe(b)));
            }
            plan.duplicateClasses().forEach((name, owners) ->
                    out.println("Duplicate: " + safe(name) + " in " + owners));
            out.println("Inventory only. Verify the migrated classpath and test before use.");
            return;
        }
        out.print("{\"schemaVersion\":1,\"command\":\"plan\",\"needsReview\":" + plan.needsReview()
                + ",\"artifacts\":[");
        for (var item : plan.artifacts()) {
            var report = item.report();
            if (item.index() > 1) out.print(",");
            out.print("{\"index\":" + item.index() + ",\"action\":\"" + item.action()
                    + "\",\"inputSha256\":\"" + report.sha256() + "\",\"classes\":" + report.classes()
                    + ",\"changedClasses\":" + report.changedClasses() + ",\"mappings\":" + array(report.mappings())
                    + ",\"blockers\":" + array(report.blockers()) + "}");
        }
        out.print("],\"duplicateClasses\":[");
        boolean first = true;
        for (var entry : plan.duplicateClasses().entrySet()) {
            if (!first) out.print(",");
            out.print("{\"entry\":" + quote(entry.getKey()) + ",\"inputs\":" + entry.getValue() + "}");
            first = false;
        }
        out.println("]}");
    }

    private static String safe(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
    }

    private static String array(Collection<String> values) {
        return values.stream().map(Main::quote).collect(Collectors.joining(",", "[", "]"));
    }

    // Keep reports valid even with a non-UTF-8 console and untrusted resource names.
    private static String quote(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') result.append('\\').append(c);
            else if (c < 32 || c > 126) result.append(String.format(Locale.ROOT,"\\u%04x",(int)c));
            else result.append(c);
        }
        return result.append('"').toString();
    }
}
