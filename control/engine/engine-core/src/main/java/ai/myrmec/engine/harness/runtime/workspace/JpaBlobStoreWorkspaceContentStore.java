// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.spi.storage.BlobNotFoundException;
import ai.myrmec.engine.spi.storage.BlobStore;
import ai.myrmec.engine.spi.storage.StoredBlob;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JpaBlobStoreWorkspaceContentStore implements WorkspaceContentStore {

    private final WorkspaceContentBlobRepository repository;
    private final BlobStore blobStore;
    private final long ttlSeconds;

    public JpaBlobStoreWorkspaceContentStore(
            WorkspaceContentBlobRepository repository,
            BlobStore blobStore,
            @Value("${myrmec.workspace.content.ttl-seconds:900}") long ttlSeconds) {
        this.repository = repository;
        this.blobStore = blobStore;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public WorkspaceContentBlob put(UUID sessionId, byte[] bytes, WorkspaceContentUploadCommand command) {
        if (bytes == null) {
            throw new BadRequestException("Workspace content bytes must not be null");
        }

        UUID contentId = UUID.randomUUID();
        String key = "workspace-content/" + contentId;
        StoredBlob stored = blobStore.put(key, bytes, command.mediaType());

        WorkspaceContentBlob row = new WorkspaceContentBlob();
        row.setContentId(contentId);
        row.setSessionId(sessionId);
        row.setStorageKey(stored.key());
        row.setSizeBytes(stored.sizeBytes());
        row.setSha256(stored.sha256());
        row.setMediaType(command.mediaType());
        row.setBinary(command.isBinary());
        row.setTruncated(command.truncated());
        row.setExpiresAt(Instant.now().plusSeconds(ttlSeconds));
        row.setFormatVersion(1);
        return repository.save(row);
    }

    @Override
    public Payload load(UUID contentId) {
        WorkspaceContentBlob row = repository.findById(contentId)
                .orElseThrow(() -> ResourceNotFoundException.of("WorkspaceContentBlob", contentId));

        if (!row.getExpiresAt().isAfter(Instant.now())) {
            throw ResourceNotFoundException.of("WorkspaceContentBlob", contentId);
        }

        byte[] bytes;
        try {
            bytes = blobStore.get(row.getStorageKey());
        } catch (BlobNotFoundException e) {
            throw ResourceNotFoundException.of("WorkspaceContentBlob", contentId);
        }

        if (bytes.length != row.getSizeBytes() || !sha256(bytes).equals(row.getSha256())) {
            throw new BadRequestException("Workspace content hash/size mismatch");
        }

        return new Payload(bytes, row);
    }

    @Override
    public void delete(WorkspaceContentBlob row) {
        blobStore.delete(row.getStorageKey());
        repository.delete(row);
    }

    @Override
    public void deleteExpired(Instant now) {
        repository.findByExpiresAtBefore(now).forEach(this::delete);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
