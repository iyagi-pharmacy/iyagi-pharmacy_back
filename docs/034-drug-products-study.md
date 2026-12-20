# 한 품목이 검색 결과와 상담 근거가 되기까지

식약처에서 설명을 수정해도 예전에 저장한 상담 링크가 같은 약을 열려면 무엇이 유지돼야 할까? 다음 그림에서 식약처 코드와 서비스 내부 ID가 쓰이는 위치를 따라가 보자.

```mermaid
flowchart TD
    E["e약은요 JSON · itemSeq"] --> M["같은 품목 코드로 병합"]
    P["품목 허가 상세 JSON · ITEM_SEQ"] --> M
    M --> U["공식 설명과 품목별 출처 선택"]
    U --> D[("drug_products · UNIQUE(item_code)")]
    S["로그인 후 품목명 검색"] --> L["이름순 후보 목록"]
    D --> L
    L --> I["선택한 productId"]
    I --> R["상세 API"]
    R --> A["효능·주의사항·sourceUrl"]
    A --> O["식약처 공식 품목 페이지"]
```

## 1. 이름으로 찾고 코드로 구분하는 이유

사용자는 대개 이름 일부만 기억한다. 검색은 이를 허용해야 하지만, 이름이 같은 후보를 합치면 함량이나 제형이 다른 약을 혼동할 수 있다. 그래서 검색 결과는 제조사·제형·함량을 함께 전달한다. 선택한 후보의 내부 ID를 상세 URL에 넣으면 검색어를 다시 해석할 필요가 없다.

## 2. 같은 자료를 두 번 넣으면 어떻게 될까?

식약처 코드가 202106092인 품목을 처음 적재하면 MySQL이 새 ID를 발급한다. 두 번째 적재에서 같은 코드가 들어오면 고유 제약과 `ON DUPLICATE KEY UPDATE`가 기존 행을 갱신한다. 갱신 목록에 ID가 없으므로 예전 상담에서 저장해 둔 링크도 같은 행을 가리킨다. 동시에 두 작업이 실행돼도 고유 제약이 같은 코드의 두 번째 행 생성을 막는다.

`COALESCE(:indications, indications)`의 첫 인자는 새 설명이고 두 번째 인자는 DB의 기존 설명이다. 새 자료에 효능 설명이 빠져 있으면 기존 설명이 유지된다. 둘 다 없으면 API가 반환하는 값은 `null`이다. 설명이 비어 있다는 사실에서 의약품의 효능이나 안전성을 추론하면 안 된다.

## 3. 목록과 상세에서 읽는 필드가 다른 이유

검색 한 페이지에는 최대 20개 품목이 들어간다. 후보를 고르는 데 필요한 이름·분류·제조사·제형·함량만 읽으면 긴 원문을 매번 전송할 필요가 없다. Spring Data의 `Slice`는 다음 페이지 유무를 계산한다. 이름이 같을 때는 ID로 정렬해 페이지의 순서를 정한다. 상세에서는 선택한 한 행의 원문과 품목 출처를 함께 읽는다.

## 4. 디버거로 따라가는 순서

1. [적재 명령](../src/main/java/com/iyagi/iyagipharmacy_back/domain/drug/importer/DrugImportCommand.java)의 `parameters`에 중단점을 둔다. 같은 코드로 찾은 두 JSON에서 어떤 값이 최종 설명으로 선택되는지 본다.
2. [조회 서비스](../src/main/java/com/iyagi/iyagipharmacy_back/domain/drug/service/DrugProductService.java)의 `search`에서 후보의 ID를 기록한다. `detail`에 전달되는 값과 비교한다.
3. [적재 테스트](../src/test/java/com/iyagi/iyagipharmacy_back/domain/drug/importer/DrugImportTests.java)에서 두 번째 입력의 효능을 공백으로 바꾼 사례를 읽는다. 어느 SQL 표현식이 첫 번째 값을 보존하는지 확인한다.
4. [API 테스트](../src/test/java/com/iyagi/iyagipharmacy_back/domain/drug/DrugProductApiTests.java)에서 `200 + 빈 목록`, `404`, `401`을 비교한다. 각각 검색 성공, 개별 자원 부재, 인증 필요를 뜻한다.

```sh
sh mvnw -Dtest=DrugImportTests,DrugProductApiTests test
```
