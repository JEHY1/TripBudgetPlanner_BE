# EnjoyTrip API 명세 초안

> **구현 전 초안이며 기준은 [`docs/openapi.yaml`](<./openapi.yaml>)입니다.** 이 문서는 구현 전에 쓴 계약 초안이라 지금 코드와 다른 부분이 있습니다(예: `GET /notifications/{notificationId}`, `GET /idempotency-operations/{key}`가 없음). 경로, 필드, 상태 코드는 `openapi.yaml`을 확인하세요.

- 기준 버전: `/api/v1`
- 상태: 구현 전 계약 초안. 요청·응답은 JSON이며 파일 업로드는 `multipart/form-data`.
- 금액: KRW 정수 원. 날짜: `YYYY-MM-DD`. 시각: ISO-8601 UTC.
- 인증: 보호 API는 `Authorization: Bearer <access-token>` 필요. Access token은 15분, refresh token은 30일 만료를 기본으로 하며 refresh token은 Secure/HttpOnly/SameSite 쿠키로만 전달한다. refresh/logout 요청은 허용된 `Origin`과 `X-Refresh-Request: 1` 헤더로 CSRF 검증한다.
- 상세 wire type, FE DTO 매핑, 영수증 연결, 알림 dedupe, Idempotency-Key 범위/보존의 기준은 [FE/BE API 계약 및 영수증·알림·멱등성 명세](<./FE_BE_API_계약_영수증_알림_멱등성_명세.md>)를 따른다.
- 필드·상태 코드의 최종 기준은 [`openapi.yaml`](<./openapi.yaml>)이다. FE/BE 문서 간 불일치 정리와 결정 근거는 [API 계약 정합성 정리](<./contract-alignment.md>)에 있다.

## 1. 공통 규약

### 1.1 성공 응답

단건 조회/변경은 리소스 JSON을 반환하고, 목록 응답은 페이지 메타데이터를 포함한다.

```json
{
  "items": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0
}
```

### 1.2 오류 응답

RFC 9457 Problem Details 형식에 맞춘다. 내부 스택 트레이스나 비밀값은 반환하지 않는다.

```json
{
  "type": "about:blank",
  "title": "Validation failed",
  "status": 400,
  "detail": "요청 값을 확인해 주세요.",
  "instance": "/api/v1/trips",
  "code": "VALIDATION_ERROR",
  "traceId": "..."
}
```

- `400`: 입력/검증 오류. `422`는 사용하지 않는다. 필드 오류는 선택 확장 필드 `errors: [{ field, code, message }]`로 전달한다.
- `401`: 로그인 필요, 토큰 무효/만료 (`UNAUTHORIZED`, 로그인 실패는 `INVALID_CREDENTIALS`)
- `403`: CSRF 검증 실패(`CSRF_VALIDATION_FAILED`)와 운영자 전용 API 권한 부족에만 사용한다. 다른 사용자의 리소스 접근은 403이 아니라 404다.
- `404`: 존재하지 않거나 사용자 소유가 아닌 리소스 (`RESOURCE_NOT_FOUND`)
- `409`: 중복·상태 충돌 (예: `TRIP_COMPLETED`, `LOGIN_ID_ALREADY_EXISTS`, `IDEMPOTENCY_*`)
- `412`: `If-Match` 버전 불일치 (`VERSION_CONFLICT`). 완료 여부보다 먼저 확인하므로, 완료 전에 읽은 버전으로 여행, 장소, 예산을 고치면 `409 TRIP_COMPLETED`가 아니라 `412`다
- `428`: `If-Match` 누락 (`PRECONDITION_REQUIRED`)
- `413`: 업로드 용량 초과(`FILE_TOO_LARGE`) 또는 사진 화소 수 초과(`IMAGE_DIMENSIONS_TOO_LARGE`)
- `415`: 지원하지 않는 파일 형식
- `429`: 로그인/외부 호출 제한
- `5xx`: 서버 오류. 재시도 가능 여부를 `code`로 구분

Idempotency-Key는 중복 실행 시 새 리소스/작업을 만들 수 있는 생성·업로드·확정·재시도 POST에만 필수다. GET 및 반복 가능한 PUT/PATCH/DELETE는 키 없이 멱등 동작과 `version`/`If-Match`로 보호한다. scope, fingerprint, 응답 replay, 보존 기간과 재시도 규칙은 상세 계약 문서를 따른다.

## 2. 인증 및 계정

프론트엔드 구현자는 실제 쿠키·CSRF·갱신 흐름과 상태 처리 방법은 [프론트엔드 인증 연동 가이드](<./FE_인증_연동_가이드.md>)를 참고한다.

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| POST | `/auth/register` | 불필요 | 계정 등록 |
| POST | `/auth/login` | 불필요 | 로그인, access token 및 refresh 쿠키 발급 |
| POST | `/auth/refresh` | refresh 쿠키 | 토큰 회전 및 access token 재발급 |
| POST | `/auth/logout` | access/refresh | refresh 세션 폐기 및 쿠키 만료 |
| GET | `/users/me` | 필요 | 현재 사용자 프로필 조회 |
| PATCH | `/users/me` | 필요 | 닉네임 등 수정 |
| PUT | `/users/me/tutorial-completion` | 필요 | 첫 로그인 튜토리얼을 끝냈거나 건너뜀(본문 없음, 204, 반복 가능, 결정 D49) |
| PATCH | `/users/me/password` | 필요 | 비밀번호 변경 |
| POST | `/users/me/withdrawal` | 필요 | 회원 탈퇴(현재 비밀번호 확인, 즉시 물리 삭제, 결정 D38) |

### 2.1 예시

`POST /auth/register`

```json
{ "loginId": "traveler01", "password": "사용자 입력", "nickname": "여행자" }
```

`POST /auth/login` 성공 본문:

```json
{
  "accessToken": "...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": { "id": "123", "loginId": "traveler01", "nickname": "여행자" }
}
```

Refresh token 원문은 JSON 본문·로그·DB에 넣지 않는다. 서버에는 해시와 세션 만료·폐기 정보를 저장한다. 로그인 아이디 중복은 `409`로 반환한다. 로그인 ID/비밀번호가 틀리거나 계정이 없으면 동일한 `401`을 반환하고, 로그인 시도 제한을 넘으면 `429`와 `Retry-After`를 반환한다.

## 3. 여행 및 계획

| Method | Path | 목적 |
|---|---|---|
| GET | `/trips?page=&size=&status=` | 내 여행 목록 (`startDate ASC, id ASC`) |
| POST | `/trips` | 여행 생성 |
| GET | `/trips/{tripId}` | 여행 상세 |
| PATCH | `/trips/{tripId}` | 이름·지역·기간 수정 (`If-Match` 필수; 예산은 예산 API에서 수정) |
| DELETE | `/trips/{tripId}` | 여행 소프트 삭제 (`If-Match` 필수, `204`) |
| POST | `/trips/{tripId}/complete` | 여행 완료 (시작일 전이면 `409 TRIP_NOT_STARTED`, 반복 호출은 `200`) |
| POST | `/trips/{tripId}/reopen` | 완료 여행 재개 |
| GET | `/trips/{tripId}/budget` | 예산·배분·집계 조회 |
| PUT | `/trips/{tripId}/budget` | 전체 예산 및 공통 비용 배분 저장 (`If-Match` 필수) |
| PUT | `/trips/{tripId}/places/{tripPlaceId}/budget` | 장소 예상 비용 저장 (`If-Match` 필수) |
| GET | `/trips/{tripId}/places` | 여행 저장 장소 목록 (제거되지 않은 장소, `sortOrder ASC, id ASC`, 페이지네이션 없음) |
| POST | `/trips/{tripId}/places` | 관광지를 여행에 저장 |
| PATCH | `/trips/{tripId}/places/{tripPlaceId}` | 방문일·정렬 수정 (`If-Match` 필수) |
| DELETE | `/trips/{tripId}/places/{tripPlaceId}` | 저장 장소 제거. 항상 소프트 삭제(`removedAt`) (`If-Match` 필수) |

여행 삭제는 소프트 삭제다. `DELETE /trips/{tripId}`는 현재 trip version의 `If-Match`가 필요하고 `204`를 반환한다. 삭제된 여행과 그 하위 리소스(장소·예산·소비·영수증·리포트)는 소유자에게도 `404`이며, 여행 목록, 23:00 리포트·알림 대상에서 제외된다. 연결 데이터와 이미 생성된 알림은 물리 삭제하지 않고 보존한다. 단 그 여행의 챗봇 대화는 같은 트랜잭션에서 물리 삭제한다(결정 D43). 이미 삭제된 여행의 재삭제는 `404`다. 완료 상태는 `completed_at`과 `Asia/Seoul` 기준 오늘 날짜로 계산하며, 완료되지 않은 여행의 시작일 전은 `PLANNING`, 시작일 당일 이후는 `ONGOING`이다. 여행 장소 추가는 내부 카탈로그 `attractionId`만 받고, 삭제 후 재추가는 기존 장소 행을 복원한다.

여행 생성의 `budget`은 null 또는 0 이상의 안전한 정수이며, 생성 시 `initial_budget`에도 같은 값이 고정된다. `initialBudget`은 요청하지 않는다(보내면 `400 INITIAL_BUDGET_SERVER_MANAGED`). 예산 없이 만든 여행은 예산 API로 처음 non-null 예산을 저장할 때 `initialBudget`이 한 번만 고정된다. Trip PATCH는 이름·지역·일정만 받으며 예산 수정은 예산 API에서 처리한다. 여행 일정은 시작 후에도 자유롭게 바꿀 수 있다. 저장된 장소의 `visitedOn`이 새 기간 밖이면 `409 TRIP_DATES_CONFLICT_WITH_VISITS`이므로 방문일을 먼저 비우거나 옮긴다. 일정 변경 시 동작은 다음과 같다.

- `status`는 새 일정으로 다시 계산한다(진행 중 여행의 시작일을 미래로 옮기면 다시 `PLANNING`).
- 최초 계획 스냅샷(`initialBudget`, 장소·공통 비용의 초기 예상액, `initialPlanFrozenAt`)은 한 번만 고정되며 일정 변경으로 다시 고정하거나 해제하지 않는다. 아직 고정되지 않은 여행의 새 시작일이 오늘 이전이면 그 요청에서 고정한다.
- 이미 기록된 소비는 수정·거부하지 않는다. 새 기간 밖으로 나간 소비는 총액에 그대로 포함되고 리포트 `byDay`의 기간 외(`outsideTrip`) 행에 집계된다.
- 새 기간 밖 날짜의 저장 리포트와 발송된 알림은 이력으로 보존한다. 일일 리포트는 현재 기간 안의 날짜에만 생성하며, 이미 리포트된 날짜는 dedupe key로 다시 만들지 않는다.

`If-Match`는 trip·장소·예산 쓰기에서 현재 trip `version`, 소비 쓰기에서 해당 소비의 `version`을 `"<숫자>"` 형식으로 담는다. 누락은 `428 PRECONDITION_REQUIRED`, 불일치는 `412 VERSION_CONFLICT`다. 완료된 여행에 대한 모든 쓰기(여행 수정, 장소, 예산, 소비, 영수증)는 재개 전까지 `409 TRIP_COMPLETED`다.

여행 응답(`Trip`)은 `id`, `name`, `regionId`, `startDate`, `endDate`, `budget`, `initialBudget`, `status`(`PLANNING | ONGOING | COMPLETED`), `completedAt`, `version`을 포함한다. 지역 이름은 `GET /regions`의 `id`로 변환한다.

여행 생성 예시:

```json
{
  "name": "경주 주말 여행",
  "regionId": "2",
  "startDate": "2026-12-19",
  "endDate": "2026-12-20",
  "budget": 300000
}
```

예산 조회 응답은 `budget`, `initialBudget`, `spent`, `remaining`, `spentRate`, `allocated`, `unallocated`, `initialAllocated`, `initialPlanFrozenAt`, `places[]`, `commonCosts[]`, `version`을 포함한다.

- `remaining = budget - spent`(초과 시 음수), `unallocated = budget - allocated`(초과 배정 시 음수). `budget`이 null이면 둘 다 null.
- `spentRate`는 `spent / budget` 비율(0.8 = 80%), 소수 4자리 반올림. 예산 미정/0원이면 숫자 0으로 위장하지 않고 `null`.
- `places[]`: `{ tripPlaceId, name, plannedCost, initialPlannedCost, includedInInitialPlan, spent }`. `commonCosts[]`: 항상 `transport, lodging, etc` 3행 `{ costType, plannedCost, initialPlannedCost, spent }`.
- 장소 없는(`tripPlaceId: null`) 소비는 category가 `lodging`이면 `lodging`, `transport`이면 `transport`, 그 밖에는 `etc` 공통 비용 행에 집계한다.
- `plannedCost: null`은 미정이며 `allocated` 계산에서 0으로 본다.

예산 저장(`PUT /trips/{tripId}/budget`)은 전체 예산과 공통 비용 3종을 한 번에 원자적으로 대입한다.

```json
{ "budget": 300000, "commonCosts": { "transport": 50000, "lodging": 120000, "etc": null } }
```

장소별 비용은 `PUT /trips/{tripId}/places/{tripPlaceId}/budget`에 `{ "plannedCost": 20000 }`으로 저장한다.

관광지 여행 저장 예시(요청은 `attractionId`만 허용):

```json
{ "attractionId": "987654" }
```

예상 비용은 장소 예산 API, 방문일은 장소 PATCH로 이후에 설정한다. 서버는 관광지 카탈로그 참조 외에 저장 당시 `name`, `address`, `imageUrl` 스냅샷을 기록한다. 이미 저장된 attraction을 다시 추가하면 `409`가 아니라 `200`과 기존 장소를, 제거된 장소면 복원 후 `200`을 반환한다. 신규 저장은 `201`이다. DB BIGINT인 모든 API ID는 JSON string으로 직렬화한다.

## 4. 관광정보

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/attractions?regionId=&typeId=&keyword=&page=&size=` | 필요 | 관광지 목록 검색 |
| GET | `/attractions/{attractionId}` | 필요 | 관광지 상세 |
| GET | `/regions` | 공개 | 지역 선택 목록 |
| GET | `/attraction-types` | 공개 | 카테고리 목록 |

외부 TourAPI 호출은 서버 내부 스케줄러/서비스만 수행한다. 비활성 관광지(원본 비표출·삭제)는 검색에서 빠지고 상세·담기는 404이며, 저장된 여행 장소는 스냅샷을 유지한다. 관광정보·이미지를 보여 주는 화면에는 `관광정보 출처: 한국관광공사(TourAPI)`를 표시한다(데이터 모델 4.1, 결정 D14·D15). 관광지 응답은 `id`, `externalContentId`, `name`, `description`(소개, 없으면 null), `regionId`, `typeId`(nullable), `address`, `imageUrl`을 포함한다. 검색은 `isActive=true` 데이터에 한정하고 `page` 0부터, `size` 기본 20/최대 100이다. 정렬은 `name ASC, id ASC`로 고정한다. `keyword`는 앞뒤 공백을 제거한 뒤 이름 부분 일치(대소문자 무시)로 검색하며 빈 값은 무시한다. 장소 유형 필터 값은 `GET /attraction-types`의 `id`를 쓴다.

### 4.1 여행 도우미 챗봇

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/chat/status` | 필요 | 사용 가능 여부, 남은 횟수, 빠른 질문 |
| POST | `/chat/messages` | 필요 | 질문하고 완성된 답을 한 번에 받기(`Idempotency-Key` 필수) |
| GET | `/chat/conversations?tripId=&cursor=&limit=` | 필요 | 그 여행의 대화 0개 또는 1개. `tripId=none`은 "여행 없음", 생략하면 전체 |
| DELETE | `/chat/conversations` | 필요 | 내 대화 모두 삭제 |
| DELETE | `/chat/conversations/{conversationId}` | 필요 | 대화 하나 삭제 |
| GET | `/chat/conversations/{conversationId}/messages?cursor=&limit=` | 필요 | 지난 질문과 답변 |

상세 계약은 openapi `Chat`, 동작은 `contract-alignment.md` 11.20(결정 D42)과 11.21(결정 D43)이 기준이다.

### 4.2 교통수단별 기준 운임

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/price-sources` | 필요 | 수단별 조회 가능 여부와 공식 예매처 링크 |
| GET | `/transport-nodes?mode=&keyword=` | 필요 | 터미널과 역 찾기 |
| GET | `/transport-fares?originId=&destinationId=&date=` | 필요 | 한 수단, 한 방향, 하루의 공식 기준 운임 |
| POST | `/trips/{tripId}/budget/transport-additions` | 필요 | 확인한 교통비를 예산에 더하기(`Idempotency-Key`, `If-Match` 필수) |

상세 계약은 openapi `Transport`, 동작은 `contract-alignment.md` 11.22(결정 D44, D45)가 기준이다.

### 4.3 공연

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/performances?from=&to=&regionId=&keyword=&page=&size=` | 필요 | 기간과 지역으로 공연 찾기(비용이 적은 순서) |
| GET | `/performances/{performanceId}` | 필요 | 요금 안내와 예매·안내 링크 |
| POST | `/trips/{tripId}/places` | 필요 | `performanceId`로 공연 담기(`Idempotency-Key` 필수) |

상세 계약은 openapi `Performances`, 동작은 `contract-alignment.md` 11.23(결정 D46)이 기준이다.

### 4.4 담은 장소의 입장료

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/trips/{tripId}/place-fees?from=&to=` | 필요 | 담은 장소를 비용이 적은 순서로 보기 |
| GET | `/attractions/{attractionId}/fee` | 필요 | 한 곳의 요금 안내 |

상세 계약은 openapi `PlaceFees`, 동작은 `contract-alignment.md` 11.24(결정 D47)가 기준이다. 금액 저장은 `PUT /trips/{tripId}/places/{tripPlaceId}/budget`을 쓴다.

## 5. 소비 및 리포트

| Method | Path | 목적 |
|---|---|---|
| GET | `/trips/{tripId}/expenses?from=&to=&category=&keyword=&page=&size=` | 소비 검색/목록 (`spentOn DESC, createdAt DESC, id DESC`) |
| POST | `/trips/{tripId}/expenses` | 소비 등록 |
| GET | `/trips/{tripId}/expenses/{expenseId}` | 소비 단건 조회 |
| PATCH | `/trips/{tripId}/expenses/{expenseId}` | 소비 수정 |
| DELETE | `/trips/{tripId}/expenses/{expenseId}` | 소비 삭제 |
| GET | `/trips/{tripId}/reports/summary?asOf=` | 현재 리포트 집계 |
| GET | `/trips/{tripId}/reports/daily?date=` | 지정 날짜 일일 리포트 |
| GET | `/trips/{tripId}/reports?kind=&page=&size=` | 저장 리포트 이력 |
| GET | `/notifications?cursor=&limit=&unreadOnly=` | 인앱 알림함(cursor 기반) |
| PATCH | `/notifications/{notificationId}/read` | 알림 읽음 표시 |
| GET | `/users/me/notification-preferences` | 알림 설정 조회 |
| PUT | `/users/me/notification-preferences` | 알림 유형·채널 설정 저장(`webPushEnabled` 포함, 모든 boolean 필수) |
| GET | `/push/vapid-public-key` | 웹 푸시 VAPID 공개키(`applicationServerKey`). 서버에 키가 없으면 `503 WEB_PUSH_UNAVAILABLE` |
| PUT | `/users/me/push-subscriptions` | 이 브라우저의 푸시 구독 등록·갱신(새 endpoint 201, 같은 endpoint 200) |
| DELETE | `/users/me/push-subscriptions/{subscriptionId}` | 본인 구독 해제 204, 없거나 타인 구독 404 |

소비 생성 예시:

```json
{
  "amount": 15000,
  "category": "food",
  "tripPlaceId": "45",
  "spentOn": "2026-12-19",
  "memo": "점심"
}
```

장소가 아닌 공통 비용은 `tripPlaceId: null`로 보내며(필드 생략 불가) category와 분류는 서버 검증한다. 새 소비의 `amount`는 0보다 커야 한다. `memo`는 선택이며 생략/null은 빈 문자열로 저장된다. `spentOn`은 Asia/Seoul 오늘 이후면 `400 EXPENSE_DATE_IN_FUTURE`, 여행 기간 밖 날짜는 허용한다. 서버 응답에는 `id`, `tripId`, `tripPlaceId`, `placeName`, `merchantName`(영수증에서 확인한 상호, 직접 만든 소비는 null), `receiptId`, `category`, `amount`, `spentOn`, `memo`, `createdAt`, `updatedAt`, `version`을 포함한다. `keyword`는 메모, 장소 스냅샷 이름, 상호를 부분 일치로 검색한다.

리포트 summary 응답은 `asOf`(기본값 Asia/Seoul 오늘), `currency`(`KRW`), `initialBudget`, `currentBudget`, `spentTotal`, `remaining`, `spentRate`, `initialBudgetDiff`(`spentTotal - initialBudget`), `today`(`{ date, amount, count, byCategory[] }`), `byCategory[]`(`{ category, amount, count }`), `byPlace[]`(`{ tripPlaceId, commonCostType, name, amount, count }`), `byDay[]`(`{ date, outsideTrip, amount, count }`; 여행 기간의 모든 날짜 + 기간 외 1행), `remainingDays`(`asOf` 당일부터 `endDate`까지 양끝 포함), `dailyRecommendedAmount`를 포함한다. 각 그룹의 합은 `spentTotal`과 같다. `dailyRecommendedAmount = floor(max(currentBudget - spentTotal, 0) / remainingDays)`, 예산 미정 또는 `remainingDays = 0`이면 null. 원장 기반 집계가 기준 데이터이며 저장된 23시 스냅샷(`numericSnapshot`, summary와 같은 구조)은 발송 시점의 기록으로 별도 조회한다. `final` 리포트는 여행을 완료할 때 저장하고, 재개 후 다시 완료하면 `id`를 유지한 채 새 집계로 바꾼다(결정 D39).

일일 리포트 알림은 매일 23:00, 예산 80%·초과와 오늘 권장액 초과 알림은 지출 저장 직후 만든다(결정 D37). 오늘 권장액 초과는 `dailyRecommendedAmount`가 아니라 오늘 지출 전 권장액과 비교한다(결정 D40). MVP 알림 채널은 인앱이다. 웹 푸시는 보조 채널로, 사용자가 `webPushEnabled`를 켜고 브라우저 구독을 등록한 경우에만 보낸다(`GET /push/vapid-public-key`, `PUT /users/me/push-subscriptions`, `DELETE /users/me/push-subscriptions/{subscriptionId}`). 토글을 끌 때는 `unsubscribe()` → 구독 DELETE(404면 계속) → `webPushEnabled: false` 저장 순서이고, 로그아웃은 앞의 두 단계만 한다(결정 D22). notification type, dedupe key, 읽음 처리, push delivery 재시도, cursor 목록 규칙은 상세 계약 문서를 따른다.

## 6. 영수증 업로드/OCR

운영 OCR 공급자는 Azure AI Document Intelligence `prebuilt-receipt`다(결정 D24). 공급자는 서버 설정이며 요청·응답 형식에는 영향이 없다.

| Method | Path | 목적 |
|---|---|---|
| GET | `/trips/{tripId}/receipts` | 영수증 목록(`status` 필터, `cursor`/`limit`, `uploadedAt DESC, id DESC`) |
| POST | `/trips/{tripId}/receipts` | 이미지 업로드 및 OCR 처리 시작 |
| GET | `/trips/{tripId}/receipts/{receiptId}` | 상태/추출 결과 조회 |
| POST | `/trips/{tripId}/receipts/{receiptId}/retry` | 실패 OCR 재시도 |
| POST | `/trips/{tripId}/receipts/{receiptId}/confirm` | 사용자가 수정한 값으로 소비 생성 확정 |
| DELETE | `/trips/{tripId}/receipts/{receiptId}` | 미확정 영수증 및 이미지 삭제 |
| GET | `/trips/{tripId}/receipts/{receiptId}/image` | 권한 확인 후 비공개 이미지 stream |
| DELETE | `/trips/{tripId}/receipts/{receiptId}/image` | 확인된 소비를 유지하고 원본 이미지만 삭제 |

업로드는 `multipart/form-data`의 `file` 필드로 받는다. 응답 `202 Accepted`와 `Location` 예시:

```json
{
  "id": "812",
  "tripId": "12",
  "status": "PROCESSING",
  "uploadedAt": "2026-12-16T14:00:00Z",
  "pollAfterSeconds": 2
}
```

처리 결과는 `status`(`UPLOADED`, `PROCESSING`, `REVIEW_REQUIRED`, `CONFIRMED`, `FAILED`, `CANCELLED`, `EXPIRED`), 추출 필드/신뢰도, `possibleDuplicate`를 포함한다. 확정 요청 예시(`memo`, `merchantName`은 선택):

```json
{
  "amount": 24000,
  "spentOn": "2026-12-16",
  "merchantName": "예시 상점",
  "category": "food",
  "tripPlaceId": null,
  "memo": "영수증 기록"
}
```

확정 API는 receipt가 해당 사용자·여행 소유인지, 아직 확정/삭제되지 않았는지 검사한다. 기본 연결은 receipt 1건 → expense 최대 1건이며 receipt는 expense 확정 때만 연결한다. expense의 장소 대상은 `tripPlaceId`(trip_places.id)이고 receipt 자체는 관광지에 직접 연결하지 않는다. 상세한 FK/soft delete/파일 보존 및 `Idempotency-Key` replay 규칙은 상세 계약 문서를 따른다.

## 7. Batch/운영 API

정기 작업은 공개 API로 실행하지 않는다. **관리자 배치 API(관광 동기화 상태 조회·수동 실행)는 MVP 범위 밖이다**(결정 D13). 관광정보 동기화는 02:00 스케줄러로만 실행하고 상태는 로그와 `attraction_sync_state`로 확인한다. 아래는 범위 밖 항목을 다시 다룰 때의 참고 기준이다.

- Spring Batch 메타데이터: Job/Step 실행 ID, 시작/종료, 상태, read/write/skip 수, 오류 요약
- 관광 동기화 수동 재실행: 날짜/지역 파라미터 검증 후 별도 JobInstance로 실행
- 일일 리포트 재실행: 기준일 파라미터를 받고 저장/알림의 멱등 키 적용
- 민감값 및 OCR 원문 이미지·토큰은 로그/오류 메시지에 포함하지 않는다.

## 8. 데이터 계약과 프론트엔드 연결 규칙

- 모든 사용자 데이터 API는 소유권을 서버에서 확인한다. `userId`를 request body에서 받지 않는다.
- 프론트엔드는 API 오류를 toast/form 오류/세션 종료로 구분하고, 네트워크 실패를 성공처럼 보이게 하지 않는다.
- API DTO와 화면 모델을 분리하고 도메인 타입을 기준으로 변환한다. TourAPI 원본 필드명은 프론트엔드로 그대로 노출하지 않는다.
- 목록은 `page` 0부터, `size` 기본 20/최대 100이다. 범위를 벗어나면 보정하지 않고 `400 INVALID_PAGE`를 반환한다. 정렬은 API별로 고정된 순서만 제공하며 클라이언트 `sort` 파라미터는 받지 않는다.
- enum wire code: 여행 상태·영수증 상태·알림 유형은 대문자(`PLANNING` 등), 소비 category·공통 비용 유형·리포트 kind는 소문자(`food`, `lodging`, `daily`)다. 화면 라벨은 FE에서 변환한다.
- 모든 DB BIGINT ID는 JSON string으로 반환한다. TypeScript ID의 정밀도를 보장하며 wire ID를 JSON number로 보내지 않는다.
- 금액은 JSON number 정수로 반환한다. 입력은 JavaScript `Number.isSafeInteger` 범위 안에서 검증한다.
- 배포 CORS 허용 origin은 명시적 allowlist로 설정하며 와일드카드와 credential cookie를 함께 허용하지 않는다.
