package com.ssafy.planner.external;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 로컬 개발용 파일 시스템 저장소. `ssafy.receipt.storage-dir` 아래에 키 경로 그대로 저장한다. */
@Component
public class LocalReceiptImageStorage implements ReceiptImageStorage {
    private final Path root;

    LocalReceiptImageStorage(@Value("${ssafy.receipt.storage-dir}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public void store(String storageKey, byte[] content) {
        Path target = resolve(storageKey);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
        } catch (IOException exception) {
            throw new UncheckedIOException("Receipt image could not be stored.", exception);
        }
    }

    @Override
    public Optional<byte[]> read(String storageKey) {
        try {
            return Optional.of(Files.readAllBytes(resolve(storageKey)));
        } catch (NoSuchFileException exception) {
            return Optional.empty();
        } catch (IOException exception) {
            throw new UncheckedIOException("Receipt image could not be read.", exception);
        }
    }

    @Override
    public void delete(String storageKey) {
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (IOException exception) {
            throw new UncheckedIOException("Receipt image could not be deleted.", exception);
        }
    }

    private Path resolve(String storageKey) {
        Path path = root.resolve(storageKey).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("Storage key escapes the storage root.");
        }
        return path;
    }
}
