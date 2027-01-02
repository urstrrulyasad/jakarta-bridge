package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.Manifest;

/** Independent bounded class-reference closure for explicitly supplied flat classpath JARs. */
public final class StructuralClosure {
    private static final int MAX_JARS = 256, MAX_CLASSES = 50_000, MAX_TYPES = 50_000, MAX_EDGES = 250_000;
    private static final long MAX_COMPRESSED = 256L * 1024 * 1024, MAX_EXPANDED = 512L * 1024 * 1024;
    private static final long MAX_REPORT_CHARS = 4L * 1024 * 1024;

    public record Input(int index, String sha256, int classes) {}
    public record Origin(int archive, String owner) {}
    public record Missing(String type, List<Origin> referencedBy) {
        public Missing { referencedBy = List.copyOf(referencedBy); }
    }
    /** A non-null JDK module identifies an actual conflicting image class. */
    public record Duplicate(String type, List<Integer> archives, String jdkModule) {
        public Duplicate { archives = List.copyOf(archives); }
    }
    public record Result(int javaFeature, List<Input> inputs, int referenceTypes,
                         int resolvedByArchives, int resolvedByJdk,
                         List<Missing> missing, List<Duplicate> duplicates) {
        public Result {
            inputs = List.copyOf(inputs);
            missing = List.copyOf(missing);
            duplicates = List.copyOf(duplicates);
        }
        public boolean passed() { return missing.isEmpty() && duplicates.isEmpty(); }
    }

    /** A declared factory implementation, separately attributed from bytecode references. */
    public record FactoryReference(int archive, String descriptor, String implementation,
                                   List<Integer> providerArchives, String status) {
        public FactoryReference { providerArchives = List.copyOf(providerArchives); }
    }

    public record FactoryResult(Result structural, List<FactoryReference> factories) {
        public FactoryResult { factories = List.copyOf(factories); }
        public boolean factoryPassed() { return factories.stream().allMatch(f -> f.status().equals("present")); }
        public boolean passed() { return structural.passed() && factoryPassed(); }
    }

    private record FactoryDeclaration(int archive, String descriptor, String implementation) {}

    private record Snapshot(Path path, String digest) {}
    private StructuralClosure() {}

    public static Result inspect(List<Path> paths) throws IOException { return inspect(paths, false).structural(); }

    /** Explicitly require all recognized ActiveMQ factory declarations, even optional plugins. */
    public static FactoryResult inspectFactories(List<Path> paths) throws IOException { return inspect(paths, true); }

    private static FactoryResult inspect(List<Path> paths, boolean factories) throws IOException {
        if (paths.isEmpty() || paths.size() > MAX_JARS) throw new IOException("Closure JAR count limit");
        List<Snapshot> snapshots = new ArrayList<>();
        Set<Path> seenPaths = new HashSet<>();
        Set<String> seenDigests = new HashSet<>();
        long total = 0;
        for (Path path : paths) {
            Path resolved = path.toRealPath();
            if (!Files.isRegularFile(resolved)) throw new IOException("Closure input is not a regular file");
            long size = Files.size(resolved);
            if (size > MAX_COMPRESSED - total) throw new IOException("Closure compressed size limit");
            total += size;
            String digest = JakartaBridge.sha256(resolved);
            if (!seenPaths.add(resolved) || !seenDigests.add(digest))
                throw new IOException("Duplicate closure input archive");
            snapshots.add(new Snapshot(resolved, digest));
        }
        var inventory = new Inventory();
        List<Input> inputs = new ArrayList<>();
        long expanded = 0;
        for (int i = 0; i < snapshots.size(); i++) {
            Snapshot file = snapshots.get(i);
            List<Archive.Entry> entries = Archive.read(file.path());
            int classes = 0;
            for (var entry : entries) {
                expanded += entry.data().length;
                if (expanded > MAX_EXPANDED) throw new IOException("Closure expanded archive size limit");
                validateLayout(entry);
                if (factories && ActiveMqFactoryDescriptor.matches(entry.name()))
                    inventory.addFactory(i + 1, entry);
                if (!entry.name().endsWith(".class")) continue;
                if (entry.name().equals("module-info.class")) {
                    // Classpath scope only: module declarations are not class providers or access proof.
                    ClassReader module = reader(entry.data(), "module-info");
                    if ((module.getAccess() & Opcodes.ACC_MODULE) == 0)
                        throw new IOException("Invalid module-info.class metadata");
                    try { module.accept(new ClassWriter(0), 0); }
                    catch (RuntimeException | StackOverflowError error) {
                        throw new IOException("Malformed module-info.class", error);
                    }
                    continue;
                }
                if (entry.name().startsWith("META-INF/"))
                    throw new IOException("Unsupported class placement in closure archive");
                String type = entry.name().substring(0, entry.name().length() - 6);
                validateType(type);
                inventory.add(type, i + 1, entry.data());
                classes++;
            }
            if (classes == 0) throw new IOException("Closure archive contains no class definitions");
            inputs.add(new Input(i + 1, file.digest(), classes));
            if (!file.digest().equals(JakartaBridge.sha256(file.path())))
                throw new IOException("Closure input changed during scan");
        }
        FactoryResult result = inventory.finish(inputs, new Platform());
        for (Snapshot file : snapshots)
            if (!file.digest().equals(JakartaBridge.sha256(file.path())))
                throw new IOException("Closure input changed during comparison");
        return result;
    }

    private static void validateLayout(Archive.Entry entry) throws IOException {
        String name = entry.name().toUpperCase(Locale.ROOT);
        if (name.startsWith("META-INF/VERSIONS/") || name.startsWith("BOOT-INF/")
                || name.startsWith("WEB-INF/") || name.equals("META-INF/INDEX.LIST")
                || name.endsWith(".JAR") || name.endsWith(".WAR") || name.endsWith(".ZIP")
                || name.endsWith(".EAR") || name.endsWith(".RAR") || name.endsWith(".JMOD"))
            throw new IOException("Unsupported nested or multi-release closure archive layout");
        if (name.startsWith("META-INF/") && (name.endsWith(".SF") || name.endsWith(".RSA")
                || name.endsWith(".DSA") || name.endsWith(".EC") || name.startsWith("META-INF/SIG-")))
            throw new IOException("Signed closure archive requires separate review");
        if (name.equals("META-INF/MANIFEST.MF")) {
            Manifest manifest = new Manifest(new ByteArrayInputStream(entry.data()));
            if ("true".equalsIgnoreCase(manifest.getMainAttributes().getValue("Multi-Release")))
                throw new IOException("Multi-release closure archive requires separate review");
            var sections = new ArrayList<>(manifest.getEntries().values());
            sections.add(manifest.getMainAttributes());
            for (var attributes : sections) for (Object key : attributes.keySet())
                if (key.toString().toLowerCase(Locale.ROOT).contains("digest")
                        || key.toString().equalsIgnoreCase("Signature-Version"))
                    throw new IOException("Signed closure archive requires separate review");
        }
    }

    private static void validateType(String name) throws IOException {
        if (name.isEmpty() || name.length() > 1018 || name.indexOf('.') >= 0
                || name.indexOf('[') >= 0 || name.indexOf(';') >= 0)
            throw new IOException("Invalid structural class reference");
        Archive.validateName(name + ".class");
    }

    private static ClassReader reader(byte[] bytes, String expected) throws IOException {
        if (bytes.length < 8 || bytes[0] != (byte) 0xca || bytes[1] != (byte) 0xfe
                || bytes[2] != (byte) 0xba || bytes[3] != (byte) 0xbe)
            throw new IOException("Invalid closure class header: " + expected);
        int major = (bytes[6] & 255) * 256 + (bytes[7] & 255);
        int minor = (bytes[4] & 255) * 256 + (bytes[5] & 255);
        if (major < 45 || major > Runtime.version().feature() + 44 || (major >= 56 && minor != 0))
            throw new IOException("Unsupported closure class version: " + expected);
        try {
            ClassReader reader = new ClassReader(bytes);
            if (!reader.getClassName().equals(expected))
                throw new IOException("Closure class path/name mismatch: " + expected);
            return reader;
        } catch (RuntimeException e) {
            throw new IOException("Malformed closure class: " + expected, e);
        }
    }

    private static final class Inventory {
        final Map<String, List<Integer>> definitions = new TreeMap<>();
        final Map<String, Set<Origin>> references = new TreeMap<>();
        int classes, edges;
        final List<FactoryDeclaration> factoryDeclarations = new ArrayList<>();
        long factoryCharacters;

        void addFactory(int archive, Archive.Entry entry) throws IOException {
            String implementation = ActiveMqFactoryDescriptor.implementation(entry.data());
            if (implementation == null) throw new IOException("Unsupported ActiveMQ factory descriptor: " + entry.name());
            String internal = implementation.replace('.', '/');
            validateType(internal);
            if (edges + factoryDeclarations.size() >= MAX_EDGES || (factoryCharacters += entry.name().length()
                    + internal.length() + 32L) > MAX_REPORT_CHARS)
                throw new IOException("Factory descriptor report limit");
            factoryDeclarations.add(new FactoryDeclaration(archive, entry.name(), internal));
        }

        void add(String name, int archive, byte[] data) throws IOException {
            if (++classes > MAX_CLASSES) throw new IOException("Closure class count limit");
            definitions.computeIfAbsent(name, ignored -> new ArrayList<>()).add(archive);
            Origin owner = new Origin(archive, name);
            try {
                ClassReader source = reader(data, name);
                source.accept(new ClassRemapper(new ClassWriter(0), new Remapper(Opcodes.ASM9) {
                    @Override public String map(String type) {
                        if (type == null || name.equals(type)) return type;
                        try {
                            validateType(type);
                            Set<Origin> origins = references.computeIfAbsent(type, ignored -> new HashSet<>());
                            if (references.size() > MAX_TYPES || (origins.add(owner) && ++edges + factoryDeclarations.size() > MAX_EDGES))
                                throw new IOException("Closure reference limit");
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                        return type;
                    }
                }), 0);
            } catch (java.io.UncheckedIOException e) {
                throw e.getCause();
            } catch (RuntimeException | StackOverflowError e) {
                throw new IOException("Malformed or excessively nested closure class: " + name, e);
            }
        }

        FactoryResult finish(List<Input> inputs, Platform platform) throws IOException {
            List<Duplicate> duplicates = new ArrayList<>();
            Set<String> ambiguous = new HashSet<>();
            long characters = 0;
            for (var definition : definitions.entrySet()) {
                String type = definition.getKey();
                String module = platform.module(type);
                // A classpath archive cannot legitimately supply an otherwise
                // unavailable java.* class; do not count it as closure evidence.
                if (type.startsWith("java/") && module == null)
                    throw new IOException("User archive defines unavailable reserved java.* class");
                if (definition.getValue().size() > 1 || module != null) {
                    duplicates.add(new Duplicate(type, definition.getValue(), module));
                    ambiguous.add(type);
                    characters += type.length() + (module == null ? 0 : module.length()) + definition.getValue().size() * 8L;
                    if (characters > MAX_REPORT_CHARS) throw new IOException("Closure report size limit");
                }
            }
            int supplied = 0, jdk = 0;
            List<Missing> missing = new ArrayList<>();
            for (var entry : references.entrySet()) {
                String type = entry.getKey();
                if (ambiguous.contains(type)) continue; // reported independently as unresolved ambiguity
                if (definitions.containsKey(type)) { supplied++; continue; }
                if (platform.module(type) != null) { jdk++; continue; }
                var origins = entry.getValue().stream().sorted(Comparator.comparingInt(Origin::archive)
                        .thenComparing(Origin::owner)).toList();
                characters += type.length();
                for (Origin origin : origins) characters += origin.owner().length() + 8L;
                if (characters > MAX_REPORT_CHARS) throw new IOException("Closure report size limit");
                missing.add(new Missing(type, origins));
            }
            List<FactoryReference> factories = new ArrayList<>();
            factoryDeclarations.sort(Comparator.comparingInt(FactoryDeclaration::archive)
                    .thenComparing(FactoryDeclaration::descriptor));
            characters += factoryCharacters;
            for (var declaration : factoryDeclarations) {
                String type = declaration.implementation();
                List<Integer> providers = definitions.getOrDefault(type, List.of());
                String status = ambiguous.contains(type) ? "ambiguous" : providers.size() == 1 ? "present" : "missing";
                characters += providers.size() * 8L;
                if (characters > MAX_REPORT_CHARS) throw new IOException("Closure report size limit");
                factories.add(new FactoryReference(declaration.archive(), declaration.descriptor(), type, providers, status));
            }
            return new FactoryResult(new Result(Runtime.version().feature(), inputs, references.size(), supplied, jdk, missing, duplicates),
                    factories);
        }
    }

    /** Search exact class files in the current jrt image; never consult a classloader. */
    private static final class Platform {
        final FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        final Map<String, List<String>> packages = new HashMap<>();
        final Map<String, Optional<String>> found = new HashMap<>();

        Platform() {
            for (var module : ModuleLayer.boot().configuration().modules()) {
                var ref = module.reference();
                if (ref.location().isEmpty() || !"jrt".equals(ref.location().get().getScheme())) continue;
                for (String pkg : ref.descriptor().packages())
                    packages.computeIfAbsent(pkg, ignored -> new ArrayList<>()).add(ref.descriptor().name());
            }
        }

        String module(String type) throws IOException {
            int slash = type.lastIndexOf('/');
            if (slash < 0) return null;
            var possibilities = packages.get(type.substring(0, slash).replace('/', '.'));
            if (possibilities == null) return null;
            if (found.containsKey(type)) return found.get(type).orElse(null);
            String name = null;
            for (String module : possibilities) {
                Path resource = jrt.getPath("/modules", module, type + ".class");
                if (!Files.isRegularFile(resource)) continue;
                try (var stream = Files.newInputStream(resource)) {
                    byte[] bytes = stream.readNBytes(Archive.MAX_ENTRY + 1);
                    if (bytes.length > Archive.MAX_ENTRY) throw new IOException("JDK image class size limit");
                    StructuralClosure.reader(bytes, type);
                    if (name != null) throw new IOException("Ambiguous JDK image class");
                    name = module;
                }
            }
            found.put(type, Optional.ofNullable(name));
            return name;
        }
    }
}
