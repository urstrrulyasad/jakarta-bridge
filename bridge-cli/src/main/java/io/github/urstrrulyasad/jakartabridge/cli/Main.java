package io.github.urstrrulyasad.jakartabridge.cli;
import io.github.urstrrulyasad.jakartabridge.*;
import java.nio.file.Path;
import java.util.*;
public final class Main {
    public static void main(String[] args) {
        try { System.exit(run(args)); }
        catch (Exception e) { System.err.println("JakartaBridge: " + e.getMessage()); System.exit(2); }
    }
    static int run(String[] args) throws Exception {
        var bridge = new JakartaBridge();
        if (args.length < 2) return usage();
        // Explicit inputs only; no automatic downloads or execution of transformed libraries.
        return switch (args[0]) {
            case "scan" -> {
                if (args.length != 2) yield usage();
                var report = bridge.scan(Path.of(args[1])); print(report);
                yield report.eligible() ? 0 : 1;
            }
            case "transform" -> {
                if (args.length != 3) yield usage();
                print(bridge.transform(Path.of(args[1]), Path.of(args[2])));
                System.out.println("Output SHA-256: " + JakartaBridge.sha256(Path.of(args[2]))); yield 0;
            }
            case "verify" -> {
                var cp = Arrays.stream(args).skip(2).map(Path::of).toList();
                var findings = new LinkageVerifier().verify(Path.of(args[1]), cp);
                findings.missing().forEach(System.out::println);
                System.out.println(findings.passed() ? "Static Jakarta linkage checks passed (not behavioral certification)." : "Static Jakarta linkage checks failed.");
                yield findings.passed() ? 0 : 1;
            }
            default -> usage();
        };
    }
    private static int usage() { System.err.println("Usage: scan INPUT.jar | transform INPUT.jar OUTPUT.jar | verify OUTPUT.jar [TARGET-API.jar ...]"); return 2; }
    private static void print(JakartaBridge.Report r) {
        System.out.printf("Input SHA-256: %s%nClasses: %d; migration candidates: %d%n",r.sha256(),r.classes(),r.changedClasses());
        r.mappings().forEach(System.out::println); r.blockers().forEach(b -> System.out.println("BLOCKED: " + b));
        System.out.println(r.eligible() ? "No known layout/resource blockers (verify and test before use)." : "Manual review required.");
    }
}
