-- local 프로필 전용 테스트 시드. Flyway migration이 아니며 운영/기본 DB에는 적용되지 않는다.
-- LocalSeedDataLoader가 attractions 테이블이 비어 있을 때만 실행한다.
-- 값은 모두 테스트용으로 만든 것이며 실제 TourAPI 데이터가 아니다.

-- 관광지 유형(코드는 TourAPI contentTypeId 체계를 따름)
INSERT IGNORE INTO place_types (code, name, sort_order) VALUES
    ('12', '관광지', 1),
    ('14', '문화시설', 2),
    ('39', '음식점', 3),
    ('32', '숙박', 4);

-- 테스트용 하위 지역(상위 시도는 V4 migration에 있음)
INSERT IGNORE INTO regions (parent_id, code, name)
SELECT id, 'LOCAL-1-A', '로컬테스트 서울 A구' FROM regions WHERE code = '1';
INSERT IGNORE INTO regions (parent_id, code, name)
SELECT id, 'LOCAL-39-A', '로컬테스트 제주 A시' FROM regions WHERE code = '39';

-- 테스트용 관광지
INSERT IGNORE INTO attractions
    (external_content_id, external_content_type, region_id, place_type_id, name, description, address,
     image_url, is_active, synced_at, created_at, updated_at)
SELECT s.external_content_id, s.type_code, r.id, t.id, s.name, s.description, s.address,
       NULL, TRUE, UTC_TIMESTAMP(), UTC_TIMESTAMP(), UTC_TIMESTAMP()
FROM (
    SELECT 'LOCAL-SEED-001' AS external_content_id, '12' AS type_code, '1' AS region_code,
           '로컬테스트 궁궐' AS name, '로컬 개발용 테스트 관광지입니다.' AS description,
           '서울 테스트구 테스트로 1' AS address
    UNION ALL SELECT 'LOCAL-SEED-002', '14', '1', '로컬테스트 미술관',
           '로컬 개발용 테스트 문화시설입니다.', '서울 테스트구 테스트로 2'
    UNION ALL SELECT 'LOCAL-SEED-003', '39', '1', '로컬테스트 식당',
           '로컬 개발용 테스트 음식점입니다.', '서울 테스트구 테스트로 3'
    UNION ALL SELECT 'LOCAL-SEED-004', '12', '39', '로컬테스트 오름',
           '로컬 개발용 테스트 관광지입니다.', '제주 테스트시 테스트길 4'
    UNION ALL SELECT 'LOCAL-SEED-005', '32', '39', '로컬테스트 숙소',
           '로컬 개발용 테스트 숙박시설입니다.', '제주 테스트시 테스트길 5'
    UNION ALL SELECT 'LOCAL-SEED-006', '39', '6', '로컬테스트 국밥집',
           '로컬 개발용 테스트 음식점입니다.', '부산 테스트구 테스트로 6'
) s
JOIN regions r ON r.code = s.region_code
JOIN place_types t ON t.code = s.type_code;
