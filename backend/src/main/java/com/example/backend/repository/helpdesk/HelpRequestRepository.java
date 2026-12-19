package com.example.backend.repository.helpdesk;

import com.example.backend.model.helpdesk.HelpRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface HelpRequestRepository extends JpaRepository<HelpRequest, Long> {

    @Query("SELECT r FROM HelpRequest r WHERE (:status IS NULL OR r.status = :status)"
            + " AND (:groupId IS NULL OR r.groupId = :groupId) ORDER BY r.createdAt DESC, r.id DESC")
    List<HelpRequest> search(@Param("status") String status, @Param("groupId") Long groupId, Pageable pageable);

    List<HelpRequest> findTop20ByMacAddressAndSourceAndCreatedAtAfterOrderByCreatedAtDesc(String macAddress,
                                                                                       String source,
                                                                                       LocalDateTime after);

    long countByMacAddressAndSourceAndCreatedAtAfter(String macAddress, String source, LocalDateTime after);

    boolean existsByMacAddressAndFingerprintAndStatus(String macAddress, String fingerprint, String status);

    boolean existsByMacAddressAndFingerprintAndCreatedAtAfter(String macAddress, String fingerprint,
                                                             LocalDateTime after);
}
