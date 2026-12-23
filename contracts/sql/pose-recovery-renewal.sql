-- One claim per paid account. No receipts, contact details or ability to start a subscription.
SET SESSION lock_wait_timeout = 10;
CREATE TABLE IF NOT EXISTS pose_recovery_renewal (
    user_id BIGINT NOT NULL PRIMARY KEY,
    request_id VARCHAR(36) NOT NULL UNIQUE,
    submitted_at_ms BIGINT NOT NULL,
    previous_end_ms BIGINT NOT NULL,
    days_requested INT NOT NULL,
    effective_end_ms BIGINT NULL,
    result VARCHAR(24) NOT NULL,
    CONSTRAINT fk_recovery_renewal_user FOREIGN KEY (user_id) REFERENCES pose_recovery_month(user_id) ON DELETE CASCADE,
    CONSTRAINT ck_recovery_days CHECK (days_requested BETWEEN 28 AND 31),
    CONSTRAINT ck_recovery_state CHECK (
        (result IN ('REQUESTED','DECLINED','UNCERTAIN') AND effective_end_ms IS NULL)
        OR (result = 'EXTENDED' AND effective_end_ms IS NOT NULL AND effective_end_ms > previous_end_ms)
    )
) ENGINE=InnoDB;
