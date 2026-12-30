package io.github.prjudge.ai;

import io.github.prjudge.ReviewSession;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The bot handles patch text only. File names are labels, never paths to open. */
public record Patch(String file, String text, String previousFile) {
    static final int LOCAL_LIMIT_BYTES = 48 * 1024;
    private static final Pattern FILE = Pattern.compile("(?m)^diff --git a/[^\\n]+ b/([^\\n]+)\\n");

    public Patch(String file, String text) {
        this(file, text, "");
    }

    public Patch {
        // GitHub and git may attach different symbol names to the same hunk.
        text = text.replaceAll("(?m)^(@@ [^@\\n]+ @@).*", "$1").stripTrailing();
        validateName(file);
        if (!previousFile.isEmpty()) validateName(previousFile);
    }

    private static void validateName(String file) {
        if (file.isBlank() || file.length() > 512 || file.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid file name");
        }
    }

    public static Patch fromGitHub(String file, String patch, int additions, int deletions) {
        if (patch == null || count(patch, "+") != additions || count(patch, "-") != deletions) {
            return new Patch(file, "");
        }
        return new Patch(file, patch);
    }

    private static long count(String patch, String prefix) {
        return patch.lines().filter(line -> line.startsWith(prefix)).count();
    }

    public Patch renamedFrom(String path) {
        return new Patch(file, text, path);
    }

    // File identity and hunk offsets can change without changing the actual edits.
    String editHash() {
        var edits = text.lines().filter(line -> line.startsWith("+") || line.startsWith("-")).toList();
        return ReviewSession.digest(edits.isEmpty() ? List.of(text) : edits);
    }

    public boolean image() {
        return text.isEmpty() && isImagePath(file);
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
        String diff = new String(bytes, UTF_8);
        var files = new ArrayList<Patch>();
        for (String part : diff.split("(?m)(?=^diff --git )")) {
            if (part.isBlank()) continue;
            var header = FILE.matcher(part);
            if (!header.lookingAt()) throw new IOException("Expected a unified Git diff");
            int start = part.indexOf("\n@@ ");
            files.add(new Patch(header.group(1), start < 0 ? "" : part.substring(start + 1).stripTrailing()));
        }
        return List.copyOf(files);
    }
}
