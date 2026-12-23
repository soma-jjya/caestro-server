package com.caestro.server.domain.subscription.recovery;

import com.caestro.server.domain.subscription.appstore.AppStoreServerApi;
import com.caestro.server.domain.subscription.appstore.AppStoreSubscription;
import com.caestro.server.domain.subscription.appstore.AppStoreUnavailableException;
import com.caestro.server.domain.subscription.enums.SubscriptionStore;
import com.caestro.server.domain.subscription.entity.RecoveryRenewal;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff only, under the existing read-only studio ACL. No client-supplied user IDs,
 * receipt identifiers, extension requests or synchronization writes. Query the store
 * only on explicit staff inspection, outside a database transaction.
 */
@RestController
public class RecoveryPreview {
    private final EntityManager db;
    private final Clock clock;
    private final AppStoreServerApi apple;
    private final String bundle;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    public RecoveryPreview(EntityManager db, Clock clock, AppStoreServerApi apple,
                           @Value("${apple.app-store.bundle-id:soma.project.caestro}") String bundle) {
        this.db = db;
        this.clock = clock;
        this.apple = apple;
        this.bundle = bundle;
    }

    public record Report(long enrolled, long reserved, long opened, long active, List<Candidate> candidates) {}
    public record Candidate(long userId, String store, String plan, Boolean renews,
                            Long expiresAt, Integer days, Long proposedEnd, String check,
                            String operation, Long originalEnd, Long effectiveEnd) {
        Candidate withRecord(RecoveryRenewal record) {
            if (record == null) return this;
            // Do not show a second proposed extension after a request, including timeouts.
            return new Candidate(userId, store, plan, renews, expiresAt, record.daysRequested(),
                    null, check, record.result(), record.previousEndMs(), record.effectiveEndMs());
        }
    }

    @GetMapping("/admin/ops/recovery-month")
    public ResponseEntity<Report> read() {
        long now = clock.millis();
        Object[] stats = db.createQuery("""
                select count(m), count(m.storeSubscriptionId), count(m.openedAtMs),
                       coalesce(sum(case when m.openedAtMs <= :now and m.endsAtMs > :now then 1 else 0 end),0)
                from RecoveryMonth m
                """, Object[].class).setParameter("now", now).getSingleResult();
        List<Object[]> reserved = db.createQuery("""
                select m.userId, s.store, s.basePlanId, s.purchaseToken, s.productId, s.autoRenewing, s.expiresAt, a
                from RecoveryMonth m join Subscription s on s.id = m.storeSubscriptionId
                join s.user u left join RecoveryRenewal a on a.userId = m.userId
                where m.userId = u.id and u.deletedAt is null order by s.expiresAt
                """, Object[].class).getResultList();
        var candidates = reserved.stream().map(row -> check((Long) row[0], (SubscriptionStore) row[1], (String) row[2],
                (String) row[3], (String) row[4], (Boolean) row[5], (LocalDateTime) row[6])
                .withRecord((RecoveryRenewal) row[7])).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Report(
                ((Number) stats[0]).longValue(), ((Number) stats[1]).longValue(),
                ((Number) stats[2]).longValue(), ((Number) stats[3]).longValue(), candidates));
    }

    Candidate check(long id, SubscriptionStore source, String plan, String token, String product,
                    Boolean renews, LocalDateTime dbEnd) {
        String result = "CHECK_STORE";
        Instant until = dbEnd == null ? null : dbEnd.atZone(clock.getZone()).toInstant();
        if (source == SubscriptionStore.APP_STORE && token != null && !token.isBlank() && apple.configured()) {
            try {
                AppStoreSubscription p = apple.getSubscription(token).orElse(null);
                if (p == null || !token.equals(p.originalTransactionId()) || !bundle.equals(p.bundleId())
                        || !Objects.equals(product, p.productId()) || !"Production".equalsIgnoreCase(p.environment())) {
                    result = "UNVERIFIED";
                } else {
                    until = p.expiresDate();
                    renews = p.autoRenewing();
                    var billing = p.billing();
                    if (p.status() != AppStoreSubscription.STATUS_ACTIVE || p.revoked()
                            || until == null || !until.isAfter(clock.instant())) {
                        result = "INACTIVE";
                    } else if (billing != null && "FREE_TRIAL".equals(billing.discountType())) {
                        result = "FREE_OFFER";
                    } else if (billing != null && billing.price() != null && billing.price() > 0
                            && "PURCHASED".equals(billing.ownership())) {
                        // Two-extension limit and final eligibility are decided by Apple at request time.
                        result = "PAID_ACTIVE";
                    } else {
                        result = "CHECK_PAYMENT";
                    }
                }
            } catch (AppStoreUnavailableException unavailable) {
                result = "STORE_UNAVAILABLE";
            }
        }
        Instant proposed = "PAID_ACTIVE".equals(result) ? until.atZone(SEOUL).plusMonths(1).toInstant() : null;
        return new Candidate(id, source.name(), plan, renews, until == null ? null : until.toEpochMilli(),
                proposed == null ? null : Math.toIntExact(ChronoUnit.DAYS.between(until, proposed)),
                proposed == null ? null : proposed.toEpochMilli(), result, null, null, null);
    }
}
