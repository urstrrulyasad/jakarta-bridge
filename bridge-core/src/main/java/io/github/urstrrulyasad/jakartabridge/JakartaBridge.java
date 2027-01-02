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
    /** A rejected check has no output digest and publishes no candidate. */
    public record MemberMigration(Report report, LinkageVerifier.SelectedFindings findings,
                                  List<String> classpathSha256, String outputSha256) {
        public MemberMigration { classpathSha256 = List.copyOf(classpathSha256); }
    }

    /** Opt-in static check against a fixed set of flat companion and API archives.
     * Use a trusted output directory on a filesystem supporting hard links. */
    public MemberMigration migrateMembers(Path input, Path output, List<Path> classpath) throws IOException {
        return migrateMembers(input, output, classpath, 0);
    }

    /** Opt-in gate using the explicit deployment runtime view of companion archives.
     * The consumer still obeys the ordinary transform restrictions. */
    public MemberMigration migrateTargetMembers(Path input, Path output, List<Path> classpath, int targetJava) throws IOException {
        if ((targetJava != 17 && targetJava != 21) || Runtime.version().feature() != targetJava)
            throw new IOException("Run the selected target Java 17 or 21 JVM");
        return migrateMembers(input, output, classpath, targetJava);
    }

    private MemberMigration migrateMembers(Path input, Path output, List<Path> classpath, int targetJava) throws IOException {
        if (classpath.isEmpty() || classpath.size() > 256)
            throw new IOException("Between 1 and 256 target archives required");
        Path destination = output.toAbsolutePath();
        Path parent = destination.getParent();
        if (parent == null || !Files.isDirectory(parent)) throw new IOException("Output parent must exist");
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Output already exists");
        try (var sources = new MigrationSnapshots(parent)) {
            Path source = sources.capture(input);
            List<Path> targets = new ArrayList<>();
            for (Path target : List.copyOf(classpath)) targets.add(sources.capture(target));
            Path candidate = sources.candidate();
            Report report = transform(source, candidate);
            String digest = sha256(candidate);
            var verifier = new LinkageVerifier();
            var findings = targetJava == 0 ? verifier.verifySelectedMembers(candidate, targets)
                    : verifier.verifyTargetMembers(candidate, targets, targetJava);
            sources.requireUnchanged();
            if (!digest.equals(sha256(candidate))) throw new IOException("Candidate changed during verification");
            // Atomic create-if-absent; never fall back to a replacing rename or a partial copy.
            if (findings.passed()) Files.createLink(destination, candidate);
            return new MemberMigration(report, findings, sources.classpathSha256(), findings.passed() ? digest : null);
        }
    }

    /** Digest of the recovered, unmodified original. */
    public record RollbackResult(String restoredSha256) {}

    /**
     * Recover an independent copy of the retained original using a successful migration result.
     * This does not reverse-engineer migrated bytes or modify either archive.
     */
    public RollbackResult rollback(Path original, Path migrated, Path destination,
                                   MigrationResult migration) throws IOException {
        Objects.requireNonNull(migration, "Migration result required");
        if (!migration.report().eligible() || !migration.findings().passed())
            throw new IOException("Successful migration result required");
        return rollback(original, migrated, destination, migration.report().sha256(), migration.outputSha256());
    }

    /**
     * Reproduce the exact original in a new file. Supply BOTH trusted SHA-256 digests
     * recorded at migration time, never values freshly inferred from unknown archives.
     * The digests establish byte identity, not provenance or authorization.
     */
    public RollbackResult rollback(Path original, Path migrated, Path destination,
                                   String expectedOriginalSha256, String expectedMigratedSha256) throws IOException {
        validateDigest(expectedOriginalSha256);
        validateDigest(expectedMigratedSha256);
        if (!Files.isRegularFile(original, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(migrated, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Both rollback sources must be regular, non-symbolic-link files");
        if (Files.isSameFile(original, migrated))
            throw new IOException("Original and migrated archives must be distinct files");
        Path output = destination.toAbsolutePath().normalize();
        Path parent = output.getParent();
        if (parent == null || !Files.isDirectory(parent)) throw new IOException("Output parent must exist");
        if (!Files.notExists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Rollback destination unavailable");
        if (!expectedMigratedSha256.equalsIgnoreCase(sha256(migrated)))
            throw new IOException("Migrated archive checksum differs from the migration record");
        Path staged = Files.createTempFile(parent, ".jakartabridge-rollback-", ".tmp");
        try {
            // Hash the staged copy, not just the original before copying. Limit bytes even
            // if the source changes during the read. Never decompress or execute either JAR.
            try (InputStream in = Files.newInputStream(original, LinkOption.NOFOLLOW_LINKS);
                 OutputStream out = Files.newOutputStream(staged, StandardOpenOption.WRITE,
                         StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192];
                long total = 0;
                for (int n; (n = in.read(buffer)) != -1;) {
                    if ((total += n) > Archive.MAX_TOTAL) throw new IOException("Rollback input size limit exceeded");
                    out.write(buffer, 0, n);
                }
            }
            String digest = sha256(staged);
            if (!expectedOriginalSha256.equalsIgnoreCase(digest)
                    || !expectedOriginalSha256.equalsIgnoreCase(sha256(original)))
                throw new IOException("Original archive checksum differs from the migration record");
            if (!expectedMigratedSha256.equalsIgnoreCase(sha256(migrated)))
                throw new IOException("Migrated archive changed during rollback");
            // No REPLACE_EXISTING or ATOMIC_MOVE: reject a concurrent destination creation.
            Files.move(staged, output);
            return new RollbackResult(digest);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void validateDigest(String digest) throws IOException {
        if (digest == null || !digest.matches("[0-9a-fA-F]{64}"))
            throw new IOException("Expected a 64-character SHA-256 digest");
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

    Report scanClasses(Path input, Collection<String> names) throws IOException {
        return process(input, names).report();
    }

    private Result process(Path input) throws IOException {
        return process(input, null);
    }

    private Result process(Path input, Collection<String> inventory) throws IOException {
        String checksum = sha256(input);
        List<Archive.Entry> source = Archive.read(input), result = new ArrayList<>();
        if (!checksum.equals(sha256(input))) throw new IOException("Input changed during scan");
        return analyze(checksum, source, result, inventory);
    }

    Report inspectEntries(String checksum, List<Archive.Entry> source, Collection<String> inventory) throws IOException {
        return analyze(checksum, source, new ArrayList<>(), inventory).report();
    }

    private Result analyze(String checksum, List<Archive.Entry> source, List<Archive.Entry> result,
                           Collection<String> inventory) throws IOException {
        Set<String> mappings = new TreeSet<>(), names = new HashSet<>(), blockers = new TreeSet<>();
        int classes = 0, changed = 0; long outputBytes=0;
        Set<String> mappedPackages = new HashSet<>();
        int manifests = 0;
        boolean signedArchive = source.stream().anyMatch(e -> isSignature(e.name().toUpperCase(Locale.ROOT)));
        for (var entry : source) {
            String name = entry.name(), upper = name.toUpperCase(Locale.ROOT);
            byte[] data = entry.data();
            if (isSignature(upper)) blockers.add("Signed JAR: " + name);
            if (upper.equals("META-INF/MANIFEST.MF")) manifests++;
            if (upper.endsWith(".JAR") || upper.endsWith(".WAR") || upper.endsWith(".ZIP") ||
                upper.equals("META-INF/INDEX.LIST") || upper.startsWith("META-INF/VERSIONS/") ||
                name.equals("module-info.class") || upper.startsWith("BOOT-INF/") || upper.startsWith("WEB-INF/"))
                blockers.add("Unsupported archive layout: " + name);
            if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                classes++;
                if (inventory != null && !name.equals("module-info.class")) inventory.add(name);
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
                    var diagnosticNode = LogDiagnosticNames.rewrite(reader, local);
                    var remapper = new ClassRemapper(output, new Remapper(Opcodes.ASM9) {
                        @Override public String map(String internalName) {
                            String mapped = NamespaceRules.internalName(internalName);
                            if (!mapped.equals(internalName)) {
                                local.add(internalName + " -> " + mapped);
                                int slash = internalName.lastIndexOf('/');
                                if (slash > 0) {
                                    String pkg = internalName.substring(0, slash).replace('/', '.');
                                    if (NamespaceRules.validBinaryName(pkg)) mappedPackages.add(pkg);
                                }
                            }
                            return mapped;
                        }
                        @Override public String mapPackageName(String n) {
                            String mapped = NamespaceRules.internalName(n);
                            if (!mapped.equals(n)) local.add(n + " -> " + mapped);
                            return mapped;
                        }
                        @Override public Object mapValue(Object value) {
                            if (value instanceof String s && NamespaceRules.containsLegacy(s)) {
                                String attribute = NamespaceRules.servletAttribute(s);
                                if (!attribute.equals(s)) {
                                    local.add("Servlet attribute: " + s + " -> " + attribute);
                                    return attribute;
                                }
                                String property = NamespaceRules.managedTaskProperty(s);
                                if (!property.equals(s)) {
                                    local.add("ManagedTask property: " + s + " -> " + property);
                                    return property;
                                }
                                String binding = NamespaceRules.bindingProviderProperty(s);
                                if (!binding.equals(s)) {
                                    local.add("BindingProvider property: " + s + " -> " + binding);
                                    return binding;
                                }
                                String hint = NamespaceRules.persistenceProperty(s);
                                if (!hint.equals(s)) {
                                    local.add(("javax.persistence.query.timeout".equals(s)
                                            ? "Persistence query hint: " : "Persistence property: ") + s + " -> " + hint);
                                    return hint;
                                }
                                String message = NamespaceRules.validationMessage(s);
                                if (!message.equals(s)) {
                                    local.add("Validation message key: " + s + " -> " + message);
                                    return message;
                                }
                                String internal = NamespaceRules.reflectiveType(s);
                                if (internal != null) {
                                    String mapped = NamespaceRules.internalName(internal);
                                    if (!mapped.equals(internal)) {
                                        local.add(internal + " -> " + mapped);
                                        return s.replaceFirst("javax", "jakarta");
                                    }
                                }
                                blockers.add("Ambiguous reflective/string reference in " + reader.getClassName());
                            }
                            return super.mapValue(value);
                        }
                    });
                    if (diagnosticNode == null) reader.accept(remapper, 0);
                    else diagnosticNode.accept(remapper);
                    if (!local.isEmpty()) { data = writer.toByteArray(); changed++; mappings.addAll(local); }
                } catch (RuntimeException e) { blockers.add("Invalid/unsupported class: " + name + " (" + e.getClass().getSimpleName() + ")"); }
            } else if (ActiveMqFactoryDescriptor.matches(name)) {
                if (!ActiveMqFactoryDescriptor.valid(data))
                    blockers.add("Unsupported ActiveMQ FactoryFinder descriptor: " + name);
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
            } else if (name.equals(SpringConditions.FILE)) {
                try {
                    data = SpringConditions.rewrite(data, source, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unsupported Spring Boot condition metadata: " + name);
                }
            } else if (name.startsWith("META-INF/") && name.endsWith(".tld") && hasLegacyResource(data)) {
                try {
                    data = TagLibraryDescriptor.rewrite(data, source, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unsupported JSP tag library descriptor: " + name);
                }
            } else if ((name.equals("ra.xml") || name.endsWith("/ra.xml")) && hasLegacyResource(data)) {
                try {
                    data = ConnectorDescriptor.rewrite(data, source, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unmapped resource reference: " + name);
                }
            } else if (name.equals("META-INF/web-fragment.xml")
                    && (hasLegacyResource(data) || WebFragmentDescriptor.requiresReview(data))) {
                try {
                    data = WebFragmentDescriptor.rewrite(data, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unmapped resource reference: " + name);
                }
            } else if (ValidationMessageBundle.matches(name)) {
                try {
                    data = ValidationMessageBundle.rewrite(data, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unmapped resource reference: " + name);
                }
            } else if (name.endsWith(".xsd") && hasLegacyResource(data)) {
                try {
                    data = XsdDocumentation.rewrite(data, mappings);
                    if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + name);
                } catch (IllegalArgumentException unsupported) {
                    blockers.add("Unmapped resource reference: " + name);
                }
            } else if (!upper.equals("META-INF/MANIFEST.MF") && hasLegacyResource(data)
                    && !HistoricalServletDtd.recognizes(name, data)) {
                blockers.add("Unmapped resource reference: " + name);
            }
            Archive.validateName(name);
            if (!names.add(name)) blockers.add("Output entry collision: " + name);
            if (data.length > Archive.MAX_ENTRY || (outputBytes+=data.length)>Archive.MAX_TOTAL)
                throw new IOException("Transformed archive size limit exceeded");
            result.add(new Archive.Entry(name, data));
        }
        if (manifests > 1) blockers.add("Multiple manifest entries");
        // This pass is independent of ZIP ordering: a package import is migrated
        // only with evidence from actual structural references, not string matches.
        for (int i = 0; i < result.size(); i++) {
            Archive.Entry entry = result.get(i);
            if (!entry.name().equalsIgnoreCase("META-INF/MANIFEST.MF")) continue;
            byte[] data = reviewManifest(entry, mappedPackages, mappings, blockers,
                    !signedArchive && manifests == 1 && entry.name().equals("META-INF/MANIFEST.MF"));
            if ((outputBytes += data.length - entry.data().length) > Archive.MAX_TOTAL
                    || data.length > Archive.MAX_ENTRY) throw new IOException("Transformed archive size limit exceeded");
            result.set(i, new Archive.Entry(entry.name(), data));
        }
        return new Result(new Report(checksum, classes, changed, mappings, new ArrayList<>(blockers)), result);
    }

    private static boolean isSignature(String upper) {
        return upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") || upper.endsWith(".EC") || upper.startsWith("META-INF/SIG-"));
    }

    private static byte[] reviewManifest(Archive.Entry entry, Set<String> mappedPackages,
            Set<String> mappings, Set<String> blockers, boolean allowRewrite) {
        byte[] data = entry.data();
        try {
            Manifest manifest = new Manifest(new ByteArrayInputStream(data));
            if ("true".equalsIgnoreCase(manifest.getMainAttributes().getValue("Multi-Release"))) {
                blockers.add("Multi-release JAR needs manual review");
                allowRewrite = false;
            }
            var sections = new ArrayList<Attributes>(manifest.getEntries().values());
            sections.add(manifest.getMainAttributes());
            for (var attributes : sections)
                for (Object key : attributes.keySet())
                    if (key.toString().toLowerCase(Locale.ROOT).contains("digest") ||
                            key.toString().equalsIgnoreCase("Signature-Version")) {
                        blockers.add("Signed manifest");
                        allowRewrite = false;
                    }
            boolean legacy = sections.stream().flatMap(a -> a.values().stream())
                    .anyMatch(v -> legacyResourceText(v.toString()));
            if (legacy && allowRewrite) {
                try {
                    byte[] candidate = OsgiManifestMigration.rewrite(data, manifest, mappedPackages, mappings);
                    if (candidate != data) {
                        data = candidate;
                        legacy = false; // rewrite verifies every parsed header against expected values.
                    }
                } catch (IOException | IllegalArgumentException unsupported) {
                    // Preserve the complete input and the existing blocker/diagnostics.
                }
            }
            if (legacy) {
                blockers.add("Legacy reference in manifest");
                OsgiImportReview.explain(manifest.getMainAttributes().getValue("Import-Package"), blockers);
            }
        } catch (IOException | IllegalArgumentException malformed) {
            blockers.add("Malformed manifest");
        }
        if (hasLegacyResource(data)) blockers.add("Unmapped resource reference: " + entry.name());
        return data;
    }

    private static boolean hasLegacyResource(byte[] bytes) {
        return legacyResourceText(new String(bytes,StandardCharsets.ISO_8859_1));
    }

    static boolean legacyResourceText(String content) {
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
