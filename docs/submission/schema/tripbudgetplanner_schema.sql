-- =====================================================================
-- TripBudgetPlanner (여행 예산 관리 서비스) 데이터베이스 스키마
-- =====================================================================
-- 기준 커밋      : 19a716dc90e16b967eaf0f5950bcabf1c179342e (master)
-- 마이그레이션   : Flyway V1 ~ V23을 빈 DB에 모두 적용한 최종 결과
-- 만든 날짜      : 2026-12-23
-- MySQL 버전     : 9.7.4에서 추출. 9.7.4와 8.0.46에서 실행 확인
-- 구성           : 1부 테이블 33개(뷰, 트리거, 프로시저 없음), 2부 기준 자료(지역 16행)
--
-- [실행 방법]
--   명령창(cmd, bash):
--     mysql --default-character-set=utf8mb4 -u 계정 -p < tripbudgetplanner_schema.sql
--   PowerShell에서는 < 를 쓸 수 없으므로 mysql에 접속한 뒤 실행한다:
--     source tripbudgetplanner_schema.sql
--   - tripbudgetplanner DB를 만들고 그 안에 테이블을 만든다. 계정에 DB와 테이블을 만들 권한이 필요하다.
--   - 비어 있는 DB에 한 번만 실행한다. 같은 이름의 테이블이 이미 있으면 오류가 난다. 기존 테이블을 지우지는 않는다.
--
-- [앱을 이 DB에 바로 연결할 때 주의]
--   이 파일로 만든 DB에는 Flyway 적용 기록(flyway_schema_history)이 없다.
--   앱은 spring.flyway.baseline-on-migrate=false로 설정되어 있어, 그대로 연결하면
--   "테이블은 있는데 적용 기록이 없다"는 오류로 시작하지 못한다. 둘 중 하나를 고른다.
--   1) 권장: 이 파일을 실행하지 말고 빈 DB에 앱을 연결한다. Flyway가 테이블과 기준 자료를 모두 만든다.
--   2) 이 파일로 만든 DB를 쓰려면 앱을 처음 시작할 때만 아래 환경변수를 준다. V23까지 적용된 것으로 기록된다.
--        SPRING_FLYWAY_BASELINE_ON_MIGRATE=true
--        SPRING_FLYWAY_BASELINE_VERSION=23
--      버전을 빠뜨리면 기본값 1로 기록되어 V2부터 다시 실행하다 실패한다. 기록이 생긴 뒤에는 두 값을 뺀다.
-- =====================================================================

-- 이 파일의 한글이 깨지지 않게 한다.
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS `tripbudgetplanner`
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_unicode_ci;

USE `tripbudgetplanner`;


-- #####################################################################
-- 1부. 테이블
--   외래키가 가리키는 테이블이 먼저 만들어지도록 놓았다.
--   따로 적지 않은 문자 컬럼은 테이블의 기본값(utf8mb4, utf8mb4_unicode_ci)을 따른다.
-- #####################################################################


-- =====================================================================
-- 1. 회원, 로그인
-- =====================================================================

-- users: 회원 계정. 비밀번호는 해시로만 저장한다. tutorial_completed_at이 NULL이면 첫 로그인 튜토리얼을 아직 끝내지 않은 회원이다.
CREATE TABLE `users` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `login_id` varchar(100) NOT NULL,
  `password_hash` varchar(255) NOT NULL,
  `nickname` varchar(50) NOT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `tutorial_completed_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `login_id` (`login_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- refresh_sessions: 로그인 유지용 리프레시 토큰 세션. 토큰 원문이 아니라 해시를 저장한다.
CREATE TABLE `refresh_sessions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `token_hash` binary(32) NOT NULL,
  `family_id` binary(16) NOT NULL,
  `issued_at` datetime(3) NOT NULL,
  `expires_at` datetime(3) NOT NULL,
  `revoked_at` datetime(3) DEFAULT NULL,
  `replaced_by_id` bigint DEFAULT NULL,
  `device_label` varchar(100) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refresh_sessions_token_hash` (`token_hash`),
  KEY `idx_refresh_sessions_user_revoked` (`user_id`,`revoked_at`),
  KEY `idx_refresh_sessions_family` (`family_id`),
  KEY `idx_refresh_sessions_expires` (`expires_at`),
  KEY `fk_refresh_sessions_replaced_by` (`replaced_by_id`),
  CONSTRAINT `fk_refresh_sessions_replaced_by` FOREIGN KEY (`replaced_by_id`) REFERENCES `refresh_sessions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_refresh_sessions_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_refresh_sessions_expiry` CHECK ((`expires_at` > `issued_at`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- auth_login_rate_limits: 로그인 시도 횟수 제한 기록.
CREATE TABLE `auth_login_rate_limits` (
  `scope_hash` binary(32) NOT NULL,
  `attempts` int unsigned NOT NULL DEFAULT '0',
  `window_started_at` datetime(3) NOT NULL,
  `blocked_until` datetime(3) DEFAULT NULL,
  `updated_at` datetime(3) NOT NULL,
  PRIMARY KEY (`scope_hash`),
  KEY `idx_auth_login_rate_limits_updated` (`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- idempotency_operations: 같은 요청이 두 번 처리되지 않게 막는 멱등 키 처리 기록.
CREATE TABLE `idempotency_operations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `operation_scope` varchar(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `key_digest` binary(32) NOT NULL,
  `request_fingerprint` binary(32) NOT NULL,
  `state` enum('IN_PROGRESS','SUCCEEDED','FAILED') NOT NULL,
  `response_status` smallint unsigned DEFAULT NULL,
  `response_envelope_encrypted` mediumblob,
  `resource_type` varchar(80) DEFAULT NULL,
  `resource_id` varchar(64) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `completed_at` datetime(3) DEFAULT NULL,
  `response_expires_at` datetime(3) DEFAULT NULL,
  `tombstone_expires_at` datetime(3) DEFAULT NULL,
  `last_error_code` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_idempotency_user_scope_digest` (`user_id`,`operation_scope`,`key_digest`),
  KEY `idx_idempotency_tombstone_expires` (`tombstone_expires_at`),
  KEY `idx_idempotency_resource` (`resource_type`,`resource_id`),
  CONSTRAINT `fk_idempotency_operations_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_idempotency_completion` CHECK ((((`state` = 'IN_PROGRESS') and (`completed_at` is null)) or ((`state` <> 'IN_PROGRESS') and (`completed_at` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 2. 지역, 관광지
-- =====================================================================

-- regions: 지역(시도와 하위 지역). parent_id로 상위 지역을 가리키고, ldong_regn_code는 TourAPI의 법정동 시도 코드다.
CREATE TABLE `regions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `parent_id` bigint DEFAULT NULL,
  `code` varchar(50) NOT NULL,
  `name` varchar(100) NOT NULL,
  `ldong_regn_code` varchar(10) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`),
  UNIQUE KEY `uk_regions_ldong_regn_code` (`ldong_regn_code`),
  KEY `fk_regions_parent` (`parent_id`),
  CONSTRAINT `fk_regions_parent` FOREIGN KEY (`parent_id`) REFERENCES `regions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- place_types: 관광지 유형(관광지, 문화시설, 음식점 등). 행은 앱이 관광정보를 동기화할 때 채운다.
CREATE TABLE `place_types` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(30) NOT NULL,
  `name` varchar(50) NOT NULL,
  `sort_order` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- attractions: 한국관광공사 TourAPI에서 받은 관광지, 축제, 숙박 등의 장소 정보.
CREATE TABLE `attractions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `external_content_id` varchar(50) NOT NULL,
  `external_content_type` varchar(30) DEFAULT NULL,
  `region_id` bigint NOT NULL,
  `place_type_id` bigint DEFAULT NULL,
  `name` varchar(200) NOT NULL,
  `description` text,
  `address` varchar(500) DEFAULT NULL,
  `image_url` varchar(1000) DEFAULT NULL,
  `event_start_date` date DEFAULT NULL,
  `event_end_date` date DEFAULT NULL,
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  `synced_at` datetime NOT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `longitude` decimal(10,7) DEFAULT NULL,
  `latitude` decimal(10,7) DEFAULT NULL,
  `description_checked_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `external_content_id` (`external_content_id`),
  KEY `idx_attractions_region_active_type` (`region_id`,`is_active`,`place_type_id`),
  KEY `idx_attractions_name` (`name`),
  KEY `fk_attractions_place_type` (`place_type_id`),
  KEY `idx_attractions_type_event_end` (`external_content_type`,`event_end_date`),
  CONSTRAINT `fk_attractions_place_type` FOREIGN KEY (`place_type_id`) REFERENCES `place_types` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_attractions_region` FOREIGN KEY (`region_id`) REFERENCES `regions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_attraction_event_dates` CHECK (((`event_start_date` is null) or (`event_end_date` is null) or (`event_end_date` >= `event_start_date`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- attraction_fees: 관광지 입장료 안내. 행이 없으면 아직 확인하지 않은 것, fee_text가 NULL이면 안내가 없는 것이다.
CREATE TABLE `attraction_fees` (
  `attraction_id` bigint NOT NULL,
  `fee_text` text,
  `checked_at` datetime(3) NOT NULL,
  PRIMARY KEY (`attraction_id`),
  CONSTRAINT `fk_attraction_fees_attraction` FOREIGN KEY (`attraction_id`) REFERENCES `attractions` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- attraction_sync_state: 관광정보 동기화를 어디까지 했는지 남기는 진행 상태.
CREATE TABLE `attraction_sync_state` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `source` varchar(50) NOT NULL,
  `scope_key` varchar(200) NOT NULL,
  `last_modified_cursor` varchar(255) DEFAULT NULL,
  `last_success_at` datetime(3) DEFAULT NULL,
  `last_job_execution_id` bigint DEFAULT NULL,
  `updated_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_attraction_sync_state_source_scope` (`source`,`scope_key`),
  KEY `idx_attraction_sync_state_last_success` (`last_success_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 3. 공연
-- =====================================================================

-- performances: 공연 정보. price_state가 NULL이면 요금 안내를 아직 받지 않은 것, UNKNOWN이면 금액을 읽지 못한 것이다.
CREATE TABLE `performances` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `external_id` varchar(20) NOT NULL,
  `name` varchar(200) NOT NULL,
  `venue_name` varchar(200) DEFAULT NULL,
  `region_id` bigint DEFAULT NULL,
  `sigungu_name` varchar(50) DEFAULT NULL,
  `genre_name` varchar(50) DEFAULT NULL,
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `price_text` text,
  `price_state` varchar(20) DEFAULT NULL,
  `sort_amount` bigint DEFAULT NULL,
  `link_url` varchar(1000) DEFAULT NULL,
  `detail_checked_at` datetime(3) DEFAULT NULL,
  `last_seen_at` datetime(3) NOT NULL,
  `missing_since` datetime(3) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `updated_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_performances_external` (`external_id`),
  KEY `idx_performances_region_dates` (`region_id`,`end_date`,`start_date`),
  KEY `idx_performances_dates` (`end_date`,`start_date`),
  CONSTRAINT `fk_performances_region` FOREIGN KEY (`region_id`) REFERENCES `regions` (`id`),
  CONSTRAINT `chk_performances_dates` CHECK ((`start_date` <= `end_date`)),
  CONSTRAINT `chk_performances_price` CHECK ((((`price_state` is null) and (`sort_amount` is null)) or ((`price_state` = 'UNKNOWN') and (`sort_amount` is null)) or ((`price_state` = 'FREE') and (`sort_amount` is not null) and (`sort_amount` = 0)) or ((`price_state` = 'PAID') and (`sort_amount` is not null) and (`sort_amount` > 0))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- performance_sync_state: 공연 목록을 끝까지 받은 마지막 시각. 항상 한 행만 쓴다.
CREATE TABLE `performance_sync_state` (
  `id` tinyint NOT NULL,
  `list_completed_at` datetime(3) NOT NULL,
  `collected_through` date NOT NULL,
  PRIMARY KEY (`id`),
  CONSTRAINT `chk_performance_sync_state_single` CHECK ((`id` = 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 4. 여행, 예산, 공유
-- =====================================================================

-- trips: 여행. 만든 사람(user_id), 기간, 전체 예산을 저장한다. deleted_at이 있으면 삭제된 여행이다.
CREATE TABLE `trips` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `region_id` bigint DEFAULT NULL,
  `name` varchar(100) NOT NULL,
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `budget` bigint DEFAULT NULL,
  `initial_budget` bigint DEFAULT NULL,
  `initial_plan_frozen_at` datetime DEFAULT NULL,
  `completed_at` datetime DEFAULT NULL,
  `hero_image_url` varchar(1000) DEFAULT NULL,
  `data_version` bigint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `budget_version` bigint NOT NULL DEFAULT '0',
  `deleted_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trips_id_user_id` (`id`,`user_id`),
  KEY `idx_trips_user_created` (`user_id`,`created_at`),
  KEY `fk_trips_region` (`region_id`),
  KEY `idx_trips_user_deleted_start` (`user_id`,`deleted_at`,`start_date`),
  CONSTRAINT `fk_trips_region` FOREIGN KEY (`region_id`) REFERENCES `regions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_trips_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_trip_budget` CHECK (((`budget` is null) or (`budget` >= 0))),
  CONSTRAINT `chk_trip_dates` CHECK ((`end_date` >= `start_date`)),
  CONSTRAINT `chk_trip_initial_budget` CHECK (((`initial_budget` is null) or (`initial_budget` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- trip_places: 여행에 담은 장소와 장소별 예산. 관광지나 공연 중 하나에만 연결할 수 있다.
CREATE TABLE `trip_places` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `trip_id` bigint NOT NULL,
  `attraction_id` bigint DEFAULT NULL,
  `name` varchar(200) NOT NULL,
  `address` varchar(500) DEFAULT NULL,
  `image_url` varchar(1000) DEFAULT NULL,
  `planned_cost` bigint DEFAULT NULL,
  `initial_planned_cost` bigint DEFAULT NULL,
  `included_in_initial_plan` tinyint(1) NOT NULL DEFAULT '0',
  `visited_on` date DEFAULT NULL,
  `sort_order` int NOT NULL DEFAULT '0',
  `removed_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `performance_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trip_places_trip_id_id` (`trip_id`,`id`),
  UNIQUE KEY `uk_trip_places_trip_attraction` (`trip_id`,`attraction_id`),
  UNIQUE KEY `uk_trip_places_trip_performance` (`trip_id`,`performance_id`),
  KEY `idx_trip_places_trip_removed_sort` (`trip_id`,`removed_at`,`sort_order`),
  KEY `fk_trip_places_attraction` (`attraction_id`),
  KEY `fk_trip_places_performance` (`performance_id`),
  CONSTRAINT `fk_trip_places_attraction` FOREIGN KEY (`attraction_id`) REFERENCES `attractions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_trip_places_performance` FOREIGN KEY (`performance_id`) REFERENCES `performances` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_trip_places_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_place_budget` CHECK (((`planned_cost` is null) or (`planned_cost` >= 0))),
  CONSTRAINT `chk_place_initial_budget` CHECK (((`initial_planned_cost` is null) or (`initial_planned_cost` >= 0))),
  CONSTRAINT `chk_trip_places_one_source` CHECK (((`attraction_id` is null) or (`performance_id` is null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- trip_common_budgets: 교통, 숙박, 기타처럼 장소와 무관한 공통 비용의 예산.
CREATE TABLE `trip_common_budgets` (
  `trip_id` bigint NOT NULL,
  `cost_type` enum('transport','lodging','etc') NOT NULL,
  `planned_cost` bigint DEFAULT NULL,
  `initial_planned_cost` bigint DEFAULT NULL,
  `updated_at` datetime NOT NULL,
  PRIMARY KEY (`trip_id`,`cost_type`),
  CONSTRAINT `fk_trip_common_budgets_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_common_budget` CHECK (((`planned_cost` is null) or (`planned_cost` >= 0))),
  CONSTRAINT `chk_common_initial_budget` CHECK (((`initial_planned_cost` is null) or (`initial_planned_cost` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- trip_members: 여행을 함께 편집하는 참여자. 여행을 만든 사람은 trips.user_id로만 나타낸다.
CREATE TABLE `trip_members` (
  `trip_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `role` varchar(20) NOT NULL DEFAULT 'EDITOR',
  `invited_by_user_id` bigint DEFAULT NULL,
  `joined_at` datetime(3) NOT NULL,
  PRIMARY KEY (`trip_id`,`user_id`),
  KEY `idx_trip_members_user` (`user_id`,`trip_id`),
  KEY `fk_trip_members_invited_by` (`invited_by_user_id`),
  CONSTRAINT `fk_trip_members_invited_by` FOREIGN KEY (`invited_by_user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL,
  CONSTRAINT `fk_trip_members_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_trip_members_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_trip_members_role` CHECK ((`role` = 'EDITOR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- trip_invitations: 여행 초대(앱 초대, 링크 초대). 링크 토큰은 해시로만 저장한다.
CREATE TABLE `trip_invitations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `trip_id` bigint NOT NULL,
  `inviter_user_id` bigint DEFAULT NULL,
  `channel` varchar(10) NOT NULL,
  `invitee_user_id` bigint DEFAULT NULL,
  `pending_invitee_user_id` bigint DEFAULT NULL,
  `token_hash` binary(32) DEFAULT NULL,
  `status` varchar(12) NOT NULL,
  `expires_at` datetime(3) NOT NULL,
  `accepted_user_id` bigint DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `responded_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trip_invitations_token` (`token_hash`),
  UNIQUE KEY `uk_trip_invitations_pending` (`trip_id`,`pending_invitee_user_id`),
  KEY `idx_trip_invitations_trip_status` (`trip_id`,`status`,`created_at`),
  KEY `idx_trip_invitations_invitee` (`invitee_user_id`,`status`,`created_at`),
  KEY `fk_trip_invitations_inviter` (`inviter_user_id`),
  KEY `fk_trip_invitations_pending_invitee` (`pending_invitee_user_id`),
  KEY `fk_trip_invitations_accepted` (`accepted_user_id`),
  CONSTRAINT `fk_trip_invitations_accepted` FOREIGN KEY (`accepted_user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL,
  CONSTRAINT `fk_trip_invitations_invitee` FOREIGN KEY (`invitee_user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_trip_invitations_inviter` FOREIGN KEY (`inviter_user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL,
  CONSTRAINT `fk_trip_invitations_pending_invitee` FOREIGN KEY (`pending_invitee_user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_trip_invitations_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_trip_invitations_channel` CHECK ((`channel` in ('USER','LINK'))),
  CONSTRAINT `chk_trip_invitations_status` CHECK ((`status` in ('PENDING','ACCEPTED','DECLINED','CANCELLED','EXPIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 5. 지출, 영수증
-- =====================================================================

-- expenses: 실제 지출 내역. 장소 이름과 상호는 지출 당시 값을 복사해 둔다. deleted_at이 있으면 삭제된 지출이다.
CREATE TABLE `expenses` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `trip_id` bigint NOT NULL,
  `trip_place_id` bigint DEFAULT NULL,
  `place_name` varchar(200) DEFAULT NULL,
  `merchant_name` varchar(200) DEFAULT NULL,
  `recorded_by_user_id` bigint DEFAULT NULL,
  `recorded_by_tracked` tinyint(1) NOT NULL DEFAULT '0',
  `category` enum('admission','food','cafe','shopping','transport','lodging','etc') NOT NULL,
  `amount` bigint NOT NULL,
  `spent_on` date NOT NULL,
  `memo` varchar(500) NOT NULL DEFAULT '',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `deleted_at` datetime(3) DEFAULT NULL,
  `version` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_expenses_id_trip_id` (`id`,`trip_id`),
  KEY `idx_expenses_trip_spent_created` (`trip_id`,`spent_on`,`created_at`),
  KEY `idx_expenses_trip_category_spent` (`trip_id`,`category`,`spent_on`),
  KEY `idx_expenses_trip_place` (`trip_id`,`trip_place_id`),
  KEY `idx_expenses_trip_deleted_spent` (`trip_id`,`deleted_at`,`spent_on`),
  KEY `fk_expenses_recorded_by` (`recorded_by_user_id`),
  CONSTRAINT `fk_expenses_recorded_by` FOREIGN KEY (`recorded_by_user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL,
  CONSTRAINT `fk_expenses_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_expenses_trip_place` FOREIGN KEY (`trip_id`, `trip_place_id`) REFERENCES `trip_places` (`trip_id`, `id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_expense_amount` CHECK ((`amount` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- receipts: 영수증 이미지 정보와 글자 인식(OCR) 결과. 확정하면 지출 한 건과 연결된다.
CREATE TABLE `receipts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `trip_id` bigint NOT NULL,
  `storage_key` varchar(512) NOT NULL,
  `mime_type` varchar(100) NOT NULL,
  `file_size` bigint unsigned NOT NULL,
  `content_sha256` binary(32) NOT NULL,
  `status` enum('UPLOADED','PROCESSING','REVIEW_REQUIRED','CONFIRMED','FAILED','CANCELLED','EXPIRED') NOT NULL DEFAULT 'UPLOADED',
  `merchant_name` varchar(200) DEFAULT NULL,
  `transaction_date` date DEFAULT NULL,
  `currency` char(3) DEFAULT NULL,
  `total_amount` bigint DEFAULT NULL,
  `ocr_payload` json DEFAULT NULL,
  `confidence_payload` json DEFAULT NULL,
  `ocr_provider` varchar(100) DEFAULT NULL,
  `ocr_error_code` varchar(100) DEFAULT NULL,
  `expense_id` bigint DEFAULT NULL,
  `uploaded_at` datetime(3) NOT NULL,
  `processed_at` datetime(3) DEFAULT NULL,
  `confirmed_at` datetime(3) DEFAULT NULL,
  `image_expires_at` datetime(3) DEFAULT NULL,
  `image_deleted_at` datetime(3) DEFAULT NULL,
  `deleted_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_receipts_storage_key` (`storage_key`),
  UNIQUE KEY `uk_receipts_expense` (`expense_id`),
  KEY `idx_receipts_trip_status` (`trip_id`,`status`,`uploaded_at`),
  KEY `idx_receipts_owner_trip_hash` (`user_id`,`trip_id`,`content_sha256`),
  KEY `fk_receipts_trip_owner` (`trip_id`,`user_id`),
  KEY `fk_receipts_expense_trip` (`expense_id`,`trip_id`),
  CONSTRAINT `fk_receipts_expense_trip` FOREIGN KEY (`expense_id`, `trip_id`) REFERENCES `expenses` (`id`, `trip_id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_receipts_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_receipts_expense_status` CHECK ((((`expense_id` is null) and (`status` <> 'CONFIRMED')) or ((`expense_id` is not null) and (`status` = 'CONFIRMED')))),
  CONSTRAINT `chk_receipts_file_size` CHECK ((`file_size` between 1 and 10485760)),
  CONSTRAINT `chk_receipts_total_amount` CHECK (((`total_amount` is null) or (`total_amount` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- receipt_image_deletions: 회원 탈퇴 뒤 저장소에서 지워야 할 영수증 이미지 목록.
CREATE TABLE `receipt_image_deletions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `storage_key` varchar(512) NOT NULL,
  `attempt_count` int NOT NULL DEFAULT '0',
  `next_attempt_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_receipt_image_deletions_storage_key` (`storage_key`),
  KEY `idx_receipt_image_deletions_due` (`next_attempt_at`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 6. 리포트
-- =====================================================================

-- reports: 일일, 최종 여행 리포트. 계산한 수치를 JSON으로 저장한다.
CREATE TABLE `reports` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `trip_id` bigint NOT NULL,
  `kind` enum('daily','final') NOT NULL,
  `report_date` date NOT NULL,
  `source_version` bigint NOT NULL,
  `numeric_snapshot` json NOT NULL,
  `generated_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_reports_trip_kind_date_version` (`trip_id`,`kind`,`report_date`,`source_version`),
  UNIQUE KEY `uk_reports_id_trip_id` (`id`,`trip_id`),
  KEY `idx_reports_trip_kind_date` (`trip_id`,`kind`,`report_date`),
  CONSTRAINT `fk_reports_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ai_summaries: 리포트에 붙는 AI 요약과 생성 상태.
CREATE TABLE `ai_summaries` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `report_id` bigint NOT NULL,
  `status` enum('pending','completed','failed') NOT NULL DEFAULT 'pending',
  `summary` text,
  `model_name` varchar(100) DEFAULT NULL,
  `prompt_version` varchar(50) DEFAULT NULL,
  `error_message` varchar(1000) DEFAULT NULL,
  `generated_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `report_id` (`report_id`),
  CONSTRAINT `fk_ai_summaries_report` FOREIGN KEY (`report_id`) REFERENCES `reports` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 7. 알림
-- =====================================================================

-- notification_preferences: 회원별 알림 수신 설정.
CREATE TABLE `notification_preferences` (
  `user_id` bigint NOT NULL,
  `daily_report_in_app_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `budget_80_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `budget_exceeded_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `daily_target_exceeded_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `web_push_enabled` tinyint(1) NOT NULL DEFAULT '0',
  `time_zone` varchar(64) NOT NULL DEFAULT 'Asia/Seoul',
  `updated_at` datetime(3) NOT NULL,
  PRIMARY KEY (`user_id`),
  CONSTRAINT `fk_notification_preferences_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- notifications: 회원에게 보낸 앱 알림. dedupe_key로 같은 알림이 두 번 생기지 않게 한다.
CREATE TABLE `notifications` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `trip_id` bigint DEFAULT NULL,
  `report_id` bigint DEFAULT NULL,
  `type` enum('DAILY_REPORT','BUDGET_80_PERCENT','BUDGET_EXCEEDED','DAILY_TARGET_EXCEEDED','TRIP_INVITATION','TRIP_OWNERSHIP_TRANSFERRED') NOT NULL,
  `dedupe_key` varchar(255) NOT NULL,
  `title` varchar(200) NOT NULL,
  `body` varchar(1000) NOT NULL,
  `payload_version` int NOT NULL DEFAULT '1',
  `payload` json NOT NULL,
  `created_at` datetime(3) NOT NULL,
  `read_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notifications_user_dedupe` (`user_id`,`dedupe_key`),
  KEY `idx_notifications_user_created` (`user_id`,`created_at`,`id`),
  KEY `idx_notifications_user_unread` (`user_id`,`read_at`,`created_at`,`id`),
  KEY `fk_notifications_trip_owner` (`trip_id`,`user_id`),
  KEY `fk_notifications_report_trip` (`report_id`,`trip_id`),
  CONSTRAINT `fk_notifications_report_trip` FOREIGN KEY (`report_id`, `trip_id`) REFERENCES `reports` (`id`, `trip_id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_notifications_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_notifications_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_notifications_report_trip` CHECK (((`report_id` is null) or (`trip_id` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- push_subscriptions: 브라우저 웹 푸시 구독 정보. 주소와 키는 암호화해 저장한다.
CREATE TABLE `push_subscriptions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `endpoint_hash` binary(32) NOT NULL,
  `endpoint_enc` varbinary(4200) NOT NULL,
  `p256dh_enc` varbinary(255) NOT NULL,
  `auth_enc` varbinary(255) NOT NULL,
  `expires_at` datetime(3) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `updated_at` datetime(3) NOT NULL,
  `last_success_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_push_subscriptions_endpoint_hash` (`endpoint_hash`),
  KEY `idx_push_subscriptions_user` (`user_id`,`id`),
  CONSTRAINT `fk_push_subscriptions_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- notification_deliveries: 알림을 구독별로 보낸 시도와 결과.
CREATE TABLE `notification_deliveries` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `notification_id` bigint NOT NULL,
  `push_subscription_id` bigint DEFAULT NULL,
  `channel` enum('WEB_PUSH') NOT NULL DEFAULT 'WEB_PUSH',
  `status` enum('PENDING','SENT','RETRY_WAIT','FAILED_PERMANENT','SUBSCRIPTION_GONE') NOT NULL,
  `attempt_count` int NOT NULL DEFAULT '0',
  `next_attempt_at` datetime(3) DEFAULT NULL,
  `last_status_code` int DEFAULT NULL,
  `last_error_code` varchar(64) DEFAULT NULL,
  `provider_message_id` varchar(255) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `updated_at` datetime(3) NOT NULL,
  `sent_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notification_deliveries_target` (`notification_id`,`push_subscription_id`),
  KEY `idx_notification_deliveries_due` (`status`,`next_attempt_at`),
  KEY `fk_notification_deliveries_subscription` (`push_subscription_id`),
  CONSTRAINT `fk_notification_deliveries_notification` FOREIGN KEY (`notification_id`) REFERENCES `notifications` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_notification_deliveries_subscription` FOREIGN KEY (`push_subscription_id`) REFERENCES `push_subscriptions` (`id`) ON DELETE SET NULL ON UPDATE RESTRICT,
  CONSTRAINT `chk_notification_deliveries_attempts` CHECK ((`attempt_count` >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 8. 여행 도우미 챗봇
-- =====================================================================

-- chat_conversations: 챗봇 대화. scope_trip_id로 회원의 여행마다 대화를 하나만 둔다(0은 여행 없음).
CREATE TABLE `chat_conversations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `trip_id` bigint DEFAULT NULL,
  `title` varchar(120) NOT NULL,
  `created_at` datetime(3) NOT NULL,
  `last_message_at` datetime(3) NOT NULL,
  `scope_trip_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_chat_conversations_user_scope` (`user_id`,`scope_trip_id`),
  KEY `idx_chat_conversations_user_last` (`user_id`,`last_message_at`,`id`),
  KEY `idx_chat_conversations_last` (`last_message_at`),
  KEY `fk_chat_conversations_trip` (`trip_id`),
  CONSTRAINT `fk_chat_conversations_trip` FOREIGN KEY (`trip_id`) REFERENCES `trips` (`id`) ON DELETE SET NULL,
  CONSTRAINT `fk_chat_conversations_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- chat_turns: 질문 하나와 그 답변, 처리 상태.
CREATE TABLE `chat_turns` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `conversation_id` bigint DEFAULT NULL,
  `key_digest` binary(32) NOT NULL,
  `request_fingerprint` binary(32) NOT NULL,
  `state` varchar(20) NOT NULL,
  `error_code` varchar(40) DEFAULT NULL,
  `question` text,
  `answer` text,
  `places` json DEFAULT NULL,
  `notices` json DEFAULT NULL,
  `sources` json DEFAULT NULL,
  `prompt_tokens` int DEFAULT NULL,
  `completion_tokens` int DEFAULT NULL,
  `elapsed_ms` int DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `completed_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_chat_turns_user_key` (`user_id`,`key_digest`),
  KEY `idx_chat_turns_conversation` (`conversation_id`,`state`,`created_at`,`id`),
  KEY `idx_chat_turns_user_state` (`user_id`,`state`),
  KEY `idx_chat_turns_created` (`created_at`),
  CONSTRAINT `fk_chat_turns_conversation` FOREIGN KEY (`conversation_id`) REFERENCES `chat_conversations` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_chat_turns_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `chk_chat_turns_state` CHECK ((`state` in ('IN_PROGRESS','SUCCEEDED','FAILED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- chat_daily_usage: 회원별 하루 질문 수.
CREATE TABLE `chat_daily_usage` (
  `user_id` bigint NOT NULL,
  `usage_date` date NOT NULL,
  `request_count` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`user_id`,`usage_date`),
  KEY `idx_chat_daily_usage_date` (`usage_date`),
  CONSTRAINT `fk_chat_daily_usage_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- chat_merge_conversations: 여러 대화를 하나로 합칠 때 남긴 원래 대화 기록.
CREATE TABLE `chat_merge_conversations` (
  `conversation_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `trip_id` bigint DEFAULT NULL,
  `title` varchar(120) NOT NULL,
  `created_at` datetime(3) NOT NULL,
  `last_message_at` datetime(3) NOT NULL,
  `merged_into_id` bigint NOT NULL,
  PRIMARY KEY (`conversation_id`),
  KEY `idx_chat_merge_conversations_last` (`last_message_at`),
  KEY `fk_chat_merge_conversations_target` (`merged_into_id`),
  CONSTRAINT `fk_chat_merge_conversations_target` FOREIGN KEY (`merged_into_id`) REFERENCES `chat_conversations` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- chat_merge_turns: 합치기 전에 각 질문이 속했던 대화 기록.
CREATE TABLE `chat_merge_turns` (
  `turn_id` bigint NOT NULL,
  `conversation_id` bigint NOT NULL,
  PRIMARY KEY (`turn_id`),
  KEY `fk_chat_merge_turns_conversation` (`conversation_id`),
  CONSTRAINT `fk_chat_merge_turns_conversation` FOREIGN KEY (`conversation_id`) REFERENCES `chat_merge_conversations` (`conversation_id`) ON DELETE CASCADE,
  CONSTRAINT `fk_chat_merge_turns_turn` FOREIGN KEY (`turn_id`) REFERENCES `chat_turns` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 9. 교통 운임
-- =====================================================================

-- transport_nodes: 버스 터미널과 기차역 같은 출발, 도착 지점.
CREATE TABLE `transport_nodes` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `mode` varchar(20) NOT NULL,
  `external_id` varchar(50) NOT NULL,
  `name` varchar(100) NOT NULL,
  `city_name` varchar(50) DEFAULT NULL,
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  `synced_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_transport_nodes_mode_external` (`mode`,`external_id`),
  KEY `idx_transport_nodes_mode_active_name` (`mode`,`is_active`,`name`),
  CONSTRAINT `chk_transport_nodes_mode` CHECK ((`mode` in ('EXPRESS_BUS','INTERCITY_BUS','TRAIN')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- transport_fare_cache: 구간과 날짜별로 조회한 운임 결과 저장분.
CREATE TABLE `transport_fare_cache` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `origin_node_id` bigint NOT NULL,
  `destination_node_id` bigint NOT NULL,
  `service_date` date NOT NULL,
  `state` varchar(20) NOT NULL,
  `trips` json NOT NULL,
  `fetched_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_transport_fare_cache_route_date` (`origin_node_id`,`destination_node_id`,`service_date`),
  KEY `idx_transport_fare_cache_fetched` (`fetched_at`),
  KEY `fk_transport_fare_cache_destination` (`destination_node_id`),
  CONSTRAINT `fk_transport_fare_cache_destination` FOREIGN KEY (`destination_node_id`) REFERENCES `transport_nodes` (`id`),
  CONSTRAINT `fk_transport_fare_cache_origin` FOREIGN KEY (`origin_node_id`) REFERENCES `transport_nodes` (`id`),
  CONSTRAINT `chk_transport_fare_cache_state` CHECK ((`state` in ('FARES','NO_RESULT')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =====================================================================
-- 10. 공통
-- =====================================================================

-- daily_call_counters: 외부 서비스의 하루 호출 수. 하루 한도를 넘지 않게 센다.
CREATE TABLE `daily_call_counters` (
  `usage_date` date NOT NULL,
  `counter_key` varchar(80) NOT NULL,
  `call_count` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`usage_date`,`counter_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- #####################################################################
-- 2부. 기준 자료
--   마이그레이션이 넣는 자료만 담았다. 회원, 여행 같은 실제 자료와 로컬 시험용 자료는 없다.
--   관광지 유형(place_types)과 관광지는 마이그레이션이 아니라 앱의 동기화가 채우므로 여기에 없다.
-- #####################################################################

-- regions: 시도 16곳. 광주와 전남은 통합 지역 한 행으로 합쳐져 있어 id 5가 비어 있다.
INSERT INTO `regions` (`id`, `parent_id`, `code`, `name`, `ldong_regn_code`) VALUES
  (1, NULL, '1', '서울특별시', '11'),
  (2, NULL, '2', '인천광역시', '28'),
  (3, NULL, '3', '대전광역시', '30'),
  (4, NULL, '4', '대구광역시', '27'),
  (6, NULL, '6', '부산광역시', '26'),
  (7, NULL, '7', '울산광역시', '31'),
  (8, NULL, '8', '세종특별자치시', '36110'),
  (9, NULL, '31', '경기도', '41'),
  (10, NULL, '32', '강원특별자치도', '51'),
  (11, NULL, '33', '충청북도', '43'),
  (12, NULL, '34', '충청남도', '44'),
  (13, NULL, '35', '경상북도', '47'),
  (14, NULL, '36', '경상남도', '48'),
  (15, NULL, '37', '전북특별자치도', '52'),
  (16, NULL, '38', '전남광주통합특별시', '12'),
  (17, NULL, '39', '제주특별자치도', '50');
