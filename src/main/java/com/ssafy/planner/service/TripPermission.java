package com.ssafy.planner.service;

/**
 * 여행 하위 작업에 필요한 권한(결정 D48). {@link TripAccess}의 모든 진입점은 호출자가 이 값을 명시한다.
 * <ul>
 *   <li>{@link #READ}: 여행을 만든 사람과 멤버. 조회.</li>
 *   <li>{@link #EDIT}: 여행을 만든 사람과 멤버. 장소, 예산, 지출, 영수증을 함께 고친다.</li>
 *   <li>{@link #OWNER}: 여행을 만든 사람만. 여행 정보 수정(이름, 지역, 기간), 삭제, 결산, 재개, 멤버 관리.</li>
 * </ul>
 * 멤버가 아니면 권한과 관계없이 404, 멤버지만 권한이 모자라면 403 {@code TRIP_PERMISSION_DENIED}다.
 */
public enum TripPermission {
    READ,
    EDIT,
    OWNER
}
