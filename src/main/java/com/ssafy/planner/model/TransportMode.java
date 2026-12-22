package com.ssafy.planner.model;

/** 교통수단. 국내선은 운임을 조회하지 않고 예매 링크와 직접 입력만 준다(결정 D45). */
public enum TransportMode {
    EXPRESS_BUS,
    INTERCITY_BUS,
    TRAIN,
    FLIGHT;

    /** 공식 기준 운임을 조회하고 비교하는 수단인지. */
    public boolean comparable() {
        return this != FLIGHT;
    }
}
