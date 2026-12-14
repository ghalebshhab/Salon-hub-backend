package com.salon.backend.Services.Media;

import com.salon.backend.DTOs.ApiResponse;
import com.salon.backend.Entities.media.MediaResourceType;
import com.salon.backend.Entities.media.PendingMediaDeletion;
import com.salon.backend.Repositories.Media.PendingMediaDeletionRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MediaCleanupServiceTest {

    @Mock private MediaStorageService storageService;
    @Mock private PendingMediaDeletionRepo pendingDeletionRepo;
    @InjectMocks private MediaCleanupService service;

    @Test
    void queuePersistsOnlyOneDurableRecordPerAsset() {
        when(pendingDeletionRepo.findByPublicIdAndResourceType("salonhub/old-cover", MediaResourceType.IMAGE))
                .thenReturn(Optional.empty());

        service.queue("salonhub/old-cover", MediaResourceType.IMAGE);

        ArgumentCaptor<PendingMediaDeletion> captured = ArgumentCaptor.forClass(PendingMediaDeletion.class);
        verify(pendingDeletionRepo).save(captured.capture());
        PendingMediaDeletion pending = captured.getValue();
        assertEquals("salonhub/old-cover", pending.getPublicId());
        assertEquals(MediaResourceType.IMAGE, pending.getResourceType());
        assertEquals(0, pending.getAttempts());
        assertNotNull(pending.getCreatedAt());
        assertEquals(pending.getCreatedAt(), pending.getNextAttemptAt());
    }

    @Test
    void queueDoesNotDuplicateExistingAssetOrPersistInvalidInput() {
        when(pendingDeletionRepo.findByPublicIdAndResourceType("salonhub/old-cover", MediaResourceType.IMAGE))
                .thenReturn(Optional.of(new PendingMediaDeletion()));

        service.queue("salonhub/old-cover", MediaResourceType.IMAGE);
        service.queue(" ", MediaResourceType.IMAGE);
        service.queue("salonhub/old-cover", null);

        verify(pendingDeletionRepo, never()).save(any());
    }

    @Test
    void successfulRetryRemovesTheQueueRecord() {
        PendingMediaDeletion pending = pending(MediaResourceType.VIDEO);
        when(pendingDeletionRepo.findTop25ByNextAttemptAtLessThanEqualOrderByCreatedAtAsc(any(LocalDateTime.class)))
                .thenReturn(List.of(pending));
        when(storageService.delete("salonhub/old-cover", "video"))
                .thenReturn(ApiResponse.success("Deleted", null));

        service.retryPendingDeletions();

        verify(pendingDeletionRepo).delete(pending);
    }

    @Test
    void failedRetryIsKeptWithBoundedBackoff() {
        PendingMediaDeletion pending = pending(MediaResourceType.IMAGE);
        LocalDateTime before = LocalDateTime.now();
        when(pendingDeletionRepo.findTop25ByNextAttemptAtLessThanEqualOrderByCreatedAtAsc(any(LocalDateTime.class)))
                .thenReturn(List.of(pending));
        when(storageService.delete("salonhub/old-cover", "image"))
                .thenReturn(ApiResponse.error("Unavailable"));

        service.retryPendingDeletions();

        assertEquals(1, pending.getAttempts());
        assertTrue(pending.getNextAttemptAt().isAfter(before));
        verify(pendingDeletionRepo, never()).delete(any());
    }

    @Test
    void rolledBackUploadIsQueuedAfterTransactionCompletion() {
        MediaUploadResult uploaded = new MediaUploadResult("https://res.cloudinary.com/demo/image/upload/work.jpg",
                "salonhub/uncommitted-work", MediaResourceType.IMAGE, 400, 400, 100L, null);
        when(pendingDeletionRepo.findByPublicIdAndResourceType(uploaded.publicId(), uploaded.resourceType()))
                .thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.queueAfterRollback(uploaded);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(pendingDeletionRepo).save(argThat(pending -> uploaded.publicId().equals(pending.getPublicId())
                && uploaded.resourceType() == pending.getResourceType()));
    }

    private PendingMediaDeletion pending(MediaResourceType resourceType) {
        PendingMediaDeletion pending = new PendingMediaDeletion();
        pending.setPublicId("salonhub/old-cover");
        pending.setResourceType(resourceType);
        pending.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        pending.setNextAttemptAt(LocalDateTime.now().minusSeconds(1));
        return pending;
    }
}
