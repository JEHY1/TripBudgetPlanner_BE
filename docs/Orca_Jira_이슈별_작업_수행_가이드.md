# Orca Jira 이슈별 작업 수행 가이드

- 작성일: 2026-12-16
- 대상 프로젝트: [TripBudgetPlanner (TRIP) Jira](https://poiuy015201.atlassian.net/jira/software/projects/TRIP/boards/34/backlog)
- 기준 문서: [Orca에서 Jira 작업 수행 가이드라인](<./Orca에서 Jira 작업 수행 가이드라인.md>), [요구사항 명세서](<./요구사항_명세서.md>)
- 목적: Jira Epic 자체를 구현 단위로 삼지 않고, 연결된 Story를 Orca workspace에서 실제 개발·검증·리뷰하는 절차를 정의한다.

## 1. 먼저 알아둘 프로젝트 현황

- Jira에는 Epic 7개와 Story 17개가 등록되어 있다. 현재 이슈는 작업 전 상태이며 Sprint에 넣지 않았다. 제품 소유자/팀이 우선순위와 Sprint를 결정한다.
- 프론트엔드는 Vue 3, TypeScript, Pinia, Vue Router다. 현재 여러 화면의 데이터가 mock 및 `localStorage` 기반이다.
- 백엔드는 Java 21, Spring Boot, Maven, MySQL, Flyway다. 기존 V1 migration은 배포 DB에서 이미 사용됐을 수 있으므로 수정하지 말고 새 migration으로 확장한다.
- 현재 프론트 `package.json`에는 `build`, `type-check`, `dev`, `preview`가 있고 `lint`·`test` 스크립트는 없다. 없는 스크립트를 실행했다고 보고하지 않는다. 테스트가 필요한 변경은 저장소 패턴을 먼저 확인하고 필요한 테스트를 추가한다.
- 백엔드 `pom.xml`에서 Spring Security/JJWT 의존성은 주석 처리되어 있고 Spring Batch 의존성도 아직 확인되지 않았다. 먼저 호환 버전과 설정을 검증한다.
- 실제 비밀값이 담긴 `.env`, 관광 API/OCR 키, 실제 영수증 이미지를 프롬프트·커밋·PR에 포함하지 않는다. worktree 환경은 승인된 비밀 저장 방식으로 구성한다.

## 2. 이슈별 저장소와 선행 관계

| Jira | 작업 | 저장소 | 먼저 끝낼 일 |
|---|---|---|---|
| [TRIP-8](https://poiuy015201.atlassian.net/browse/TRIP-8) | 회원가입·로그인·JWT 발급 | FE + BE | TRIP-24의 인증/스키마 기준 |
| [TRIP-9](https://poiuy015201.atlassian.net/browse/TRIP-9) | 인증 가드·사용자 데이터 격리 | FE + BE | TRIP-8 |
| [TRIP-10](https://poiuy015201.atlassian.net/browse/TRIP-10) | 여행 CRUD·여행 장소 저장 | FE + BE | TRIP-24, 인증 경계 합의 |
| [TRIP-11](https://poiuy015201.atlassian.net/browse/TRIP-11) | 예산·배분·초기 스냅샷 | FE + BE | TRIP-10, 기준 데이터/API 합의 |
| [TRIP-12](https://poiuy015201.atlassian.net/browse/TRIP-12) | 수기 소비 CRUD | FE + BE | TRIP-10, TRIP-24 |
| [TRIP-13](https://poiuy015201.atlassian.net/browse/TRIP-13) | 소비 검색·필터·요약 연결 | FE + BE | TRIP-12 |
| [TRIP-14](https://poiuy015201.atlassian.net/browse/TRIP-14) | TourAPI 매핑·탐색 API | 주로 BE, FE 연동 | TRIP-24 |
| [TRIP-15](https://poiuy015201.atlassian.net/browse/TRIP-15) | 매일 02:00 관광정보 Batch | BE | TRIP-14 |
| [TRIP-16](https://poiuy015201.atlassian.net/browse/TRIP-16) | 동기화 실패 복구·관측 | BE | TRIP-15 |
| [TRIP-17](https://poiuy015201.atlassian.net/browse/TRIP-17) | 소비 리포트 집계 API | FE + BE | TRIP-11, TRIP-12 |
| [TRIP-18](https://poiuy015201.atlassian.net/browse/TRIP-18) | 매일 23:00 리포트 Batch | BE | TRIP-17 |
| [TRIP-19](https://poiuy015201.atlassian.net/browse/TRIP-19) | 인앱 알림·설정 | FE + BE | TRIP-18의 데이터/알림 규칙 합의 |
| [TRIP-20](https://poiuy015201.atlassian.net/browse/TRIP-20) | 영수증 촬영·업로드 | FE + BE | TRIP-24의 저장소/보안 기준 |
| [TRIP-21](https://poiuy015201.atlassian.net/browse/TRIP-21) | OCR 검토·소비 확정 | FE + BE | TRIP-12, TRIP-20, OCR 업체 결정(Azure로 확정, 결정 D24) |
| [TRIP-22](https://poiuy015201.atlassian.net/browse/TRIP-22) | 중복 후보·이미지 정리 | BE | TRIP-20, TRIP-21 |
| [TRIP-23](https://poiuy015201.atlassian.net/browse/TRIP-23) | 기존 프론트 화면의 API 전환 | FE 중심, BE API 의존 | TRIP-8~14 중 필요한 계약/API |
| [TRIP-24](https://poiuy015201.atlassian.net/browse/TRIP-24) | 스키마·API 문서·운영 기반 | FE + BE, 주로 BE | 우선 착수 |

선행 관계는 구현 순서 제안이며 Jira의 issue link로 설정되었다는 뜻은 아니다. Orca에서 착수 전 Jira에 이미 `blocks/is blocked by` 관계가 있는지 확인한다. 없고 팀에서 관계 추적을 원하면 사용자 승인 후 Jira에 추가한다.

## 3. 전체 진행 순서

### 단계 A — 기반과 계약

1. **TRIP-24**에서 DB migration 정책, 공통 오류 형식, API 계약(OpenAPI), 인증·업로드·로그 정책을 정한다.
2. 공용 API/DB 변경은 백엔드 workspace에서 먼저 계약 초안을 만들고, 사람이 Jira/PR에서 검토한다.
3. API 계약이 승인되기 전에는 FE/BE를 병렬로 구현하지 않는다. 합의된 요청/응답 DTO와 오류 형태를 이슈 설명 또는 OpenAPI에 기록한다.

### 단계 B — 계정과 핵심 도메인

1. **TRIP-8 → TRIP-9** 순서로 인증, 세션, 보호 라우트와 사용자 소유권을 구현한다.
2. **TRIP-10 → TRIP-11**로 여행과 예산 모델을 연결한다.
3. **TRIP-12 → TRIP-13**으로 소비 등록과 내역 조회를 연결한다.
4. 관광정보는 **TRIP-14 → TRIP-15 → TRIP-16** 순서로 구현한다. TRIP-14의 검색 API/데이터 매핑이 고정되기 전 스케줄러를 만들지 않는다.

### 단계 C — 리포트와 영수증

1. **TRIP-17**에서 숫자 계산을 단위/API 테스트로 고정한 다음 같은 집계 규칙을 **TRIP-18**의 23:00 스냅샷에 재사용한다.
2. **TRIP-19** 알림은 리포트 snapshot과 같은 멱등 키/임계값 정책을 사용한다.
3. 영수증은 **TRIP-20 → TRIP-21 → TRIP-22** 순서로 진행한다. OCR 제공자는 Azure로 확정됐다(결정 D24). 비용·개인정보 처리 방식은 운영 전에 승인을 받는다. 미승인 외부 OCR 서비스로 실제 이미지/개인정보를 보내지 않는다.

### 단계 D — 기존 화면 전환과 릴리스

- 기능별 Story에서 화면/API 연동을 완료한 뒤 **TRIP-23**에서 공통 API client, 인증 상태, mock/localStorage 제거, 전체 화면 회귀를 마무리한다.
- PR이 열렸다고 완료 처리하지 않는다. CI/테스트, 사람의 diff 승인, merge, Jira 댓글 및 상태 변경 순으로 마무리한다.

한 번에 진행하는 작업은 2~3개 이하로 제한한다. 동시 작업은 서로 다른 파일/계약에 걸쳐 있어야 한다. 같은 migration, OpenAPI 파일, 핵심 store를 여러 workspace가 동시에 수정하지 않는다.

## 4. 각 Story에서 실제로 수행할 일

모든 이슈는 기준 문서의 일반 절차(계획 승인 → 구현 → 검증 → 사람 리뷰 → PR → merge → Jira 완료)를 따른다. 아래의 파일 경로는 작업 시작 전에 실제 workspace에서 다시 확인하고, 기존 구조와 다른 경우 에이전트가 임의로 디렉터리를 만들지 않도록 한다.

### TRIP-8 — 회원가입·로그인·JWT 발급

**저장소:** 백엔드 필수, 프론트엔드 필수.

1. BE: 기존 `users` 스키마와 현재 설정을 확인하고, 주석 처리된 Spring Security/JJWT 의존성의 Spring Boot 호환성을 먼저 검증한다.
2. BE: 비밀번호 해시, 로그인/회원가입 DTO 검증, access JWT 발급·서명·만료 검증, refresh token 해시 저장·회전·로그아웃 폐기를 구현한다. 토큰 원문은 로그·DB에 남기지 않는다.
3. BE: `/auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout`, `/users/me` 계약을 정하고 명세에 반영한다. refresh token은 보안 검토된 HttpOnly 쿠키 방식을 기본으로 한다.
4. FE: 로그인/가입 폼, validation, pending/error 상태를 구현하고 토큰 저장 위치와 갱신 인터셉터는 승인된 정책에 맞춘다.
5. 확인: 중복 ID, 오입력, 만료·위조 토큰, refresh 재사용/로그아웃 후 갱신 거부, 비밀번호·토큰 로그 노출 여부를 테스트한다.

### TRIP-9 — 인증 가드·사용자 데이터 격리

**저장소:** 백엔드와 프론트엔드.

1. BE에서 모든 보호 API에 현재 로그인 사용자 기준 소유권 검사를 적용한다. 요청의 `userId` 값은 권한 판정에 사용하지 않는다.
2. 로그인 실패 rate limit과 계정 존재 여부 비노출 정책을 적용하고, 401/403/404 응답 차이를 보안 정책에 맞춘다.
3. FE에서 보호 라우트, 세션 만료·refresh 실패 처리, 로그아웃 시 Pinia/메모리/임시 업로드 상태 제거를 구현한다.
4. 두 사용자 fixture를 만들어 A가 B의 trip/expense/receipt ID를 알아도 조회·수정할 수 없는 테스트를 작성한다.
5. 확인: 브라우저 새로고침, 세션 만료, 로그아웃 후 뒤로 가기에서도 이전 사용자 데이터가 보이지 않아야 한다.

### TRIP-10 — 여행 CRUD·여행 장소 저장

**저장소:** 백엔드와 프론트엔드.

1. BE에서 여행 생성·목록·상세·수정·완료·재개 API를 만들고 날짜, 빈 이름, 예산 입력을 검증한다.
2. 장소 추가/제거/방문일 API를 구현한다. 여행 장소에는 관광지 이름·주소·이미지를 저장 당시 스냅샷으로 남긴다. 기존 소비 참조가 있으면 장소를 물리 삭제하지 않는다.
3. FE에서 `/trips/new`, 여행 전환 시트, 저장 장소·방문 완료 표시를 API에 연결한다. 성공 응답을 받기 전에 완료 화면으로 이동하지 않는다.
4. 확인: 같은 관광지는 한 여행에 한 번만 저장, 다른 여행에서는 저장 가능, 여행 전환 후 데이터가 섞이지 않는지 확인한다.
5. 완료 여행은 조회 가능하되 재개 전 변경이 거부되는지 통합 테스트한다.

### TRIP-11 — 예산·배분·초기 스냅샷

**저장소:** 백엔드와 프론트엔드.

1. 착수 전에 “최초 예산”과 “현재 예산”의 고정 시점을 Jira 이슈 기준과 다시 대조한다. 현재 기준은 최초 입력값을 보존하고 이후 변경은 현재 값만 갱신하는 것이다.
2. BE에서 장소별·공통 비용 배분의 현재값/최초값, 최초 계획 freeze 시점, version/동시성 제어를 구현한다. 이미 사용된 V1은 수정하지 않고 새 migration으로 확장한다.
3. FE에서 예산 화면에 현재 예산, 최초 예산, 배정합, 초과/미배정, 장소별 소비 대비 잔액을 표시한다.
4. 확인: 전체 예산과 배정합이 다를 때 저장 가능, 예산 미정·0원, 수정 충돌, 초기값 불변을 테스트한다.

### TRIP-12 — 수기 소비 CRUD

**저장소:** 백엔드와 프론트엔드.

1. BE에서 양수 금액, 정해진 소비 category, 날짜, 같은 여행에 속한 장소인지 검증한다. 소유권 확인과 DB transaction을 적용한다.
2. 소비 생성/수정/삭제에 idempotency 처리를 적용해 중복 제출로 행이 늘지 않게 한다.
3. FE에서 현재 금액 키패드와 소비 대상·유형·날짜·메모 흐름을 유지하면서 API 저장/수정/삭제를 연결한다.
4. 날짜는 미래 값을 거부하고 여행 기간 밖 값은 허용하되 `기간 외`로 표현한다.
5. 확인: 생성·수정·삭제 후 홈 합계와 예산 요약이 일치하며 타 사용자의 여행 장소를 연결할 수 없어야 한다.

### TRIP-13 — 소비 내역 검색·필터·요약 연결

**저장소:** 백엔드와 프론트엔드.

1. BE에서 날짜 범위, category, 장소/메모 키워드, 정렬, 페이지네이션을 구현한다. 최대 page size를 제한한다.
2. FE의 내역 화면에 서버 검색·필터와 날짜별 합계를 연결하고 loading/empty/error/retry 상태를 추가한다.
3. 기존 `useExpenseRows`와 `useBudgetSummary`가 서버 응답을 기반으로 하도록 단계적으로 전환한다.
4. 확인: 유형별·날짜별 합계가 소비 원장 합계와 같고, 기간 외 기록은 기간 외 그룹에만 표시되며 전체 소비에는 포함된다.

### TRIP-14 — TourAPI 카탈로그 매핑·탐색 API

**저장소:** 백엔드 필수, 프론트 탐색 화면 연동.

1. 제공된 한국관광공사 매뉴얼과 실제 승인된 응답 샘플을 기준으로 `contentid`, 지역 코드, 유형 코드, 이름·소개·주소·이미지·수정일 매핑표를 만든다.
2. BE에서 외부 API client를 만들고 API 키는 서버 환경변수로만 읽는다. 외부 DTO를 내부 `attractions`, `regions`, `place_types` 모델로 변환한다.
3. 외부 콘텐츠 ID로 upsert하고 삭제/비공개는 inactive 처리한다. 이미 여행에 담긴 장소 스냅샷은 유지한다.
4. 지역·유형·키워드·페이지네이션 탐색 및 상세 API를 만든다. 외부 필드가 없으면 null/미제공으로 표현한다.
5. FE에서 가상 `ATTRACTIONS`/고정 `REGIONS`를 실제 API 결과로 교체한다.
6. 확인: API 장애 때 마지막 성공 카탈로그가 검색되는지, 키가 bundle/network log에 노출되지 않는지 확인한다.

### TRIP-15 — 02:00 관광정보 Spring Batch

**저장소:** 백엔드.

1. `TRIP-14`의 매핑/upsert 서비스를 재사용한다. Batch processor 안에서 별도의 데이터 변환 규칙을 복제하지 않는다.
2. 현재 의존성에 Spring Batch가 없으므로 compatible starter, JobRepository schema 소유자(Flyway 또는 Batch initializer 단 하나)를 정하고 승인받는다.
3. 최초 전체 수집과 수정일 기반 증분 수집을 분리한다. 매뉴얼의 KorService2 sync endpoint·파라미터를 확인한 뒤, scope와 cursor 기준을 문서화한다.
4. 매일 02:00 `Asia/Seoul` 스케줄, 페이지 reader, chunk writer, Job/Step 실행 상태와 마지막 성공 시각을 구현한다.
5. 확인: 기본 OS/JVM timezone을 바꾼 테스트, page boundary, restart, 중복 실행, 대량 chunk 처리를 테스트한다. 실 운영 키 없이 stub/mock으로 테스트한다.

### TRIP-16 — 관광 동기화 실패 복구·관측

**저장소:** 백엔드.

1. 네트워크 timeout/429/5xx만 제한 재시도와 backoff 대상으로 하고, 인증/입력 오류는 무한 재시도하지 않는다.
2. 실패한 scope, 처리/skip 수, 외부 응답 상태, 마지막 성공 시각, Job execution ID를 로그·메트릭에 남긴다. 키와 전체 응답 개인정보는 기록하지 않는다.
3. 수동 재실행 endpoint/명령은 운영자 전용으로 두고, 동일 scope 동시 실행을 막는다.
4. 확인: 부분 실패를 성공으로 보고하지 않고, 재시작 후 중복 카탈로그 row가 없으며 관리자가 실패 범위를 찾을 수 있어야 한다.

### TRIP-17 — 여행 소비 리포트 집계 API

**저장소:** 백엔드와 프론트엔드.

1. BE에서 당일/누적/유형·장소·일자별 소비, 현재·최초 예산, 잔액, 소진율, 권장 일 소비액을 단일 기준 로직으로 계산한다.
2. 예산 null/0은 0%로 위장하지 않는다. 남은 일수 0, 완료 여행, 기간 외 소비, 무소비 상황을 각각 정의한다.
3. FE의 report charts를 API 집계 결과에 연결하고 기존 중간 점검/결산 UI를 유지한다.
4. 확인: 유형별·장소별·일자별 차트 합계, 총액, 소비 원장 값이 일치한다. 초기 예산 비교는 현 예산 수정 후에도 변하지 않는다.

### TRIP-18 — 23:00 일일 소비 리포트 Batch

**저장소:** 백엔드.

1. TRIP-17의 계산 로직을 재사용하고 23:00 `Asia/Seoul` 기준 오늘 날짜를 명시적으로 전달한다.
2. 대상은 시작일 ≤ 오늘 ≤ 종료일인 ongoing 여행으로 제한한다. 종료일/여행 완료 상태 정책을 다시 확인한다.
3. 여행·기준일별 report snapshot을 저장하고 재실행을 지원한다. 동일 날짜 재실행은 중복 report를 만들지 않는다.
4. 늦게 입력된 소비와 스냅샷 기준 시각을 분리해 저장한다. “그날 발송된 리포트”를 조용히 덮어쓰지 않는다.
5. 확인: 특정 기준일을 주입한 테스트, DST/서버 시간대 독립성, 무소비·예산 미정·마지막 여행일·완료 여행을 테스트한다.

### TRIP-19 — 인앱 알림·설정

**저장소:** 백엔드와 프론트엔드.

1. BE에서 사용자별 알림 설정, 인앱 알림 목록/읽음 처리와 중복 방지 키를 구현한다.
2. 기본 조건(누적 예산 80% 도달, 100% 초과, 당일 권장액 초과)을 숫자로 정의하고 지출 저장 직후 판정하며(결정 D37) 한 번의 임계 구간 진입만 알린다. 재진입 시 재알림 기본값은 비활성이다.
3. FE에서 알림함, 읽음 처리, 임계 알림 설정과 빈/실패 상태를 추가한다.
4. 웹 푸시는 MVP 필수로 간주하지 않는다. 권한 요청, 서비스 워커, 구독 저장/폐기, 공급자 결정이 승인된 후에만 별도 범위로 구현한다.
5. 확인: 같은 report 재실행으로 동일 알림이 중복 생성/발송되지 않고, 푸시 실패가 인앱 저장을 취소하지 않는다.

### TRIP-20 — 영수증 촬영·업로드

**저장소:** 프론트엔드와 백엔드.

1. FE에서 소비 기록의 영수증 진입, 카메라 촬영/사진 선택, 권한 거부 시 수기 입력 복귀를 구현한다.
2. BE에서 JPEG/PNG/WebP, 10MB 제한, 실제 파일 시그니처·디코딩 검증, 사용자/여행 소유권 검사를 한다. HEIC 변환/거부 UX도 구현한다.
3. 영수증 원본은 private object storage에 두고 DB에는 공개 URL이 아닌 storage key와 처리 상태만 저장한다.
4. OCR 없이도 업로드/취소/실패/재시도 상태를 확인할 수 있게 한다.
5. 확인: 파일 크기·유형 경계값, 권한 없는 영수증 접근, 취소 후 임시 파일 정리, 비밀값/영수증 본문 로그 미포함을 검증한다.

### TRIP-21 — OCR 검토·소비 확정

**저장소:** 프론트엔드와 백엔드.

1. OCR 업체는 Azure AI Document Intelligence로 확정됐다(결정 D24). 비용/개인정보 정책은 제품 소유자가 승인한다. 미승인 상태에서는 provider interface와 테스트 stub만 만들고 외부 전송을 하지 않는다.
2. BE에서 비동기 OCR 상태, 상호명·날짜·총액·통화·가능 항목과 confidence를 정규화한다.
3. FE에서 OCR 값을 보여주고 사용자가 수정·분류·여행 대상 선택 후 확정하도록 한다. OCR 결과만으로 소비를 자동 생성하지 않는다.
4. BE에서 expense 생성과 receipt CONFIRMED 상태 변경을 하나의 transaction/idempotent operation으로 처리한다.
5. 확인: OCR timeout/failure/retry, 잘못된 금액/날짜 수정, 확정 버튼 중복 제출, OCR만 읽고 이탈하는 경우 소비가 생성되지 않아야 한다.

### TRIP-22 — 중복 후보·이미지 만료 정리

**저장소:** 백엔드 중심, 필요한 안내는 FE.

1. 이미지 해시와 여행·날짜·금액으로 중복 후보를 표시하되 자동 삭제/차단하지 않는다.
2. 확정 후 기본 30일, 미확정 실패 후 7일 이내의 이미지 만료 정책을 구현한다. OCR 확정 데이터와 이미지 파일 수명은 분리한다.
3. 정리 Job은 삭제 성공/실패를 기록하고 재시도한다. DB 참조만 남은 파일과 고아 객체를 점검한다.
4. 확인: 기한 경계, 삭제 실패, 이미 제거된 파일 재시도, 타 사용자 key 접근 거부를 테스트한다.

### TRIP-23 — 기존 프론트 화면 API 전환

**저장소:** 프론트엔드 중심.

1. 공통 typed API client와 인증/오류 처리 계층을 만든다. 도메인 화면이 fetch 세부사항을 중복 구현하지 않게 한다.
2. 홈·탐색·내역·리포트·예산·소비 기록·여행 생성·여행 전환을 순서대로 서버 데이터에 연결한다.
3. 운영 모드에서 `tripStore` seed/localStorage와 관광지 mocks를 제거한다. 데모 모드는 별도 개발 설정으로 격리한다.
4. 각 화면에 loading/empty/error/retry 상태를 넣는다. 저장 성공 응답 전에 성공 완료 화면을 띄우지 않는다.
5. 확인: 브라우저 재시작 및 다른 기기에서 같은 사용자 데이터가 보이고 로그아웃 후 이전 계정 데이터가 메모리에 남지 않는다.
6. 이 이슈가 기존 기능별 Story의 FE 작업과 중복되면 이미 완료된 내용을 다시 구현하지 말고, 남은 전역 전환/회귀 검증만 수행한다.

### TRIP-24 — 스키마·API 문서·운영 기반

**저장소:** 백엔드 중심, FE API client 계약 지원.

1. 기존 V1과 JPA entity/config를 읽고 새 schema 요구사항과 차이를 목록화한다. 배포 여부를 확인하기 전 V1 SQL을 편집하지 않는다.
2. 새 migration으로 필요한 refresh session, receipt, notification, idempotency 등의 데이터 모델을 추가한다. migration 적용/롤백·백업 계획을 PR에 적는다.
3. Spring Security/JJWT/Spring Batch 의존성, Spring Batch metadata table 초기화 주체, JPA validate, OpenAPI 오류 형식을 확정한다.
4. secret 환경변수, 로그 마스킹, CORS/TLS, 업로드 private storage, 요청 추적 ID와 Batch/OCR 메트릭을 구성한다.
5. FE/BE가 합의한 API 계약을 `docs/openapi.yaml` 또는 프로젝트가 정한 OpenAPI 위치에 기록한다. 현재 파일이 없으면 먼저 경로·형식 합의를 받는다.
6. 확인: 빈 DB migration + JPA validate, 핵심 API 테스트, 비밀값 검색, backup/restore 또는 복구 절차 점검을 수행한다.
7. 이슈 범위가 너무 커서 한 Story 안에서 검증할 수 없으면 무단으로 별도 Epic을 만들지 말고 담당자와 하위 Story 분리 여부를 합의한다.

## 5. 각 이슈에 사용할 Orca 진행 절차

1. Orca의 Tasks에서 정확한 Jira Story를 고른다. Epic만 열렸으면 상위 Epic의 Story를 선택한다.
2. Start workspace에서 올바른 저장소를 고른다. 이미 해당 이슈 workspace가 있으면 재사용한다. FE+BE 이슈는 저장소별 workspace/브랜치를 별도로 만들고 같은 Jira key로 연결한다.
3. 브랜치 이름에 `TRIP-<번호>`를 포함한다. 실 `.env`를 복사하거나 비밀값을 채팅에 붙이지 않는다.
4. 에이전트에게 계획만 요청한다. 수정 파일, API/DB 변경, 테스트, 범위 제외, 불명확한 사항을 Jira acceptance criteria와 대조한다.
5. 사람이 계획/API 계약을 승인한 다음 구현한다. 계획과 달라지거나 요구사항에 모순이 있으면 임의 판단 대신 Jira 댓글/질문으로 중지·보고한다.
6. 테스트·빌드 결과를 실제 실행 로그로 확인한다. 실패가 환경 문제인지 코드 문제인지 분리해 Jira에 기록한다.
7. Orca diff에서 파일별 변경을 직접 검토한다. migration, 인증, 사용자 소유권, 이미지 접근, 외부 API 키, 예외/실패 처리 변경을 특히 확인한다.
8. PR 제목에 Jira 키를 넣고, 내용에 이슈·구현 요약·실제 테스트 결과·API/DB 변경·배포 주의점을 적는다. 두 저장소 작업이면 두 PR을 서로 연결한다.
9. 에이전트에게 Jira 상태를 직접 Done으로 바꾸거나 merge하지 말라고 지시한다. 사람의 리뷰/CI/merge 확인 후 PR 링크와 결과를 기록하고 팀 workflow대로 상태를 변경한다.

## 6. 프로젝트에서 확인할 검증 명령

명령은 저장소 루트에서 실행하고, workspace에 실제로 존재하는 스크립트/Java 버전을 확인한다.

### 프론트엔드 (`TripBudgetPlanner_FE`)

```powershell
npm run type-check
npm run build
```

현재 `package.json`에 `lint`/`test` 스크립트는 없다. 추가된 도구가 없는 상태에서 그 명령을 실행했다고 보고하지 않는다. 로컬 시각 확인은 프로젝트가 제공하는 dev server와 Orca 브라우저를 사용한다.

### 백엔드 (`TripBudgetPlanner_BE`)

```powershell
.\mvnw.cmd verify
```

Orca workspace가 Linux/WSL 터미널이면 저장소 wrapper를 확인한 뒤 `./mvnw verify`를 사용한다. 프로젝트 Java 21 기준과 MySQL/Testcontainers 필요 여부를 확인한다. DB/외부 TourAPI/OCR 키가 없는 CI 환경에서는 mock/stub 테스트를 실행하고, 운영 키를 요구하는 테스트를 임의로 호출하지 않는다.

## 7. 에이전트에게 넣을 요청 예시

### 계획만 요청

```text
TRIP-15 요구사항과 이 문서의 TRIP-15 절차를 먼저 읽어줘.
지금은 코드를 수정하지 말고, 완료 조건별 구현 계획·수정 파일·DB/API 변경·테스트·불명확한 점만 제시해줘.
실제 TourAPI 키나 외부 서비스 호출 없이 검증 가능한 방법을 포함해줘.
```

### 승인 후 구현

```text
승인한 계획과 TRIP-15 acceptance criteria만 구현해줘.
범위 밖 변경, V1 migration 수정, 운영 키 사용은 하지 마.
계획과 달라지거나 키/정책 결정이 필요하면 멈추고 Jira 댓글 초안을 보여줘.
테스트는 실제 실행하고 결과를 정리하되, Jira 상태 변경·merge는 하지 마.
```

### 완료 보고 초안

```text
변경 요약, 수정 파일, 실행한 테스트와 결과, API/DB 영향, 남은 위험,
PR 링크가 있으면 포함해서 Jira 댓글 초안을 작성해줘.
내가 확인하기 전에는 댓글 등록이나 상태 변경을 하지 마.
```

## 8. 중지하고 사람 결정을 받아야 하는 경우

- OAuth/JWT cookie 정책, 토큰 만료, 계정 ID/비밀번호 복구 정책이 정해지지 않은 경우
- 최초 예산/여행 시작 상태/기간 외 소비 정책이 요구사항과 충돌하는 경우
- TourAPI 이용 한도·재배포 조건·제공 코드/삭제 신호가 불명확한 경우
- 확정된 OCR 공급자(Azure, 결정 D24)를 바꿔야 하거나 영수증 개인정보 처리, 이미지 보존 기간이 승인되지 않은 경우
- migration이 기존 데이터 삭제/변환을 요구하거나 V1을 수정해야만 하는 것처럼 보이는 경우
- Jira description의 acceptance criteria와 이 문서 또는 코드의 기존 동작이 충돌하는 경우
- 실 비밀값/실제 여행자·결제 정보를 외부 서비스로 보내야만 검증할 수 있는 경우

이 경우 추측 구현 대신 재현 가능한 질문·영향·대안을 Jira 댓글 초안으로 작성하고 대기한다.
