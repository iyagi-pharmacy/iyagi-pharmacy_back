-- Run after users and pharmacies exist. Existing reservation/payment tables are left intact.
ALTER TABLE pickup_reservations ADD COLUMN request_memo VARCHAR(1000) NULL;
CREATE TABLE IF NOT EXISTS pickup_payment_attempts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    consumer_id BIGINT UNSIGNED NOT NULL,
    pharmacy_id BIGINT UNSIGNED NOT NULL,
    pickup_at DATETIME NOT NULL,
    request_memo VARCHAR(1000),
    prescription_storage_key VARCHAR(512) NOT NULL,
    provider VARCHAR(20) NOT NULL,
    order_id VARCHAR(80) NOT NULL UNIQUE,
    provider_transaction_id VARCHAR(100),
    amount INT NOT NULL DEFAULT 5000,
    status VARCHAR(24) NOT NULL,
    reservation_id BIGINT UNSIGNED UNIQUE,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_pickup_attempt_consumer FOREIGN KEY (consumer_id) REFERENCES users(id),
    CONSTRAINT fk_pickup_attempt_pharmacy FOREIGN KEY (pharmacy_id) REFERENCES pharmacies(id)
);
