package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * An offline triage of an explicitly ordered, already resolved set of JARs.
 * No artifacts are downloaded, loaded into the JVM or modified.
 */
public record MigrationPlan(List<Item> artifacts, Map<String,List<Integer>> duplicateClasses) {
    public enum Action { REVIEW, MIGRATE, NO_MAPPING }
    public record Item(int index, Action action, JakartaBridge.Report report) {}

    public MigrationPlan {
        artifacts = List.copyOf(artifacts);
        var copy = new TreeMap<String,List<Integer>>();
        duplicateClasses.forEach((name, indices) -> copy.put(name, List.copyOf(indices)));
        duplicateClasses = Collections.unmodifiableMap(copy);
    }

    public boolean needsReview() {
        return !duplicateClasses.isEmpty() || artifacts.stream().anyMatch(a -> a.action() == Action.REVIEW);
    }

    /** One-based positions identify inputs without exposing local paths in reports. */
    public static MigrationPlan inspect(List<Path> paths) throws IOException {
        if (paths.isEmpty() || paths.size() > 256) throw new IOException("Expected 1 to 256 JARs");
        var bridge = new JakartaBridge();
        var items = new ArrayList<Item>();
        var owners = new HashMap<String,List<Integer>>();
        int total = 0;
        long reportBytes = 0;
        for (Path path : paths) {
            var classes = new ArrayList<String>();
            var report = bridge.scanClasses(path, classes);
            for (String mapping : report.mappings()) reportBytes += 2L * mapping.length();
            for (String blocker : report.blockers()) reportBytes += 2L * blocker.length();
            if (reportBytes > 32L * 1024 * 1024) throw new IOException("Inventory report exceeds limit");
            int index = items.size() + 1;
            Action action = !report.eligible() ? Action.REVIEW :
                    report.mappings().isEmpty() ? Action.NO_MAPPING : Action.MIGRATE;
            items.add(new Item(index, action, report));
            for (String name : classes) {
                if (++total > 200_000 || (reportBytes += 2L * name.length()) > 32L * 1024 * 1024)
                    throw new IOException("Class inventory limit exceeded");
                owners.computeIfAbsent(name, k -> new ArrayList<>()).add(index);
            }
        }
        owners.values().removeIf(indices -> indices.size() < 2);
        return new MigrationPlan(items, owners);
    }
}
