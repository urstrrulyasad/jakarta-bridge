package io.github.urstrrulyasad.jakartabridge.cli;

import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import io.github.urstrrulyasad.jakartabridge.LinkageVerifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/** Read-only comparisons of two independent, explicit local target classpaths. */
final class TargetComparison {
    private static final int MAX_JARS = 256;
    private static final long MAX_TARGET_BYTES = 256L * 1024 * 1024;

    record Target(List<String> classpathSha256, LinkageVerifier.Findings findings) {
        Target { classpathSha256 = List.copyOf(classpathSha256); }
    }

    record Result(String inputSha256, Target left, Target right) {
        boolean passed() { return left.findings().passed() && right.findings().passed(); }
        Set<String> onlyLeft() { return difference(left.findings().missing(), right.findings().missing()); }
        Set<String> onlyRight() { return difference(right.findings().missing(), left.findings().missing()); }
        Set<String> common() {
            Set<String> shared = new TreeSet<>(left.findings().missing());
            shared.retainAll(right.findings().missing());
            return shared;
        }
        private static Set<String> difference(Set<String> a, Set<String> b) {
            Set<String> result = new TreeSet<>(a);
            result.removeAll(b);
            return result;
        }
    }

    private record Snapshot(Path path, String sha256) {
        static Snapshot read(Path file) throws IOException {
            Path resolved = file.toRealPath();
            String digest = JakartaBridge.sha256(resolved);
            // Validate that both named inputs are actual archives, even if the
            // verifier returns early because the migrated input is blocked.
            try (var ignored = new ZipFile(resolved.toFile())) { /* static inspection only */ }
            return new Snapshot(resolved, digest);
        }
        void requireUnchanged() throws IOException {
            if (!sha256.equals(JakartaBridge.sha256(path)))
                throw new IOException("Input or target archive changed during comparison");
        }
    }

    private TargetComparison() {}

    static Result compare(Path input, List<Path> left, List<Path> right) throws IOException {
        Snapshot source = Snapshot.read(input);
        List<Snapshot> leftFiles = snapshot(source, left);
        List<Snapshot> rightFiles = snapshot(source, right);
        Target leftResult = verify(source, leftFiles);
        source.requireUnchanged();
        Target rightResult = verify(source, rightFiles);
        source.requireUnchanged();
        for (Snapshot file : leftFiles) file.requireUnchanged();
        for (Snapshot file : rightFiles) file.requireUnchanged();
        return new Result(source.sha256(), leftResult, rightResult);
    }

    private static List<Snapshot> snapshot(Snapshot source, List<Path> paths) throws IOException {
        if (paths.isEmpty() || paths.size() > MAX_JARS)
            throw new IOException("Each target must have between 1 and 256 local JARs");
        List<Snapshot> result = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        Set<String> seenDigests = new HashSet<>();
        long total = 0;
        for (Path path : paths) {
            Path resolved = path.toRealPath();
            if (!Files.isRegularFile(resolved))
                throw new IOException("Target classpath contains a nonregular file");
            long size = Files.size(resolved);
            if (size > MAX_TARGET_BYTES - total)
                throw new IOException("Target classpath exceeds size limit");
            total += size;
            if (Files.isSameFile(source.path(), resolved) || !seen.add(resolved))
                throw new IOException("Target classpath contains the input or a duplicate archive");
            Snapshot file = Snapshot.read(resolved);
            if (source.sha256().equals(file.sha256()) || !seenDigests.add(file.sha256()))
                throw new IOException("Target classpath contains duplicate input bytes");
            result.add(file);
        }
        return List.copyOf(result);
    }

    private static Target verify(Snapshot source, List<Snapshot> files) throws IOException {
        LinkageVerifier.Findings findings = new LinkageVerifier().verify(
                source.path(), files.stream().map(Snapshot::path).toList());
        return new Target(files.stream().map(Snapshot::sha256).toList(), findings);
    }
}
