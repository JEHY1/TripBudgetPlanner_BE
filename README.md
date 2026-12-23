# TripBudgetPlanner 백엔드

여행을 만들고, 가고 싶은 장소를 담아 예산을 나누고, 여행 중 쓴 돈을 직접 입력하거나 영수증 사진으로 기록한 뒤 날마다 예산 상태를 알려 주는 모바일 우선 웹앱의 **Spring Boot API 서버**입니다.

- 화면(프론트엔드): [JEHY1/TripBudgetPlanner_FE](https://github.com/JEHY1/TripBudgetPlanner_FE). 기능별 실제 화면은 FE 저장소의 README에 있습니다.
- API 계약: [`docs/openapi.yaml`](docs/openapi.yaml)(OpenAPI 3.1). 로컬에서 띄우면 Swagger UI로도 볼 수 있습니다([로컬 실행](#로컬-실행)).
- 운영 배포: [`docs/배포_안내서.md`](docs/배포_안내서.md)

## 목차

1. [전체 구성](#전체-구성)
2. [기능](#기능)
3. [기술](#기술)
4. [설계 원칙과 안전장치](#설계-원칙과-안전장치)
5. [로컬 실행](#로컬-실행)
6. [환경변수](#환경변수)
7. [배포](#배포)
8. [문서 안내](#문서-안내)
9. [부록: 관광지 최초 적재, CORS, 리버스 프록시](#부록)

## 전체 구성

```mermaid
flowchart LR
    U[브라우저<br/>Vue 화면] -->|HTTPS| C[Caddy<br/>정적 파일 + 리버스 프록시]
    C -->|/api/v1| B[Spring Boot 백엔드]
    B --> D[(MySQL)]
    B --> T[한국관광공사 TourAPI<br/>관광지, 축제]
    B --> K[기상청 단기, 중기예보]
    B --> R[국토교통부 TAGO<br/>버스, 기차 기준 운임]
    B --> O[Azure AI Document Intelligence<br/>영수증 OCR]
    B --> S[AWS S3<br/>영수증 이미지]
    B --> P[웹 푸시 서비스<br/>VAPID]
    B --> G[SSAFY GMS<br/>OpenAI 호환 챗봇 AI]
```

| 구성 요소 | 역할 |
| --- | --- |
| 화면(FE) | Vue 앱. 운영에서는 같은 서버의 Caddy가 정적 파일로 내보내고, `/api/v1` 요청만 백엔드로 넘깁니다. |
| 백엔드(이 저장소) | REST API(`/api/v1`), 정기 작업(관광정보 동기화, 일일 리포트, 보관 기간 정리), 외부 서비스 연동 |
| MySQL | 모든 데이터. 스키마는 Flyway migration(`src/main/resources/db/migration`, V1~V23)으로만 바꿉니다. |
| TourAPI(KorService2) | 전국 관광지, 지역, 관광지 유형, 축제 기간, 장소 소개, 입장료 안내(결정 D47, 기본은 꺼짐) |
| 기상청 | 챗봇의 날짜별 날씨(단기예보, 중기예보) |
| 국토교통부 TAGO | 고속버스, 시외버스, 기차의 공식 기준 운임(결정 D44). 기본은 꺼짐 |
| 한국문화정보원 | 앞으로 93일의 공연과 요금 안내(결정 D46). 기본은 꺼짐 |
| Azure AI Document Intelligence | 영수증 OCR(`prebuilt-receipt`, 결정 D24). 키가 없으면 외부 호출 없는 `local` 구현을 씁니다. |
| AWS S3 | 영수증 원본 이미지(비공개 버킷). 로컬은 파일 저장소가 기본입니다. |
| 웹 푸시 | 브라우저가 허용하면 인앱 알림을 푸시로도 보냅니다. |
| SSAFY GMS | 여행 도우미 챗봇의 AI(OpenAI 호환 주소). 키가 없으면 챗봇만 꺼집니다. |

외부 서비스 키는 모두 선택입니다. 키가 없으면 해당 기능만 꺼지거나 건너뛰고 서버는 계속 동작합니다([환경변수](#환경변수)).

## 기능

모든 API는 `/api/v1` 아래에 있습니다. 엔드포인트별 요청과 응답은 [`docs/openapi.yaml`](docs/openapi.yaml)을 보세요.

| 영역 | 하는 일 |
| --- | --- |
| 인증과 계정 | 회원가입, 로그인, access token 재발급, 로그아웃, 내 정보 조회와 수정, 비밀번호 변경, 첫 로그인 튜토리얼을 끝냈는지 기억하기(결정 D49). access token은 JWT, refresh token은 HttpOnly 쿠키로 주고 재발급할 때마다 바꿉니다. 로그인 실패는 아이디별, IP별로 따로 세어 막습니다. |
| 여행과 예산 | 여행 만들기, 목록, 수정, 삭제(소프트 삭제), 완료와 재개. 전체 예산과 장소별 예산을 정하고 남은 금액을 계산합니다. 여행이 시작되는 날 최초 예산 배분을 고정해 두어 리포트에서 처음 계획과 지금 계획을 비교합니다. |
| 관광지와 축제 | 지역, 관광지 유형, 검색어로 관광지를 찾고 상세를 봅니다. 축제는 기간을 함께 줍니다. 장소 소개 글은 처음 필요할 때 TourAPI에서 한 번 받아 저장합니다. 화면은 `관광정보 출처: 한국관광공사(TourAPI)`를 표시합니다(결정 D15). |
| 장소 담기 | 관광지나 공연을 여행에 담고, 방문 날짜와 순서를 정하고, 뺍니다. 장소별 예상 비용은 예산 API로 정합니다. |
| 지출 | 여행별 소비 기록의 추가, 조회, 수정, 삭제. 장소와 상호 이름은 저장할 때의 값을 따로 남겨 원본이 바뀌어도 기록이 유지됩니다. 저장 직후 예산 80% 도달, 예산 초과, 그날 권장액 초과를 판정해 알립니다. |
| 영수증 OCR | 영수증 사진(JPEG, PNG, WebP)을 올리면 저장한 뒤 비동기로 OCR을 돌립니다. 사용자가 읽은 값(금액, 날짜, 상호)을 확인하고 분류, 장소, 메모와 함께 확정하면 지출이 됩니다. 실패하면 재시도하거나 직접 입력합니다. 이미지는 소유자 확인 뒤 서버가 직접 내려 주며 공개 URL을 만들지 않습니다. 확정하지 않은 영수증은 7일 뒤 이미지와 함께 정리됩니다. |
| 리포트와 결산 | 여행 요약, 날짜별 리포트, 최종 결산. 매일 23:00에 여행 중인 여행의 일일 리포트를 만들고, 여행을 완료하면 최종 리포트를 만듭니다(재개 뒤 다시 완료하면 새로 계산). |
| 알림과 웹 푸시 | 인앱 알림 목록, 읽음 처리, 알림 유형별 받기 설정. VAPID 공개키를 받아 브라우저 푸시를 구독하면 같은 알림을 푸시로도 보냅니다. 실패한 발송은 다시 시도하고, 없어진 구독은 지웁니다. |
| 여행 도우미 챗봇 | 장소 추천, 기간이 겹치는 축제, 날짜별 날씨, 남은 예산, 앱 사용법을 답합니다(결정 D42). AI는 읽기 전용 도구(`search_places`, `search_festivals`, `get_weather`, `get_trip_summary`, `get_place_details`, `get_app_help`)로만 앱 데이터를 봅니다. 대화는 여행마다 하나씩 이어지고(여행을 고르지 않은 대화는 따로 하나) 여행을 삭제하면 함께 지워집니다(결정 D43). 대화는 마지막 질문에서 30일 뒤 지웁니다. 한 사람과 서비스 전체의 하루 질문 수, 동시 처리 수를 제한합니다. |
| 교통 기준 운임 | 고속버스, 시외버스, 기차의 하루 기준 운임을 찾고 확인한 금액을 교통비 예산에 더합니다(결정 D44). 국내선은 공식 예매처 링크와 직접 입력만 제공합니다(결정 D45). 기본은 꺼져 있습니다. |
| 공연 | 여행 기간과 지역의 공연을 비용이 적은 순서로 찾아 여행에 담습니다(결정 D46). 제공처에 등록된 공연만 나옵니다. 요금은 안내 글에서 읽고, 확실하지 않으면 읽지 못했다고 알립니다. 화면은 `공연정보 출처: 한국문화정보원(한눈에보는문화정보)`를 표시합니다. 기본은 꺼져 있습니다. |
| 입장료 안내 | 여행에 담은 관광지, 문화시설, 축제, 공연의 요금 안내를 비용이 적은 순서로 보여 줍니다(결정 D47). 확인한 금액만 장소 예산으로 저장합니다. 기본은 꺼져 있습니다. |
| 여행 함께 쓰기 | 여행을 만든 사람이 아이디나 한 번 쓰는 링크로 다른 사용자를 초대해 장소, 예산, 지출, 영수증을 함께 관리합니다(결정 D48). 만든 사람 포함 8명까지이고, 멤버는 나가거나 내보내질 수 있습니다. 여행 알림은 멤버마다 자기 설정대로 받고 챗봇 대화는 각자 것만 봅니다. 만든 사람이 탈퇴하면 가장 먼저 참여한 멤버에게 넘깁니다. 기본은 켜짐이고 `TRIP_SHARING_ENABLED=false`로 끕니다. |
| 멱등 처리 | 여행 만들기, 장소 담기, 교통비 더하기, 지출 추가, 영수증 업로드, 재시도, 확정, 챗봇 질문은 `Idempotency-Key` 헤더를 받습니다. 같은 키로 다시 보내면 처음 결과를 그대로 돌려주고(`Idempotency-Replayed`), 키의 처리 상태도 조회할 수 있습니다. |
| 회원 탈퇴 | 비밀번호를 확인한 뒤 유예 기간 없이 사용자의 모든 데이터를 한 트랜잭션에서 지웁니다. 영수증 이미지는 커밋 뒤 삭제 대기열로 지웁니다(결정 D38). |
| 배치와 동기화 | 아래 표의 정기 작업. 서버 시작 시 관광지가 비어 있으면 TourAPI로 전국 관광지를 백그라운드에서 채웁니다([관광지 최초 적재](#관광지-최초-적재)). |

정기 작업(모두 Asia/Seoul):

| 시각 | 작업 |
| --- | --- |
| 00:00 | 시작일이 된 여행의 최초 예산 배분 고정 |
| 02:00 | TourAPI 관광정보 동기화(관광지, 지역, 유형, 축제 기간). 하루 호출 한도 안에서 이어서 합니다. |
| 03:40 | 영수증 이미지 보존 기한 정리(탈퇴한 회원의 이미지는 1분마다) |
| 04:10 | 보관 기간이 지난 챗봇 대화 삭제 |
| 05:00 | 공연 목록과 요금 안내 받기(기능을 켰을 때만). 끝내지 못하면 09, 13, 17시에 이어서 합니다. |
| 05:20 | 14일이 지난 기준 운임 삭제 |
| 월요일 05:30 | 버스 터미널과 기차역 목록 갱신(기능을 켰을 때만) |
| 23:00 | 일일 리포트와 놓친 예산 알림 생성 |
| 23:30 | 담은 장소의 입장료 안내를 그날 남은 몫으로 미리 받기(기능을 켰을 때만) |
| 1분마다 | 웹 푸시 재시도 |

관리자용 배치 API는 없습니다(결정 D13).

## 기술

`pom.xml`과 코드 기준입니다.

| 분류 | 사용 기술 |
| --- | --- |
| 언어, 런타임 | Java 21 |
| 프레임워크 | Spring Boot 4.1.2(Spring MVC), Bean Validation |
| 보안 | Spring Security, JWT(jjwt 0.13.0), BCrypt 비밀번호 해시 |
| DB | MySQL(Connector/J), Spring `JdbcTemplate` 기반 리포지토리, Flyway(`flyway-mysql`) |
| AI | Spring AI 2.0.2 OpenAI 모듈(`OpenAiChatModel`)과 도구 호출. 주소는 SSAFY GMS |
| 파일 저장 | 로컬 파일 또는 AWS SDK for Java v2 S3 |
| 이미지 | TwelveMonkeys `imageio-webp`(OCR에 넘기기 전 WebP를 JPEG로 변환) |
| API 문서 | springdoc-openapi(Swagger UI). 운영 프로필에서는 꺼져 있습니다. |
| 운영 | Spring Boot Actuator(health만 공개), Docker(linux/arm64 이미지), Docker Compose, Caddy |
| 시험 | JUnit, Spring Boot Test, Spring Security Test, S3Mock, 실제 MySQL |
| CI/CD | GitHub Actions(`ci.yml`, `release.yml`), GHCR |

Spring AI는 OpenAI 스타터만 씁니다. Spring Data JPA 스타터는 들어 있지만 JPA 엔티티와 JPA 리포지토리는 없습니다. 설정에서 Spring AI 자동 모델 생성은 꺼 두었습니다.

## 설계 원칙과 안전장치

- **계층 구조**: `controller`(요청과 응답) → `service`(규칙과 트랜잭션) → `repository`(SQL). 외부 서비스는 `external`의 인터페이스 뒤에 두어(`TourApiClient`, `ReceiptOcrClient`, `ReceiptImageStorage`, `WebPushSender`, `ChatAiClient`) 키가 없을 때나 시험에서 다른 구현으로 바꿉니다.
- **DTO와 검증**: 요청과 응답은 `dto`의 전용 객체로 주고받고, 요청 값은 Bean Validation과 서비스 검사를 거칩니다.
- **오류 형식**: 모든 오류는 RFC 9457 Problem Details(`application/problem+json`)와 고정된 오류 코드로 응답합니다(`ApiExceptionHandler`).
- **소유권 검사**: 여행과 그 하위 데이터(장소, 예산, 지출, 리포트, 영수증)는 먼저 여행 소유권을 확인하고 같은 `tripId`로 좁혀 조회합니다. 남의 여행, 삭제된 여행, 없는 여행은 구분 없이 `404`로 답해 존재 여부를 드러내지 않습니다(`TripAccess`).
- **동시 수정**: 여행, 예산, 지출 수정은 `ETag`와 `If-Match`로 버전을 확인합니다.
- **멱등 키**: 키는 digest로만 저장하고 재생할 응답은 암호화해 둡니다(`IDEMPOTENCY_MASTER_KEY`). 키 조회는 사용자당 1분 60회로 제한합니다.
- **호출 한도**: 로그인 실패(아이디별 5회, IP별 100회, 15분), 멱등 키 조회, 챗봇 하루 질문 수와 동시 처리 수, TourAPI 실행당과 하루 호출 수, 장소 소개 호출 수. 카운터는 DB에 두어 인스턴스가 여러 개여도 공유됩니다.
- **인증 보호**: refresh와 logout은 허용된 `Origin`과 `X-Refresh-Request: 1` 헤더가 있어야 합니다. CORS는 Spring Security 한 곳에서만 처리하고 `*` origin을 거부합니다.
- **민감 정보**: 푸시 구독 정보는 암호화해 저장합니다. 영수증 이미지는 비공개로 두고 서버가 소유자 확인 뒤 스트리밍합니다. 로그에 서비스 키, 푸시 endpoint와 키를 남기지 않고, 저장소 예외 메시지에 버킷과 키 이름을 넣지 않습니다.
- **챗봇으로 나가는 정보**: 고른 여행의 지역, 기간, 담은 장소 이름, 예산, 남은 금액과 사용자가 쓴 질문뿐입니다. 이름, 로그인 ID, 소비 내역, 메모, 상호, 영수증은 보내지 않습니다. 사용자와 여행은 AI의 인자가 아니라 로그인 정보로 정합니다(`ChatTools`).
- **트랜잭션 밖 외부 호출**: AI, OCR, 웹 푸시, 장소 소개는 DB 트랜잭션이 커밋된 뒤나 트랜잭션 밖에서 부르므로 외부 장애가 저장을 되돌리지 않습니다.

## 로컬 실행

필요한 것: JDK 21, MySQL(로컬). Maven은 저장소의 `mvnw`를 씁니다.

1. 로컬 MySQL에 빈 DB를 만듭니다. 운영 DB를 가리키지 마세요.
   ```sql
   CREATE DATABASE tripbudgetplanner CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   ```
2. `.env.example`을 복사해 `.env`를 만들고 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`을 채웁니다. `.env`는 커밋하지 않습니다(Git이 무시합니다).
   ```powershell
   Copy-Item .env.example .env
   ```
   애플리케이션은 `spring.config.import`로 **실행 디렉터리의** `.env`를 읽으므로 프로젝트 루트에서 실행합니다. 같은 이름의 OS 환경변수가 있으면 그 값이 우선할 수 있습니다.
3. local 프로필로 실행합니다. Flyway가 V1부터 migration을 적용합니다.
   ```powershell
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
   ```
   ```bash
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=local
   ```
4. API는 `http://localhost:8080/api/v1`, Swagger UI는 `http://localhost:8080/swagger-ui.html`입니다.
5. FE dev 서버는 `http://localhost:5173` 또는 `http://127.0.0.1:5173`으로 엽니다(`VITE_API_BASE_URL=http://localhost:8080/api/v1`).

**키 없이 되는 범위**: 위 네 값만 있으면 인증, 여행, 예산, 장소 담기, 지출, 리포트, 알림이 동작합니다. 영수증은 OCR 값을 읽지 않는 `local` 공급자와 로컬 파일 저장소로 동작합니다(직접 입력으로 확정). TourAPI 키가 없으면 관광지가 비어 있고, AI 키가 없으면 챗봇이 꺼지며, VAPID 키가 없으면 웹 푸시 발송만 건너뜁니다.

local 프로필(`src/main/resources/application-local.yml`)의 기본값:

| 항목 | local 기본값 | 프로필 없음(기본) |
| --- | --- | --- |
| `AUTH_ALLOWED_ORIGINS` (CORS·쿠키 인증 허용 origin) | `http://localhost:5173,http://127.0.0.1:5173` | 없음(비우면 교차 출처 요청 거부 + 기동 경고) |
| `REFRESH_COOKIE_SECURE` | `false` (로컬 HTTP) | `true` |
| `REFRESH_COOKIE_SAME_SITE` | `Lax` | `Strict` |
| `LOCAL_SEED_ENABLED` | `false` (TourAPI 키 없이 볼 때만 켜는 선택적 대체) | 해당 없음(시드 로더가 등록되지 않음) |

`.env`나 환경변수에 같은 키가 있으면 그 값이 우선합니다. local 기본값을 쓰려면 `.env`에서 위 키를 지우거나 주석 처리하세요. origin은 정확히 일치해야 하므로 목록에 없는 주소(예: 다른 포트)로 열면 preflight가 403입니다.

**관광지 데이터**: local 프로필도 운영과 같이 기동 시 [관광지 최초 적재](#관광지-최초-적재)로 TourAPI에서 채웁니다. `.env`에 `TOUR_API_SERVICE_KEY`를 넣으세요(개발 계정은 일 1,000건 한도라 첫 적재가 하루에 다 끝나지 않을 수 있고, 다음 시작이나 02:00에 이어서 합니다).

**관광지 시드(선택)**: TourAPI 키 없이 화면만 볼 때는 `LOCAL_SEED_ENABLED=true`로 켜면 `attractions` 테이블이 비어 있을 때 `db/local-seed/local_attractions.sql`의 가짜 관광지 6건, 관광지 유형 4건(`place_types`), 하위 지역 2건을 넣습니다(기본은 꺼짐). 시드 행(`LOCAL-SEED-*`)은 최초 적재의 "비어 있음" 판단에서 빠지므로 나중에 키를 넣으면 TourAPI 적재가 그대로 실행되고, 전체 적재가 끝나면 원본에 없는 시드 관광지는 비활성화됩니다(D14 비율 가드 안일 때). Flyway migration이 아니므로 기본/운영 DB 이력에는 남지 않습니다.

### 테스트

```bash
./mvnw test
```

`.env`의 `DB_URL`이 가리키는 로컬 MySQL을 사용하고, 테스트가 만든 데이터는 끝나면 지웁니다. 테스트 설정(`src/test/resources/config/application.properties`)은 관광지 최초 적재를 꺼 두어 `.env`에 실제 키가 있어도 TourAPI를 부르지 않습니다. CI는 MySQL 컨테이너를 띄워 같은 명령을 실행합니다.

### 챗봇을 모의 AI로 실행

화면을 연동할 때는 AI 키와 기상청 키 없이 모의 응답으로 실행할 수 있습니다. local 프로필로 뜨고 실제 AI, 기상청, TourAPI를 부르지 않습니다. 위 1, 2번처럼 로컬 DB와 `.env`만 준비하세요. 로컬(`localhost`, `127.0.0.1`) DB가 아니면 실행을 멈춥니다.

```powershell
.\mvnw.cmd spring-boot:test-run "-Dspring-boot.run.main-class=com.ssafy.planner.tools.chatmock.ChatMockApplication"
```
```bash
./mvnw spring-boot:test-run -Dspring-boot.run.main-class=com.ssafy.planner.tools.chatmock.ChatMockApplication
```

관광지가 비어 있으면 로컬 시드를 넣고, 시험용 축제 3건(서울, `LOCAL-MOCK-FEST-*`)을 추가합니다. 질문에 들어간 낱말로 답이 정해집니다.

| 질문에 넣을 낱말 | 답 |
| --- | --- |
| `추천`, `장소`, `곳` | 서울 장소 카드. `다른`도 넣으면 앞에서 추천한 곳을 뺌(로컬 시드는 서울에 3곳뿐이라 두 번째부터는 카드가 없음) |
| `축제` | 열리는 중, 예정, 기간을 모르는 축제 카드(`EVENT_PERIOD_UNKNOWN`). 여행을 골랐으면 그 지역과 기간 |
| `없는 장소` | 확인할 수 없는 장소를 섞은 답(`PLACES_REMOVED`) |
| `날씨` | 날짜별 예보. 여행이 열흘 넘게 남았으면 `WEATHER_OUT_OF_RANGE` |
| `예산`, `방법` | 남은 예산, 앱 사용법 |
| `오래` | 20초 뒤에 답함(대기 화면, 같은 키 재전송, 답하는 중 삭제 확인) |
| `오류` | `502 CHAT_AI_ERROR`. 횟수를 세지 않음 |
| `깨진 답` | `502 CHAT_AI_ERROR`. 횟수를 셈 |

한도는 환경변수로 줄여 확인합니다. 예: `CHAT_DAILY_LIMIT_PER_USER=2`, `CHAT_DAILY_LIMIT_TOTAL=3`. 꺼진 상태는 `CHAT_ENABLED=false`로 봅니다.

## 환경변수

로컬은 루트의 `.env.example`, 운영은 `deploy/.env.example`에 전체 목록과 설명이 있습니다. 주요 값:

| 변수 | 설명 | 설정 예시 / 기본값 |
| --- | --- | --- |
| `DB_URL` | MySQL JDBC 접속 주소(`jdbc:mysql://` 형식) | `jdbc:mysql://localhost:3306/tripbudgetplanner?serverTimezone=UTC` |
| `DB_USERNAME` / `DB_PASSWORD` | MySQL 계정 | 로컬 MySQL 계정 |
| `JWT_SECRET` | JWT 서명 키. **필수** | 32바이트 이상 무작위 값 |
| `IDEMPOTENCY_MASTER_KEY` | Idempotency-Key digest와 응답 암호화 키 | 운영은 JWT 키와 다른 32바이트 이상 값. 로컬은 비우면 `JWT_SECRET`에서 파생 |
| `JWT_ACCESS_EXPIRY_MINUTES` | access token 만료 시간(분) | `15` |
| `JWT_REFRESH_EXPIRY_MINUTES` | refresh token 만료 시간(분) | `43200` (30일) |
| `AUTH_ALLOWED_ORIGINS` | 쿠키 인증·CORS를 허용할 브라우저 origin 목록(쉼표 구분, `scheme://host[:port]` 정확히, `*` 불가) | 기본 프로필은 **기본값 없음**(비우면 교차 출처 요청 전부 403 + 기동 경고). local 프로필은 `http://localhost:5173,http://127.0.0.1:5173` |
| `AUTH_ALLOWED_ORIGIN_PATTERNS` | 선택: 하위 도메인 origin 패턴(쉼표 구분, 예: `https://*.preview.example.com`) | 비어 있음. `*`, `https://*`, `https://*.com`처럼 너무 넓은 값은 기동 실패 |
| `CORS_MAX_AGE` | preflight 결과 캐시 시간(`Access-Control-Max-Age`, ISO-8601) | `PT1H` |
| `REFRESH_COOKIE_SECURE` | refresh 쿠키의 Secure 속성 | `true` (로컬 HTTP 개발에서만 `false`) |
| `REFRESH_COOKIE_SAME_SITE` | refresh 쿠키의 SameSite 정책 | `Strict` (`Strict`, `Lax`, `None`) |
| `AUTH_LOGIN_MAX_ATTEMPTS` | 아이디 하나의 로그인 실패 한도(15분) | `5` |
| `AUTH_LOGIN_IP_MAX_ATTEMPTS` | 클라이언트 IP 하나의 로그인 실패 한도(15분, 아이디 합산). 아이디 한도보다 커야 함(아니면 기동 실패) | `100` |
| `AUTH_TRUSTED_PROXIES` | `X-Forwarded-For`를 믿을 리버스 프록시의 IP/CIDR(쉼표 구분). [리버스 프록시 뒤 배포](#리버스-프록시-뒤-배포) 참고 | 비어 있음(헤더 무시, 직접 연결한 주소 사용) |
| `OPENAI_API_KEY` | 여행 도우미 챗봇의 AI 키(기본은 SSAFY GMS 키) | 비우면 챗봇만 꺼짐 |
| `OPENAI_BASE_URL`, `OPENAI_CHAT_MODEL` | 챗봇 AI의 주소와 모델. OpenAI 공식 키로 옮길 때 함께 바꾼다 | GMS 주소, `gpt-6-luna` |
| `KMA_SERVICE_KEY` | 기상청 단기예보, 중기예보 키(공공데이터포털에서 각각 활용신청) | `TOUR_API_SERVICE_KEY`와 같은 값. 둘 다 없으면 챗봇이 날씨 없이 답함 |
| `TRANSPORT_FARE_ENABLED` | 교통 기준 운임 조회 사용 여부. 켜기 전에 할 일과 나머지 `TRANSPORT_*` 값은 `docs/배포_안내서.md` 11장 | `false` |
| `TAGO_SERVICE_KEY` | 국토교통부 TAGO 고속버스, 시외버스, 열차 키(공공데이터포털에서 각각 활용신청) | `TOUR_API_SERVICE_KEY`와 같은 값. 둘 다 없으면 새로 조회하지 못함 |
| `PERFORMANCE_ENABLED` | 공연 찾기와 수집 사용 여부. 켜기 전에 할 일은 `docs/배포_안내서.md` 11장 | `false` |
| `CULTURE_SERVICE_KEY` | 한국문화정보원 한눈에보는문화정보 키(공공데이터포털에서 활용신청) | `TAGO_SERVICE_KEY`와 같은 값 |
| `PERFORMANCE_MAX_DETAIL_CALLS_PER_DAY` | 요금 안내를 미리 받는 하루 최대 외부 호출 수 | `3000` |
| `CHAT_ENABLED`, `CHAT_DAILY_LIMIT_PER_USER`, `CHAT_DAILY_LIMIT_TOTAL`, `CHAT_MAX_CONCURRENT` | 챗봇 사용 여부, 한 사람과 서비스 전체의 하루 질문 수, 동시 처리 수. 자세한 내용은 `docs/배포_안내서.md` 11장 | `true`, `30`, `300`, `4` |
| `TOUR_API_SERVICE_KEY` | 한국관광공사 TourAPI(KorService2) 서비스 키(공공데이터포털 발급, Encoding/Decoding 키 모두 가능) | 비우면 기동 시 최초 적재와 매일 02:00 관광정보 동기화를 건너뛰고 경고만 남김(서버는 계속 동작) |
| `TOUR_API_SYNC_ENABLED` | 02:00 관광정보 동기화 스케줄 사용 여부 | `true` |
| `TOUR_API_INITIAL_LOAD_ENABLED` | 기동 시 관광지가 비어 있으면(또는 최초 적재가 중간에 멈췄으면) 백그라운드에서 전국 관광지·지역·유형을 채울지 여부 | `true` |
| `TOUR_API_MAX_CALLS_PER_RUN` | 동기화 한 번에 쓸 최대 TourAPI 호출 수(재시도 포함) | `800` (개발 계정 일 1,000건 한도 아래) |
| `TRIP_SHARING_ENABLED` | 여행 함께 쓰기 사용 여부. 끄면 아이디 확인, 초대, 링크, 미리보기, 수락만 `503`이고 이미 있는 멤버는 그대로입니다. 끄는 법과 되돌리기 제한은 `docs/배포_안내서.md` 11장 | `true` |
| `ATTRACTION_FEE_ENABLED` | 담은 장소의 입장료 안내 사용 여부. 켜기 전에 할 일은 `docs/배포_안내서.md` 11장 | `false` |
| `TOUR_API_MAX_CALLS_PER_DAY` | 동기화, 축제 기간, 장소 소개, 입장료를 합친 하루 최대 TourAPI 호출 수 | `1000` |
| `TOUR_API_DETAIL_MAX_CALLS_PER_DAY` | 그중 장소 소개(`detailCommon2`)에 쓸 최대 호출 수 | `100` |
| `TOUR_API_FULL_RESCAN_INTERVAL_DAYS` | 원본에서 사라진 관광지를 찾는 전체 재스캔 주기(일). 스캔에서 보이지 않은 관광지는 비활성화(삭제 아님) | `7` |
| `RECEIPT_OCR_PROVIDER` | 영수증 OCR 공급자. 확정 공급자는 `azure`(결정 D24). `clova`는 선택 가능한 대체 구현 | `local` (외부 호출 없음, 값을 추출하지 않음). 설정은 `docs/영수증_OCR_PoC_가이드.md` |
| `AZURE_DOCINTEL_ENDPOINT` / `AZURE_DOCINTEL_KEY` | Azure Document Intelligence 리소스 엔드포인트와 키 | `RECEIPT_OCR_PROVIDER=azure`일 때 필수(비우면 기동 실패) |
| `RECEIPT_STORAGE_TYPE` | 영수증 이미지 저장소(`local` 또는 `s3`). S3 설정은 `docs/영수증_이미지_저장소_운영_가이드.md` | `local` |
| `WEB_PUSH_VAPID_PUBLIC_KEY` / `WEB_PUSH_VAPID_PRIVATE_KEY` | 웹 푸시 VAPID P-256 키 쌍(base64url). 생성 방법은 `.env.example` | 비우면 웹 푸시 발송을 건너뛰고 기동 시 경고만 남김. 한 번 만들어 고정(바꾸면 기존 구독 무효) |
| `WEB_PUSH_VAPID_SUBJECT` | VAPID 연락처(`mailto:` 또는 https URL) | 비우면 발송 건너뜀 |
| `WEB_PUSH_ENABLED` / `WEB_PUSH_TTL` | 웹 푸시 발송 스위치 / 푸시 보관 시간 | `true` / `PT12H` |
| `PUSH_SUBSCRIPTION_ENC_KEY` | 푸시 구독 endpoint·키 암호화 키(32바이트 이상) | 미설정 시 `IDEMPOTENCY_MASTER_KEY`(→ `JWT_SECRET`). 바꾸면 저장된 구독을 읽을 수 없음 |

- 운영에서는 `IDEMPOTENCY_MASTER_KEY`를 `JWT_SECRET`과 분리해 설정하고 안정적으로 보관하세요. 키를 바꾸면 보존 기간 안의 Idempotency-Key 재생 응답을 복호화할 수 없습니다.
- `.env`에는 비밀번호와 API 키가 들어가므로 커밋하지 마세요. 예시 파일에는 실제 비밀값을 넣지 마세요.
- refresh token은 Secure/HttpOnly 쿠키로 전달됩니다. FE와 BE가 서로 다른 사이트라 쿠키를 교차 전달해야 하면 HTTPS를 전제로 `REFRESH_COOKIE_SAME_SITE=None`을 설정하세요([배포 CORS 설정](#배포-cors-설정)).

## 배포

운영은 **AWS EC2 t4g.small(arm64, 메모리 2GB) 한 대**에서 Docker Compose로 돌립니다. 자세한 절차, 비용, 백업과 복원, Oracle Cloud로 옮기는 방법은 [`docs/배포_안내서.md`](docs/배포_안내서.md)에 있습니다.

```
브라우저 ──443──> [EC2: Caddy ──> Spring Boot ──> MySQL 컨테이너]     EC2 ──IAM 역할──> S3(DB 백업, 영수증)
GitHub Actions ──SSH(배포 명령만)──> EC2
```

- **구성**: `deploy/compose.yaml`이 Caddy(FE 정적 파일, HTTPS, `/api/v1` 리버스 프록시), 백엔드, MySQL을 띄웁니다. 2GB 서버는 `.env`에 `SERVER_SIZE=small`을 넣어 `deploy/compose.small.yaml`의 메모리 상한을 함께 씁니다. 운영 프로필(`prod`)은 Swagger UI와 API 문서를 끄고, Caddy는 `/actuator`와 Swagger 경로를 외부에 404로 막습니다.
- **이미지**: `Dockerfile`이 linux/arm64 이미지를 만들고 GHCR(`ghcr.io/jehy1/tripbudgetplanner-be:<commit SHA>`)에 올립니다. 컨테이너는 root가 아닌 사용자로 실행됩니다.
- **CI**: PR마다 `ci.yml`이 MySQL 컨테이너로 `./mvnw clean test`와 패키징을 하고, arm64 러너에서 배포 스크립트 shellcheck와 실제 컨테이너 smoke 시험(기본, small 구성)을 합니다.
- **자동 배포**: `master`에 merge하면 `release.yml`이 CI를 다시 돌리고, 이미지를 올린 뒤 SSH로 서버의 `deploy/deploy.sh be <SHA>`를 부릅니다. 서버는 **컨테이너를 바꾸기 직전에 DB를 S3에 백업**하고(실패하면 배포하지 않음), 새 이미지로 교체해 헬스체크하고, 실패하면 이전 이미지로 되돌립니다. 새 백엔드는 뜨면서 Flyway migration을 적용합니다.
- **배포되지 않는 커밋**: `docs/`와 `*.md`만 바뀐 커밋은 자동 배포하지 않습니다.
- **`deploy/` 파일을 바꿨을 때**: 자동 배포는 이미지만 바꿉니다. `compose.yaml`, `Caddyfile`, 스크립트가 바뀐 커밋은 서버에서 직접 `git pull --ff-only` 뒤 `deploy/dc.sh up -d`로 반영해야 합니다([배포 안내서 8장 "구성 파일을 바꿨을 때"](docs/배포_안내서.md#구성-파일을-바꿨을-때)).
- **새 필수 환경변수**: merge 전에 서버의 `.env`에 먼저 넣습니다.
- 앱의 비밀값은 GitHub에 넣지 않고 서버의 `.env`에만 둡니다. GitHub secrets에는 배포용 SSH 정보만 있습니다.

## 문서 안내

| 문서 | 내용 |
| --- | --- |
| [`docs/openapi.yaml`](docs/openapi.yaml) | API 계약(기준 문서). 엔드포인트, 요청과 응답, 오류 코드 |
| [`docs/FE_인증_연동_가이드.md`](docs/FE_인증_연동_가이드.md) | 화면에서 로그인, 토큰 재발급, 쿠키를 다루는 방법 |
| [`docs/FE_BE_API_계약_영수증_알림_멱등성_명세.md`](docs/FE_BE_API_계약_영수증_알림_멱등성_명세.md) | 영수증, 알림, 웹 푸시, 멱등성 계약 |
| [`docs/contract-alignment.md`](docs/contract-alignment.md) | FE와 BE 문서 사이의 계약 정합성과 결정(D*) 기록 |
| [`docs/요구사항_명세서.md`](docs/요구사항_명세서.md) | 제품 목표와 기능 요구사항(FR-*) |
| [`docs/데이터_모델_및_배치_명세.md`](docs/데이터_모델_및_배치_명세.md) | 데이터 모델과 정기 작업 |
| [`docs/schema-migration-plan.md`](docs/schema-migration-plan.md) | Flyway migration과 복구 계획 |
| [`docs/배포_안내서.md`](docs/배포_안내서.md) | 운영 서버 구축, 자동 배포, 백업과 복원, 기능별 설정 |
| [`docs/영수증_OCR_PoC_가이드.md`](docs/영수증_OCR_PoC_가이드.md) | 영수증 OCR 공급자 설정과 정확도 시험 |
| [`docs/영수증_이미지_저장소_운영_가이드.md`](docs/영수증_이미지_저장소_운영_가이드.md) | 영수증 이미지 S3 저장소 운영 |
| [`docs/개발_착수_테스트_계획.md`](docs/개발_착수_테스트_계획.md) | 개발 단계와 테스트 계획 |
| [`docs/API_명세_초안.md`](docs/API_명세_초안.md) | 구현 전 API 초안(지금은 `openapi.yaml`이 기준) |
| [`docs/submission/final-report/TripBudgetPlanner_최종보고서.md`](docs/submission/final-report/TripBudgetPlanner_최종보고서.md) | 제출용 최종 보고서(같은 폴더에 PDF) |
| [`docs/submission/api-ai-doc/TripBudgetPlanner_외부API_생성형AI_활용정리.md`](docs/submission/api-ai-doc/TripBudgetPlanner_외부API_생성형AI_활용정리.md) | 제출용 외부 API 및 생성형 AI 활용 정리(같은 폴더에 PDF) |
| [`docs/submission/schema/tripbudgetplanner_schema.sql`](docs/submission/schema/tripbudgetplanner_schema.sql) | 제출용 DB 스키마. 앱과 Flyway는 이 파일을 실행하지 않음 |

## 부록

### 관광지 최초 적재

서버를 처음 띄웠을 때 관광지가 없으면 02:00 TourAPI 동기화와 **같은 로직**(`AttractionSyncService.syncAll()`)을 한 번 돌려 전국 관광지(관광타입 8종)와 지역 이름·관광지 유형을 채웁니다(결정 D23, `docs/데이터_모델_및_배치_명세.md` 4.1.1).

- `ApplicationReadyEvent` 뒤 `attraction-initial-load` 스레드에서 돌아 기동을 막지 않습니다. 적재 중에도 API는 응답하며 관광지 검색 결과가 점점 늘어납니다.
- 실행 조건: 동기화 대상 관광타입의 관광지가 0건(local 시드 행 제외)이거나, 최초 적재를 시작했지만 한 번도 끝나지 않은 범위(`attraction_sync_state.last_success_at`이 없음)가 있을 때. 그 밖에는 건너뜁니다.
- 호출 한도(`TOUR_API_MAX_CALLS_PER_RUN`, 기본 800)를 다 쓰거나 실패하면 커서가 남고, 다음 시작이나 02:00 동기화가 이어서 합니다. 키가 없거나 TourAPI가 실패해도 경고 로그만 남기고 서버는 계속 동작합니다.
- 02:00 동기화와 같은 잠금을 씁니다(같은 인스턴스 안 중복 실행은 건너뜀, 여러 인스턴스는 범위 행 `FOR UPDATE`와 커서 비교로 한 쪽만 커밋).
- 로그: 시작(기존 건수·미완료 범위), 범위(관광타입)별 read/write/skip, 끝에 지역별 활성 관광지 수·전체 호출 수·소요 시간. 서비스 키는 남기지 않습니다.
- 끄려면 `TOUR_API_INITIAL_LOAD_ENABLED=false`.

### 배포 CORS 설정

CORS는 Spring Security 필터 한 곳(`CorsPolicy` → `AuthSecurityConfiguration`)에서만 처리합니다. `WebMvcConfigurer#addCorsMappings`나 `@CrossOrigin`은 쓰지 않습니다(`CorsIntegrationTest`가 막습니다). refresh/logout의 `Origin` 검증도 같은 허용 목록을 씁니다. `deploy/`의 운영 구성은 FE와 API를 한 도메인에서 내보내므로 아래 설정이 이미 들어 있습니다.

1. 배포 FE origin을 정합니다. scheme과 port까지 브라우저 주소창의 origin과 정확히 같아야 합니다(끝 `/`와 경로 없음).
2. 서버 환경변수(또는 배포 환경의 secret/config)에 설정합니다. 코드나 `application.properties`에 도메인을 넣지 않습니다.
   ```bash
   AUTH_ALLOWED_ORIGINS=https://app.example.com,https://www.example.com
   # 선택: 미리보기 배포처럼 하위 도메인이 바뀌는 경우
   AUTH_ALLOWED_ORIGIN_PATTERNS=https://*.preview.example.com
   ```
3. FE와 BE가 다른 사이트(registrable domain이 다름)라면 refresh 쿠키가 전달되도록 `REFRESH_COOKIE_SECURE=true`, `REFRESH_COOKIE_SAME_SITE=None`을 함께 설정합니다. 같은 사이트의 하위 도메인끼리면 `Strict`/`Lax`로 충분합니다.
4. 기동 로그에서 `CORS 허용 origin=[...]`을 확인합니다. `CORS 허용 origin이 비어 있습니다` 경고가 보이면 설정이 빠진 것입니다.
5. 확인:
   ```bash
   curl -i -X OPTIONS https://api.example.com/api/v1/trips \
     -H "Origin: https://app.example.com" \
     -H "Access-Control-Request-Method: POST" \
     -H "Access-Control-Request-Headers: authorization,content-type,idempotency-key"
   # 200 + Access-Control-Allow-Origin: https://app.example.com + Access-Control-Allow-Credentials: true
   ```

| 항목 | 값 |
| --- | --- |
| 허용 메서드 | `GET, POST, PUT, PATCH, DELETE, OPTIONS` |
| 허용 요청 헤더 | `Authorization, Content-Type, If-Match, Idempotency-Key, X-Refresh-Request` |
| 노출 응답 헤더 | `ETag, Location, Retry-After, Idempotency-Replayed` |
| credentials | 허용(`Access-Control-Allow-Credentials: true`). 그래서 `*` origin은 기동 시 거부 |
| preflight 캐시 | `CORS_MAX_AGE`(기본 `PT1H`, 브라우저 상한이 더 짧으면 그 값) |

허용 origin이 비어 있으면 기동은 하지만 교차 출처 요청은 모두 403입니다. 같은 origin(리버스 프록시로 FE와 API를 한 도메인에서 제공)이면 CORS 설정 없이도 동작합니다. 값 형식이 잘못되었거나(`app.example.com`, `https://app.example.com/path`) 와일드카드를 쓰면 기동이 실패합니다.

### 리버스 프록시 뒤 배포

`deploy/`의 운영 구성(Caddy)은 아래 설정을 이미 포함합니다. 다른 프록시를 쓸 때만 직접 설정하세요.

로그인 실패는 아이디별(기본 5회)과 클라이언트 IP별(기본 100회)로 따로 셉니다(결정 D25). 서버는 기본으로 직접 연결한 주소를 클라이언트 IP로 쓰므로, Nginx나 로드밸런서 뒤에 두고 아무 설정도 하지 않으면 **모든 사용자가 프록시 IP 하나의 한도를 함께 씁니다**. 이 상태에서 `X-Forwarded-For`가 들어오면 경고 로그를 한 번 남깁니다.

1. 프록시가 실제 접속 주소를 `X-Forwarded-For`에 붙이게 합니다.
   ```nginx
   proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
   ```
2. 이 서버에 **직접 연결하는 프록시**의 주소를 설정합니다. 프록시가 여러 단이면 모든 단의 주소를 넣습니다.
   ```bash
   AUTH_TRUSTED_PROXIES=10.0.1.10,10.0.2.0/24
   ```
3. 기동 로그의 `X-Forwarded-For 신뢰 프록시 설정: N건`으로 적용을 확인합니다. 호스트 이름, `*`, `/0`은 기동이 실패합니다.

- 직접 연결한 쪽이 목록에 없으면 헤더를 무시합니다. 목록에 있으면 헤더를 오른쪽부터 읽어 신뢰 프록시가 아닌 첫 주소를 씁니다. 클라이언트가 앞쪽에 지어 넣은 값은 쓰지 않습니다.
- 일반 사용자가 같은 대역에서 직접 접속할 수 있다면 그 대역을 넣지 마세요. 프록시 주소만 좁게 넣습니다.
- IPv6는 `/64` 단위로 셉니다. `Forwarded`, `X-Real-IP` 헤더는 쓰지 않습니다. `server.forward-headers-strategy`는 `none`으로 고정되어 있으므로 바꾸지 마세요.
