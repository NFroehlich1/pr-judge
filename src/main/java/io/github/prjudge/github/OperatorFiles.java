package io.github.prjudge.github;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static io.github.prjudge.Json.MAPPER;
import static java.nio.file.StandardCopyOption.*;

/** Only operator-owned files may provide evidence. Use bounded reads and atomic replacement. */
final class OperatorFiles {
    static final int MAX_BYTES = 1024 * 1024;

    private OperatorFiles() {}

    static void requirePrivateDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) ||
                !Files.getPosixFilePermissions(directory).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("Use a private operator directory");
        }
    }

    static <T> T read(Path file, Class<T> type) throws IOException {
        return read(file, type, MAX_BYTES);
    }

    static <T> T read(Path file, Class<T> type, int limit) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > limit) {
            throw new IOException("Invalid operator state");
        }
        var data = MAPPER.readValue(Files.readAllBytes(file), type);
        if (data == null) throw new IOException("Missing operator state");
        return data;
    }

    static void write(Path file, byte[] data) throws IOException {
        var temp = Files.createTempFile(file.getParent(), "review-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(temp, data);
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
