# EnjoyTrip API 명세 초안

- 기준 버전: `/api/v1`
- 상태: 구현 전 계약 초안. 요청·응답은 JSON이며 파일 업로드는 `multipart/form-data`.
- 금액: KRW 정수 원. 날짜: `YYYY-MM-DD`. 시각: ISO-8601 UTC.
- 인증: 보호 API는 `Authorization: Bearer <access-token>` 필요. Access token은 15분, refresh token은 30일 만료를 기본으로 하며 refresh token은 Secure/HttpOnly/SameSite 쿠키로만 전달한다. refresh/logout 요청은 허용된 `Origin`과 `X-Refresh-Request: 1` 헤더로 CSRF 검증한다.
- 상세 wire type, FE DTO 매핑, 영수증 연결, 알림 dedupe, Idempotency-Key 범위/보존의 기준은 [FE/BE API 계약 및 영수증·알림·멱등성 명세](<./FE_BE_API_계약_영수증_알림_멱등성_명세.md>)를 따른다.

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

- `400`: 입력/검증 오류
- `401`: 로그인 필요, 토큰 무효/만료
- `403`: 인증되었으나 권한 없음
- `404`: 존재하지 않거나 사용자 소유가 아닌 리소스
- `409`: 중복·상태 충돌·낙관적 잠금 충돌
- `413`: 업로드 용량 초과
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
| PATCH | `/users/me/password` | 필요 | 비밀번호 변경 |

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
| GET | `/trips?page=&size=&status=` | 내 여행 목록 |
| POST | `/trips` | 여행 생성 |
| GET | `/trips/{tripId}` | 여행 상세 |
| PATCH | `/trips/{tripId}` | 이름·지역·기간 수정 (`If-Match` 필수; 예산은 예산 API에서 수정) |
| POST | `/trips/{tripId}/complete` | 여행 완료 |
| POST | `/trips/{tripId}/reopen` | 완료 여행 재개 |
| GET | `/trips/{tripId}/budget` | 예산·배분·집계 조회 |
| PUT | `/trips/{tripId}/budget` | 전체 예산 및 공통 비용 배분 저장 |
| PUT | `/trips/{tripId}/places/{tripPlaceId}/budget` | 장소 예상 비용 저장 |
| GET | `/trips/{tripId}/places` | 여행 저장 장소 목록 |
| POST | `/trips/{tripId}/places` | 관광지를 여행에 저장 |
| PATCH | `/trips/{tripId}/places/{tripPlaceId}` | 방문일·정렬 등 수정 |
| DELETE | `/trips/{tripId}/places/{tripPlaceId}` | 저장 장소 제거(이력 참조가 있으면 소프트 삭제) |

여행 삭제 API는 제공하지 않는다. 완료 상태는 `completed_at`과 `Asia/Seoul` 기준 오늘 날짜로 계산하며, 완료되지 않은 여행의 시작일 전은 `PLANNING`, 시작일 당일 이후는 `ONGOING`이다. 여행 장소 추가는 내부 카탈로그 `attractionId`만 받고, 삭제 후 재추가는 기존 장소 행을 복원한다.

여행 생성의 `budget`은 null 또는 0 이상의 안전한 정수이며, 생성 시 `initial_budget`에도 같은 값이 고정된다. `initialBudget`은 요청하지 않는다. Trip PATCH는 이름·지역·일정만 받으며 예산 수정은 예산 API에서 처리한다. PATCH와 장소 수정에는 현재 trip version을 담은 `If-Match`가 필요하다.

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

예산 조회 응답에 `budget`, `initialBudget`, `spent`, `remaining`, `spentRate`, `allocated`, `unallocated`, `initialAllocation`, `currentAllocation`, `version`을 포함한다. 예산 미정/0원인 경우 `spentRate`는 숫자 0으로 위장하지 말고 `null`을 반환한다. 예산 업데이트는 부분 저장보다 여행별 원자적 저장을 기본으로 하며 장소별 비용은 별도 endpoint로 저장 가능하다.

관광지 여행 저장 예시:

```json
{ "attractionId": "987654", "plannedCost": 20000, "visitedOn": null }
```

서버는 관광지 카탈로그 참조 외에 저장 당시 `name`, `address`, `imageUrl` 스냅샷을 기록한다. 동일 attraction 중복 추가 요청은 기존 리소스를 돌려주거나 `409`를 일관되게 선택한다. DB BIGINT인 모든 API ID는 JSON string으로 직렬화한다.

## 4. 관광정보

| Method | Path | 인증 | 목적 |
|---|---|---|---|
| GET | `/attractions?regionId=&typeId=&keyword=&page=&size=` | 공개/정책 결정 | 관광지 목록 검색 |
| GET | `/attractions/{attractionId}` | 공개/정책 결정 | 관광지 상세 |
| GET | `/regions` | 공개 | 지역 선택 목록 |
| GET | `/attraction-types` | 공개 | 카테고리 목록 |
| GET | `/admin/batches/attractions/latest` | 운영자 | 마지막 동기화 상태 확인 |
| POST | `/admin/batches/attractions` | 운영자 | 수동 동기화 실행 요청 |

외부 TourAPI 호출은 서버 내부 Batch/서비스만 수행한다. 검색 결과는 내부 ID와 별도로 `externalContentId`를 제공할 수 있다. 검색은 `isActive=true` 데이터에 한정하고 페이지 기본 크기와 최대 크기를 서버에서 제한한다. 정렬 기본값은 이름 또는 외부 API 수정 시각 중 하나로 제품에서 결정해 고정한다.

## 5. 소비 및 리포트

| Method | Path | 목적 |
|---|---|---|
| GET | `/trips/{tripId}/expenses?from=&to=&category=&keyword=&page=&size=` | 소비 검색/목록 |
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
| PUT | `/users/me/notification-preferences` | 알림 유형·채널 설정 저장 |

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

장소가 아닌 공통 비용은 `tripPlaceId: null`로 보내며 category와 분류는 서버 검증한다. 새 소비의 `amount`는 0보다 커야 한다. 서버 응답에는 `id`, `tripId`, `tripPlaceId`, `category`, `amount`, `spentOn`, `memo`, `createdAt`, `updatedAt`, `version`을 포함한다.

리포트 summary 응답은 `asOf`, `currency`, `initialBudget`, `currentBudget`, `spentTotal`, `remaining`, `spentRate`, `today`(합계·건수·카테고리별 합계), `byCategory`, `byPlace`, `byDay`, `dailyRecommendedAmount`를 포함한다. 원장 기반 집계가 기준 데이터이며 저장된 23시 스냅샷은 발송 시점의 기록으로 별도 조회한다.

MVP 알림 채널은 인앱이다. 웹 푸시는 구독·동의 및 구독 저장소/API를 준비한 뒤 선택 기능으로 추가한다. notification type, dedupe key, 읽음 처리, push delivery 재시도, cursor 목록 규칙은 상세 계약 문서를 따른다.

## 6. 영수증 업로드/OCR

| Method | Path | 목적 |
|---|---|---|
| POST | `/trips/{tripId}/receipts` | 이미지 업로드 및 OCR 처리 시작 |
| GET | `/trips/{tripId}/receipts/{receiptId}` | 상태/추출 결과 조회 |
| POST | `/trips/{tripId}/receipts/{receiptId}/retry` | 실패 OCR 재시도 |
| POST | `/trips/{tripId}/receipts/{receiptId}/confirm` | 사용자가 수정한 값으로 소비 생성 확정 |
| DELETE | `/trips/{tripId}/receipts/{receiptId}` | 미확정 영수증 및 이미지 삭제 |
| GET | `/trips/{tripId}/receipts/{receiptId}/image` | 권한 확인 후 비공개 이미지 stream |
| DELETE | `/trips/{tripId}/receipts/{receiptId}/image` | 확인된 소비를 유지하고 원본 이미지만 삭제 |

업로드는 `multipart/form-data`의 `file` 필드로 받는다. 응답 `202 Accepted` 예시:

```json
{
  "id": "812",
  "tripId": "12",
  "status": "PROCESSING",
  "createdAt": "2026-12-16T14:00:00Z"
}
```

처리 결과는 `status`(`UPLOADED`, `PROCESSING`, `REVIEW_REQUIRED`, `CONFIRMED`, `FAILED`, `DELETED`), 추출 필드/신뢰도, `possibleDuplicate`를 포함한다. 확정 요청 예시:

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

정기 작업은 공개 API로 실행하지 않는다. 관리자 API는 운영자 권한과 감사 로그가 필수이며, 제품 배포에서 외부로 노출하지 않는 것을 권장한다.

- Spring Batch 메타데이터: Job/Step 실행 ID, 시작/종료, 상태, read/write/skip 수, 오류 요약
- 관광 동기화 수동 재실행: 날짜/지역 파라미터 검증 후 별도 JobInstance로 실행
- 일일 리포트 재실행: 기준일 파라미터를 받고 저장/알림의 멱등 키 적용
- 민감값 및 OCR 원문 이미지·토큰은 로그/오류 메시지에 포함하지 않는다.

## 8. 데이터 계약과 프론트엔드 연결 규칙

- 모든 사용자 데이터 API는 소유권을 서버에서 확인한다. `userId`를 request body에서 받지 않는다.
- 프론트엔드는 API 오류를 toast/form 오류/세션 종료로 구분하고, 네트워크 실패를 성공처럼 보이게 하지 않는다.
- API DTO와 화면 모델을 분리하고 도메인 타입을 기준으로 변환한다. TourAPI 원본 필드명은 프론트엔드로 그대로 노출하지 않는다.
- 목록은 `page` 0부터, `size` 기본 20/최대 100으로 시작한다(조정 가능). 정렬은 API별 명시된 필드만 허용한다.
- 모든 DB BIGINT ID는 JSON string으로 반환한다. TypeScript ID의 정밀도를 보장하며 wire ID를 JSON number로 보내지 않는다.
- 금액은 JSON number 정수로 반환한다. 입력은 JavaScript `Number.isSafeInteger` 범위 안에서 검증한다.
- 배포 CORS 허용 origin은 명시적 allowlist로 설정하며 와일드카드와 credential cookie를 함께 허용하지 않는다.
