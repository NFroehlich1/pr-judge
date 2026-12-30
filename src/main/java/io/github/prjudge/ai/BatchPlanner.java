package io.github.prjudge.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Keep files whole for scoring. Only the extra interaction check uses excerpts. */
enum BatchPlanner {
    PULL_REQUEST(4), BASELINE(15);

    private final int maxBatches;
    static final int BATCH_BYTES = 64 * 1024;
    // Reserve output space for file assessments alongside the full catalogue.
    private static final int MAX_PRIMARY_FILES = 40;
    private static final int MIN_EXCERPT_BYTES = 64;

    BatchPlanner(int maxBatches) {
        this.maxBatches = maxBatches;
    }

    int maxBytes() {
        return maxBatches * BATCH_BYTES;
    }

    boolean canRequestContext(int requests) {
        return this == PULL_REQUEST && requests <= maxBatches;
    }

    void requireCapacity(int count) throws ReviewBatch.Limit {
        if (count > maxBatches) {
            throw new ReviewBatch.Limit("Review exceeds the limit of " + maxBatches + " primary batches.");
        }
    }

    List<List<Patch>> group(List<Patch> source, Map<String, List<String>> links) throws ReviewBatch.Limit {
        if (source.size() <= MAX_PRIMARY_FILES && bytes(source) <= BATCH_BYTES) return List.of(source);
        var families = new LinkedHashMap<String, List<Patch>>();
        for (Patch patch : source) {
            if (patch.sizeBytes() > BATCH_BYTES) {
                throw new ReviewBatch.Limit("A single file patch exceeds 64 KiB. Split that file's change.");
            }
            families.computeIfAbsent(family(patch.file()), key -> new ArrayList<>()).add(patch);
        }
        var groups = new ArrayList<List<Patch>>();
        for (var family : families.values()) {
            if (family.size() <= MAX_PRIMARY_FILES && bytes(family) <= BATCH_BYTES) groups.add(family);
            else family.forEach(patch -> groups.add(List.of(patch)));
        }
        // Pack large related groups first so small supporting files can fill the gaps.
        groups.sort(Comparator.comparingInt(BatchPlanner::bytes).reversed());
        var batches = new ArrayList<List<Patch>>();
        for (var group : groups) {
            int size = bytes(group);
            var destination = batches.stream().filter(batch -> batch.size() + group.size() <= MAX_PRIMARY_FILES
                    && bytes(batch) + size <= BATCH_BYTES)
                    .findFirst().orElse(null);
            if (destination == null) {
                requireCapacity(batches.size() + 1);
                destination = new ArrayList<>();
                batches.add(destination);
            }
            destination.addAll(group);
        }
        if (!links.isEmpty()) alignCallers(batches, links);
        return batches;
    }

    // Only move a caller when more of its changed dependencies fit alongside it.
    // The graph never adds a file, drops a review or opens another batch.
    private static void alignCallers(List<List<Patch>> batches, Map<String, List<String>> links) {
        var location = new HashMap<String, Integer>();
        var sizes = new int[batches.size()];
        for (int i = 0; i < batches.size(); i++) {
            for (var file : batches.get(i)) location.put(file.file(), i);
            sizes[i] = bytes(batches.get(i));
        }
        var files = batches.stream().flatMap(List::stream).toList();
        for (var file : files) {
            var dependencies = links.get(file.file());
            if (dependencies == null || dependencies.isEmpty()) continue;
            int from = location.get(file.file());
            if (batches.get(from).size() == 1) continue;
            var counts = new int[batches.size()];
            for (String path : dependencies) {
                var group = location.get(path);
                if (group != null) counts[group]++;
            }
            int best = from;
            int size = file.sizeBytes();
            for (int i = 0; i < batches.size(); i++) {
                if (counts[i] > counts[best] && batches.get(i).size() < MAX_PRIMARY_FILES
                        && sizes[i] + size <= BATCH_BYTES) best = i;
            }
            if (best == from) continue;
            batches.get(from).remove(file);
            batches.get(best).add(file);
            location.put(file.file(), best);
            sizes[from] -= size;
            sizes[best] += size;
        }
    }

    private static String family(String file) {
        String extension = file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return switch (extension) {
            case "js", "ts", "jsx", "tsx", "html", "css", "vue", "svelte" -> "web";
            case "java", "kt", "scala", "sql" -> "jvm-data";
            default -> extension;
        };
    }

    private static int bytes(List<Patch> files) {
        return files.stream().mapToInt(Patch::sizeBytes).sum();
    }

    // Give every path a share, then reuse space left over by short patches.
    static List<Patch> context(List<Patch> source, int budgetBytes) throws ReviewBatch.Limit {
        int available = budgetBytes;
        for (var patch : source) available -= patch.file().getBytes(UTF_8).length;
        if (available < source.size() * MIN_EXCERPT_BYTES) throw new ReviewBatch.Limit("Paths exceed the interaction check budget.");
        var ordered = source.stream().sorted(Comparator.comparingInt(p -> p.text().length())).toList();
        var result = new ArrayList<Patch>();
        for (var patch : ordered) {
            int allowance = available / (source.size() - result.size());
            String text = excerpt(patch.text(), allowance);
            available -= text.getBytes(UTF_8).length;
            result.add(new Patch(patch.file(), text));
        }
        return result;
    }

    private static String excerpt(String text, int allowance) {
        byte[] bytes = text.getBytes(UTF_8);
        if (bytes.length <= allowance) return text;
        String marker = "\n[excerpt ends]";
        int end = allowance - marker.length();
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return new String(bytes, 0, end, UTF_8) + marker;
    }
}
