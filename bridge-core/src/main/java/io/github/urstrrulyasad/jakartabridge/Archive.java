package io.github.urstrrulyasad.jakartabridge;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Bounded, read-only input. No archive content is extracted or executed. */
final class Archive {
    static final long MAX_TOTAL = 128L * 1024 * 1024;
    static final int MAX_ENTRY = 16 * 1024 * 1024;
    static final int MAX_ENTRIES = 20_000;
    record Entry(String name, byte[] data) {}
    static List<Entry> read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > MAX_TOTAL)
            throw new IOException("Not a regular JAR or compressed size limit exceeded: " + path);
        List<Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long total = 0;
        try (ZipFile zip = new ZipFile(path.toFile())) {
            if (zip.size() > MAX_ENTRIES) throw new IOException("Archive entry limit exceeded");
            var enumeration = zip.entries();
            while (enumeration.hasMoreElements()) {
                var e = enumeration.nextElement();
                String n = e.getName();
                validateName(n);
                if (!seen.add(n)) throw new IOException("Duplicate entry: " + n);
                if (e.isDirectory()) {
                    if (e.getSize() != 0) throw new IOException("Directory has data: " + n);
                    continue;
                }
                if (e.getSize() > MAX_ENTRY || e.getSize() < 0 ||
                    (e.getSize() > 1024 * 1024 && e.getCompressedSize() > 0 && e.getSize() / e.getCompressedSize() > 250))
                    throw new IOException("Archive entry size/compression limit: " + n);
                byte[] data;
                try (InputStream in = zip.getInputStream(e)) {
                    data = in.readNBytes(MAX_ENTRY + 1);
                }
                CRC32 crc = new CRC32(); crc.update(data);
                if (data.length > MAX_ENTRY || data.length != e.getSize() || crc.getValue() != e.getCrc() ||
                    (total += data.length) > MAX_TOTAL)
                    throw new IOException("Archive size or integrity violation: " + n);
                entries.add(new Entry(n, data));
            }
        }
        return entries;
    }
    static void validateName(String name) throws IOException {
        if (name.isEmpty() || name.length() > 1024 || name.startsWith("/") || name.contains("\\") ||
            name.contains(":") || name.codePoints().anyMatch(Character::isISOControl))
            throw new IOException("Unsafe archive entry name");
        String stripped = name.endsWith("/") ? name.substring(0, name.length()-1) : name;
        for (String part : stripped.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw new IOException("Unsafe archive entry path: " + name);
    }
}
