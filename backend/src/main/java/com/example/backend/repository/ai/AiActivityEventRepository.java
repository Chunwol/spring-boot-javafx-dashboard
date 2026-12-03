package com.example.backend.repository.ai;

import com.example.backend.model.ai.AiActivityEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiActivityEventRepository extends JpaRepository<AiActivityEvent, Long> {
    Optional<AiActivityEvent> findByEventKey(String eventKey);
    Page<AiActivityEvent> findByGroupIdOrderByObservedAtDesc(Long groupId, Pageable pageable);
    List<AiActivityEvent> findByMacAddressAndLockActiveTrueOrderByObservedAtDesc(String macAddress);
    List<AiActivityEvent> findByMacAddressAndReleaseRequestedAtIsNotNullAndAgentReleasedAtIsNullOrderByReleaseRequestedAtDesc(String macAddress);
}
