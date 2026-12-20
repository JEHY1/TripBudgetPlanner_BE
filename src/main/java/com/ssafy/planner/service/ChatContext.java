package com.ssafy.planner.service;

import com.ssafy.planner.model.TripRecord;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 질문 하나에 답하는 동안 서버가 정한 값. 사용자와 여행은 인증된 요청에서 정하며 모델의 인자로 받지 않는다.
 *
 * @param trip 고른 여행. 고르지 않았으면 null
 * @param history 앞선 질문과 답변. 오래된 것부터
 * @param previousPlaces 이 대화에서 이미 추천한 장소(ID → 이름). 최근 것부터
 * @param seed 장소 순서를 섞는 값
 * @param remaining 전체 제한 시간에서 남은 시간
 */
record ChatContext(
        TripRecord trip,
        LocalDate today,
        List<Exchange> history,
        Map<Long, String> previousPlaces,
        long seed,
        Supplier<Duration> remaining) {

    record Exchange(String question, String answer) {
    }

    /** 추천할 축제가 겹쳐야 하는 기간의 첫날. 이미 지난 날은 뺀다. */
    LocalDate eventFrom() {
        return trip == null || trip.startDate().isBefore(today) ? today : trip.startDate();
    }

    /** 기간의 마지막 날. 여행을 고르지 않았으면 끝을 정하지 않는다(null). */
    LocalDate eventTo() {
        return trip == null ? null : trip.endDate();
    }
}
