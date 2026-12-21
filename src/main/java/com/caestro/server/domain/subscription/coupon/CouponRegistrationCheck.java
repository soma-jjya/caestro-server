package com.caestro.server.domain.subscription.coupon;

import com.caestro.server.domain.subscription.enums.SubscriptionStore;
import com.caestro.server.domain.subscription.service.SubscriptionService;
import com.caestro.server.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/** Run the normal registration and activation code without using a customer's account or a seat. */
@Service
@RequiredArgsConstructor
public class CouponRegistrationCheck {
    private final EntityManager db;
    private final CouponService coupons;
    private final SubscriptionService subscriptions;

    public record Result(boolean verified, String period) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Result verify(String code) {
        // Never issue a credential or commit any change, even if a later check fails.
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        var user = User.builder().oauthProvider("coupon-check").oauthId(UUID.randomUUID().toString())
                .nickname("coupon-check").role(User.Role.USER).build();
        db.persist(user);
        long id = user.getId();
        var pass = coupons.claim(id, code);
        db.flush();
        db.clear();
        var wallet = coupons.wallet(id);
        if (wallet.size() != 1 || wallet.getFirst().id() != pass.id() || wallet.getFirst().usedAt() != null
                || subscriptions.isActivePremium(id) || coupons.claim(id, code).id() != pass.id()) {
            throw new IllegalStateException("Coupon wallet check failed");
        }
        coupons.activate(id, pass.id());
        db.flush();
        db.clear();
        var membership = subscriptions.getMySubscription(id);
        var saved = coupons.wallet(id).getFirst();
        if (saved.usedAt() == null || saved.expiresAt() == null || saved.expiresAt() <= saved.usedAt()
                || saved.expiresAt() != CouponService.expiresAt(Instant.ofEpochMilli(saved.usedAt()), pass.period()).toEpochMilli()
                || !membership.active() || membership.store() != SubscriptionStore.COUPON
                || !Boolean.FALSE.equals(membership.autoRenewing())
                || !pass.period().equals(membership.basePlanId()) || !subscriptions.isActivePremium(id)) {
            throw new IllegalStateException("Coupon activation check failed");
        }
        return new Result(true, pass.period());
    }
}
