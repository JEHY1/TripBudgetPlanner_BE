package com.ssafy.planner.dto;

/** openapi `AttractionFee`. */
public record AttractionFeeResponse(String attractionId, FeeState feeState, FeeResponse fee) {
    public enum FeeState {
        READY,
        /** 같은 요청을 다시 보내면 이어서 확인한다. */
        PENDING,
        /** 오늘 조회 몫(전체 또는 사용자)을 다 썼다. */
        LIMITED,
        FAILED,
        /** 지금은 조회하지 않는다. 기간 밖 축제, 제공이 끝난 장소, 아직 안내를 받지 않은 공연, 키 없음. */
        SKIPPED,
        NOT_SUPPORTED
    }
}
