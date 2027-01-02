import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.zip.*;

/** Development-only, generated inputs. Run in source mode with the locally built shaded CLI. */
public final class BridgeBenchmark {
    private static final int WARMUP = 3;
    private static final int SAMPLES = 20;

    private static void fixture(Path path, int count, boolean target) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path, StandardOpenOption.CREATE_NEW))) {
            for (int i = 0; i < count; i++) {
                var writer = new ClassWriter(0);
                String type = target ? "jakarta/servlet/ServletRequest" : "demo/Client" + i;
                writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | (target
                        ? Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE : Opcodes.ACC_SUPER),
                        type, null, "java/lang/Object", null);
                if (!target) writer.visitField(Opcodes.ACC_PUBLIC, "request",
                        "Ljavax/servlet/ServletRequest;", null, null).visitEnd();
                writer.visitEnd();
                ZipEntry entry = new ZipEntry(type + ".class");
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                zip.putNextEntry(entry);
                zip.write(writer.toByteArray());
                zip.closeEntry();
            }
        }
    }

    private static long micros(long[] samples, int percentile) {
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        return sorted[(percentile * sorted.length + 99) / 100 - 1] / 1_000;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Choose 10, 100 or 1000 classes");
        int count = Integer.parseInt(args[0]);
        if (!Set.of(10, 100, 1000).contains(count)) throw new IllegalArgumentException("Invalid size");
        var bridge = new JakartaBridge();
        Path root = Files.createTempDirectory("bridge-benchmark-");
        Path input = root.resolve("legacy.jar"), target = root.resolve("target.jar"), out = root.resolve("out.jar");
        try {
            fixture(input, count, false);
            fixture(target, 1, true);
            String inputHash = JakartaBridge.sha256(input), targetHash = JakartaBridge.sha256(target);
            String outputHash = null;
            long[] scan = new long[SAMPLES], migration = new long[SAMPLES];
            for (int i = -WARMUP; i < SAMPLES; i++) {
                long start = System.nanoTime();
                var report = bridge.scan(input);
                long scanned = System.nanoTime();
                var result = bridge.migrate(input, out, List.of(target));
                long migrated = System.nanoTime();
                if (i >= 0) {
                    scan[i] = scanned - start;
                    migration[i] = migrated - scanned;
                }
                if (outputHash == null) outputHash = result.outputSha256();
                if (!report.eligible() || report.classes() != count || report.changedClasses() != count
                        || !report.sha256().equals(inputHash) || !report.equals(result.report())
                        || !result.findings().passed() || !outputHash.equals(result.outputSha256())
                        || !outputHash.equals(JakartaBridge.sha256(out)) || outputHash.equals(inputHash))
                    throw new IOException("Invalid or inconsistent migration result");
                Files.delete(out);
            }
            try {
                bridge.migrate(input, out, List.of());
                throw new IOException("Missing target unexpectedly accepted");
            } catch (JakartaBridge.LinkageFailure expected) {
                if (!Files.notExists(out)) throw new IOException("Negative control created output");
            }
            if (!inputHash.equals(JakartaBridge.sha256(input)) || !targetHash.equals(JakartaBridge.sha256(target)))
                throw new IOException("Fixture changed");
            System.out.printf(Locale.ROOT,
                    "{\"schemaVersion\":1,\"jdk\":%d,\"maxHeapBytes\":%d,\"classes\":%d,\"inputBytes\":%d,"
                    + "\"warmup\":%d,\"samples\":%d,\"scanUs\":{\"p50\":%d,\"p95\":%d},"
                    + "\"migrateUs\":{\"p50\":%d,\"p95\":%d},\"outputSha256\":\"%s\"}%n",
                    Runtime.version().feature(), Runtime.getRuntime().maxMemory(), count, Files.size(input),
                    WARMUP, SAMPLES, micros(scan, 50), micros(scan, 95), micros(migration, 50),
                    micros(migration, 95), outputHash);
        } finally {
            for (Path path : List.of(out, target, input, root)) Files.deleteIfExists(path);
        }
    }
}
