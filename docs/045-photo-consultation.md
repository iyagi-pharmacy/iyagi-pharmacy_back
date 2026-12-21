# 사진에서 찾은 의약품 후보로 후속 상담하기 · 이슈 #45

사용자가 사진을 올리면 서버가 식약처 자료와 일치하는 후보를 제시한다. 사용자가 후보를 선택하면 같은 방에서 “이 약의 주의사항은?”이라고 물을 수 있다. 서버는 선택한 품목의 최신 공식 문서를 읽어 답한다. 사진만으로 품목을 확정하거나 복용을 지시하지 않는다.

**실행 전 확인** · [로컬 OCR 준비 방법](#local-ocr)을 따라 모델을 설치한다. IntelliJ에서 백엔드 프로젝트 루트를 작업 디렉터리로 지정하고 GMS 설정을 유지한다. 아래 ID는 예시다.

## 1단계 · 비공개 업로드와 검증 (`2700318`)

[사진 테이블](sql/045-photo.sql)에 소유자, 요청한 MIME 유형과 바이트 수, 만료 시각을 기록한다. 로그인 세션과 CSRF 헤더를 유지하고 다음 순서로 전송한다.

1. `POST /api/v1/files/upload-requests`에 `purpose=AI_CONSULTATION_PHOTO`, `mimeType`, `sizeBytes`를 JSON으로 보낸다.
2. 응답의 상대 경로 `uploadUrl`에 5분 안에 `PUT`으로 이미지 바이트를 보낸다. 서명은 계정과 파일에 묶여 있고 서버를 재시작하면 무효가 된다.
3. `POST /api/v1/files/{fileId}/complete`에서 실제 파일을 다시 읽고 검증한 뒤 `VERIFIED`로 표시한다.

JPEG와 PNG를 최대 10 MiB, 1,600만 픽셀까지 받는다. 상담 메시지를 접수하거나 분석할 때도 소유권과 완료 여부, 저장된 이미지가 유효한지 확인한다.

[PhotoFiles.java 116행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoFiles.java#L116)

```java
public byte[] verified(long user, long id) {
    var photo = owned(user, id);
    check(photo.verified);
    return read(photo);
}
```

## 2단계 · 식약처 낱알 자료 연결 (`88b3887`)

[낱알 식별 SQL](sql/045-pill-identification.sql)은 기존 `drug_products`에 모양·색상·분할선과 검색 인덱스를 추가한다. 이미 적용했다면 다시 실행하지 않는다. [수집 스크립트](../scripts/import-drug-catalog.py)의 `--pills-only` 옵션으로 전체 낱알 자료를 받은 뒤 `ITEM_SEQ`를 내부 `item_code`와 대조한다. 등록된 품목만 갱신하므로 상세 API의 숫자형 `productId`가 유지된다.

[DrugImportCommand.java 115행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/drug/importer/DrugImportCommand.java#L115)

```java
private static final String UPDATE_PILL = """
        UPDATE drug_products SET pill_identified = TRUE, imprint_front = :front, imprint_back = :back,
            pill_shape = :shape, pill_color1 = :color1, pill_color2 = :color2,
            line_front = :lineFront, line_back = :lineBack, pill_image_url = COALESCE(:image, pill_image_url),
            dosage_form = COALESCE(:form, dosage_form)
        WHERE item_code = :code
        """;
```

한 트랜잭션에서 과거 식별 단서를 초기화하고 500건씩 갱신한다. 연결된 품목이 하나도 없으면 롤백한다. 이 작업에는 전체 수집본이 필요하다. 일부 품목만 담은 파일로 실행하면 나머지 기존 품목은 식별 대상에서 제외될 수 있다.

## 3단계 · 단서 추출과 공식 자료 대조 (`ef3114b`)

<a id="local-ocr"></a>

### 로컬 OCR 준비

[PhotoRedactor](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoRedactor.java)는 기본값 `local`에서 [EasyOCR 스크립트](../scripts/redact-photo.py)를 실행한다. 현재 Mac에는 전용 가상환경과 모델을 설치했다. 다른 환경에서는 프로젝트 루트에서 아래 명령을 실행한다. Python 3.12와 macOS의 Apple SD Gothic Neo를 기준으로 검증했다. Linux에서는 스크립트에 지정된 Noto Sans CJK 또는 나눔고딕 글꼴 경로를 확인한다.

```sh
python3.12 -m venv .venv-photo
.venv-photo/bin/python -m pip install -r scripts/requirements-photo.txt
.venv-photo/bin/python -I -B scripts/redact-photo.py --prepare
```

- `APP_PHOTO_REDACTOR`를 지정하지 않거나 `local`로 설정한다. 이전에 임의로 입력한 경로 또는 빈 값이 있으면 삭제한다. 서버 재시작 후 새 `clientMessageId`로 요청한다.
- 절대 경로를 직접 지정하면 기존 사용자 지정 프로그램을 사용한다. 이때는 표준 입력으로 원본 사진을 받고 표준 출력으로 비식별화 PNG를 반환하는 신뢰할 수 있는 프로그램이 필요하다.
- 로컬 모드에서는 서버가 공식 품목명·제조사·각인 사전을 JSON 한 줄로 전송한 뒤 원본 바이트를 전달한다. Python 프로세스는 DB 접속 정보와 AI 키를 받지 않는다. 모델은 준비 명령에서만 내려받는다.
- 문서는 공식 품목명과 제형, 확인된 함량과 제조사만 새 화면에 그린다. 가상 이름이나 번호가 있는 원본 줄, 바코드, 메타데이터는 복사하지 않는다. 낱알은 단순한 배경에서 한 개의 윤곽과 등록된 각인을 읽을 때 대표색, 윤곽, 각인과 감지한 분할선을 다시 그린다.
- OCR에 필요한 공식 정보가 없거나 실행 파일·모델이 없을 때, 처리 중 다른 요청이 들어오거나 30초 제한을 초과할 때는 작업 오류가 발생한다. 안전하게 분리할 수 있는 단서가 없으면 외부 요청 없이 재촬영을 안내한다.
- 이 방식은 외부 전송용 이미지에 적용된다. 로컬 비공개 저장소의 원본은 유지된다. OCR 누락, 오인식, 다색 낱알의 대표색 손실이 가능하다. 테스트는 가상 데이터로 진행한다.

### 처리 코드

[PhotoReader.java 20행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoReader.java#L20)

```java
byte[] sanitized = redactor.sanitize(original);
```

[PhotoReader.java 34행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoReader.java#L34)

```java
.media(MimeTypeUtils.IMAGE_PNG, new ByteArrayResource(sanitized)))
.call().entity(PhotoClues.class);
```

모델은 사진 유형과 품목별 단서만 반환한다. [PhotoEvidenceRepository](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoEvidenceRepository.java)는 낱알 양면의 순서가 바뀌어도 같은 면의 각인과 분할선을 함께 비교한다. 포장과 처방전은 품목명으로 조회한 후 확인된 함량과 제조사를 대조한다. 한 사진에 여러 약이 있어도 단서를 품목별로 분리한다.

[PhotoEvidenceRepository.java 87행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoEvidenceRepository.java#L87)

```java
if (!sides(r, item, "front", "back", clues)) {
    clues.clear();
    if (!sides(r, item, "back", "front", clues)) return false;
}
```

판독 불가, 일치 후보 없음, 후보 5개 초과는 각각 안내 문구와 빈 카드 목록을 반환한다. 모델 호출이나 공식 자료 조회가 실패하면 작업 오류로 처리한다.

## 4단계 · 상담 메시지 접수와 SSE (`e194356`)

`GET /api/v1/ai/conversations/{id}/events`로 구독하고 `POST /api/v1/ai/conversations/{id}/messages`에 아래 JSON을 보낸다. 사진만 보낼 때는 기본 질문을 채운다.

```json
{"mode":"PHOTO","fileId":81,"clientMessageId":"photo-01"}
```

방과 파일의 소유권을 확인한 뒤 사용자 메시지를 저장하고 `202`와 방 안에서 유효한 `jobId`를 반환한다. 같은 방의 동일한 사진 요청을 같은 `clientMessageId`로 다시 보내면 기존 접수 결과를 반환한다. 같은 ID로 내용을 바꾸면 거절한다.

[ConsultationService.java 384행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/ConsultationService.java#L384)

```java
eventPublisher.publishEvent(
        new ConsultationReplyWorker.MessageAccepted(conversationId, jobId, request.text(), userId, request.fileId(), selected)
);
```

커밋 후 워커가 작업을 선점한다. 사용자가 결과를 받자마자 선택할 수 있도록 사진 후보를 저장한 뒤 `delta`, `result`, `done`을 전송한다. 실패하면 `error`에 `AI_JOB_FAILED`가 담긴다.

[ConsultationReplyWorker.java 76행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/ConsultationReplyWorker.java#L76)

```java
saved = photo && consultationService.saveFinalReply(roomId, jobId, String.join("", reply.chunks()), reply.cards());
if (photo && !saved) return;
for (String chunk : reply.chunks()) {
    streams.send(roomId, "delta", Map.of("jobId", jobId, "text", chunk));
}
streams.send(roomId, "result", Map.of("jobId", jobId, "cards", reply.cards()));
```

기존 카드 필드와 함께 `name`, `type`, `matchedClues`, `sources`를 제공한다. 연결이 끊기면 상담 상세 조회로 저장된 결과를 확인할 수 있다. SSE 이벤트 재생 기능은 없다. 상세 응답은 사용자 사진의 URL과 저장 키를 제외한다.

## 5단계 · 선택 검증과 공식 근거 조회 (`7b8e156`)

같은 방의 메시지 API에 후보 카드에서 받은 숫자형 ID를 보낸다.

```json
{"mode":"PHOTO","text":"이 약의 주의사항은?","selectedProductId":22,"clientMessageId":"photo-02"}
```

가장 최근 사진 요청의 `jobId`와 연결된 답변만 검사한다. 다른 방의 후보, 삭제된 품목, 새 사진을 보낸 뒤 이전 후보를 선택한 경우는 거절한다.

[PhotoSelection.java 39행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoSelection.java#L39)

```java
Long id = requested != null ? requested : selected;
if (id == null || result == null || !(result.get("results") instanceof List<?> cards)
        || cards.stream().noneMatch(card -> card instanceof Map<?, ?> data
                && id.equals(number(data.get("productId"))))) {
    throw new BusinessException(ErrorCode.INVALID_INPUT);
}
String name = db.queryForList("SELECT name FROM drug_products WHERE id=?", String.class, id)
        .stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.INVALID_INPUT));
return new Selected(id, name, number(result.get("messageId")));
```

다음 질문은 새 `clientMessageId`를 사용하고 `selectedProductId`를 생략해도 된다. 같은 결과의 다른 후보를 선택하면 해당 품목으로 변경한다. 모델은 질문의 의도와 근거 항목을 분류하고, 서버는 접수할 때 검증한 ID로 공식 문서를 조회한다. 증상 추천은 일반약 범위를 유지하며 선택한 사진 후보의 원문은 전문약도 조회한다.

[SymptomConsultation.java 46행](../src/main/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/SymptomConsultation.java#L46)

```java
return officialAnswer(repository.findSelectedDocument(selected.productId(), plan.reference().field().name()));
```

## 6단계 · 통합 검증 (`d2601b7`)

[PhotoConversationTests](../src/test/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoConversationTests.java)에서는 실제 세션 쿠키, CSRF, 사진 업로드, 비동기 처리, SSE, 이력 복원을 연결한다. H2와 임시 저장소를 쓰고 사진 판독과 질문 분류는 모의 응답을 사용한다. 다음 코드는 선택 이후 공식 문서 내용이 바뀌었을 때 새 근거로 답하는지 검증하는 과정이다.

[PhotoConversationTests.java 161행](../src/test/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoConversationTests.java#L161)

```java
send(room,owner,ask("select",22L)).andExpect(status().isAccepted());
waitForMessages(4);
db.update("UPDATE drug_products SET precautions='갱신된 근거' WHERE id=22");
send(room,owner,ask("again",null)).andExpect(status().isAccepted());
waitForMessages(6);
```

다른 방과 다른 사용자, 미검증 사진, 후보에 없는 품목, 중복 전송, 재식별, 모델 오류도 확인한다.

```sh
sh ./mvnw -Dtest=PhotoConversationTests,PhotoIdentificationTests,ConsultationApiTests,ConsultationReplyWorkerTests,SymptomConsultationTests,PhotoFileApiTests test
```

### 비식별화 검증

```sh
.venv-photo/bin/python -B -m unittest discover -s scripts/tests -p test_redact_photo.py
```

실제 모델 테스트는 GMS 환경변수가 설정된 환경에서 아래와 같이 명시적으로 실행한다. 모델 사용량이 발생한다. 실제 사용자 사진 대신 저장소의 [합성 테스트 이미지](../src/test/resources/photo/synthetic-label.png)를 사용한다. 개인정보가 있는 실물 처방전으로 교체하지 않는다.

```sh
PHOTO_LIVE_TEST=true sh ./mvnw -Dtest=PhotoRedactionLiveTests test
```

[실제 연동 테스트](../src/test/java/com/iyagi/iyagipharmacy_back/domain/consultation/service/PhotoRedactionLiveTests.java)는 H2에서 만든 두 개의 가상 품목을 사용한다. 비식별화 PNG를 실제 모델이 판독한 뒤 50mg과 150mg 중 50mg 품목만 조회되는지 확인한다. 실제 MySQL, 브라우저, 다양한 사진을 함께 사용한 검증과 별개다.
