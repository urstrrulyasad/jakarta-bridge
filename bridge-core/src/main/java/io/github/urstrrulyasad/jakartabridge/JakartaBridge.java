package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.time.LocalDateTime;
import java.util.jar.*;
import java.util.zip.*;

/** Stateless build-time JAR scanner and transformer. Does not load input classes. */
public final class JakartaBridge {
    public record Report(String sha256, int classes, int changedClasses, Set<String> mappings,
                         List<String> blockers) {
        public Report { mappings = Collections.unmodifiableSet(new TreeSet<>(mappings)); blockers = List.copyOf(blockers); }
        public boolean eligible() { return blockers.isEmpty(); }
    }
    /** The input scan completed, but its blockers prevented transformation and linkage checks. */
    public static final class TransformationBlocked extends IOException {
        private final String inputSha256;
        private final List<String> blockers;

        private TransformationBlocked(Report report) {
            super("Transformation blocked: " + report.blockers());
            inputSha256 = report.sha256();
            blockers = List.copyOf(report.blockers());
        }

        public String inputSha256() { return inputSha256; }
        public List<String> blockers() { return blockers; }
    }

    /** A completed static check refused migration. No output has been published. */
    public static final class LinkageFailure extends IOException {
        private final List<String> missing;
        private LinkageFailure(LinkageVerifier.Findings findings) {
            super("Static Jakarta linkage check failed: " + findings.missing());
            missing = List.copyOf(findings.missing());
        }
        public List<String> missing() { return missing; }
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
            if (!findings.passed()) throw new LinkageFailure(findings);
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
        if (!result.report.eligible()) throw new TransformationBlocked(result.report);
        Path absolute = output.toAbsolutePath().normalize(), parent = absolute.getParent();
        if (parent == null || !Files.isDirectory(parent)) throw new IOException("Output parent must exist");
        Path temp = Files.createTempFile(parent, ".jakarta-bridge-", ".tmp");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
                for (Archive.Entry entry : result.entries) {
                    ZipEntry e = new ZipEntry(entry.name()); e.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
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
                    ClassVisitor output = new ClassVisitor(Opcodes.ASM9, writer) {
                        private final Set<String> methods = new HashSet<>(), fields = new HashSet<>();
                        @Override public MethodVisitor visitMethod(int a, String n, String d, String sig, String[] ex) {
                            if (!methods.add(n + "\0" + d))
                                blockers.add("Output method collision in " + reader.getClassName() + ": " + n + d);
                            return super.visitMethod(a, n, d, sig, ex);
                        }
                        @Override public FieldVisitor visitField(int a, String n, String d, String sig, Object value) {
                            if (!fields.add(n + "\0" + d))
                                blockers.add("Output field collision in " + reader.getClassName() + ": " + n + d);
                            return super.visitField(a, n, d, sig, value);
                        }
                        @Override public void visit(int v, int a, String n, String sig, String base, String[] interfaces) {
                            if (interfaces != null && new HashSet<>(Arrays.asList(interfaces)).size() != interfaces.length)
                                blockers.add("Output interface collision in " + n);
                            super.visit(v, a, n, sig, base, interfaces);
                        }
                    };
                    reader.accept(new ClassRemapper(output, new Remapper(Opcodes.ASM9) {
                        @Override public String map(String internalName) {
                            String mapped = NamespaceRules.internalName(internalName);
                            if (!mapped.equals(internalName)) local.add(internalName + " -> " + mapped);
                            return mapped;
                        }
                        @Override public String mapPackageName(String n) { return map(n); }
                        @Override public Object mapValue(Object value) {
                            if (value instanceof String s && NamespaceRules.containsLegacy(s)) {
                                String internal = NamespaceRules.reflectiveType(s);
                                if (internal != null && !map(internal).equals(internal))
                                    return s.replaceFirst("javax", "jakarta");
                                blockers.add("Ambiguous reflective/string reference in " + reader.getClassName());
                            }
                            return super.mapValue(value);
                        }
                    }), 0);
                    if (!local.isEmpty()) { data = writer.toByteArray(); changed++; mappings.addAll(local); }
                } catch (RuntimeException e) { blockers.add("Invalid/unsupported class: " + name + " (" + e.getClass().getSimpleName() + ")"); }
            } else if (name.startsWith(ServiceDescriptor.PREFIX)) {
                String service = name.substring(ServiceDescriptor.PREFIX.length());
                if (!NamespaceRules.validBinaryName(service)) {
                    blockers.add("Invalid service descriptor: " + name);
                } else {
                    String migrated = NamespaceRules.binaryName(service);
                    if (!service.equals(migrated)) mappings.add(service + " -> " + migrated);
                    name = ServiceDescriptor.PREFIX + migrated;
                    try {
                        data = ServiceDescriptor.providers(data, provider -> {
                            String mapped = NamespaceRules.binaryName(provider);
                            if (!mapped.equals(provider)) mappings.add(provider + " -> " + mapped);
                            return mapped;
                        }, error -> blockers.add(error + " in " + entry.name()));
                    } catch (java.nio.charset.CharacterCodingException ex) {
                        blockers.add("Invalid UTF-8 service descriptor: " + name);
                    }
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
