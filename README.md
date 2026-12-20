# TripBudgetPlanner

Spring Boot 여행 예산 관리 프로젝트입니다.

운영 서버를 만들고 배포하는 방법은 [배포 안내서](docs/배포_안내서.md)를 보세요(AWS 무료 플랜 또는 Oracle Cloud 무료 VM, Caddy, MySQL, GitHub Actions).

## 환경변수 설정

프로젝트 루트에서 `.env.example`을 복사해 `.env`를 만들고, 로컬 환경에 맞게 값을 입력합니다.

```powershell
Copy-Item .env.example .env
```

애플리케이션은 `application.properties`의 `spring.config.import` 설정을 통해 프로젝트 실행 디렉터리에 있는 `.env`를 읽습니다. 따라서 프로젝트 루트에서 실행해야 합니다. OS 또는 실행 환경에 같은 이름의 환경변수가 지정되어 있으면 해당 값이 `.env`의 값보다 우선할 수 있습니다.

| 변수 | 설명 | 설정 예시 / 기본값 |
| --- | --- | --- |
| `DB_URL` | MySQL JDBC 접속 주소 | `jdbc:mysql://localhost:3306/springsample?serverTimezone=UTC` |
| `DB_USERNAME` | MySQL 사용자명 | `ssafy` |
| `DB_PASSWORD` | MySQL 비밀번호 | 로컬 MySQL 비밀번호 입력 |
| `JPA_DDL_AUTO` | Hibernate 스키마 처리 방식 | `none` (`none`, `validate`, `update`, `create`, `create-drop` 중 선택) |
| `JWT_SECRET` | JWT 서명에 사용할 비밀 키 | 충분히 길고 예측하기 어려운 값으로 설정 |
| `IDEMPOTENCY_MASTER_KEY` | Idempotency-Key digest와 응답 암호화 키 | JWT 키와 다른 안정적인 32바이트 이상 무작위 값 |
| `JWT_ACCESS_EXPIRY_MINUTES` | access token 만료 시간(분) | `15` |
| `JWT_REFRESH_EXPIRY_MINUTES` | refresh token 만료 시간(분) | `43200` (30일) |
| `AUTH_ALLOWED_ORIGINS` | 쿠키 인증·CORS를 허용할 브라우저 origin 목록(쉼표 구분, `scheme://host[:port]` 정확히, `*` 불가) | 기본 프로필은 **기본값 없음**(비우면 교차 출처 요청 전부 403 + 기동 경고). local 프로필은 `http://localhost:5173,http://127.0.0.1:5173` |
| `AUTH_ALLOWED_ORIGIN_PATTERNS` | 선택: 하위 도메인 origin 패턴(쉼표 구분, 예: `https://*.preview.example.com`) | 비어 있음. `*`, `https://*`, `https://*.com`처럼 너무 넓은 값은 기동 실패 |
| `CORS_MAX_AGE` | preflight 결과 캐시 시간(`Access-Control-Max-Age`, ISO-8601) | `PT1H` |
| `REFRESH_COOKIE_SECURE` | refresh 쿠키의 Secure 속성 | `true` (로컬 HTTP 개발에서만 `false`) |
| `REFRESH_COOKIE_SAME_SITE` | refresh 쿠키의 SameSite 정책 | `Strict` (`Strict`, `Lax`, `None`) |
| `AUTH_LOGIN_MAX_ATTEMPTS` | 아이디 하나의 로그인 실패 한도(15분) | `5` |
| `AUTH_LOGIN_IP_MAX_ATTEMPTS` | 클라이언트 IP 하나의 로그인 실패 한도(15분, 아이디 합산). 아이디 한도보다 커야 함(아니면 기동 실패) | `100` |
| `AUTH_TRUSTED_PROXIES` | `X-Forwarded-For`를 믿을 리버스 프록시의 IP/CIDR(쉼표 구분). 아래 [리버스 프록시 뒤 배포](#리버스-프록시-뒤-배포) 참고 | 비어 있음(헤더 무시, 직접 연결한 주소 사용) |
| `OPENAI_API_KEY` | 여행 도우미 챗봇의 AI 키(기본은 SSAFY GMS 키) | 비우면 챗봇만 꺼짐 |
| `OPENAI_BASE_URL`, `OPENAI_CHAT_MODEL` | 챗봇 AI의 주소와 모델. OpenAI 공식 키로 옮길 때 함께 바꾼다 | GMS 주소, `gpt-6-luna` |
| `KMA_SERVICE_KEY` | 기상청 단기예보, 중기예보 키(공공데이터포털에서 각각 활용신청) | `TOUR_API_SERVICE_KEY`와 같은 값. 둘 다 없으면 챗봇이 날씨 없이 답함 |
| `CHAT_ENABLED`, `CHAT_DAILY_LIMIT_PER_USER`, `CHAT_DAILY_LIMIT_TOTAL`, `CHAT_MAX_CONCURRENT` | 챗봇 사용 여부, 한 사람과 서비스 전체의 하루 질문 수, 동시 처리 수. 자세한 내용은 `docs/배포_안내서.md` 11장 | `true`, `30`, `300`, `4` |
| `GOOGLE_API_KEY` | Google Gemini 모델 연동 키 | Gemini 기능을 사용할 때 입력 |
| `TOUR_API_SERVICE_KEY` | 한국관광공사 TourAPI(KorService2) 서비스 키(공공데이터포털 발급, Encoding/Decoding 키 모두 가능) | 비우면 기동 시 최초 적재와 매일 02:00 관광정보 동기화를 건너뛰고 경고만 남김(서버는 계속 동작) |
| `TOUR_API_SYNC_ENABLED` | 02:00 관광정보 동기화 스케줄 사용 여부 | `true` |
| `TOUR_API_INITIAL_LOAD_ENABLED` | 기동 시 관광지가 비어 있으면(또는 최초 적재가 중간에 멈췄으면) 백그라운드에서 TourAPI로 전국 관광지·지역·유형을 채울지 여부. 아래 [관광지 최초 적재](#관광지-최초-적재) 참고 | `true` |
| `TOUR_API_MAX_CALLS_PER_RUN` | 동기화 한 번에 쓸 최대 TourAPI 호출 수(재시도 포함) | `800` (개발 계정 일 1,000건 한도 아래) |
| `TOUR_API_MAX_CALLS_PER_DAY` | 동기화, 축제 기간, 장소 소개를 합친 하루 최대 TourAPI 호출 수 | `1000` |
| `TOUR_API_DETAIL_MAX_CALLS_PER_DAY` | 그중 장소 소개(`detailCommon2`)에 쓸 최대 호출 수 | `100` |
| `TOUR_API_FULL_RESCAN_INTERVAL_DAYS` | 원본에서 사라진 관광지를 찾는 전체 재스캔 주기(일). 스캔에서 보이지 않은 관광지는 비활성화(삭제 아님) | `7` |
| `RECEIPT_OCR_PROVIDER` | 영수증 OCR 공급자. 확정 공급자는 `azure`(Azure AI Document Intelligence `prebuilt-receipt`, 결정 D24). `clova`는 선택 가능한 대체 구현 | `local` (외부 호출 없음, 값을 추출하지 않음). 설정과 운영 전 할 일은 `docs/영수증_OCR_PoC_가이드.md` |
| `AZURE_DOCINTEL_ENDPOINT` / `AZURE_DOCINTEL_KEY` | Azure Document Intelligence 리소스 엔드포인트와 키 | `RECEIPT_OCR_PROVIDER=azure`일 때 필수(비우면 기동 실패) |
| `WEB_PUSH_VAPID_PUBLIC_KEY` / `WEB_PUSH_VAPID_PRIVATE_KEY` | 웹 푸시 VAPID P-256 키 쌍(base64url). 생성 방법은 `.env.example` | 비우면 웹 푸시 발송을 건너뛰고 기동 시 경고만 남김. 한 번 만들어 고정(바꾸면 기존 구독 무효) |
| `WEB_PUSH_VAPID_SUBJECT` | VAPID 연락처(`mailto:` 또는 https URL) | 비우면 발송 건너뜀 |
| `WEB_PUSH_ENABLED` / `WEB_PUSH_TTL` | 웹 푸시 발송 스위치 / 푸시 보관 시간 | `true` / `PT12H` |
| `PUSH_SUBSCRIPTION_ENC_KEY` | 푸시 구독 endpoint·키 암호화 키(32바이트 이상) | 미설정 시 `IDEMPOTENCY_MASTER_KEY`(→ `JWT_SECRET`). 바꾸면 저장된 구독을 읽을 수 없음 |

`JWT_SECRET`은 반드시 지정해야 합니다. OpenAI 또는 Gemini 연동을 사용하지 않는다면 해당 API 키는 비워둘 수 있습니다. DB URL은 실제 MySQL 서버 주소와 데이터베이스명에 맞춰 수정하고, MySQL 서버와 데이터베이스가 실행 중인지 확인하세요. URL은 `jdbc:mysql://` 형식이어야 합니다.

운영에서는 `IDEMPOTENCY_MASTER_KEY`를 `JWT_SECRET`과 분리해 설정하고, 키를 바꾸면 보존 기간 안의 Idempotency-Key 재생 응답을 복호화할 수 없으므로 안정적으로 보관하세요. 로컬에서는 미설정 시 `JWT_SECRET`을 키 파생 원료로 사용합니다.

`.env`에는 비밀번호와 API 키가 들어가므로 커밋하지 마세요. Git은 `.env`를 무시하고 `.env.example`은 추적하도록 설정되어 있습니다. 예시 파일에는 실제 비밀값을 넣지 마세요.

운영에서는 `JWT_SECRET`에 32바이트 이상의 무작위 비밀값을 설정하고, `AUTH_ALLOWED_ORIGINS`에는 실제 프론트엔드 origin만 지정하세요(아래 [배포 CORS 설정](#배포-cors-설정) 참고). refresh token은 Secure/HttpOnly 쿠키로 전달되며 refresh/logout 요청에는 허용된 `Origin`과 `X-Refresh-Request: 1` 헤더가 필요합니다. 서로 다른 사이트 간 쿠키 전달이 필요한 배포는 HTTPS를 전제로 `REFRESH_COOKIE_SAME_SITE=None`을 설정하세요.

## 실행

프로젝트 루트에서 다음 명령으로 실행할 수 있습니다.

```powershell
.\mvnw.cmd spring-boot:run
```

## 로컬 개발 실행 (local 프로필)

1. 로컬 MySQL에 빈 DB를 만듭니다. 운영 DB를 가리키지 마세요.
   ```sql
   CREATE DATABASE tripbudgetplanner CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   ```
2. `.env.example`을 복사해 `.env`를 만들고 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`을 채웁니다. `.env`는 커밋하지 않습니다.
3. local 프로필로 실행합니다. Flyway가 V1부터 migration을 적용합니다.
   ```powershell
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
   ```
   ```bash
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=local
   ```
4. FE dev 서버는 `http://localhost:5173` 또는 `http://127.0.0.1:5173`로 엽니다(`VITE_API_BASE_URL=http://localhost:8080/api/v1`).

local 프로필(`src/main/resources/application-local.yml`)의 기본값:

| 항목 | local 기본값 | 프로필 없음(기본) |
| --- | --- | --- |
| `AUTH_ALLOWED_ORIGINS` (CORS·쿠키 인증 허용 origin) | `http://localhost:5173,http://127.0.0.1:5173` | 없음(비우면 교차 출처 요청 거부 + 기동 경고) |
| `REFRESH_COOKIE_SECURE` | `false` (로컬 HTTP) | `true` |
| `REFRESH_COOKIE_SAME_SITE` | `Lax` | `Strict` |
| `LOCAL_SEED_ENABLED` | `false` (TourAPI 키 없이 볼 때만 켜는 선택적 대체) | 해당 없음(시드 로더가 등록되지 않음) |

`.env`나 환경변수에 같은 키가 있으면 그 값이 우선합니다. local 기본값을 쓰려면 `.env`에서 위 키를 지우거나 주석 처리하세요. origin은 정확히 일치해야 하므로 목록에 없는 주소(예: 다른 포트)로 열면 preflight가 403입니다.

**관광지 데이터**: local 프로필도 운영과 같이 기동 시 [관광지 최초 적재](#관광지-최초-적재)로 TourAPI에서 채웁니다. `.env`에 `TOUR_API_SERVICE_KEY`를 넣으세요(개발 계정은 일 1,000건 한도라 첫 적재가 하루에 다 끝나지 않을 수 있고, 다음 시작이나 02:00에 이어서 합니다).

**관광지 시드(선택)**: TourAPI 키 없이 화면만 볼 때는 `LOCAL_SEED_ENABLED=true`로 켜면 `attractions` 테이블이 비어 있을 때 `db/local-seed/local_attractions.sql`의 가짜 관광지 6건, 관광지 유형 4건(`place_types`), 하위 지역 2건을 넣습니다(기본은 꺼짐). 시드 행(`LOCAL-SEED-*`)은 최초 적재의 "비어 있음" 판단에서 빠지므로 나중에 키를 넣으면 TourAPI 적재가 그대로 실행되고, 전체 적재가 끝나면 원본에 없는 시드 관광지는 비활성화됩니다(D14 비율 가드 안일 때). Flyway migration이 아니므로 기본/운영 DB 이력에는 남지 않습니다. 이전 기본값(켜짐)으로 이미 시드가 들어간 DB도 키만 넣으면 됩니다.

**테스트**: `./mvnw test`는 `.env`의 `DB_URL`이 가리키는 로컬 MySQL을 사용합니다. 테스트가 만든 데이터는 끝나면 지웁니다.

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

## 관광지 최초 적재

서버를 처음 띄웠을 때 관광지가 없으면 02:00 TourAPI 동기화와 **같은 로직**(`AttractionSyncService.syncAll()`)을 한 번 돌려 전국 관광지(관광타입 8종)와 지역 이름·관광지 유형을 채웁니다(결정 D23, `docs/데이터_모델_및_배치_명세.md` 4.1.1).

- `ApplicationReadyEvent` 뒤 `attraction-initial-load` 스레드에서 돌아 기동을 막지 않습니다. 적재 중에도 API는 응답하며 관광지 검색 결과가 점점 늘어납니다.
- 실행 조건: 동기화 대상 관광타입의 관광지가 0건(local 시드 행 제외)이거나, 최초 적재를 시작했지만 한 번도 끝나지 않은 범위(`attraction_sync_state.last_success_at`이 없음)가 있을 때. 그 밖에는 건너뜁니다.
- 호출 한도(`TOUR_API_MAX_CALLS_PER_RUN`, 기본 800)를 다 쓰거나 실패하면 커서가 남고, 다음 시작이나 02:00 동기화가 이어서 합니다. 키가 없거나 TourAPI가 실패해도 경고 로그만 남기고 서버는 계속 동작합니다.
- 02:00 동기화와 같은 잠금을 씁니다(같은 인스턴스 안 중복 실행은 건너뜀, 여러 인스턴스는 범위 행 `FOR UPDATE`와 커서 비교로 한 쪽만 커밋).
- 로그: 시작(기존 건수·미완료 범위), 범위(관광타입)별 read/write/skip, 끝에 지역별 활성 관광지 수·전체 호출 수·소요 시간. 서비스 키는 남기지 않습니다.
- 끄려면 `TOUR_API_INITIAL_LOAD_ENABLED=false`. 테스트(`src/test/resources/config/application.properties`)는 기본으로 꺼 두어 `.env`에 실제 키가 있어도 TourAPI를 부르지 않습니다.

## 배포 CORS 설정

CORS는 Spring Security 필터 한 곳(`CorsPolicy` → `AuthSecurityConfiguration`)에서만 처리합니다. `WebMvcConfigurer#addCorsMappings`나 `@CrossOrigin`은 쓰지 않습니다(`CorsIntegrationTest`가 막습니다). refresh/logout의 `Origin` 검증도 같은 허용 목록을 씁니다.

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

정책 요약:

| 항목 | 값 |
| --- | --- |
| 허용 메서드 | `GET, POST, PUT, PATCH, DELETE, OPTIONS` |
| 허용 요청 헤더 | `Authorization, Content-Type, If-Match, Idempotency-Key, X-Refresh-Request` |
| 노출 응답 헤더 | `ETag, Location, Retry-After, Idempotency-Replayed` |
| credentials | 허용(`Access-Control-Allow-Credentials: true`). 그래서 `*` origin은 기동 시 거부 |
| preflight 캐시 | `CORS_MAX_AGE`(기본 `PT1H`, 브라우저 상한이 더 짧으면 그 값) |

허용 origin이 비어 있으면 기동은 하지만 교차 출처 요청은 모두 403입니다. 같은 origin(리버스 프록시로 FE와 API를 한 도메인에서 제공)이면 CORS 설정 없이도 동작합니다. 값 형식이 잘못되었거나(`app.example.com`, `https://app.example.com/path`) 와일드카드를 쓰면 기동이 실패합니다.

## 리버스 프록시 뒤 배포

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
