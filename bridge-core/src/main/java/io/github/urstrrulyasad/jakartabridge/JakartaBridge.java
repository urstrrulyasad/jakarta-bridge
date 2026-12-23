package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;

/** Stateless build-time JAR scanner and transformer. Does not load input classes. */
public final class JakartaBridge {
    public record Report(String sha256, int classes, int changedClasses, Set<String> mappings,
                         List<String> blockers) {
        public Report { mappings = Collections.unmodifiableSet(new TreeSet<>(mappings)); blockers = List.copyOf(blockers); }
        public boolean eligible() { return blockers.isEmpty(); }
    }
    /** Result of a single validated migration operation. */
    public record MigrationResult(Report report, LinkageVerifier.Findings findings, String outputSha256) {}
    /**
     * Transform and statically validate in a private temporary directory, then publish only
     * if the checks succeed. This does not certify behavioral compatibility.
     */
    public MigrationResult migrate(Path input, Path output, List<Path> targetClasspath) throws IOException {
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Output already exists: " + output);
        Path absolute=output.toAbsolutePath().normalize(), parent=absolute.getParent();
        if (parent==null || !Files.isDirectory(parent)) throw new IOException("Output parent must exist");
        Path staging=Files.createTempDirectory(parent,".jakartabridge-");
        Path jar=staging.resolve("candidate.jar");
        try {
            Report report=transform(input,jar);
            var findings=new LinkageVerifier().verify(jar,List.copyOf(targetClasspath));
            if(!findings.passed()) throw new IOException("Static Jakarta linkage check failed: " + findings.missing());
            String checksum=sha256(jar);
            Files.move(jar,absolute);
            return new MigrationResult(report,findings,checksum);
        } finally {
            Files.deleteIfExists(jar);
            Files.deleteIfExists(staging);
        }
    }
    private record Result(Report report, List<Archive.Entry> entries) {}
    public Report scan(Path input) throws IOException { return process(input).report(); }

    /**
     * Writes a new JAR only. Never mutates the input or replaces any existing output.
     * Caller must have permission to modify/redistribute the original artifact.
     */
    public Report transform(Path input, Path output) throws IOException {
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Output already exists: " + output);
        Result result = process(input);
        if (!result.report.eligible()) throw new IOException("Transformation blocked: " + result.report.blockers);
        Path absolute = output.toAbsolutePath().normalize(), parent = absolute.getParent();
        if (parent == null || !Files.isDirectory(parent)) throw new IOException("Output parent must exist");
        Path temp = Files.createTempFile(parent, ".jakarta-bridge-", ".tmp");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
                for (Archive.Entry entry : result.entries) {
                    ZipEntry e = new ZipEntry(entry.name()); e.setTime(315532800000L);
                    zip.putNextEntry(e); zip.write(entry.data()); zip.closeEntry();
                }
            }
            // Move without REPLACE_EXISTING: fail if the destination appeared concurrently.
            Files.move(temp, absolute);
        } finally { Files.deleteIfExists(temp); }
        return result.report;
    }

    private Result process(Path input) throws IOException {
        String checksum = sha256(input);
        List<Archive.Entry> source = Archive.read(input), result = new ArrayList<>();
        if (!checksum.equals(sha256(input))) throw new IOException("Input changed during scan");
        Set<String> mappings = new TreeSet<>(), names = new HashSet<>(), blockers = new TreeSet<>();
        int classes = 0, changed = 0; long outputBytes=0;
        for (var entry : source) {
            String name = entry.name(), upper = name.toUpperCase(Locale.ROOT);
            byte[] data = entry.data();
            if (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") || upper.endsWith(".EC") || upper.startsWith("META-INF/SIG-")))
                blockers.add("Signed JAR: " + name);
            if (upper.equals("META-INF/MANIFEST.MF")) {
                try {
                    Manifest manifest = new Manifest(new ByteArrayInputStream(data));
                    if ("true".equalsIgnoreCase(manifest.getMainAttributes().getValue("Multi-Release")))
                        blockers.add("Multi-release JAR needs manual review");
                    var sections = new ArrayList<Attributes>(manifest.getEntries().values());
                    sections.add(manifest.getMainAttributes());
                    for (var attributes : sections)
                        for (Object key : attributes.keySet())
                            if (key.toString().toLowerCase(Locale.ROOT).contains("digest") ||
                                key.toString().equalsIgnoreCase("Signature-Version"))
                                blockers.add("Signed manifest");
                    for (var attributes : sections)
                        for (Object value : attributes.values())
                            if (NamespaceRules.containsLegacy(value.toString()))
                                blockers.add("Legacy reference in manifest");
                } catch (IOException e) { blockers.add("Malformed manifest"); }
            }
            if (upper.endsWith(".JAR") || upper.endsWith(".WAR") || upper.endsWith(".ZIP") ||
                upper.equals("META-INF/INDEX.LIST") || upper.startsWith("META-INF/VERSIONS/") ||
                name.equals("module-info.class") || upper.startsWith("BOOT-INF/") || upper.startsWith("WEB-INF/"))
                blockers.add("Unsupported archive layout: " + name);
            if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                classes++;
                try {
                    ClassReader reader = new ClassReader(data);
                    if (!name.equals(reader.getClassName() + ".class"))
                        blockers.add("Class path/name mismatch: " + name);
                    if (!NamespaceRules.internalName(reader.getClassName()).equals(reader.getClassName()))
                        blockers.add("Migration of API definitions is forbidden: " + name);
                    Set<String> local = new HashSet<>();
                    ClassWriter writer = new ClassWriter(0);
                    reader.accept(new ClassRemapper(writer, new Remapper(Opcodes.ASM9) {
                        @Override public String map(String internalName) {
                            String mapped = NamespaceRules.internalName(internalName);
                            if (!mapped.equals(internalName)) local.add(internalName + " -> " + mapped);
                            return mapped;
                        }
                        @Override public String mapPackageName(String n) { return map(n); }
                        @Override public Object mapValue(Object value) {
                            if (value instanceof String s && NamespaceRules.containsLegacy(s)) {
                                if (s.matches("javax[./][A-Za-z0-9_$./]+")) {
                                    String internal = s.replace('.', '/'), replacement = map(internal);
                                    return s.contains(".") ? replacement.replace('/', '.') : replacement;
                                }
                                blockers.add("Ambiguous reflective/string reference in " + reader.getClassName());
                            }
                            return super.mapValue(value);
                        }
                    }), 0);
                    if (!local.isEmpty()) { data = writer.toByteArray(); changed++; mappings.addAll(local); }
                } catch (RuntimeException e) { blockers.add("Invalid/unsupported class: " + name + " (" + e.getClass().getSimpleName() + ")"); }
            } else if (name.startsWith("META-INF/services/")) {
                String service = name.substring("META-INF/services/".length());
                if (!service.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")) {
                    blockers.add("Invalid service descriptor: " + name);
                } else {
                    String migrated = NamespaceRules.binaryName(service);
                    if (!service.equals(migrated)) mappings.add(service + " -> " + migrated);
                    name = "META-INF/services/" + migrated;
                    try {
                        String content = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString();
                        StringBuilder sb = new StringBuilder();
                        for (String line : content.split("\\R", -1)) {
                            String[] parts = line.split("#", 2);
                            String provider = parts[0].trim();
                            if (!provider.isEmpty() && (provider.length()>1024 || !provider.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")))
                                blockers.add("Invalid service provider in " + name);
                            String mapped = NamespaceRules.binaryName(provider);
                            if (!mapped.equals(provider)) mappings.add(provider + " -> " + mapped);
                            sb.append(mapped);
                            if (parts.length == 2) sb.append(" #").append(parts[1]);
                            sb.append('\n');
                        }
                        if (!service.equals(migrated) || NamespaceRules.containsLegacy(content))
                            data = sb.toString().getBytes(StandardCharsets.UTF_8);
                    } catch (java.nio.charset.CharacterCodingException ex) { blockers.add("Invalid UTF-8 service descriptor: " + name); }
                }
            } else if (hasLegacyResource(data)) {
                blockers.add("Unmapped resource reference: " + name);
            }
            Archive.validateName(name);
            if (!names.add(name)) blockers.add("Output entry collision: " + name);
            if (data.length > Archive.MAX_ENTRY || (outputBytes+=data.length)>Archive.MAX_TOTAL)
                throw new IOException("Transformed archive size limit exceeded");
            result.add(new Archive.Entry(name, data));
        }
        return new Result(new Report(checksum, classes, changed, mappings, new ArrayList<>(blockers)), result);
    }

    private static boolean hasLegacyResource(byte[] bytes) {
        String content=new String(bytes,StandardCharsets.ISO_8859_1);
        return NamespaceRules.containsLegacy(content) || content.contains("xmlns.jcp.org/xml/ns/javaee") ||
            content.contains("java.sun.com/xml/ns/javaee") || content.contains("java.sun.com/xml/ns/j2ee") ||
            content.contains("xmlns.jcp.org/xml/ns/persistence") || content.contains("java.sun.com/xml/ns/persistence");
    }

    public static String sha256(Path path) throws IOException {
        try {
            if (!Files.isRegularFile(path) || Files.size(path) > Archive.MAX_TOTAL)
                throw new IOException("Input file exceeds size limit or is not regular");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192]; int n; long total = 0;
                while ((n = in.read(buffer)) != -1) {
                    if ((total += n) > Archive.MAX_TOTAL) throw new IOException("Input size limit exceeded");
                    digest.update(buffer, 0, n);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
