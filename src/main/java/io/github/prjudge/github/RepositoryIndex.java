package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Inspect committed objects only. The graph is an aid to navigation, never proof of isolation. */
record RepositoryIndex(String commit, String policyVersion, Map<String, String> fileHashes,
                       Map<String, List<String>> dependencies, String dependencyHash) {
    private static final int MAX_TREE_BYTES = 4 * 1024 * 1024;
    private static final long MAX_SOURCE_BYTES = 32L * 1024 * 1024;
    private static final int MAX_EDGES = 30_000;
    private static final Pattern JS_IMPORT = Pattern.compile(
            "(?:\\bfrom\\s*|\\bimport\\s*\\(?\\s*)['\"](\\.{1,2}/[^'\"\\r\\n]+)['\"]");
    private static final Pattern JAVA_TYPE = Pattern.compile("\\b[A-Z][A-Za-z0-9_$]*\\b");

    static RepositoryIndex inspect(Path checkout, String commit, String policy) throws IOException, InterruptedException {
        if (!commit.matches("[0-9a-f]{40}")) throw new IOException("Expected commit SHA");
        var hashes = new TreeMap<String, String>();
        var sources = new TreeMap<String, Integer>();
        long total = 0;
        var git = command(checkout, "ls-tree", "-rlz", commit);
        try (var input = git.getInputStream()) {
            var data = input.readNBytes(MAX_TREE_BYTES + 1);
            if (data.length > MAX_TREE_BYTES) throw new IOException("Tree too large");
            for (String entry : new String(data, UTF_8).split("\\x00")) {
                int tab = entry.indexOf('\t');
                if (tab < 0) throw new IOException("Invalid tree");
                var fields = entry.substring(0, tab).split(" +");
                String path = entry.substring(tab + 1);
                if (hashes.put(path, fields[2]) != null) throw new IOException("Duplicate path");
                if (!fields[0].startsWith("100") || !(path.endsWith(".js") || path.endsWith(".java"))) continue;
                int length = Integer.parseInt(fields[3]);
                total += length;
                if (total > MAX_SOURCE_BYTES) throw new IOException("Source index too large");
                sources.put(path, length);
            }
            if (git.waitFor() != 0) throw new IOException("Missing revision");
        } finally {
            git.destroyForcibly();
        }

        var graph = graph(checkout, hashes, sources);
        return new RepositoryIndex(commit, policy, hashes, graph, ReviewSession.digest(List.of(hashes, graph)));
    }

    private static Process command(Path directory, String... args) throws IOException {
        var command = new ArrayList<>(List.of("git", "--no-replace-objects", "--no-pager"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("GIT_NO_LAZY_FETCH", "1");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        return builder.start();
    }

    private static Map<String, List<String>> graph(Path checkout, Map<String, String> hashes, Map<String, Integer> sources)
            throws IOException, InterruptedException {
        var types = new HashMap<String, List<String>>();
        for (String path : sources.keySet()) {
            if (path.endsWith(".java")) {
                String name = Path.of(path).getFileName().toString().replace(".java", "");
                types.computeIfAbsent(name, key -> new ArrayList<>()).add(path);
            }
        }
        var graph = new TreeMap<String, List<String>>();
        int edges = 0;
        var git = command(checkout, "cat-file", "--batch");
        try (var input = new BufferedInputStream(git.getInputStream())) {
            try (var requests = git.getOutputStream()) {
                for (var file : sources.entrySet()) {
                    String path = file.getKey();
                    String hash = hashes.get(path);
                    requests.write((hash + "\n").getBytes(UTF_8));
                    requests.flush();
                    byte[] header = (hash + " blob " + file.getValue() + "\n").getBytes(UTF_8);
                    if (!Arrays.equals(header, input.readNBytes(header.length))) throw new IOException("Unexpected object");
                    String code = new String(input.readNBytes(file.getValue()), UTF_8);
                    if (input.read() != '\n') throw new IOException("Truncated blob");
                    var links = references(path, code, types, hashes.keySet());
                    edges += links.size();
                    if (edges > MAX_EDGES) throw new IOException("Too many references");
                    graph.put(path, links);
                }
            }
            if (git.waitFor() != 0) throw new IOException("Incomplete index");
        } finally {
            git.destroyForcibly();
        }
        return graph;
    }

    private static List<String> references(String path, String code, Map<String, List<String>> types, Set<String> files) {
        var targets = new TreeSet<String>();
        if (path.endsWith(".java")) {
            var matcher = JAVA_TYPE.matcher(code);
            while (matcher.find()) targets.addAll(types.getOrDefault(matcher.group(), List.of()));
        } else {
            var matcher = JS_IMPORT.matcher(code);
            while (matcher.find()) {
                String target = Path.of(path).resolveSibling(matcher.group(1)).normalize().toString();
                if (files.contains(target)) targets.add(target);
            }
        }
        targets.remove(path);
        return List.copyOf(targets);
    }
}
