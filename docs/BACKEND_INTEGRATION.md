# AI약이 프론트엔드-백엔드 연동 가이드

이 문서는 `iyagi-pharmacy_front` 목업을 기준으로 백엔드 서버와 API를 구현하는 개발자 또는 AI를 위한 계약 초안이다. 현재 화면은 Vue 3의 로컬 목 데이터로 동작하며 실제 인증, 파일 저장, 결제, 지도, AI/DUR 조회는 연결되지 않았다.

## 1. 실행과 주요 코드

```bash
npm ci
npm run dev
npm run build
```

- 라우터: `src/router/index.ts`
- 공통 계약 타입: `src/types/contracts.ts`
- 목 데이터: `src/data/mockData.ts`
- 소비자 예약 상태 UI: `src/views/ReservationDetailView.vue`
- 약국 담당자 상태 처리 UI: `src/views/StaffReservationView.vue`
- AI 대화 UI: `src/views/ConsultView.vue`
- 회원가입 단계 UI: `src/views/SignupView.vue`

## 2. 역할과 접근 권한

| 역할 | 허용 범위 |
|---|---|
| `CONSUMER` | 본인 프로필, 본인·가족 복약 정보, 본인 AI 대화, 본인 예약·결제·채팅 |
| `PHARMACY_STAFF` | `pharmacies.staff_user_id`로 연결된 소속 약국의 예약·처방전·채팅 |

모든 상세 API는 URL의 ID만 신뢰하지 말고 로그인 사용자와 자원 소유권을 서버에서 검증한다. 권한 없는 요청은 `403`, 존재하지 않거나 노출하면 안 되는 자원은 정책에 따라 `404`를 반환한다.

## 3. 프론트 라우트와 필요한 서버 데이터

| 경로 | 화면 | 핵심 데이터/상태 |
|---|---|---|
| `/` | 소비자 홈 | 진행 중 예약, 가까운 제휴 약국, 다음 복약 알림 |
| `/login` | 소비자 로그인 | 기본 로그인, 소셜 로그인 진입 |
| `/signup` | 단계형 회원가입 | 계정, 프로필 사진, 나이·성별, 연락처·지역, 약관 2종, 소셜 추가정보 |
| `/mypage` | 마이페이지 | 계정·프로필, 제휴 신청 및 상태 |
| `/pharmacies` | 약국 검색·지도 | 검색어, 운영 중, 픽업 가능, 위치, 선택 약국 |
| `/pharmacies/:id` | 약국 상세 | 운영시간, 제휴 상태, 픽업 가능 여부 |
| `/pickup/:pharmacyId?` | 픽업 신청 | 경로로 선택한 약국, 처방전 1개, 픽업 시각, 메모, 테스트 결제 |
| `/pickup/error` | 신청 실패/권한 오류 | 결제 실패, 입력 유지 재시도, 접근 불가 안내 |
| `/reservations` | 내 예약 | 상태 필터, 페이지 이동 |
| `/reservations/:id` | 소비자 예약 상세 | 처방전, 결제, 진행 상태, 추가 요청, 채팅 진입 |
| `/chat/:id` | 소비자 예약 채팅 | 예약당 단일 채팅방, 메시지 이력 |
| `/medications` | 본인·가족 복용약 | 프로필별 활성 약, 다음 알림 |
| `/medications/new` | 복용약 등록 | 공식 품목 또는 직접 입력, 복용 기간, 처방 일수, 유통기한 |
| `/medications/:id` | 복용약 상세 | 복용 정보와 공식 품목 정보 구분 |
| `/medications/:id/edit` | 복용약 수정 | 소유권 검증 후 수정 |
| `/reminders` | 알림 목록 | 대상·종류·현지시각·요일·활성 여부 |
| `/reminders/new` | 알림 등록 | 복용약 연결, 종류, 시간대, 반복 요일 |
| `/reminders/:id/edit` | 알림 수정 | 활성/비활성과 다음 발송 시각 재계산 |
| `/consult` | AI 상담 | 증상·사진·병용 대화와 후속 질문 |
| `/consult/history` | 이전 대화 | 사용자별 대화 목록과 재진입 |
| `/drugs/:id` | 의약품 상세 | 공식 품목, 효능, 용법, 주의, 부작용, 출처 |
| `/staff/login` | 약국 담당자 로그인 | 소속 약국 담당 계정 인증 |
| `/staff` | 담당 약국 예약 목록 | 상태 필터, 페이지 이동, 업무 현황 |
| `/staff/reservations/:id` | 담당자 예약 상세 | 처방전 확인, 확정, 현장 결제, 픽업 완료 |
| `/staff/chat/:id` | 약국 예약 채팅 | 소속 약국 예약의 메시지 이력 |

### 목업의 ID 및 상태 연결 규칙

- `src/data/mockData.ts`가 약국, 예약, 복용약, 알림, AI 대화의 공용 목 데이터 원본이다. 목록에서 선택한 `id`를 상세·수정·채팅 경로까지 유지한다.
- 유효하지 않은 약국·예약·복용약·알림 ID는 임의의 첫 항목으로 대체하지 않고 찾을 수 없음 상태를 표시한다. 실제 서버도 권한 정책에 따라 `404` 또는 `403`을 반환해야 한다.
- 예약 상태는 예약별로 관리하며 `PENDING`에서만 확정할 수 있다. 담당자 목록, 상세, 채팅은 같은 예약 상태와 약국 정보를 사용한다.
- 현장 결제 금액은 완료 요청에 포함되며 완료 화면은 서버가 저장해 반환한 값을 표시한다.
- 복용 완료는 `reminderId + scheduledAt` 단위로 저장한다. 서버에서 프로필 소유권과 해당 알림의 소속을 모두 확인한다.
- `/consult?conversationId=:id`는 기존 대화의 유형과 순서가 보존된 메시지를 복원한다. 약 상세 왕복에도 같은 `conversationId`를 전달한다.
- 사진 상담 목업은 선택 파일명과 식별 후보를 대화에 표시한다. 실제 파일 저장 키, 분석 결과 카드의 영속화 범위는 API 계약에서 확정한다.
- 아이디 기억하기는 `iyagi.rememberedLoginId` 키를 사용하는 클라이언트 편의 기능이며 비밀번호나 세션 토큰을 저장하지 않는다.

## 4. 데이터 모델과 ERD 매핑

공통 기본키는 `id`이며 시간은 ISO-8601 UTC로 전송하고 화면에서 현지 시간으로 변환한다.

1. `users`: 로그인 ID, 이메일, 비밀번호 해시, 이름, 닉네임, 나이, 성별, 전화번호, 지역, 역할, 프로필 이미지 키.
2. `user_social_accounts`: 사용자와 OAuth 제공자·subject 연결. `(provider, provider_subject)` 고유.
3. `user_sessions`: 세션 토큰 해시, 만료·철회 시각.
4. `pharmacies`: 담당 사용자, 위치·운영시간·제휴 상태·자격증 저장 키.
5. `pickup_reservations`: 소비자, 약국, 픽업 시각, 처방전 저장 키, 상태와 확정·완료 시각.
6. `payments`: 예약, 테스트 결제 시도 키, 금액, 결제·환불 상태.
7. `pickup_chat_rooms`: 예약 고유 FK. 예약당 최대 한 개.
8. `pickup_chat_messages`: 채팅방, 발신자, 내용, 전송 시각.
9. `medication_profiles`: 소유 사용자, 본인·가족 이름과 관계.
10. `user_medications`: 프로필, 선택적 공식 품목, 직접 입력명, 복용 기간, 처방 일수, 유통기한, 상태.
11. `medication_reminders`: 복용약, 알림 종류, 현지 시각, 시간대, 요일 마스크, 다음 발송 시각, 활성 여부.
12. `drug_products`: 공식 품목 코드와 허가 정보, 낱알 식별, 사용기간, 공식 출처.
13. `dur_interactions`: 두 공식 품목, DUR 규칙 코드, 근거, 출처, 갱신 시각.
14. `ai_conversations`: 사용자, 상담 유형, 순서가 보존된 메시지, 생성·갱신 시각.
15. `user_consents`: 사용자, 약관 종류, 문서 버전, 동의 시각.

프론트 초안 타입은 `src/types/contracts.ts`에 있으며 API 스키마가 확정되면 해당 파일을 단일 기준으로 갱신한다.

## 5. 상태와 핵심 불변 조건

### 예약

정상 전이:

```text
PENDING -> CONFIRMED -> COMPLETED
```

- 승인된 제휴 약국에만 신청할 수 있다.
- 예약에는 전자처방전 파일이 정확히 한 개 필요하다.
- `CONFIRMED` 전이는 채팅방 생성과 같은 DB 트랜잭션에서 처리한다.
- `pickup_chat_rooms.reservation_id`는 고유해야 한다.
- 중복 확정 요청은 멱등 처리하거나 명확한 `409`를 반환한다.
- 완료된 예약을 다시 확정하거나 완료할 수 없다.

### 결제

```text
READY -> PAID | FAILED
PAID -> REFUNDED
```

- 결제 시도 키는 멱등 키로 사용한다.
- 테스트 결제 실패 시 예약 신청 화면의 처방전·약국·픽업 시각·메모를 클라이언트가 복원할 수 있어야 한다.
- 환불 정책과 예약 종료 후 조건은 미확정이므로 구현 전에 확정한다.

### 약국 제휴

```text
PENDING -> APPROVED | REJECTED
```

약국당 담당 계정은 하나이며 담당자 발급·소속 검증 방식은 서버 정책 확정이 필요하다.

## 6. 권장 REST API

실제 URI 명명은 서버 규칙에 맞게 조정할 수 있으나 자원 경계와 권한은 유지한다.

### 인증·사용자

```text
POST   /api/auth/login
POST   /api/auth/logout
POST   /api/auth/signup
POST   /api/auth/social-signup
GET    /api/v1/auth/oauth/{provider}/start
GET    /api/v1/auth/oauth/{provider}/callback
GET    /api/users/me
PATCH  /api/users/me
POST   /api/users/me/profile-image
GET    /api/users/me/consents
POST   /api/users/me/consents
```

회원가입 요청에는 `loginId`, `email`, `password`, `fullName`, `nickname`, `birthDate`, `gender`, `phoneNumber`, `regionCode`, 약관 종류별 `documentVersion`이 필요하다. 이메일 인증 토큰도 함께 제출한다. `birthDate`는 `YYYY-MM-DD` 형식이며, 한국 날짜 기준 만 1~120세를 허용한다. 로그인 및 `GET /api/auth/me` 응답의 `birthDate`와 `age`는 저장된 생년월일과 조회 시 계산한 만 나이다. 생년월일이 없는 계정은 두 필드에 `null`을 반환한다.

미연결 소셜 계정의 콜백은 `/signup/social#<가입 시도 ID>`로 이동한다. 이 폼은 개설 시 받은 ID를 `X-Signup-Attempt` 헤더에 담아 같은 브라우저 세션에서 `POST /api/auth/social-signup`으로 제출한다. JSON과 사진을 첨부한 multipart 모두 일반 가입과 같은 본문을 사용한다. 다른 소셜 인증을 시작했거나 세션이 만료되면 `409 SOCIAL_SIGNUP_EXPIRED`를 표시하고 재인증한다. 일반 가입 API로 재시도하면 안 된다.

배포 시 프론트와 백엔드 모두 전용 경로를 지원하는지 확인한 뒤 소셜 로그인을 공개한다. 이전 버전에서 이미 열린 소셜 폼은 일반 가입 폼과 같은 URL을 사용하므로 새 콜백부터 다시 시작해야 한다. 소셜 경로는 DB 연결 테이블과 두 식별자의 복합 고유 인덱스를 확인하며 준비되지 않은 환경에서는 `503 SOCIAL_SCHEMA_UNAVAILABLE`를 반환한다.

### 기본 로그인과 세션

- `POST /api/auth/login`: `{ "loginId": "user01", "password": "...", "autoLogin": false }`. 성공 응답은 기존 `ApiResponse` 형식의 `data: { id, loginId, nickname, role, pharmacyId, regionCode }`이며, `IYAGI_SESSION` HttpOnly 쿠키를 설정한다. 토큰은 본문에 포함하지 않는다.
- `autoLogin: false`는 8시간, `true`는 14일의 **고정 만료** 세션이다. 서버는 `user_sessions.token_hash`의 `VARBINARY` 형식에 맞춰 SHA-256 해시 32바이트와 사용자 ID, 만료 시각, 철회 시각을 저장한다. `autoLogin`은 필수 불리언이다.
- `GET /api/auth/me`: 같은 사용자 정보를 반환한다. 쿠키 없음은 `401 / UNAUTHENTICATED`, 만료 또는 철회는 `401 / SESSION_EXPIRED`다. DB에 없는 토큰도 `UNAUTHENTICATED`다.
- `POST /api/auth/logout`: 가능한 서버 세션을 철회하고 쿠키를 즉시 만료한다. 이미 로그아웃했거나 쿠키가 없어도 `200`과 `{ "success": true, "data": null, "code": null, "message": null }`을 반환한다.
- 로그인 정보가 틀리거나 계정이 없으면 동일한 `401 / INVALID_CREDENTIALS`를 반환한다. 오류 응답도 기존 API와 같이 `success`, `data`, `code`, `message`를 포함한다.
- 브라우저는 먼저 `GET /api/auth/csrf`를 호출해 `data.token`을 읽고, 로그아웃 및 이후의 보호된 상태 변경 요청에 `X-XSRF-TOKEN: <token>`을 보낸다. `XSRF-TOKEN` 쿠키는 브라우저가 함께 전송한다. 로그인·회원가입·이메일 인증 요청은 CSRF 검사를 제외한다.
- `IYAGI_SESSION`은 `Path=/`, `HttpOnly`이며 기본 `SameSite=Lax`다. 로컬 HTTP 개발 환경에서는 `Secure=false`, 운영 HTTPS에서는 `AUTH_COOKIE_SECURE=true`로 설정한다. 프론트와 API가 서로 다른 사이트에 있다면 HTTPS에서 `AUTH_COOKIE_SAME_SITE=None`을 설정한다. 운영 프론트 Origin은 `FRONTEND_ORIGINS`에 명시한다. 프론트는 `credentials: 'include'`를 사용하고 세션 토큰을 저장하지 않는다.
- 약국 담당자 응답의 `pharmacyId`는 `pharmacies.staff_user_id`로 조회한다. 담당 약국이 연결되지 않았다면 `null`이다. 예약·처방전·채팅의 소유권은 각 API에서 별도로 확인한다.

### 회원가입 지역 선택

백엔드는 행정안전부 법정동코드에서 현존 시·군·구의 앞 5자리 코드를 `regions` 테이블에 보관한다. 세종특별자치시는 별도 시·군·구가 없어 `36110`을 선택지로 제공한다. 지역 목록은 `docs/sql/regions.sql`을 MySQL에 실행해 적재하며, 이 파일은 `scripts/generate-regions.ps1`로 공식 ZIP에서 다시 생성할 수 있다. 애플리케이션은 `ddl-auto=validate`이므로 SQL을 먼저 적용해야 시작한다.

- `GET /api/regions/provinces` → `{ "success": true, "data": [{ "code": "11", "name": "서울특별시" }], "code": null, "message": null }`
- `GET /api/regions/districts?provinceCode=11` → `{ "success": true, "data": [{ "code": "11560", "name": "영등포구" }], "code": null, "message": null }`
- 두 API는 로그인 없이 호출할 수 있다. 존재하지 않는 시·도 코드는 `400 / AUTH_011`을 반환한다.
- 가입 요청의 `regionCode`에는 위 시·군·구 응답의 `code`를 전달한다. 존재하지 않는 코드도 `400 / AUTH_011`이다. 화면에 표시할 이름은 지역 조회 응답으로 매핑한다.
- 로컬 프론트 출처 `http://localhost:5173`은 CORS에 허용된다. 다른 주소를 쓸 때는 백엔드의 `FRONTEND_ORIGINS` 환경 변수에 쉼표로 구분해 추가한다. 쿠키 기반 로그인 요청에는 프론트에서 `credentials: 'include'`를 사용한다.

기본 회원가입은 사진 없이 `application/json`으로 요청하거나, `multipart/form-data`로 요청할 수 있다. 멀티파트의 `signup`은 위 가입 정보를 담은 `application/json` 파트이고, `profileImage`는 선택 파일 파트다. JPG 또는 PNG 한 장(최대 5 MB)을 받을 수 있다. 사진이 없으면 `users.profile_image_storage_key`는 `NULL`이며 화면에서 기본 이미지를 사용한다. 사진을 첨부하면 로컬 저장 경로(`APP_STORAGE_ROOT`, 기본 `./storage`)에 보관하고 DB에는 저장소 키를 남긴다.

- `GET /api/auth/nickname-availability?nickname=약이`는 비로그인 요청을 허용한다. 확인 성공 응답은 HTTP 200, `success: true`, `data.available: true | false`와 안내 메시지를 반환한다. 요청에는 URL 인코딩을 적용한다.
- 닉네임은 1~50자이며 앞뒤와 내부 공백을 허용하지 않는다. 공백이 있으면 조회와 가입 모두 `400 / AUTH_005`를 반환하므로 프론트에서도 공백을 임의로 제거하기 전에 입력을 검증한다. 실제 가입에서는 중복 시 `409 / AUTH_004`를 반환한다.
- 비밀번호는 영문 대문자·소문자와 특수문자를 하나씩 포함하고 8자 이상, UTF-8 기준 72바이트 이하여야 한다. 이름은 앞뒤 공백 제외 두 글자 이상이며 숫자를 포함할 수 없다. 나이는 1~120 사이의 정수다. 전화번호는 `010`이면 11자리, `011·016·017·018·019`이면 10~11자리를 허용한다. 하이픈 형식(`010-1234-5678`, `011-123-4567`, `011-1234-5678`)도 허용하고 숫자만 저장한다. 성별의 화면 표기 '비밀'은 API에서 `OTHER`다.
- 기존 MySQL에는 서버를 시작하기 전에 [닉네임 공백 금지 마이그레이션](sql/signup-nickname-no-whitespace.sql)을 적용한다. 사전 점검 결과가 0인지 확인한 뒤 적용한다. 이전 `nickname_key` 스크립트를 실행하지 않은 환경에도 새 스크립트만 적용하면 된다.

기본 가입 첫 단계의 추가 API는 다음과 같다.

- `GET /api/auth/login-id-availability?loginId=...`는 비로그인 상태에서 `200`과 `data.available`을 반환한다. 가입 시에도 중복을 재확인한다.
- `POST /api/auth/email-verifications`에 `{ "email": "user@example.com" }`을 보내면 인증코드를 발송한다. 이미 가입한 주소에도 같은 방식으로 응답한다. 성공은 `202`이며 `data.expiresInSeconds`와 `data.resendAfterSeconds`를 반환한다.
- `POST /api/auth/email-verifications/confirm`에 `{ "email": "user@example.com", "code": "012345" }`를 보내면 `200`과 `data.emailVerificationToken`을 반환한다. 이 토큰은 20분 동안 해당 이메일의 가입에 사용할 수 있다. 이미 가입한 이메일은 올바른 코드로 확인한 뒤에만 `409 / AUTH_002`를 반환한다.
- 최종 가입에는 `emailVerificationToken`이 필수다. 사진이 있으면 이 토큰도 멀티파트의 `signup` JSON 안에 넣는다. 성공 시 토큰을 한 번만 소비하며, 이메일 주소를 바꾸면 다시 인증한다.
- `AUTH_007`은 잘못됐거나 만료된 코드, `AUTH_008`은 발송 제한, `AUTH_009`는 사용할 수 없는 가입 증명, `AUTH_010`은 메일 발송 실패를 뜻한다.
- 로컬 MySQL에 [이메일 인증 기록 SQL](sql/signup-email-verifications.sql)을 적용한 뒤 서버를 실행한다. 메일 주소와 앱 비밀번호는 `SMTP_USERNAME`, `SMTP_PASSWORD`로 설정한다. 재시작 후에도 인증 증명을 유지하거나 서버를 여러 대 실행하려면 충분히 긴 임의의 비밀값을 `EMAIL_VERIFICATION_HMAC_KEY`에 동일하게 설정한다.

### 약국

약국 검색 화면과 제휴 관리용 API 초안은 다음과 같다. 메인 지도용 구현 계약은 아래에 따로 적었다.

#### 약국 개설자 제휴 신청 API (구현)

`POST /api/pharmacy-partnerships`는 로그인한 소비자 계정으로 호출한다. `multipart/form-data`의
`application` 파트에 아래 JSON을 보내고, `pharmacistLicense`와 `pharmacyRegistration` 파트에
각각 JPG·PNG·PDF 파일 한 개를 첨부한다. 파일당 최대 5MB이며 전체 요청은 최대 11MB다.
상태 변경 요청에는 로그인 쿠키와 CSRF 헤더가 필요하다.

```json
{
  "externalCode": "123456789",
  "pharmacyName": "미소약국",
  "pharmacyAddress": "대전광역시 유성구 ...",
  "pharmacyPhone": "042-000-0000",
  "openingHours": {"1": {"opensAt": "09:00", "closesAt": "18:00"}},
  "ownerName": "개설자 이름",
  "pharmacistLicenseNumber": "면허번호",
  "ownerConfirmed": true
}
```

`openingHours`에는 영업하는 요일만 넣는다. `1`부터 `7`은 월요일부터 일요일이며 휴무 요일은
생략한다. 한 요일 이상 영업해야 한다. `ownerName`은 로그인 계정의 `full_name`과 일치해야 한다.
신청 성공 시 HTTP 201과 `data.status: "PENDING"`을 반환한다. 신청만으로는 약국 담당 권한이나
제휴 표시가 부여되지 않는다. `GET /api/pharmacy-partnerships/me`는 가장 최근 신청을 반환하며,
신청 내역이 없으면 `data: null`이다. 조회 응답에는 서류의 저장 키를 포함하지 않는다.
조회 응답에는 기존 신청 정보와 `hasPharmacistLicense`, `hasPharmacyRegistration` 불리언이 포함된다.

`PENDING` 또는 `REJECTED` 신청은 `PUT /api/pharmacy-partnerships/me`로 수정할 수 있다. 로그인 쿠키와
`X-XSRF-TOKEN` 헤더가 필요하며, 요청은 최초 신청과 같은 `multipart/form-data` 형식이다.
`application` JSON 파트는 필수이고, `pharmacistLicense`·`pharmacyRegistration` 파일 파트는
선택이다. 생략한 파일은 기존 서류를 유지하고, 첨부한 파일만 교체한다. `PENDING` 수정은
신청 시각과 상태를 유지한다. `REJECTED` 재신청은 같은 신청 ID를 `PENDING`으로 바꾸고 신청
시각을 갱신하며 반려 사유와 심사 시각을 `null`로 초기화한다. 이전 서류는 DB 반영 성공 후 정리한다.

`DELETE /api/pharmacy-partnerships/me`는 `PENDING` 또는 `REJECTED` 신청을 취소한다. 로그인 쿠키와
`X-XSRF-TOKEN` 헤더가 필요하다. 취소 성공 시 HTTP 200과 `data: null`을 반환한다. 이전에
반려된 행이 남아 있으면 함께 삭제해 이후 `GET .../me`가 `data: null`을 반환하게 한다.
증빙 파일은 DB 삭제가 확정된 뒤 정리한다. 승인된 신청은 수정·취소할 수 없다. 신청 내역이
없으면 `404 / PARTNERSHIP_NOT_FOUND`, 현재 상태가 허용되지 않으면 `409 / PARTNERSHIP_INVALID_STATE`다.
DB에 `CANCELLED` 상태를 추가하지 않으므로 취소한 신청과 반려 이력은 복원할 수 없다.

심사 API는 `ADMIN` 역할만 사용할 수 있다. 일반 회원가입에서는 ADMIN을 발급하지 않는다.
`GET /api/admin/pharmacy-partnerships?status=PENDING&page=0&size=20`은 최신 신청순으로
`content`, `page`, `size`, `totalElements`, `totalPages`를 반환한다. `status`는 생략하거나
`PENDING`, `APPROVED`, `REJECTED` 중 선택한다. `page`는 0부터, `size`는 1~100이다.
목록 항목에는 `id`, `pharmacyName`, `pharmacyAddress`, `ownerName`, `status`, `submittedAt`만 포함한다.
`GET /api/admin/pharmacy-partnerships/{id}`는 신청 상세를 반환한다. 상세의 `openingHours`는
영업 요일만 담은 JSON 객체이며, 서류 저장 키와 원본 파일명은 반환하지 않는다.

`GET /api/admin/pharmacy-partnerships/{id}/documents/pharmacist-license`와
`.../pharmacy-registration`은 서류를 첨부파일로 다운로드한다. `Content-Type`은 PDF·PNG·JPEG를
구분하고, `Content-Disposition`에는 종류별 안전한 이름을 사용한다.
`POST /api/admin/pharmacy-partnerships/{id}/approve`는 약국 등록·담당자 역할 변경·신청 승인 상태를
한 트랜잭션에서 처리한다. 신청 행을 잠가 중복 심사를 방지하며, 약국 외부 ID의 고유 인덱스도
동시 승인에서 중복을 막는다. `POST /api/admin/pharmacy-partnerships/{id}/reject`는
`{"rejectionReason":"반려 사유"}`를 받으며, 공백을 제외한 1~500자여야 한다.
두 POST 요청에는 세션 쿠키와 `X-XSRF-TOKEN` 헤더가 필요하다.
관리자 계정 발급은 별도 운영 절차로 수행한다. 현재 테이블에는 심사 관리자 ID와 원본 파일명
컬럼이 없어 이 두 값은 저장·반환하지 않는다.

중복 대기 신청과 등록된 약국은 `409 / PARTNERSHIP_DUPLICATE`, 심사 완료 후 재심사는
`409 / PARTNERSHIP_INVALID_STATE`, 잘못된 서류는 `400 / PARTNERSHIP_INVALID_FILE`이다.
약국 외부 ID 중복은 `409 / PHARMACY_EXTERNAL_CODE_DUPLICATED`, 담당 계정 중복은
`409 / PHARMACY_STAFF_ALREADY_ASSIGNED`, 반려 사유 오류는 `400 / REJECTION_REASON_REQUIRED`,
관리자 권한 부족은 `403 / ADMIN_ACCESS_DENIED`를 반환한다.
서류 내용과 신청 약국이 실제로 일치하는지는 관리자가 승인 전에 확인한다.

```text
GET    /api/pharmacies?query=&openNow=&pickupAvailable=&lat=&lng=&page=
POST   /api/pharmacy-partnerships
GET    /api/pharmacy-partnerships/me
```

메인 지도에서 가입 지역의 약국을 찾을 때는 세션 쿠키와 함께
`GET /api/pharmacies?regionCode=11560&page=1`을 호출한다. `page` 기본값은 1이며 요청 범위는 1~3이다.
검색은 시·도 및 시·군·구 이름과 약국 분류를 사용한 [카카오 로컬 키워드 검색](https://developers.kakao.com/docs/ko/local/dev-guide)이라, 카카오가 반환하는 지역별 검색 후보를 제공한다.

```json
{
  "success": true,
  "data": {
    "regionCode": "11560",
    "regionName": "서울특별시 영등포구",
    "page": 1,
    "isEnd": true,
    "pharmacies": [
      {
        "externalId": "12345",
        "pharmacyId": 42,
        "name": "예시약국",
        "latitude": 37.526,
        "longitude": 126.896,
        "partnershipApproved": true,
        "todayOpeningHours": { "opensAt": "08:30", "closesAt": "19:00" },
        "openingStatus": "OPEN"
      }
    ]
  },
  "code": null,
  "message": null
}
```

- 외부 검색 결과가 비어 있으면 `data.pharmacies`는 빈 배열이다. 제휴 승인된 DB 약국과 매칭된 경우에만 그 약국의 내부 `pharmacyId`를 반환한다. 나머지는 `pharmacyId: null`과 `partnershipApproved: false`를 반환한다.
- 서버 환경변수 `KAKAO_REST_API_KEY`에 카카오 REST API 키를 설정한다. 키 미설정 또는 외부 조회 실패는 `503 / PHARMACY_SEARCH_UNAVAILABLE`, 유효하지 않은 지역 코드는 `400 / AUTH_011`이다.
- 제휴 조회는 `pharmacies.external_code`에 저장된 카카오 장소 ID와 `pharmacies.partnership_status = 'APPROVED'`를 기준으로 한다. 기존 외부 코드는 카카오 장소 ID일 때 이 검색 결과와 연동할 수 있다.

- `NEMC_PHARMACY_SERVICE_KEY`를 설정하면 국립중앙의료원 약국 목록에서 같은 지역의 운영시간을 조회한다. 이름과 주소 또는 전화번호가 일치하는 후보가 한 건일 때만 붙인다. 공공 API가 실패하거나 일정이 누락된 마커도 그대로 반환한다. 4초 이내에 전체 페이지를 받은 지역 목록은 지역 코드별로 5분간 서버 메모리에 보관해 카카오 검색의 다음 페이지에서 재사용한다.
- `todayOpeningHours`는 한국 시간 기준 당일 일정이며 `null`일 수 있다. 시간은 `HH:mm` 문자열이고 자정 마감은 `24:00`이다. `openingStatus`는 등록된 일정 기준 `OPEN`, `CLOSED`, `UNKNOWN` 중 하나다. 전날 밤부터 이어지는 영업 구간도 포함한다.
- 승인 제휴 약국의 `opening_hours` JSON은 `{"1":{"opensAt":"09:00","closesAt":"18:00"}}` 형식으로 읽는다. 키 `1~7`은 월~일요일, `8`은 공휴일이다. 읽을 수 있는 등록 일정이 없으면 공공데이터를 사용한다.
- `PHARMACY_HOLIDAY_DATES`에 공휴일 날짜를 ISO 형식으로 쉼표로 구분해 설정한다. 설정된 날짜에는 공휴일 운영시간을 사용하며, 해당 시간이 비어 있으면 상태는 `UNKNOWN`이다. 자동 공휴일 조회는 연결되어 있지 않다.

#### 약국 상세

- 일반 약국은 세션 쿠키를 포함해 `GET /api/pharmacies/kakao/{externalId}?regionCode=11560`를 호출한다. 지역 검색에서 조회할 수 있는 최대 3페이지에서 카카오 장소 ID로 찾는다. 상세 URL을 만들 때 `regionCode`를 포함한다.
- DB에 등록된 약국은 `GET /api/pharmacies/{pharmacyId}`로 조회한다. 두 경로에서 모두 현재 제휴 승인 여부를 확인한다. 승인된 약국만 내부 `pharmacyId`가 내려오며 프론트는 `partnershipApproved`가 참일 때 픽업 진입을 제공한다.
- 두 경로의 공통 `data`는 아래 형식이다. 운영시간 키 `1~7`은 월~일요일, `8`은 공휴일이다. 일정 일부만 확인되면 확인된 키만 내려가고, 확인된 일정이 없으면 `openingHours`는 `null`이다. 전화번호·좌표·외부 ID도 자료에 따라 `null`일 수 있다.

```json
{
  "externalId": "10037033",
  "pharmacyId": 1,
  "name": "태평양약국",
  "address": "경기도 의정부시 태평로90번길 3",
  "phone": "031-846-2966",
  "latitude": 37.740576,
  "longitude": 127.051966,
  "partnershipApproved": true,
  "openingHours": { "1": { "opensAt": "08:30", "closesAt": "20:20" } },
  "todayOpeningHours": { "opensAt": "08:30", "closesAt": "20:20" },
  "openingStatus": "OPEN"
}
```

- 승인 약국은 DB에 등록된 일정을 우선 사용한다. 등록 일정이 없으면 지역 공공데이터에서 이름과 주소 또는 전화번호가 일치하는 후보가 한 건일 때만 운영시간을 보완한다. 공공데이터 조회 실패에도 기본 정보는 반환한다.
- 약국을 찾지 못하면 `404 / PHARMACY_NOT_FOUND`, 지역 코드가 잘못되면 `400 / AUTH_011`, 카카오 조회가 실패하면 `503 / PHARMACY_SEARCH_UNAVAILABLE`을 반환한다.

### 소비자 예약·결제

```text
POST   /api/reservations                    multipart/form-data
GET    /api/reservations/me?status=&page=
GET    /api/reservations/{reservationId}
POST   /api/reservations/{reservationId}/payments/test
```

예약 생성은 `pharmacyId`, `pickupAt`, `requestMemo`, `prescription`을 받는다. 결제와 예약 생성 순서, 보상 처리 정책을 서버에서 명시한다.

### 약국 담당자

```text
GET    /api/staff/reservations?status=&page=
GET    /api/staff/reservations/{reservationId}
POST   /api/staff/reservations/{reservationId}/confirm
POST   /api/staff/reservations/{reservationId}/reject
POST   /api/staff/reservations/{reservationId}/complete
```

`confirm`은 예약 상태 변경과 채팅방 생성을 하나의 트랜잭션으로 처리한다. 수령 완료 요청 `POST /api/staff/pickup-reservations/{reservationId}/complete`는 현장에서 받은 금액을 원 단위 정수 `additionalPaymentAmount`로 받는다.

소비자 예약 목록 `GET /api/pickup-reservations`의 `data.content[]`와 예약 상세 `GET /api/pickup-reservations/{reservationId}`의 `data`는 `additionalPaymentAmount`를 반환한다. `COMPLETED`에서는 예약금을 제외한 현장 결제액이며, 현장 결제액이 없으면 `0`이다. 다른 상태에서는 `null`이다.

### 예약 채팅

```text
GET /api/chat-rooms?page=0&size=20
GET /api/reservations/{reservationId}/chat-room
GET /api/chat-rooms/{roomId}/messages?cursor=&size=50
```

REST 응답은 공통 `ApiResponse`를 사용한다.

- 목록의 `data`는 `items`, `page`, `size`, `hasNext`를 반환한다. 화면 번호는 0부터 시작하며 목록은 채팅방 ID 내림차순이다.
- 목록 항목과 예약별 채팅방의 `data`는 `roomId`, `reservationId`, `reservationStatus`, `counterpartName`, `canSend`, `lastMessage`를 반환한다. 첫 메시지가 없으면 `lastMessage`는 `null`이다.
- 예약별 채팅방은 `requestMemo`(문자열 또는 `null`), `canEditRequestMemo`(불리언), `participants`도 반환한다. 참여자별 `userId`는 메시지의 `senderId`와 같은 정수 ID이고, `displayId`는 닉네임이다. 등록된 프로필은 `profileImageUrl`에 채팅방 참여자 전용 조회 경로를 제공하며, 사진이 없으면 `null`이다.
- 이력의 `data`는 `items`, `nextCursor`, `hasNext`, `reservationStatus`, `canSend`를 반환한다. 최신 메시지부터 반환하며, 다음 조회에는 `nextCursor` 값을 전달한다. 첫 호출에는 커서를 생략한다. `size` 기본값은 50이고 허용 범위는 1~100이다. 정렬 기준은 `sentAt DESC, messageId DESC`이며, 커서의 시각과 ID를 기준으로 이전 항목만 조회한다.
- 메시지 필드는 `messageId`, `roomId`, `senderId`, `content`, `sentAt`이다.

예약 소비자와 소속 약국 담당자가 채팅방을 이용할 수 있다. `CONFIRMED`일 때 전송할 수 있다. `CANCELLED`와 `COMPLETED`는 기존 채팅방을 읽기 전용으로 제공한다. `PENDING_CONFIRMATION`과 `REJECTED`에서는 접근할 수 없다. 채팅방이 없으면 `CHAT_ROOM_NOT_FOUND`, 참여 권한이 없으면 `RESERVATION_ACCESS_DENIED`를 반환한다.

```text
WebSocket /ws/pickup-chat
SUBSCRIBE /topic/pickup-chat/rooms/{roomId}
SEND      /app/pickup-chat/rooms/{roomId}/messages
```

WebSocket 연결에는 기존 로그인 쿠키와 허용된 프론트 출처를 사용한다. 전송 본문은 `application/json` 형식의 `{"content":"메시지"}`이며 공백만 있는 본문과 2,000자를 초과하는 입력을 거부한다. 구독 메시지는 REST 이력과 같은 필드를 사용하며 DB 저장이 커밋된 뒤 전달된다.

전송·구독 실패 시 STOMP `ERROR` 프레임의 `error-code` 및 `message` 헤더를 읽는다. `ERROR` 이후 WebSocket은 닫힌다. `INVALID_RESERVATION_STATUS`가 오면 채팅방을 다시 조회해 읽기 전용 상태를 표시한다. 재접속 시 먼저 구독하고 REST 최근 이력을 다시 불러와 `messageId`로 중복을 제거한다. 최초 진입과 재접속에서는 50건을 한 번 자동 조회한다. 이전 메시지는 사용자가 위로 스크롤할 때 `nextCursor`로 50건씩 조회한다.

`PATCH /api/staff/pickup-reservations/{reservationId}/request-memo`에 `{"requestMemo":"채팅에서 확인한 추가 요청"}`을 보낸다. 소속 약국 담당자가 `CONFIRMED` 예약에서 기존 메모를 바꿀 수 있다. 메모는 최대 1,000자이며 필드에 `null`을 전달하면 지운다. 응답의 `data`는 `reservationId`와 변경된 `requestMemo`를 반환한다. 소비자와 담당자는 채팅방 또는 예약 상세를 다시 조회하면 최신 메모를 볼 수 있다.

### 복약 관리

```text
GET    /api/medication-profiles
POST   /api/medication-profiles
PATCH  /api/medication-profiles/{profileId}
GET    /api/medication-profiles/{profileId}/medications
POST   /api/medication-profiles/{profileId}/medications
GET    /api/medication-profiles/{profileId}/doses/next
PUT    /api/medication-profiles/{profileId}/doses/{reminderId}/taken
GET    /api/medications/{medicationId}
PUT    /api/medications/{medicationId}
GET    /api/medications/{medicationId}/reminders
POST   /api/medications/{medicationId}/reminders
PATCH  /api/reminders/{reminderId}
DELETE /api/reminders/{reminderId}
```

오늘의 복약 일정 기능을 배포하기 전에 백엔드 저장소의 `docs/sql/056-medication-dose-records.sql`을 서비스 DB에 적용한다. 조회와 완료 저장, 예약 푸시 발송에서 이 테이블을 사용한다.

- `GET /api/medication-profiles/{profileId}/doses/next`는 현재 분부터 복용 기간 내 가장 이른 미완료 회차를 반환한다. 오늘 일정이 끝나면 다음 반복 날짜까지 조회한다. 알림의 시간대, 요일, 복용 기간을 반영하고 같은 시각에는 알림 ID 오름차순으로 정렬한다. 응답 예시는 `{"data":{"next":{"reminderId":21,"medicationId":12,"medicationName":"비타민 D","scheduledAt":"2026-12-23T00:00:00Z"}}}`이며 남은 일정이 없으면 `data.next`는 null이다.
- `PUT /api/medication-profiles/{profileId}/doses/{reminderId}/taken`에 로그인 세션, CSRF 헤더와 조회한 `{"scheduledAt":"2026-12-23T00:00:00Z"}`를 보낸다. 204 응답 후 다음 회차를 다시 조회한다. 같은 유효 회차는 한 번만 기록하며 해당 회차의 미발송 푸시를 제외한다. 한국 시간 기준 내일 이후의 일정, 지난 시각이나 변경된 시각은 400, 타인 소유·다른 대상·삭제·비활성 알림은 404로 처리한다.

복용약 사진 기능 배포 전에는 백엔드가 사용하는 MySQL에 [053 복용약 사진 저장 키 SQL](sql/053-medication-image.sql)을 한 번 적용한다. `user_medications.image_storage_key`가 이미 존재하면 컬럼 추가는 건너뛴다. 이 컬럼은 첨부 파일의 비공개 저장 키를 보관한다. 기존 복용약과 사진 없이 등록한 복용약은 `NULL`이며 화면에서 기본 이미지를 표시한다.

복용약 등록은 사진 없이 기존 JSON 요청을 지원한다. 사진을 첨부하려면 동일한 POST 경로에 `multipart/form-data`로 복용약 JSON을 담은 `medication` 파트와 선택적 `image` 파일 파트(JPG 또는 PNG 한 장, 최대 5 MB)를 전송한다. 등록과 목록 응답의 `imageUrl`은 첨부 사진이 있으면 `/api/medications/{medicationId}/image`, 없으면 `null`이다. 사진 조회는 복용약 소유자에게 허용한다.

복용약 상세 GET과 수정 PUT은 목록 항목과 같은 필드를 `data`에 반환한다. PUT에서는 기존 복약 대상을 유지한다. JSON 요청은 기존 사진을 유지하고, 멀티파트의 `image` 파일은 사진을 교체한다. 요청의 `removeImage: true`로 사진을 삭제할 수 있으며, 파일과 삭제 요청을 함께 보내면 `400 INVALID_MEDICATION_IMAGE`를 반환한다.

복약 알림 등록은 `localTime`(`HH:mm`)과 `weekdays`(월요일 1~일요일 7 배열)를 받는다. `timeZone`을 생략하면 `Asia/Seoul`을 사용한다. 알림 종류는 `DOSE`이며 시각마다 한 건 등록한다. 기존 복약 기간 안에서 다음 시각을 계산해 등록 시 `next_fire_at`에 UTC로 저장한다. 등록·조회 응답의 `nextTriggerAt`은 현재 시각과 복용 기간을 기준으로 계산한 ISO 8601 UTC 시각이며, 남은 일정이 없으면 `null`이다. 삭제된 복용약의 알림은 비활성화한다. 활성 복약 일정은 Web Push 구독이 연결된 기기에 자동 발송한다.

개별 복약 알림 수정은 `PATCH /api/reminders/{reminderId}`에 `{"localTime":"08:30","weekdays":[1,3,5],"active":true}` 세 필드를 모두 보낸다. 기존 시간대를 유지하고 다음 발송 시각을 다시 계산하여 조회와 같은 알림 한 건을 반환한다(200). 비활성 또는 남은 일정이 없으면 `nextTriggerAt`은 null이다. 시각·요일 변경 또는 비활성화 시 대기 중인 기존 발송은 건너뛴다.

`DELETE /api/reminders/{reminderId}`는 선택한 알림과 해당 알림의 발송 기록만 삭제한다(204). 두 요청 모두 CSRF 토큰과 로그인 세션이 필요하다. 잘못된 일정은 400, 타인 소유이거나 삭제된 알림은 404(`REMINDER_NOT_FOUND`)로 응답한다.

### 복약 웹 푸시

- 백엔드 실행 환경의 `WEB_PUSH_VAPID_PUBLIC_KEY`, `WEB_PUSH_VAPID_PRIVATE_KEY`, `WEB_PUSH_VAPID_SUBJECT`로 서버를 설정한다.
- 로그인 후 `GET /api/web-push/public-key`의 `data.publicKey`를 브라우저 구독에 사용한다.
- `PUT /api/web-push/subscriptions`에 브라우저의 `endpoint`와 `keys.p256dh`, `keys.auth`를 보내면 `data.subscriptionId`와 `data.active`가 반환된다. 같은 브라우저에서는 로그인 직후 다시 등록해 현재 계정에 연결한다.
- 로그아웃 전에 `DELETE /api/web-push/subscriptions/{subscriptionId}`로 연결을 해제한다. 성공 응답은 `204 No Content`다.
- `POST /api/web-push/subscriptions/{subscriptionId}/test`에 요청 본문 없이 호출한다. `data.accepted`가 `true`이면 푸시 서비스가 요청을 수락한 상태다. 등록·해제·발송에 기존 세션 쿠키와 CSRF 헤더를 사용한다.
- 테스트 payload는 `{"title":"복약 알림 테스트","body":"테스트 알림입니다.","url":"/reminders"}`다. 자동 복약 알림은 같은 payload 필드에 `{"title":"복약 시간이에요","body":"등록한 복약 일정을 확인해 주세요.","url":"/medications/12"}`처럼 복용약 상세 경로를 담는다.

스케줄러는 30초마다 만기 일정을 확인하며 `web_push_subscriptions`, `medication_push_deliveries`가 필요하다. 발송 회차는 알림 ID, 예정 시각(UTC), 구독 ID의 조합으로 식별한다. 네트워크 오류, 408, 429, 5xx는 실패한 구독에 한해 최대 3회 시도하고, 예정 시각이 15분 넘게 지난 건은 발송 대상에서 제외한다. 이미 보낸 구독은 재시도하지 않는다. 푸시 서비스가 수락한 직후 DB 커밋 전에 서버가 중단되면 같은 기기에 다시 발송될 수 있다.

### 공식 약 정보·AI

```text
GET    /api/v1/drugs?query=&page=0
GET    /api/v1/drugs/{productId}
POST   /api/drugs/identify-photo            multipart/form-data
POST   /api/dur/interactions/check
GET    /api/ai/conversations?page=
POST   /api/ai/conversations
GET    /api/ai/conversations/{conversationId}
POST   /api/ai/conversations/{conversationId}/messages
```

- 새 백엔드 배포 전, 대상 MySQL에서 `ai_conversations.mode` 컬럼 유무와 기존 상담 건수를 확인한다.
- `mode` 컬럼이 없고 기존 상담이 0건이면 `docs/sql/029-ai-conversation-mode.sql`을 1회 실행한다. 이미 컬럼이 있으면 `VARCHAR(32) NOT NULL`인지 확인한다.
- `mode` 컬럼이 없고 기존 상담이 있으면 배포를 보류하고, 기존 상담별 모드를 확인해 채운 뒤 `NOT NULL`을 적용한다.
- 증상, 사진 식별, 병용 확인은 모두 `ai_conversations`의 같은 메시지 스트림으로 후속 질문을 이어간다.
- 증상 상담 결과는 일반의약품 후보와 공식 출처를 포함한다.
- 사진 식별은 후보와 확신도, 식별 근거를 포함하되 확정 진단처럼 표현하지 않는다.
- 병용 확인은 자유 텍스트가 아니라 정확히 매칭된 `drugProductId` 두 개로 DUR을 조회한다.
- 활성 복용약을 AI 문맥에 사용할 경우 서버에서 본인 소유권을 확인한다.

## 7. 공통 응답과 오류

권장 성공 응답:

```json
{
  "data": {},
  "meta": { "requestId": "..." }
}
```

권장 오류 응답:

```json
{
  "code": "RESERVATION_INVALID_STATUS",
  "message": "현재 상태에서는 예약을 확정할 수 없습니다.",
  "fieldErrors": {
    "pickupAt": "운영시간 내 시각을 선택해 주세요."
  }
}
```

HTTP 상태는 `400` 입력 오류, `401` 미인증, `403` 권한 없음, `404` 자원 없음, `409` 중복·상태 충돌, `422` 처리 불가, `500` 서버 오류를 기본으로 사용한다.

## 8. 파일·보안·미확정 항목

- 처방전, 프로필 이미지, 약사 자격증은 DB에 바이너리를 넣지 않고 저장소 키를 보관한다.
- 업로드 시 MIME, 크기, 확장자, 악성 파일을 서버에서 검증한다.
- 처방전 URL은 짧은 만료시간의 서명 URL 또는 인증 스트리밍으로 제공한다.
- 비밀번호는 단방향 해시로 저장하고 세션 원문 토큰은 저장하지 않는다.
- 자동 로그인 기간, 제휴 심사·담당자 발급, 취소·환불, AI 첨부·결과 복원은 미확정이다. 구현 전에 API 계약에 명시한다.

### 승인된 약국 제휴 해지

`POST /api/pharmacy-partnerships/me/terminate`는 로그인한 `PHARMACY_STAFF`가 본인 약국의 승인된 제휴를 해지한다. 로그인 세션 쿠키와 `X-XSRF-TOKEN` 헤더가 필요하다. 진행 중 예약이 있으면 `409 / PARTNERSHIP_ACTIVE_RESERVATIONS`를 반환한다. 승인된 제휴가 없거나 이미 해지했다면 `409 / PARTNERSHIP_INVALID_STATE`를 반환한다.

기존 MySQL에는 `docs/sql/add_terminated_partnership_status.sql`을 한 번 적용해 신청 상태의 `TERMINATED`를 허용해야 한다.

성공 시 `200`으로 기존 신청 정보의 `data.status: "TERMINATED"`를 반환한다. 약국과 신청 기록은 보존하고, 약국은 제휴 검색에서 제외하며 담당자 연결을 해제한다. 계정 역할은 `CONSUMER`로 변경된다. 다음 `GET /api/auth/me`부터 변경된 역할과 `pharmacyId: null`이 반환된다. `GET /api/pharmacy-partnerships/me`는 `TERMINATED` 신청을 반환하며 관리자 목록도 `status=TERMINATED`로 조회할 수 있다.

해지한 개설자는 증빙 서류 두 개를 다시 첨부해 `POST /api/pharmacy-partnerships`로 신규 신청할 수 있다. 신청은 새로운 ID와 `PENDING` 상태로 저장한다. 다른 계정은 해지된 약국의 외부 코드를 사용할 수 없다. 새 신청을 승인하면 기존 약국 행을 다시 `APPROVED`로 변경하므로 과거 예약의 `pharmacy_id`는 유지된다. 재신청이 반려된 뒤 수정할 때는 기존 `PUT /api/pharmacy-partnerships/me`를 사용한다.

## 9. 백엔드 구현 완료 조건

- 소비자는 다른 사용자의 예약·대화·복약 정보에 접근할 수 없다.
- 약국 담당자는 다른 약국 예약에 접근할 수 없다.
- 예약 중복 확정에서도 채팅방은 한 개만 존재한다.
- 결제 실패 시 재시도 가능한 데이터가 유지된다.
- 모든 목록 API는 페이지 또는 커서 규칙이 일관된다.
- 상태 enum과 오류 코드는 프론트 `src/types/contracts.ts`와 동기화된다.
- OpenAPI 문서를 생성하고 프론트 API 클라이언트가 그 계약을 기준으로 교체될 수 있어야 한다.
