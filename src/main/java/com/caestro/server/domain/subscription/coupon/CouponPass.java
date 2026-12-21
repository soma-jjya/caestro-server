package com.caestro.server.domain.subscription.coupon;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "pro_coupon_passes", uniqueConstraints =
        @UniqueConstraint(columnNames = {"user_id", "coupon_id"}))
class CouponPass {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "user_id", nullable = false) Long userId;
    @ManyToOne(optional = false, fetch = FetchType.EAGER) @JoinColumn(name = "coupon_id") Coupon coupon;
    @Column(nullable = false) Instant claimedAt;
    Instant usedAt;
    Instant expiresAt;
}
