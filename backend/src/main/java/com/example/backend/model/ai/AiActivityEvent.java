package com.example.backend.model.ai;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "ai_activity_events", indexes = {
        @Index(name = "idx_ai_activity_group_observed", columnList = "group_id, observed_at"),
        @Index(name = "idx_ai_activity_mac_lock", columnList = "mac_address, lock_active")
})
public class AiActivityEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_key", nullable = false, unique = true, length = 160)
    private String eventKey;

    @Column(name = "mac_address", nullable = false, length = 50)
    private String macAddress;

    @Column(name = "group_id")
    private Long groupId;

    @Column(name = "event_type", nullable = false, length = 40)
    private String eventType;

    @Column(name = "observed_at", nullable = false)
    private LocalDateTime observedAt;

    @Column(length = 255)
    private String hostname;

    @Column(name = "process_name", length = 255)
    private String processName;

    @Column(length = 255)
    private String domain;

    @Column(name = "search_term", length = 500)
    private String searchTerm;

    @Column(name = "lock_active", nullable = false)
    private boolean lockActive = true;

    @Column(name = "release_requested_by", length = 100)
    private String releaseRequestedBy;

    @Column(name = "release_requested_at")
    private LocalDateTime releaseRequestedAt;

    @Column(name = "agent_released_at")
    private LocalDateTime agentReleasedAt;
}
