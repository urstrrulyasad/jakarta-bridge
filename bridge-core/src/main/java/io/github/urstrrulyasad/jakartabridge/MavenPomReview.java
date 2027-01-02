package io.github.urstrrulyasad.jakartabridge;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Review embedded POM declarations without evaluating a Maven model, loading a build, or changing metadata. */
public record MavenPomReview(String inputSha256, List<String> archiveBlockers, List<Descriptor> descriptors) {
    private static final String PREFIX = "META-INF/maven/";
    private static final String POM = "http://maven.apache.org/POM/4.0.0";
    private static final Pattern ENTRY = Pattern.compile("META-INF/maven/[A-Za-z0-9_.-]{1,120}/[A-Za-z0-9_.-]{1,120}/pom\\.xml");
    private static final Pattern LITERAL = Pattern.compile("[A-Za-z0-9_.+-]{1,120}");
    private static final Pattern XML_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,80}");
    private static final Pattern DEPENDENCY = Pattern.compile("project/(?:profiles/profile/)?(?:dependencyManagement/)?dependencies/dependency");
    private static final Pattern PLUGIN_DEPENDENCY = Pattern.compile("project/(?:profiles/profile/)?build/(?:pluginManagement/)?plugins/plugin/dependencies/dependency");
    private static final int MAX_POMS = 32, MAX_BYTES = 256 * 1024, MAX_REFERENCES = 512, MAX_NODES = 20_000;

    public record Reference(String location, String kind, String groupId, String artifactId,
                            String declaredVersion, String declaredScope, String guidance) {}
    public record Descriptor(String entry, boolean inspected, boolean mappedLegacyText,
                             List<Reference> references, String issue) {
        public Descriptor { references = List.copyOf(references); }
    }
    public MavenPomReview {
        archiveBlockers = List.copyOf(archiveBlockers);
        descriptors = List.copyOf(descriptors);
    }

    /** "Complete" refers only to parsing the matching POM entries, never resolving dependencies. */
    public boolean complete() { return descriptors.stream().allMatch(Descriptor::inspected); }

    public static MavenPomReview inspect(Path input) throws IOException {
        String digest = JakartaBridge.sha256(input);
        var entries = Archive.read(input);
        var report = new JakartaBridge().inspectEntries(digest, entries, null);
        var descriptors = new ArrayList<Descriptor>();
        int refs = 0;
        for (var entry : entries) {
            String name = entry.name();
            if (!name.startsWith(PREFIX) || !name.endsWith("/pom.xml")) continue;
            if (descriptors.size() == MAX_POMS) throw new IOException("Embedded POM count limit exceeded");
            boolean legacy = JakartaBridge.legacyResourceText(new String(entry.data(), StandardCharsets.ISO_8859_1));
            if (!ENTRY.matcher(name).matches() || entry.data().length > MAX_BYTES) {
                descriptors.add(new Descriptor(name, false, legacy, List.of(), "Unsupported POM path or size"));
                continue;
            }
            Element root;
            try {
                // Shared offline XML parser: no DTD, no external entities/schema access,
                // no XInclude and bounded nesting. Maven itself is never instantiated.
                root = TagLibraryDescriptor.parse(entry.data());
                if (!"project".equals(root.getLocalName())
                        || !(root.getNamespaceURI() == null || POM.equals(root.getNamespaceURI())))
                    throw new IllegalArgumentException();
            } catch (Exception unsupported) {
                descriptors.add(new Descriptor(name, false, legacy, List.of(),
                        "Unsupported or malformed POM XML; inspect manually without loading the build"));
                continue;
            }
            Scanner scanner = new Scanner(root.getNamespaceURI());
            scanner.walk(root, "project", "project", null);
            refs += scanner.references.size();
            if (refs > MAX_REFERENCES) throw new IOException("Embedded POM reference limit exceeded");
            String issue = legacy && scanner.references.isEmpty()
                    ? "Mapped legacy text remains; locate comments or unclassified metadata manually" : null;
            descriptors.add(new Descriptor(name, true, legacy, scanner.references, issue));
        }
        if (!digest.equals(JakartaBridge.sha256(input))) throw new IOException("Input changed during POM review");
        return new MavenPomReview(digest, report.blockers(), descriptors);
    }

    private static String field(Element element, String name) {
        String value = null;
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element child) || !Objects.equals(element.getNamespaceURI(), child.getNamespaceURI()) || !name.equals(child.getLocalName())) continue;
            if (value != null) return null;
            for (Node inner = child.getFirstChild(); inner != null; inner = inner.getNextSibling())
                if (inner instanceof Element) return null;
            value = child.getTextContent().strip();
        }
        return value;
    }
    private static boolean literal(String text) { return text != null && LITERAL.matcher(text).matches(); }
    private static String display(String text) {
        return text == null || text.isBlank() ? "(not declared or ambiguous)"
                : literal(text) ? text : "(nonliteral; not resolved)";
    }
    private static boolean candidate(String text) {
        return text != null && (text.contains("javax.") || text.contains("javax/"));
    }
    private static String guidance(String group, String artifact, String kind) {
        if ("exclusion".equals(kind))
            return "Review exclusion against the intended resolved graph; do not automatically replace it";
        String key = group + ":" + artifact;
        return switch (key) {
            case "javax.servlet:servlet-api", "javax.servlet:javax.servlet-api" ->
                    "Review jakarta.servlet:jakarta.servlet-api against the intended container/API version";
            case "com.sun.mail:javax.mail", "javax.mail:mail", "javax.mail:javax.mail-api" ->
                    "Review Jakarta Mail API and compatible implementation together; no provider version inferred";
            default -> "Review declared coordinate and target requirements; no replacement inferred";
        };
    }

    private static final class Scanner {
        private final List<Reference> references = new ArrayList<>();
        private final String pomNamespace;
        private int nodes;
        private Scanner(String pomNamespace) { this.pomNamespace = pomNamespace; }
        private boolean namespace(Element element) { return Objects.equals(pomNamespace, element.getNamespaceURI()); }
        private void add(Reference row) throws IOException {
            if (references.size() == MAX_REFERENCES) throw new IOException("Embedded POM reference limit exceeded");
            references.add(row);
        }

        private void walk(Element element, String location, String shape, String parentKind) throws IOException {
            if (++nodes > MAX_NODES) throw new IOException("Embedded POM node limit exceeded");
            String kind = null;
            if (namespace(element)) {
                if (DEPENDENCY.matcher(shape).matches())
                    kind = shape.contains("/dependencyManagement/") ? "managed_dependency" : "declared_dependency";
                else if (PLUGIN_DEPENDENCY.matcher(shape).matches()) kind = "plugin_dependency";
                else if (shape.endsWith("/dependency/exclusions/exclusion") && parentKind != null)
                    kind = "exclusion";
            }
            if (kind != null) {
                String group = field(element, "groupId"), artifact = field(element, "artifactId");
                String version = field(element, "version"), scope = field(element, "scope");
                boolean unresolved = !literal(group) || !literal(artifact);
                if (unresolved || candidate(group) || candidate(artifact) || candidate(version) || candidate(scope)) {
                    add(new Reference(location, kind, display(group), display(artifact), display(version), display(scope),
                            unresolved ? "Review nonliteral or ambiguous coordinates; no expressions evaluated"
                                    : guidance(group, artifact, kind)));
                }
            }

            // No raw property values or comments in reports: a location is enough for manual review,
            // and prevents configuration values, URLs or credentials flowing into diagnostics.
            var attrs = element.getAttributes();
            for (int i = 0; i < attrs.getLength(); i++) {
                Node attr = attrs.item(i);
                if (candidate(attr.getNodeValue())) {
                    String name = attr.getLocalName();
                    add(new Reference(location + "/@" + safeName(name), "legacy_metadata",
                            null, null, null, null, "Review literal legacy-looking metadata; no value exported"));
                }
            }
            boolean leaf = true;
            for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element) { leaf = false; break; }
            }
            String last = element.getLocalName();
            if (leaf && candidate(element.getTextContent())
                    && !(parentKind != null && Set.of("groupId", "artifactId", "version", "scope").contains(last)))
                add(new Reference(location, "legacy_metadata", null, null, null, null,
                        "Review literal legacy-looking metadata; no value exported"));

            var counts = new HashMap<String,Integer>();
            for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element child)) continue;
                String name = safeName(child.getLocalName());
                int occurrence = counts.merge(name, 1, Integer::sum);
                String nextLocation = location + "/" + name + "[" + occurrence + "]";
                String nextShape = shape + "/" + name;
                // A foreign-namespace element cannot masquerade as a standard POM declaration.
                if (!namespace(child)) nextShape = shape + "/<foreign>";
                String nextKind = kind;
                if (shape.endsWith("/dependency/exclusions") && "exclusion".equals(name))
                    nextKind = parentKind;
                walk(child, nextLocation, nextShape, nextKind);
            }
        }

        private static String safeName(String name) {
            return name != null && XML_NAME.matcher(name).matches() ? name : "<other>";
        }
    }
}
