# FE/BE API 계약 및 영수증·알림·멱등성 명세

- 상태: 개발 착수용 권장 계약안
- 적용 범위: EnjoyTrip Vue 3/TypeScript 프론트엔드와 Spring Boot/Java 백엔드
- API 기본 경로: `/api/v1`
- 기준: [API 명세 초안](<./API_명세_초안.md>)(구현 전 초안, 필드와 상태 코드는 [`openapi.yaml`](<./openapi.yaml>)이 기준), [데이터 모델 및 배치 명세](<./데이터_모델_및_배치_명세.md>), [요구사항 명세서](<./요구사항_명세서.md>)
- 이 문서는 기존 초안에 남아 있는 ID 타입·영수증 연결 방식·알림 중복 키·Idempotency-Key 적용 범위의 모호함을 해소한다. 충돌 시 본 문서의 상세 계약을 우선 적용하고 OpenAPI로 옮긴다.

## 1. 설계 결정 요약

1. 모든 DB `BIGINT` 식별자는 API에서 **10진 문자열**로 직렬화한다. TypeScript의 `string` ID 모델에 맞추고 JavaScript 정수 정밀도 손실을 피한다.
2. 영수증은 소비의 증빙이며, **영수증 1건은 소비 0건 또는 1건**, 소비 1건은 영수증 0건 또는 1건과 연결한다. 연결은 확정 시 `receipts.expense_id`로 만든다.
3. 장소 연결은 영수증이 아니라 `expenses.trip_place_id`가 소유한다. `tripPlaceId: null`은 장소 미지정/공통 소비를 뜻한다.
4. 인앱 알림은 사용자에게 보여주는 **정규 알림 레코드**이고, 웹 푸시 전송은 별도 채널 전달 이력으로 분리한다.
5. Idempotency-Key는 사용자의 한 번의 생성/비동기 작업 의도에만 필요하다. 동일 사용자의 정규 API scope 안에서 키와 요청 fingerprint를 비교하고, 재시도는 최초와 같은 키·같은 본문으로 한다.
6. API 날짜는 `YYYY-MM-DD`, 생성·수정 시각은 UTC ISO-8601, 예산·소비 금액은 KRW 정수 원으로 한다.

## 2. 공통 FE/BE 전송 계약

### 2.1 리소스 식별자와 기본 타입

| 계약 항목 | 형식 | 예시/규칙 |
|---|---|---|
| `userId`, `tripId`, `tripPlaceId`, `expenseId`, `receiptId`, `notificationId`, 내부 관광지 `id` | 문자열 | `"12345"`; JSON number로 보내지 않음 |
| `externalContentId` | 문자열 | TourAPI 원본 ID. 내부 DB ID와 혼동하지 않음 |
| 금액 | 정수 JSON number | KRW 원, 음수 불가. 입력은 `Number.isSafeInteger` 범위 안이어야 함 |
| 날짜 | 문자열 | `YYYY-MM-DD`; 시간대 변환 금지 |
| 시각 | 문자열 | UTC ISO-8601, 예: `2026-12-16T05:30:00Z` |
| 카테고리/상태 | 문자열 enum | API에 정의된 wire code를 사용. 화면 한글 라벨은 FE에서 변환 |
| 미지정 선택 필드 | `null` | 생략과 `null`을 구분한다. 명시적 초기화가 가능한 PATCH 필드는 `null`로 초기화 |
| 성공 오류 없음 | 표준 HTTP status | 오류 본문은 RFC 9457 Problem Details 확장 형식 |

기존 API 초안의 예시 숫자 ID(`user.id: 123`, `receiptId: 812`)는 이 규칙에 따라 `"123"`, `"812"`로 직렬화한다. BE는 Java `Long`을 DTO 경계에서 문자열로 바꾸고, FE는 문자열 ID로 상태/라우팅/캐시 키를 관리한다.

### 2.2 인증과 권한

- 공개 API를 제외한 모든 요청은 `Authorization: Bearer <accessToken>`을 사용한다. access token은 짧은 만료이며 FE는 메모리에 둔다. 로그아웃하거나 폐기된 세션의 access token은 만료 전이라도 바로 `401`이다(결정 D27).
- refresh token은 HTTPS의 `Secure; HttpOnly; SameSite` 쿠키로만 보낸다. 쿠키 refresh/logout 요청은 CSRF 방어와 명시적 CORS origin을 적용한다.
- FE는 refresh 실패 시 원 요청을 한 번만 재시도하고, 다시 401이면 사용자 세션을 종료한다. POST 재시도는 아래 멱등성 규칙을 따른다.
- BE는 사용자 ID를 body에서 받지 않는다. JWT principal에서 actor를 얻고, 해당 actor가 URL 리소스의 trip 소유자인지 검증한다.
- 타 사용자 소유 리소스의 존재 여부를 노출하지 않도록 기본적으로 404로 응답한다.

### 2.3 요청/응답·오류·동시성

- JSON 단건 응답은 리소스 자체를 반환한다. 기본 목록은 기존 계약대로 `page` 0부터, `size` 기본 20/최대 100의 `{ items, page, size, totalElements, totalPages }` 형식을 쓴다.
- 생성은 통상 `201 Created`와 `Location`을, 비동기 upload/job 접수는 `202 Accepted`와 상태 리소스 `Location`을 반환한다.
- 오류는 다음 공통 구조를 사용한다.

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "요청을 완료할 수 없습니다.",
  "instance": "/api/v1/trips/12/receipts/812/confirm",
  "code": "RECEIPT_ALREADY_CONFIRMED",
  "traceId": "..."
}
```

- FE는 `code`로 폼 오류/충돌/세션 종료/재시도 가능 상태를 분기한다. `detail` 문구는 사용자 메시지 원본으로 신뢰하지 않는다.
- 단일 리소스의 반복 수정·삭제는 `If-Match: "<version>"` 헤더로 optimistic concurrency를 적용한다(요청 본문의 `version`은 쓰지 않는다). trip·장소·예산 쓰기는 trip `version`, 소비 쓰기는 소비 `version`을 쓴다. 헤더 누락은 `428 PRECONDITION_REQUIRED`, 오래된 버전은 `412 VERSION_CONFLICT`로 거부한다. 응답의 `ETag`가 다음 요청의 `If-Match` 값이다.
- 다른 사용자 소유 리소스는 404, CSRF 실패와 운영자 권한 부족만 403이다. 검증 오류는 모두 400이며 422는 쓰지 않는다.
- 완료된 여행의 쓰기(여행 수정, 장소, 예산, 소비, 영수증 업로드/확정)는 재개 전까지 `409 TRIP_COMPLETED`다. `If-Match`를 먼저 비교하므로 완료 전에 읽은 버전이면 `412 VERSION_CONFLICT`가 온다(`contract-alignment.md` 11.22).
- PUT/PATCH는 증감 명령이 아니라 명시적 목표값 대입으로 설계한다. 같은 본문으로 반복 적용해도 중복 합산되지 않아야 한다.

## 3. FE 화면 모델과 BE DTO 경계

FE 화면 모델은 기존 타입을 유지하고 API DTO는 따로 둔다. 화면의 관광지 ID와 소비가 FK로 참조하는 여행 저장 장소 ID를 하나의 타입으로 취급하지 않는다.

```ts
type Id = string
type ExpenseCategory =
  | 'admission' | 'food' | 'cafe' | 'shopping'
  | 'transport' | 'lodging' | 'etc'

interface TripPlaceDto {
  id: Id                 // trip_places.id
  attractionId: Id | null
  name: string           // 저장 시점 snapshot
  address: string | null
  imageUrl: string | null
  plannedCost: number | null
  visitedOn: string | null
  sortOrder: number
  removedAt: string | null
}

interface ExpenseDto {
  id: Id
  tripId: Id
  tripPlaceId: Id | null // trip_places.id; attractions.id가 아님
  receiptId: Id | null
  category: ExpenseCategory
  amount: number         // KRW 정수 원
  spentOn: string
  memo: string
  createdAt: string
  updatedAt: string
  version: number
}
```

매핑 규칙:

- 기존 FE `SavedPlace.attractionId`는 카탈로그 항목의 ID를 나타낸다. 소비 등록 때 BE가 요구하는 `tripPlaceId`와 다르므로, FE는 선택된 저장 장소 DTO의 `id`를 보내고 UI 도메인에는 `attractionId`를 보존한다.
- 기존 FE `Expense.attractionId`는 화면 편의를 위한 값이다. API 요청의 `tripPlaceId`로 직접 보내지 않는다. 응답 `tripPlaceId`에서 현재 여행 저장 장소를 조회해 화면용 attraction ID를 만든다.
- 카탈로그에서 제거/비활성된 관광지도 이미 저장된 `TripPlaceDto.name/address/imageUrl` 스냅샷으로 계속 렌더링한다.
- `TripDto.status`는 `PLANNING | ONGOING | COMPLETED`로 전송하고, 현재 화면의 `completed: boolean`은 FE adapter에서 변환한다.

## 4. 여행 장소와 소비 API 계약

### 4.1 소비 생성/수정

```http
POST /api/v1/trips/{tripId}/expenses
Authorization: Bearer ...
Idempotency-Key: 7ce9e9dc-6df3-4f4a-a536-9003f3526a2b
Content-Type: application/json
```

```json
{
  "tripPlaceId": "45",
  "category": "food",
  "amount": 15000,
  "spentOn": "2026-12-19",
  "memo": "점심"
}
```

- `tripPlaceId`는 같은 `tripId`에 속한 저장 장소 ID 또는 `null`이다. 카탈로그 `attractionId`를 직접 보내지 않는다.
- `amount`는 0보다 큰 안전 정수 KRW다. `spentOn`은 Asia/Seoul 기준 오늘보다 미래면 `400 EXPENSE_DATE_IN_FUTURE`다. 여행 기간 외 날짜는 허용하되 리포트 `byDay`의 `outsideTrip: true` 행에 표시한다.
- `memo`는 선택이다. 생략/null은 빈 문자열로 저장하고 응답 `memo`는 항상 문자열이다. `tripPlaceId`는 생략하지 않고 장소 ID 또는 `null`을 명시한다.
- 성공은 `201 Created`와 `ExpenseDto`를 반환한다. `DELETE /expenses/{expenseId}`는 soft delete하고 합계/목록에서는 제외한다.
- 소비 수정 PATCH는 명시된 필드만 대입한다. 소비 수정/삭제는 `If-Match`/`version` 검사를 우선하고 Idempotency-Key는 필수가 아니다.
- BE는 trip 소유권, 장소 소속 trip, 소비 상태를 같은 transaction 경계에서 검증한다.

## 5. 영수증: 연결 대상, 상태, API

### 5.1 연결 관계 결정

```text
users 1 ── N receipts N ── 0..1 expenses N ── 0..1 trip_places
                    │                    │
                    └── trip_id          └── trip_id
```

- Receipt는 upload 시 사용자와 여행에 귀속되며, 이 시점에는 expense와 장소가 없다.
- 사용자가 OCR 결과를 확인해 소비를 **확정할 때** `receipts.expense_id`를 채운다. `expense_id`는 unique nullable FK여서 영수증 하나가 소비를 두 건 만들지 못한다.
- 소비의 실제 장소 대상은 `expenses.trip_place_id`다. `tripPlaceId: null`이면 여행 공통/미지정 소비다. Receipt에 `attractionId` 또는 별도의 장소 FK를 두지 않는다.
- 유효성: `receipt.user_id`는 `trip_id`의 owner와 같고, 연결된 expense의 `trip_id`도 receipt의 `trip_id`와 같아야 한다. `trip_place_id`가 있으면 해당 trip에 속해야 한다. 이 owner/same-trip 검사는 서비스 계층에서 강제하고 DB FK/unique 제약으로 보강한다.
- MVP는 한 receipt 이미지가 한 expense를 만든다. 여러 장 영수증 묶기, 여러 receipt를 하나의 expense에 묶기는 지원하지 않는다. 수기 생성 expense에 나중에 영수증만 붙이는 동작도 MVP 범위에서 제외한다.
- 일반 수기 expense는 `receiptId: null`이며 receipt 없이 계속 지원한다.
- Expense 삭제는 `expenses.deleted_at` 기반 soft delete다. Receipt FK는 유지해 증빙 이력을 끊지 않는다. 집계 및 기본 expense 조회는 `deleted_at IS NULL`만 포함한다.

### 5.2 Receipt 상태와 보존

상태:

```text
UPLOADED -> PROCESSING -> REVIEW_REQUIRED -> CONFIRMED
                     \-> FAILED -> PROCESSING (사용자 재시도)
UPLOADED/PROCESSING/REVIEW_REQUIRED/FAILED -> CANCELLED or EXPIRED
```

- 운영 OCR 공급자는 Azure AI Document Intelligence `prebuilt-receipt`다(`contract-alignment.md` 결정 D24). 공급자는 서버 설정이며 이 계약의 요청·응답은 바뀌지 않는다.
- `FAILED`의 원인은 `ocrErrorCode`로 구분한다(결정 D26). 모르는 코드는 서버 쪽 문제로 본다.

  | 구분 | `ocrErrorCode` | 뜻 | 사용자 안내 |
  |---|---|---|---|
  | 사진 | `OCR_UNREADABLE` | 공급자가 이미지를 읽지 못함(흐림, 잘림, 손상, 크기) | 다시 찍거나 다른 사진 선택 |
  | 사진 | `OCR_IMAGE_CONVERSION_FAILED` | 파일 손상 또는 화소 수 초과 | 다시 찍거나 다른 사진 선택 |
  | 사진 | `OCR_UNSUPPORTED_IMAGE` | 공급자가 받지 않는 형식 | JPEG나 PNG로 다시 올리기 |
  | 서버 | `OCR_PROVIDER_AUTH_FAILED` | 공급자 인증 실패(서버 설정) | 직접 입력. 운영자가 고칠 때까지 재시도는 소용없음 |
  | 서버 | `OCR_RATE_LIMITED` | 공급자 호출 한도나 월 사용량 초과 | 직접 입력 또는 나중에 재시도 |
  | 서버 | `OCR_PROVIDER_ERROR` | 공급자 장애, 통신 오류, 공급자 설정 오류 | 직접 입력 또는 나중에 재시도 |
  | 서버 | `OCR_TIMEOUT` | 제한 시간 안에 응답 없음 | 재시도 또는 직접 입력 |
  | 서버 | `OCR_INTERNAL_ERROR` | 서버 내부 오류 | 재시도 또는 직접 입력 |
  | 서버 | `IMAGE_NOT_AVAILABLE` | 서버에 원본 이미지가 없음 | 같은 사진이라도 다시 올리기(재시도는 소용없음) |

- OCR 결과는 후보값이다. `REVIEW_REQUIRED` 상태에서 사용자 확인 전에는 expense를 만들지 않는다.
- 미확정 영수증은 업로드 후 7일에 `EXPIRED` 처리하고 원본 이미지 및 미확정 OCR 필드를 삭제한다.
- 확정된 영수증 이미지의 기본 만료는 `confirmedAt + 30일`이다. 만료/사용자 이미지 삭제 후에는 receipt/expense 연결과 사용자가 확정한 소비 데이터는 보존한다.
- 확정 후 소비의 금액/날짜/유형 변경은 expense API를 사용한다. Receipt의 OCR 결과는 감사/참조용이며 expense 값을 다시 덮어쓰지 않는다.
- `GET .../image`는 매 요청 owner 권한을 검사해 이미지를 서버 스트리밍하고 `Cache-Control: private, no-store`를 설정한다. 공개 URL을 DB나 FE에 영구 저장하지 않는다. 원본이 지워진 경우 `410 RECEIPT_IMAGE_EXPIRED`.
- 미확정 receipt의 `DELETE`는 취소와 원본 제거를 수행한다. 확정 receipt의 `DELETE`는 `409 RECEIPT_ALREADY_CONFIRMED`; 확정된 expense를 유지한 채 이미지 원본만 즉시 지우려면 `DELETE .../image`를 사용한다. 이미지 삭제는 반복 호출에도 `204`다.

### 5.3 Receipt API

| Method | Path | 요청/응답 | 멱등성 |
|---|---|---|---|
| GET | `/trips/{tripId}/receipts` | 목록 `{ items: Receipt[], nextCursor }`; `status`(복수) 필터, 알림과 같은 `cursor`/`limit` | 불필요 |
| POST | `/trips/{tripId}/receipts` | multipart `file`; `202` + Receipt 요약 + `Location` | 필수 |
| GET | `/trips/{tripId}/receipts/{receiptId}` | 현재 상태 및 OCR 필드/신뢰도 | 불필요 |
| GET | `/trips/{tripId}/receipts/{receiptId}/image` | owner 확인 후 비공개 이미지 stream | 불필요 |
| POST | `/trips/{tripId}/receipts/{receiptId}/retry` | 실패 OCR 재처리 `202` | 필수, 재시도 의도별 키 |
| POST | `/trips/{tripId}/receipts/{receiptId}/confirm` | 사용자 검토값으로 expense 생성 `201` | 필수 |
| DELETE | `/trips/{tripId}/receipts/{receiptId}` | 미확정 receipt 취소 `204` | HTTP idempotent |
| DELETE | `/trips/{tripId}/receipts/{receiptId}/image` | 이미지 원본 제거 `204` | HTTP idempotent |

업로드:

```http
POST /api/v1/trips/12/receipts
Idempotency-Key: 7ce9e9dc-6df3-4f4a-a536-9003f3526a2b
Content-Type: multipart/form-data
```

파일은 JPEG/PNG/WebP, 최대 10 MiB, 가로 x 세로 최대 40,000,000화소(한 변 65,535픽셀 이하, 결정 D33)이며 서버는 Content-Type과 실제 파일 signature/decoder를 모두 확인한다. HEIC는 FE가 변환하거나 업로드 전 안내 후 거부한다. 성공 응답:

```json
{
  "id": "812",
  "tripId": "12",
  "status": "PROCESSING",
  "uploadedAt": "2026-12-16T05:30:00Z",
  "pollAfterSeconds": 2
}
```

`Location: /api/v1/trips/12/receipts/812`; FE는 응답 본문 상태를 초기값으로 쓰고 해당 URL을 폴링한다. `possibleDuplicate`는 동일 owner/trip 내 같은 file hash 또는 날짜·금액 유사 후보를 표시하는 힌트다. 중복 후보만으로 업로드나 확정을 자동 차단하지 않는다.

확정 요청:

```http
POST /api/v1/trips/12/receipts/812/confirm
Idempotency-Key: 30c2118f-6525-4fbc-9d0b-a5fa7d3b3bd2
Content-Type: application/json
```

```json
{
  "amount": 24000,
  "spentOn": "2026-12-16",
  "category": "food",
  "tripPlaceId": null,
  "memo": "영수증 기록",
  "merchantName": "예시 상점"
}
```

- `amount`는 확인·수정된 KRW 정수다. 초기 MVP는 expense 원장에 KRW만 저장한다. OCR이 외화를 감지하면 FE는 환산/정정 안내 후 사용자가 원화 금액을 확인하도록 한다. 원 통화·환율을 재무 원장처럼 저장하지 않는다.
- 성공은 `201 Created`와 `{ "receipt": ReceiptDto, "expense": ExpenseDto }`를 반환하고 expense의 `receiptId`와 receipt의 `expenseId`가 같은 연결을 나타낸다.
- 확인한 상호는 receipt와 expense의 `merchantName`에 함께 저장한다. expense의 값은 스냅샷이라 소비를 수정하거나 영수증이 지워져도 남는다(결정 D28).
- 상태가 `REVIEW_REQUIRED`가 아니면 `409 RECEIPT_NOT_READY`; 이미 다른 키로 확정된 receipt면 `409 RECEIPT_ALREADY_CONFIRMED`와 기존 `expenseId`를 반환하며 두 번째 expense를 만들지 않는다.
- 동일 키/동일 body의 재요청은 원래 생성 결과를 replay한다. 같은 receipt에 다른 key가 들어와도 receipt의 unique expense 연결이 최종 중복 생성을 막는다.
- 같은 image byte로 새 key를 써서 별도 upload하는 것은 duplicate warning일 뿐, 시스템이 임의로 하나를 제거하지 않는다.

## 6. 알림 모델과 API

### 6.1 모델 원칙

- `notifications`는 사용자 알림함의 영속적인 논리 이벤트다. 모든 알림은 `user_id`로 소유자를 확인한다. `trip_id`, `report_id`는 선택 연결이다.
- `notification_deliveries`는 WEB_PUSH처럼 외부 전달을 시도한 이력이다. 인앱 알림 존재/읽음 상태와 전송 시도 상태를 하나의 컬럼으로 섞지 않는다.
- `reports`는 23:00 계산 snapshot이고 `notifications`는 “사용자에게 알림을 보여줄지”를 나타낸다. 사용자가 알림을 꺼도 리포트 기록은 남는다.
- MVP type code: `DAILY_REPORT`, `BUDGET_80_PERCENT`, `BUDGET_EXCEEDED`, `DAILY_TARGET_EXCEEDED`.
- 예산 알림 기준: `BUDGET_80_PERCENT`는 지출 ≥ 예산의 80%, `BUDGET_EXCEEDED`는 **지출 > 예산**(지출 = 예산이면 만들지 않음). 예산이 null 또는 0이면 예산 알림을 만들지 않는다.
- 생성 시점(결정 D37): `DAILY_REPORT`는 매일 23:00, 나머지 세 종류는 지출 저장·예산 변경이 커밋된 직후 비동기로 만든다. 23:00에는 놓친 것만 만든다. 저장 직후 만든 알림은 리포트가 없어 `reportId`가 null이다.
- 알림 payload는 versioned JSON의 수치/리소스 ID만 담고 영수증 OCR 원문, 파일 URL, access token은 담지 않는다. 표시용 문구는 사용자 데이터로부터 생성하되 FE는 type별 기본 문구/화면을 결정할 수 있다.

알림 예시:

```json
{
  "id": "991",
  "type": "BUDGET_80_PERCENT",
  "tripId": "12",
  "reportId": null,
  "dedupeKey": "trip:12:budget:v4:threshold:80",
  "title": "여행 예산의 80%를 사용했어요",
  "body": "현재 사용액 240,000원 · 예산 300,000원",
  "payloadVersion": 1,
  "payload": {
    "spentAmount": 240000,
    "budgetAmount": 300000,
    "thresholdPercent": 80
  },
  "createdAt": "2026-12-16T14:00:00Z",
  "readAt": null
}
```

### 6.2 Dedupe 키와 발송 규칙

`notifications.dedupe_key`는 unique이고 DB가 최종 중복 방지자다.

- 일일 리포트: `trip:{tripId}:daily-report:{YYYY-MM-DD}` — trip/현지 기준일마다 하나.
- 예산 80%/100%: `trip:{tripId}:budget:v{budgetVersion}:threshold:{80|100}` — 예산 버전마다 임계 유형별 한 번. 소비가 감소했다가 다시 올라와도 같은 버전에서는 재알림하지 않는다. 현재 예산이 수정되어 `budgetVersion`이 증가하면 새 임계 사이클로 판단한다.
- 당일 권장액 초과: `trip:{tripId}:daily-target:{YYYY-MM-DD}` — 여행/현지 일자마다 한 번. 비교 기준은 오늘 지출 전 권장액 `floor(max(현재 예산 - 오늘보다 앞선 날짜의 지출 합, 0) / 오늘을 포함한 남은 일수)`이고, 오늘 지출 합이 이보다 클 때만 만든다. 기준이 0원이거나 예산이 미정이면 만들지 않는다(결정 D40). 본문과 `payload.recommendedAmount`도 이 값이며 리포트의 `dailyRecommendedAmount`와 다르다.
- `budgetVersion`은 전체 `trip.data_version`이 아니라 **예산 값 변경 때만 증가하는 버전**이다. 예산 수정으로 이미 임계값을 넘었으면 수정 직후 새 버전 알림을 만든다(결정 D37).
- 80%와 100%를 한 번에 넘으면 `BUDGET_EXCEEDED` 하나만 만들고, 같은 버전에서 초과를 알린 뒤에는 `BUDGET_80_PERCENT`를 만들지 않는다. 초과 알림을 끈 사용자에게는 80% 알림을 만든다.
- 당일 권장액은 지출 날짜가 Asia/Seoul 오늘이고 오늘이 여행 기간 안일 때만 저장 직후 판정한다. 예산 알림은 여행 시작 전·종료 후 지출에도 만든다.
- 저장 직후 판정은 지출·예산 트랜잭션이 커밋된 뒤 별도 트랜잭션에서 한다. 롤백된 저장은 판정하지 않고, 판정이나 푸시 실패는 저장 결과를 바꾸지 않는다. 멱등 replay는 다시 판정하지 않는다.
- report 생성과 `DAILY_REPORT` 알림 insert는 한 DB transaction으로 묶는다. push 전송은 인앱 row commit 이후 비동기로 한다.
- 동일 dedupe key 충돌은 정상 중복으로 취급해 기존 notification을 반환/유지하고 Job을 실패 처리하지 않는다.

### 6.3 알림 설정

```json
{
  "dailyReportInAppEnabled": true,
  "budget80Enabled": true,
  "budgetExceededEnabled": true,
  "dailyTargetExceededEnabled": true,
  "webPushEnabled": false,
  "timeZone": "Asia/Seoul"
}
```

- 기본 알림 시간대는 `Asia/Seoul`; 알림 계산 날짜와 dedupe key의 날짜는 동일한 사용자 시간대 기준이다. MVP에서 사용자가 timeZone을 바꾸는 기능을 열지 않으면 읽기 전용으로 둔다.
- MVP 경고 기준은 80%로 고정하고 enable/disable만 제공한다. 사용자 정의 임계값은 후속 범위이며 추가할 때 type/dedupe key 계약을 함께 버전업한다.
- 끈 알림 유형은 이후 신규 notification을 만들지 않는다. 이미 만들어진 알림/리포트는 삭제하지 않는다.
- 인앱 알림은 필수 채널이고 웹 푸시는 보조 채널이다. `webPushEnabled`(기본 false)를 켠 사용자의 새 알림만 등록된 구독으로 보낸다. 끈 알림 유형은 인앱도 푸시도 만들지 않는다.
- 웹 푸시는 표준 Web Push(VAPID, RFC 8030/8291/8292)를 서버가 직접 보낸다. `GET /push/vapid-public-key`로 공개키를 받아 `pushManager.subscribe`에 쓰고, `PUT /users/me/push-subscriptions`로 `PushSubscription.toJSON()`을 등록한다(같은 endpoint는 200 갱신, 새 endpoint는 201). 해제는 `DELETE /users/me/push-subscriptions/{subscriptionId}`(타인·없는 구독 404). 구독 endpoint/키는 암호화 저장하고 API 응답/로그에서 제외한다.
- 웹 푸시 토글 해제 순서(결정 D22): 1) `PushSubscription.unsubscribe()` 2) `DELETE /users/me/push-subscriptions/{subscriptionId}`(404는 이미 해제된 것으로 보고 계속) 3) `PUT /users/me/notification-preferences`에 `webPushEnabled: false`. 로그아웃은 `/auth/logout` 전에 1)~2)만 하고 `webPushEnabled`는 바꾸지 않는다(계정 설정이라 다른 기기 구독은 유지). `webPushEnabled`가 false면 서버는 남은 구독이 있어도 푸시를 보내지 않는다.
- 푸시 메시지 본문(`WebPushMessage`)은 `payloadVersion`, `notificationId`, `type`, `tripId`, `reportId`, 서버가 만든 `title`/`body`만 담는다. TTL은 12시간.

### 6.4 알림 API

| Method | Path | 계약 |
|---|---|---|
| GET | `/notifications?cursor=&limit=&unreadOnly=` | `createdAt DESC, id DESC`; `items`, `nextCursor`, `unreadCount` |
| GET | `/notifications/{notificationId}` | 사용자 소유 알림 상세 |
| PATCH | `/notifications/{notificationId}/read` | `readAt`을 최초 1회 설정; 반복 호출은 같은 결과 |
| GET | `/users/me/notification-preferences` | 로그인 사용자 설정 |
| PUT | `/users/me/notification-preferences` | 설정 전체 교체, 검증된 필드만 저장(`webPushEnabled` 포함 다섯 boolean 필수) |
| GET | `/push/vapid-public-key` | VAPID 공개키. 서버에 키가 없으면 `503 WEB_PUSH_UNAVAILABLE`(푸시 토글 숨김) |
| PUT | `/users/me/push-subscriptions` | `PushSubscription.toJSON()` 등록. 새 endpoint 201, 같은 endpoint 200(같은 `id`) |
| DELETE | `/users/me/push-subscriptions/{subscriptionId}` | 본인 구독 해제 204. 없거나 타인·이미 해제된 구독 404 |

Notification feed는 새 항목 삽입 중 page offset이 밀리는 것을 피하기 위해 opaque cursor 기반을 권장한다. `limit` 기본 20/최대 100. `read` 변경은 Idempotency-Key 없이도 멱등하다.

### 6.5 웹 푸시 delivery 재시도

`notification_deliveries`는 WEB_PUSH의 subscription별 전달 이력이며 상태는 `PENDING`, `SENT`, `RETRY_WAIT`, `FAILED_PERMANENT`, `SUBSCRIPTION_GONE`을 사용한다. 한 사용자가 여러 기기를 등록할 수 있으므로 unique 범위는 `(notification_id, push_subscription_id)`다.

- 재시도 대상: 일시 네트워크 오류, provider 5xx, rate limit(429). 최초 전송을 포함해 최대 5회(최대 4회 재시도), 기본 backoff 1분 → 5분 → 15분 → 1시간; provider `Retry-After`가 더 길면 이를 따른다. TTL(12시간)이 지나면 더 보내지 않고 `FAILED_PERMANENT`(`EXPIRED`)로 끝낸다.
- 구독이 만료/폐기된 404/410은 재시도하지 않고 delivery를 `SUBSCRIPTION_GONE`으로 기록한 뒤 해당 구독을 삭제한다. 그 밖의 4xx(400, 401/403 VAPID 오류, 413 등)는 영구 실패로 처리한다.
- `last_error_code`: `HTTP_{status}`, `NETWORK_ERROR`, `TIMEOUT`, `EXPIRED`, `PAYLOAD_TOO_LARGE`, `ENCRYPTION_FAILED`, `INTERNAL_ERROR`.
- 발송은 알림 insert 트랜잭션 커밋 뒤에 시작한다(롤백되면 보내지 않음). 커밋 직후 프로세스가 죽어 delivery를 만들지 못한 알림은 푸시가 빠질 수 있다(인앱 알림은 남음).
- 웹 푸시를 보내지 못해도 in-app notification과 report를 삭제/rollback하지 않는다. delivery 마지막 오류는 민감정보 없이 code로 기록한다.
- 하나의 notification/subscription 조합에는 unique 제약을 둬 Batch 재시작이 같은 기기로 푸시를 여러 번 enqueue하지 않게 한다. Web Push provider는 idempotency를 제공하지 않으므로 전달은 at-least-once다(발송 직후 기록 전에 죽으면 lease 2분 뒤 다시 보낼 수 있음). 서비스 워커는 `tag: notificationId`로 중복 표시를 합친다.

## 7. Idempotency-Key 적용·범위·보존 정책

### 7.1 필요한 API

Idempotency-Key는 `POST` 중 중복 요청이 새 리소스/외부 작업을 만들 수 있는 아래 API에 **필수**다.

| Operation scope (정규 scope) | API |
|---|---|
| `trip.create:user:{userId}` | `POST /trips` |
| `trip.place.add:trip:{tripId}` | `POST /trips/{tripId}/places` |
| `expense.create:trip:{tripId}` | `POST /trips/{tripId}/expenses` |
| `receipt.upload:trip:{tripId}` | `POST /trips/{tripId}/receipts` |
| `receipt.ocr.retry:trip:{tripId}:receipt:{receiptId}` | `POST /trips/{tripId}/receipts/{receiptId}/retry` |
| `receipt.confirm:trip:{tripId}:receipt:{receiptId}` | `POST /trips/{tripId}/receipts/{receiptId}/confirm` |

다음은 Idempotency-Key가 필수가 아니다.

- GET/HEAD/OPTIONS, 로그인·refresh/logout
- `PUT` 전체 대입, `PATCH` 명시적 값 대입, `DELETE` soft delete/이미 삭제된 리소스 제거
- 완료/재개처럼 현재 상태를 설정하는 반복 가능한 상태 전이
- 서버 내부 Spring Batch. 이들은 각각 DB unique/dedupe key와 Batch JobInstance를 사용한다.

### 7.2 키 및 scope 계약

- FE는 사용자가 한 번의 명시적 생성/확정/재시도 동작을 시작할 때 cryptographically random UUID v4를 1개 만든다. 같은 의도에 대해 재시도할 때 재생성하지 않는다.
- HTTP header는 `Idempotency-Key: <lowercase UUID v4>`; whitespace 제거 외 변환하지 않는다. 누락/형식 오류는 `400 IDEMPOTENCY_KEY_REQUIRED` 또는 `400 IDEMPOTENCY_KEY_INVALID`.
- Unique 범위는 `(authenticated_user_id, operation_scope, key_digest)`다. `operation_scope`는 HTTP method + 정규 operation name + URL의 trip/receipt 대상 ID를 포함한다. body의 userId는 scope 산정에 쓰지 않는다.
- 같은 사용자가 같은 UUID를 다른 endpoint/trip scope에 우연히 재사용해도 서로 다른 기록으로 충돌시키지 않지만, FE는 매 사용자 의도마다 새 UUID를 생성한다.
- 서버는 DB에서 key digest와 request fingerprint를 저장한다. fingerprint는 정규화한 method + canonical path/query + validated JSON body 또는 multipart 파일 SHA-256 + content metadata를 기준으로 계산한다. Authorization, cookie, trace ID, request time은 fingerprint에서 제외한다.
- request fingerprint는 가능하면 server-side HMAC-SHA-256으로 저장해 저엔트로피 memo/amount 원문을 단순 hash로 추측하지 못하게 한다. 원본 request body는 멱등성 저장소에 복제하지 않는다.

### 7.3 처리 상태와 동일/상이 요청

| 기존 기록 | 새 요청 | 동작 |
|---|---|---|
| 없음 | 새 key + 유효 요청 | key 예약 후 operation 실행 |
| `IN_PROGRESS` | 같은 scope/key/fingerprint | 중복 작업을 시작하지 않음. 비동기 operation은 같은 `202`/`Location`; 동기 작업은 짧게 대기 후에도 진행 중이면 `409 IDEMPOTENCY_IN_PROGRESS`, `Retry-After: 2` |
| 완료 결과 있음 | 같은 scope/key/fingerprint | 원래 HTTP status와 response envelope를 replay하고 `Idempotency-Replayed: true` 반환 |
| 어떤 상태든 기록 존재 | 같은 scope/key, 다른 fingerprint | `409 IDEMPOTENCY_KEY_REUSED`; 두 번째 body는 처리하지 않음 |
| terminal한 domain conflict | 같은 scope/key/fingerprint | 최초의 4xx/409를 replay; 사용자가 상태를 바꾼 뒤 새 의도를 시작할 때 새 key |
| 인증/구문/기본 DTO validation 실패, 작업 예약 전 | 같은 key 재요청 | side effect와 key 결과를 저장하지 않음. FE가 입력을 고치면 새 의도용 새 key를 만든다 |
| commit 여부가 불명확한 네트워크/5xx | 같은 scope/key/fingerprint | FE가 같은 key로 재시도하거나 status lookup; 새 key로 자동 재전송 금지 |

동기 DB operation에서는 도메인 변경과 idempotency 완료 결과를 같은 DB transaction으로 commit한다. 비동기 upload/OCR은 receipt row·idempotency operation·`202 Location`을 함께 기록하고 worker는 receipt state/attempt ID로 중복 실행을 차단한다. Object storage는 정규 operation scope+key digest로 staging key를 결정해 같은 업로드 요청의 재전송이 새 파일을 만들지 않게 한다.

### 7.4 서버 저장과 보존 기간

권장 `idempotency_operations` 필드:

`id`, `user_id`, `operation_scope`, `key_digest`, `request_fingerprint`, `state`, `response_status`, `response_envelope_encrypted`, `resource_type`, `resource_id`, `created_at`, `completed_at`, `response_expires_at`, `tombstone_expires_at`, `last_error_code`.

제약/정리 기준:

- Unique `(user_id, operation_scope, key_digest)`; `IN_PROGRESS` 중복은 row lock/unique insert 경합으로 serialize한다.
- 완료된 operation의 원 응답 replay 정보는 `completed_at + 90일`까지 보존한다. 저장이 필요한 response envelope는 at-rest 암호화하고, token/cookie, receipt bytes, 불필요한 개인정보는 넣지 않는다.
- 90일 뒤 response envelope를 제거하되, **결과 리소스가 존재하는 동안** key digest·fingerprint·상태·resource type/id만 tombstone으로 유지한다. 이후 같은 요청은 재실행하지 않고 `409 IDEMPOTENCY_RESULT_EXPIRED`와 resource reference를 반환한다.
- 연결 리소스가 삭제된 operation 또는 리소스가 없는 최종 실패는 `completed_at + 365일`까지 compact tombstone을 보존한 뒤 제거한다. 회원 탈퇴는 예외다. 그 사용자의 operation과 tombstone을 탈퇴와 함께 바로 지운다(결정 D38).
- key를 재사용하려고 서버 기록을 지우지 않는다. 보존 기간 후에도 클라이언트는 예전 키를 다시 쓰지 않고 새 사용자 의도에는 새 UUID를 만든다.
- Spring Batch/notification의 자연 dedupe key는 별도 제약으로 보존한다. 사용자 Idempotency-Key를 Batch 키로 재활용하지 않는다.

### 7.5 FE 재시도·키 수명

1. FE mutation 함수는 `Idempotency-Key`를 호출자가 전달할 수 있게 한다. 모든 요청에 interceptor가 자동으로 같은 key를 붙이지 않는다.
2. 사용자 클릭 직후 key를 만들고 pending command에 붙인다. 같은 요청 body·같은 파일 bytes에 한해서 transport retry는 동일 키를 사용한다.
3. 연결 단절, timeout, 502/503 등 결과가 불확실하면 1/2/4초 지수 backoff+jitter로 최대 5회 자동 재시도한다. 이후에는 pending 상태를 보존하고 수동 재시도/상태 확인을 제공한다. `Retry-After`가 있으면 우선 적용한다.
4. 401은 refresh 1회 완료 후 동일 key/body로 원 요청을 최대 한 번 재시도한다. 400/413/415는 자동 재시도하지 않고 입력을 수정한다. 같은 UUID에 수정된 body를 보내지 않는다.
5. `409 IDEMPOTENCY_IN_PROGRESS`는 `Retry-After` 뒤 같은 키로 status/replay를 조회한다. `409 IDEMPOTENCY_KEY_REUSED`는 자동 재시도를 중단하고 사용자/운영자 확인을 요청한다.
6. FE는 진행 중 operation의 UUID와 scope만 로그인 사용자별 pending metadata로 브라우저 저장소에 임시 보관할 수 있다. 토큰, 영수증 이미지, 전체 request body는 저장하지 않는다. 완료/최종 오류/명시적 취소/로그아웃 시 pending metadata를 지운다.
7. 브라우저 재시작 후에는 먼저 status lookup으로 결과를 확인한다. 기록이 없으면 사용자가 다시 입력/파일 선택 후 보관된 key로 제출 가능하다. 파일 bytes/body가 달라 fingerprint가 불일치하면 새 operation으로 간주해 임의 재제출하지 않고 오류를 안내한다.
8. pending key가 클라이언트에서 사라졌거나 90일 replay 기간이 지난 경우, FE는 자동으로 새 key를 만들어 재전송하지 않는다. 해당 trip의 원장/receipt 목록에서 결과를 확인한 뒤 사용자가 새 의도를 명시해야 한다.

### 7.6 상태 확인 API

결과가 불확실한 FE가 로그인 사용자 scope 안에서 확인할 수 있도록 제공한다.

```http
GET /api/v1/idempotency-operations/{key}?operationScope=expense.create:trip:12
Authorization: Bearer ...
```

`operationScope`는 허용 목록의 operation code와 path ID를 BE가 재검증한다. 응답:

```json
{
  "state": "SUCCEEDED",
  "resourceType": "expense",
  "resourceId": "301",
  "resourceLocation": "/api/v1/trips/12/expenses/301",
  "completedAt": "2026-12-16T05:32:00Z",
  "replayAvailableUntil": "2027-03-16T05:32:00Z"
}
```

- 결과 없음: `404 IDEMPOTENCY_OPERATION_NOT_FOUND`; 같은 key/body 재요청은 안전하다. 다른 사용자의 키나 본인 것이 아닌 사용자/여행 scope도 같은 404다.
- 아직 진행 중: `202`와 `Retry-After`.
- 완료: `200` 및 resource reference. FE는 `resourceLocation`을 GET해 최신 view를 표시한다.
- 원 응답 만료: `200` `state: RESULT_EXPIRED`와 resource reference; POST 재실행은 절대 하지 않는다.
- 최초 요청이 4xx로 끝난 경우: `200` `state: FAILED`, resource 필드는 null. 같은 key/body 재요청은 저장된 오류를 replay한다. 입력을 고쳐 다시 시도할 때는 새 key를 만든다.
- `replayAvailableUntil`은 같은 key/body POST로 원 응답을 replay할 수 있는 동안만 값이 있고, 그 밖에는 null이다. 응답 필드는 값이 없어도 생략하지 않고 null로 보낸다.
- 키 형식 오류 `400 IDEMPOTENCY_KEY_INVALID`, `operationScope` 누락·허용 목록 밖 `400 VALIDATION_ERROR`.
- API는 같은 사용자 소유 key만 조회하게 하고 key 조회를 rate limit 한다. key 자체는 권한 증명이 아니다.
- Rate limit: 인증 사용자당 고정 창 **1분 60회**(서버 설정 `ssafy.idempotency.lookup-max-requests`, `ssafy.idempotency.lookup-window`). 키 검사에 도달한 조회는 결과(200/202/400 `IDEMPOTENCY_KEY_INVALID`/404)와 관계없이 모두 세고, 거부된 429는 세지 않는다. 초과하면 `429 RATE_LIMITED`와 `Retry-After`(창이 끝날 때까지 초, 최소 1)를 반환한다. 카운터는 DB에 있어 인스턴스가 여러 개여도 공유된다. FE의 `202` 재조회 간격(`Retry-After: 2`, 분당 30회)은 한도 안에 들어간다. FE는 429면 `Retry-After` 뒤 재조회하고 새 키로 POST를 다시 보내지 않는다.

## 8. 주요 오류 코드 계약

| code | HTTP | FE 동작 |
|---|---:|---|
| `VALIDATION_ERROR` | 400 | 해당 필드 오류 표시; 제출 전 수정 |
| `IDEMPOTENCY_KEY_REQUIRED` / `IDEMPOTENCY_KEY_INVALID` | 400 | 구현 오류로 기록, 키를 생성한 뒤 사용자가 재시도 |
| `IDEMPOTENCY_IN_PROGRESS` | 409 | 같은 key로 대기 후 조회/재시도 |
| `IDEMPOTENCY_KEY_REUSED` | 409 | 자동 재시도 중단, 입력/기존 operation 확인 |
| `IDEMPOTENCY_RESULT_EXPIRED` | 409 | 반환된 기존 리소스를 GET, 절대 POST 재실행 안 함 |
| `UNAUTHORIZED` | 401 | refresh 1회 후 원 요청 1회 재시도, 실패 시 로그인 화면 |
| `CSRF_VALIDATION_FAILED` | 403 | 로그인 만료와 구분, Origin/`X-Refresh-Request` 설정 점검 |
| `RESOURCE_NOT_FOUND` | 404 | 목록으로 이동 또는 없음 안내 (타 사용자 리소스 포함) |
| `INVALID_PAGE` | 400 | 구현 오류로 기록, 기본값으로 재요청 |
| `PRECONDITION_REQUIRED` | 428 | 구현 오류로 기록, `If-Match`를 붙여 재요청 |
| `VERSION_CONFLICT` | 412 | 최신 리소스 GET 후 변경 비교 |
| `TRIP_COMPLETED` | 409 | 완료 여행 편집 차단 사유 표시, 재개 안내 |
| `TRIP_DATES_CONFLICT_WITH_VISITS` | 409 | 새 기간 밖 방문일을 가진 장소 안내, 방문일 정리 후 재시도 |
| `TRIP_NOT_STARTED` | 409 | 시작 전 여행은 완료할 수 없음 안내 |
| `EXPENSE_DATE_IN_FUTURE` | 400 | 날짜 필드 오류 표시 |
| `INVALID_TRIP_PLACE` | 400 | 장소 목록 새로고침 후 다시 선택 |
| `RECEIPT_NOT_RETRYABLE` | 409 | receipt status를 다시 GET |
| `IMAGE_DIMENSIONS_TOO_LARGE` | 413 | 사진의 화소 수 초과(파일 용량과 무관). 해상도를 줄이거나 다른 사진을 고르도록 안내, 자동 재시도 금지 |
| `FILE_TOO_LARGE` / `UNSUPPORTED_MEDIA_TYPE` / `INVALID_IMAGE` | 413/415/400 | 파일 다시 선택 안내, 자동 재시도 금지 |
| `RECEIPT_NOT_READY` | 409 | receipt status를 다시 GET |
| `RECEIPT_ALREADY_CONFIRMED` | 409 | Problem 확장 필드 `expenseId`로 기존 소비 조회, 두 번째 expense 생성 금지 |
| `RECEIPT_IMAGE_EXPIRED` | 410 | 이미지 재요청 대신 OCR/expense 요약 표시 |
| `POSSIBLE_DUPLICATE` | 200/field warning | 경고 표시, 사용자 선택 없이 삭제/차단 금지 |
| `RATE_LIMITED` | 429 | `Retry-After`에 따라 재시도 |
| `WEB_PUSH_UNAVAILABLE` | 503 | 서버에 VAPID 키가 없음. 웹 푸시 토글을 숨기고 인앱 알림만 사용 |

`IDEMPOTENCY_RESULT_EXPIRED`는 최초 POST가 처리되지 않았다는 뜻이 아니다. 서버에 과거 결과가 있고 재실행을 막았다는 뜻이다.

## 9. FE/BE 인수 테스트 계약

1. 같은 expense body/key로 동시에 두 요청을 보내도 expense 한 건과 같은 결과만 반환한다.
2. 같은 key를 사용해 amount 또는 category를 바꾸면 `409 IDEMPOTENCY_KEY_REUSED`, 두 번째 expense는 없다.
3. 동일 사용자의 key라도 다른 trip/operation scope는 독립이다. 다른 사용자는 동일 key 문자열을 사용해도 서로의 결과를 읽지 못한다.
4. receipt upload 재시도는 동일 bytes/fingerprint에서 receipt 한 건만 만든다. 같은 파일을 새 key로 올린 경우 duplicate candidate만 표시한다.
5. receipt confirm 동시 요청/응답 유실/재시도에서도 한 receipt에 expense가 최대 한 건이다. receipt와 expense는 동일 trip이며 선택한 tripPlace도 동일 trip에 속한다.
6. expense soft delete 이후 집계에서 빠지지만 receipt FK는 유지되고 receipt를 통해 소비 증빙 이력을 알 수 있다.
7. daily report Batch 재시작은 같은 notification dedupe key에서 중복 알림을 만들지 않는다. 80%/100% 알림은 예산 version마다 한 번, daily target 알림은 trip/day마다 한 번이다.
8. 웹 푸시 provider failure는 in-app notification/report를 되돌리지 않는다. 404/410 구독은 비활성화되고 재시도하지 않는다.
9. FE는 API ID가 JSON string인 경우를 테스트하고, `tripPlaceId`와 `attractionId`를 혼동하지 않는다.
10. 만료된 idempotency 응답/영수증 이미지의 재요청은 정의된 `RESULT_EXPIRED`/`410`을 반환하고 새 소비·파일·알림을 만들지 않는다.

## 10. 구현 시 열어둘 결정

다음은 구현 전에 제품/보안 담당자가 확인하고 OpenAPI/설정에 확정값을 반영한다. 기본안은 위 계약이다.

- 배포 도메인/프론트 방식에서 HttpOnly refresh cookie와 CSRF 방어가 가능한지
- OTP/email 계정 복구 (계정 삭제 때는 idempotency tombstone과 receipt metadata를 보존하지 않고 지운다: 결정 D38)
- OCR 비용, 보안 계약, 비-KRW 영수증 환산 UX (공급자는 Azure로 확정, 결정 D24. 운영 전 개인정보 처리방침에 Microsoft 처리 위탁과 최대 24시간 보관을 반영)
- 웹 푸시 제공자, 지원 브라우저와 provider retry 보장
- 90일 full replay/365일 tombstone을 넘어서는 법무·회계 보존 요구
- 알림 timeZone 변경 허용 여부(초기 기본 Asia/Seoul)
