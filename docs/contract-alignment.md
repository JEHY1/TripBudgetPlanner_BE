# API 계약 정합성 정리 (BE ↔ FE 문서)

- 작성일: 2026-12-17
- 비교 대상
  - **BE 문서**: `TripBudgetPlanner_BE/docs` (`openapi.yaml`, `API_명세_초안.md`(구현 전 초안, 기준은 `openapi.yaml`), `FE_BE_API_계약_영수증_알림_멱등성_명세.md`, `FE_인증_연동_가이드.md`, `데이터_모델_및_배치_명세.md`)
  - **FE 문서**: `TripBudgetPlanner_FE/docs` (`API_명세_초안.md`는 BE보다 이전 판, 계약/요구사항/데이터 모델 문서는 BE와 같은 내용. `openapi.yaml`, `FE_인증_연동_가이드.md`는 없음)
  - **참고 구현**: BE `AuthController`/`TripController`/`TripService`/DTO, FE `src/domains/*/types.ts`, `tripStore.ts`, 화면 컴포저블. FE에는 아직 API 클라이언트(`api.ts`)가 없고 `localStorage` 데모 상태만 있다.
- 기준 우선순위: `요구사항_명세서.md` > `openapi.yaml` > 상세 계약 문서 > API 초안 > 구현
- 이번 단계 범위: 문서만 고친다. BE 문서는 아래 결정안대로 이미 수정했다. FE 저장소는 다음 단계에서 같은 결정안으로 고친다. 코드는 바꾸지 않았다.

표의 "수정할 쪽"
- **BE**: 이번 PR에서 BE 문서를 수정함
- **FE문서**: FE 저장소 `docs/`를 다음 단계에서 수정
- **FE코드**: FE 구현이 서버 연동할 때 맞춰야 함(문서 결정만 기록)
- **BE구현**: 문서가 앞서 나감. BE 코드 후속 작업 필요

## 요약

- 불일치·모호 항목: **54건** (인증 5, 공통 규약 11, 여행 7, 장소 5, 예산 5, 소비 5, 관광정보 5, 리포트 4, 영수증 4, 알림 1, 기타 2)
- "결정 필요"(요구사항에 근거가 없는 정책): **8건**(D8은 D4 결정 중 추가). 2026-12-17에 8건 모두 확정
- 구현 단계 추가 결정 **4건**(D9~D12: 소비 장소 이름 스냅샷, 영수증 목록 API, final 리포트 생성 시점, 예산 초과 기준). 2026-12-17 확정·반영(11.2절)
- 주요 항목
  1. 버전 충돌 응답이 문서마다 409/412로 달랐음. 구현대로 `412 VERSION_CONFLICT`, If-Match 누락은 `428 PRECONDITION_REQUIRED`로 통일하고, 버전 기반 쓰기는 모두 If-Match 필수로 정함.
  2. 예산 조회·저장 스키마(`initialAllocation`/`currentAllocation`, 자유 형식 `allocations`)가 너무 모호해 FE 예산 화면을 그릴 수 없었음. 장소별·공통비용별 행 구조로 구체화함.
  3. `Trip` 응답에 `initialBudget`이 없었음. FE 화면과 FR-BUD-02가 필요로 하므로 추가함(구현 후속).
  4. 장소 추가 요청(초안: `plannedCost`, `visitedOn` 포함 ↔ openapi/구현: `attractionId`만), 중복 추가(200 또는 409 ↔ 200), 삭제(조건부 ↔ 항상 소프트 삭제)가 서로 달랐음.
  5. 리포트 `today`/`byCategory`/`byPlace`/`byDay`가 구조 없는 object였음. 필드, 기간 외 행, 권장액 계산식까지 정함.
  6. 영수증 업로드 응답(`createdAt` ↔ `uploadedAt`)과 상태 enum(`DELETED` ↔ `CANCELLED`/`EXPIRED`)이 달랐음.
  7. FE 초안에 인증 세부(15분/30일, CSRF 헤더, 오류 코드)와 Trip PATCH 범위가 예전 내용으로 남아 있음.

## 1. 인증·계정

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| A1 | 토큰 만료·CSRF | Access 15분, refresh 30일. refresh/logout은 허용된 `Origin`과 `X-Refresh-Request: 1`로 CSRF 검사 | refresh 쿠키 "기본안"만 있고 만료와 CSRF 방식이 없음 | NFR-SEC-02 | BE 기준을 따름. 쿠키 이름 `refreshToken`, 경로 `/api/v1/auth`, `SameSite=Strict` | FE문서 |
| A2 | 가입·로그인 오류 | 중복 ID `409 LOGIN_ID_ALREADY_EXISTS`. 계정 없음/비밀번호 틀림은 같은 `401 INVALID_CREDENTIALS`. 제한 초과 `429 RATE_LIMITED` + `Retry-After` | "가입 정책에 맞게 제한" | FR-AUTH-01, FR-AUTH-06 | BE 기준. openapi 응답 설명에 코드를 적음 | BE(openapi), FE문서 |
| A3 | refresh token 원문 저장 | JSON·로그·DB 모두 금지(해시만 저장) | JSON·로그만 금지 | NFR-SEC-01 | BE 기준 | FE문서 |
| A4 | FE 인증 연동 가이드 | `FE_인증_연동_가이드.md` 있음(single-flight refresh, 상태 정리) | 없음 | FR-AUTH-04 | BE 가이드를 FE docs에 그대로 복사함 | FE문서 |
| A5 | 비밀번호 변경 제약 | 가이드: 8자 이상, UTF-8 72바이트 이하, 틀린 현재 비밀번호 `400 INVALID_CURRENT_PASSWORD`. openapi에는 제약 없음 | 없음 | FR-AUTH-05, NFR-SEC-01 | openapi `newPassword`에 `minLength: 8`, `maxLength: 72`와 400 코드 설명을 추가함 | BE |

## 2. 공통 규약

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| B1 | 버전 충돌 상태 코드 | 계약 문서: "412(프로젝트 표준이 409면 409)". 오류표: `VERSION_CONFLICT 409/412`. 구현: `412 VERSION_CONFLICT`, 누락 시 `428 PRECONDITION_REQUIRED` | 계약 문서 같음 | NFR-REL-01 | `412 VERSION_CONFLICT`, `428 PRECONDITION_REQUIRED`로 확정. 잘못된 형식은 `400 INVALID_IF_MATCH` | BE, FE문서 |
| B2 | If-Match 필수 여부 | Trip PATCH, 장소 PATCH만 필수. 예산 PUT, 장소 DELETE, 소비 PATCH/DELETE는 선택. 장소 예산 PUT은 헤더 자체가 없음. 구현: 장소 DELETE도 필수 | 계약 문서: "If-Match 또는 body version" | NFR-REL-01, FR-EXP-05 | 버전이 있는 쓰기는 모두 `If-Match` 헤더 필수(body `version`은 쓰지 않음). trip·장소·예산은 **trip version**, 소비는 **소비 version**. 응답 `ETag`를 다음 `If-Match`에 씀. 장소 DELETE는 구현이 헤더 없는 요청을 허용하던 버그를 고쳐 누락 `428`, 불일치 `412`(이미 제거된 장소는 헤더가 있으면 204 유지) | BE, FE문서, BE구현 |
| B3 | 403과 404 | API 초안: 403 "권한 없음", 404 "없거나 소유 아님". 계약: 타인 리소스는 404 | 같음 | 3.2 권한 원칙 | 타인 리소스는 항상 `404 RESOURCE_NOT_FOUND`. 403은 `CSRF_VALIDATION_FAILED`와 운영자 API에만 씀 | BE, FE문서 |
| B4 | 422 사용 여부 | 정의 없음 | 정의 없음 | — | 422는 쓰지 않음. 검증 오류는 모두 400 | BE, FE문서 |
| B5 | 필드 단위 오류 | `VALIDATION_ERROR`면 "해당 필드 오류 표시"라고 했지만 Problem에 필드 정보가 없음 | 같음 | NFR-A11Y-01(오류 안내) | Problem에 선택 확장 필드 `errors: [{ field, code, message }]` 추가 | BE, FE문서, BE구현 |
| B6 | 오류 응답 부가 정보 | `RECEIPT_ALREADY_CONFIRMED`는 "기존 expenseId 반환", `IDEMPOTENCY_RESULT_EXPIRED`는 "resource reference 반환"이라고만 함 | 같음 | FR-REC-04, FR-EXP-05 | Problem 확장 필드 `expenseId`, `resourceId`, `resourceLocation`을 해당 코드에서만 씀 | BE, FE문서 |
| B7 | 401 응답 명세 | openapi 보호 operation 34개에 401이 빠져 있음 | — | FR-AUTH-02 | 모든 보호 operation에 `401` 추가 | BE |
| B8 | 페이지 범위 초과 | "기본 20/최대 100(조정 가능)". 구현: 범위 밖이면 `400 INVALID_PAGE` | "조정 가능" | NFR-PERF-02 | 보정(clamp)하지 않고 `400 INVALID_PAGE` | BE, FE문서 |
| B9 | 목록 정렬 | 대부분 정의 없음(관광지는 "제품에서 결정") | 같음 | FR-ATT-02(페이지 이동 일관성) | 클라이언트 `sort` 파라미터는 없음. 여행 `startDate ASC, id ASC`(구현과 같음), 장소 `sortOrder ASC, id ASC`, 소비 `spentOn DESC, createdAt DESC, id DESC`, 관광지 `name ASC, id ASC`, 리포트 이력 `reportDate DESC, id DESC`, 알림 `createdAt DESC, id DESC`, 영수증 목록 `uploadedAt DESC, id DESC`(D10) | BE, FE문서 |
| B10 | enum 대소문자 | Trip status `PLANNING/ONGOING/COMPLETED`, category 소문자 | FE 모델: `TripStatus` 소문자, `completed: boolean` | 요구사항 6장은 `planning/ongoing/completed`(상태 이름 정의) | 요구사항 6장은 상태 정의로 보고 wire는 대문자를 유지. 상태(여행·영수증·알림)는 대문자, 분류(category, 공통비용, report kind)는 소문자. FE adapter가 변환 | BE, FE문서, FE코드 |
| B11 | 완료 여행 쓰기 차단 | 구현: `409 TRIP_COMPLETED`. openapi에는 Trip PATCH 외에 409가 없음 | 언급 없음 | FR-TRIP-03 | 여행 수정, 장소 추가/수정/삭제, 장소 예산, 예산, 소비 생성/수정/삭제, 영수증 업로드/확정은 재개 전까지 `409 TRIP_COMPLETED`. 단 `If-Match`를 먼저 비교한다(11.22 "완료된 여행의 412와 409") | BE, FE문서 |

## 3. 여행

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| C1 | Trip PATCH 범위 | 이름·지역·기간만(`If-Match` 필수). 예산은 예산 API에서. `budget`을 보내면 `400 BUDGET_UPDATE_NOT_SUPPORTED` | "이름·지역·기간·현재 예산 수정" | FR-BUD-02 | BE 기준 | FE문서 |
| C2 | GET trip 응답 범위 | "여행 상세" | "여행 상세 및 요약" | — | 요약은 `GET /budget`, `GET /reports/summary`로 분리. trip 상세는 `Trip`만 | FE문서 |
| C3 | Trip 응답 `initialBudget` | openapi `Trip`에 없음 | FE 모델 `Trip.initialBudget`을 예산/리포트/완료 화면에 표시 | FR-BUD-02 | `Trip`에 `initialBudget`(nullable)을 필수 필드로 추가. 예산 없이 만든 여행은 예산 API로 처음 non-null 예산을 저장할 때 한 번만 고정 | BE, BE구현 |
| C4 | 지역 표현 | `regionId`(문자열 ID) | FE 모델 `region: string`(이름) | FR-TRIP-01 | wire는 `regionId`. 이름은 `GET /regions`로 FE가 변환 | FE코드 |
| C5 | 상태 계산·삭제 정책 | `completedAt`이 있으면 COMPLETED, 아니면 Asia/Seoul 오늘 기준 시작 전 PLANNING, 시작일부터 ONGOING. 여행 삭제 API 없음 | 없음 | 6장, FR-TRIP-02 | BE 기준. 삭제는 `DELETE /trips/{tripId}` 소프트 삭제(결정 D1) | BE, FE문서, BE구현 |
| C6 | 여행 이름 검증 | openapi `maxLength: 100`만. 구현: trim 후 1~100자, 위반 시 `400 INVALID_TRIP_NAME` | 없음 | FR-TRIP-01 | openapi에 `minLength: 1`과 trim 규칙을 적음 | BE |
| C7 | 일정 잠금·완료 조건 | 구현에만 있음: 시작일 이후 일정 변경 `409 TRIP_DATES_LOCKED`, 방문일 충돌 `409 TRIP_DATES_CONFLICT_WITH_VISITS`, 시작 전 완료 `409 TRIP_NOT_STARTED`, complete/reopen 반복 호출은 200 | 없음 | 요구사항 8.6 미결정 | 일정은 시작 후에도 자유 변경(결정 D4, `TRIP_DATES_LOCKED` 문서에서 제거). 방문일이 새 기간 밖이면 `409 TRIP_DATES_CONFLICT_WITH_VISITS`로 거부(결정 D8), complete/reopen 동작은 문서화. 시작 전 완료는 금지 유지(결정 D5) | BE, FE문서, BE구현 |

## 4. 여행 장소

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| D1 | 장소 추가 요청 필드 | API 초안 예시 `{ attractionId, plannedCost, visitedOn }` ↔ openapi/구현 `attractionId`만(`additionalProperties: false`) | 초안 예시 같음 | FR-TRIP-04 | `attractionId`만 받음. 예상 비용은 장소 예산 PUT, 방문일은 장소 PATCH로 설정 | BE(초안), FE문서 |
| D2 | 같은 관광지 다시 추가 | 초안: "기존 리소스 반환 또는 409 중 하나" ↔ openapi/구현: 200 기존/복원 | 초안 같음 | FR-TRIP-04(중복 저장 금지) | 신규 `201`. 이미 있으면 `200` + 기존 장소, 제거된 장소면 복원 후 `200`. 409는 쓰지 않음 | BE(초안), FE문서 |
| D3 | 장소 삭제 방식 | 초안: "이력 참조가 있으면 소프트 삭제" ↔ 구현: 항상 `removedAt` 설정 | 초안 같음 | FR-TRIP-05 | 항상 소프트 삭제. 목록은 제거되지 않은 장소만 반환 | BE, FE문서 |
| D4 | 장소 예산 PUT 동시성 | openapi에 If-Match, ETag, 409 없음 | — | NFR-REL-01 | trip version `If-Match` 필수, 응답 `ETag`, 409/412/428 추가 | BE |
| D5 | FE 장소 모델 | `TripPlace { id(tripPlaceId), attractionId, name, address, imageUrl, plannedCost(nullable), visitedOn, sortOrder, removedAt }` | FE `SavedPlace { attractionId, plannedCost: number, visitedAt }`(tripPlaceId 없음) | FR-TRIP-05 | FE는 `tripPlaceId`를 보관하고 `visitedAt`→`visitedOn`으로 바꿈. `plannedCost: null`은 "미정"으로 표시. 표시 정보는 장소 스냅샷 사용 | FE코드 |

## 5. 예산

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| E1 | 예산 조회 구조 | `initialAllocation`, `currentAllocation`이 정수 하나. 장소별·공통비용별 행 없음 | 예산 화면은 장소별/공통비용별 계획·소비·색상 행이 필요 | FR-BUD-01, FR-BUD-03, FR-EXP-04 | `BudgetSummary`: `budget, initialBudget, spent, remaining, spentRate, allocated, unallocated, initialAllocated, initialPlanFrozenAt, places[], commonCosts[], version`. `places[]`: `{ tripPlaceId, name, plannedCost, initialPlannedCost, includedInInitialPlan, spent }`. `commonCosts[]`: 항상 `transport, lodging, etc` 3행. `currentAllocation`은 `allocated`와 겹쳐 삭제 | BE, FE문서 |
| E2 | 예산 저장 요청 | `{ budget, allocations: map }`(키 정의 없음) | — | FR-BUD-01 | `{ budget, commonCosts: { transport, lodging, etc } }`. 세 키 모두 필수, 값은 0 이상 정수 또는 null | BE, FE문서 |
| E3 | 장소 없는 소비의 공통비용 귀속 | 정의 없음 | FE 구현 `commonKeyOf`: lodging→lodging, transport→transport, 그 밖→etc | FR-BUD-01, FR-EXP-02 | FE 구현 규칙을 계약으로 확정(`CommonCostType` 설명) | BE, FE문서 |
| E4 | 잔액·소진율 표현 | `remaining` 정수/null, `spentRate` number/null(비율인지 %인지 정의 없음) | — | 6장 계산 정의, FR-RPT-02 | `remaining = budget - spent`(초과면 음수), `unallocated = budget - allocated`(음수 허용). `spentRate`는 비율(0.8 = 80%), 소수 4자리 반올림. 예산이 null이면 셋 다 null, 예산이 0이면 `spentRate`만 null | BE, FE문서 |
| E5 | 계획 금액 미정 | `plannedCost` nullable | FE `plannedCost: number`, 공통비용 기본 0 | FR-BUD-01 | null은 "미정"이며 `allocated` 계산에서는 0으로 봄 | FE코드 |

## 6. 소비

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| F1 | 검색 `keyword` | API 초안에 있음, openapi에 없음 | 초안에 있음 | FR-EXP-03 | openapi에 `keyword` 추가(메모와 장소 스냅샷 이름, 부분 일치, 대소문자 무시). 이후 결정 D28로 상호 추가 | BE |
| F2 | `memo` 필수 여부 | openapi `ExpenseCreate`, `ReceiptConfirm`에서 필수 | 예시에 항상 있음 | FR-EXP-01("선택 메모") | 요청에서는 선택(생략/null이면 빈 문자열 저장), 응답은 항상 문자열. `tripPlaceId`는 생략하지 않고 null을 명시 | BE, FE문서 |
| F3 | 미래 날짜 오류 코드 | "미래일 불허"만 있고 코드 없음 | 같음 | 결정 D6(금지 유지) | Asia/Seoul 오늘보다 뒤면 `400 EXPENSE_DATE_IN_FUTURE`. 다른 여행/제거된 장소는 `400 INVALID_TRIP_PLACE` | BE, FE문서 |
| F4 | FE 소비 모델 | `Expense { tripPlaceId, receiptId, spentOn, createdAt: ISO, updatedAt, version }` | FE `Expense { attractionId, date, createdAt: number }` | FR-EXP-01 | FE는 DTO↔화면 모델 adapter를 둠. `tripPlaceId`(≠ attractionId), `spentOn`, ISO 시각, `version` 보관 | FE코드 |
| F5 | 응답 ETag | 소비 응답에 ETag 없음 | — | NFR-REL-01 | 소비 GET/POST/PATCH 응답에 `ETag: "<version>"` | BE |

## 7. 관광정보

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| G1 | 관광지 필드 | openapi `Attraction`에 소개(`description`)와 유형(`typeId`)이 없음 | FE `Attraction`에 `description`, `type` 있음 | FR-ATT-03 | `description`(nullable, 가짜 값 금지), `typeId`(nullable) 추가 | BE, BE구현 |
| G2 | 정렬·키워드 | 초안: 이름 또는 수정 시각 중 "제품 결정" | 같음 | FR-ATT-02 | `name ASC, id ASC`. keyword는 trim 후 이름 부분 일치, 빈 값은 무시 | BE, FE문서 |
| G3 | 장소 유형 값 | `GET /attraction-types`의 `{ id, code, name }` | FE `PlaceType` 한글 라벨 3개 고정 | FR-ATT-02 | FE는 `/attraction-types` 응답으로 필터를 그리고 `typeId`로 검색 | FE코드 |
| G4 | 지역 목록 형태 | openapi 응답 설명은 "Region tree"인데 스키마는 평면 배열. 구현: `code` 숫자순, `id` 순 | FE 지역 목록 고정값 | FR-ATT-02 | 평면 배열 + `parentId`로 계층 표현. 고정 숫자 ID를 쓰지 않음 | BE, FE코드 |
| G5 | 관광지 API 인증 | "공개/정책 결정" | 같음 | 3.2(배포 정책에 따름) | 인증 필수, 토큰 없으면 `401 UNAUTHORIZED`(결정 D2). `/regions`, `/attraction-types`는 공개 유지 | BE, FE코드 |

## 8. 리포트

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| H1 | summary 하위 구조 | `today`, `byCategory`, `byPlace`, `byDay`가 구조 없는 object | 리포트 화면은 유형·장소·일자 차트와 "기간 외" 열이 필요 | FR-RPT-02, FR-TRIP-06, 6장 | `today { date, amount, count, byCategory[] }`, `byCategory[] { category, amount, count }`, `byPlace[] { tripPlaceId, commonCostType, name, amount, count }`(금액 내림차순, 제거된 장소 포함, 공통 비용 행 `name`은 `교통`/`숙박`/`기타` 고정), `byDay[] { date, outsideTrip, amount, count }`(여행 기간 모든 날짜 + 기간 외 1행). 각 그룹 합 = `spentTotal`. `initialBudgetDiff = spentTotal - initialBudget` 추가 | BE, FE문서 |
| H2 | 권장액 계산 | 6장 식만 있음, 남은 일수와 반올림 정의 없음 | — | 6장, FR-RPT-04 | `remainingDays` = `asOf`부터 `endDate`까지(양끝 포함, 여행 기간으로 제한). `dailyRecommendedAmount = floor(max(currentBudget - spentTotal, 0) / remainingDays)`, 예산이 null이거나 `remainingDays = 0`이면 null. `asOf` 기본값은 Asia/Seoul 오늘. 남은 일수에 `asOf` 당일 포함(결정 D7) | BE, FE문서 |
| H3 | 저장 스냅샷 구조 | `numericSnapshot`이 자유 object | — | FR-RPT-05 | `numericSnapshot`은 `ReportSummary`와 같은 구조 | BE |
| H4 | 예산 미정 표시 | null 반환 | FE 리포트/완료 화면은 `initialBudget ?? 0`으로 차이를 계산 | FR-RPT-02(미정을 0원처럼 표시 금지) | FE는 null이면 차이 대신 "미정" 표시(`initialBudgetDiff: null`) | FE코드 |

## 9. 영수증

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| I1 | 업로드 202 응답 | API 초안: `createdAt` ↔ 계약/openapi: `uploadedAt`, `pollAfterSeconds`, `Location` | 초안 같음 | FR-REC-02 | 계약/openapi 기준 | BE(초안), FE문서 |
| I2 | 상태 enum | API 초안: `DELETED` ↔ 계약/openapi: `CANCELLED`, `EXPIRED` | 초안 같음 | FR-REC-05, FR-REC-07 | `UPLOADED, PROCESSING, REVIEW_REQUIRED, CONFIRMED, FAILED, CANCELLED, EXPIRED` | BE(초안), FE문서 |
| I3 | 확정 요청 필수 필드 | openapi에서 `memo`, `merchantName` 필수 | 예시에 있음 | FR-REC-04(메모 선택) | `amount, spentOn, category, tripPlaceId`만 필수 | BE |
| I4 | 오류 코드 | 재시도 불가 상태, 파일 오류 코드가 정의되지 않음 | — | FR-REC-02, FR-REC-05 | `409 RECEIPT_NOT_RETRYABLE`(FAILED가 아닐 때), `413 FILE_TOO_LARGE`, `415 UNSUPPORTED_MEDIA_TYPE`, `400 INVALID_IMAGE`, 미확정 아닌 receipt DELETE는 `409 RECEIPT_ALREADY_CONFIRMED` | BE, FE문서 |

## 10. 알림·기타

| # | 항목 | BE 문서 | FE 문서 | 요구사항 근거 | 결정안 | 수정할 쪽 |
|---|---|---|---|---|---|---|
| J1 | 알림 설정 PUT의 `timeZone` | 스키마는 필수인데 `readOnly` | 같음 | FR-RPT-04 | 요청에서 생략 가능. `Asia/Seoul`이 아닌 값은 `400 VALIDATION_ERROR` | BE |
| K1 | 운영 API 태그 | admin batch API가 `Trips` 태그 | — | 3.2(운영 권한 분리) | 리포트 API는 `Reports` 태그로 분리. admin batch API는 이후 MVP 범위 밖으로 정리해 제거(D13) | BE |
| K2 | 구현 범위 안내 | openapi 설명: "REST controller 없음" | — | — | 인증·사용자·지역·여행·장소는 구현됨, 나머지는 계약 목표라고 고침 | BE |

## 11. 결정 필요

요구사항에서 근거를 찾을 수 없어 제품 소유자가 정해야 하는 항목이다. 결정 번호(D1~D8)는 4장 장소 표의 항목 번호와 별개다.

### 11.1 확정 결과 (2026-12-17)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D1 | 여행 삭제 API | (b) `DELETE /trips/{tripId}` 소프트 삭제. `If-Match`(trip version) 필수, `204`. 삭제된 여행과 하위 리소스는 소유자에게도 `404`, 여행 목록·23:00 리포트·알림 생성 대상에서 제외. 장소·소비·영수증·리포트·이미 생성된 알림은 보존(챗봇 대화는 D43에 따라 함께 삭제). 재삭제는 `404`. 요구사항 1.2 "여행 CRUD"의 D에 해당 | openapi, API 초안, 데이터 모델(`trips.deleted_at` 추가 예정) |
| D2 | 관광지 조회 인증 | (b) 인증 필수. `GET /attractions`, `GET /attractions/{id}`에 토큰이 없으면 `401` | openapi(공개 허용 제거, 401 명시), API 초안 |
| D3 | 여행 대표 이미지 | (b) `Trip`에 `heroImageUrl`을 추가하지 않음. FE는 첫 저장 장소(`sortOrder ASC, id ASC` 첫 항목)의 `imageUrl`을 쓰고, 없으면 기본 이미지 | openapi 변경 없음(필드 없음 유지) |
| D4 | 시작 후 일정 변경 | (c) 자유 변경. `409 TRIP_DATES_LOCKED`는 문서에서 제거. 아래 "일정 변경 시 동작" 참고 | openapi Trip PATCH, API 초안, 계약 문서 오류표, 데이터 모델 |
| D5 | 시작 전 여행 완료 | (a) 금지 유지. 시작일이 Asia/Seoul 오늘보다 뒤인 여행의 완료 요청은 `409 TRIP_NOT_STARTED`. 잘못 만든 여행은 삭제(D1)로 정리 | 기존 문서 그대로(openapi complete 설명) |
| D6 | 소비 미래 날짜 | (a) 금지 유지. Asia/Seoul 오늘 이후 `spentOn`은 `400 EXPENSE_DATE_IN_FUTURE` | 기존 문서 그대로 |
| D7 | 권장액의 남은 일수 | (a) `asOf` 당일 포함. `remainingDays`는 `asOf`부터 `endDate`까지 양끝 포함(여행 기간으로 제한). 23:00 리포트의 당일 권장액 초과 알림(FR-RPT-04)도 당일을 포함한 권장액과 비교. **→ 알림의 비교 기준은 2026-12-20 D40으로 변경**(`remainingDays`와 `dailyRecommendedAmount`는 그대로) | openapi `remainingDays` 설명, API 초안 |
| D8 | 일정 변경 시 기간 밖 방문일 | 거부. 저장된 장소의 `visitedOn`이 새 기간 밖이 되는 일정 변경은 `409 TRIP_DATES_CONFLICT_WITH_VISITS`(현재 구현 유지). 방문일을 자동으로 비우지 않으며, 사용자가 방문일을 먼저 비우거나 옮긴 뒤 다시 변경 | openapi Trip PATCH 설명, API 초안(기존 문구 유지) |

### 11.2 구현 단계 추가 확정 (2026-12-17)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D9 | 제거된 장소의 소비 표시 | `Expense.placeName`(nullable) 스냅샷 추가. 소비 생성 시, 그리고 수정에서 `tripPlaceId`를 바꿀 때 연결 장소 이름을 저장한다(장소를 그대로 둔 수정은 기존 스냅샷 유지). 장소가 제거돼도 응답에 남고, 장소 없는 소비는 null. 키워드 검색도 이 스냅샷을 쓴다. migration `V6__add_expense_place_name_snapshot.sql`, 기존 소비는 적용 시점의 장소 이름으로 채움. `GET /places` 설명("제거된 장소는 소비·리포트 응답의 스냅샷으로 표시")과 맞춤 | openapi `Expense`, `GET /places`, 데이터 모델 3.4 |
| D10 | 영수증 목록 | `GET /trips/{tripId}/receipts` 추가. 소유자만(타인·삭제된 여행 `404`). `status` 필터(반복 또는 쉼표 구분, 잘못된 값 `400 VALIDATION_ERROR` field `status`), 알림과 같은 opaque `cursor` + `limit`(1~100, 기본 20) 규약, 정렬 `uploadedAt DESC, id DESC`. 응답 `ReceiptPage { items: Receipt[], nextCursor }`(기존 `Receipt` 스키마 재사용). 취소·만료 영수증도 필터하지 않으면 포함 | openapi(경로, `ReceiptPage`, 공통 cursor 규칙) |
| D11 | final 리포트 생성 시점 | 여행 완료(`POST /trips/{tripId}/complete`) 시 같은 트랜잭션에서 만든다. `reportDate`는 완료일(Asia/Seoul), `sourceVersion`은 완료 뒤 trip version, 스냅샷은 그날 기준 `ReportSummary`. 여행마다 한 번만(반복 완료·재개 후 재완료 시 다시 만들지 않음). 시작 전 완료(`409`)는 만들지 않음. 알림은 만들지 않음. **→ 재개 후 재완료는 2026-12-20 D39로 변경**(새 집계로 바꿈) | openapi complete·reports 설명, 데이터 모델 3.5 |
| D12 | 예산 초과 알림 기준 | `BUDGET_EXCEEDED`는 **지출 > 예산**(같으면 만들지 않음, 현재 구현 유지). 80% 알림은 지출 ≥ 예산의 80%. 예산이 null 또는 0이면 예산 알림 없음 | openapi `NotificationType`, 데이터 모델 4.2 |

### 11.3 관광정보 동기화 확정 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D13 | 관리자 배치 API | 만들지 않는다(MVP 범위 밖). TourAPI 동기화는 매일 02:00 Asia/Seoul 스케줄러로만 실행한다. `/admin/batches/attractions`, `/admin/batches/attractions/latest`, `BatchExecution`, `Admin` 태그를 openapi에서 제거 | openapi, API 초안 7장, 데이터 모델 4.1 |
| D14 | 원본에서 사라진 관광지 | 물리 삭제 없이 비활성화. 주기적(기본 7일) 전체 재스캔에서 보이지 않은 활성 관광지를 비활성화하고(한 번에 활성 행의 20% 초과면 보류), `showflag=0`은 증분에서 바로 비활성화. 비활성 관광지는 검색에서 빠지고 상세·담기는 `404`. 저장된 여행 장소는 스냅샷 유지 | openapi `/attractions`, `/attractions/{id}`, 데이터 모델 4.1 |
| D15 | 이미지·출처 표시 | 이미지는 URL만 저장. 관광정보·관광 이미지를 보여 주는 화면에 고정 문구 `관광정보 출처: 한국관광공사(TourAPI)` 표시. 이미지는 변형(잘라내기·덧씌우기·필터) 없이 비율 유지. 고정 문구라 응답 필드는 추가하지 않음 | openapi info·`Attraction.imageUrl`·`TripPlace.imageUrl`, 데이터 모델 4.1 |

### 11.4 멱등 키 조회 확정 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D16 | 멱등 키 조회 rate limit | 구현한다. 계약 문서에 한도 값이 없어 보수적으로 정함: 인증 사용자당 고정 창 1분 60회(FE의 2초 간격 재조회 분당 30회를 수용). 기준 단위는 사용자(키는 사용자 범위 안에서만 의미가 있어 키별 한도는 두지 않음). 키 검사에 도달한 모든 조회(키 형식 400·404 포함)를 세고 429는 세지 않음. 초과 시 `429 RATE_LIMITED` + `Retry-After`(창 종료까지 초, 최소 1). 저장소는 로그인 제한과 같은 DB 버킷 테이블이라 다중 인스턴스에서도 한도가 공유되고 migration은 없음 | openapi `/idempotency-operations/{key}`, 계약 문서 7.6 |

### 11.5 영수증 WebP OCR 처리 확정 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D17 | WebP 영수증 OCR | 업로드 형식(JPEG·PNG·WebP)은 그대로 둔다. OCR 제공자(CLOVA 영수증, Azure prebuilt-receipt)가 WebP를 받지 않으므로 서버가 **OCR 호출 직전에 메모리에서 JPEG로 변환**해 보낸다(제공자가 받지 않는 다른 형식도 같은 경로). 저장된 원본 이미지·`mimeType`·보관 기간은 바뀌지 않고 변환본은 저장하지 않는다. 변환 실패(손상·잘린 파일, 한 변 10,000px 또는 4천만 화소 초과)는 제공자를 부르지 않고 기존 실패 흐름(`FAILED`, `ocrErrorCode=OCR_IMAGE_CONVERSION_FAILED`, 재시도·직접 입력)으로 처리한다. 디코더는 TwelveMonkeys `imageio-webp`(BSD-3-Clause, 순수 Java)를 쓴다. API 스키마·DB 변경 없음 | openapi 업로드 설명·`Receipt.ocrErrorCode`, 영수증 OCR PoC 가이드 |

### 11.6 웹 푸시 확정 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D18 | 웹 푸시 방식 | 표준 Web Push(VAPID)를 서버가 직접 보낸다(FCM·SaaS SDK 없음, 외부 서비스 추천 보고서 4장). 암호화(RFC 8291)와 VAPID JWT(RFC 8292)는 JDK 표준 암호 API로 구현하고 `WebPushSender` 인터페이스 뒤에 둔다(BouncyCastle·`web-push` 라이브러리 미사용, RFC 8291 부록 A 테스트 벡터로 검증) | openapi, 계약 문서 6.3~6.5 |
| D19 | 구독 API | `GET /push/vapid-public-key`(인증 필수, 키 없으면 `503 WEB_PUSH_UNAVAILABLE`), `PUT /users/me/push-subscriptions`(endpoint 기준 upsert: 새 201, 같은 endpoint 200·같은 `id`, 다른 사용자가 같은 브라우저에서 등록하면 그 사용자로 이전), `DELETE /users/me/push-subscriptions/{subscriptionId}`(204, 없거나 타인·이미 해제 404). 구독 목록 API는 두지 않는다(endpoint·키 비노출). endpoint는 https + 허용 푸시 서비스 호스트만(`UNSUPPORTED_PUSH_SERVICE`) | openapi |
| D20 | 설정 | `NotificationPreferences.webPushEnabled`(기본 false) 추가. PUT에서 다른 boolean과 같이 **필수**. 유형별 플래그로 만들어진 알림만 푸시로도 보낸다 | openapi `NotificationPreferences` |
| D21 | 발송·재시도 | 알림 insert 트랜잭션 커밋 뒤 비동기 발송. 2xx `SENT`, 404/410 `SUBSCRIPTION_GONE` + 구독 삭제, 429·5xx·네트워크 오류는 1분/5분/15분/1시간 백오프(Retry-After가 더 길면 그 값)로 최초 포함 5회, 그 밖의 4xx·TTL(12시간) 초과는 `FAILED_PERMANENT`. 발송 실패는 알림·리포트를 롤백하지 않는다. 전달은 at-least-once | 계약 문서 6.5, 데이터 모델 3.5 |
| D22 | 토글 해제·로그아웃 순서 | 설정 화면에서 웹 푸시 토글을 끄면 FE는 **1) `PushSubscription.unsubscribe()` 2) `DELETE /users/me/push-subscriptions/{id}`(404는 이미 해제된 것으로 보고 계속) 3) `PUT /users/me/notification-preferences`에 `webPushEnabled: false`** 순서로 호출한다(FE PR #14 동작을 소유자가 계약으로 확정, 2026-12-18). 로그아웃도 같은 1)~2)를 `/auth/logout` 전에 하되 3)은 하지 않는다(`webPushEnabled`는 계정 설정이라 다른 기기 구독은 계속 받는다). 서버 동작은 바뀌지 않는다: `webPushEnabled`가 false면 남은 구독이 있어도 보내지 않고, 이미 해제된 브라우저 구독은 발송 시 404/410으로 삭제된다. API 스키마·DB 변경 없음 | openapi 알림 설정·구독 해제 설명, 계약 문서 6.3 |

### 11.7 관광지 최초 적재 확정 (2026-12-18)

| 번호 | 항목 | 결정 | 반영 위치 |
|---|---|---|---|
| D23 | 기동 시 관광지 최초 적재 | 서버를 처음 띄웠을 때 관광지가 비어 있으면 02:00 동기화(D13~D15)와 같은 `AttractionSyncService.syncAll()`로 전국 전체(관광타입 8종, 지역·유형 포함)를 채운다(소유자 결정). `ApplicationReadyEvent` 뒤 백그라운드에서 돌아 기동을 막지 않는다. 실행 조건은 동기화 대상 관광타입의 관광지가 0건(local 시드 행 제외)이거나 최초 적재를 시작했지만 한 번도 끝나지 않은 범위(`last_success_at` 없음)가 있을 때다(부분 적재 뒤 재시작에서도 이어서 하도록 완료 기록을 함께 본다). 잠금은 02:00 동기화와 같다(인스턴스 안 중복 실행 건너뜀, 인스턴스 간 범위 행 `FOR UPDATE`·커서 비교). 키가 없거나 실패하면 WARN만 남기고 서버는 계속 동작하며 다음 시작이나 02:00에 다시 한다. 빈 테이블에서는 D14 20% 가드의 대상이 0건이라 적재를 막지 않는다. `TOUR_API_INITIAL_LOAD_ENABLED`(기본 true)로 끈다. local 프로필도 TourAPI로 채우며 local 시드는 기본 꺼짐(`LOCAL_SEED_ENABLED=false`)으로 바꾸고 키 없이 볼 때의 선택적 대체로 남긴다. API 스키마·DB 변경 없음 | README, 데이터 모델 4.1.1 |

### 11.8 영수증 OCR 공급자 확정 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D24 | 영수증 OCR 공급자 | **Azure AI Document Intelligence `prebuilt-receipt`**를 쓴다(소유자 결정, 키와 엔드포인트 발급 완료). CLOVA와의 비교 PoC는 실행하지 않았고 필수도 아니다. **실제 영수증 정확도는 아직 확인하지 않았다.** 운영은 `RECEIPT_OCR_PROVIDER=azure`, `AZURE_DOCINTEL_ENDPOINT`, `AZURE_DOCINTEL_KEY`로 켜고, 코드 기본값은 외부 호출이 없는 `local` 그대로다. CLOVA 코드는 선택 가능한 대체 구현으로 남아 있다(`RECEIPT_OCR_PROVIDER=clova`). Azure는 입력과 분석 결과를 최대 24시간 보관하므로 운영 전에 개인정보 처리방침에 Microsoft 처리 위탁을 추가한다(12절 남은 후속). API 스키마·DB 변경 없음 | openapi 업로드 설명, 계약 문서 5.2·10장, 데이터 모델 3.6, 영수증 OCR PoC 가이드, README |

### 11.9 사용성 평가 후속: 로그인 한도, OCR 실패 원인, 로그아웃 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D25 | 로그인 실패 한도 | 아이디 한도(15분 5회, `AUTH_LOGIN_MAX_ATTEMPTS`)와 IP 한도(15분 100회, `AUTH_LOGIN_IP_MAX_ATTEMPTS`)를 **따로** 센다. 전에는 두 버킷이 같은 5회를 써서 한 사람이 5번 틀리면 같은 IP 전체가 막혔다. 아이디가 막힌 뒤의 시도는 IP 횟수에 더하지 않으므로 한 아이디가 쓰는 IP 횟수는 15분에 최대 5회다. 아이디를 바꿔 가며 시도하면 IP 한도에 걸리고, 로그인 성공은 IP 횟수를 되돌리지 않는다. 차단 중에는 창이 끝나도 풀리지 않는다(`Retry-After`와 일치). 아이디는 DB 비교 규칙(대소문자·악센트·전각 무시)으로 묶는다. 계정 존재 여부와 관계없이 응답이 같다. 클라이언트 IP는 기본으로 직접 연결한 주소이며, `AUTH_TRUSTED_PROXIES`에 있는 프록시가 보낸 `X-Forwarded-For`만 쓴다. IPv6는 /64로 묶는다. 응답 형식·DB 변경 없음 | openapi 로그인 429, 인증 가이드, README, `.env.example` |
| D26 | OCR 실패 원인 | 코드 이름과 응답 형식은 그대로 두고 분류를 바로잡는다. Azure 400 중 이미지가 원인인 것(`InvalidContent`, `InvalidContentDimensions`, `InvalidContentLength`, `UnsupportedContent`)은 `OCR_UNREADABLE`(전에는 `OCR_PROVIDER_ERROR`), 분석이 공급자 내부 오류로 끝난 것은 `OCR_PROVIDER_ERROR`(전에는 `OCR_UNREADABLE`), 403 사용량 소진은 `OCR_RATE_LIMITED`(전에는 `OCR_PROVIDER_AUTH_FAILED`). **사진을 다시 찍으면 되는 코드**: `OCR_UNREADABLE`, `OCR_IMAGE_CONVERSION_FAILED`, `OCR_UNSUPPORTED_IMAGE`. **서버 쪽 문제인 코드**: `OCR_PROVIDER_AUTH_FAILED`, `OCR_RATE_LIMITED`, `OCR_PROVIDER_ERROR`, `OCR_TIMEOUT`, `OCR_INTERNAL_ERROR`, `IMAGE_NOT_AVAILABLE`. 모르는 코드는 서버 쪽으로 본다. 실패마다 코드·공급자 이름·HTTP 상태·영수증 ID를 한 줄 로그로 남긴다(인증 실패 ERROR, 한도·공급자 오류·시간 초과·이미지 없음 WARN, 사진 문제 INFO). 키·엔드포인트·이미지·응답 본문은 남기지 않는다 | openapi `Receipt.ocrErrorCode`, 계약 문서 5.2, OCR PoC 가이드 |
| D27 | 로그아웃과 액세스 토큰 | 액세스 토큰에 로그인 세션 ID(`sid` = `refresh_sessions.family_id`)를 넣고, 인증된 요청마다 그 세션이 살아 있는지 확인한다. 로그아웃하면 그 세션의 모든 액세스 토큰이 바로 `401 UNAUTHORIZED`다. refresh 쿠키가 없어도 로그아웃된다. 다른 기기 세션은 유지한다. 비밀번호 변경과 refresh 재사용 감지로 폐기된 세션의 토큰도 바로 거절된다. `sid`가 없는 이전 토큰은 401이며 FE의 기존 refresh 흐름으로 이어진다. 비용은 인증된 요청마다 `idx_refresh_sessions_family`로 한 행을 읽는 SELECT 1회다. 세션 확인 중 DB 오류는 401이 아니라 `500 INTERNAL_ERROR`다. API 응답은 모두 `Cache-Control: no-store`(Spring Security 기본값, 테스트로 고정)이고 `ETag`/`If-Match` 계약은 그대로다. DB 변경 없음 | openapi 공통 규칙·로그아웃·비밀번호 변경, 인증 가이드, 데이터 모델 |

### 11.10 사용성 평가 후속: 지출 상호, 미래 방문일 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D28 | 소비의 상호 | `Expense.merchantName`(nullable, 응답 전용) 추가. 영수증 확정 때 사용자가 확인한 상호를 `expenses.merchant_name`에 스냅샷으로 저장한다. 목록·상세·생성·수정·영수증 확정 응답에 모두 나온다. 영수증 없이 만든 소비와 상호를 비워 확정한 소비는 null이다. 확정 요청에서 `merchantName`을 생략하면 영수증에 남는 값(OCR 후보)과 같다. 소비 수정은 상호를 바꾸지 않고, 영수증이나 이미지가 지워져도 남는다(`receipts.merchant_name`을 읽는 방식은 영수증이 지워지면 사라져서 택하지 않음). 키워드 검색 대상에 상호를 더한다. migration `V9__add_expense_merchant_name_snapshot.sql`, 이미 확정된 영수증의 소비는 영수증에 저장된 상호로 채움(소비 version·`updatedAt`은 그대로) | openapi `Expense`·`ReceiptConfirm`·소비 목록, API 초안, 계약 문서 5장, 데이터 모델 3.4 |
| D29 | 미래 방문일 | BE는 방문 장소 수나 목록을 만들지 않는다. 리포트(summary·daily·final)의 `byPlace`는 방문일이 아니라 소비로 집계하고, 여행 응답에도 방문 집계가 없다. 그래서 BE 집계는 바꾸지 않는다. 방문 여부는 FE가 `TripPlace.visitedOn`으로 정한다: **Asia/Seoul 오늘 이전이거나 오늘이면 방문, 오늘보다 뒤면 방문 예정**. 완료한 여행은 시간이 지나도 결과가 바뀌지 않게 오늘 대신 완료일(`completedAt`의 Asia/Seoul 날짜)과 비교한다. 미래 방문일 저장은 계속 허용한다(계획). 저장된 리포트에는 방문 정보가 없으므로 고쳐 쓰지 않는다. API·DB 변경 없음 | openapi 장소 PATCH·`TripPlace.visitedOn`, 데이터 모델 3.4 |

### 11.11 배포 구성 (2026-12-18)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D30 | 배포 구성 | Oracle Cloud Always Free(서울, A1 VM 1대 2 OCPU/12GB)에서 Docker Compose로 Caddy와 Spring Boot를 띄우고, DB는 같은 VCN의 MySQL HeatWave Always Free를 쓴다(소유자 결정). HeatWave를 못 쓰면 compose `mysql` profile로 대체한다. 먼저 AWS 무료 플랜으로 시작하는 구성은 D32. FE와 API는 **같은 주소**다(FE `VITE_API_BASE_URL=/api/v1`, 쿠키 Secure·Strict 유지). Caddy는 `/api/v1`만 접두어 그대로 백엔드에 넘기고, ETag가 바뀌지 않게 API 응답은 압축하지 않는다. 이미지는 GHCR에 전체 commit SHA 태그로만 올린다(`latest` 없음). 배포는 VM의 `deploy/deploy.sh be|fe <SHA>`가 잠금, 헬스체크, 이전 이미지로 되돌리기를 맡고, GitHub Actions는 이 스크립트만 실행할 수 있는 SSH 키로 부른다. DB 구조는 되돌리지 않으므로 migration은 추가만 하는 것을 원칙으로 한다. 백업은 매일 1회, 14일 보관이다. 영수증 저장소 기준은 AWS S3 그대로이고 처음에는 VM 볼륨도 허용한다. `/actuator/health`만 인증 없이 열고 UP/DOWN만 보여 주며 밖에서는 404다 | `docs/배포_안내서.md`, `deploy/`, `.github/workflows/` |
| D31 | 쓰지 않는 AI 모델 | 지금 기능은 OpenAI·Gemini를 쓰지 않는데 `GOOGLE_API_KEY`가 비어 있으면 자동 구성이 실패해 서버가 기동하지 않았다. `spring.ai.model.*=none`으로 자동 구성을 끈다. 모델을 쓰는 기능을 만들 때 해당 줄을 켜고 키를 필수로 문서화한다. **D42에서 바뀜**: 챗봇은 자동 구성을 켜지 않고 모델을 직접 만들며, 키는 선택이고 없으면 챗봇만 꺼진다 | `application.properties` |
| D32 | AWS 무료 플랜 배포 | 오사카 A1 자리가 없어 소유자가 **AWS 무료 플랜**(서울, 리전은 D34에서 바꿈, EC2 t4g.small, ARM64 2 vCPU/2GB, 최대 6개월)으로 먼저 배포하기로 했다. D30을 대체하지 않는다. A1 자리가 나면 D30 구성으로 옮기므로 Oracle 구성과 기본값은 그대로 유지한다. 한 서버에서 Caddy, Spring Boot, MySQL 컨테이너(D30의 `mysql` profile)를 함께 띄우고, `.env`의 `SERVER_SIZE=small`이 `deploy/compose.small.yaml`을 더해 메모리 상한을 줄인다(합계 1,446MB, 힙 480MB). DB 백업은 `BACKUP_STORAGE=s3`로 S3에 두고, 백업과 영수증 저장은 액세스 키 대신 EC2 IAM 역할(IMDSv2, hop limit 2)을 쓴다. 무료 플랜이 끝나면 계정이 닫히고 S3까지 접근할 수 없으므로 종료 전에 DB와 영수증을 계정 밖으로 옮긴다. 작은 서버를 위해 영수증 이미지 검증은 줄여서 읽고 WebP 변환은 한 번에 한 장만 한다. API·DB 변경 없음 | `docs/배포_안내서.md` A, `deploy/compose.small.yaml`, `deploy/lib.sh`, `ReceiptService`, `ReceiptOcrImageConverter` |

### 11.12 영수증 사진 화소 제한 (2026-12-19)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D33 | 업로드 화소 제한 | 가로 x 세로가 **40,000,000을 넘는 사진은 업로드에서 거절**한다(소유자 결정, 정확히 40,000,000은 받음). 2GB 서버(D32)에서 큰 사진을 펼치다 backend가 다시 시작되는 것을 막는다. JPEG·PNG·WebP 모두 `413 IMAGE_DIMENSIONS_TOO_LARGE`이며, 파일 용량 초과(`413 FILE_TOO_LARGE`)나 손상(`400 INVALID_IMAGE`)과 코드로 구분한다. 픽셀을 펼치거나 저장하기 전에 파일 머리말의 크기만 읽어 판단하므로 거절된 파일은 DB와 저장소에 남지 않고 같은 멱등 키도 쓰이지 않은 상태다. WebP는 캔버스, 애니메이션 프레임, 실제 비트스트림에 적힌 크기를 모두 보고 하나라도 넘으면 거절한다(디코더는 캔버스가 아니라 비트스트림 크기로 메모리를 잡는다). 크기를 읽을 수 없는 WebP는 이제 업로드에서 `INVALID_IMAGE`다(전에는 받은 뒤 OCR에서 실패). 한 변이 65,535픽셀을 넘어도 같은 코드로 거절한다: 40,000,000 x 1 PNG는 화소 수가 제한 안이어도 한 줄을 펼치다 힙 480MB를 넘기는 것을 확인했다. 전에 저장된 큰 WebP의 OCR 재시도는 변환 전에 같은 제한으로 `FAILED`(`OCR_IMAGE_CONVERSION_FAILED`)가 되고 원본은 지우지 않는다. 저장된 JPEG·PNG는 서버가 펼치지 않고 그대로 OCR 공급자에 보내므로 영향이 없다. DB 변경 없음 | openapi 영수증 업로드, 계약 문서 5.3·오류 표, 요구사항 FR-REC-02, 배포 안내서, `ReceiptImageSize` |

### 11.13 AWS 리전 (2026-12-19)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D34 | AWS 리전 | **AWS가 가입 때 자동으로 배정한 리전을 그대로 쓴다**(소유자 결정). 새 가입 방식은 연락처 국가로 리전을 배정하고 연락처를 바꿔도 바뀌지 않는다. 한국은 시드니 `ap-southeast-2`다. D32와 영수증 이미지 저장소(AWS S3)에서 서울로 적었던 리전만 바꾸고 나머지 결정은 유지한다. EC2, 두 버킷, `BACKUP_S3_REGION`, `RECEIPT_S3_REGION`에 같은 리전을 쓴다. 코드와 스크립트의 기본값은 서울(`ap-northeast-2`) 그대로이므로 `.env`에 두 값을 꼭 넣는다. 빠뜨려 리전이 어긋났을 때의 동작은 [미확인]이다. 시드니 예상 비용은 월 약 $22.1이다. 실제 사용자의 데이터가 배정된 리전의 국가(시드니면 호주)에 저장되므로 처리방침에 적는다. 법적 요건은 따로 확인한다. Oracle 리전(D30)과 Azure Korea Central(D24)은 그대로다. 코드·API·DB 변경 없음 | `docs/배포_안내서.md` A, `docs/영수증_이미지_저장소_운영_가이드.md`, `deploy/.env.example` |

### 11.14 전남광주통합특별시 (2026-12-19)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D35 | 광주·전남 지역 표시 | 광주와 전남을 **`전남광주통합특별시` 하나로 표시**한다(소유자 결정). 2026-07-01 통합으로 TourAPI 시도 코드가 29, 46에서 12로 바뀌었고 세종은 36이 아니라 36110으로 와서 두 지역 관광지가 저장되지 않았다. V10이 전남 행(`code` 38)을 통합 지역으로 바꾸고, 광주를 참조하던 여행·관광지를 그 행으로 옮긴 뒤 광주 행을 지운다. `/regions`의 최상위 지역은 16개다. 옛 코드 29, 46, 36이 와도 같은 지역으로 저장한다. 이미 건너뛴 관광지는 배포 뒤 첫 기동에서 두 지역만 다시 받아 채운다(약 44회 호출). 지역을 못 찾아 건너뛴 코드별 건수는 실행 끝에 WARN으로 남긴다. 배포 전에 받은 광주의 `regionId`로 여행을 저장하면 `400 INVALID_REGION`이고, 관광지를 검색하면 빈 목록이다. API 응답 구조 변경 없음 | openapi `/regions` 설명, 데이터 모델 4.1, `V10__merge_gwangju_jeonnam_region.sql`, `AttractionSyncService` |

### 11.15 배포 직전 DB 백업 (2026-12-19)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D36 | 배포 직전 DB 백업 | 자동 배포를 켜면 merge가 곧 migration 적용이 되므로 `deploy.sh be <SHA>`가 **새 이미지를 받은 뒤 컨테이너를 바꾸기 전에 DB를 백업**한다. D30의 매일 1회 백업에 더하는 것이다. 백업이 실패하거나 15분을 넘기면 배포를 멈추고 실행 중인 서비스는 바꾸지 않는다. `BACKUP_BUCKET`이 없으면 백업을 켜지 않은 기존 설치가 막히지 않게 경고만 내고 계속한다. 테이블이 없는 DB(첫 배포)는 빈 백업이 `latest`가 되지 않게 건너뛴다. 같은 SHA가 이미 실행 중이거나 FE 배포면 백업하지 않는다. migration이 있는지는 따로 판별하지 않고 BE 버전이 바뀔 때마다 백업한다. 다른 백업이 진행 중이면 배포만 최대 5분 기다리고, 수동과 타이머 실행은 전처럼 바로 실패한다. Actions 로그가 공개되므로 백업 출력은 VM의 `deploy/.deploy.log`에만 남긴다. Release의 배포 제한 시간은 40분에서 60분으로 늘린다. 자동 배포는 `deploy/` 파일을 바꾸지 않으므로 merge 뒤 VM에서 `git pull --ff-only`를 한 번 해야 새 `deploy.sh`가 쓰인다. API·DB 변경 없음 | `docs/배포_안내서.md` 8~10장, A10, A11, `deploy/deploy.sh`, `deploy/backup-db.sh`, `.github/workflows/release.yml` |

### 11.16 예산 알림 시점 (2026-12-20)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D37 | 예산 알림 시점 | `BUDGET_80_PERCENT`, `BUDGET_EXCEEDED`, `DAILY_TARGET_EXCEEDED`를 밤 11시가 아니라 **지출 저장 직후 바로** 만들고 웹 푸시로 보낸다(소유자 결정). `DAILY_REPORT`는 매일 23:00 그대로다. 세부 동작은 아래 "예산 알림 즉시 판정" 참고 | openapi `NotificationType`·`Notification.reportId`·예산 PUT, 계약 문서 6.1·6.2, 데이터 모델 3.5·4.2, 요구사항 FR-RPT-04, API 초안 |

**예산 알림 즉시 판정(D37)**

1. 판정 시점: 지출 생성, 영수증 확정으로 생긴 지출, 지출 수정(금액이 늘거나 날짜를 오늘로 옮긴 경우), 전체 예산 값 변경. 삭제, 금액 감소, 메모·유형·장소만 바꾼 수정, 장소별·공통 비용 계획 변경은 새로 기준을 넘길 수 없어 판정하지 않는다. 지출을 일괄 저장하거나 동기화하는 API는 없다.
2. 예산 변경: 예산을 줄여 이미 기준을 넘었으면 **바로 알린다**. 예산 값이 바뀌면 `budgetVersion`이 올라 새 임계 사이클이 되는 기존 규칙(계약 6.2)을 그대로 쓰며, 미루면 다음에 적은 작은 지출이나 밤 11시에 뒤늦게 알림이 와서 원인을 알기 어렵다. 예산을 늘렸는데도 80% 이상이면 같은 규칙으로 새 버전에서 한 번 알린다. 예산 변경으로는 오늘 권장액을 판정하지 않는다(오늘 쓴 돈이 늘지 않았다).
3. 계산: 리포트와 같은 `ReportCalculator` 결과와 같은 판정 코드를 쓴다(D12, 오늘 권장액의 비교 기준은 D40). 오늘 권장액은 **지출 날짜가 저장 시점의 오늘(Asia/Seoul)** 일 때만 판정한다. 과거 지출은 권장액을 낮추더라도 즉시 알림을 만들지 않고, 미래 지출은 저장되지 않는다(D6).
4. 여행 시작 전·종료 후: 총예산은 여행 전체 기준이고 기간 밖 지출도 합계에 들어가므로 80%·초과는 시작 전과 종료 후에도 알린다. 오늘 권장액은 오늘이 여행 기간 안일 때만 판정한다. 완료·삭제된 여행은 판정하지 않는다.
5. 80%와 100%를 한 번에 넘으면 **초과 알림 하나만** 만든다. 같은 예산 버전에서 초과를 알린 뒤 지출이 줄어도 80% 알림을 다시 보내지 않는다. 초과 알림을 끄고 80%만 켠 사용자에게는 80% 알림을 보낸다. 23:00에도 같은 규칙을 쓴다. 예산 알림과 오늘 권장액 알림은 뜻이 달라 함께 올 수 있다.
6. 실행: 저장 트랜잭션이 커밋된 뒤 별도 스레드의 새 트랜잭션에서 여행 행을 잠그고 원장을 다시 집계한다. 저장이 롤백되면 판정하지 않고, 판정·푸시가 실패하거나 늦어도 저장 응답은 그대로다. 동시에 저장한 지출과 23:00 배치는 여행 행 잠금으로 차례로 판정하고 dedupe key unique가 최종 중복 방지자다. 멱등 replay는 다시 판정하지 않는다.
7. 23:00 배치는 안전망이다. 여행 기간 안에서 판정이 실패했거나 커밋 직후 서버가 꺼져 놓친 알림만 만든다. 그날 최종 상태로 판정하므로 과거 지출이나 예산·일정 변경 때문에 오늘 사용액이 권장액을 넘게 된 경우도 이때 만든다(기존 동작). 여행 기간 밖에서 놓친 알림은 다음 지출 저장 때 만든다.
8. `reportId`: 저장 직후 만든 알림은 리포트가 없어 null이다. DB(`notifications.report_id` nullable), `Notification.reportId`, `WebPushMessage.reportId`는 이미 null을 허용하므로 migration이 없다.
9. 배포 전 알림: dedupe key가 그대로라 이미 알린 여행은 다시 알리지 않는다. 80%를 넘었지만 아직 알림이 없는 여행은 배포 뒤 첫 지출 저장 때 한 번 알린다.

### 11.17 회원 탈퇴 (2026-12-20)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D38 | 회원 탈퇴 | 유예 기간 없이 **즉시 탈퇴하고 되돌릴 수 없다**(소유자 결정). 현재 비밀번호를 다시 확인하고, 개인정보와 사용자 데이터는 soft delete가 아니라 **실제로 삭제**한다. `POST /users/me/withdrawal` 본문 `{ currentPassword }`, 성공 `204`. migration `V11__add_receipt_image_deletions.sql`(표 추가만). 세부 동작은 아래 "회원 탈퇴 처리" 참고 | openapi, 인증 가이드, API 초안, 계약 문서 7.4, 데이터 모델 3.8·4.3, 요구사항 FR-AUTH-07, 배포 안내서 10장, 이미지 저장소 가이드 |

**회원 탈퇴 처리(D38)**

1. `DELETE /users/me`가 아니라 `POST`다. 비밀번호를 본문으로 보내야 하는데 DELETE 본문은 의미가 정의돼 있지 않고(RFC 9110) OpenAPI도 피하라고 한다. 이 계약의 다른 DELETE에는 모두 본문이 없다. Caddy는 본문을 넘기지만 중간 장비나 클라이언트가 버릴 수 있다. 비밀번호를 URL이나 헤더로 옮기는 방법은 로그에 남을 수 있어 쓰지 않는다.
2. 비밀번호 시도 제한은 **로그인과 같은 횟수를 함께 쓴다**(D25: 아이디 15분 5회, IP 15분 100회). 따로 세면 추측 기회가 두 배가 된다. 그래서 탈퇴 화면에서 5번 틀리면 로그인도 같은 시간 동안 막힌다. 틀린 비밀번호는 비밀번호 변경과 같은 `400 INVALID_CURRENT_PASSWORD`다(401이면 FE가 토큰 만료로 보고 refresh한다).
3. 세션 행을 지우므로 커밋 즉시 모든 기기의 access token과 refresh token이 401이다(D27의 요청마다 세션 확인을 그대로 쓴다). 응답은 refresh cookie도 지운다.
4. 삭제는 한 트랜잭션이고 중간에 실패하면 모두 되돌아간다. 사용자 행과 여행 행을 먼저 잠근다. 먼저 시작한 저장과 업로드는 끝날 때까지 기다렸다가 함께 지우고, 나중에 온 저장은 외래키 검사에서 실패해 `401 UNAUTHORIZED`가 된다(이미 지워진 여행을 찾는 요청은 404). 교착으로 되돌려지면 최대 5번 다시 한다.
5. 영수증 이미지는 되돌릴 수 없으므로 같은 트랜잭션에서 지울 객체 키만 `receipt_image_deletions`에 넣고, 커밋 뒤 1분마다 도는 작업이 지운다. 실패하면 1분부터 최대 1시간 간격으로 성공할 때까지 다시 한다. 사용자 ID나 파일 정보는 남기지 않는다.
6. 처리 중이던 OCR은 결과를 저장할 행이 없어 버려진다. 이미 OCR 공급자에 보낸 이미지는 공급자가 최대 24시간 보관한다(D24). 23:00 배치와 예산 판정은 여행이 없으면 건너뛴다. 푸시는 발송 직전에 다시 확인하고, 이미 보내는 중인 건은 탈퇴 응답이 최대 약 20초 기다린다. 이 대기는 서버 한 대 기준이다. 여러 대로 늘리면 다른 서버가 이미 보내던 한 건은 응답 뒤에 끝날 수 있다. 푸시 서비스가 이미 받아 둔 알림은 서버가 취소할 수 없으므로 FE가 브라우저 구독을 해제한다.
7. 탈퇴한 로그인 ID로 **다시 가입할 수 있다**. 새 사용자 ID를 받으므로 옛 데이터, 옛 토큰, 옛 멱등 응답과 이어지지 않는다. 탈퇴한 ID를 다른 사람이 쓸 수도 있다.
8. DB 백업에는 보관 기간(기본 14일) 동안 남는다. 백업을 복원하면 탈퇴한 사용자가 되살아나므로 서비스를 켜기 전에 다시 지운다(`docs/배포_안내서.md` 10장). 탈퇴 로그에는 사용자 ID도 남기지 않는다.

### 11.18 재결산 리포트와 하루 권장액 알림 기준 (2026-12-20)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D39 | 재결산 시 final 리포트(D11 변경) | 재개한 여행을 다시 완료하면 final 리포트를 **그 시점의 집계로 바꾼다**(소유자 결정). 완료 트랜잭션 안에서 같은 행의 `reportDate`, `sourceVersion`, `numericSnapshot`, `generatedAt`을 갱신하고 `id`는 유지한다. 여행마다 final 리포트는 하나다. 이미 완료된 여행의 반복 완료는 리포트를 바꾸지 않고, 동시 완료는 여행 행 잠금으로 하나만 완료 처리한다. 재개 중에는 이전 결산 리포트가 그대로 남는다. final 리포트는 여전히 알림을 만들지 않으며 일일 리포트와 그 알림은 바뀌지 않는다. 이 변경 전에 이미 재결산한 여행의 리포트는 일괄로 고치지 않으며, 재개 후 다시 완료하면 바뀐다. migration 없음 | openapi complete·reopen·reports, 데이터 모델 3.5, API 초안 |
| D40 | 하루 권장액 초과 알림 기준(D7의 알림 기준 변경) | `DAILY_TARGET_EXCEEDED`는 오늘 지출 합이 **오늘 지출 전 권장액** `floor(max(현재 예산 - 오늘보다 앞선 날짜의 지출 합, 0) / 오늘을 포함한 남은 일수)`보다 **클 때만** 만든다(소유자 결정). 여행 시작 전 날짜의 지출도 앞선 지출에 넣는다. 예산은 판정 시점의 값이다. 저장 직후 판정, 23:00 판정, 알림 본문의 권장액, `payload.recommendedAmount`가 모두 이 값을 쓴다. 이 값이 0원이거나 예산이 미정이면 만들지 않는다. 예: 예산 300,000원인 3일 여행 첫날 100,000원까지는 알림이 없고 100,001원이면 알린다. 판정 시점(D37)과 하루 한 번 중복 방지는 그대로다. `ReportSummary.dailyRecommendedAmount`(지금 남은 돈 기준, 홈과 `DAILY_REPORT` payload가 사용)의 뜻은 바꾸지 않고 새 필드도 추가하지 않는다. migration 없음 | openapi `NotificationType`·`dailyRecommendedAmount`, 계약 문서 6.2, 데이터 모델 4.2, 요구사항 FR-RPT-04·계산 기준, API 초안 |

**일정 변경 시 동작(D4)**

1. `status`는 새 일정과 Asia/Seoul 오늘로 다시 계산한다. 진행 중 여행의 시작일을 미래로 옮기면 다시 `PLANNING`이 된다.
2. 최초 계획 스냅샷(`initialBudget`, 장소·공통 비용의 초기 예상액, `includedInInitialPlan`, `initialPlanFrozenAt`)은 **한 번만 고정**한다. 일정을 바꿔도 다시 고정하거나 해제하지 않는다(FR-BUD-02, FR-BUD-03: 시작 후 변경은 현재 계획에만 반영). 아직 고정되지 않은 여행의 새 시작일이 오늘 이전이면 그 PATCH 요청 안에서 고정한다.
3. 이미 기록된 소비는 수정하거나 거부하지 않는다. 새 기간 밖으로 나간 소비는 총액·유형별·장소별 합계에 그대로 포함하고 리포트 `byDay`의 `outsideTrip` 행에 집계한다(FR-TRIP-06).
4. 일일 리포트는 실행일이 **현재** 기간 안일 때만 만든다. 새 기간 밖 날짜에 이미 저장된 리포트와 발송된 알림은 이력으로 보존한다(FR-RPT-05). 같은 날짜는 dedupe key(`trip:{tripId}:daily-report:{date}`)로 다시 만들지 않는다.
5. `remainingDays`와 `dailyRecommendedAmount`는 조회 시점의 새 기간으로 다시 계산한다.
6. 저장된 장소의 `visitedOn`이 새 기간 밖이 되는 일정 변경은 `409 TRIP_DATES_CONFLICT_WITH_VISITS`로 거부한다(결정 D8). 방문일을 자동으로 비우지 않으며, 사용자가 방문일을 먼저 비우거나 옮긴다.

근거 메모: 2~4는 요구사항 FR-BUD-03, FR-TRIP-06, FR-RPT-05에서 끌어낸 결정이다. 6은 요구사항에 근거가 없어 결정 D8로 확정했다(현재 구현 유지).

### 11.19 장소 데이터 보강 (2026-12-21)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D41 | 축제 기간, 좌표, 소개 | 챗봇(D42)이 쓸 값을 TourAPI에서 채운다. **축제 기간**은 매일 02:00 동기화 뒤 `searchFestival2` 목록으로 전체를 다시 받아 채운다. 배포 뒤 첫 기동 때도 한 번도 끝낸 적이 없으면 바로 받는다. **좌표**는 기존 동기화 목록(`areaBasedSyncList2`)의 `mapx`, `mapy`로 채우고, 이미 적재된 행은 V12가 관광타입 커서를 비워 다음 02:00 동기화부터 전체를 한 번 다시 받는다(호출 한도 안에서 며칠에 나뉠 수 있다). **소개**는 챗봇 대화에 필요한 장소만 `detailCommon2`로 받아 `attractions.description`에 저장하고 다시 쓴다. **하루 호출 수**는 DB에서 Asia/Seoul 날짜별로 센다: 축제 60, 소개 100, 동기화는 나머지 840(D47부터 입장료 40을 떼어 800. 재시도, 재시작 포함)이라 합이 1,000을 넘지 않는다. API 형식 변경 없음(`Attraction.description`이 채워지는 장소가 생긴다). migration `V12__enrich_attractions.sql` | openapi `Attraction.description`, 데이터 모델 3.3·4.1, 배포 안내서 |

### 11.20 여행 도우미 챗봇 (2026-12-21)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D42 | 여행 도우미 챗봇 | 앱 사용법과 국내 관광 질문에 답하고 장소를 **추천만 한다**(소유자 결정). AI는 SSAFY GMS의 `gpt-6-luna`이고 주소, 모델, 키는 환경변수로 바꾼다. 비 올 때 대안 추천과 빠른 질문 버튼이 첫 버전 범위이고 하루 일정 초안은 범위 밖이다. 대화는 마지막 메시지 뒤 30일에 지우며 사용자가 직접 지울 수 있다. migration `V13__add_chat.sql`. 세부 동작은 아래 "챗봇 동작" 참고 | openapi `Chat`, 요구사항 FR-CHAT, 데이터 모델 3.9·4.4, 배포 안내서 |

**챗봇 동작(D42)**

1. 사용 대상: 로그인한 사용자. 여행을 고르지 않아도 된다. 다른 사람의 여행이나 대화, 지워졌거나 기한이 지난 대화는 `404`다. 질문의 `404`는 `errors[0].field`가 `conversationId`인지 `tripId`인지로 어느 쪽인지 알린다(없는 것과 남의 것은 구분하지 않는다).
2. 추천만: 챗봇의 도구는 모두 읽기 전용이다. 여행에 담기는 사용자가 카드의 버튼을 눌러 `POST /trips/{tripId}/places`를 부를 때만 일어난다.
3. AI에 보내는 정보: 질문, 같은 대화의 최근 질문과 답, 선택한 여행의 지역, 기간, 담은 장소 이름, 예산과 남은 금액. **보내지 않는 정보**: 여행 이름, 방문 예정일, 지출 내역, 메모, 상호, 영수증, 로그인 아이디, 닉네임, 사용자 id, 여행 id. 사용자가 질문에 직접 적은 내용은 그대로 전달된다.
4. 장소 검증: 모델이 돌려준 장소 id는 이번 대화에서 서버가 찾아 준 적이 있고 지금 활성인 것만 카드로 만든다. 카드의 이름, 주소, 사진, 기간은 DB 값이다. 걸러진 장소가 있으면 `notices`에 `PLACES_REMOVED`를 넣는다.
5. 축제: 여행을 골랐으면 여행 기간(지난 날은 제외), 아니면 질문의 날짜나 오늘 이후와 겹치는 것만 추천한다. 끝난 축제는 추천하지 않는다. 기간을 모르는 축제는 `eventStatus=UNKNOWN`과 `EVENT_PERIOD_UNKNOWN`으로 표시한다.
6. 날씨: 기상청 단기예보를 먼저 쓰고 없는 날짜는 중기예보를 쓴다. 둘 다 없는 날짜는 예보가 없다고 답한다(`WEATHER_OUT_OF_RANGE`). 조회에 실패하면 날씨 없이 답한다(`WEATHER_UNAVAILABLE`). 예보 발표 시각은 `sources[].issuedAt`에 준다.
7. 횟수: 한 사람 하루 30번, 서비스 전체 하루 300번(모두 설정, Asia/Seoul 자정 기준). AI를 부르기 직전에 센다. 그 전에 거절된 요청, 같은 키의 재전송, AI가 첫 호출부터 거절했거나 연결되지 않은 요청은 세지 않는다. 답한 요청과 AI가 응답하기 시작한 뒤 실패한 요청, 시간 초과는 센다. 대화를 지워도 횟수는 돌아오지 않는다.
8. 동시성: 한 사람은 한 번에 질문 하나(`409 CHAT_IN_PROGRESS`), 서버 전체는 동시에 4개(`503 CHAT_BUSY`)다. AI와 외부 API를 부르는 동안 DB 트랜잭션과 연결을 잡지 않는다.
9. 재전송: 기존 멱등 저장소(`idempotency_operations`)는 처리하는 동안 DB 트랜잭션을 잡고 응답을 90일 보관하므로 쓰지 않는다. 헤더와 오류 코드는 같게 하고 기록은 챗봇 표에 둔다.
    - 이미 만든 답은 꺼짐, 혼잡, 한도 검사보다 **먼저** 돌려준다. AI를 부르기 전에 거절한 질문(400, 404, 409 `CHAT_IN_PROGRESS`와 `CHAT_TRIP_MISMATCH`, 429, 503)과 세지 않은 502는 키를 남기지 않아 나중에 같은 키로 다시 보낼 수 있다.
    - 코드가 없는 5xx(예상하지 못한 500, 프록시 오류) 뒤에는 **같은 키**로 다시 보낸다. 답이 저장됐으면 그 답을, 아무것도 저장되지 않았으면 새로 처리한 답을 받는다. 서버가 멈춰 처리 중으로 남은 질문은 접수 75초 뒤부터 `504 CHAT_TIMEOUT`이 되어 새 키로 물을 수 있고, 다른 질문도 막지 않는다.
    - 대화를 하나 또는 모두 지우면 질문, 답, 추천 장소를 지우고 키의 해시만 남긴다. 답하는 중이던 질문(아직 대화가 없는 첫 질문 포함)과 같은 키의 재전송은 `404`이고 새 대화가 생기지 않는다. 남은 해시는 30일 뒤나 탈퇴할 때 지운다.
10. 장애: AI 키가 없으면 `GET /chat/status`가 `available=false`이고 질문은 `503 CHAT_UNAVAILABLE`이다. AI, 날씨, 관광 API가 멈춰도 서버 기동과 다른 기능은 그대로다.
11. 로그: 질문, 답, 도구 인자와 결과, 키, 요청 주소를 남기지 않는다. 결과 코드, 토큰 수, 걸린 시간, 도구 호출 수만 남긴다. AI가 거절하면 상태 코드와 오류의 `code`, `type`, `param`도 남기되, 64자 이하의 소문자 식별자 모양일 때만 남기고 `message`는 남기지 않는다.
12. 추론 강도: `reasoning_effort`는 기본으로 `none`을 보낸다(`OPENAI_REASONING_EFFORT`, 비워도 `none`). 운영에서 값을 보내지 않았을 때 모든 질문이 실패했고 `none`을 넣은 뒤 해결됐다. `gpt-6-luna`가 Chat Completions에서 도구와 함께 다른 강도를 받지 않는 것으로 보이지만 실제 오류 본문은 확인하지 못했다. 이 값을 받지 않는 모델로 바꿀 때는 `omit`을 넣어 보내지 않는다.

### 11.21 여행별 챗봇 대화 (2026-12-22)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D43 | 여행마다 대화 하나 | 챗봇 대화는 **여행마다 하나**이고 계속 이어진다. 여행을 고르지 않은 질문은 사용자마다 하나인 "여행 없음" 대화에 모은다. 새 대화 만들기와 지난 대화 목록은 없앤다. 여행을 삭제하면 대화도 함께 지운다. 보관 30일, 하루 한도, 동시 질문 1개는 D42 그대로다(소유자 결정). migration `V14`, `V15` | openapi `Chat`, 요구사항 FR-CHAT-10, 데이터 모델 3.9, schema-migration-plan |

**동작(D43)**

1. 조회: `GET /chat/conversations?tripId=`가 0개 또는 1개를 준다. `none`은 "여행 없음"이다. 생략하면 전체를 준다(옛 화면 호환). 형식이 틀리면 `400`, 없거나 남의 것이거나 삭제된 여행은 `404`(`tripId`)다.
2. 질문: `conversationId`가 null이어도 그 여행의 대화가 있으면 거기에 이어지고 AI에도 앞 대화를 보낸다. 대화의 여행은 만들 때 정해지고 바뀌지 않는다. 다른 여행의 `conversationId`는 `409 CHAT_TRIP_MISMATCH`이고 횟수를 세지 않으며 키도 남기지 않는다.
3. 답하는 동안 여행이나 대화를 지우면 답을 저장하지 않고 `404`(`tripId` 또는 `conversationId`)다. AI를 이미 썼으므로 횟수는 센다. 같은 키로 다시 보내도 같은 `404`다.
4. 동시성: `(user_id, scope_trip_id)` 유일성 제약으로 하나만 만든다. 기한이 지났지만 아직 정리되지 않은 대화가 자리를 차지하고 있으면 답을 저장할 때 지우고 새로 만든다. 잠금 순서는 사용자 → 하루 사용량 → 여행 → 대화 → 질문이고, 여행 삭제는 여행부터 같은 순서로 잠근다.
5. 이미 있던 대화: 같은 여행의 대화를 가장 최근에 쓴 대화로 합쳤다. 사라진 대화 ID는 `404`(`conversationId`)이고, 합치기 전 질문을 같은 키와 본문으로 다시 보내면 저장된 답을 준다.
6. V15 전에 이미 삭제된 여행의 대화는 합치거나 지우지 않고 30일 만료에 맡긴다. 전체 목록에만 `tripId=null`로 나오고 읽기와 지우기만 된다. 이어 물으면 `409`다.
7. 배포는 BE 먼저, 바로 이어서 FE다. 옛 BE는 `tripId` 파라미터를 무시하고 전체를 준다. BE만 나간 동안 옛 화면에서 대화 중 여행을 바꿔 물으면 `409`로 실패한다.

### 11.22 교통수단별 기준 운임 (2026-12-22)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D44 | 교통수단별 기준 운임 | 고속버스, 시외버스, 기차의 **공식 기준 운임**(국토교통부 TAGO)을 가는 날과 오는 날 하루씩 조회해 **교통수단끼리만** 비교한다. 날짜별 비교는 하지 않는다. 제공처가 아직 주지 않는 먼 날짜는 오늘 운임을 "참고"로 준다. 이름이 같은 고속버스 터미널의 코드는 모두 조회해 합친다. "최저가"라고 쓰지 않는다. 확인한 금액을 교통비 예산에 더할 수 있다. 기본은 꺼짐이다(소유자 결정). migration `V16` | openapi `Transport`, 요구사항 4.10, 데이터 모델 3.10, schema-migration-plan, 배포 안내서 11장 |
| D45 | 국내선은 예매 링크와 직접 입력만 | TAGO 국내선 운임은 **조회하지 않고 금액이나 순위로 보여 주지 않는다**. 공식 예매처 링크를 주고, 사용자가 예매처에서 확인해 직접 넣은 금액만 예산에 더한다. 직접 넣은 금액은 기준 운임과 구분한다(소유자 결정) | openapi `PriceSources`, `TransportAdditionRequest`, 요구사항 FR-FARE-06 |

**D44의 근거(2026-12-22 실제 측정, 14일)**

- 기차 세 구간(서울-부산 28,600원, 서울-강릉 27,600원, 용산-광주송정 22,300원)의 가장 적은 운임은 14일 모두 같았다. 고속버스와 시외버스는 2일 뒤까지만 나와 날짜끼리 비교할 수 없었다. 그래서 날짜 비교를 뺐다.
- 조회되는 범위는 버스 2일 뒤, 기차 44일 뒤(서울-부산 한 구간 확인)까지였다. 설정값으로 두었다.
- `센트럴시티(서울)`은 코드가 둘이고 광주행은 한쪽에만 있었다. 코드 하나만 부르면 편이 있는데 없다고 나온다. 고속버스 터미널 459곳 중 이름이 겹치는 묶음은 29개다.
- 시외버스는 이름과 지역이 모두 같은 12쌍이 있는데 서로 다른 지역의 정류소로 보여(예: 경남의 죽산) **합치지 않는다**. 따로 나온다.
- 시외버스 목록 2,605곳에 서울과 속초가 없고, 춘천→원주는 0편인데 원주→춘천은 64편이었다. 그래서 빈 결과를 "운행 없음"이라고 하지 않는다.
- 기차 서울-부산 KTX 54,400원은 2026년 9월 인하 뒤 보도된 금액과 같았다. 버스는 2026-10-01 운임 상한 9% 인상이 **반영됐는지 확인하지 못했다**. 켜기 전에 예매 화면과 대조한다.
- 받은 값의 저장: 데이터 상세 페이지의 이용허락범위가 "제한 없음"이고 저장을 막는 조건을 찾지 못해 저장한다. 저장해도 된다고 명시한 문장은 없다(추정).

**D45의 근거(같은 측정)**

| 김포-제주 | TAGO(14일 모두 같음) | 공개 운임 월~목 / 주말 / 할증·성수기 |
|---|---:|---|
| 제주항공 | 51,400원 | 70,000원 / 85,000원 / 확인 못함 |
| 이스타항공 | 57,900원 | 69,900원 / 84,900원 / 106,900원 |

- 공개 운임에는 유류할증료(당시 24,200원)와 공항이용료(4,000원)가 따로 붙는다. TAGO 값은 이보다도 낮고 요일과 성수기 차이가 없어, 비교에 쓰면 비행기가 싸 보이는 잘못된 순서가 나온다. 세금이 들었는지는 API 응답과 명세에서 알 수 없다.
- 한계: 공개 운임의 출처는 **여행사(제주닷컴) 블로그 글**이고 항공사의 공식 운임표가 아니다. 대한항공 공식 화면은 자동 접속이 막혀 대조하지 못했다. 따라서 차이의 크기는 정확한 값이 아니다.

**동작(D44, D45)**

1. `GET /price-sources`: 수단 네 개를 늘 모두 준다. `AVAILABLE`, `UNAVAILABLE`(꺼짐 또는 키 없음), `LINK_ONLY`(국내선). 예매 링크는 공식 예매처의 첫 화면이고 제휴 링크가 아니다.
2. `GET /transport-nodes`: 이름으로 찾는다. 이름이 같은 고속버스 터미널은 하나로 나온다. 국내선은 `400 TRANSPORT_MODE_NOT_SUPPORTED`다.
3. `GET /transport-fares`: 한 수단, 한 방향, 하루다. 같은 등급과 운임끼리 묶어 싼 순서로 준다. KTX 계열은 "KTX"로 묶는다. 운임이 0이거나 비면 `adultFare`는 null이고 맨 뒤다. 오늘 이미 떠난 편은 뺀다.
4. 먼 날짜는 `REFERENCE`이고 `basisDate`가 실제로 조회한 날이다. 출발 시각은 주지 않는다. 범위 안인데 편이 없으면 `NO_RESULT`다.
5. 받은 값은 24시간(빈 결과는 6시간) 다시 부르지 않는다. 장애나 한도 초과면 14일 안에 받은 **같은 날짜**의 값을 `SAVED`로 준다. 참고 운임은 가장 최근 운행일의 값을 쓴다. 보여 줄 값이 없을 때만 오류다. 일부 코드만 실패하면 `incomplete=true`다.
6. 외부 호출은 수단마다 하루 3,000회, 한 사람 24시간에 420회, 서버 전체 초당 15회와 동시 6개다. 초당 초과(오류 23)만 한 번 다시 부른다. 조회 요청은 한 사람 1분 60회(`429 RATE_LIMITED`)다.
7. `POST /trips/{tripId}/budget/transport-additions`: 지금의 교통 예상 비용(미정이면 0)에 더한다. 소유권, `Idempotency-Key`, `If-Match`를 확인한다. 금액은 인원수를 곱한 합계다. `source`는 `STANDARD_FARE`(기준 운임)와 `MANUAL`(직접 입력)이고 국내선은 `MANUAL`만 된다. 서버는 `STANDARD_FARE` 금액이 조회 결과와 같은지 다시 확인하지 않는다. 구분은 응답에만 남고 예산에는 교통비 합계 하나만 저장한다.
8. 운임 조회가 꺼져 있거나 실패해도 예매 링크와 7번은 그대로 쓸 수 있다.
9. 키는 로그, 예외, 응답에 나오지 않는다. 외부 호출 중에는 DB 트랜잭션과 연결을 잡지 않는다.

**완료된 여행의 412와 409**(실제 서버에서 FE가 확인, 동작 변경 없음)

- 여행을 완료하거나 재개하면 여행 `version`도 오른다. 버전을 받는 쓰기는 `If-Match`를 먼저 비교하고 완료 여부는 그다음에 본다. 그래서 완료 전에 읽은 버전으로 보내면 `409 TRIP_COMPLETED`가 아니라 `412 VERSION_CONFLICT`다. 최신 버전으로 보냈을 때만 `409`다.
- 같은 순서인 API: 여행 수정, 장소 수정과 빼기, `PUT /budget`, `PUT /places/{tripPlaceId}/budget`(관광지와 공연 모두), `POST /budget/transport-additions`.
- 다른 API: 장소 담기(관광지, 공연)는 `If-Match`가 없어 바로 `409`다. 소비 수정과 삭제는 소비의 버전을 비교하고, 여행을 완료해도 그 버전은 오르지 않으므로 보통 `409`다. 여행 삭제는 완료된 여행도 된다.

함께 고친 것: 같은 사용자의 요청이나 같은 `Idempotency-Key`가 동시에 오면 잠금이 교착해 500이 나던 문제(`LoginRateLimiter.consume`, `TripIdempotencyStore.replay`). 형식 변경은 없다.

### 11.23 공연 찾기와 담기 (2026-12-22)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D46 | 여행 기간의 공연 | 공공데이터포털의 **한국문화정보원 한눈에보는문화정보조회서비스**(15138937)에서 앞으로 93일의 공연을 미리 모아, 기간과 지역으로 찾고 비용이 적은 순서로 보여 준다. 공연을 여행의 장소로 담고 예상 비용을 정할 수 있다. 처음 계획한 KOPIS 대신 교통과 같은 공공데이터포털을 쓴다(소유자 결정). "최저가"라고 쓰지 않는다. 기본은 꺼짐이다. migration `V17` | openapi `Performances`, 요구사항 4.11, 데이터 모델 3.11, schema-migration-plan, 배포 안내서 11장 |

**근거(2026-12-22 실제 측정)**

- 앞으로 93일의 목록은 700건 안팎이고 전시 등을 빼면 공연은 482건이었다. 500건씩 두 번이면 다 받는다. 요금은 공연마다 상세를 한 번 불러야 나온다.
- **모든 공연이 있지 않다.** 제공처에 등록된 공연만 나온다. 그래서 목록 응답의 `coverage`가 늘 `PARTIAL`이다. 화면은 "모든 공연이 나오지는 않아요"라고 알리고 첫 항목을 "가장 싼 공연"이라고 하지 않는다.
- 요금은 정해진 형식이 없는 글이다. 표본 100건에는 `전석 10,000원`, `R석 8만원, S석 6만원`, `정가 60,000원 / 얼리버드할인 15,000원`, `일반석 35,000`, `연간회원권 1,000,000원` 같은 형식이 있었다.
- 지역은 짧은 이름으로 온다. 전남 공연은 모두 "광주"로 왔고, 전북은 "전북"과 "전북특별자치도" 두 가지였다. 앱도 광주와 전남을 한 지역으로 쓰므로(D35) 그대로 맞는다. 화면은 `sigunguName`을 함께 보여 준다.
- 받은 값의 저장: 데이터 상세 페이지와 활용 안내에서 저장을 막는 조건을 찾지 못해 저장한다. 저장해도 된다고 명시한 문장은 없다(**추정**). 저장을 막는 조건을 알게 되면 기능을 끄고 `performances`의 요금 글부터 비운다.
- 포스터는 이용 권리를 확인하지 못해 저장하지도 주지도 않는다. 출처 `공연정보 출처: 한국문화정보원(한눈에보는문화정보)`를 표시한다(D15와 같은 방식).

**동작**

1. 수집: 매일 05:00에 목록을 모두 받고 요금 안내를 받는다. 09, 13, 17시와 서버 기동 직후에는 끝내지 못한 것만 이어 받는다. 자기 스레드에서 돌아 다른 정기 작업을 막지 않는다. 전시, 행사/축제, 교육/체험, 도서, 체육, 기타는 뺀다(축제는 TourAPI로 받는다).
2. 목록에서 사라진 공연은 목록을 **끝까지 받은 때에만** 표시한다. 한꺼번에 20% 넘게 사라지면 제공처 이상으로 보고 표시하지 않는다. 24시간 넘게 사라져 있으면 `UNCONFIRMED`이고 검색에서 빠진다. 취소됐다는 뜻은 아니다.
3. 요금 읽기: 할인 대상이 아닌 어른이 낼 수 있는 가장 적은 금액이 `sortAmount`다. 할인, 회원권, 세트, 여러 명 요금, 어린이나 학생 요금은 뺀다. "원"이 없는 숫자나 앞뒤가 불분명한 범위는 읽지 않는다. 확실하지 않으면 `UNKNOWN`이고 무료(`FREE`)와 구분한다. 아직 받지 않은 것은 `UNCHECKED`다. 규칙이 바뀌면 저장한 글로 다시 계산한다.
4. `GET /performances`: 저장한 값만 찾고 외부를 부르지 않는다. 기간은 14일까지, 오늘부터 365일 안이다. 기간과 하루라도 겹치면 나온다. 매일 공연한다는 뜻은 아니다. `collectedThrough` 뒤의 날짜는 아직 다 모으지 않은 기간이다.
5. `GET /performances/{performanceId}`: 요금 안내가 24시간 지났으면 다시 받는다. 실패하거나 한도를 넘으면 저장한 값을 `SAVED`로 준다. 읽은 금액을 모두 `suggestions`로 주고, 어른 금액이 하나일 때만 `suggestedAmount`를 채운다. 원문은 늘 `fee.text`에 있다.
6. 담기: `POST /trips/{tripId}/places`에 `performanceId`를 보낸다. `attractionId`와 둘 중 하나만 된다. 두 번호는 서로 다른 체계라 같은 숫자가 있을 수 있다. 끝났거나 확인되지 않는 공연은 `409 PERFORMANCE_NOT_AVAILABLE`이지만, 이미 담긴 공연이면 `200`이다. 예상 비용은 자동으로 넣지 않고 기존 `PUT /places/{tripPlaceId}/budget`으로 정한다.
7. 담은 공연이 끝나거나 목록에서 사라져도 장소와 예산을 바꾸거나 빼지 않는다. 이름과 공연장은 담을 때의 값이다. 어느 여행에도 담긴 적 없는 공연만 끝난 지 90일 뒤 지운다.
8. 관광지 담기의 요청, 응답 상태, `INVALID_ATTRACTION_ID`, 멱등 지문은 그대로다. 배포 전에 보낸 요청을 같은 키로 다시 보내도 저장된 답을 준다.
9. 외부 글은 HTML을 없앤 일반 텍스트로, 링크는 http와 https만 저장한다. 서버는 그 링크를 열지 않는다.
10. 하루 외부 호출은 목록 100회, 요금 안내 미리 받기 3,000회, 사용자가 연 상세 800회까지다. 호출 사이를 0.25초 띄운다. 조회 요청은 교통 조회와 합쳐 한 사람 1분 60회다. 키는 로그, 예외, 응답에 나오지 않는다.

### 11.24 담은 장소의 입장료 안내 (2026-12-22)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D47 | 담은 장소의 입장료 | 여행에 담은 관광지, 문화시설, 축제의 요금 안내를 **TourAPI**에서 필요할 때 받아 저장하고, 담은 공연과 함께 비교 기간 안에서 비용이 적은 순서로 보여 준다. 무료와 모름을 구분하고 원문을 함께 준다. 예산은 사용자가 확인한 뒤 기존 장소 예산 API로 저장한다. "최저가"라고 쓰지 않는다. 기본은 꺼짐이다. migration `V18` | openapi `PlaceFees`, 요구사항 4.12, 데이터 모델 3.12와 4.7, schema-migration-plan, 배포 안내서 11장 |

**근거(2026-12-22 실제 호출 54회)**

| 유형 | 출처 | 요금 글이 있던 비율 | 예 |
|---|---|---|---|
| 관광지(12) | `detailInfo2`의 입장료, 관람료, 시설이용료 항목 | 8/10 | `무료`, `일반 10,000원- 유아 7,000원` |
| 문화시설(14) | `detailIntro2`의 `usefee` | 8/10 | `3,000원※ 무료 : 매월 마지막 수요일…`, `공연 별로 상이함` |
| 축제(15) | `detailIntro2`의 `usetimefestival` | 10/10 | `온라인 예매 8,000원- 현장 구매 10,000원※ 무료- 초등학생 이하` |
| 레포츠(28) | `detailIntro2`의 `usefeeleports` | **0/16** | (빈 값) |

- 표본이 작아 전국 비율은 다를 수 있다. 레포츠는 요금 칸이 늘 비어 있어 부르지 않는다. 여행코스, 숙박, 쇼핑, 음식점도 부르지 않는다. 이 유형은 `NOT_SUPPORTED`이고 직접 입력만 쓴다.
- 줄바꿈이 사라진 채 붙어 오는 글이 많다. `※`와 `- ` 앞에서 줄을 나눈 뒤 저장한다. 나누지 않으면 앞 금액에 다음 조건("초등학생 이하 무료")이 잘못 걸린다.

**동작**

1. `GET /trips/{tripId}/place-fees?from=&to=`: 빼지 않은 관광지와 공연을 모두 준다. 기간 규칙은 공연 찾기와 같다(14일까지, 오늘부터 365일 안, 지난 날은 뺀다). 완료한 여행도 볼 수 있다. 직접 이름만 적은 옛 장소는 나오지 않는다.
2. 순서: 기간 안에 갈 수 있는 곳(`AVAILABLE`)이 먼저이고, 그 안에서 금액이 적은 순서(무료는 0), 읽지 못함, 확인 전이다. 같으면 여행의 장소 순서다. 휴무일은 확인하지 않는다.
3. 기간 밖 축제(`OUTSIDE_PERIOD`), 날짜를 모르는 축제(`DATES_UNKNOWN`), 제공처에서 사라진 곳(`UNCONFIRMED`)도 목록에 남긴다. **담은 장소에서 자동으로 빼지 않는다.** 기간 밖 축제와 사라진 곳은 새로 부르지 않고 저장된 안내만 준다.
4. 금액 읽기 규칙은 공연과 같다(11.23의 3번). 입장료와 시설이용료처럼 항목이 여럿이고 금액이 다르면 무엇을 내야 하는지 알 수 없으므로 `UNKNOWN`이고 후보(`suggestions`)만 준다. 안내가 비어 있어도 `UNKNOWN`이며 무료로 보지 않는다.
5. 받은 글은 30일, 안내가 없던 곳은 7일 동안 다시 부르지 않는다. 지났으면 다시 받고, 못 받으면 저장된 글을 `SAVED`로 준다.
6. 한 요청이 외부를 5번, 약 8초까지만 부른다. 남은 곳은 `PENDING`이고 같은 요청을 다시 보내면 이어 받는다. 이어서 3번 실패하거나 키가 거부되면 남은 곳은 부르지 않는다. 한 곳의 실패나 한도는 오류가 아니라 그 항목의 `feeState`로 알린다. 실패한 곳은 10분 동안 다시 부르지 않고 `FAILED`로 답한다. 장소를 바꿔도 3번 이어서 실패하거나, 키가 거부되거나, 제공처 한도를 넘으면 그동안 모든 곳을 부르지 않는다. 같은 실패를 되풀이해 물어 하루 몫(전체 40회)을 다 쓰지 않게 하려는 것이다. 이 기록은 서버 메모리에만 있다.
7. 담은 공연은 저장된 요금만 쓴다. 아직 받지 않았거나 24시간이 지났으면 `SKIPPED`이고, 공연 상세를 열면 새로 받는다.
8. `GET /attractions/{attractionId}/fee`: 한 곳의 안내다. 담기 전에도 볼 수 있다.
9. 매일 23:30에 그날 남은 몫으로, 끝나지 않은 여행에 담긴 곳의 안내를 미리 받는다.
10. 키가 없으면 저장된 안내만 준다. 기능을 끄면 두 API가 `503 PRICE_SOURCE_UNAVAILABLE`이고 외부를 부르지 않는다. 키는 로그, 예외, 응답에 나오지 않는다. 외부 호출 중에는 DB 트랜잭션과 연결을 잡지 않는다.

**TourAPI 하루 몫**(합계 1,000회, 개발 계정 한도)

| 용도 | 몫 |
|---|---|
| 축제 기간 | 60 |
| 장소 소개 | 100 |
| 입장료 | 40(한 사람 24시간에 15) |
| 관광정보 동기화 | 나머지 800 |

- 동기화 몫이 840에서 800으로 줄어 **한 실행의 최대 호출 수(800)와 같아진다.** 하루 한 번 도는 02:00 실행은 그대로 끝까지 쓸 수 있다. 달라지는 것은 같은 날 두 번째 실행뿐이다(최초 적재 뒤 재시작 등). 전에는 40회를 더 불렀고 이제는 커서를 남기고 다음 날 이어 받는다.
- 입장료 몫은 기능이 꺼져 있어도 떼어 둔다. 그래야 켜거나 끈 날에도 합계가 한도를 넘지 않는다. 합계를 작게 바꾸면 입장료는 축제와 소개를 뺀 값의 5%까지만 써서 동기화를 굶기지 않는다.
- 금액과 상태는 저장하지 않고 글에서 그때그때 읽는다. 담은 장소 수만큼만 읽으므로 빠르고, 규칙을 고쳐도 다시 계산할 것이 없다.

### 11.25 여행 함께 쓰기 (2026-12-22)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D48 | 여행 공유 | 여행을 만든 사람이 다른 사용자를 초대해 같은 여행의 장소, 예산, 지출, 영수증을 함께 관리한다. 만든 사람은 계속 `trips.user_id`이고 참여한 사람만 `trip_members`에 둔다. 앱 초대(아이디 정확히 일치로 찾기)와 링크 초대가 있다. 여행 알림은 모든 멤버가 각자 설정대로 받고, 챗봇 대화는 각자 것만 본다. 만든 사람이 탈퇴하면 가장 먼저 참여한 멤버에게 넘긴다. 기본은 켜짐이고 `TRIP_SHARING_ENABLED=false`로 끈다(끄면 새로 함께하는 요청만 503). migration `V19`~`V22` | openapi(403 `TRIP_PERMISSION_DENIED`, 알림 `dedupeKey`), 데이터 모델 3.5, 3.8, 3.13, schema-migration-plan |

**권한**

1. 역할은 `OWNER`(만든 사람)와 `EDITOR`(참여한 사람) 둘이다. 멤버가 아니거나 삭제된 여행은 지금처럼 404 `RESOURCE_NOT_FOUND`이고(TRIP-9), 멤버지만 권한이 없으면 403 `TRIP_PERMISSION_DENIED`다. 권한 검사가 완료 여행 검사(409 `TRIP_COMPLETED`)보다 먼저다.
2. 멤버도 하는 것: 여행·장소·예산·지출·영수증·리포트·입장료 조회, 장소 담기·수정·빼기, 장소 예산, 전체·공통 예산, 교통비 더하기, 지출 생성·수정·삭제(남이 기록한 것 포함), 영수증 올리기·OCR 다시 시도·확정, 챗봇에서 그 여행 고르기.
3. 만든 사람만 하는 것: `PATCH /trips/{tripId}`(이름, 지역, 기간), 여행 삭제, 결산(완료), 재개, 초대와 멤버 관리.
4. 영수증 사진은 멤버 모두 본다. 영수증 취소와 사진 삭제는 올린 사람과 만든 사람만 한다(취소도 사진을 지우기 때문).
5. 참여 전 기록도 모두 보인다. 끝난 여행에도 초대할 수 있고, 참여한 사람은 보기만 한다(완료 여행 쓰기는 지금처럼 409).
6. 만든 사람을 포함해 최대 8명이다.

**초대**

1. 앱 초대: 만든 사람이 상대의 아이디를 **정확히** 입력해 찾는다(로그인과 같은 비교 규칙). 일부 일치와 닉네임 검색은 없다. 결과는 닉네임만 준다. 사용자당 10분 20회, 하루 100회로 제한한다. 상대에게 `TRIP_INVITATION` 알림이 가고, 7일 안에 수락하거나 거절한다.
2. 링크 초대: 링크 하나는 한 사람만 쓰고 7일 뒤 만료된다. 만든 사람이 취소할 수 있다. 서버는 토큰의 해시만 저장한다. 토큰은 주소의 `#` 뒤에 둔다. 가입하지 않은 사람은 링크에서 가입과 로그인을 거쳐 참여한다.
3. 닉네임 중복은 지금처럼 허용한다. 멤버 화면에는 닉네임과 가린 아이디(앞 2글자 + `***`)를 함께 보여 같은 닉네임을 구분한다. 같은 여행 사람들(만든 사람, 멤버, 지출을 기록한 사람, 영수증을 올린 사람. 나간 사람 포함) 가운데 닉네임과 가린 아이디가 함께 겹치면 서로 구분될 때까지 앞 글자를 더 보여 준다. 같은 사람은 멤버 목록, `owner`, `recordedBy`, `uploadedBy`에서 같은 값이다(FE 제안, 2026-12-22).

**기록한 사람**

1. 지출에 기록한 사람(영수증 확정이면 확정한 사람)을 남기고 보여 준다. "낸 사람"이 아니며 정산은 하지 않는다.
2. `expenses.recorded_by_user_id`(FK `ON DELETE SET NULL`)와 `recorded_by_tracked`(기본 FALSE)로 셋을 구분한다: tracked FALSE는 "알 수 없음"(이 기능 전 지출, 이전 이미지가 만든 지출), tracked TRUE이고 사람이 있으면 그 사람, tracked TRUE이고 사람이 NULL이면 "탈퇴한 사용자". SET NULL만으로는 앞의 둘과 마지막을 구분할 수 없어 표시를 따로 둔다.

**알림**

1. 여행 알림(일일 리포트, 예산 80%, 초과, 하루 권장액)은 만든 사람과 멤버 모두에게 사람마다 하나씩 만들고, 각자 알림 설정을 따른다. "초과 알림을 이미 보냈으면 80%는 보내지 않는다"도 사람마다 판정한다.
2. 중복 방지 키의 모양은 그대로이고 유일성만 `(user_id, dedupe_key)`로 바꾼다(V21). 배포 직후 같은 알림을 다시 받지 않는다.
3. 넘겨받은 사람에게 `TRIP_OWNERSHIP_TRANSFERRED` 알림을 보낸다. 여행 삭제는 알리지 않는다.
4. AI로는 지금처럼 지역, 기간, 담은 장소 이름, 예산, 남은 금액만 보낸다. 멤버 이름과 누가 얼마 썼는지는 보내지 않는다.

**나가기, 내보내기, 삭제, 탈퇴**

1. 멤버가 나가거나 내보내지면 그 사람이 기록한 지출, 담은 장소, 확정된 영수증은 남고, 그 사람의 그 여행 알림, 챗봇 대화, 확정 안 된 영수증(사진 포함)은 지운다.
2. 여행 삭제(소프트 삭제)는 만든 사람과 모든 멤버의 그 여행 챗봇 대화를 지우고 대기 중 초대를 취소한다.
3. 멤버가 탈퇴하면 남의 여행에 기록한 지출은 남고 "탈퇴한 사용자"가 된다. 그 사람이 올린 영수증 행과 사진, 알림, 대화, 멤버 자격은 지운다.
4. 만든 사람이 탈퇴하면 멤버가 있는 여행은 가장 먼저 참여한 멤버(같으면 사용자 ID가 작은 사람)가 만든 사람이 된다. 탈퇴한 사람이 보낸 대기 중 초대는 취소한다. 멤버가 없는 여행은 지금처럼 지운다. 넘기기가 들어가기 전(BE-1)에는 만든 사람의 여행을 멤버 행(알림, 영수증, 대화, 멤버, 초대)까지 함께 지운다.

**되돌리기**

- V19~V22는 표와 컬럼을 더하고 유일 키와 FK를 넓히기만 한다. 기존 행은 고치지 않는다. 이전 이미지는 만든 사람 기준으로 그대로 동작하고, 멤버는 그동안 여행을 보지 못한다(404). 다시 배포할 때 할 일은 없다.
- 이전 이미지는 멤버가 영수증이나 알림을 남긴 여행의 만든 사람 탈퇴를 처리하지 못한다(FK 오류, 500). 공유를 켠 뒤 이전 이미지로 되돌리면 생길 수 있다(배포 안내서 11장 "여행 함께 쓰기 끄기"). 자세한 내용은 schema-migration-plan "V19~V22".

### 11.26 첫 로그인 튜토리얼 (2026-12-23)

| # | 항목 | 결정 | 문서 반영 |
|---|---|---|---|
| D49 | 첫 로그인 튜토리얼 | 새로 가입한 사용자는 첫 로그인 뒤 여행 만들기가 아니라 **메인 화면**으로 가고, 앱 사용 흐름대로 항목을 하나씩 짚어 주는 1분 안팎의 튜토리얼을 본다(소유자 요청). 끝냈는지는 서버가 사용자마다 기억해 기기를 바꿔도 한 번만 자동으로 보인다. migration `V23` | openapi `User.tutorialCompleted`, `PUT /users/me/tutorial-completion`, 데이터 모델 3.1, schema-migration-plan, FE 인증 연동 가이드 |

1. `tutorialCompleted`는 `User`를 돌려주는 모든 응답(가입, 로그인, `GET·PATCH /users/me`)에 항상 있다. `/auth/refresh`는 전부터 사용자 정보를 주지 않으므로 바뀌지 않는다.
2. **건너뛰어도 끝낸 것**이다. 끝까지 봤을 때와 건너뛰었을 때 모두 `PUT /users/me/tutorial-completion`(본문 없음, 204)을 부른다. 여러 번 불러도 204이고 처음 시각을 유지한다.
3. 이 기능 전에 가입한 사용자는 끝낸 것으로 채워 자동으로 보이지 않는다.
4. 다시 보기는 화면에서만 처리한다. 되돌리는 API는 없고, 다시 봐도 서버 값은 바뀌지 않는다.
5. 초대 링크로 가입한 사람은 초대 화면을 먼저 처리하고, 그다음 메인 화면에서 튜토리얼을 본다.
6. 되돌리기: 이전 이미지에서도 가입과 로그인이 그대로 된다. 그동안 가입한 사용자는 새 이미지로 돌아온 뒤 튜토리얼을 한 번 본다(schema-migration-plan "V23").

## 12. 문서가 구현보다 앞선 부분 (BE 구현 후속)

**반영 완료**(BE 구현 PR, migration `V5__add_trip_soft_delete.sql`)

- `Trip.initialBudget` 응답 필드(C3)
- Problem `errors[]`(Bean Validation 400 `VALIDATION_ERROR`, `code`는 제약 이름의 UPPER_SNAKE 예: `NOT_BLANK`), `resourceId`·`resourceLocation`(409 `IDEMPOTENCY_RESULT_EXPIRED`), `expenseId`(409 `RECEIPT_ALREADY_CONFIRMED`용 생성 메서드만 준비) 확장 필드(B5, B6). 값이 없으면 필드를 생략한다
- `DELETE /trips/{tripId}`(D1): `trips.deleted_at` 추가. 여행 조회·목록·하위 리소스(장소)·`TripLifecycleScheduler` 고정 대상·모든 trip UPDATE에서 삭제된 여행 제외. 연결 데이터는 보존
- 일정 자유 변경(D4): `409 TRIP_DATES_LOCKED` 제거. 방문일 충돌은 `409 TRIP_DATES_CONFLICT_WITH_VISITS`로 전체 거부 유지, 시작 전 완료 금지(`TRIP_NOT_STARTED`) 유지. 일정 변경 뒤 미고정 여행의 새 시작일이 오늘 이전이면 같은 요청에서 고정
- 관광지 인증(D2): `GET /attractions`, `GET /attractions/{attractionId}` 구현, 인증 필수. `GET /attraction-types`는 openapi대로 공개

**반영 완료**(예산 PR, migration 없음)

- `GET/PUT /trips/{tripId}/budget`, `PUT /trips/{tripId}/places/{tripPlaceId}/budget`(E1, E2, E4, D4): trip version `If-Match`, 완료 여행 409, 삭제된 여행 404. 예산 값이 바뀌면 `trips.budget_version` 증가

**반영 완료**(소비 PR, migration 없음)

- `GET/POST /trips/{tripId}/expenses`, `GET/PATCH/DELETE /trips/{tripId}/expenses/{expenseId}`(F1~F3, F5): 소비 version `If-Match`, `Idempotency-Key`(scope `expense.create:trip:{tripId}`), 미래 날짜 `400 EXPENSE_DATE_IN_FUTURE`, 다른 여행·제거된 장소 `400 INVALID_TRIP_PLACE`, 완료 여행 409, 삭제된 여행 404

**반영 완료**(리포트 PR, migration 없음)

- `GET /trips/{tripId}/reports/summary`, `/reports/daily`, `/reports`(H1~H3, D7): 소비 원장 실시간 집계, 기간 외 `outsideTrip` 행, 권장액(asOf 당일 포함). 23:00 Asia/Seoul 스케줄러가 삭제·완료되지 않은 기간 내 여행의 daily 스냅샷을 날짜당 한 번 저장. final 리포트는 이후 결정 D11로 반영(아래)

**반영 완료**(영수증 PR, migration 없음)

- `POST /trips/{tripId}/receipts`, `GET/DELETE .../receipts/{receiptId}`, `POST .../retry`, `POST .../confirm`, `GET/DELETE .../image`(I1~I4): 업로드·재시도·확정 `Idempotency-Key`, 413/415/400 파일 검사, 확정 시 소비 1건 생성·연결, 이미지 비공개 스트리밍과 `410 RECEIPT_IMAGE_EXPIRED`, 미확정 7일·확정 30일 보존 정리. OCR은 인터페이스 뒤에 로컬(기본값)·Azure·CLOVA 구현이 있고 `RECEIPT_OCR_PROVIDER`로 선택하며, 운영 공급자는 Azure로 확정(D24, `docs/영수증_OCR_PoC_가이드.md`). 이미지 저장소는 로컬 구현과 S3 호환 구현(AWS S3 서울 기준으로 정했고 실제 리전은 D34, `RECEIPT_STORAGE_TYPE`으로 선택)이 있음(`docs/영수증_이미지_저장소_운영_가이드.md`)

**반영 완료**(알림 PR, migration 없음)

- `GET /notifications`(opaque cursor), `GET /notifications/{id}`, `PATCH /notifications/{id}/read`, `GET/PUT /users/me/notification-preferences`(J1): 23:00 일일 리포트와 같은 트랜잭션에서 `DAILY_REPORT`, `BUDGET_80_PERCENT`, `BUDGET_EXCEEDED`, `DAILY_TARGET_EXCEEDED`를 dedupe key로 한 번만 생성(뒤의 세 종류는 이후 결정 D37로 지출 저장 직후 생성, 아래). 삭제된 여행은 리포트 대상에서 빠지므로 알림도 만들지 않음

**반영 완료**(결정 D9~D12 반영 PR, migration `V6__add_expense_place_name_snapshot.sql`)

- `Expense.placeName` 스냅샷(D9): `expenses.place_name VARCHAR(200) NULL` 추가·백필. 소비 생성·수정·영수증 확정이 모두 같은 규칙으로 저장. 키워드 검색은 `place_name` 기준
- `GET /trips/{tripId}/receipts`(D10): 상태 필터, opaque cursor. 알림과 cursor 형식(`TimeIdCursor`)을 공유
- final 리포트(D11): `TripService.completeTrip` 트랜잭션 안에서 `FinalReportService.createIfAbsent`(`Propagation.MANDATORY`) 호출
- 예산 초과 기준(D12): 구현 변경 없음, 경계(지출 = 예산) 테스트와 문서만 추가
- 버그 수정: `DELETE /trips/{tripId}/places/{tripPlaceId}`가 `If-Match` 없이 성공하던 문제. 이제 누락 `428`, 형식 오류 `400 INVALID_IF_MATCH`, 불일치 `412`(B2)
- 문서: 리포트 `byPlace` 공통 비용 행 이름(`교통`/`숙박`/`기타`)을 openapi에 명시(H1). 데이터 모델 문서의 Spring Batch 서술을 `@Scheduled` + 여행 행 잠금으로 수정

**반영 완료**(멱등 키 조회 PR, migration 없음)

- `GET /idempotency-operations/{key}?operationScope=...`(계약 문서 7.6): 인증 사용자 소유 기록만 조회. 다른 사용자 키·남의 사용자/여행 scope·없는 키·보존 기간 뒤 삭제된 키는 모두 `404 IDEMPOTENCY_OPERATION_NOT_FOUND`. `IN_PROGRESS`는 `202` + `Retry-After: 2`, `SUCCEEDED`/`FAILED`/`RESULT_EXPIRED`는 `200`. 만료는 조회 시각과 `response_expires_at`으로 판단(정리 배치 전에도 `RESULT_EXPIRED`). 키 형식 오류 `400 IDEMPOTENCY_KEY_INVALID`, scope 누락·허용 목록 밖 `400 VALIDATION_ERROR`(`errors[].field = operationScope`)
- 키 조회 rate limit(계약 문서 7.6, 결정 D16): 인증 사용자당 고정 창 1분 60회. 키 검사에 도달한 모든 조회(키 형식 400·404 포함)를 세고 429는 세지 않는다. 초과 시 `429 RATE_LIMITED` + `Retry-After`(창 종료까지 초, 최소 1). 카운터는 로그인 제한과 같은 DB 버킷(`auth_login_rate_limits`, scope `idempotency-lookup:user`)이라 다중 인스턴스에서도 한도가 공유된다. migration 없음

**반영 완료**(웹 푸시 PR, migration `V8__add_web_push.sql`)

- `GET /push/vapid-public-key`, `PUT /users/me/push-subscriptions`, `DELETE /users/me/push-subscriptions/{subscriptionId}`, `NotificationPreferences.webPushEnabled`(D18~D20)
- `push_subscriptions`(endpoint HMAC 해시 unique, endpoint·키 AES-GCM 암호화), `notification_deliveries`(알림 x 구독, unique), `notification_preferences.web_push_enabled`
- 알림 생성 트랜잭션(23:00 리포트, 지출 저장 직후 판정 D37) 커밋 뒤 발송, 1분 주기 재시도 워커(D21). VAPID 키(`WEB_PUSH_VAPID_*`)가 없으면 발송을 건너뛰고 기동 시 경고만 남긴다

**반영 완료**(관광지 최초 적재 PR, migration 없음)

- 기동 시 관광지가 비어 있거나 최초 적재가 끝나지 않았으면 백그라운드에서 02:00 동기화와 같은 로직으로 전국 관광지·지역·유형을 채운다(D23). local 시드는 기본 꺼짐

**반영 완료**(사용성 평가 후속 PR, migration 없음)

- 로그인 아이디·IP 한도 분리와 신뢰 프록시(D25), OCR 실패 분류·운영 로그(D26), 로그아웃한 세션의 액세스 토큰 즉시 거절(D27)

**반영 완료**(지출 상호 PR, migration `V9__add_expense_merchant_name_snapshot.sql`)

- `Expense.merchantName` 스냅샷과 상호 키워드 검색(D28). 미래 방문일(D29)은 BE 집계가 없어 코드 변경 없이 테스트와 문서만 추가

**반영 완료**(배포 구성 PR, migration 없음)

- 이미지, Compose, Caddy, 백업·복원, CI/CD와 배포 안내서(D30). 신뢰 프록시(D25)는 `deploy/compose.yaml`이 Caddy의 고정 주소로 설정한다. AI 키 없이 기동(D31)
- 2GB 서버 구성, S3 백업, 메모리를 제한한 배포 스모크와 AWS 배포 안내서(D32)

**반영 완료**(영수증 화소 제한 PR, migration 없음)

- 4,000만 화소 초과 업로드 거절과 OCR 변환의 같은 제한(D33). FE 안내 문구 추가가 남아 있다

**반영 완료**(전남광주통합특별시 PR, migration `V10__merge_gwangju_jeonnam_region.sql`)

- 지역 통합, 세종 코드 수정, 빠진 관광지 자동 다시 받기, 매핑되지 않은 지역 코드 경고(D35). FE 짧은 지역 이름 추가가 남아 있다

**반영 완료**(배포 직전 DB 백업 PR, migration 없음)

- BE 배포가 교체 직전에 DB를 백업하고 실패하면 멈춤(D36). merge 뒤 VM에서 `git pull --ff-only`를 한 번 해야 적용된다

**남은 후속**

- 소유자가 AWS 계정, EC2, S3, IAM 역할(D32. 나중에 Oracle Cloud로 이전)과 GitHub secrets를 만들고 `docs/배포_안내서.md` 순서대로 첫 배포를 한다. 소유자가 AWS 자원 생성, 첫 배포, 백업, 복원 연습, 재부팅을 마쳤다고 알려 왔다(2026-12-19, 소유자 보고). GitHub secrets 등록 여부와 Oracle Cloud는 아직 확인하지 않았다
- 실제 사용자를 받기 전에 개인정보 처리방침에 데이터가 배정된 AWS 리전의 국가(시드니면 호주)에 저장된다는 점을 적는다(D34). 법적 요건은 따로 확인한다

- 운영자 `admin/batches` API는 MVP 범위 밖으로 정리해 openapi에서 제거(D13)
- 영수증 OCR 운영 전 할 일(D24, 구현은 완료)
  - 개인정보 처리방침에 영수증 이미지 OCR 처리의 Microsoft 위탁을 추가한다. Azure가 입력 이미지와 분석 결과를 최대 24시간 보관한다는 점을 반영한다
  - 운영 비밀 저장소에 `AZURE_DOCINTEL_ENDPOINT`, `AZURE_DOCINTEL_KEY`를 등록하고 `RECEIPT_OCR_PROVIDER=azure`로 설정한다(설정하지 않으면 `local`이라 값을 추출하지 않음)
  - 실제 영수증 정확도를 확인한다(아직 하지 않음). PoC 도구를 `--providers azure`로 실행할 수 있다
- 영수증 이미지 저장소 운영 설정(S3 호환 구현은 완료): 비공개 버킷·IAM 권한·수명 주기 규칙을 준비하고 `RECEIPT_STORAGE_TYPE=s3`, `RECEIPT_S3_BUCKET`, `RECEIPT_S3_REGION`(D34)을 설정한다(`docs/영수증_이미지_저장소_운영_가이드.md`)
- 웹 푸시 운영: VAPID 키 생성·비밀 저장소 등록, 서버 아웃바운드 허용(`fcm.googleapis.com`, `*.push.services.mozilla.com`, `*.push.apple.com`, `*.notify.windows.com`), 실기기 QA(Chrome·Firefox·macOS Safari·iOS 16.4+ 홈 화면 앱)

**반영 완료**(예산 알림 즉시 발송 PR, migration 없음)

- 예산·오늘 권장액 알림을 지출 저장·예산 변경 커밋 직후 생성(D37, `BudgetAlertService`). 요청·응답 형식 변경 없음. 23:00 배치는 `DAILY_REPORT`와 놓친 알림만 생성

**반영 완료**(재결산 리포트·하루 권장액 알림 기준 PR, migration 없음)

- 재개 후 재완료하면 final 리포트를 갱신(D39, `FinalReportService.save`). 하루 권장액 초과 알림을 오늘 지출 전 권장액과 비교(D40, `ReportCalculator.dailyTarget`). 요청·응답 형식 변경 없음

**반영 완료**(회원 탈퇴 PR, migration `V11__add_receipt_image_deletions.sql`)

- `POST /users/me/withdrawal`(D38). 사용자와 연결된 모든 표의 물리 삭제, 영수증 이미지 삭제 대기열, 탈퇴와 겹친 저장의 401 응답. FE 화면이 남아 있다
- 개인정보 처리방침에 탈퇴 시 즉시 삭제, 백업 보관 기간, OCR 공급자의 최대 24시간 보관을 적는다(소유자)

**반영 완료**(장소 데이터 보강 PR, migration `V12__enrich_attractions.sql`)

- 축제 기간, 좌표, 소개와 TourAPI 하루 호출 한도(D41). API 형식 변경 없음

**반영 완료**(여행 도우미 챗봇 PR, migration `V13__add_chat.sql`)

- `GET /chat/status`, `POST /chat/messages`, 대화 목록, 지난 메시지, 대화 삭제(D42). 30일 정리와 회원 탈퇴 삭제 포함
- Spring AI의 JDBC 대화 기록 표는 어느 환경에서도 만들지 않는다. AI 관련 debug 로그를 껐다
- 실제 AI와 기상청을 부른 확인은 하지 않았다. 키를 넣은 뒤 배포 안내서 11장의 순서로 확인한다

**반영 완료**(여행별 챗봇 대화, migration `V14__add_chat_trip_scope.sql`, `V15__merge_chat_conversations.sql`)

- `GET /chat/conversations`의 `tripId`, `409 CHAT_TRIP_MISMATCH`, 여행 삭제 때 대화 삭제(D43)

**반영 완료**(교통수단별 기준 운임, migration `V16__add_transport_fares.sql`)

- `GET /price-sources`, `GET /transport-nodes`, `GET /transport-fares`, `POST /trips/{tripId}/budget/transport-additions`(D44, D45). `TRANSPORT_FARE_ENABLED`의 기본값은 `false`
- 켜기 전에 할 일은 배포 안내서 11장 "교통 기준 운임 켜기". 버스 9% 인상 반영 대조와 대한항공, 트리니티항공 링크 확인이 남아 있다
- 화면을 공개할 때 챗봇의 `app-guide.md`에 사용법을 더한다. 지금은 화면이 없어 넣지 않았다

**반영 완료**(공연 찾기와 담기, migration `V17__add_performances.sql`)

- `GET /performances`, `GET /performances/{performanceId}`, `POST /trips/{tripId}/places`의 `performanceId`, `TripPlace.performanceId`, `PriceSources.performance`(D46). `PERFORMANCE_ENABLED`의 기본값은 `false`
- 켜기 전에 할 일은 배포 안내서 11장 "공연 정보 켜기". 챗봇의 `app-guide.md`에는 화면을 공개할 때 사용법을 더한다

**반영 완료**(담은 장소의 입장료 안내, migration `V18__add_attraction_fees.sql`)

- `GET /trips/{tripId}/place-fees`, `GET /attractions/{attractionId}/fee`, `PriceSources.placeFee`(D47). `ATTRACTION_FEE_ENABLED`의 기본값은 `false`
- 공연 상세의 `fee`는 형식이 그대로이고 openapi에서 `FeeInfo`로 이름만 붙였다
- 켜기 전에 할 일은 배포 안내서 11장 "입장료 안내 켜기". 챗봇의 `app-guide.md`에는 화면을 공개할 때 사용법을 더한다

**반영 완료**(여행 공유 1단계: 스키마와 접근 권한, migration `V19`~`V22`)

- 모든 여행 하위 API가 멤버를 받는다(D48). 멤버가 없으므로 지금은 동작이 같다. 만든 사람 전용 작업의 403 `TRIP_PERMISSION_DENIED`, 사람마다 유일한 알림 중복 방지 키, 여행 삭제와 회원 탈퇴의 멤버 행 처리, 지출의 기록한 사람 저장
- 남은 단계: 멤버 목록과 알림 수신자, 응답의 `myRole`·`recordedBy` 등(BE-2), 앱 초대, 링크 초대, 탈퇴 시 넘기기(BE-3), 기본값 켜기

**반영 완료**(여행 공유 2단계: 켜짐 확인, 멤버, 알림 수신자, migration 없음)

- `GET /trip-sharing`(설정 `ssafy.trip-sharing.enabled`, 들어갈 때 코드 기본값 `false`, 켜는 PR에서 `true`), `GET /trips/{tripId}/members`, `DELETE /trips/{tripId}/members/me`, `DELETE /trips/{tripId}/members/{userId}`
- 응답 필드: `Trip.myRole`·`owner`·`memberCount`, `Expense.recordedBy`, `Receipt.uploadedBy`·`canDelete`. 기능이 꺼져 있어도 항상 들어간다
- 여행 알림은 만든 사람과 멤버 모두에게 각자 설정과 각자 키로 만든다. 한 사람의 실패는 SQL savepoint로 그 사람 것만 되돌린다(트랜잭션 관리자가 JPA라 중첩 트랜잭션을 쓸 수 없다)
- 남은 단계: 앱 초대, 링크 초대, 새 알림 종류 둘, 탈퇴 시 넘기기, 횟수 제한(BE-3), 기본값 켜기

**반영 완료**(여행 공유 3단계: 앱 초대, 링크 초대, 넘기기, migration 없음)

- `POST /trips/{tripId}/invitee-lookup`, `GET·POST /trips/{tripId}/invitations`, `DELETE /trips/{tripId}/invitations/{invitationId}`, `POST /trips/{tripId}/invitation-links`, `GET /invitations/received`, `GET /invitations/{invitationId}`, `POST /invitations/{invitationId}/accept·decline`, `POST /invitation-links/preview`(로그인 없이), `POST /invitation-links/accept`
- 알림 `TRIP_INVITATION`(웹 푸시에 `invitationId`), `TRIP_OWNERSHIP_TRANSFERRED`. Problem 확장 `invitationId`(409 `INVITATION_ALREADY_PENDING`)
- 인원 상한 8명(대기 중 초대 포함)은 여행 행을 잠근 뒤 잠금 읽기로 센다. 링크 토큰은 해시만 저장하고, 멱등 재생 응답은 기존처럼 암호화한다
- 횟수 제한: 아이디 확인 사용자당 10분 20회·하루 100회, 초대와 링크 하루 30건, 미리보기 IP당 10분 30회, 링크 수락 사용자당 10분 30회. 같은 `Idempotency-Key`의 재전송은 세지 않고, 429는 저장하지 않아 같은 키로 다시 보낼 수 있다
- 동시 요청: 한 요청은 커넥션 하나만 쓴다(횟수도 같은 트랜잭션에서 센다). 쓰기 트랜잭션은 READ COMMITTED이고 교착하면 트랜잭션 전체를 최대 3번 다시 한다
- 만든 사람이 탈퇴하면 가장 먼저 참여한 멤버에게 넘긴다(데이터 모델 3.8)
- 기능이 꺼져 있으면 아이디 확인, 초대, 링크 만들기, 미리보기, 수락은 503 `TRIP_SHARING_UNAVAILABLE`. 받은 초대 보기, 거절, 보낸 초대 보기, 취소는 된다
- 남은 단계: 기본값 켜기

**반영 완료**(여행 공유 켜기, migration 없음)

- `ssafy.trip-sharing.enabled`의 코드 기본값을 `true`로 바꿨다. `TRIP_SHARING_ENABLED=false`로 끈다. 운영 compose는 이 키를 넘기도록 더했다(끌 때만 필요). 끄는 법과 이전 이미지로 되돌릴 때의 제한은 배포 안내서 11장 "여행 함께 쓰기 끄기"
- API 모양은 바뀌지 않는다. 기본 설정에서 `GET /trip-sharing`이 `AVAILABLE`이 되고 초대와 링크 API가 503 대신 동작한다

**반영 완료**(첫 로그인 튜토리얼 완료 기억, migration `V23__add_tutorial_completed_at.sql`)

- `User.tutorialCompleted`, `PUT /users/me/tutorial-completion`(D49). FE 화면이 남아 있다

## 13. FE 쪽에 적용할 변경 목록

다음 단계에서 같은 결정안으로 FE 저장소에 반영한다.

**FE 문서(`TripBudgetPlanner_FE/docs`)**

1. `API_명세_초안.md`를 BE 현재본으로 교체(A1~A3, C1, C2, C5, C7, D1~D3, E1~E4, F2, F3, G2, G5, H1, H2, I1, I2, B3, B8~B10, 결정 D1·D2·D4 반영).
2. `FE_BE_API_계약_영수증_알림_멱등성_명세.md`를 BE 현재본으로 교체(B1~B4, B11, F2, F3, 오류 코드표 확장).
3. `FE_인증_연동_가이드.md` 추가(A4). `openapi.yaml`과 이 문서(`contract-alignment.md`)는 BE 저장소를 기준으로 참조 링크만 둔다.

**FE 코드(서버 연동 시)**

1. API 클라이언트: `credentials: 'include'`, Bearer 헤더, 401 → single-flight refresh 1회 → 원 요청 1회 재시도, Problem `code`로 분기(`detail` 표시 금지), `errors[]`로 필드 오류 표시.
2. 쓰기 요청은 `ETag`/`version`을 `If-Match`로 보냄(trip·장소·예산은 trip version, 소비는 소비 version). 412는 최신 데이터를 다시 불러오고, 428은 구현 오류로 기록.
3. 생성/확정/재시도 POST(여행, 장소 추가, 소비, 영수증 업로드·재시도·확정)에는 사용자 동작마다 `Idempotency-Key`(소문자 UUID v4) 생성.
4. `Trip`: `completed: boolean` → `status`(대문자), `region` → `regionId` + `/regions` 변환. `heroImage`는 없애고 첫 저장 장소의 `imageUrl`(없으면 기본 이미지)을 씀(D3).
5. `SavedPlace`: `tripPlaceId` 보관, `visitedAt` → `visitedOn`, `plannedCost` null 허용, 표시는 스냅샷 `name/address/imageUrl`. 장소 추가는 `attractionId`만 보내고 중복 추가 200을 정상 처리.
6. `Expense`: `attractionId` → `tripPlaceId`, `date` → `spentOn`, `createdAt` ISO 문자열, `version`/`receiptId` 보관. 공통비용 대상은 `tripPlaceId: null` + category(귀속 규칙 E3).
7. 예산 화면: `GET/PUT /budget`의 `places[]`, `commonCosts[]` 사용. 장소 계획은 `PUT /places/{id}/budget`. `spentRate`는 비율로 해석.
8. 리포트·완료 화면: `ReportSummary` 사용. `initialBudget`/`initialBudgetDiff`가 null이면 "미정" 표시(H4), `byDay`의 `outsideTrip` 행을 "기간 외"로 표시.
9. 탐색: 고정 `PlaceType`/지역 대신 `/attraction-types`, `/regions` 사용, `description`이 null이면 소개 영역 숨김.
10. 완료 여행: `409 TRIP_COMPLETED`면 편집 차단 사유와 재개 안내를 표시.
11. 여행 삭제(D1): `DELETE /trips/{tripId}` + `If-Match`, 204 후 목록·현재 선택 여행에서 제거. 삭제된 여행 ID로 받은 404는 목록 새로고침으로 처리.
12. 여행 일정 수정(D4): 시작 후에도 수정 가능하게 UI를 열고, `409 TRIP_DATES_CONFLICT_WITH_VISITS`면 기간 밖 방문일을 가진 장소를 안내. 수정 후 기간 밖 소비는 "기간 외"로 표시.
13. 탐색(D2): 관광지 API도 로그인 후에만 호출하고 401 처리 흐름을 그대로 적용.
14. 소비(D9): 장소 이름은 `Expense.placeName`으로 표시한다(장소 목록에서 찾지 않음). 제거된 장소의 소비도 이름이 나오며, null이면 공통 비용으로 표시.
15. 영수증 목록(D10): `GET /trips/{tripId}/receipts?status=...&cursor=...&limit=...`로 목록을 그리고 `nextCursor`가 null일 때까지 이어 받기. 항목은 단건 조회와 같은 `Receipt`.
16. 완료(D11): 완료 응답 뒤 `GET /trips/{tripId}/reports?kind=final`로 최종 리포트를 읽는다. 재개 후 재완료하면 같은 `id`의 내용이 바뀐다(34번).
17. 장소 삭제(B2): `DELETE /places/{id}`에 trip version `If-Match`를 반드시 보낸다(없으면 428, 오래된 버전은 412 → 새로 불러온 뒤 재시도).
18. 예산 초과 표시(D12): 지출이 예산과 같으면 "초과"가 아니다(`spent > budget`일 때만 초과).
19. 관광정보 출처(D15): 탐색 목록·관광지 상세·저장 장소 카드처럼 관광정보나 관광 이미지(`Attraction`, `TripPlace.imageUrl`)를 보여 주는 화면에 `관광정보 출처: 한국관광공사(TourAPI)`를 표시한다. 이미지는 잘라내거나 덧씌우지 않고 비율을 유지해 보여 준다.
20. 비활성 관광지(D14): 상세·담기에서 `404`를 받으면 "더 이상 제공되지 않는 관광지"로 안내하고 목록을 새로 불러온다. 이미 저장한 장소는 스냅샷 그대로 표시한다.
21. 알림 설정(D20): `NotificationPreferences`에 `webPushEnabled`를 추가하고 PUT 본문에 **항상** 넣는다(빠지면 `400 VALIDATION_ERROR`, field `webPushEnabled`, code `REQUIRED`). 기본값은 false.
22. 서비스 워커·manifest(D18): `push` 이벤트에서 `event.data.json()`(`WebPushMessage`)으로 `showNotification(title, { body, tag: notificationId, data })`, `notificationclick`에서 `type`·`tripId`로 화면 이동(알림함·리포트). manifest는 `display: standalone`과 아이콘을 둔다. 푸시 본문에는 ID와 제목·본문만 있으므로 상세는 로그인한 API로 다시 읽는다.
23. 구독 흐름(D19): 설정 화면의 웹 푸시 토글을 켜는 **사용자 클릭 안에서** `Notification.requestPermission()` → `GET /push/vapid-public-key` → `registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey })` → `PUT /users/me/push-subscriptions`(`subscription.toJSON()`) → 응답 `id` 보관 → `PUT /notification-preferences`에 `webPushEnabled: true`. 권한 거부·`503 WEB_PUSH_UNAVAILABLE`·Push API 미지원이면 토글을 끄고 사유를 표시한다(인앱 알림은 계속 동작).
24. 끄기·로그아웃(D19, D22): 토글을 끄면 1) `subscription.unsubscribe()` 2) `DELETE /users/me/push-subscriptions/{id}`(404는 이미 해제된 것으로 보고 계속) 3) `PUT /users/me/notification-preferences`에 `webPushEnabled: false` 순서로 호출한다. 로그아웃 시에는 `/auth/logout` 전에 같은 1)~2)만 한다(`webPushEnabled`는 바꾸지 않음). 앱 시작·로그인·`pushsubscriptionchange` 때 현재 구독을 다시 PUT한다(서버가 404/410 구독을 지웠을 수 있음).
25. iOS 안내(D18): iOS/iPadOS 16.4 이상에서 **홈 화면에 추가한 웹 앱**에서만 웹 푸시가 된다. Safari 탭에서는 토글 대신 "공유 → 홈 화면에 추가" 안내를 보여 준다(`navigator.standalone` 또는 `display-mode: standalone`으로 판별).
26. 로그아웃·세션 폐기(D27): `/auth/logout`이 `401`이면 토큰 만료이거나 이미 끝난 세션이다. 다른 API처럼 refresh를 한 번 하고 새 토큰으로 다시 로그아웃하며, refresh도 `401`이면 끝난 세션으로 보고 로컬 상태만 비운다. 비밀번호 변경 `204` 뒤에는 쓰던 토큰도 바로 `401`이므로 추가 요청 없이 로그인 화면으로 보낸다. 배포 직후 이전 토큰은 한 번 `401`이 되고 기존 single-flight refresh로 이어진다.
27. OCR 실패 안내(D26): `ocrErrorCode`가 `OCR_UNREADABLE`, `OCR_IMAGE_CONVERSION_FAILED`, `OCR_UNSUPPORTED_IMAGE`면 다시 찍기를 안내하고, 그 밖의 코드(모르는 코드 포함)면 "지금은 자동 읽기를 쓸 수 없어요"와 직접 입력을 안내한다. `IMAGE_NOT_AVAILABLE`은 재시도로 풀리지 않으므로 다시 올리게 한다.
28. 로그인 한도(D25): `429`는 아이디와 IP 중 어느 한도인지 알려 주지 않는다. `Retry-After`로만 안내한다.
29. 소비 상호(D28): 내역·검색·수정 화면은 `Expense.merchantName`을 보여 준다(null이면 지금처럼 장소 이름이나 유형). 수정 요청에는 넣지 않는다. 배포 전에 저장된 멱등 replay 응답에는 이 키가 없을 수 있으므로 없으면 null로 본다.
30. 방문 여부(D29): `visitedOn`이 있다고 방문으로 보지 않는다. Asia/Seoul 오늘(완료한 여행은 `completedAt`의 Asia/Seoul 날짜)보다 뒤면 "방문 예정"으로 표시하고 리포트의 방문 장소에서 뺀다.
31. 지역 짧은 이름(D35): `src/domains/place/regionName.ts`에 `전남광주통합특별시: '전남광주'`를 추가하고 `광주광역시`, `전라남도`를 지운다.
32. 예산 알림 시점(D37): 필수 변경은 없다(알림 클릭은 이미 `type`·`tripId`로 이동). 저장 직후 온 알림은 `reportId`가 null이므로 리포트 ID로 화면을 열지 않는다. 알림은 저장 응답 뒤 비동기로 생기므로 안 읽은 개수를 바로 보여 주려면 지출 저장·영수증 확정·예산 변경 뒤 잠시 후 `GET /notifications`를 다시 부른다. 알림함 빈 화면 문구 "매일 23시 소비 리포트와 예산 알림이 여기에 모여요"는 예산 알림도 23시에 오는 것처럼 읽히므로 "매일 23시 소비 리포트와, 예산을 넘을 때 바로 오는 알림이 여기에 모여요"처럼 나눠 적는다.
33. 회원 탈퇴(D38): 계정 화면에 탈퇴를 추가한다.
    - 요청: `POST /users/me/withdrawal`, Bearer 토큰, 본문 `{ "currentPassword": "..." }`. `Idempotency-Key`와 `X-Refresh-Request`는 필요 없다. 응답이 최대 약 20초 걸릴 수 있으므로 제한 시간을 30초 이상으로 두고 중복 클릭을 막는다.
    - 확인 문구에 넣을 사실: 탈퇴하면 바로 처리되고 **되돌릴 수 없다**. 계정, 모든 여행(장소, 예산, 소비, 리포트), 영수증과 사진, 알림과 알림 설정이 지워진다. 모든 기기에서 로그아웃된다. 같은 아이디로 다시 가입할 수 있지만 이전 기록은 돌아오지 않는다. 서버 백업에는 최대 14일(기본값) 남았다가 지워진다. 사진 파일은 보통 몇 분 안에 지워진다. 실행 버튼과 별도로 한 번 더 확인받는다.
    - 성공 `204`: 브라우저에서 `PushSubscription.unsubscribe()`만 부르고(서버 구독은 이미 지워져 `DELETE`는 401) 토큰, 사용자별 화면 상태, 작성 중 내용, 이 사용자의 `localStorage`·`sessionStorage` 항목을 지운 뒤 로그인 화면으로 보낸다. 추가 API 요청은 하지 않는다. **구독 해제를 탈퇴 요청보다 먼저 하지 않는다**(비밀번호가 틀리면 알림만 끊긴다). 다른 탭과 기기는 다음 요청의 401로 정리된다.
    - `400 INVALID_CURRENT_PASSWORD`: 비밀번호 칸에 "현재 비밀번호가 맞지 않아요". 아무것도 지워지지 않았다.
    - `400 VALIDATION_ERROR`(`errors[].field = currentPassword`): 비밀번호를 입력하게 한다.
    - `429 RATE_LIMITED`: `Retry-After`(초)로 다시 시도할 수 있는 시간을 안내한다. 로그인 실패와 함께 세므로 그동안 로그인도 막힌다. 로그아웃하지 말고 기다리게 한다.
    - `401 UNAUTHORIZED`: 기존 흐름대로 refresh를 한 번 하고 다시 시도한다. refresh도 401이면 세션이 끝났거나 이미 탈퇴한 것이므로 로그인 화면으로 보낸다.
    - `500`: 아무것도 지워지지 않았다. 잠시 뒤 다시 시도하게 한다. 응답을 받지 못했으면(연결 끊김, 시간 초과) 탈퇴됐는지 알 수 없으므로 `GET /users/me`로 확인한다. refresh까지 401이면 탈퇴된 것으로 보고 성공과 같이 정리한다.
34. 다시 결산한 리포트(D39): 완료가 성공할 때마다 `GET /trips/{tripId}/reports?kind=final`을 다시 부른다. 재결산해도 리포트 `id`가 같으므로 `id`만으로 캐시하거나 바뀌었는지 판단하지 않는다. `sourceVersion`은 다시 완료할 때마다 커진다. API 응답은 `Cache-Control: no-store`라 브라우저 HTTP 캐시에는 남지 않는다. 재개 중(`Trip.status`가 `COMPLETED`가 아님)에 받은 final 리포트는 이전 결산 값이므로 현재 금액으로 보여 주지 말고 `/reports/summary`를 쓴다. 배포 전에 이미 재결산한 여행은 옛 값이 남아 있다. 완료된 여행에서 리포트 `sourceVersion`이 `Trip.version`보다 작으면 옛 값이다.
35. 하루 권장액 초과 알림(D40): 응답 형식은 그대로다. 알림의 금액은 본문이나 `payload.recommendedAmount`를 그대로 보여 주고 `dailyRecommendedAmount`로 다시 계산하지 않는다(지출을 저장하면 둘이 달라진다). 홈이 첫 지출 전에 안내한 하루 금액과 그날 알림의 권장액이 같다(그 사이 예산·일정·앞선 날짜 지출이 바뀌지 않은 경우). 이미 만들어진 알림은 예전 문구 그대로 남는다.
36. 여행 도우미 챗봇(D42): 대화 화면을 추가한다.
    - 들어올 때 `GET /chat/status`. `available=false`면 입력을 막고 `unavailableReason`으로 안내한다(지난 대화는 볼 수 있다). 빠른 질문은 `quickQuestions`를 그대로 버튼으로 만들고 `requiresTrip`이면 여행을 골랐을 때만 보여 준다. 누르면 `text`를 그대로 보낸다.
    - 질문: `POST /chat/messages`, `Idempotency-Key`, 본문 `{ conversationId, tripId, message }`(세 값 모두 필수, 없으면 null). 응답의 `conversation.id`를 같은 여행의 다음 질문에 쓴다. `tripId`는 질문마다 지금 고른 여행을 보낸다. 응답은 한 번에 오고 최대 60초쯤 걸리므로 제한 시간을 75초 이상으로 두고 중복 전송을 막는다.
    - 응답을 못 받았으면 같은 키와 같은 본문으로 다시 보낸다. `409 IDEMPOTENCY_IN_PROGRESS`면 `Retry-After` 뒤 다시 보낸다. 코드가 없는 5xx도 같은 키로 다시 보낸다. `502 CHAT_AI_ERROR`, `504 CHAT_TIMEOUT`은 새 키로 다시 묻는다. `404`는 `errors[0].field`가 `conversationId`면 새 대화로, `tripId`면 여행을 다시 고르게 한다.
    - 여행별 대화(D43): 챗봇을 열거나 여행을 바꾸면 `GET /chat/conversations?tripId=<여행 ID 또는 none>`으로 그 여행의 대화를 읽는다. `items[0].tripId`가 요청한 여행(none이면 null)과 다르면 쓰지 않는다(BE가 이전 버전으로 돌아간 때의 안전장치). `409 CHAT_TRIP_MISMATCH`면 다시 읽어 그 ID로 보낸다. 여행 삭제 확인 창에 대화도 지워진다고 적는다.
    - `question`, `answer`, `reason`, `title`은 **일반 텍스트**로만 그린다(`v-html`과 마크다운 변환 금지, 줄바꿈은 CSS로).
    - 카드의 담기 버튼: 여행이 있을 때 `POST /trips/{tripId}/places`에 `attractionId`와 새 `Idempotency-Key`를 보낸다. 이미 담겼는지는 여행의 장소 목록으로 판단한다. 여행이 없으면 먼저 고르게 한다.
    - `notices`는 코드마다 고정 문구로 보여 주고 모르는 코드는 무시한다. `sources`는 답 아래에 `label`과 `issuedAt`을 보여 준다. 카드 사진에는 D15 규칙을 지킨다.
    - 남은 횟수는 `usage.remaining`. `429`는 코드로 구분한다: `CHAT_DAILY_LIMIT_EXCEEDED`(내 한도), `CHAT_SERVICE_LIMIT_EXCEEDED`(서비스 전체).
    - 안내 문구에 넣을 사실: AI 답은 틀릴 수 있다. 질문과 선택한 여행의 지역, 기간, 담은 장소, 예산과 남은 금액이 AI 서비스로 전달되므로 개인정보를 적지 않게 안내한다. 대화는 마지막 메시지 뒤 30일에 지워지고 직접 지울 수 있다.
37. 교통비 비교(D44, D45): 가는 날과 오는 날을 하루씩 조회해 수단끼리 비교하는 화면을 추가한다.
    - 들어올 때 `GET /price-sources`. `AVAILABLE`인 수단만 조회한다. `UNAVAILABLE`과 `LINK_ONLY`는 예매 링크와 직접 입력만 보여 준다. 국내선은 비교 목록과 순위에 넣지 않고 "공식 예매처에서 확인한 금액을 직접 넣어 주세요"라고 안내한다.
    - `GET /transport-nodes`로 출발지와 도착지를 고르고 수단과 방향마다 `GET /transport-fares`를 따로 부른다. 한 수단이 실패해도 나머지는 보여 준다. 제한 시간은 15초 이상으로 둔다.
    - 문구: "공식 기준 운임"이라고 쓰고 **"최저가"라고 쓰지 않는다**. 어른 한 명, 편도이며 할인과 실제 좌석은 반영되지 않는다. `REFERENCE`는 "참고 · `basisDate` 기준", `SAVED`는 `fetchedAt`에 저장한 값, `incomplete`는 "일부 편이 빠졌을 수 있어요", `NO_RESULT`는 "조회된 편이 없어요"("운행 없음"이라고 쓰지 않는다), `adultFare: null`은 "운임 확인 필요"다. 출처(국토교통부 TAGO)를 표시한다.
    - 더하기: 사용자가 확인한 뒤 `POST /trips/{tripId}/budget/transport-additions`에 `If-Match`와 새 `Idempotency-Key`를 보낸다. `amount`는 어른 운임에 인원수를 곱한 값이다. 조회한 운임은 `STANDARD_FARE`, 직접 넣거나 고친 금액은 `MANUAL`이다.
    - 응답을 못 받았으면 **같은 키와 같은 본문**으로 다시 보낸다. 오류 응답(예: `412`, `409 TRIP_COMPLETED`)도 그 키에 저장되므로, `412` 뒤에 예산을 다시 읽고 보낼 때는 **새 키**를 쓴다.
    - `503 PRICE_SOURCE_UNAVAILABLE`, `502 PRICE_SOURCE_ERROR`, `429 PRICE_SOURCE_LIMIT_EXCEEDED`면 직접 입력으로 안내한다. `429 RATE_LIMITED`면 `Retry-After` 뒤 다시 조회한다.
    - 다른 탭에서 여행을 완료했으면 `409`가 아니라 `412`가 먼저 온다(11.22). `412`면 여행을 다시 읽어 `status`가 `COMPLETED`인지 보고, 완료됐으면 재개 안내를 보여 준다.
38. 공연(D46): 여행 기간과 지역으로 공연을 찾아 담는 화면을 추가한다.
    - 들어올 때 `GET /price-sources`의 `performance.status`가 `AVAILABLE`일 때만 찾기를 보여 준다. `UNAVAILABLE`이어도 담은 공연과 예산은 그대로 보여 준다.
    - 찾기: `GET /performances?from=&to=&regionId=&keyword=`. 한 번에 최대 14일이다. 여행이 14일보다 길면 여러 번 나눠 부르지 말고 사용자가 그 안에서 14일까지의 기간을 고르게 한다. 목록에 "모든 공연이 나오지는 않아요"를 늘 보여 주고, 기간이 `collectedThrough`를 넘으면 "아직 다 모으지 못한 날짜예요"라고 알린다. "최저가", "가장 싼 공연"이라고 쓰지 않는다.
    - 금액: `PAID`는 "`sortAmount`원부터", `FREE`는 "무료", `UNKNOWN`과 `UNCHECKED`는 "요금 확인 필요"다. null을 0원이나 무료로 보여 주지 않는다. 지역 옆에 `sigunguName`을 함께 쓴다.
    - 상세: `fee.text` 원문을 줄바꿈을 살린 **일반 텍스트**로 보여 준다(`v-html` 금지). `SAVED`면 `checkedAt`에 확인한 값이라고 적는다. `linkUrl`은 "예매·안내 보기"로 새 창에서 연다(`rel="noopener noreferrer"`). `ENDED`는 "끝난 공연", `UNCONFIRMED`는 "지금은 확인되지 않아요"("취소"라고 쓰지 않는다)이고 담기를 막는다.
    - 담기: `{ "performanceId": "..." }`와 새 `Idempotency-Key`. 그다음 사용자가 확인한 금액(`suggestedAmount`를 미리 채우고, null이면 `suggestions`에서 고르거나 직접 입력)에 인원수를 곱해 `PUT /places/{tripPlaceId}/budget`으로 저장한다. 409나 503도 그 키에 저장되므로 다시 담을 때는 **새 키**를 쓴다.
    - 저장 장소: `performanceId`가 있으면 공연이다. 관광지 상세(`/attractions`)로 열지 않는다. `attractionId ?? place.id`처럼 다른 번호로 대신하지 않는다. 배포 전 멱등 응답에는 `performanceId`가 없을 수 있으므로 없으면 null로 본다. 담았는지는 `attractionId`와 `performanceId`를 따로 비교한다.
    - 공연의 `imageUrl`은 null이다. 여행 대표 이미지는 이미지가 있는 첫 장소에서 고른다. 공연에서 지출을 기록할 때 분류의 기본값은 입장료(`admission`)가 알맞다.
    - 공연 화면에 `공연정보 출처: 한국문화정보원(한눈에보는문화정보)`를 표시한다.
39. 담은 장소의 입장료(D47): 여행의 비교 기간에 담은 장소를 비용이 적은 순서로 보여 준다.
    - 들어올 때 `GET /price-sources`의 `placeFee.status`가 `AVAILABLE`일 때만 보여 준다. 여행이 14일보다 길면 비교 기간을 고르게 한다.
    - `GET /trips/{tripId}/place-fees?from=&to=`. `retryAfterSeconds`가 있으면 그만큼 기다린 뒤 같은 요청을 다시 보내 `PENDING`을 이어 받는다. 화면을 떠나면 멈춘다. 제한 시간은 15초 이상으로 둔다.
    - 금액 표시는 공연과 같다(38번). `LIMITED`는 "오늘은 더 확인할 수 없어요", `FAILED`는 "불러오지 못했어요"와 다시 시도, `SKIPPED`와 `NOT_SUPPORTED`는 직접 입력으로 안내한다. 상태가 무엇이든 `fee.text`나 금액이 있으면 `checkedAt`과 함께 보여 준다.
    - 확인하지 못한 곳이 하나라도 있으면 첫 항목을 "가장 적은"이라고 하지 않는다. "최저가"는 쓰지 않는다. 쉬는 날은 확인하지 않는다고 알린다.
    - `OUTSIDE_PERIOD`는 "고른 기간에는 열리지 않아요", `DATES_UNKNOWN`은 "축제 날짜를 확인해 주세요", `UNCONFIRMED`는 "지금은 확인되지 않아요"다. 장소를 자동으로 빼지 않는다.
    - 예산: 사용자가 확인한 금액에 인원수를 곱해 `PUT /places/{tripPlaceId}/budget`으로 저장한다. 더하는 것이 아니라 바꾸는 것이므로 두 번 눌러도 두 배가 되지 않는다.
    - 관광지와 축제의 요금에는 `관광정보 출처: 한국관광공사(TourAPI)`를, 공연에는 38번의 출처를 표시한다.
40. 여행 함께 쓰기(D48): 1단계(BE-1)에는 화면 변경이 없다. 멤버가 생기기 전이라 응답과 동작이 같다.
    - 알림은 `dedupeKey`가 아니라 `id`로 구분한다(사람마다 같은 키가 있을 수 있다).
    - 403 `TRIP_PERMISSION_DENIED`를 받으면 "여행을 만든 사람만 할 수 있어요"(영수증은 "올린 사람이나 만든 사람만")를 보여 주고 여행을 다시 읽는다.
    - 기능 켜짐 확인, 멤버, 초대 API와 화면 흐름은 다음 단계에서 이 문서에 더한다.
41. 여행 함께 쓰기 2단계(D48, BE-2): 계약은 BE의 `tmp_work`가 아니라 이 문서와 openapi를 따른다(내용은 FE에 전달한 공유 계약과 같다).
    - 앱 시작이나 여행 화면 진입 때 `GET /trip-sharing`을 한 번 읽는다. 404나 네트워크 오류면 `UNAVAILABLE`로 본다.
    - `Trip.myRole`이 없으면(이전 BE) `OWNER`로 본다. `EDITOR`면 여행 수정, 삭제, 결산, 재개 버튼을 숨긴다.
    - 지출 목록에 `recordedBy`: `USER`면 닉네임, `WITHDRAWN`이면 "탈퇴한 사용자", `UNKNOWN`이면 표시하지 않는다.
    - 같은 사람을 가리킬 때는 `userId`로 비교한다. `loginIdMasked`는 같은 여행에서 겹치면 길어지므로 화면에 그대로 보여 준다.
    - 영수증 취소와 사진 삭제 버튼은 `canDelete`일 때만 보인다.
    - 멤버 화면: `GET /trips/{tripId}/members`. 나가기 `DELETE .../members/me`, 내보내기 `DELETE .../members/{userId}`. 204 뒤 나간 사람은 여행 목록으로 간다.
42. 여행 함께 쓰기 3단계(D48, BE-3): 초대와 링크 API는 openapi의 `TripSharing` 태그를 따른다.
    - `NotificationType`에 `TRIP_INVITATION`, `TRIP_OWNERSHIP_TRANSFERRED`를 더한다. 모르는 종류는 `title`, `body`로 보여 준다.
    - `TRIP_INVITATION` 알림이나 푸시(`invitationId`가 있음)를 누르면 `GET /invitations/{invitationId}` 초대 카드로 간다. 초대받은 사람은 아직 멤버가 아니라 여행 목록에 그 여행이 없다.
    - 링크는 `${origin}/invite#t=${token}`로 만든다. `/invite`는 로그인 없이 열리고, 토큰을 `sessionStorage`로 옮긴 뒤 주소에서 지운다.
    - 수락 응답의 `alreadyMember`가 true면 "이미 함께하는 여행이에요". 나간 사람은 같은 초대나 링크로 다시 들어올 수 없다(409).
    - 409 `INVITATION_ALREADY_PENDING`은 `invitationId`로 대기 중 초대를 보여 준다. 409 `TRIP_MEMBER_LIMIT`는 "함께할 수 있는 인원(8명, 대기 중 초대 포함)을 넘었어요".
    - 탈퇴 안내 문구에 "함께하는 사람이 있는 내 여행은 가장 먼저 참여한 사람에게 넘어가요"를 더한다.
43. 첫 로그인 튜토리얼(D49): 로그인 뒤 여행이 없어도 여행 만들기로 보내지 않고 메인 화면으로 간다.
    - `user.tutorialCompleted === false`일 때만 자동으로 보여 준다. 값이 없으면(이전 BE) 끝낸 것으로 보고 띄우지 않는다.
    - 끝내거나 건너뛰면 `PUT /users/me/tutorial-completion`을 부르고 메모리의 사용자 정보도 `true`로 바꾼다. 요청이 실패해도 화면을 막지 않는다(다음 로그인에 한 번 더 보일 수 있다).
    - 처리할 초대 링크가 있으면 초대 화면을 먼저 보여 준다.
    - 다시 보기는 서버를 부르지 않고 화면에서 연다.
