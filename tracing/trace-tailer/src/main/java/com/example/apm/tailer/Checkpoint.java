package com.example.apm.tailer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 已上报到的日志位置。 */
final class Checkpoint {
    static final long NONE = -1;
    private final Path file;

    Checkpoint(Path file) {
        this.file = file;
    }

    long load() throws IOException {
        return Files.exists(file) ? Long.parseLong(Files.readString(file).trim()) : NONE;
    }

    void save(long position) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(temporary, Long.toString(position));
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
