package com.ssafy.planner.external;

import java.time.Duration;
import java.util.List;

/**
 * 한국관광공사 TourAPI(KorService2) 경계. 호출 한 번은 HTTP 요청 한 번이며 재시도는 하지 않는다
 * (재시도·호출 한도 관리는 동기화 서비스가 맡는다). 실패는 {@link TourApiException}으로 알린다.
 */
public interface TourApiClient {
    /** 법정동 시도 목록(`ldongCode2`, 시도코드 미지정). */
    List<TourApiRegion> fetchSidoRegions();

    /** 관광정보 동기화 목록(`areaBasedSyncList2`) 한 페이지. */
    TourApiPage fetchSyncPage(SyncPageQuery query);

    /**
     * 행사 정보 목록(`searchFestival2`) 한 페이지. 축제의 기간은 이 목록에만 있다.
     * @param eventStartDate 행사 시작일 하한(yyyyMMdd)
     */
    TourApiFestivalPage fetchFestivalPage(String eventStartDate, int pageNo, int numOfRows);

    /** 공통 정보(`detailCommon2`)의 개요 원문. HTML 태그가 섞일 수 있다. 없으면 null. */
    String fetchOverview(String contentId, Duration timeout);

    /**
     * 요금 안내 원문. 관광지(12)는 반복정보(`detailInfo2`)의 입장료, 관람료, 시설이용료 항목이고,
     * 문화시설(14)과 축제(15)는 소개정보(`detailIntro2`)의 이용요금이다. 없으면 빈 목록.
     */
    List<TourApiFee> fetchFees(String contentId, String contentTypeId, Duration timeout);

    /**
     * @param contentTypeId 관광타입. null이면 모든 유형
     * @param modifiedDate 수정일(yyyyMMdd). null이면 수정일 조건 없음
     * @param showflag "1"이면 표출 콘텐츠만, null이면 표출·비표출 모두
     * @param arrange 정렬(A=제목순, C=수정일순, D=생성일순)
     * @param lDongRegnCd 법정동 시도 코드. null이면 전국
     */
    record SyncPageQuery(
            String contentTypeId,
            String modifiedDate,
            String showflag,
            String arrange,
            int pageNo,
            int numOfRows,
            String lDongRegnCd) {
        public SyncPageQuery(
                String contentTypeId, String modifiedDate, String showflag, String arrange, int pageNo, int numOfRows) {
            this(contentTypeId, modifiedDate, showflag, arrange, pageNo, numOfRows, null);
        }
    }

    /** @param name 항목 이름. 이용요금 필드에서 온 글이면 null */
    record TourApiFee(String name, String text) {
    }

    record TourApiRegion(String code, String name) {
    }

    record TourApiPage(List<TourApiItem> items, int pageNo, int numOfRows, int totalCount) {
    }

    /** 응답 원본 필드 중 내부 카탈로그에 쓰는 값만 담는다. 없는 값은 null. */
    record TourApiItem(
            String contentId,
            String contentTypeId,
            String title,
            String addr1,
            String addr2,
            String firstImage,
            String lDongRegnCd,
            String showflag,
            String modifiedTime,
            String mapX,
            String mapY) {
    }

    record TourApiFestivalPage(List<TourApiFestival> items, int totalCount) {
    }

    /** 기간은 yyyyMMdd 원문 그대로다. */
    record TourApiFestival(String contentId, String startDate, String endDate) {
    }
}
