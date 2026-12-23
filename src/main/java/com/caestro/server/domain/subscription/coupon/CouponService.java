package com.caestro.server.domain.subscription.coupon;

import com.caestro.server.domain.subscription.entity.Subscription;
import com.caestro.server.domain.subscription.enums.*;
import com.caestro.server.domain.subscription.repository.SubscriptionRepository;
import com.caestro.server.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CouponService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Map<String, Period> TERMS = Map.of(
            "weekly", Period.ofWeeks(1), "monthly", Period.ofMonths(1),
            "quarterly", Period.ofMonths(3), "half_yearly", Period.ofMonths(6));

    static Instant expiresAt(Instant start, String period) {
        Period term = TERMS.get(period);
        if (term == null) throw new Rejected(HttpStatus.BAD_REQUEST, "지원하지 않는 이용 기간입니다.");
        return start.atZone(SEOUL).plus(term).toInstant();
    }

    private final EntityManager db;
    private final SubscriptionRepository subscriptions;
    private final Clock clock;

    public record Create(String code, String label, String period, int capacity, Instant opensAt, Instant closesAt) {}
    public record Campaign(long id, String code, String label, String period, int capacity, int claimed,
                           int activated, boolean enabled, Instant opensAt, Instant closesAt) {
        static Campaign of(Coupon c) {
            return new Campaign(c.id, c.code, c.label, c.periodId, c.capacity, c.claimed,
                    c.activated, c.enabled, c.opensAt, c.closesAt);
        }
    }
    public record Pass(long id, String label, String period, long claimedAt, Long usedAt, Long expiresAt) {
        static Pass of(CouponPass p) {
            return new Pass(p.id, p.coupon.label, p.coupon.periodId, p.claimedAt.toEpochMilli(),
                    p.usedAt == null ? null : p.usedAt.toEpochMilli(),
                    p.expiresAt == null ? null : p.expiresAt.toEpochMilli());
        }
    }

    static class Rejected extends RuntimeException {
        final HttpStatus status;
        Rejected(HttpStatus status, String message) { super(message); this.status = status; }
    }

    private static String normalize(String code) {
        String s = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (!s.matches("[A-Z0-9][A-Z0-9-]{5,31}"))
            throw new Rejected(HttpStatus.BAD_REQUEST, "영문, 숫자, 하이픈으로 된 6~32자 코드를 확인해 주세요.");
        return s;
    }

    @Transactional
    public Campaign create(Create req) {
        String code = normalize(req.code());
        Instant start = req.opensAt() == null ? clock.instant() : req.opensAt();
        if (req.label() == null || req.label().isBlank() || req.label().length() > 60
                || req.period() == null || !TERMS.containsKey(req.period())
                || req.capacity() < 1 || req.capacity() > 100000
                || req.closesAt() == null || !req.closesAt().isAfter(start) || !req.closesAt().isAfter(clock.instant()))
            throw new Rejected(HttpStatus.BAD_REQUEST, "이름, 기간, 인원, 등록 기한을 확인해 주세요.");
        Coupon c = new Coupon();
        c.code = code;
        c.label = req.label().strip();
        c.periodId = req.period();
        c.capacity = req.capacity();
        c.opensAt = start;
        c.closesAt = req.closesAt();
        c.enabled = true;
        db.persist(c);
        return Campaign.of(c);
    }

    @Transactional(readOnly = true)
    public List<Campaign> campaigns() {
        return db.createQuery("select c from Coupon c order by c.id desc", Coupon.class)
                .getResultList().stream().map(Campaign::of).toList();
    }

    @Transactional
    public Campaign edit(long id, boolean enabled, int capacity) {
        Coupon c = db.find(Coupon.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (c == null) throw new Rejected(HttpStatus.NOT_FOUND, "쿠폰이 없습니다.");
        if (capacity < Math.max(1, c.claimed) || capacity > 100000)
            throw new Rejected(HttpStatus.CONFLICT, "이미 등록한 인원보다 적게 설정할 수 없습니다.");
        c.enabled = enabled;
        c.capacity = capacity;
        return Campaign.of(c);
    }

    private User account(Long id, boolean lock) {
        User user = db.find(User.class, id, lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE);
        if (user == null || user.isDeleted() || user.isGuest())
            throw new Rejected(HttpStatus.FORBIDDEN, "로그인 후 이용해 주세요.");
        return user;
    }

    @Transactional(readOnly = true)
    public List<Pass> wallet(Long id) {
        account(id, false);
        return db.createQuery("select p from CouponPass p join fetch p.coupon where p.userId=:uid order by p.id desc",
                CouponPass.class).setParameter("uid", id).getResultList().stream().map(Pass::of).toList();
    }

    // Registration reserves a seat. Pausing or closing the campaign never revokes a saved pass.
    @Transactional
    public Pass claim(Long id, String code) {
        account(id, true);
        Coupon c = db.createQuery("select c from Coupon c where c.code=:code", Coupon.class)
                .setParameter("code", normalize(code)).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst()
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "등록할 수 없는 코드입니다."));
        var existing = db.createQuery("select p from CouponPass p where p.userId=:uid and p.coupon=:c", CouponPass.class)
                .setParameter("uid",id).setParameter("c",c).getResultList();
        if (!existing.isEmpty()) return Pass.of(existing.getFirst());
        Instant now = clock.instant();
        if (!c.enabled || now.isBefore(c.opensAt) || !now.isBefore(c.closesAt) || c.claimed >= c.capacity)
            throw new Rejected(HttpStatus.CONFLICT, "등록 기간 또는 선착순 인원을 확인해 주세요.");
        CouponPass pass = new CouponPass();
        pass.coupon = c;
        pass.userId = id;
        pass.claimedAt = now;
        c.claimed++;
        db.persist(pass);
        return Pass.of(pass);
    }

    @Transactional
    public Pass activate(Long id, long passId) {
        User owner = account(id, true);
        CouponPass pass = db.createQuery("select p from CouponPass p where p.userId=:uid and p.id=:pid", CouponPass.class)
                .setParameter("uid", id).setParameter("pid", passId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst()
                .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "보관함에서 이용권을 찾을 수 없습니다."));
        if (pass.usedAt != null) return Pass.of(pass);
        Coupon c = pass.coupon;
        db.refresh(c, LockModeType.PESSIMISTIC_WRITE);
        Instant now = clock.instant();
        LocalDateTime start = LocalDateTime.ofInstant(now, clock.getZone());
        if (subscriptions.existsByUserIdAndStatusAndExpiresAtAfter(id, SubscriptionStatus.ACTIVE, start)
                || subscriptions.hasRecoveryAccess(id, now.toEpochMilli()))
            throw new Rejected(HttpStatus.CONFLICT, "현재 Pro 이용 기간이 끝나면 사용할 수 있습니다.");
        pass.usedAt = now;
        pass.expiresAt = expiresAt(now, c.periodId);
        c.activated++;
        subscriptions.save(Subscription.builder().user(owner).store(SubscriptionStore.COUPON)
                .plan(SubscriptionPlan.PREMIUM).status(SubscriptionStatus.ACTIVE)
                .startedAt(start).expiresAt(LocalDateTime.ofInstant(pass.expiresAt, clock.getZone()))
                .basePlanId(c.periodId).storeState("REDEEMED").autoRenewing(false).build());
        return Pass.of(pass);
    }
}
