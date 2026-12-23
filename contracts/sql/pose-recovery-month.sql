-- Only customers already present at 2026-12-23 14:46:57 KST. Existing DATETIME columns use UTC.
-- No changes to users, subscription receipts, balances, coupons, or renewal dates.
SET SESSION lock_wait_timeout = 10;
SET SESSION time_zone = '+00:00';
CREATE TABLE IF NOT EXISTS pose_recovery_month (
    user_id BIGINT NOT NULL PRIMARY KEY,
    store_subscription_id BIGINT NULL,
    opened_at_ms BIGINT NULL,
    ends_at_ms BIGINT NULL,
    CONSTRAINT fk_pose_recovery_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT ck_pose_recovery_window CHECK (
      (opened_at_ms IS NULL AND ends_at_ms IS NULL) OR
      (store_subscription_id IS NULL AND opened_at_ms IS NOT NULL AND ends_at_ms IS NOT NULL AND ends_at_ms > opened_at_ms)
    )
) ENGINE=InnoDB;
-- A paid plan (including a cancelled renewal with paid time remaining) is reviewed separately.
-- On retry leave every reservation, first-open time and expiry untouched.
INSERT INTO pose_recovery_month (user_id, store_subscription_id)
SELECT u.id, MAX(s.id)
FROM users u
LEFT JOIN subscriptions s ON s.user_id = u.id
    AND s.store IN ('APP_STORE','GOOGLE_PLAY')
    AND s.status = 'ACTIVE'
    AND s.started_at <= '2026-12-23 05:46:57.000000'
    AND s.expires_at > '2026-12-23 05:46:57.000000'
WHERE u.deleted_at IS NULL AND u.created_at <= '2026-12-23 05:46:57.000000'
GROUP BY u.id
ON DUPLICATE KEY UPDATE user_id = pose_recovery_month.user_id;
