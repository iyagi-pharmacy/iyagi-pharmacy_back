import importlib.util
import sqlite3
import unittest
from pathlib import Path
from unittest.mock import patch


script = Path(__file__).resolve().parents[1] / "import-drug-catalog.py"
spec = importlib.util.spec_from_file_location("drug_catalog", script)
catalog = importlib.util.module_from_spec(spec)
spec.loader.exec_module(catalog)


class DownloadTests(unittest.TestCase):
    def test_changed_total_resets_only_affected_source_and_restarts_at_page_one(self):
        with sqlite3.connect(":memory:") as db:
            db.execute("CREATE TABLE items(code TEXT, source TEXT, payload TEXT, updated TEXT, PRIMARY KEY(code,source))")
            db.execute("CREATE TABLE progress(source TEXT PRIMARY KEY, received INTEGER, next_page INTEGER, total INTEGER)")
            for source in ("easy", "permit"):
                db.execute("INSERT INTO items VALUES ('old', ?, '{}', '')", (source,))
                db.execute("INSERT INTO progress VALUES (?, 2, 2, 3)", (source,))
            db.commit()

            with patch.object(catalog, "get_page", return_value={"totalCount": 4}) as fetch:
                with self.assertRaisesRegex(ValueError, "첫 페이지부터"):
                    catalog.download(db, "easy", "endpoint", "itemSeq", "key")
                fetch.assert_called_once_with("endpoint", "key", 2)
            self.assertEqual(db.execute("SELECT source, code FROM items").fetchall(), [("permit", "old")])
            self.assertEqual(db.execute("SELECT * FROM progress").fetchall(), [("permit", 2, 2, 3)])

            page = {"totalCount": 4, "pageNo": 1, "numOfRows": 4, "items": [{"itemSeq": str(i)} for i in range(4)]}
            with patch.object(catalog, "get_page", return_value=page) as fetch:
                catalog.download(db, "easy", "endpoint", "itemSeq", "key")
                fetch.assert_called_once_with("endpoint", "key", 1)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM items WHERE source='easy'").fetchone(), (4,))

    def test_retry_after_failure_preserves_complete_pages_and_merges_variants(self):
        with sqlite3.connect(":memory:") as db:
            db.execute("CREATE TABLE items(code TEXT, source TEXT, payload TEXT, updated TEXT, PRIMARY KEY(code,source))")
            db.execute("CREATE TABLE progress(source TEXT PRIMARY KEY, received INTEGER, next_page INTEGER, total INTEGER)")
            first = {"totalCount": 3, "pageNo": 1, "numOfRows": 2, "items": [
                {"itemSeq": "1", "updateDe": "2025-01-01", "itemName": "과거"},
                {"itemSeq": "1", "updateDe": "2026-01-01", "itemName": "최신"},
            ]}
            last = {"totalCount": 3, "pageNo": 2, "numOfRows": 2, "items": [{"itemSeq": "2", "itemName": "다른 약"}]}
            with patch.object(catalog, "get_page", side_effect=[first, ValueError("통신 오류")]):
                with self.assertRaisesRegex(ValueError, "통신 오류"):
                    catalog.download(db, "easy", "endpoint", "itemSeq", "key")
            with patch.object(catalog, "get_page", return_value=last) as fetch:
                catalog.download(db, "easy", "endpoint", "itemSeq", "key")
                fetch.assert_called_once_with("endpoint", "key", 2)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM items").fetchone(), (2,))
            self.assertIn("최신", db.execute("SELECT payload FROM items WHERE code='1'").fetchone()[0])
            with patch.object(catalog, "get_page") as fetch:
                catalog.download(db, "easy", "endpoint", "itemSeq", "key")
                fetch.assert_not_called()

    def test_pill_snapshot_keeps_sides_and_excludes_other_sources(self):
        import json
        import tempfile
        with sqlite3.connect(":memory:") as db, tempfile.TemporaryDirectory() as folder:
            db.execute("CREATE TABLE items(code TEXT, source TEXT, payload TEXT, updated TEXT, PRIMARY KEY(code,source))")
            db.execute("CREATE TABLE progress(source TEXT PRIMARY KEY, received INTEGER, next_page INTEGER, total INTEGER)")
            db.execute("INSERT INTO items VALUES ('other', 'permit', '{}', '')")
            pill = {"ITEM_SEQ": "001", "PRINT_FRONT": "ABC", "PRINT_BACK": "2", "DRUG_SHAPE": "원형",
                    "COLOR_CLASS1": "하양", "COLOR_CLASS2": "분홍", "LINE_FRONT": "-", "LINE_BACK": None,
                    "ITEM_IMAGE": "https://example.test/item", "FORM_CODE_NAME": "정제"}
            page = {"totalCount": 2, "items": {"item": [
                {"ITEM_SEQ": "001", "IMG_REGIST_TS": "20230101", "PRINT_FRONT": "OLD"},
                dict(pill, IMG_REGIST_TS="20260101")]}}
            with patch.object(catalog, "get_page", return_value=page) as fetch:
                catalog.download(db, *catalog.PILLS, "key")
                fetch.assert_called_once_with("MdcinGrnIdntfcInfoService03/getMdcinGrnIdntfcInfoList03", "key", 1)
            with patch.object(catalog.subprocess, "run") as run:
                catalog.import_pills(db, Path(folder), "test.jar")
                args = run.call_args.args[0]
                self.assertEqual(args[3:5], ["--import-drugs", "--pills-only"])
                self.assertEqual(json.loads(Path(args[-1]).read_text(encoding="utf-8")), [pill])
