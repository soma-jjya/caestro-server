package com.caestro.server.domain.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.ZoneId;

/**
 * One row per account present at the outage cutoff, including guests. Only the
 * deployment snapshot creates rows. Opening the app can never add a new account.
 * None of these fields are purchase receipts or change subscription renewal.
 */
@Entity
@Table(name = "pose_recovery_month")
public class RecoveryMonth {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Id
    @Column(name = "user_id")
    private Long userId;
    @Column(name = "store_subscription_id", updatable = false)
    private Long storeSubscriptionId;
    @Column(name = "opened_at_ms")
    private Long openedAtMs;
    @Column(name = "ends_at_ms")
    private Long endsAtMs;

    protected RecoveryMonth() {}

    public boolean reservedForStore() { return storeSubscriptionId != null; }
    public boolean unopened() { return openedAtMs == null; }

    public void openOnce(long now) {
        if (reservedForStore()) throw new IllegalStateException("Store subscriber");
        if (unopened()) {
            openedAtMs = now;
            endsAtMs = Instant.ofEpochMilli(now).atZone(SEOUL).plusMonths(1).toInstant().toEpochMilli();
        }
    }

    public Long openedAtMs() { return openedAtMs; }
    public Long endsAtMs() { return endsAtMs; }
}
