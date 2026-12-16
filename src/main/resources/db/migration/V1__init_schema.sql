
-- =========================================================
-- Project: EnjoyTrip
-- Database: MySQL 8.0+
-- Character Set: utf8mb4
-- Storage Engine: InnoDB
-- =========================================================

-- =========================================================
-- 1. users
-- =========================================================

CREATE TABLE users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    login_id VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    nickname VARCHAR(50) NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 2. regions
-- =========================================================

CREATE TABLE regions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT NULL,
    code VARCHAR(50) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,

    CONSTRAINT fk_regions_parent
        FOREIGN KEY (parent_id)
        REFERENCES regions(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 3. place_types
-- =========================================================

CREATE TABLE place_types (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(30) NOT NULL UNIQUE,
    name VARCHAR(50) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 4. attractions
-- =========================================================

CREATE TABLE attractions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_content_id VARCHAR(50) NOT NULL UNIQUE,
    external_content_type VARCHAR(30) NULL,
    region_id BIGINT NOT NULL,
    place_type_id BIGINT NULL,
    name VARCHAR(200) NOT NULL,
    description TEXT NULL,
    address VARCHAR(500) NULL,
    image_url VARCHAR(1000) NULL,
    event_start_date DATE NULL,
    event_end_date DATE NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    synced_at DATETIME NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,

    INDEX idx_attractions_region_active_type
        (region_id, is_active, place_type_id),

    INDEX idx_attractions_name (name),

    CONSTRAINT fk_attractions_region
        FOREIGN KEY (region_id)
        REFERENCES regions(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_attractions_place_type
        FOREIGN KEY (place_type_id)
        REFERENCES place_types(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_attraction_event_dates
        CHECK (
            event_start_date IS NULL
            OR event_end_date IS NULL
            OR event_end_date >= event_start_date
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 5. trips
-- =========================================================

CREATE TABLE trips (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    region_id BIGINT NULL,
    name VARCHAR(100) NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    budget BIGINT NULL,
    initial_budget BIGINT NULL,
    initial_plan_frozen_at DATETIME NULL,
    completed_at DATETIME NULL,
    hero_image_url VARCHAR(1000) NULL,
    data_version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,

    INDEX idx_trips_user_created (user_id, created_at),

    CONSTRAINT fk_trips_user
        FOREIGN KEY (user_id)
        REFERENCES users(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_trips_region
        FOREIGN KEY (region_id)
        REFERENCES regions(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_trip_dates
        CHECK (end_date >= start_date),

    CONSTRAINT chk_trip_budget
        CHECK (budget IS NULL OR budget >= 0),

    CONSTRAINT chk_trip_initial_budget
        CHECK (initial_budget IS NULL OR initial_budget >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 6. trip_places
-- =========================================================

CREATE TABLE trip_places (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trip_id BIGINT NOT NULL,
    attraction_id BIGINT NULL,
    name VARCHAR(200) NOT NULL,
    address VARCHAR(500) NULL,
    image_url VARCHAR(1000) NULL,
    planned_cost BIGINT NULL,
    initial_planned_cost BIGINT NULL,
    included_in_initial_plan BOOLEAN NOT NULL DEFAULT FALSE,
    visited_on DATE NULL,
    sort_order INT NOT NULL DEFAULT 0,
    removed_at DATETIME NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,

    UNIQUE KEY uk_trip_places_trip_attraction
        (trip_id, attraction_id),

    UNIQUE KEY uk_trip_places_trip_id_id
        (trip_id, id),

    INDEX idx_trip_places_trip_removed_sort
        (trip_id, removed_at, sort_order),

    CONSTRAINT fk_trip_places_trip
        FOREIGN KEY (trip_id)
        REFERENCES trips(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_trip_places_attraction
        FOREIGN KEY (attraction_id)
        REFERENCES attractions(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_place_budget
        CHECK (planned_cost IS NULL OR planned_cost >= 0),

    CONSTRAINT chk_place_initial_budget
        CHECK (
            initial_planned_cost IS NULL
            OR initial_planned_cost >= 0
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 7. trip_common_budgets
-- =========================================================

CREATE TABLE trip_common_budgets (
    trip_id BIGINT NOT NULL,

    cost_type ENUM(
        'transport',
        'lodging',
        'etc'
    ) NOT NULL,

    planned_cost BIGINT NULL,
    initial_planned_cost BIGINT NULL,
    updated_at DATETIME NOT NULL,

    PRIMARY KEY (trip_id, cost_type),

    CONSTRAINT fk_trip_common_budgets_trip
        FOREIGN KEY (trip_id)
        REFERENCES trips(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_common_budget
        CHECK (planned_cost IS NULL OR planned_cost >= 0),

    CONSTRAINT chk_common_initial_budget
        CHECK (
            initial_planned_cost IS NULL
            OR initial_planned_cost >= 0
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- 8. expenses
-- =========================================================

CREATE TABLE expenses (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trip_id BIGINT NOT NULL,
    trip_place_id BIGINT NULL,

    category ENUM(
        'admission',
        'food',
        'cafe',
        'shopping',
        'transport',
        'lodging',
        'etc'
    ) NOT NULL,

    amount BIGINT NOT NULL,
    spent_on DATE NOT NULL,
    memo VARCHAR(500) NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,

    INDEX idx_expenses_trip_spent_created
        (trip_id, spent_on, created_at),

    INDEX idx_expenses_trip_category_spent
        (trip_id, category, spent_on),

    INDEX idx_expenses_trip_place
        (trip_id, trip_place_id),

    CONSTRAINT fk_expenses_trip
        FOREIGN KEY (trip_id)
        REFERENCES trips(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT fk_expenses_trip_place
        FOREIGN KEY (trip_id, trip_place_id)
        REFERENCES trip_places(trip_id, id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,

    CONSTRAINT chk_expense_amount
        CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- P1 OPTIONAL
-- 9. reports
-- =========================================================

CREATE TABLE reports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trip_id BIGINT NOT NULL,

    kind ENUM(
        'daily',
        'final'
    ) NOT NULL,

    report_date DATE NOT NULL,
    source_version BIGINT NOT NULL,
    numeric_snapshot JSON NOT NULL,
    generated_at DATETIME NOT NULL,

    UNIQUE KEY uk_reports_trip_kind_date_version
        (trip_id, kind, report_date, source_version),

    INDEX idx_reports_trip_kind_date
        (trip_id, kind, report_date),

    CONSTRAINT fk_reports_trip
        FOREIGN KEY (trip_id)
        REFERENCES trips(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- =========================================================
-- P1 OPTIONAL
-- 10. ai_summaries
-- =========================================================

CREATE TABLE ai_summaries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    report_id BIGINT NOT NULL UNIQUE,

    status ENUM(
        'pending',
        'completed',
        'failed'
    ) NOT NULL DEFAULT 'pending',

    summary TEXT NULL,
    model_name VARCHAR(100) NULL,
    prompt_version VARCHAR(50) NULL,
    error_message VARCHAR(1000) NULL,
    generated_at DATETIME NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,

    CONSTRAINT fk_ai_summaries_report
        FOREIGN KEY (report_id)
        REFERENCES reports(id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;