# 프론트엔드 인증 연동 가이드

- 대상 API: `/api/v1`
- 기준: 현재 백엔드 구현 및 [`openapi.yaml`](<./openapi.yaml>)
- 상태: 백엔드 인증 구현에 맞춘 FE 연동 안내

## 1. 인증 흐름 요약

- Access token은 로그인/갱신 응답의 JSON으로 전달되며 유효기간은 기본 15분이다. FE 메모리에만 보관하고 `localStorage`, `sessionStorage`, IndexedDB 등에 저장하지 않는다.
- Refresh token은 `Secure; HttpOnly; SameSite=Strict` 쿠키로 설정된다. 기본 쿠키 이름은 `refreshToken`, 경로는 `/api/v1/auth`다. JavaScript에서 읽거나 응답 본문에서 찾지 않는다.
- Refresh token은 서버에서 해시로 저장되고 매 갱신마다 회전한다. 한 번 사용한 refresh token이 다시 제출되면 해당 token family가 폐기되고 그 세션의 access token도 바로 `401`이 된다.
- 회원가입은 계정만 생성한다. 로그인 세션을 만들지 않으므로 가입 성공 뒤 `/auth/login`을 호출한다.

## 2. API 계약

모든 요청/응답은 아래 경로를 기준으로 한다. 인증이 필요한 요청에는 `Authorization: Bearer <accessToken>`을 보낸다.

| Method | Path | 인증 | 성공 응답 |
|---|---|---|---|
| POST | `/auth/register` | 불필요 | `201`, `{ id, loginId, nickname, tutorialCompleted }` |
| POST | `/auth/login` | 불필요 | `200`, access token과 사용자 정보; refresh 쿠키는 `Set-Cookie` |
| POST | `/auth/refresh` | refresh 쿠키 + CSRF 검사 | `200`, 새 access token; refresh 쿠키도 회전 |
| POST | `/auth/logout` | access token(+ refresh 쿠키) | `204`, refresh 쿠키 만료 |
| GET | `/users/me` | access token | `200`, 현재 사용자 |
| PATCH | `/users/me` | access token | `200`, 갱신된 사용자 |
| PUT | `/users/me/tutorial-completion` | access token | `204`; 튜토리얼을 끝냈거나 건너뜀 |
| PATCH | `/users/me/password` | access token | `204`; 모든 세션 폐기(쓰던 access token도 바로 401) |
| POST | `/users/me/withdrawal` | access token | `204`; 계정과 모든 데이터 삭제, refresh 쿠키 만료 |

### 회원가입

```http
POST /api/v1/auth/register
Content-Type: application/json

{
  "loginId": "traveler01",
  "password": "a-strong-password",
  "nickname": "여행자"
}
```

`loginId`는 최대 100자, `password`는 최소 8자이며 BCrypt의 입력 제한에 따라 UTF-8 기준 72바이트 이하여야 한다. `nickname`은 최대 50자다. 서버는 login ID와 nickname의 앞뒤 공백을 제거한다. 중복 login ID는 `409 LOGIN_ID_ALREADY_EXISTS`다. 비밀번호가 유효하지 않으면 `400`을 반환한다.

### 로그인

```http
POST /api/v1/auth/login
Content-Type: application/json

{
  "loginId": "traveler01",
  "password": "a-strong-password"
}
```

성공 응답 예시:

```json
{
  "accessToken": "<access-token>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "id": "123",
    "loginId": "traveler01",
    "nickname": "여행자",
    "tutorialCompleted": false
  }
}
```

`id`는 JSON number가 아닌 문자열이다. Access token은 애플리케이션 메모리에 저장하고, 이후 보호 API 요청의 `Authorization` 헤더에만 사용한다. Refresh 쿠키는 브라우저가 관리하며 FE 코드에서 읽지 않는다.

잘못된 비밀번호와 존재하지 않는 login ID는 같은 `401 INVALID_CREDENTIALS` 응답이다. 로그인 시도 제한에 걸리면 `429 RATE_LIMITED`와 `Retry-After`(초) 응답 헤더가 오므로, FE는 해당 값을 기준으로 재시도 시점을 안내하고 자동 반복 요청을 중단한다. 실패는 로그인 ID별(기본 15분 5회)과 클라이언트 IP별(기본 15분 100회)로 따로 세며, 응답은 어느 한도인지 알려 주지 않는다(결정 D25).

### Access token 갱신

Access token 만료로 보호 API가 `401`을 반환하면 refresh를 한 번 시도하고, 성공하면 원 요청을 한 번만 재시도한다.

```http
POST /api/v1/auth/refresh
X-Refresh-Request: 1
```

요청에는 브라우저가 보유한 refresh 쿠키가 함께 전송되어야 한다. 성공 본문은 다음과 같고, 새 refresh token은 응답의 `Set-Cookie`로 설정된다.

```json
{
  "accessToken": "<new-access-token>",
  "tokenType": "Bearer",
  "expiresIn": 900
}
```

쿠키 인증 요청에는 CSRF 검증이 적용된다. `X-Refresh-Request: 1` 헤더를 추가하고, 브라우저가 자동으로 보내는 `Origin`이 백엔드의 `AUTH_ALLOWED_ORIGINS`에 등록되어야 한다. FE JavaScript에서 `Origin` 헤더를 직접 설정하지 않는다.

동시에 여러 요청이 `401`을 받더라도 refresh를 병렬 호출하면 안 된다. Refresh token은 일회 사용 후 회전하므로, 병렬 요청은 이전 쿠키를 재사용해 세션 family를 폐기할 수 있다. API client에 **single-flight** 처리를 두어 refresh Promise 하나를 공유하고, refresh가 끝난 후 대기 중인 원 요청을 각각 한 번만 재시도한다. 여러 브라우저 탭을 지원한다면 탭 간에도 중복 갱신을 조정한다.

Refresh가 `401`이거나 CSRF 검증이 `403`이면 새 access token을 발급할 수 없는 상태다. 메모리의 access token과 사용자별 Pinia 상태를 비우고 로그인 화면으로 이동한다. 갱신 요청 자체를 다시 refresh하지 않으며, 원 요청도 반복하지 않는다.

### 로그아웃

```http
POST /api/v1/auth/logout
Authorization: Bearer <access-token>
X-Refresh-Request: 1
```

요청 Origin이 허용 목록에 있어야 한다. refresh 쿠키가 있으면 함께 보내며, 없어도 access token의 세션은 폐기된다. 성공 시 `204`와 만료된 refresh 쿠키를 받는다. 서버는 이 세션만 폐기하고 다른 기기의 세션은 유지한다. 폐기된 세션의 access token은 만료 전이라도 바로 `401`이다(결정 D27). 서버가 세션을 폐기한 뒤, FE도 access token과 사용자별 메모리 상태를 즉시 비운다. 로그아웃이 `401`이면 access token만 만료되고 세션은 살아 있을 수 있으므로, refresh를 한 번 하고 새 토큰으로 다시 로그아웃한다. Refresh도 `401`이면 이미 끝난 세션이므로 로컬 상태만 비운다.

### 내 계정

`GET /users/me`는 현재 로그인 계정을 반환한다. 닉네임은 다음과 같이 수정한다.

```http
PATCH /api/v1/users/me
Authorization: Bearer <access-token>
Content-Type: application/json

{ "nickname": "새 닉네임" }
```

첫 로그인 튜토리얼(결정 D49): 사용자 정보의 `tutorialCompleted`가 `false`면 튜토리얼을 보여 준다. 끝까지 봤을 때와 건너뛰었을 때 모두 `PUT /api/v1/users/me/tutorial-completion`을 본문 없이 부른다(`204`, 여러 번 불러도 같다). 갱신(`/auth/refresh`) 응답에는 사용자 정보가 없으므로 세션을 복구한 뒤에는 `GET /users/me`의 값을 쓴다.

비밀번호 변경:

```http
PATCH /api/v1/users/me/password
Authorization: Bearer <access-token>
Content-Type: application/json

{
  "currentPassword": "현재 비밀번호",
  "newPassword": "a-new-strong-password"
}
```

비밀번호 변경 성공 후 서버는 사용자의 모든 세션을 폐기한다. 이 요청에 쓴 것을 포함해 기존 access token은 바로 `401`이 되므로 FE는 성공 응답을 받으면 현재 access token 및 사용자 상태를 제거하고 재로그인을 요구한다.

### 회원 탈퇴

```http
POST /api/v1/users/me/withdrawal
Authorization: Bearer <access-token>
Content-Type: application/json

{ "currentPassword": "현재 비밀번호" }
```

즉시 처리되며 되돌릴 수 없다(결정 D38). 성공하면 `204`와 만료된 refresh 쿠키를 받고, 모든 기기의 access token과 refresh token이 바로 `401`이 된다. 틀린 비밀번호는 `400 INVALID_CURRENT_PASSWORD`다. 실패 횟수는 로그인 실패와 함께 세며, 한도를 넘으면 `429 RATE_LIMITED`와 `Retry-After`가 오고 그동안 로그인도 막힌다. 같은 로그인 ID로 다시 가입할 수 있지만 이전 데이터와 이어지지 않는다. 화면 문구와 오류별 안내는 [`contract-alignment.md`](<./contract-alignment.md>) 13장 33번을 따른다.

## 3. 브라우저 요청 설정

Fetch 사용 시 쿠키가 포함되도록 `credentials: "include"`를 설정한다. Axios를 사용한다면 `withCredentials: true`를 설정한다.

```ts
const response = await fetch(`${apiBaseUrl}/auth/login`, {
  method: "POST",
  credentials: "include",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ loginId, password }),
});
```

Refresh/logout 요청에는 추가로 `X-Refresh-Request: 1`을 넣는다. 로그인 응답의 `Set-Cookie`는 브라우저 전용 헤더이므로 FE에서 읽거나 직접 저장하지 않는다.

백엔드 CORS는 credential 요청에 대해 명시된 origin만 허용한다. `AUTH_ALLOWED_ORIGINS`에는 scheme과 port를 포함한 FE origin을 정확히 등록해야 하며 `*`는 사용할 수 없다(하위 도메인이 바뀌는 미리보기 배포는 `AUTH_ALLOWED_ORIGIN_PATTERNS`에 `https://*.preview.example.com` 형식으로 등록). local 프로필 기본값은 `http://localhost:5173,http://127.0.0.1:5173`이고, 프로필 없는 배포에는 기본값이 없어 설정하지 않으면 교차 출처 요청이 모두 403이다. 기본 refresh cookie는 Secure이므로 HTTP 로컬 개발에서만 `REFRESH_COOKIE_SECURE=false`를 설정한다. 서로 다른 사이트 간 쿠키가 필요한 HTTPS 배포에서는 `REFRESH_COOKIE_SAME_SITE=None`과 Secure을 함께 사용하고, 정확한 FE origin을 allowlist에 등록한다.

## 4. FE 상태 및 오류 처리 권장사항

1. 앱 시작 시 access token이 메모리에 없다면 refresh를 한 번 호출해 세션을 복구하고, 성공하면 `/users/me`를 조회한다. Refresh 실패는 비로그인 상태로 처리한다.
2. 보호 API 응답이 `401`이면 refresh를 최대 한 번만 수행하고, 원 요청도 최대 한 번 재시도한다. 로그인·회원가입·refresh 요청 자체에는 이 재시도 로직을 적용하지 않는다.
3. `403 CSRF_VALIDATION_FAILED`는 로그인 만료와 구분해 Origin allowlist와 `X-Refresh-Request` 설정을 확인한다.
4. `429 RATE_LIMITED`는 `Retry-After`를 사용해 대기 안내를 표시한다. 반복적인 자동 로그인 재시도는 하지 않는다.
5. 회원가입의 `409 LOGIN_ID_ALREADY_EXISTS`는 login ID 입력 오류로 표시한다. 로그인 `401 INVALID_CREDENTIALS`는 계정 유무를 특정하지 않는 일반 오류로 표시한다.
6. 로그아웃, refresh 실패, 사용자 전환 시 Pinia와 기타 메모리 캐시의 이전 사용자 데이터를 제거한다. Access token, 비밀번호, refresh 쿠키를 콘솔·분석 도구·오류 추적 서비스에 기록하지 않는다.

오류 응답은 `application/problem+json`이며 `status`, `detail`, `code`, `traceId`를 포함한다. FE는 사용자에게 보여줄 문구를 `code`/상태에 따라 정하고, 서버의 `detail`을 그대로 내부 진단 로그에 남기지 않는다.

## 5. 현재 백엔드 범위

현재 구현된 인증 경로는 이 문서의 API 목록이다. 나머지 여행·소비 등의 API 계약은 OpenAPI에 정의되어 있어도 아직 백엔드 endpoint가 구현되지 않았을 수 있으므로, 기능 연동 전에 실제 구현/배포 여부를 확인한다. API 변경 시 이 가이드와 OpenAPI 계약을 함께 갱신한다.
