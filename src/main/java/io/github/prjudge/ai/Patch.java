package io.github.prjudge.ai;

import io.github.prjudge.ReviewSession;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The bot handles patch text only. File names are labels, never paths to open. */
public record Patch(String file, String text, String previousFile, Kind kind) {
    public enum Kind { TEXT, BINARY_IMAGE, INCOMPLETE }
    static final int LOCAL_LIMIT_BYTES = 48 * 1024;
    private static final Pattern HUNK = Pattern.compile(
            "@@ -\\d+(?:,(\\d{1,9}))? \\+\\d+(?:,(\\d{1,9}))? @@.*");
    private static final Pattern FILE = Pattern.compile("(?m)^diff --git a/[^\\n]+ b/([^\\n]+)\\n");

    public Patch(String file, String text) {
        this(file, text, "", text.isBlank() ? Kind.INCOMPLETE : Kind.TEXT);
    }

    public Patch {
        if (kind == Kind.BINARY_IMAGE && (!text.isEmpty() || !isImagePath(file))) {
            throw new IllegalArgumentException("Invalid binary exclusion");
        }
        // GitHub and git may attach different symbol names to the same hunk.
        text = text.replaceAll("(?m)^(@@ [^@\\n]+ @@).*", "$1").replaceFirst("\\r?\\n\\z", "");
        validateName(file);
        if (!previousFile.isEmpty()) validateName(previousFile);
    }

    private static void validateName(String file) {
        if (file.isBlank() || file.length() > 512 || file.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid file name");
        }
    }

    public static Patch fromGitHub(String file, String patch, int additions, int deletions) {
        if (patch == null && additions == 0 && deletions == 0 && isImagePath(file)) {
            return new Patch(file, "", "", Kind.BINARY_IMAGE);
        }
        if (patch == null || !completeHunks(patch)
                || count(patch, "+") != additions || count(patch, "-") != deletions) {
            return new Patch(file, "");
        }
        return new Patch(file, patch);
    }

    private static boolean completeHunks(String text) {
        int oldRemaining = 0;
        int newRemaining = 0;
        boolean started = false;
        for (var line : text.lines().toList()) {
            if (line.startsWith("@@ ")) {
                var header = HUNK.matcher(line);
                if (oldRemaining != 0 || newRemaining != 0 || !header.matches()) return false;
                oldRemaining = header.group(1) == null ? 1 : Integer.parseInt(header.group(1));
                newRemaining = header.group(2) == null ? 1 : Integer.parseInt(header.group(2));
                started = true;
            } else if (line.startsWith("+")) newRemaining--;
            else if (line.startsWith("-")) oldRemaining--;
            else if (line.startsWith(" ")) {
                oldRemaining--;
                newRemaining--;
            } else if (!line.equals("\\ No newline at end of file")) return false;
            if (oldRemaining < 0 || newRemaining < 0) return false;
        }
        return started && oldRemaining == 0 && newRemaining == 0;
    }

    private static long count(String patch, String prefix) {
        return patch.lines().filter(line -> line.startsWith(prefix)).count();
    }

    public Patch renamedFrom(String path) {
        return new Patch(file, text, path, kind);
    }

    // File identity and hunk offsets can change without changing the actual edits.
    String editHash() {
        var edits = text.lines().filter(line -> line.startsWith("+") || line.startsWith("-")).toList();
        var raw = ReviewSession.digest(edits.isEmpty() ? List.of(text) : edits);
        // Keep raw edits for renames and readability. Behavioral rechecks also compare code.
        return raw + ":" + behaviorHash(edits);
    }

    private String behaviorHash(List<String> edits) {
        return ReviewSession.digest(edits.stream().map(this::codeEdit)
                .filter(line -> line.length() > 1)
                .filter(line -> !line.substring(1).matches("(?://|#|/\\*|\\*).*"))
                .toList());
    }

    private String codeEdit(String line) {
        String content = line.substring(1);
        // Avoid treating URL literals as comments or discarding significant Python indentation.
        if (file.endsWith(".java") || file.endsWith(".js") || file.endsWith(".ts")) {
            int comment = content.indexOf("//");
            if (comment >= 0 && !content.substring(0, comment).contains("\"")
                    && !content.substring(0, comment).contains("'")) content = content.substring(0, comment);
            content = content.stripLeading();
        }
        return line.substring(0, 1) + content.stripTrailing();
    }

    boolean hasBehaviorChange(String prior) {
        String now = editHash();
        String code = now.substring(now.indexOf(':') + 1);
        if (prior == null) return !code.equals(behaviorHash(List.of()));
        return prior.contains(":") && !prior.endsWith(":" + code);
    }

    public boolean image() {
        return kind == Kind.BINARY_IMAGE;
    }

    public static boolean isImagePath(String file) {
        return file.matches("(?i).+\\.(png|jpg|jpeg|gif|webp)");
    }

    int sizeBytes() {
        return file.getBytes(UTF_8).length + text.getBytes(UTF_8).length;
    }

    public static List<Patch> readGitDiff(InputStream input) throws IOException {
        return readGitDiff(input, LOCAL_LIMIT_BYTES);
    }

    static List<Patch> readGitDiff(InputStream input, int limitBytes) throws IOException {
        byte[] bytes = input.readNBytes(limitBytes + 1);
        if (bytes.length > limitBytes) throw new IOException("Diff exceeds the input limit");
        String diff = UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        var files = new ArrayList<Patch>();
        for (String part : diff.split("(?m)(?=^diff --git )")) {
            if (part.isBlank()) continue;
            var header = FILE.matcher(part);
            if (!header.lookingAt()) throw new IOException("Expected a unified Git diff");
            int start = part.indexOf("\n@@ ");
            String file = header.group(1);
            if (start < 0 && isImagePath(file) && part.lines().anyMatch(line ->
                    line.startsWith("Binary files ") && line.endsWith(" differ"))) {
                files.add(new Patch(file, "", "", Kind.BINARY_IMAGE));
            } else {
                String text = start < 0 ? "" : part.substring(start + 1);
                files.add(new Patch(file, completeHunks(text) ? text : ""));
            }
        }
        return List.copyOf(files);
    }
}
