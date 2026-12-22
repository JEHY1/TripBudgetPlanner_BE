package com.ssafy.planner.external;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 공연 제공처(한국문화정보원 한눈에보는문화정보, 15138937). 글은 받은 그대로이고 정리는 서비스가 한다. */
public interface PerformanceApiClient {
    /** 기간이 겹치는 공연과 전시 한 쪽. */
    ListPage list(LocalDate from, LocalDate to, int page);

    /** 요금 글과 링크. 제공처에 그 항목이 없으면 비어 있다. */
    Optional<Detail> detail(String externalId);

    record ListPage(List<Item> items, int totalCount) {
    }

    record Item(
            String externalId, String title, String startDate, String endDate, String place, String realm,
            String area, String sigungu) {
    }

    record Detail(String price, String url) {
    }
}
