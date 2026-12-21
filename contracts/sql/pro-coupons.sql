-- MySQL schema for the two new entities. Check ddl-auto before applying.
-- The OCI preparation step also checks the subscriptions.store VARCHAR allowlist.
CREATE TABLE IF NOT EXISTS pro_coupons (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(32) NOT NULL UNIQUE,
    label VARCHAR(60) NOT NULL,
    period_id VARCHAR(16) NOT NULL,
    capacity INT NOT NULL,
    claimed INT NOT NULL,
    activated INT NOT NULL,
    enabled BIT(1) NOT NULL,
    opens_at DATETIME(6) NOT NULL,
    closes_at DATETIME(6) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS pro_coupon_passes (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    coupon_id BIGINT NOT NULL,
    claimed_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NULL,
    expires_at DATETIME(6) NULL,
    CONSTRAINT uk_pass_owner_coupon UNIQUE (user_id, coupon_id),
    CONSTRAINT fk_pass_coupon FOREIGN KEY (coupon_id) REFERENCES pro_coupons(id)
) ENGINE=InnoDB;
