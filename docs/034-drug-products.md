# 식약처 의약품 적재와 품목 조회

품목의 외부 식별자는 식약처 품목기준코드인 `item_code`다. 검색 응답의 `productId`는 해당 행의 MySQL 기본키다. 프론트는 검색 결과에서 선택한 ID로 상세를 열고, 상담에서 근거를 참조할 때도 이 ID로 같은 품목을 조회할 수 있다.

## 공식 API 전체 품목을 한 번에 적재

기존 TEXT 스키마에는 먼저 [공식 품목명·허가 원문 컬럼 확장 SQL](sql/034-drug-permit-text.sql)을 적용한다. Python 3.9 이상과 JDK 21을 사용한다. 개발 DB 환경 변수와 두 식약처 서비스에 승인된 공공데이터포털 키를 `MFDS_SERVICE_KEY`에 설정하고 프로젝트 루트에서 실행한다.

```sh
sh mvnw package
python3 scripts/import-drug-catalog.py \
  --jar target/iyagi-pharmacy_back-0.0.1-SNAPSHOT.jar \
  --cache /tmp/iyagi-drug-catalog
```

각 API의 `totalCount`까지 페이지를 순회한다. 원본 응답의 행 수와 고유 품목 수는 다를 수 있다. 같은 품목의 이미지가 여러 행으로 내려오면 수정일이 최신인 행을 선택하고 동률은 고정 순서로 처리한다. 두 출처가 모두 수집된 후 코드로 병합해 250개씩 기존 적재기에 전달한다. 한 배치가 실패하면 해당 배치만 롤백된다. 같은 캐시 경로로 다시 실행하면 수집을 재개하고, 이미 저장된 품목은 기존 ID로 갱신된다. 추후 최신 데이터를 다시 받을 때는 새 캐시 경로를 사용한다.

## 샘플 JSON 파일 적재

1. 공공데이터포털에서 **의약품개요정보 조회**와 **의약품 제품 허가 상세정보**의 응답 형식을 JSON으로 선택한다. 예시 품목인 타이레놀정500밀리그람의 품목기준코드는 `202106092`다. e약은요에는 `itemSeq`, 허가 상세에는 `item_seq`로 같은 코드를 요청한다. 파일을 각각 `easy.json`, `permit.json`으로 저장한다. [e약은요](https://www.data.go.kr/data/15075057/openapi.do) · [제품 허가정보](https://www.data.go.kr/data/15095677/openapi.do) · [예시 품목 공식 상세](https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=202106092)
2. 셸에 대상 MySQL의 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 설정한다. 기존 `drug_products` 테이블에 `UNIQUE(item_code)`가 있어야 한다.
3. 저장소 루트에서 실행한다. 적재 명령은 웹 서버를 띄우지 않고 처리한 품목 수를 출력한 뒤 종료한다.

```sh
sh mvnw package
java -jar target/iyagi-pharmacy_back-0.0.1-SNAPSHOT.jar --import-drugs easy.json permit.json
```

한 번에 전달한 파일 쌍이 한 트랜잭션이다. 각 파일은 공식 성공 응답의 `body.items` 또는 추출한 품목 배열을 받는다. 여러 페이지를 받았다면 출처별 품목을 하나의 배열로 모으거나 대응하는 파일 쌍을 나누어 실행한다. 같은 파일 안에서 코드가 중복되면 오류로 처리한다. 빈 배열은 해당 출처의 품목이 0개라는 뜻이다. 전체 페이지 다운로드와 출처별 병합을 자동화하려면 위의 전체 적재 명령을 사용한다.

| DB 컬럼 | 매핑 기준 |
| --- | --- |
| item_code | 허가 상세 ITEM_SEQ와 e약은요 itemSeq로 병합 |
| name, manufacturer | 허가 상세 ITEM_NAME, ENTP_NAME 우선. 없으면 e약은요 itemName, entpName |
| category | 허가 상세 ETC_OTC_CODE |
| indications, directions | e약은요 efcyQesitm, useMethodQesitm 우선. 누락 시 허가 EE_DOC_DATA, UD_DOC_DATA |
| precautions | e약은요의 경고·주의·상호작용을 순서대로 결합. 모두 누락되면 허가 NB_DOC_DATA |
| adverse_effects | e약은요 seQesitm |
| pill_image_url, shelf_life_text | e약은요 itemImage와 허가 상세 VALID_TERM |
| source_url | 품목기준코드로 연결되는 의약품안전나라 공식 상세 페이지 |

제형·함량·낱알 표시·별도 복용 횟수는 이 명령의 갱신 대상에서 제외한다. 기존 값은 상세 응답에 포함된다. 한 번의 적재에서 사용 가능한 값만 갱신한다. 기존에 저장된 설명에 대한 공식 정정이나 삭제 여부를 판정하는 별도의 동기화 이력은 없다.

## 로그인 세션으로 조회

| 요청 | 결과 |
| --- | --- |
| `GET /api/v1/drugs?query=타이레놀&page=0` | `data.items`, `data.page`, `data.hasNext`. 품목명 부분 일치, 이름·ID 순, 페이지당 20개 |
| `GET /api/v1/drugs/{productId}` | 품목 식별·분류·공식 설명·낱알 정보·사용기간·`sourceUrl` |
| 검색 결과 0개 | HTTP 200, 빈 `items` |
| 미등록 ID | HTTP 404, `DRUG_PRODUCT_NOT_FOUND` |
| 미인증 | HTTP 401 |
| 빈 검색어 또는 음수 페이지 | HTTP 400 |

아래 명령은 로그인 시 발급된 쿠키를 저장한 파일을 사용한다. 첫 응답에서 `data.items[].productId`를 선택한 뒤 실제 ID를 두 번째 URL에 넣는다.

```sh
curl -b cookies.txt -G --data-urlencode 'query=타이레놀' http://localhost:8080/api/v1/drugs
curl -b cookies.txt "http://localhost:8080/api/v1/drugs/${productId}"
```

## 검증 기록

- Maven 클린 빌드에서 전체 139개 중 138개 통과, 환경 변수로 활성화하는 SMTP 발송 테스트 1개 건너뜀.
- H2 테스트에서 두 출처 병합, 재적재, 누락된 선택값 보존, 필수값 오류 시 전체 롤백을 확인했다.
- 별도 MySQL 8.4에서 공식 품목 페이지의 예시 데이터를 입력 형식에 맞춰 두 번 적재했다. 두 번 모두 행 수 1, ID 1이었다. 실제 로그인 쿠키로 이름 검색 후 그 ID의 상세에서 효능·주의사항과 공식 URL을 확인했다.
- 초기 샘플 검증은 파일 기반으로 수행했다. 프론트 브라우저 연동은 이 검증 범위 밖이다. 확인 당시 프론트의 약 상세 화면은 예시 데이터, 상담 링크는 고정 ID를 사용하고 있었다.
