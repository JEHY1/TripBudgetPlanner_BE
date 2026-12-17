package com.ssafy.planner.external;

import java.util.Optional;

/**
 * 영수증 원본 이미지 비공개 저장소. 구현은 로컬 파일({@link LocalReceiptImageStorage})과
 * S3 호환 객체 저장소({@link S3ReceiptImageStorage}) 두 가지이며 `ssafy.receipt.storage.type`으로 고른다.
 * 키는 DB의 `receipts.storage_key`이며 공개 URL을 만들지 않는다. 키에는 사용자·여행 식별자를 넣지 않는다.
 */
public interface ReceiptImageStorage {
    void store(String storageKey, byte[] content);

    /** 이미지가 없으면 빈 값. */
    Optional<byte[]> read(String storageKey);

    /** 이미 없어도 성공으로 본다. */
    void delete(String storageKey);
}
