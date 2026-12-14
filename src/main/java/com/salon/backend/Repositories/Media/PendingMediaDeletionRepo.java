package com.salon.backend.Repositories.Media;

import com.salon.backend.Entities.media.MediaResourceType;
import com.salon.backend.Entities.media.PendingMediaDeletion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PendingMediaDeletionRepo extends JpaRepository<PendingMediaDeletion, Long> {
    Optional<PendingMediaDeletion> findByPublicIdAndResourceType(String publicId, MediaResourceType resourceType);

    List<PendingMediaDeletion> findTop25ByNextAttemptAtLessThanEqualOrderByCreatedAtAsc(LocalDateTime now);
}
