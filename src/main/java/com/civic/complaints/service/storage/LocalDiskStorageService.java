package com.civic.complaints.service.storage;

import com.civic.complaints.exception.ResourceNotFoundException;
import com.civic.complaints.repository.ComplaintAttachmentRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
@Slf4j
public class LocalDiskStorageService implements StorageService {

    private final ComplaintAttachmentRepository attachmentRepository;
    private final Clock clock;

    @Value("${app.storage.upload-dir:./uploads}")
    private String uploadDir;

    @Value("${app.storage.orphan-grace-minutes:60}")
    private long orphanGraceMinutes;

    private Path rootPath;

    @PostConstruct
    void initRoot() {
        this.rootPath = Paths.get(uploadDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.rootPath);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to create upload storage directory: " + this.rootPath, ex);
        }
    }

    @Override
    public StoredFilePair storeComplaintPhoto(byte[] fullBytes, String extension, byte[] thumbnailWebpBytes) {
        String safeExt = extension.replaceAll("[^a-zA-Z0-9]", "");
        String fullFilename = UUID.randomUUID() + "." + safeExt;
        String thumbFilename = UUID.randomUUID() + "_thumb.webp";

        writeAtomically(fullFilename, fullBytes);
        try {
            writeAtomically(thumbFilename, thumbnailWebpBytes);
        } catch (RuntimeException ex) {
            deleteQuietly(fullFilename);
            throw ex;
        }
        return new StoredFilePair(fullFilename, thumbFilename);
    }

    @Override
    public byte[] read(String storedFilename) {
        Path path = resolveSafe(storedFilename);
        if (!Files.isRegularFile(path)) {
            throw new ResourceNotFoundException("Attachment binary not found");
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException ex) {
            throw new ResourceNotFoundException("Attachment binary unreadable");
        }
    }

    @Override
    public void deleteQuietly(String storedFilename) {
        if (storedFilename == null || storedFilename.isBlank()) {
            return;
        }
        try {
            Path path = resolveSafe(storedFilename);
            Files.deleteIfExists(path);
        } catch (Exception ex) {
            log.warn("Failed to remove stored file {}: {}", storedFilename, ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${app.storage.orphan-cleanup-rate-ms:1800000}")
    public void cleanupOrphanedFiles() {
        cleanupOrphanedFilesOlderThan(orphanGraceMinutes);
    }

    public int cleanupOrphanedFilesOlderThan(long graceMinutes) {
        if (!Files.isDirectory(rootPath)) {
            return 0;
        }
        Set<String> referenced = new HashSet<>();
        referenced.addAll(attachmentRepository.findAllStoredFilenames());
        referenced.addAll(attachmentRepository.findAllThumbnailFilenames());

        Instant cutoff = clock.instant().minus(Math.max(0, graceMinutes), ChronoUnit.MINUTES);
        int deleted = 0;

        try (Stream<Path> files = Files.list(rootPath)) {
            for (Path p : files.toList()) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                String name = p.getFileName().toString();
                if (name.endsWith(".tmp") || !referenced.contains(name)) {
                    Instant modified = Files.getLastModifiedTime(p).toInstant();
                    if (modified.isBefore(cutoff)) {
                        if (Files.deleteIfExists(p)) {
                            deleted++;
                        }
                    }
                }
            }
        } catch (IOException ex) {
            log.warn("Orphan storage cleanup failed: {}", ex.getMessage());
        }

        if (deleted > 0) {
            log.info("[STORAGE] Cleaned up {} orphaned upload file(s)", deleted);
        }
        return deleted;
    }

    private void writeAtomically(String filename, byte[] data) {
        Path target = resolveSafe(filename);
        Path temp = null;
        try {
            temp = Files.createTempFile(rootPath, "upload-", ".tmp");
            Files.write(temp, data);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {}
            }
            throw new IllegalStateException("Failed to write attachment file to disk", ex);
        }
    }

    private Path resolveSafe(String filename) {
        if (filename == null || filename.isBlank()
                || filename.contains("..")
                || filename.contains("/")
                || filename.contains("\\")) {
            throw new IllegalArgumentException("Invalid attachment path reference");
        }
        Path resolved = rootPath.resolve(filename).normalize();
        if (!resolved.startsWith(rootPath) || resolved.equals(rootPath)) {
            throw new SecurityException("Path traversal attempt rejected");
        }
        return resolved;
    }
}
