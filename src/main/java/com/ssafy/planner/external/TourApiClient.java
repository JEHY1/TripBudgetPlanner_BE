package com.ssafy.planner.external;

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
            String modifiedTime) {
    }
}
