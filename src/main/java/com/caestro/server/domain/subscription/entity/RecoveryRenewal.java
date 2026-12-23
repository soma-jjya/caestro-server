package com.caestro.server.domain.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/** Only the separately approved, one-time store operation writes this receipt. No web writes. */
@Entity
@Immutable
@Table(name = "pose_recovery_renewal")
public class RecoveryRenewal {
    @Id @Column(name = "user_id")
    private Long userId;
    @Column(name = "request_id", length = 36, unique = true, nullable = false)
    private String requestId;
    @Column(name = "submitted_at_ms", nullable = false)
    private long submittedAtMs;
    @Column(name = "previous_end_ms", nullable = false)
    private long previousEndMs;
    @Column(name = "days_requested", nullable = false)
    private int daysRequested;
    @Column(name = "effective_end_ms")
    private Long effectiveEndMs;
    @Column(length = 24, nullable = false)
    private String result;
    protected RecoveryRenewal() {}

    public Long userId() { return userId; }
    public long previousEndMs() { return previousEndMs; }
    public int daysRequested() { return daysRequested; }
    public Long effectiveEndMs() { return effectiveEndMs; }
    public String result() { return result; }
}
