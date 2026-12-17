# TripBudgetPlanner

Spring Boot 여행 예산 관리 프로젝트입니다.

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
| `AUTH_ALLOWED_ORIGINS` | 쿠키 인증·CORS를 허용할 브라우저 origin 목록(쉼표 구분) | `http://localhost:5173` (local 프로필은 `127.0.0.1:5173`도 포함) |
| `REFRESH_COOKIE_SECURE` | refresh 쿠키의 Secure 속성 | `true` (로컬 HTTP 개발에서만 `false`) |
| `REFRESH_COOKIE_SAME_SITE` | refresh 쿠키의 SameSite 정책 | `Strict` (`Strict`, `Lax`, `None`) |
| `OPENAI_API_KEY` | OpenAI 모델 연동 키 | OpenAI 기능을 사용할 때 입력 |
| `GOOGLE_API_KEY` | Google Gemini 모델 연동 키 | Gemini 기능을 사용할 때 입력 |
| `TOUR_API_SERVICE_KEY` | 한국관광공사 TourAPI(KorService2) 서비스 키(공공데이터포털 발급, Encoding/Decoding 키 모두 가능) | 비우면 매일 02:00 관광정보 동기화를 건너뛰고 경고만 남김 |
| `TOUR_API_SYNC_ENABLED` | 02:00 관광정보 동기화 스케줄 사용 여부 | `true` |
| `TOUR_API_MAX_CALLS_PER_RUN` | 동기화 한 번에 쓸 최대 TourAPI 호출 수(재시도 포함) | `800` (개발 계정 일 1,000건 한도 아래) |
| `TOUR_API_FULL_RESCAN_INTERVAL_DAYS` | 원본에서 사라진 관광지를 찾는 전체 재스캔 주기(일). 스캔에서 보이지 않은 관광지는 비활성화(삭제 아님) | `7` |
| `WEB_PUSH_VAPID_PUBLIC_KEY` / `WEB_PUSH_VAPID_PRIVATE_KEY` | 웹 푸시 VAPID P-256 키 쌍(base64url). 생성 방법은 `.env.example` | 비우면 웹 푸시 발송을 건너뛰고 기동 시 경고만 남김. 한 번 만들어 고정(바꾸면 기존 구독 무효) |
| `WEB_PUSH_VAPID_SUBJECT` | VAPID 연락처(`mailto:` 또는 https URL) | 비우면 발송 건너뜀 |
| `WEB_PUSH_ENABLED` / `WEB_PUSH_TTL` | 웹 푸시 발송 스위치 / 푸시 보관 시간 | `true` / `PT12H` |
| `PUSH_SUBSCRIPTION_ENC_KEY` | 푸시 구독 endpoint·키 암호화 키(32바이트 이상) | 미설정 시 `IDEMPOTENCY_MASTER_KEY`(→ `JWT_SECRET`). 바꾸면 저장된 구독을 읽을 수 없음 |

`JWT_SECRET`은 반드시 지정해야 합니다. OpenAI 또는 Gemini 연동을 사용하지 않는다면 해당 API 키는 비워둘 수 있습니다. DB URL은 실제 MySQL 서버 주소와 데이터베이스명에 맞춰 수정하고, MySQL 서버와 데이터베이스가 실행 중인지 확인하세요. URL은 `jdbc:mysql://` 형식이어야 합니다.

운영에서는 `IDEMPOTENCY_MASTER_KEY`를 `JWT_SECRET`과 분리해 설정하고, 키를 바꾸면 보존 기간 안의 Idempotency-Key 재생 응답을 복호화할 수 없으므로 안정적으로 보관하세요. 로컬에서는 미설정 시 `JWT_SECRET`을 키 파생 원료로 사용합니다.

`.env`에는 비밀번호와 API 키가 들어가므로 커밋하지 마세요. Git은 `.env`를 무시하고 `.env.example`은 추적하도록 설정되어 있습니다. 예시 파일에는 실제 비밀값을 넣지 마세요.

운영에서는 `JWT_SECRET`에 32바이트 이상의 무작위 비밀값을 설정하고, `AUTH_ALLOWED_ORIGINS`에는 실제 프론트엔드 origin만 지정하세요. refresh token은 Secure/HttpOnly 쿠키로 전달되며 refresh/logout 요청에는 허용된 `Origin`과 `X-Refresh-Request: 1` 헤더가 필요합니다. 서로 다른 사이트 간 쿠키 전달이 필요한 배포는 HTTPS를 전제로 `REFRESH_COOKIE_SAME_SITE=None`을 설정하세요.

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
| `AUTH_ALLOWED_ORIGINS` (CORS·쿠키 인증 허용 origin) | `http://localhost:5173,http://127.0.0.1:5173` | `http://localhost:5173` |
| `REFRESH_COOKIE_SECURE` | `false` (로컬 HTTP) | `true` |
| `REFRESH_COOKIE_SAME_SITE` | `Lax` | `Strict` |
| `LOCAL_SEED_ENABLED` | `true` | 해당 없음(시드 로더가 등록되지 않음) |

`.env`나 환경변수에 같은 키가 있으면 그 값이 우선합니다. local 기본값을 쓰려면 `.env`에서 위 키를 지우거나 주석 처리하세요. origin은 정확히 일치해야 하므로 목록에 없는 주소(예: 다른 포트)로 열면 preflight가 403입니다.

**관광지 시드**: local 프로필로 시작할 때 `attractions` 테이블이 비어 있으면 `db/local-seed/local_attractions.sql`의 테스트용 관광지 6건, 관광지 유형 4건(`place_types`), 하위 지역 2건을 넣습니다. 이미 관광지가 있으면 건너뜁니다. Flyway migration이 아니므로 기본/운영 DB 이력에는 남지 않습니다. 끄려면 `LOCAL_SEED_ENABLED=false`를 지정하세요. 값은 모두 테스트용이며 실제 TourAPI 데이터가 아닙니다.

**테스트**: `./mvnw test`는 `.env`의 `DB_URL`이 가리키는 로컬 MySQL을 사용합니다. 테스트가 만든 데이터는 끝나면 지웁니다.
