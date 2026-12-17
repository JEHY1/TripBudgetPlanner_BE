package com.ssafy.planner.external;

/** 객체 저장소 호출 실패. 메시지에는 버킷 이름·객체 키·자격 증명을 넣지 않는다. */
public class ReceiptImageStorageException extends RuntimeException {
    public ReceiptImageStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
