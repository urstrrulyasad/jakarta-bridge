package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Private, bounded copies for a single selected-member migration. */
final class MigrationSnapshots implements AutoCloseable {
    private record Snapshot(Path source, Path copy, String sha256) {}
    private final Path directory;
    private final List<Snapshot> files = new ArrayList<>();
    private long classpathBytes;

    MigrationSnapshots(Path parent) throws IOException {
        directory = Files.createTempDirectory(parent, ".jakartabridge-");
    }

    Path candidate() { return directory.resolve("candidate.jar"); }

    Path capture(Path source) throws IOException {
        requireRegular(source);
        long size = Files.size(source);
        if (!files.isEmpty() && (classpathBytes += size) > 256L * 1024 * 1024)
            throw new IOException("Selected classpath exceeds size limit");
        String digest = JakartaBridge.sha256(source);
        if (files.stream().anyMatch(file -> file.sha256().equals(digest)))
            throw new IOException("Duplicate input or companion bytes");
        Path copy = directory.resolve(files.size() + ".jar");
        files.add(new Snapshot(source, copy, digest));
        try (var in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
             var out = Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW)) {
            byte[] data = new byte[8192];
            long total = 0;
            for (int n; (n = in.read(data)) != -1;) {
                if ((total += n) > size) throw new IOException("Archive grew during snapshot");
                out.write(data, 0, n);
            }
            if (total != size) throw new IOException("Archive shrank during snapshot");
        }
        if (!digest.equals(JakartaBridge.sha256(copy)))
            throw new IOException("Archive changed during snapshot");
        return copy;
    }

    List<String> classpathSha256() {
        return files.stream().skip(1).map(Snapshot::sha256).toList();
    }

    private static void requireRegular(Path source) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("A regular, non-symlink JAR is required");
    }

    void requireUnchanged() throws IOException {
        for (Snapshot file : files) {
            requireRegular(file.source());
            if (!file.sha256().equals(JakartaBridge.sha256(file.source()))
                    || !file.sha256().equals(JakartaBridge.sha256(file.copy())))
                throw new IOException("Input or target changed during migration");
        }
    }

    @Override public void close() throws IOException {
        IOException error = null;
        List<Path> paths = new ArrayList<>();
        paths.add(candidate());
        for (Snapshot file : files) paths.add(file.copy());
        paths.add(directory);
        for (Path path : paths) {
            try { Files.deleteIfExists(path); }
            catch (IOException e) {
                if (error == null) error = e;
                else error.addSuppressed(e);
            }
        }
        if (error != null) throw error;
    }
}
