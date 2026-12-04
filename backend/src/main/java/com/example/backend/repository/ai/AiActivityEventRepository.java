package com.example.backend.repository.ai;

import com.example.backend.model.ai.AiActivityEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AiActivityEventRepository extends JpaRepository<AiActivityEvent, Long> {
    Optional<AiActivityEvent> findByEventKey(String eventKey);
    Page<AiActivityEvent> findByGroupIdOrderByObservedAtDesc(Long groupId, Pageable pageable);
    Page<AiActivityEvent> findAllByOrderByObservedAtDesc(Pageable pageable);
    Page<AiActivityEvent> findByObservedAtBetweenOrderByObservedAtDesc(LocalDateTime from, LocalDateTime to,
                                                                     Pageable pageable);
    Page<AiActivityEvent> findByGroupIdAndObservedAtBetweenOrderByObservedAtDesc(Long groupId, LocalDateTime from,
                                                                               LocalDateTime to, Pageable pageable);

    @Query("SELECT DISTINCT e.macAddress FROM AiActivityEvent e WHERE e.lockActive = true")
    List<String> findLockedMacAddresses();

    List<AiActivityEvent> findByMacAddressAndLockActiveTrueOrderByObservedAtDesc(String macAddress);
    List<AiActivityEvent> findByGroupIdAndLockActiveTrue(Long groupId);
    List<AiActivityEvent> findByMacAddressAndReleaseRequestedAtIsNotNullAndAgentReleasedAtIsNullOrderByReleaseRequestedAtDesc(String macAddress);
}
