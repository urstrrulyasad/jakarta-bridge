package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

/**
 * Read-only JDK JarFile view of a local JAR for an explicit deployment feature
 * version. Does not authorize migration, load classes, validate signatures,
 * establish linkage or create a flattened/repacked archive.
 */
public record MultiReleaseInventory(String sha256, int targetJava, boolean multiRelease,
                                    List<SelectedClass> classes, JakartaBridge.Report effectiveReport) {
    private static final String VERSIONS = "META-INF/versions/";
    private static final long MAX_REPORT_CHARACTERS = 4L * 1024 * 1024;

    /** version=0 indicates a base entry; major=0 means no recognizable class header. */
    public record SelectedClass(String entry, String source, int version, int major, int minor) {}

    public MultiReleaseInventory {
        classes = List.copyOf(classes);
    }

    public static MultiReleaseInventory inspect(Path path, int targetJava) throws IOException {
        if (targetJava != 17 && targetJava != 21)
            throw new IOException("Target Java must be 17 or 21");
        if (!Files.isRegularFile(path) || Files.size(path) > Archive.MAX_TOTAL)
            throw new IOException("Not a regular JAR or compressed size limit exceeded");
        String digest = JakartaBridge.sha256(path);
        // Validate physical entries and CRCs under the same limits as ordinary
        // scanning. Only reuse these bounded bytes; never decompress again.
        var physical = new HashMap<String,Archive.Entry>();
        for (var item : Archive.read(path)) physical.put(item.name(), item);
        var effective = new TreeMap<String,Archive.Entry>();
        var classes = new ArrayList<SelectedClass>();
        var headerBlockers = new ArrayList<String>();
        long characters = MAX_REPORT_CHARACTERS;
        boolean multiRelease;
        // Explicit feature version rather than JarFile.runtimeVersion().
        // verify=false avoids pretending this inventory verifies signatures.
        try (var jar = new JarFile(path.toFile(), false, ZipFile.OPEN_READ,
                                  Runtime.Version.parse(Integer.toString(targetJava)))) {
            multiRelease = jar.isMultiRelease();
            // A forced/disabled Java property must not silently change the requested view.
            var manifest = jar.getManifest();
            boolean declared = manifest != null && "true".equalsIgnoreCase(
                    manifest.getMainAttributes().getValue("Multi-Release"));
            if (declared != multiRelease || (multiRelease && jar.getVersion().feature() != targetJava))
                throw new IOException("JDK multi-release settings conflict with explicit target");
            try (var entries = jar.versionedStream()) {
                for (var iterator = entries.iterator(); iterator.hasNext();) {
                    var item = iterator.next();
                    String name = item.getName();
                    if (item.isDirectory() || name.startsWith(VERSIONS)) continue;
                    Archive.validateName(name);
                    // Verify the JDK's effective lookup and map it back to the
                    // exact validated physical central-directory entry.
                    var selected = jar.getJarEntry(name);
                    if (selected == null || selected.isDirectory()) throw new IOException("Missing effective entry");
                    String source = selected.getRealName();
                    var bytes = physical.get(source);
                    if (bytes == null) throw new IOException("Effective entry missing validated bytes");
                    if (effective.putIfAbsent(name, new Archive.Entry(name, bytes.data())) != null)
                        throw new IOException("Duplicate effective entry");
                    if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                    int version = 0;
                    if (source.startsWith(VERSIONS)) {
                        int slash = source.indexOf('/', VERSIONS.length());
                        if (slash < 0) throw new IOException("Invalid effective versioned entry");
                        try { version = Integer.parseInt(source.substring(VERSIONS.length(), slash)); }
                        catch (NumberFormatException error) { throw new IOException("Invalid effective entry version", error); }
                        if (version > targetJava)
                            throw new IOException("Effective entry outside requested version");
                        // Some JDKs expose a version-8 entry despite the MR-JAR
                        // specification starting at 9. Report actual selection,
                        // but explicitly flag the non-conforming archive.
                        if (version < 9) headerBlockers.add("Nonstandard selected multi-release version: " + source);
                    }
                    byte[] data = bytes.data();
                    int major = data.length >= 8 && data[0] == (byte)0xca && data[1] == (byte)0xfe
                            && data[2] == (byte)0xba && data[3] == (byte)0xbe
                            ? (data[6] & 0xff) * 256 + (data[7] & 0xff) : 0;
                    int minor = major == 0 ? 0 : (data[4] & 0xff) * 256 + (data[5] & 0xff);
                    if (major < 45 || major > targetJava + 44 || (major >= 56 && minor != 0))
                        headerBlockers.add("Unsupported selected class file version for Java " + targetJava
                                + ": " + name + " (" + major + "." + minor + ")");
                    if ((characters -= name.length() + source.length()) < 0)
                        throw new IOException("Multi-release report exceeds limit");
                    classes.add(new SelectedClass(name, source, version, major, minor));
                }
            }
        }
        if (!digest.equals(JakartaBridge.sha256(path))) throw new IOException("JAR changed during inventory");
        classes.sort(Comparator.comparing(SelectedClass::entry));
        var report = new JakartaBridge().inspectEntries(digest, new ArrayList<>(effective.values()), null);
        var blockers = new TreeSet<>(report.blockers());
        blockers.add("Read-only effective inventory; original JAR requires separate migration approval");
        blockers.addAll(headerBlockers);
        for (String text : report.mappings()) characters -= text.length();
        for (String text : blockers) characters -= text.length();
        if (characters < 0) throw new IOException("Multi-release report exceeds limit");
        return new MultiReleaseInventory(digest, targetJava, multiRelease, classes,
                new JakartaBridge.Report(digest, report.classes(), report.changedClasses(),
                                         report.mappings(), new ArrayList<>(blockers)));
    }
}
