package com.caestro.server.domain.subscription.coupon;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "pro_coupons")
class Coupon {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(nullable = false, unique = true, length = 32) String code;
    @Column(nullable = false, length = 60) String label;
    @Column(nullable = false, length = 16) String periodId;
    @Column(nullable = false) int capacity;
    @Column(nullable = false) int claimed;
    @Column(nullable = false) int activated;
    @Column(nullable = false) boolean enabled;
    @Column(nullable = false) Instant opensAt;
    @Column(nullable = false) Instant closesAt;
}
