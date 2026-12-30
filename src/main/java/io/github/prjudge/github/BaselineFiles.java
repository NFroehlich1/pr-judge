package io.github.prjudge.github;

import io.github.prjudge.ai.Patch;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Present committed text as additions to the empty tree, without invoking diff drivers. */
final class BaselineFiles {
    private static final byte[] PNG_HEADER = HexFormat.of().parseHex("89504e470d0a1a0a");
    private static final byte[] JPEG_HEADER = HexFormat.of().parseHex("ffd8ff");
    private final List<Patch> patches = new ArrayList<>();
    private final Map<String, String> exclusions = new TreeMap<>();

    void add(String path, byte[] bytes) throws IOException {
        if (bytes.length == 0) {
            exclusions.put(path, "Empty file");
            return;
        }
        if (Patch.isImagePath(path) && isImage(bytes)) {
            exclusions.put(path, "Binary image");
            return;
        }
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (text.indexOf('\0') >= 0 || text.startsWith("version https://git-lfs.github.com/spec/")) {
            throw new IOException("Binary content or unresolved LFS pointer");
        }
        var lines = text.lines().iterator();
        var additions = new StringBuilder(text.length());
        int count = 0;
        while (lines.hasNext()) {
            additions.append('+').append(lines.next()).append('\n');
            count++;
        }
        patches.add(new Patch(path, "@@ -0,0 +1," + count + " @@\n" + additions));
    }

    private static boolean isImage(byte[] bytes) {
        if (bytes.length < 12) return false;
        if (startsWith(bytes, PNG_HEADER) || startsWith(bytes, JPEG_HEADER)) return true;
        String header = new String(bytes, 0, 12, UTF_8);
        if (header.startsWith("GIF87a") || header.startsWith("GIF89a")) return true;
        return header.startsWith("RIFF") && header.endsWith("WEBP");
    }

    private static boolean startsWith(byte[] content, byte[] header) {
        return java.util.Arrays.equals(content, 0, header.length, header, 0, header.length);
    }

    List<Patch> patches() {
        return List.copyOf(patches);
    }

    Map<String, String> exclusions() {
        return Map.copyOf(exclusions);
    }
}
