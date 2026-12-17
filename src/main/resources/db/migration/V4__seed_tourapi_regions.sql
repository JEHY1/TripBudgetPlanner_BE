INSERT INTO regions (parent_id, code, name) VALUES
    (NULL, '1', '서울특별시'),
    (NULL, '2', '인천광역시'),
    (NULL, '3', '대전광역시'),
    (NULL, '4', '대구광역시'),
    (NULL, '5', '광주광역시'),
    (NULL, '6', '부산광역시'),
    (NULL, '7', '울산광역시'),
    (NULL, '8', '세종특별자치시'),
    (NULL, '31', '경기도'),
    (NULL, '32', '강원특별자치도'),
    (NULL, '33', '충청북도'),
    (NULL, '34', '충청남도'),
    (NULL, '35', '경상북도'),
    (NULL, '36', '경상남도'),
    (NULL, '37', '전북특별자치도'),
    (NULL, '38', '전라남도'),
    (NULL, '39', '제주특별자치도')
ON DUPLICATE KEY UPDATE name = VALUES(name);
