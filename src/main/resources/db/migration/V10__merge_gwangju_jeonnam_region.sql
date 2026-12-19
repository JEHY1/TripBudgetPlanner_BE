-- 2026-07-01 광주광역시와 전라남도가 전남광주통합특별시로 합쳐지면서 TourAPI 법정동 시도 코드가 29, 46에서 12로 바뀌었다.
-- 세종은 36이 아니라 36110으로 온다. 광주와 전남을 지역 하나로 합치고 새 코드를 연결한다(결정 D35).
-- 테이블 구조는 바꾸지 않으므로 전체가 트랜잭션 하나로 적용된다.

-- 1. 광주(code 5)를 참조하던 데이터를 통합 지역이 될 전남 행(code 38)으로 옮긴다. 여행 version과 updated_at은 그대로 둔다.
UPDATE trips t
    JOIN regions old_region ON old_region.id = t.region_id AND old_region.code = '5'
    JOIN regions merged ON merged.code = '38'
SET t.region_id = merged.id;

UPDATE attractions a
    JOIN regions old_region ON old_region.id = a.region_id AND old_region.code = '5'
    JOIN regions merged ON merged.code = '38'
SET a.region_id = merged.id;

UPDATE regions child
    JOIN regions old_region ON old_region.id = child.parent_id AND old_region.code = '5'
    JOIN regions merged ON merged.code = '38'
SET child.parent_id = merged.id;

-- 2. 참조가 없어진 광주 행을 지우고 전남 행을 통합 지역으로 바꾼다.
DELETE FROM regions WHERE code = '5';
UPDATE regions SET name = '전남광주통합특별시', ldong_regn_code = '12' WHERE code = '38';
UPDATE regions SET ldong_regn_code = '36110' WHERE code = '8';

-- 3. 코드를 몰라 건너뛴 관광지를 다음 동기화가 한 번 다시 받게 표시한다.
--    관광지 적재를 시작한 적이 없는 DB는 처음부터 새 코드로 받으므로 표시하지 않는다.
INSERT INTO attraction_sync_state (source, scope_key, updated_at)
SELECT started.source, CONCAT('regionBackfill:', codes.ldong_regn_code), UTC_TIMESTAMP()
FROM (SELECT DISTINCT source FROM attraction_sync_state WHERE scope_key LIKE 'contentType:%') started
    CROSS JOIN (SELECT '12' AS ldong_regn_code UNION ALL SELECT '36110') codes;
