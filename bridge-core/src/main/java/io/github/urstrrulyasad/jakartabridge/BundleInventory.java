package io.github.urstrrulyasad.jakartabridge;

import java.io.*;
import java.nio.file.Path;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/**
 * Read-only triage for the direct libraries of a Boot JAR or WAR. Local ZIP
 * entries are advisory only; neither the bundle nor its children are approved
 * for transformation by this inventory. No class loading or disk extraction.
 */
public record BundleInventory(String sha256, List<Library> libraries, Map<String,List<String>> duplicateClasses) {
    private static final Set<String> DIRECTORIES = Set.of("BOOT-INF/lib/", "WEB-INF/lib/", "WEB-INF/lib-provided/");

    public record Library(String entry, JakartaBridge.Report report) {}
    public BundleInventory {
        libraries = List.copyOf(libraries);
        var sorted = new TreeMap<String,List<String>>();
        duplicateClasses.forEach((name, owners) -> sorted.put(name, owners.stream().sorted().toList()));
        duplicateClasses = Collections.unmodifiableMap(sorted);
    }

    /** Compatibility constructor for manually supplied libraries; no scan-derived duplicate findings. */
    public BundleInventory(String sha256, List<Library> libraries) {
        this(sha256, libraries, Map.of());
    }

    public static BundleInventory inspect(Path path) throws IOException {
        String input = JakartaBridge.sha256(path);
        var entries = Archive.read(path);
        if (!input.equals(JakartaBridge.sha256(path))) throw new IOException("Bundle changed during read");
        var budget = new Budget();
        var libraries = new ArrayList<Library>();
        var bridge = new JakartaBridge();
        var owners = new TreeMap<String,List<String>>();
        for (var entry : entries) {
            String name = entry.name();
            if (!name.endsWith(".jar") || !DIRECTORIES.contains(name.substring(0, name.lastIndexOf('/') + 1)))
                continue;
            if (libraries.size() >= 256) throw new IOException("Bundle library count exceeded");
            var classes = new ArrayList<String>();
            var report = bridge.inspectEntries(digest(entry.data()), read(entry.data(), budget), classes);
            budget.detail(name);
            // Account for every association, not just duplicates discovered later.
            // The shared nested-entry limit also bounds the total number of associations.
            for (String classEntry : classes) {
                budget.detail(classEntry);
                budget.detail(name);
                owners.computeIfAbsent(classEntry, key -> new ArrayList<>()).add(name);
            }
            for (String value : report.mappings()) budget.detail(value);
            for (String value : report.blockers()) budget.detail(value);
            libraries.add(new Library(name, report));
        }
        if (libraries.isEmpty()) throw new IOException("No supported direct libraries");
        owners.values().removeIf(list -> list.size() < 2);
        return new BundleInventory(input, libraries, owners);
    }

    private static final class Budget {
        long remaining = Archive.MAX_TOTAL;
        int entries = Archive.MAX_ENTRIES;
        long characters = 4L * 1024 * 1024;
        void detail(String value) throws IOException {
            if ((characters -= value.length()) < 0) throw new IOException("Bundle report exceeds limit");
        }
    }

    private static List<Archive.Entry> read(byte[] bytes, Budget budget) throws IOException {
        var entries = new ArrayList<Archive.Entry>();
        var names = new HashSet<String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                if (--budget.entries < 0) throw new IOException("Nested entry count exceeded");
                String name = entry.getName();
                Archive.validateName(name);
                if (!names.add(name)) throw new IOException("Duplicate nested entry");
                // Read to EOF for the local CRC/data descriptor, but stop at the
                // smaller of the per-entry and shared decompression limits.
                int limit = entry.isDirectory() ? 0 : (int) Math.min(Archive.MAX_ENTRY, budget.remaining);
                byte[] data = zip.readNBytes(limit + 1);
                if (data.length > limit || data.length != entry.getSize() ||
                        (data.length > 1024 * 1024 && (entry.getCompressedSize() <= 0 ||
                                data.length / entry.getCompressedSize() > 250)))
                    throw new IOException("Nested entry size or compression limit exceeded");
                budget.remaining -= data.length;
                if (!entry.isDirectory()) entries.add(new Archive.Entry(name, data));
            }
        }
        if (entries.isEmpty()) throw new IOException("Empty or unreadable nested JAR");
        return entries;
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
