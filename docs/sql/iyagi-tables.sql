-- iyagi | MySQL 8.4.13 | 26개 테이블
-- 다른 DB에 생성하려면 아래 두 줄의 DB 이름을 모두 변경하세요.
-- 기존 테이블은 건너뜁니다. 데이터와 현재 AUTO_INCREMENT 카운터는 포함하지 않습니다.
CREATE DATABASE IF NOT EXISTS `iyagi` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `iyagi`;

CREATE TABLE IF NOT EXISTS `consultation_photos` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `mime` varchar(16) NOT NULL,
  `size_bytes` int NOT NULL,
  `expires_at` bigint NOT NULL,
  `storage_key` varchar(255) DEFAULT NULL,
  `verified` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `drug_products` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `item_code` varchar(64) NOT NULL,
  `name` varchar(768) NOT NULL,
  `category` varchar(32) DEFAULT NULL,
  `manufacturer` varchar(255) DEFAULT NULL,
  `dosage_form` varchar(100) DEFAULT NULL,
  `strength` varchar(120) DEFAULT NULL,
  `indications` mediumtext,
  `directions` mediumtext,
  `precautions` mediumtext,
  `source_url` varchar(2048) DEFAULT NULL,
  `adverse_effects` text,
  `dose_frequency` text,
  `imprint_front` varchar(120) DEFAULT NULL,
  `imprint_back` varchar(120) DEFAULT NULL,
  `pill_image_url` varchar(2048) DEFAULT NULL,
  `shelf_life_text` varchar(500) DEFAULT NULL,
  `interactions` mediumtext,
  `pill_shape` varchar(120) DEFAULT NULL,
  `pill_color1` varchar(120) DEFAULT NULL,
  `pill_color2` varchar(120) DEFAULT NULL,
  `line_front` varchar(120) DEFAULT NULL,
  `line_back` varchar(120) DEFAULT NULL,
  `pill_identified` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `item_code` (`item_code`),
  KEY `name` (`name`),
  KEY `ix_pill_front` (`imprint_front`,`pill_shape`),
  KEY `ix_pill_back` (`imprint_back`,`pill_shape`),
  KEY `ix_pill_shape` (`pill_shape`,`pill_color1`),
  FULLTEXT KEY `ft_drug_indications` (`indications`) /*!50100 WITH PARSER `ngram` */ ,
  FULLTEXT KEY `ft_drug_directions` (`directions`) /*!50100 WITH PARSER `ngram` */ ,
  FULLTEXT KEY `ft_drug_precautions` (`precautions`) /*!50100 WITH PARSER `ngram` */ ,
  FULLTEXT KEY `ft_drug_adverse_effects` (`adverse_effects`) /*!50100 WITH PARSER `ngram` */ ,
  FULLTEXT KEY `ft_drug_interactions` (`interactions`) /*!50100 WITH PARSER `ngram` */ 
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `dur_interactions` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `first_drug_id` bigint unsigned NOT NULL,
  `second_drug_id` bigint unsigned NOT NULL,
  `rule_code` varchar(80) NOT NULL,
  `reason` text,
  `source_url` varchar(2048) DEFAULT NULL,
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  `dur_seq_low` varchar(64) NOT NULL,
  `dur_seq_high` varchar(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_dur_rule` (`first_drug_id`,`second_drug_id`,`rule_code`,`dur_seq_low`,`dur_seq_high`),
  KEY `first_drug_id` (`first_drug_id`,`second_drug_id`),
  KEY `second_drug_id` (`second_drug_id`,`first_drug_id`),
  CONSTRAINT `dur_interactions_ibfk_1` FOREIGN KEY (`first_drug_id`) REFERENCES `drug_products` (`id`),
  CONSTRAINT `dur_interactions_ibfk_2` FOREIGN KEY (`second_drug_id`) REFERENCES `drug_products` (`id`),
  CONSTRAINT `chk_dur_order` CHECK ((`first_drug_id` < `second_drug_id`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `dur_sync` (
  `id` int NOT NULL,
  `status` varchar(16) NOT NULL,
  `attempt` bigint NOT NULL DEFAULT '0',
  `data_as_of` date DEFAULT NULL,
  `source_name` varchar(128) NOT NULL,
  `source_url` varchar(512) NOT NULL,
  PRIMARY KEY (`id`),
  CONSTRAINT `dur_sync_chk_1` CHECK ((`id` = 1)),
  CONSTRAINT `dur_sync_chk_2` CHECK ((`status` in (_utf8mb4'EMPTY',_utf8mb4'LOADING',_utf8mb4'READY',_utf8mb4'FAILED'))),
  CONSTRAINT `dur_sync_chk_3` CHECK (((`status` <> _utf8mb4'READY') or (`data_as_of` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `medication_dose_records` (
  `reminder_id` bigint NOT NULL,
  `scheduled_at` datetime NOT NULL,
  `medication_id` bigint NOT NULL,
  `taken_at` datetime(6) NOT NULL,
  PRIMARY KEY (`reminder_id`,`scheduled_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `regions` (
  `code` char(5) NOT NULL,
  `name` varchar(100) NOT NULL,
  `province_code` char(2) NOT NULL,
  `province_name` varchar(100) NOT NULL,
  PRIMARY KEY (`code`),
  KEY `idx_regions_province_code` (`province_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `signup_email_verifications` (
  `email` varchar(254) NOT NULL,
  `code_hash` varchar(64) DEFAULT NULL,
  `code_expires_at` datetime(6) DEFAULT NULL,
  `failed_attempts` int NOT NULL,
  `last_sent_at` datetime(6) DEFAULT NULL,
  `send_window_started_at` datetime(6) DEFAULT NULL,
  `sends_in_window` int NOT NULL,
  `token_hash` varchar(64) DEFAULT NULL,
  `token_expires_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `users` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `email` varchar(254) NOT NULL,
  `password_hash` varchar(255) DEFAULT NULL,
  `nickname` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `role` varchar(24) NOT NULL,
  `login_id` varchar(64) DEFAULT NULL,
  `full_name` varchar(100) NOT NULL,
  `gender` varchar(24) DEFAULT NULL,
  `phone_number` varchar(32) NOT NULL,
  `region_code` varchar(20) DEFAULT NULL,
  `profile_image_storage_key` varchar(512) DEFAULT NULL,
  `birth_date` date DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `email` (`email`),
  UNIQUE KEY `uk_users_nickname` (`nickname`),
  UNIQUE KEY `login_id` (`login_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `web_push_subscriptions` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `endpoint` text NOT NULL,
  `endpoint_hash` binary(32) NOT NULL,
  `p256dh` varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `auth` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `subscription_version` bigint unsigned NOT NULL DEFAULT '1',
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_web_push_endpoint_hash` (`endpoint_hash`),
  KEY `idx_web_push_user_active` (`user_id`,`is_active`),
  CONSTRAINT `fk_web_push_subscription_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `ai_conversations` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `messages` json NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  `mode` varchar(32) NOT NULL,
  `title` varchar(50) DEFAULT NULL,
  `title_source` varchar(12) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `user_id` (`user_id`,`updated_at`),
  CONSTRAINT `ai_conversations_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `drug_product_ingredients` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `product_id` bigint unsigned NOT NULL,
  `ingredient_code` varchar(64) NOT NULL,
  `ingredient_name` varchar(512) NOT NULL,
  `amount` decimal(36,16) DEFAULT NULL,
  `unit` varchar(120) DEFAULT NULL,
  `basis` text,
  `source_url` varchar(2048) NOT NULL,
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_product_ingredient` (`product_id`,`ingredient_code`),
  CONSTRAINT `fk_ingredient_product` FOREIGN KEY (`product_id`) REFERENCES `drug_products` (`id`),
  CONSTRAINT `chk_ingredient_amount` CHECK ((((`amount` is null) and (`unit` is null) and (`basis` is null)) or ((`amount` is not null) and (`amount` > 0) and (`unit` is not null) and (`basis` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `dur_products` (
  `product_id` bigint unsigned NOT NULL,
  `sync_id` int NOT NULL DEFAULT '1',
  PRIMARY KEY (`product_id`),
  KEY `sync_id` (`sync_id`),
  CONSTRAINT `dur_products_ibfk_1` FOREIGN KEY (`sync_id`) REFERENCES `dur_sync` (`id`),
  CONSTRAINT `dur_products_ibfk_2` FOREIGN KEY (`product_id`) REFERENCES `drug_products` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `medication_profiles` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `owner_user_id` bigint unsigned NOT NULL,
  `display_name` varchar(100) NOT NULL,
  `relationship` varchar(32) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `owner_user_id` (`owner_user_id`),
  CONSTRAINT `medication_profiles_ibfk_1` FOREIGN KEY (`owner_user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pharmacies` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `external_code` varchar(80) DEFAULT NULL,
  `name` varchar(200) NOT NULL,
  `address` varchar(500) NOT NULL,
  `phone` varchar(32) DEFAULT NULL,
  `latitude` decimal(9,6) DEFAULT NULL,
  `longitude` decimal(9,6) DEFAULT NULL,
  `opening_hours` json DEFAULT NULL,
  `staff_user_id` bigint unsigned DEFAULT NULL,
  `partnership_status` varchar(24) NOT NULL,
  `license_storage_key` varchar(512) DEFAULT NULL,
  `application_submitted_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `external_code` (`external_code`),
  UNIQUE KEY `staff_user_id` (`staff_user_id`),
  CONSTRAINT `pharmacies_ibfk_1` FOREIGN KEY (`staff_user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pharmacy_partnership_applications` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `applicant_user_id` bigint unsigned NOT NULL,
  `external_code` varchar(80) NOT NULL,
  `pharmacy_name` varchar(200) NOT NULL,
  `pharmacy_address` varchar(500) NOT NULL,
  `pharmacy_phone` varchar(32) NOT NULL,
  `opening_hours` json NOT NULL,
  `owner_name` varchar(100) NOT NULL,
  `pharmacist_license_number` varchar(50) NOT NULL,
  `pharmacist_license_storage_key` varchar(512) NOT NULL,
  `pharmacy_registration_storage_key` varchar(512) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `submitted_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `reviewed_at` datetime(6) DEFAULT NULL,
  `rejection_reason` varchar(500) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_partnership_applicant` (`applicant_user_id`,`submitted_at`),
  KEY `idx_partnership_external_code` (`external_code`),
  KEY `idx_partnership_status` (`status`,`submitted_at`),
  CONSTRAINT `fk_partnership_applicant` FOREIGN KEY (`applicant_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `chk_partnership_status` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pickup_payment_attempts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `consumer_id` bigint unsigned NOT NULL,
  `pharmacy_id` bigint unsigned NOT NULL,
  `pickup_at` datetime NOT NULL,
  `request_memo` varchar(1000) DEFAULT NULL,
  `prescription_storage_key` varchar(512) NOT NULL,
  `provider` varchar(20) NOT NULL,
  `order_id` varchar(80) NOT NULL,
  `provider_transaction_id` varchar(100) DEFAULT NULL,
  `amount` int NOT NULL DEFAULT '5000',
  `status` varchar(24) NOT NULL,
  `reservation_id` bigint unsigned DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `prescription_original_name` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `order_id` (`order_id`),
  UNIQUE KEY `reservation_id` (`reservation_id`),
  KEY `fk_pickup_attempt_consumer` (`consumer_id`),
  KEY `fk_pickup_attempt_pharmacy` (`pharmacy_id`),
  CONSTRAINT `fk_pickup_attempt_consumer` FOREIGN KEY (`consumer_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_pickup_attempt_pharmacy` FOREIGN KEY (`pharmacy_id`) REFERENCES `pharmacies` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pickup_reservations` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `consumer_id` bigint unsigned NOT NULL,
  `pharmacy_id` bigint unsigned NOT NULL,
  `pickup_at` datetime(6) NOT NULL,
  `status` varchar(24) NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `prescription_storage_key` varchar(512) NOT NULL,
  `confirmed_at` datetime(6) DEFAULT NULL,
  `completed_at` datetime(6) DEFAULT NULL,
  `status_reason` varchar(500) DEFAULT NULL,
  `closed_at` datetime(6) DEFAULT NULL,
  `additional_payment_amount` int unsigned NOT NULL DEFAULT '0',
  `request_memo` varchar(1000) DEFAULT NULL,
  `prescription_original_name` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `pharmacy_id` (`pharmacy_id`,`pickup_at`),
  KEY `consumer_id` (`consumer_id`,`created_at`),
  CONSTRAINT `pickup_reservations_ibfk_1` FOREIGN KEY (`consumer_id`) REFERENCES `users` (`id`),
  CONSTRAINT `pickup_reservations_ibfk_2` FOREIGN KEY (`pharmacy_id`) REFERENCES `pharmacies` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_consents` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `consent_type` varchar(32) NOT NULL,
  `document_version` varchar(64) NOT NULL,
  `agreed_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `user_id` (`user_id`,`consent_type`,`document_version`),
  CONSTRAINT `user_consents_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `user_consents_chk_1` CHECK ((`consent_type` in (_utf8mb4'TERMS_OF_SERVICE',_utf8mb4'PRIVACY_COLLECTION_USE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_medications` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `profile_id` bigint unsigned NOT NULL,
  `drug_id` bigint unsigned DEFAULT NULL,
  `entered_name` varchar(255) DEFAULT NULL,
  `started_on` date NOT NULL,
  `prescribed_days` smallint unsigned DEFAULT NULL,
  `expires_on` date DEFAULT NULL,
  `status` varchar(24) NOT NULL,
  `ended_on` date DEFAULT NULL,
  `image_storage_key` varchar(512) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `profile_id` (`profile_id`),
  KEY `drug_id` (`drug_id`),
  CONSTRAINT `user_medications_ibfk_1` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `user_medications_ibfk_2` FOREIGN KEY (`drug_id`) REFERENCES `drug_products` (`id`),
  CONSTRAINT `user_medications_chk_1` CHECK (((`ended_on` is null) or (`ended_on` >= `started_on`))),
  CONSTRAINT `user_medications_chk_2` CHECK (((`drug_id` is not null) or ((`entered_name` is not null) and (char_length(trim(`entered_name`)) > 0))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_sessions` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `token_hash` varbinary(64) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `token_hash` (`token_hash`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `user_sessions_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_social_accounts` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint unsigned NOT NULL,
  `provider` varchar(24) NOT NULL,
  `provider_subject` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `linked_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `provider` (`provider`,`provider_subject`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `user_social_accounts_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `medication_reminders` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `medication_id` bigint unsigned NOT NULL,
  `reminder_type` varchar(24) NOT NULL,
  `local_time` time NOT NULL,
  `time_zone` varchar(64) NOT NULL,
  `next_fire_at` datetime(6) DEFAULT NULL,
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  `weekdays_mask` tinyint unsigned NOT NULL DEFAULT '127',
  PRIMARY KEY (`id`),
  KEY `is_active` (`is_active`,`next_fire_at`),
  KEY `medication_id` (`medication_id`),
  CONSTRAINT `medication_reminders_ibfk_1` FOREIGN KEY (`medication_id`) REFERENCES `user_medications` (`id`),
  CONSTRAINT `medication_reminders_chk_1` CHECK ((`weekdays_mask` between 1 and 127))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `payments` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `reservation_id` bigint unsigned NOT NULL,
  `transaction_key` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `amount` int unsigned NOT NULL,
  `status` varchar(24) NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `paid_at` datetime(6) DEFAULT NULL,
  `refund_status` varchar(24) DEFAULT NULL,
  `refund_amount` int unsigned DEFAULT NULL,
  `refunded_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `transaction_key` (`transaction_key`),
  KEY `reservation_id` (`reservation_id`),
  CONSTRAINT `payments_ibfk_1` FOREIGN KEY (`reservation_id`) REFERENCES `pickup_reservations` (`id`),
  CONSTRAINT `payments_chk_1` CHECK (((`refund_amount` is null) or (`refund_amount` <= `amount`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pickup_chat_rooms` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `reservation_id` bigint unsigned NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `consumer_last_read_at` datetime(6) DEFAULT NULL,
  `staff_last_read_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `reservation_id` (`reservation_id`),
  CONSTRAINT `pickup_chat_rooms_ibfk_1` FOREIGN KEY (`reservation_id`) REFERENCES `pickup_reservations` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `medication_push_deliveries` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `reminder_id` bigint unsigned NOT NULL,
  `subscription_id` bigint unsigned NOT NULL,
  `subscription_version` bigint unsigned NOT NULL,
  `scheduled_at` datetime(6) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `attempt_count` int unsigned NOT NULL DEFAULT '0',
  `next_attempt_at` datetime(6) DEFAULT NULL,
  `lease_until` datetime(6) DEFAULT NULL,
  `sent_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_medication_push_occurrence` (`reminder_id`,`scheduled_at`,`subscription_id`),
  KEY `idx_medication_push_retry` (`status`,`next_attempt_at`),
  KEY `idx_medication_push_lease` (`status`,`lease_until`),
  KEY `idx_medication_push_subscription` (`subscription_id`),
  CONSTRAINT `fk_medication_push_delivery_reminder` FOREIGN KEY (`reminder_id`) REFERENCES `medication_reminders` (`id`),
  CONSTRAINT `fk_medication_push_delivery_subscription` FOREIGN KEY (`subscription_id`) REFERENCES `web_push_subscriptions` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `pickup_chat_messages` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `room_id` bigint unsigned NOT NULL,
  `sender_user_id` bigint unsigned NOT NULL,
  `body` text NOT NULL,
  `sent_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  KEY `room_id` (`room_id`,`sent_at`,`id`),
  KEY `sender_user_id` (`sender_user_id`),
  CONSTRAINT `pickup_chat_messages_ibfk_1` FOREIGN KEY (`room_id`) REFERENCES `pickup_chat_rooms` (`id`),
  CONSTRAINT `pickup_chat_messages_ibfk_2` FOREIGN KEY (`sender_user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

