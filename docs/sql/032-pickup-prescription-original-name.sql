-- Run against the iyagi database before using pickup payment preparation.
-- Keep the uploaded file name for authorized prescription downloads.
-- Existing files retain NULL and are downloaded with a generic name.
USE iyagi;

ALTER TABLE pickup_payment_attempts
    ADD COLUMN prescription_original_name VARCHAR(255) NULL;

ALTER TABLE pickup_reservations
    ADD COLUMN prescription_original_name VARCHAR(255) NULL;

-- Verify both columns after applying this migration.
SHOW COLUMNS FROM pickup_payment_attempts LIKE 'prescription_original_name';
SHOW COLUMNS FROM pickup_reservations LIKE 'prescription_original_name';
