package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.*;

/** Static Jakarta type, member and service-provider checks, not a JVM verifier or behavioral test. */
public final class LinkageVerifier {
    public record Findings(Set<String> missing) {
        public Findings { missing = Collections.unmodifiableSet(new TreeSet<>(missing)); }
        public boolean passed() { return missing.isEmpty(); }
    }
    private record Member(String caller, String owner, String name, String desc, boolean method,
                          boolean isStatic, boolean iface, boolean write) {}
    private record Header(int access, String parent, String[] interfaces,
                          Map<String,Integer> methods, Map<String,Integer> fields) {
        boolean isInterface() { return (access & Opcodes.ACC_INTERFACE) != 0; }
    }
    private record Declaration(String owner, int access) {}
    private record Provider(String service, String implementation) {}
    private record Supertype(String caller, String name, boolean iface) {}

    public Findings verify(Path migrated, List<Path> classpath) throws IOException {
        return verify(migrated, classpath, null, 0);
    }

    /**
     * Run the ordinary Jakarta gate plus a conservative check of public direct
     * declarations on non-platform, non-Jakarta owners present in the supplied
     * companion JARs. An inherited or inaccessible declaration is not proven.
     * Owners absent from the supplied companions remain out of scope.
     */
    public record SelectedFindings(Findings findings, int selectedReferences, int unselectedReferences) {
        public boolean passed() { return selectedReferences > 0 && findings.passed(); }
        public Set<String> missing() { return findings.missing(); }
    }

    public SelectedFindings verifySelectedMembers(Path migrated, List<Path> classpath) throws IOException {
        return verifySelectedMembers(migrated, classpath, 0);
    }

    /** Explicit target companion view, never transforms an MR archive or certifies linkage. */
    public SelectedFindings verifyTargetMembers(Path migrated, List<Path> classpath, int targetJava) throws IOException {
        if ((targetJava != 17 && targetJava != 21) || Runtime.version().feature() != targetJava)
            throw new IOException("Run the selected target Java 17 or 21 JVM");
        if (classpath.isEmpty() || classpath.size() > 256)
            throw new IOException("Between 1 and 256 target archives required");
        classpath = List.copyOf(classpath);
        String inputSha = JakartaBridge.sha256(migrated);
        List<String> digests = new ArrayList<>();
        long total = 0;
        for (Path companion : classpath) {
            long size = Files.size(companion);
            if ((total += size) > 256L * 1024 * 1024) throw new IOException("Target classpath size limit");
            String digest = JakartaBridge.sha256(companion);
            if (inputSha.equals(digest) || digests.contains(digest)) throw new IOException("Duplicate input or companion bytes");
            digests.add(digest);
            // Validate CRCs and physical archive paths under bounded ordinary reader limits.
            Archive.read(companion);
        }
        SelectedFindings result = verifySelectedMembers(migrated, classpath, targetJava);
        if (!inputSha.equals(JakartaBridge.sha256(migrated))) throw new IOException("Input changed during verification");
        for (int i = 0; i < classpath.size(); i++)
            if (!digests.get(i).equals(JakartaBridge.sha256(classpath.get(i))))
                throw new IOException("Companion changed during verification");
        return result;
    }

    private SelectedFindings verifySelectedMembers(Path migrated, List<Path> classpath, int targetJava) throws IOException {
        if (classpath.isEmpty()) throw new IOException("At least one companion JAR required");
        int[] counts = new int[2];
        Findings findings = verify(migrated, classpath, counts, targetJava);
        if (counts[0] == 0) {
            Set<String> missing = new TreeSet<>(findings.missing());
            missing.add("No selected companion member references inspected; companion compatibility unknown");
            findings = new Findings(missing);
        }
        return new SelectedFindings(findings, counts[0], counts[1]);
    }

    private Findings verify(Path migrated, List<Path> classpath, int[] counts, int targetJava) throws IOException {
        boolean selected = counts != null;
        if (classpath.size() > 256) throw new IOException("Classpath JAR limit exceeded");
        Set<String> types = new TreeSet<>(), missing = new TreeSet<>();
        var preflight=new JakartaBridge().scan(migrated);
        for (String blocker : preflight.blockers()) missing.add("Archive blocker: " + blocker);
        for (String mapping : preflight.mappings()) missing.add("Unmigrated reference: " + mapping);
        if (!missing.isEmpty()) return new Findings(missing);
        Set<Member> members = new HashSet<>();
        Set<Provider> providers = new HashSet<>();
        Set<Supertype> supertypes = new HashSet<>();
        Map<String,Set<String>> children = new HashMap<>();
        var entries = Archive.read(migrated);
        if (!preflight.sha256().equals(JakartaBridge.sha256(migrated)))
            throw new IOException("Input changed during linkage scan");
        for (var entry : entries) {
            // FactoryFinder uses implementation properties rather than ServiceLoader
            // interface paths. The preflight has already validated the exact bytes.
            if (ActiveMqFactoryDescriptor.matches(entry.name())) {
                if (!ActiveMqFactoryDescriptor.valid(entry.data()))
                    missing.add("Unsupported ActiveMQ FactoryFinder descriptor: " + entry.name());
                continue;
            }
            if (entry.name().startsWith(ServiceDescriptor.PREFIX)) {
                String service = entry.name().substring(ServiceDescriptor.PREFIX.length()).replace('.', '/');
                if (service.startsWith("jakarta/")) types.add(service);
                ServiceDescriptor.providers(entry.data(), provider -> {
                    if (service.startsWith("jakarta/") || provider.startsWith("jakarta."))
                        providers.add(new Provider(service, provider.replace('.', '/')));
                    return provider;
                }, error -> missing.add(error + " in " + entry.name()));
                if (providers.size() > Archive.MAX_ENTRIES) throw new IOException("Service provider limit exceeded");
                continue;
            }
            if (!entry.name().endsWith(".class")) continue;
            try {
                requireRuntimeVersion(entry.data(), entry.name().substring(0, entry.name().length() - 6));
                ClassReader reader = new ClassReader(entry.data());
                String caller = reader.getClassName();
                types.addAll(JspVariableNames.references(reader));
                // A non-null delegate ensures ASM visits nested annotations and record components.
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, new ClassWriter(0)) {
                    @Override public void visit(int v, int a, String n, String sig, String parent, String[] interfaces) {
                        if (parent != null && !parent.equals("java/lang/Object"))
                            children.computeIfAbsent(parent, k -> new HashSet<>()).add(caller);
                        if (interfaces != null) for (String iface : interfaces)
                            children.computeIfAbsent(iface, k -> new HashSet<>()).add(caller);
                        if (parent != null && parent.startsWith("jakarta/"))
                            supertypes.add(new Supertype(caller, parent, false));
                        if (interfaces != null) for (String iface : interfaces)
                            if (iface.startsWith("jakarta/")) supertypes.add(new Supertype(caller, iface, true));
                        super.visit(v, a, n, sig, parent, interfaces);
                    }
                    @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                        return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, signature, exceptions)) {
                            @Override public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean iface) {
                                if (owner.startsWith("jakarta/") || selected && selectedCandidate(owner))
                                    addMember(members, new Member(caller, owner, name, desc,
                                        true, opcode == Opcodes.INVOKESTATIC, iface, false), selected);
                                super.visitMethodInsn(opcode, owner, name, desc, iface);
                            }
                            @Override public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                                if (owner.startsWith("jakarta/") || selected && selectedCandidate(owner))
                                    addMember(members, new Member(caller, owner, name, desc,
                                        false, opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC, false,
                                        opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC), selected);
                                super.visitFieldInsn(opcode, owner, name, desc);
                            }
                            @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... args) {
                                inspect(bootstrap);
                                for (Object arg : args) inspect(arg);
                                super.visitInvokeDynamicInsn(name, desc, bootstrap, args);
                            }
                            @Override public void visitLdcInsn(Object value) { inspect(value); super.visitLdcInsn(value); }
                            private void inspect(Object value) {
                                if (value instanceof Handle h && (h.getOwner().startsWith("jakarta/")
                                        || selected && selectedCandidate(h.getOwner()))) {
                                    int tag = h.getTag();
                                    addMember(members, new Member(caller, h.getOwner(), h.getName(), h.getDesc(),
                                            tag >= Opcodes.H_INVOKEVIRTUAL, tag == Opcodes.H_INVOKESTATIC
                                            || tag == Opcodes.H_GETSTATIC || tag == Opcodes.H_PUTSTATIC,
                                            h.isInterface(), tag == Opcodes.H_PUTFIELD || tag == Opcodes.H_PUTSTATIC), selected);
                                }
                                if (value instanceof ConstantDynamic c) {
                                    inspect(c.getBootstrapMethod());
                                    for(int i=0; i<c.getBootstrapMethodArgumentCount(); i++) inspect(c.getBootstrapMethodArgument(i));
                                }
                            }
                        };
                    }
                };
                reader.accept(new ClassRemapper(visitor, new Remapper(Opcodes.ASM9) {
                    @Override public String map(String n) {
                        if (n.startsWith("jakarta/")) types.add(n);
                        if (!NamespaceRules.internalName(n).equals(n)) missing.add("Unmigrated type: " + n);
                        return n;
                    }
                    @Override public Object mapValue(Object v) {
                        if (v instanceof String s && !NamespaceRules.jakartaServletAttribute(s)
                                && !NamespaceRules.jakartaManagedTaskProperty(s)
                                && !NamespaceRules.jakartaBindingProviderProperty(s)
                                && !NamespaceRules.jakartaPersistenceProperty(s)
                                && !NamespaceRules.jakartaValidationMessage(s)) {
                            String type = NamespaceRules.reflectiveType(s);
                            if (type != null && type.startsWith("jakarta/")) types.add(type);
                        }
                        return super.mapValue(v);
                    }
                }), 0);
            } catch (UnsupportedBytecode e) {
                missing.add(e.getMessage());
            } catch (RuntimeException e) { throw new IOException("Invalid class: " + entry.name(), e); }
        }
        try (Index index = new Index(migrated, classpath, targetJava)) {
            if (selected) index.validateSelected(targetJava);
            for (String type : types) if (index.find(type) == null) missing.add("Missing Jakarta class: " + type);
            for (Supertype link : supertypes) {
                Header h = index.find(link.name);
                if (h == null) continue;
                if (h.isInterface() != link.iface || (!link.iface && (h.access & Opcodes.ACC_FINAL) != 0))
                    missing.add("Incompatible Jakarta supertype: " + link.caller + " -> " + link.name);
                if (!accessibleType(h, link.caller, link.name))
                    missing.add("Inaccessible Jakarta supertype: " + link.caller + " -> " + link.name);
            }
            for (Member member : members) {
                if (member.owner.startsWith("jakarta/")) checkMember(index, member, missing);
                else if (selected) {
                    if (index.suppliedCompanion(member.owner)) {
                        counts[0]++;
                        checkSelectedMember(index, member, missing);
                    } else counts[1]++;
                }
                if (selected && missing.size() > Archive.MAX_ENTRIES)
                    throw new IOException("Selected member finding limit exceeded");
            }
            for (Provider provider : providers) checkProvider(index, provider, missing);
            checkCallbacks(index, supertypes, providers, children, missing);
        } catch (UnsupportedBytecode e) {
            // An incompatible dependency cannot reliably supply members or callbacks.
            missing.add(e.getMessage());
        }
        if (!preflight.sha256().equals(JakartaBridge.sha256(migrated)))
            throw new IOException("Input changed during linkage verification");
        return new Findings(missing);
    }

    private static final class UnsupportedBytecode extends IOException {
        UnsupportedBytecode(String message) { super(message); }
    }

    // ASM can parse newer bytecode than this VM can link. Check the actual
    // running JVM, not the ASM release or the configured multi-release JAR view.
    private static void requireRuntimeVersion(byte[] bytes, String name) throws IOException {
        if (bytes.length < 8) throw new IOException("Truncated class: " + name);
        var header = java.nio.ByteBuffer.wrap(bytes);
        if (header.getInt() != 0xCAFEBABE) throw new IOException("Invalid class header: " + name);
        int minor = Short.toUnsignedInt(header.getShort());
        int major = Short.toUnsignedInt(header.getShort());
        int feature = Runtime.version().feature();
        if (major < 45 || major > feature + 44 || (major >= 56 && minor != 0)) {
            String reason = major >= 56 && minor == 65535 ? "Preview bytecode not supported" :
                    "Unsupported class file version";
            throw new UnsupportedBytecode(reason + ": " + name + " (" + major + "." + minor
                    + ", verification Java " + feature + ")");
        }
    }

    // A container invokes callbacks that may never appear at a call site inside the JAR.
    // Restrict checks to implementations linked to a Jakarta supertype, their in-JAR
    // descendants and Jakarta service providers. Never instantiate the supplied types.
    private static void checkCallbacks(Index index, Set<Supertype> links, Set<Provider> providers,
                                       Map<String,Set<String>> children, Set<String> missing) throws IOException {
        var pending = new ArrayDeque<String>();
        for (Supertype link : links) pending.add(link.caller);
        for (Provider provider : providers) pending.add(provider.implementation);
        Set<String> seen = new HashSet<>();
        int budget = 2_000_000;
        while (!pending.isEmpty()) {
            String name = pending.removeFirst();
            if (!seen.add(name)) continue;
            pending.addAll(children.getOrDefault(name, Set.of()));
            Header type = index.find(name);
            if (type == null || (type.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT)) != 0) continue;

            // A class declaration takes precedence over defaults, even if abstract.
            Map<String,Integer> methods = new HashMap<>();
            var contracts = new ArrayDeque<String>();
            Set<String> hierarchy = new HashSet<>();
            for (String current = name; current != null; ) {
                if (!hierarchy.add(current) || hierarchy.size() > 128)
                    throw new IOException("Invalid or excessive callback hierarchy");
                Header h = index.find(current);
                if (h == null) {
                    if (current.startsWith("jakarta/")) missing.add("Missing Jakarta class: " + current);
                    break;
                }
                for (var member : h.methods.entrySet()) {
                    if (--budget < 0) throw new IOException("Callback inspection budget exceeded");
                    int access = member.getValue();
                    if ((access & Opcodes.ACC_PRIVATE) != 0) continue;
                    String key = member.getKey();
                    methods.putIfAbsent(key, access);
                    // Walking from the concrete class upwards means that methods
                    // already contains the closest non-private declaration. A
                    // default interface body cannot implement an abstract class method.
                    if (current.startsWith("jakarta/")
                            && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) == Opcodes.ACC_ABSTRACT
                            && (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0) {
                        int implementation = methods.get(key);
                        int visible = (access & Opcodes.ACC_PUBLIC) != 0 ? Opcodes.ACC_PUBLIC
                                : Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED;
                        if ((implementation & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) != 0
                                || (implementation & visible) == 0) {
                            missing.add("Unresolved Jakarta superclass callback: " + name + " -> " + current
                                    + "." + key.replace("\0", ""));
                            if (missing.size() > Archive.MAX_ENTRIES) throw new IOException("Too many callback findings");
                        }
                    }
                }
                Collections.addAll(contracts, h.interfaces);
                current = h.parent;
            }
            Map<String,List<Declaration>> candidates = new HashMap<>();
            Map<String,String> required = new TreeMap<>();
            while (!contracts.isEmpty()) {
                String owner = contracts.removeFirst();
                if (!hierarchy.add(owner)) continue;
                if (hierarchy.size() > 128) throw new IOException("Excessive callback hierarchy");
                Header h = index.find(owner);
                if (h == null || !h.isInterface()) {
                    if (owner.startsWith("jakarta/")) missing.add("Missing Jakarta interface: " + owner);
                    continue;
                }
                Collections.addAll(contracts, h.interfaces);
                for (var member : h.methods.entrySet()) {
                    if (--budget < 0) throw new IOException("Callback inspection budget exceeded");
                    int access = member.getValue();
                    if ((access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)) != Opcodes.ACC_PUBLIC) continue;
                    String key = member.getKey();
                    candidates.computeIfAbsent(key, k -> new ArrayList<>()).add(new Declaration(owner, access));
                    if (owner.startsWith("jakarta/")) required.putIfAbsent(key, owner);
                }
            }
            for (var callback : required.entrySet()) {
                String key = callback.getKey();
                Integer flags = methods.get(key);
                if (flags != null) {
                    if ((flags & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) == Opcodes.ACC_PUBLIC)
                        continue;
                } else {
                    // A more-specific redeclaration can mask a default, including by
                    // making it abstract. Two unrelated defaults are ambiguous.
                    int defaults = 0;
                    for (Declaration d : candidates.get(key)) {
                        if ((d.access & Opcodes.ACC_ABSTRACT) != 0) continue;
                        boolean masked = false;
                        for (Declaration other : candidates.get(key)) {
                            if (--budget < 0) throw new IOException("Callback inspection budget exceeded");
                            if (other != d && subtype(index, other.owner, d.owner, new HashSet<>())) {
                                masked = true;
                                break;
                            }
                        }
                        if (!masked) defaults++;
                    }
                    if (defaults == 1) continue;
                }
                missing.add("Unresolved Jakarta callback: " + name + " -> " + callback.getValue()
                        + "." + key.replace("\0", ""));
                if (missing.size() > Archive.MAX_ENTRIES) throw new IOException("Too many callback findings");
            }
        }
    }

    private static boolean samePackage(String a, String b) {
        int slash = a.lastIndexOf('/');
        return slash == b.lastIndexOf('/') && a.regionMatches(0, b, 0, slash + 1);
    }

    private static boolean accessibleType(Header h, String caller, String name) {
        return (h.access & Opcodes.ACC_PUBLIC) != 0 || samePackage(caller, name);
    }

    private static boolean selectedCandidate(String owner) {
        return !owner.startsWith("java/") && !owner.startsWith("javax/") && !owner.startsWith("jdk/")
                && !owner.startsWith("sun/") && !owner.startsWith("com/sun/") && !owner.startsWith("[");
    }

    private static void addMember(Set<Member> members, Member member, boolean selected) {
        members.add(member);
        if (selected && members.size() > 50_000)
            throw new IllegalArgumentException("Selected member inspection budget exceeded");
    }

    // Avoid treating one candidate from an ambiguous inherited hierarchy as proof.
    // We intentionally prove only direct public declarations, never dynamic dispatch.
    private static void checkSelectedMember(Index index, Member m, Set<String> missing) throws IOException {
        String label = (m.method ? "method " : "field ") + m.owner + "." + m.name + " " + m.desc
                + " referenced by " + m.caller;
        Header owner = index.find(m.owner);
        if (owner == null) {
            missing.add("Unknown selected companion " + label);
            return;
        }
        Integer flags = (m.method ? owner.methods : owner.fields).get(m.name + "\0" + m.desc);
        if (flags == null) {
            // Constructor descriptors cannot be inherited. Other members may
            // resolve through ancestors, so absence is an explicit unknown.
            String kind = m.name.equals("<init>") ? "Missing selected companion "
                    : "Unresolved selected companion direct declaration ";
            missing.add(kind + label);
            return;
        }
        if (m.method && owner.isInterface() != m.iface)
            missing.add("Incompatible selected companion class/interface " + label);
        if (m.isStatic != ((flags & Opcodes.ACC_STATIC) != 0))
            missing.add("Incompatible selected companion static/instance " + label);
        if ((owner.access & Opcodes.ACC_PUBLIC) == 0 || (flags & Opcodes.ACC_PUBLIC) == 0)
            missing.add("Unproven selected companion accessibility " + label);
        if (m.write && (flags & Opcodes.ACC_FINAL) != 0)
            missing.add("Unproven selected companion final field write " + label);
    }

    private static void checkMember(Index index, Member m, Set<String> missing) throws IOException {
        String label = (m.method ? "method: " : "field: ") + m.owner + "." + m.name + m.desc;
        Header owner = index.find(m.owner);
        if (owner == null) return; // already reported by the type scan
        if (!accessibleType(owner, m.caller, m.owner))
            missing.add("Inaccessible Jakarta class: " + m.owner + " from " + m.caller);
        if (m.method && owner.isInterface() != m.iface)
            missing.add("Incompatible Jakarta class/interface reference: " + m.owner);
        Declaration found = resolve(index, m, m.owner, new HashSet<>());
        if (found == null) {
            missing.add("Missing Jakarta " + label);
            return;
        }
        int access = found.access;
        if (m.isStatic != ((access & Opcodes.ACC_STATIC) != 0))
            missing.add("Incompatible Jakarta static/instance " + label);
        if (m.write && (access & Opcodes.ACC_FINAL) != 0 && !m.caller.equals(found.owner))
            missing.add("Write to final Jakarta " + label);
        if (!accessibleMember(index, m.caller, found))
            missing.add("Inaccessible Jakarta " + label + " from " + m.caller);
    }

    private static boolean accessibleMember(Index index, String caller, Declaration found) throws IOException {
        if ((found.access & Opcodes.ACC_PUBLIC) != 0 || caller.equals(found.owner)) return true;
        if ((found.access & Opcodes.ACC_PRIVATE) != 0) return false;
        if (samePackage(caller, found.owner)) return true;
        return (found.access & Opcodes.ACC_PROTECTED) != 0 && subtype(index, caller, found.owner, new HashSet<>());
    }

    private static Declaration resolve(Index index, Member m, String name, Set<String> visited) throws IOException {
        if (name == null || !visited.add(name)) return null;
        if (visited.size() > 128) throw new IOException("Hierarchy limit exceeded");
        Header h = index.find(name);
        if (h == null) return null;
        Integer access = (m.method ? h.methods : h.fields).get(m.name + "\0" + m.desc);
        if (access != null && !(m.method && h.isInterface() && !name.equals(m.owner)
                && (access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != 0))
            return new Declaration(name, access);
        if (m.name.equals("<init>")) return null;
        // Methods search the superclass first; fields search direct superinterfaces first.
        if (m.method) {
            Declaration parent = resolve(index, m, h.parent, visited);
            if (parent != null && (!h.isInterface() || (parent.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)) == Opcodes.ACC_PUBLIC))
                return parent;
        }
        for (String iface : h.interfaces) {
            Declaration inherited = resolve(index, m, iface, visited);
            if (inherited != null) return inherited;
        }
        return m.method ? null : resolve(index, m, h.parent, visited);
    }

    private static boolean subtype(Index index, String name, String target, Set<String> visited) throws IOException {
        if (name == null || !visited.add(name)) return false;
        if (visited.size() > 128) throw new IOException("Hierarchy limit exceeded");
        if (name.equals(target)) return true;
        Header h = index.find(name);
        if (h == null) return false;
        if (subtype(index, h.parent, target, visited)) return true;
        for (String iface : h.interfaces) if (subtype(index, iface, target, visited)) return true;
        return false;
    }

    private static void checkProvider(Index index, Provider p, Set<String> missing) throws IOException {
        Header provider = index.find(p.implementation);
        if (index.find(p.service) == null) missing.add("Missing service type: " + p.service);
        if (provider == null) {
            missing.add("Missing service provider: " + p.implementation);
            return;
        }
        if ((provider.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) != Opcodes.ACC_PUBLIC
                || (provider.methods.getOrDefault("<init>\0()V", 0) & Opcodes.ACC_PUBLIC) == 0)
            missing.add("Service provider needs a public concrete class and public no-arg constructor: " + p.implementation);
        if (!subtype(index, p.implementation, p.service, new HashSet<>()))
            missing.add("Service provider does not implement " + p.service + ": " + p.implementation);
    }

    static final class Index implements Closeable {
        final List<ZipFile> jars = new ArrayList<>();
        final Map<String, Optional<Header>> cache = new HashMap<>();
        private boolean strictSelected;
        Index(Path input, List<Path> cp) throws IOException { this(input, cp, 0); }
        Index(Path input, List<Path> cp, int targetJava) throws IOException {
            try {
                var paths = new ArrayList<Path>(); paths.add(input); paths.addAll(cp);
                for (Path p : paths) {
                    if (!Files.isRegularFile(p) || Files.size(p) > Archive.MAX_TOTAL) throw new IOException("Invalid classpath JAR: " + p);
                    // A plain ZipFile always returns the root entry, even when the target JVM
                    // would load a different interface or superclass from META-INF/versions.
                    JarFile zip = new JarFile(p.toFile(), true, ZipFile.OPEN_READ, targetJava == 0 ? JarFile.runtimeVersion() :
                            Runtime.Version.parse(Integer.toString(targetJava)));
                    jars.add(zip);
                    if (zip.size() > Archive.MAX_ENTRIES) throw new IOException("Classpath entry limit");
                    // Check physical metadata before the first version-aware lookup. Never
                    // interpret Class-Path, create a URLClassLoader, or extract any entries.
                    long metadata = 0;
                    for (var entries = zip.entries(); entries.hasMoreElements();) {
                        var e = entries.nextElement();
                        String path = e.getName();
                        if (!path.regionMatches(true,0,"META-INF/",0,9) || path.indexOf('/',9) >= 0) continue;
                        String leaf = path.substring(9).toUpperCase(Locale.ROOT);
                        if (leaf.equals("MANIFEST.MF") || leaf.endsWith(".SF") || leaf.endsWith(".RSA")
                                || leaf.endsWith(".DSA") || leaf.endsWith(".EC") || leaf.startsWith("SIG-")) {
                            if (e.getSize() < 0 || e.getSize() > Archive.MAX_ENTRY
                                    || (metadata += e.getSize()) > Archive.MAX_ENTRY)
                                throw new IOException("Classpath metadata limit");
                        }
                    }
                }
            } catch(IOException | RuntimeException e) { close(); throw e; }
        }
        // The legacy selected-member contract accepts flat companions only.
        // The explicit target variant checks physical layers without accepting
        // a different effective version or silently dropping layer-only owners.
        void validateSelected(int targetJava) throws IOException {
            strictSelected = true;
            final String versions = "META-INF/versions/";
            for (int i = 1; i < jars.size(); i++) {
                var jar = (JarFile) jars.get(i);
                if (targetJava == 0 && jar.isMultiRelease())
                    throw new IOException("Selected member inspection requires flat companion JARs");
                var manifest = targetJava == 0 ? null : jar.getManifest();
                boolean declared = manifest != null && "true".equalsIgnoreCase(
                        manifest.getMainAttributes().getValue("Multi-Release"));
                if (targetJava != 0 && (declared != jar.isMultiRelease()
                        || (declared && jar.getVersion().feature() != targetJava)))
                    throw new IOException("JDK multi-release settings conflict with explicit target");
                Set<String> seen = new HashSet<>();
                Set<String> layered = new HashSet<>();
                for (var entries = jar.entries(); entries.hasMoreElements();) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    Archive.validateName(name);
                    if (!seen.add(name) || name.startsWith("BOOT-INF/") || name.startsWith("WEB-INF/"))
                        throw new IOException("Ambiguous selected companion archive entry: " + name);
                    if (!name.startsWith(versions)) continue;
                    if (targetJava == 0 || !declared)
                        throw new IOException("Ambiguous selected companion archive entry: " + name);
                    if (entry.isDirectory() && name.equals(versions)) continue;
                    String suffix = name.substring(versions.length());
                    int slash = suffix.indexOf('/');
                    if (slash < 0 || !suffix.substring(0, slash).matches("[1-9][0-9]{0,7}")
                            || Integer.parseInt(suffix.substring(0, slash)) < 9)
                        throw new IOException("Noncanonical MR layer: " + name);
                    String logical = suffix.substring(slash + 1);
                    if (entry.isDirectory()) continue;
                    Archive.validateName(logical);
                    if (logical.startsWith("META-INF/") || logical.startsWith("BOOT-INF/") || logical.startsWith("WEB-INF/"))
                        throw new IOException("Unsupported MR layer entry: " + logical);
                    if (logical.endsWith(".class") && !logical.equals("module-info.class")) layered.add(logical);
                }
                // Conservative: do not silently drop owners that appear only in another layer.
                for (String logical : layered)
                    if (!seen.contains(logical)) throw new IOException("MR class has no base declaration: " + logical);
            }
        }
        boolean suppliedCompanion(String name) {
            for (int i = 1; i < jars.size(); i++)
                if (jars.get(i).getEntry(name + ".class") != null) return true;
            return false;
        }

        Header find(String name) throws IOException {
            if (cache.containsKey(name)) return cache.get(name).orElse(null);
            if (cache.size() >= 50_000) throw new IOException("Linkage class limit exceeded");
            Header h = null; String resource = name + ".class";
            // Platform loader only: never follows dependency JAR manifest class-path URLs.
            if (name.startsWith("java/") || name.startsWith("javax/") || name.startsWith("jdk/")) {
                try(InputStream in = ClassLoader.getPlatformClassLoader().getResourceAsStream(resource)) {
                    if(in != null) h = parse(in, name);
                }
            }
            if (h == null) for (ZipFile jar : jars) {
                ZipEntry e = jar.getEntry(resource);
                if (e != null) {
                    if (h != null) throw new IOException("Duplicate classpath definition: " + name);
                    if (e.getSize() > Archive.MAX_ENTRY) throw new IOException("Classpath class too large: " + name);
                    try(InputStream in = jar.getInputStream(e)) { h = parse(in, name); }
                }
            }
            cache.put(name, Optional.ofNullable(h)); return h;
        }
        private Header parse(InputStream in, String name) throws IOException {
            byte[] b = in.readNBytes(Archive.MAX_ENTRY + 1);
            if (b.length > Archive.MAX_ENTRY) throw new IOException("Oversized class");
            requireRuntimeVersion(b, name);
            try {
                ClassReader r = new ClassReader(b);
                if (!r.getClassName().equals(name)) throw new IOException("Classpath name mismatch: " + name);
                Map<String,Integer> methods = new HashMap<>(), fields = new HashMap<>();
                r.accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) { if (methods.put(n + "\0" + d, a) != null && strictSelected)
                        throw new IllegalArgumentException("Duplicate method declaration"); return null; }
                    @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) { if (fields.put(n + "\0" + d, a) != null && strictSelected)
                        throw new IllegalArgumentException("Duplicate field declaration"); return null; }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return new Header(r.getAccess(), r.getSuperName(),r.getInterfaces(),methods,fields);
            } catch (RuntimeException e) { throw new IOException("Unparseable classpath class: " + name,e); }
        }
        @Override public void close() throws IOException { IOException failure=null; for (var j : jars) try { j.close(); } catch(IOException e) {failure=e;} if(failure!=null) throw failure; }
    }
}
