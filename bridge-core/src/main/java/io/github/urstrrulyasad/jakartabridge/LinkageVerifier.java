package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Static Jakarta class/member existence checks, not a JVM verifier or behavioral test. */
public final class LinkageVerifier {
    public record Findings(Set<String> missing) {
        public Findings { missing = Collections.unmodifiableSet(new TreeSet<>(missing)); }
        public boolean passed() { return missing.isEmpty(); }
    }
    record Member(String owner, String name, String desc, boolean method) {}
    record Header(String parent, String[] interfaces, Set<String> methods, Set<String> fields) {}

    public Findings verify(Path migrated, List<Path> classpath) throws IOException {
        if (classpath.size() > 256) throw new IOException("Classpath JAR limit exceeded");
        Set<String> types = new TreeSet<>(), missing = new TreeSet<>();
        var preflight=new JakartaBridge().scan(migrated);
        for (String blocker : preflight.blockers()) missing.add("Archive blocker: " + blocker);
        for (String mapping : preflight.mappings()) missing.add("Unmigrated reference: " + mapping);
        if (!missing.isEmpty()) return new Findings(missing);
        Set<Member> members = new HashSet<>();
        var entries = Archive.read(migrated);
        for (var entry : entries) {
            if (!entry.name().endsWith(".class")) continue;
            try {
                ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9) {
                    @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean iface) {
                                if (owner.startsWith("jakarta/")) members.add(new Member(owner, name, desc, true));
                            }
                            @Override public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                                if (owner.startsWith("jakarta/")) members.add(new Member(owner, name, desc, false));
                            }
                            @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... args) {
                                inspect(bootstrap);
                                for (Object arg : args) inspect(arg);
                            }
                            @Override public void visitLdcInsn(Object value) { inspect(value); }
                            private void inspect(Object value) {
                                if (value instanceof Handle h && h.getOwner().startsWith("jakarta/"))
                                    members.add(new Member(h.getOwner(),h.getName(),h.getDesc(),h.getTag() >= Opcodes.H_INVOKEVIRTUAL));
                                if (value instanceof ConstantDynamic c) {
                                    inspect(c.getBootstrapMethod());
                                    for(int i=0; i<c.getBootstrapMethodArgumentCount(); i++) inspect(c.getBootstrapMethodArgument(i));
                                }
                            }
                        };
                    }
                };
                new ClassReader(entry.data()).accept(new ClassRemapper(visitor, new Remapper(Opcodes.ASM9) {
                    @Override public String map(String n) {
                        if (n.startsWith("jakarta/")) types.add(n);
                        if (!NamespaceRules.internalName(n).equals(n)) missing.add("Unmigrated type: " + n);
                        return n;
                    }
                    @Override public Object mapValue(Object v) {
                        if (v instanceof String s && s.matches("jakarta[./][A-Za-z0-9_$./]+"))
                            types.add(s.replace('.', '/'));
                        return super.mapValue(v);
                    }
                }), 0);
            } catch (RuntimeException e) { throw new IOException("Invalid class: " + entry.name(), e); }
        }
        try (Index index = new Index(migrated, classpath)) {
            for (String type : types) if (index.find(type) == null) missing.add("Missing Jakarta class: " + type);
            for (Member member : members)
                if (!hasMember(index, member, member.owner, new HashSet<>()))
                    missing.add("Missing Jakarta " + (member.method ? "method: " : "field: ") + member.owner + "." + member.name + member.desc);
        }
        return new Findings(missing);
    }
    private static boolean hasMember(Index index, Member m, String name, Set<String> visited) throws IOException {
        if (name == null || !visited.add(name)) return false;
        if (visited.size() > 128) throw new IOException("Hierarchy limit exceeded");
        Header h = index.find(name);
        if (h == null) return false;
        if ((m.method ? h.methods : h.fields).contains(m.name + "\0" + m.desc)) return true;
        if (m.name.equals("<init>")) return false;
        if (hasMember(index,m,h.parent,visited)) return true;
        for (String iface : h.interfaces) if (hasMember(index,m,iface,visited)) return true;
        return false;
    }
    static final class Index implements Closeable {
        final List<ZipFile> jars = new ArrayList<>();
        final Map<String, Optional<Header>> cache = new HashMap<>();
        Index(Path input, List<Path> cp) throws IOException {
            try {
                var paths = new ArrayList<Path>(); paths.add(input); paths.addAll(cp);
                for (Path p : paths) {
                    if (!Files.isRegularFile(p) || Files.size(p) > Archive.MAX_TOTAL) throw new IOException("Invalid classpath JAR: " + p);
                    ZipFile zip = new ZipFile(p.toFile()); jars.add(zip);
                    if (zip.size() > Archive.MAX_ENTRIES) throw new IOException("Classpath entry limit");
                }
            } catch(IOException | RuntimeException e) { close(); throw e; }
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
            try {
                ClassReader r = new ClassReader(b);
                if (!r.getClassName().equals(name)) throw new IOException("Classpath name mismatch: " + name);
                Set<String> methods = new HashSet<>(), fields = new HashSet<>();
                r.accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) { methods.add(n + "\0" + d); return null; }
                    @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) { fields.add(n + "\0" + d); return null; }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return new Header(r.getSuperName(),r.getInterfaces(),methods,fields);
            } catch (RuntimeException e) { throw new IOException("Unparseable classpath class: " + name,e); }
        }
        @Override public void close() throws IOException { IOException failure=null; for (var j : jars) try { j.close(); } catch(IOException e) {failure=e;} if(failure!=null) throw failure; }
    }
}
