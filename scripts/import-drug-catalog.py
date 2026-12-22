"""식약처 품목 또는 낱알 자료를 수집해 JAR 적재 명령에 전달한다."""
import argparse
from contextlib import nullcontext
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import unquote, urlencode
from urllib.request import urlopen


SERVICES = (
    ("easy", "DrbEasyDrugInfoService/getDrbEasyDrugList", "itemSeq"),
    ("permit", "DrugPrdtPrmsnInfoService08/getDrugPrdtPrmsnDtlInq08", "ITEM_SEQ"),
)
INGREDIENTS = ("ingredient", SERVICES[1][1], "ITEM_SEQ")
PILLS = ("pill", "MdcinGrnIdntfcInfoService03/getMdcinGrnIdntfcInfoList03", "ITEM_SEQ")
FIELDS = {
    "ingredient": ("ITEM_SEQ", "ITEM_NAME", "MAIN_ITEM_INGR", "MATERIAL_NAME"),
    "pill": ("ITEM_SEQ", "PRINT_FRONT", "PRINT_BACK", "DRUG_SHAPE", "COLOR_CLASS1", "COLOR_CLASS2",
             "LINE_FRONT", "LINE_BACK", "ITEM_IMAGE", "FORM_CODE_NAME"),
    "easy": ("itemSeq", "itemName", "entpName", "efcyQesitm", "useMethodQesitm", "atpnWarnQesitm",
             "atpnQesitm", "intrcQesitm", "seQesitm", "itemImage"),
    "permit": ("ITEM_SEQ", "ITEM_NAME", "ENTP_NAME", "ETC_OTC_CODE", "VALID_TERM", "EE_DOC_DATA",
               "UD_DOC_DATA", "NB_DOC_DATA"),
}
PAGE_SIZE = 100


def get_page(endpoint, key, number):
    params = urlencode(dict(serviceKey=key, pageNo=number, numOfRows=PAGE_SIZE, type="json"))
    for attempt in range(3):
        try:
            with urlopen(f"https://apis.data.go.kr/1471000/{endpoint}?{params}", timeout=90) as response:
                payload = json.load(response)
            break
        except HTTPError as error:
            if error.code not in (429, 500, 502, 503, 504) or attempt == 2:
                raise ValueError(f"{endpoint} {number}페이지 HTTP {error.code}") from None
        except (TimeoutError, socket.timeout, URLError):
            if attempt == 2:
                raise ValueError(f"{endpoint} {number}페이지 네트워크 오류") from None
        time.sleep(2 ** (attempt + 1))
    if str(payload.get("header", {}).get("resultCode")) != "00":
        raise ValueError(f"{endpoint} {number}페이지 API 응답 오류")
    return payload["body"]


def get_pages(endpoint, key, first_number):
    first = get_page(endpoint, key, first_number)
    yield first
    size = int(first.get("numOfRows") or PAGE_SIZE)
    last = (int(first["totalCount"]) + size - 1) // size
    # 최대 네 페이지씩 동시에 받되 처리 순서는 페이지 번호로 유지한다.
    with ThreadPoolExecutor(max_workers=4) as pool:
        for start in range(first_number + 1, last + 1, 4):
            numbers = range(start, min(start + 4, last + 1))
            yield from pool.map(lambda n: get_page(endpoint, key, n), numbers)


def download(db, service, endpoint, code_field, key):
    progress = db.execute("SELECT received, next_page, total FROM progress WHERE source=?", (service,)).fetchone()
    received, number, total = progress or (0, 1, None)
    if received == total:
        return
    for body in get_pages(endpoint, key, number):
        page_total = int(body["totalCount"])
        if total is not None and page_total != total:
            # 이전 페이지에만 있던 품목까지 정리해야 새 목록에 섞이지 않는다.
            with db:
                db.execute("DELETE FROM items WHERE source=?", (service,))
                db.execute("DELETE FROM progress WHERE source=?", (service,))
            raise ValueError(f"{service} 전체 건수가 {total}에서 {page_total}(으)로 변경되어 "
                             "해당 출처의 캐시를 초기화했습니다. 같은 명령을 다시 실행하면 첫 페이지부터 수집합니다.")
        total = page_total
        items = body.get("items") or []
        if isinstance(items, dict):
            items = items["item"]
            if isinstance(items, dict):
                items = [items]
        if not isinstance(items, list) or not items:
            if received == total and total > 0:
                break
            raise ValueError(f"{service} {number}페이지가 비었습니다.")
        size = int(body.get("numOfRows") or PAGE_SIZE)
        if size <= 0 or int(body.get("pageNo", number)) != number:
            raise ValueError(f"{service} 페이지 번호 또는 크기 오류")
        for entry in items:
            row = entry.get("item", entry)
            code = str(row.get(code_field) or "").strip()
            if not code:
                raise ValueError(f"{service} {number}페이지 품목 코드 누락")
            # 한 품목에 여러 이미지 행이 올 수 있다. 최근 수정일 우선, 동률은 고정 순서로 선택한다.
            updated = str(row.get("updateDe") or row.get("CHANGE_DATE") or row.get("IMG_REGIST_TS") or "")
            payload = json.dumps({k: row[k] for k in FIELDS[service] if k in row}, ensure_ascii=False)
            db.execute("""
                INSERT INTO items(code, source, payload, updated) VALUES (?, ?, ?, ?)
                ON CONFLICT(code, source) DO UPDATE SET payload=excluded.payload, updated=excluded.updated
                WHERE (excluded.updated, excluded.payload) > (items.updated, items.payload)
            """, (code, service, payload, updated))
        received += len(items)
        if received > total:
            raise ValueError(f"{service} 응답 건수가 totalCount를 초과했습니다.")
        if number == 1 or number % 20 == 0 or received == total:
            print(f"{service}: {received}/{total}", flush=True)
        number += 1
        # 페이지와 체크포인트를 함께 저장해 네트워크 오류 후 마지막 완료 페이지부터 재개한다.
        db.execute("INSERT OR REPLACE INTO progress VALUES (?, ?, ?, ?)", (service, received, number, total))
        db.commit()
    if received != total:
        raise ValueError(f"{service} 수집 건수가 일치하지 않습니다: {received}/{total}")


def import_catalog(db, folder, jar):
    # 두 출처의 페이지 순서는 다르므로 같은 품목의 자료를 모은 뒤 배치로 넘긴다.
    cursor = db.execute("""
        SELECT code, MAX(CASE WHEN source='easy' THEN payload END),
                     MAX(CASE WHEN source='permit' THEN payload END)
        FROM items WHERE source IN ('easy','permit') GROUP BY code ORDER BY code
    """)
    count = 0
    while rows := cursor.fetchmany(250):
        files = []
        for index, name in [(1, "easy"), (2, "permit")]:
            path = folder / (name + ".json")
            path.write_text("[" + ",".join(row[index] for row in rows if row[index]) + "]", encoding="utf-8")
            files.append(str(path))
        java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
        subprocess.run([java, "-jar", jar, "--import-drugs", *files], check=True)
        count += len(rows)
    print(f"총 {count}개 품목 적재 완료", flush=True)


def import_pills(db, folder, jar):
    # 전체 페이지를 받은 뒤 한 번에 넘겨야 중간 실패로 이전 식별 자료가 일부만 교체되지 않는다.
    rows = db.execute("SELECT payload FROM items WHERE source='pill' ORDER BY code")
    path = folder / "pills.json"
    path.write_text("[" + ",".join(row[0] for row in rows) + "]", encoding="utf-8")
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    subprocess.run([java, "-jar", jar, "--import-drugs", "--pills-only", str(path)], check=True)


def import_ingredients(db, folder, jar):
    # 기존 허가 캐시는 성분 필드가 없으므로 별도 출처로 수집한다. 두 파일 모두 완성한 후 한 번에 반영한다.
    files = []
    for source in ("ingredient", "easy"):
        total = db.execute("SELECT total FROM progress WHERE source=? AND received=total", (source,)).fetchone()
        rows = db.execute("SELECT payload FROM items WHERE source=? ORDER BY code", (source,)).fetchall()
        # e약은요는 같은 품목의 여러 행이 있어 download에서 최신 행만 남긴다.
        if not total or not rows or (source == "ingredient" and len(rows) != total[0]):
            raise ValueError(f"{source} 수집 누락 또는 품목 코드 중복을 확인하세요.")
        path = folder / f"{source}-supplement.json"
        path.write_text("[" + ",".join(row[0] for row in rows) + "]", encoding="utf-8")
        files.append(str(path))
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    subprocess.run([java, "-jar", jar, "--import-drugs", "--ingredients-only", *files], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--cache", type=Path, help="다운로드를 재개할 전용 디렉터리")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--ingredients-only", action="store_true", help="기존 품목의 주성분·함량과 빈 상호작용만 보완")
    mode.add_argument("--pills-only", action="store_true", help="기존 품목에 낱알식별 자료만 동기화")
    args = parser.parse_args()
    if not args.jar.is_file():
        parser.error("실행 가능한 Spring Boot JAR 경로를 확인하세요.")
    for name in ("MFDS_SERVICE_KEY", "DB_URL", "DB_USERNAME", "DB_PASSWORD"):
        if name not in os.environ or (name != "DB_PASSWORD" and not os.environ[name]):
            parser.error(f"{name} 환경 변수가 필요합니다.")
    if args.cache:
        args.cache.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (nullcontext(args.cache) if args.cache else tempfile.TemporaryDirectory(prefix="iyagi-mfds-")) as directory:
        folder = Path(directory)
        db = sqlite3.connect(folder / "catalog.sqlite", timeout=60)
        try:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("CREATE TABLE IF NOT EXISTS items(code TEXT, source TEXT, payload TEXT, updated TEXT, PRIMARY KEY(code, source))")
            db.execute("CREATE TABLE IF NOT EXISTS progress(source TEXT PRIMARY KEY, received INTEGER, next_page INTEGER, total INTEGER)")
            if args.ingredients_only:
                for source in (INGREDIENTS, SERVICES[0]):
                    download(db, *source, unquote(os.environ["MFDS_SERVICE_KEY"].strip()))
                import_ingredients(db, folder, args.jar)
                return
            if args.pills_only:
                # 실패한 수집만 이어받고, 성공한 이전 실행의 캐시는 새 동기화에 사용하지 않는다.
                if db.execute("SELECT 1 FROM progress WHERE source='pill' AND received=total").fetchone():
                    with db:
                        db.execute("DELETE FROM items WHERE source='pill'")
                        db.execute("DELETE FROM progress WHERE source='pill'")
                download(db, *PILLS, unquote(os.environ["MFDS_SERVICE_KEY"].strip()))
                import_pills(db, folder, args.jar)
                return
            for service, endpoint, field in SERVICES:
                download(db, service, endpoint, field, unquote(os.environ["MFDS_SERVICE_KEY"].strip()))
            import_catalog(db, folder, args.jar)
        finally:
            db.close()


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, sqlite3.Error, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
