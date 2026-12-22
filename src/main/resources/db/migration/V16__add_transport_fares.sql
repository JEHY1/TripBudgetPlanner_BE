-- 교통수단별 기준 운임 비교(결정 D44). 표를 추가만 하고 사용자 정보는 넣지 않는다.
-- 되돌리기: TRANSPORT_FARE_ENABLED=false로 끄거나 이전 이미지로 되돌린다. 두 표는 그대로 둔다(이전 이미지는 읽지 않는다).
-- 국내선은 운임을 조회하지 않으므로(결정 D45) 지점도 운임도 저장하지 않는다.
CREATE TABLE transport_nodes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    mode VARCHAR(20) NOT NULL,
    external_id VARCHAR(50) NOT NULL,
    name VARCHAR(100) NOT NULL,
    city_name VARCHAR(50) NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    synced_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_transport_nodes_mode_external (mode, external_id),
    INDEX idx_transport_nodes_mode_active_name (mode, is_active, name),
    CONSTRAINT chk_transport_nodes_mode CHECK (mode IN ('EXPRESS_BUS', 'INTERCITY_BUS', 'TRAIN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 제공처 지점 코드 한 쌍과 운행일마다 한 행. trips는 등급, 어른 운임, 출발·도착 시각의 배열이다.
-- NO_RESULT는 정상 응답인데 편이 없는 경우다. 장애와 한도 초과는 저장하지 않는다.
CREATE TABLE transport_fare_cache (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    origin_node_id BIGINT NOT NULL,
    destination_node_id BIGINT NOT NULL,
    service_date DATE NOT NULL,
    state VARCHAR(20) NOT NULL,
    trips JSON NOT NULL,
    fetched_at DATETIME(3) NOT NULL,

    UNIQUE KEY uk_transport_fare_cache_route_date (origin_node_id, destination_node_id, service_date),
    INDEX idx_transport_fare_cache_fetched (fetched_at),
    CONSTRAINT fk_transport_fare_cache_origin
        FOREIGN KEY (origin_node_id) REFERENCES transport_nodes(id),
    CONSTRAINT fk_transport_fare_cache_destination
        FOREIGN KEY (destination_node_id) REFERENCES transport_nodes(id),
    CONSTRAINT chk_transport_fare_cache_state CHECK (state IN ('FARES', 'NO_RESULT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
