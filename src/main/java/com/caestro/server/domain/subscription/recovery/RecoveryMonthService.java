package com.caestro.server.domain.subscription.recovery;

import com.caestro.server.domain.subscription.entity.RecoveryMonth;
import com.caestro.server.domain.subscription.enums.SubscriptionStatus;
import com.caestro.server.domain.subscription.repository.SubscriptionRepository;
import com.caestro.server.domain.user.entity.User;
import com.caestro.server.global.exception.CustomException;
import com.caestro.server.global.exception.error.ErrorCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The app sends no account, code, duration or dates. Only this authenticated user can open their month. */
@Service
@RequiredArgsConstructor
public class RecoveryMonthService {
    private final EntityManager db;
    private final SubscriptionRepository subscriptions;
    private final Clock clock;

    public record Window(long userId, long serverTime, Long startsAt, Long expiresAt) {}

    @Transactional
    public Window open(Long userId) {
        // Lock in the same order as coupon activation. Two devices starting together must
        // observe the same dates, including after a timeout and a retry.
        User owner = db.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE);
        if (owner == null || owner.isDeleted()) throw new CustomException(ErrorCode.USER_NOT_FOUND);
        RecoveryMonth month = db.find(RecoveryMonth.class, userId, LockModeType.PESSIMISTIC_WRITE);
        long now = clock.millis();
        if (month == null || month.reservedForStore()) return new Window(userId, now, null, null);
        // A purchase or a pass activated since the snapshot keeps priority. Never
        // consume the free month underneath a paid subscription.
        if (month.unopened() && subscriptions.existsByUserIdAndStatusAndExpiresAtAfter(
                userId, SubscriptionStatus.ACTIVE, LocalDateTime.now(clock))) {
            return new Window(userId, now, null, null);
        }
        month.openOnce(now);
        return new Window(userId, now, month.openedAtMs(), month.endsAtMs());
    }
}
