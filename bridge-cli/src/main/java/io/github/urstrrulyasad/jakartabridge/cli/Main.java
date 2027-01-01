package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;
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
        if (n < 2 || Arrays.stream(args, 0, n).anyMatch(s -> s.isBlank() || s.startsWith("--")))
            return usage(err);
        var bridge = new JakartaBridge();
        Path input;
        try {
            input = Path.of(args[1]);
            return switch (args[0]) {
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
        err.println("Usage: scan INPUT.jar | transform INPUT.jar OUTPUT.jar | migrate INPUT.jar OUTPUT.jar [TARGET-API.jar ...] | verify OUTPUT.jar [TARGET-API.jar ...] (append --json for structured output)");
        return 2;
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
