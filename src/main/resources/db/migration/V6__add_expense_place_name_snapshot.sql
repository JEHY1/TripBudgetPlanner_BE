-- 소비에 연결 장소 이름 스냅샷을 저장한다. 장소가 제거돼도 소비 응답에 이름이 남는다.
-- 장소 없는 소비(공통 비용)는 NULL이다.
ALTER TABLE expenses
    ADD COLUMN place_name VARCHAR(200) NULL AFTER trip_place_id;

-- 기존 소비는 현재 장소 이름으로 채운다.
UPDATE expenses e
    JOIN trip_places p ON p.trip_id = e.trip_id AND p.id = e.trip_place_id
SET e.place_name = p.name
WHERE e.trip_place_id IS NOT NULL;
