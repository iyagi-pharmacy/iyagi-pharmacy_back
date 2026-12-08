# 대림약국 백엔드 구조와 역할

## 1. 문서 목적

이 문서는 대림약국 백엔드의 현재 기본 구조와 각 패키지의 책임을 설명한다.

프로젝트는 Java 21, Spring Boot 4, Spring Data JPA, MySQL, Spring Security, WebSocket, Spring AI를 사용한다. 패키지는 기능별로 나누며, 공통 기능은 `global`, 실제 서비스 기능은 `domain` 아래에 배치한다.

현재 단계에서는 공통 기반과 도메인 경계만 만들었다. 15개 테이블의 Entity, Repository, Service, Controller는 각 기능을 구현할 때 추가한다.

## 2. 전체 구조

```text
iyagi-pharmacy_back/
├─ AGENTS.md
├─ README.md
├─ pom.xml
├─ .gitignore
├─ .env.example
├─ docs/
│  └─ ARCHITECTURE.md
└─ src/
   ├─ main/
   │  ├─ java/com/iyagi/iyagipharmacy_back/
   │  │  ├─ IyagiPharmacyBackApplication.java
   │  │  ├─ global/
   │  │  │  ├─ config/
   │  │  │  ├─ entity/
   │  │  │  ├─ exception/
   │  │  │  ├─ response/
   │  │  │  └─ storage/
   │  │  └─ domain/
   │  │     ├─ auth/
   │  │     ├─ consultation/
   │  │     ├─ drug/
   │  │     ├─ medication/
   │  │     ├─ payment/
   │  │     ├─ pharmacy/
   │  │     ├─ pickupchat/
   │  │     ├─ reservation/
   │  │     └─ user/
   │  └─ resources/
   │     └─ application.properties
   └─ test/
      └─ java/com/iyagi/iyagipharmacy_back/
```

## 3. 최상위 파일

### `AGENTS.md`

Codex 같은 AI 개발 도구가 프로젝트에서 지켜야 할 규칙을 기록한다.

- 기능별 패키지 구조
- 계층별 책임
- 예약 상태와 권한 규칙
- 확정되지 않은 정책
- 비밀값 관리 방식
- 빌드 및 테스트 원칙

팀원이 AI 도구를 사용해도 같은 프로젝트 맥락과 규칙을 유지하기 위한 파일이다.

### `pom.xml`

Maven 의존성과 빌드 설정을 관리한다.

현재 주요 의존성은 다음과 같다.

- Spring Data JPA
- Spring Security
- Spring Validation
- Spring Web MVC
- Spring WebSocket
- Spring AI OpenAI Starter
- MySQL Connector/J
- Lombok

Spring AI는 싸피 GMS의 OpenAI 호환 Responses API를 호출하는 데 사용한다.

### `.gitignore`

Git에 올리지 않을 파일을 정의한다.

- IntelliJ 개인 설정인 `.idea`
- Maven 빌드 결과물인 `target`
- 실제 비밀값이 들어갈 수 있는 `.env`, `.env.*`

### `.env.example`

팀원이 필요한 환경변수 이름을 확인하는 예시 파일이다. 실제 비밀번호와 API 키는 작성하지 않는다.

```text
DB_URL
DB_USERNAME
DB_PASSWORD
GMS_API_KEY
GMS_BASE_URL
```

실제 값은 IntelliJ 실행 구성의 환경변수 또는 배포 환경의 Secret 설정에 저장한다.

## 4. 애플리케이션 시작점

### `IyagiPharmacyBackApplication`

Spring Boot 애플리케이션을 시작하는 클래스다.

`@SpringBootApplication`이 컴포넌트 탐색과 자동 설정을 활성화한다. `@EnableJpaAuditing`은 Entity의 생성 시각과 수정 시각을 자동으로 기록할 수 있게 한다.

## 5. `global` 패키지

`global`에는 특정 도메인에 속하지 않고 프로젝트 전반에서 재사용하는 기능을 둔다.

### 5.1 `global.config`

#### `AiConfig`

Spring AI의 `ChatModel`을 이용해 `ChatClient` Bean을 생성한다.

실제 GMS 키를 Java 코드에 작성하지 않는다. 다음 값은 `application.properties`가 환경변수로부터 읽는다.

```properties
spring.ai.openai.api-key=${GMS_API_KEY}
spring.ai.openai.base-url=${GMS_BASE_URL}
spring.ai.openai.chat.api=responses
spring.ai.openai.responses.model=gpt-5.6-sol
```

향후 `consultation` 도메인은 이 `ChatClient`를 주입받아 AI 상담을 수행한다.

### 5.2 `global.entity`

#### `BaseEntity`

여러 Entity에 공통으로 필요한 생성 시각과 수정 시각을 관리한다.

```text
createdAt  → 최초 저장 시각
updatedAt  → 마지막 수정 시각
```

주요 Entity가 `BaseEntity`를 상속하면 같은 필드를 반복해서 선언할 필요가 없다.

### 5.3 `global.response`

#### `ApiResponse<T>`

모든 REST API의 응답 형식을 통일한다.

필드는 다음과 같다.

| 필드 | 역할 |
|---|---|
| `success` | 요청 성공 여부 |
| `data` | 성공했을 때 반환할 데이터 |
| `code` | 실패했을 때 반환할 오류 코드 |
| `message` | 실패 사유 또는 안내 메시지 |

데이터가 있는 성공 응답:

```java
ApiResponse.success(data)
```

데이터가 없는 성공 응답:

```java
ApiResponse.successWithoutData()
```

실패 응답:

```java
ApiResponse.failure(code, message)
```

### 5.4 `global.exception`

#### `ErrorCode`

공통 오류의 HTTP 상태, 내부 오류 코드, 사용자 메시지를 정의한다.

현재는 다음 공통 오류만 정의돼 있다.

- 잘못된 입력값
- 접근 권한 없음
- 서버 내부 오류

기능 구현 시 `USER_NOT_FOUND`, `RESERVATION_NOT_FOUND` 같은 도메인별 오류를 추가하거나 도메인별 ErrorCode로 분리할 수 있다.

#### `BusinessException`

비즈니스 규칙 위반을 표현하는 예외다.

예를 들어 다음 상황에 사용한다.

- 소비자가 다른 사용자의 예약을 조회
- 약국 담당자가 소속되지 않은 약국의 예약을 조회
- 확인 대기가 아닌 예약을 확정
- 승인되지 않은 제휴 약국에 픽업을 신청

#### `GlobalExceptionHandler`

Controller 또는 Service에서 발생한 예외를 받아 `ApiResponse` 형식으로 변환한다.

요청 DTO의 Validation 실패도 이곳에서 일정한 오류 응답으로 변환한다.

```text
예외 발생
→ GlobalExceptionHandler
→ HTTP 상태와 ErrorCode 결정
→ ApiResponse 실패 응답 반환
```

### 5.5 `global.storage`

#### `FileStorageService`

프로필 사진, 약사 자격증, 전자처방전, 약 식별 사진을 저장하고 삭제하는 공통 인터페이스다.

인터페이스로 분리한 이유는 저장 방식을 쉽게 교체하기 위해서다.

```text
개발 초기: 로컬 파일 저장 구현체
운영 환경: S3 또는 Object Storage 구현체
```

#### `StoredFile`

파일 저장 결과를 전달하는 객체다.

- 저장소 키
- 원본 파일명
- Content-Type
- 파일 크기

DB에는 일반적으로 파일 자체가 아니라 `storageKey`를 저장한다.

## 6. `domain` 패키지

`domain`은 실제 서비스 기능을 기준으로 나눈다. 각 도메인은 구현 시 다음 하위 패키지를 가질 수 있다.

```text
도메인/
├─ controller/  # HTTP 요청과 응답
├─ service/     # 비즈니스 규칙과 트랜잭션
├─ repository/  # DB 조회와 저장
├─ entity/      # MySQL 테이블 매핑
├─ dto/         # API 요청·응답 데이터
└─ type/        # 상태와 종류를 나타내는 Enum
```

### 6.1 `domain.user`

사용자 기본 정보와 계정에 종속된 데이터를 관리한다.

연결되는 테이블:

- `users`
- `user_social_accounts`
- `user_sessions`
- `user_consents`

담당 기능:

- 회원 정보 조회·수정
- 프로필 사진 관리
- 소셜 계정 연결
- 자동 로그인 세션 관리
- 필수 약관 동의 이력 관리

### 6.2 `domain.auth`

인증 과정을 담당한다.

- 회원가입
- 아이디·비밀번호 로그인
- 소셜 로그인
- 로그아웃
- 인증 토큰 또는 세션 갱신

`user`가 사용자 데이터를 관리한다면 `auth`는 로그인 절차와 인증 상태를 관리한다.

구체적인 JWT·세션 전략과 자동 로그인 기간은 아직 결정할 항목이다.

### 6.3 `domain.pharmacy`

약국 검색·상세와 제휴 신청을 관리한다.

연결되는 테이블:

- `pharmacies`

담당 기능:

- 지도에 표시할 약국 조회
- 약국 상세 및 운영시간 조회
- 제휴 여부 확인
- 약사 자격증과 제휴 신청 정보 저장
- 약국 담당자와 담당 약국 연결

약국당 담당 계정은 한 개다. 제휴 심사와 담당 계정 발급 방식은 아직 미확정이다.

### 6.4 `domain.reservation`

전자처방전 픽업 예약을 관리하는 핵심 도메인이다.

연결되는 테이블:

- `pickup_reservations`

정상 상태 흐름:

```text
PENDING_CONFIRMATION(확인 대기)
→ CONFIRMED(예약 확정)
→ COMPLETED(수령 완료)
```

담당 기능:

- 승인된 제휴 약국에 예약 신청
- 전자처방전 저장소 키 연결
- 픽업 예정 시각 관리
- 소비자 예약 목록·상세 조회
- 약국 담당자 예약 목록·상세 조회
- 예약 확정
- 실제 수령 확인 및 완료 처리

소비자는 본인 예약, 약국 담당자는 소속 약국 예약에만 접근할 수 있다.

### 6.5 `domain.payment`

발표용 테스트 예약금 결제를 관리한다.

연결되는 테이블:

- `payments`

담당 기능:

- 결제 시도 식별키 관리
- 결제 금액과 상태 저장
- 결제 성공·실패 기록
- 향후 환불 상태·금액·시각 관리

예약 거절·취소·미응답에 따른 환불 조건은 아직 미확정이다.

### 6.6 `domain.pickupchat`

예약 확정 후 소비자와 약국 담당자의 1:1 채팅을 관리한다.

연결되는 테이블:

- `pickup_chat_rooms`
- `pickup_chat_messages`

관계:

```text
PickupReservation 1개
→ PickupChatRoom 최대 1개
→ PickupChatMessage 여러 개
```

예약 확정과 채팅방 생성은 같은 트랜잭션에서 처리한다. 채팅방 접근 시에도 소비자 본인 또는 소속 약국 담당자인지 서버에서 검사한다.

WebSocket 상세 설정은 채팅 기능 구현 시 추가한다.

### 6.7 `domain.medication`

본인과 가족의 복약 정보를 관리한다.

연결되는 테이블:

- `medication_profiles`
- `user_medications`
- `medication_reminders`

담당 기능:

- 본인·가족 복약 프로필 관리
- 복용약 등록·수정·상세 조회
- 시작일·종료일·처방 일수·유통기한 관리
- 복약 시간 알림
- 소진 및 유통기한 알림

활성 복용약은 AI 상담의 참고 정보로 사용할 수 있다.

### 6.8 `domain.drug`

공식 의약품과 DUR 정보를 관리한다.

연결되는 테이블:

- `drug_products`
- `dur_interactions`

`drug_products`에는 이름, 품목 코드, 분류, 제조사, 제형, 함량, 효능, 복용법, 주의사항, 부작용, 낱알 식별 정보와 공식 출처를 저장한다.

`dur_interactions`에는 두 의약품 사이의 DUR 규칙과 공식 근거를 저장한다. 병용 확인은 AI의 임의 판단보다 이 공식 데이터를 우선해서 사용해야 한다.

### 6.9 `domain.consultation`

GMS Responses API 기반 AI 약 상담을 관리한다.

연결되는 테이블:

- `ai_conversations`

담당 기능:

- 증상 상담
- 약 이름 검색 및 사진 식별
- 두 의약품 병용 확인
- 상담 메시지 순서 보존
- 이전 대화 목록과 상담 재진입
- 활성 복용약과 공식 의약품·DUR 정보 참조

사진 식별과 병용 결과는 요청 시 계산한다. 이전 상담의 첨부 파일 및 결과 카드 복원 방식은 아직 미확정이다.

## 7. 15개 테이블과 도메인 연결

| 도메인 | 테이블 |
|---|---|
| `user` | `users`, `user_social_accounts`, `user_sessions`, `user_consents` |
| `pharmacy` | `pharmacies` |
| `reservation` | `pickup_reservations` |
| `payment` | `payments` |
| `pickupchat` | `pickup_chat_rooms`, `pickup_chat_messages` |
| `medication` | `medication_profiles`, `user_medications`, `medication_reminders` |
| `drug` | `drug_products`, `dur_interactions` |
| `consultation` | `ai_conversations` |

## 8. 계층별 요청 처리 흐름

예약 상세 조회를 예로 들면 다음과 같이 처리한다.

```text
프론트엔드 요청
→ ReservationController
→ ReservationService
→ 로그인 사용자와 예약 접근 권한 검사
→ ReservationRepository
→ MySQL 조회
→ Entity를 Response DTO로 변환
→ ApiResponse로 반환
```

각 계층의 책임은 다음과 같다.

| 계층 | 책임 |
|---|---|
| Controller | 요청 수신, 입력 검증, 응답 반환 |
| Service | 업무 규칙, 권한 검사, 트랜잭션 |
| Repository | DB 조회와 저장 |
| Entity | DB 테이블 구조와 관계 표현 |
| DTO | API 요청·응답 데이터 표현 |
| Type | 역할, 상태, 분류 등의 Enum |

## 9. 핵심 트랜잭션

약국 담당자가 예약을 확정할 때는 다음 작업을 한 트랜잭션에서 처리한다.

```text
담당 약국과 예약의 소속 확인
→ 예약 상태가 PENDING_CONFIRMATION인지 확인
→ 예약 상태를 CONFIRMED로 변경
→ 예약 전용 PickupChatRoom 생성
→ 모두 성공하면 커밋
→ 하나라도 실패하면 전체 롤백
```

이를 통해 예약만 확정되고 채팅방은 생성되지 않는 불완전한 상태를 방지한다.

## 10. 아직 구현하지 않거나 결정하지 않은 항목

다음 내용은 구조만 고려하고 현재 구현에서는 확정하지 않는다.

- JWT 또는 서버 세션 기반 인증 방식
- 자동 로그인 유지 기간
- 소셜 로그인에서 누락된 가입 정보 입력 과정
- 약국 제휴 심사와 담당 계정 발급 방식
- 예약 거절·미응답·취소 상태
- 예약 종료와 환불 조건
- 종료된 예약의 채팅 접근 정책
- AI 상담 결과의 주변 약국 연결 방식
- 이전 AI 상담의 첨부 및 결과 카드 복원 방식
- 로컬 또는 Object Storage 파일 저장 구현체
- WebSocket/STOMP 세부 프로토콜

이 항목들은 기획이 확정된 뒤 Entity, Enum, API 계약과 Service 로직에 반영한다.

## 11. 권장 구현 순서

발표 핵심인 전자처방전 픽업 예약이 먼저 완성되도록 다음 순서를 권장한다.

1. 사용자와 인증
2. 약국 조회 및 제휴 여부
3. 전자처방전 파일 저장
4. 픽업 예약
5. 테스트 결제
6. 약국 담당자의 예약 확인·확정
7. 예약별 채팅방과 메시지
8. 수령 완료
9. 내 약과 복약 알림
10. GMS AI 약 상담

먼저 아래 핵심 흐름이 끝까지 작동하도록 구현한다.

```text
소비자 로그인
→ 제휴 약국 조회
→ 전자처방전 첨부
→ 픽업 신청 및 테스트 결제
→ 약국 담당자 예약 확인
→ 예약 확정과 채팅방 생성
→ 예약별 채팅
→ 방문 수령 완료
```
