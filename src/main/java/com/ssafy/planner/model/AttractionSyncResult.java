package com.ssafy.planner.model;

import java.util.List;
import java.util.Map;

/**
 * 관광정보 동기화 한 번의 결과. 부분 실패나 호출 한도로 끝나지 못한 범위가 있으면 COMPLETED가 아니다.
 */
public record AttractionSyncResult(
        long runId,
        Status status,
        int apiCalls,
        List<ScopeResult> scopes,
        /* 지역을 찾지 못해 건너뛴 관광지 수. 키는 법정동 시도 코드이고, 코드가 없는 항목은 "(none)"이다. */
        Map<String, Integer> unmappedRegions) {

    public enum Status {
        /** 서비스 키가 없거나 스케줄이 꺼져 있어 실행하지 않음. */
        SKIPPED,
        /** 모든 범위가 오늘까지 따라잡음. */
        COMPLETED,
        /** 일부 범위가 실패했거나 호출 한도로 다음 실행에 이어서 해야 함. */
        PARTIAL,
        /** 인증 실패·일일 한도 초과 등으로 중단. */
        FAILED
    }

    public enum ScopeStatus {
        COMPLETED,
        /** 이번 실행의 호출 한도를 다 써서 커서를 저장하고 멈춤. 다음 실행이 이어 받는다. */
        INCOMPLETE,
        /** 다른 실행이 같은 범위를 처리 중(커서가 바뀜). */
        CONFLICT,
        FAILED
    }

    public record ScopeResult(
            String scopeKey,
            ScopeStatus status,
            int readCount,
            int writeCount,
            int skipCount,
            int deactivatedCount,
            String errorCode) {
        public ScopeResult(String scopeKey, ScopeStatus status, int readCount, int writeCount, int skipCount, String errorCode) {
            this(scopeKey, status, readCount, writeCount, skipCount, 0, errorCode);
        }
    }

    public int readCount() {
        return scopes.stream().mapToInt(ScopeResult::readCount).sum();
    }

    public int writeCount() {
        return scopes.stream().mapToInt(ScopeResult::writeCount).sum();
    }

    public int deactivatedCount() {
        return scopes.stream().mapToInt(ScopeResult::deactivatedCount).sum();
    }

    public int skipCount() {
        return scopes.stream().mapToInt(ScopeResult::skipCount).sum();
    }
}
