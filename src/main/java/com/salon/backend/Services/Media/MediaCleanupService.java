package com.salon.backend.Services.Media;

import com.salon.backend.Entities.media.MediaResourceType;
import com.salon.backend.Entities.media.PendingMediaDeletion;
import com.salon.backend.Repositories.Media.PendingMediaDeletionRepo;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class MediaCleanupService {

    private final MediaStorageService storageService;
    private final PendingMediaDeletionRepo pendingDeletionRepo;

    @Transactional
    public void queue(String publicId, MediaResourceType resourceType) {
        if (publicId == null || publicId.isBlank() || resourceType == null
                || pendingDeletionRepo.findByPublicIdAndResourceType(publicId, resourceType).isPresent()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        PendingMediaDeletion pending = new PendingMediaDeletion();
        pending.setPublicId(publicId);
        pending.setResourceType(resourceType);
        pending.setCreatedAt(now);
        pending.setNextAttemptAt(now);
        pendingDeletionRepo.save(pending);
    }

    public void queueAfterRollback(MediaUploadResult uploaded) {
        if (uploaded == null || uploaded.publicId() == null || uploaded.resourceType() == null
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    queue(uploaded.publicId(), uploaded.resourceType());
                }
            }
        });
    }

    @Scheduled(fixedDelayString = "${salon.media.cleanup-delay-ms:300000}")
    @Transactional
    public void retryPendingDeletions() {
        for (PendingMediaDeletion pending : pendingDeletionRepo
                .findTop25ByNextAttemptAtLessThanEqualOrderByCreatedAtAsc(LocalDateTime.now())) {
            try {
                if (storageService.delete(pending.getPublicId(), pending.getResourceType().name().toLowerCase()).isSuccess()) {
                    pendingDeletionRepo.delete(pending);
                } else {
                    defer(pending);
                }
            } catch (RuntimeException ignored) {
                defer(pending);
            }
        }
    }

    private void defer(PendingMediaDeletion pending) {
        int attempts = pending.getAttempts() + 1;
        pending.setAttempts(attempts);
        pending.setNextAttemptAt(LocalDateTime.now().plusMinutes(1L << Math.min(attempts, 6)));
    }
}
