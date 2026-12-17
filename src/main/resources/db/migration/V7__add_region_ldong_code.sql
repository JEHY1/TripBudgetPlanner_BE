-- TourAPI KorService2(v4.4) 관광정보 응답은 지역을 법정동 시도 코드(lDongRegnCd)로만 준다.
-- V4에서 넣은 시도 행(code = 예전 areaCode)에 법정동 시도 코드를 연결해 관광지 동기화가 region_id를 찾게 한다.
-- 기존 code/name 값과 다른 행(local 시드의 LOCAL-* 하위 지역 등)은 바꾸지 않는다.
ALTER TABLE regions
    ADD COLUMN ldong_regn_code VARCHAR(10) NULL,
    ADD UNIQUE KEY uk_regions_ldong_regn_code (ldong_regn_code);

UPDATE regions
SET ldong_regn_code = CASE code
        WHEN '1' THEN '11'
        WHEN '2' THEN '28'
        WHEN '3' THEN '30'
        WHEN '4' THEN '27'
        WHEN '5' THEN '29'
        WHEN '6' THEN '26'
        WHEN '7' THEN '31'
        WHEN '8' THEN '36'
        WHEN '31' THEN '41'
        WHEN '32' THEN '51'
        WHEN '33' THEN '43'
        WHEN '34' THEN '44'
        WHEN '35' THEN '47'
        WHEN '36' THEN '48'
        WHEN '37' THEN '52'
        WHEN '38' THEN '46'
        WHEN '39' THEN '50'
    END
WHERE parent_id IS NULL
  AND code IN ('1', '2', '3', '4', '5', '6', '7', '8', '31', '32', '33', '34', '35', '36', '37', '38', '39');
