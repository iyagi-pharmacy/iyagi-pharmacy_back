-- Record the amount paid at pickup separately from the 5,000 KRW reservation deposit in payments.
-- Existing reservations receive 0, meaning no additional on-site payment was recorded.
-- Apply to the same iyagi database used by the backend before calling the staff complete API.
USE iyagi;

ALTER TABLE pickup_reservations
    ADD COLUMN additional_payment_amount INT UNSIGNED NOT NULL DEFAULT 0;

SHOW COLUMNS FROM pickup_reservations LIKE 'additional_payment_amount';
