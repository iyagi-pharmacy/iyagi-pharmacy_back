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
