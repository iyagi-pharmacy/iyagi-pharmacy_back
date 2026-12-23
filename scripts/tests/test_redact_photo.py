import importlib.util
import io
import json
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import numpy as np

from PIL import Image, ImageDraw, ImageFont, PngImagePlugin

script = Path(__file__).resolve().parents[1] / "redact-photo.py"
spec = importlib.util.spec_from_file_location("redact_photo", script)
redact = importlib.util.module_from_spec(spec)
spec.loader.exec_module(redact)

CATALOG = [["예시정50밀리그램", "예시제약", "AB", "12"], ["다른캡슐", "약품회사", "CD", None]]
FONT = next((font for font in redact.FONTS if Path(font).is_file()), None)


def fixture(pill=False):
    image = Image.new("RGB", (920, 650), "white")
    draw = ImageDraw.Draw(image)
    if pill:
        draw.ellipse((215,80,705,570), fill=(235,174,25))
        draw.text((460,325), "AB", font=ImageFont.truetype(FONT,105), anchor="mm", fill="black")
    else:
        font = ImageFont.truetype(FONT, 54)
        for i, label in enumerate(["환자명 가상고객", "000000-0000000", "예시정 50mg", "010-0000-0000"]):
            draw.text((80, 50+i*130), label, font=font, fill="black")
        for x in range(650,830,7):
            draw.line((x, 470, x,570), fill="black", width=3)
    out = io.BytesIO()
    metadata = PngImagePlugin.PngInfo()
    metadata.add_text("name", "private-id")
    image.save(out, "PNG", pnginfo=metadata)
    return out.getvalue()


class RedactTests(unittest.TestCase):
    def setUp(self):
        self.catalog = redact.Catalog(CATALOG)
        self.ocr = Mock()

    def test_corrects_only_one_unambiguous_catalog_character(self):
        catalog = redact.Catalog([["시험정", None, "ABO", "AIB"], ["다른정", None, "ALB", None]])
        self.assertEqual(redact.corrected_mark("AB0", catalog), "ABO")
        for mark in ["ABO", "A1B", "A80", "008", "가상고객", None]:
            self.assertIsNone(redact.corrected_mark(mark, catalog))

    def test_synthetic_label_matrix_with_mock_ocr(self):
        # 10개 가상 품목명과 함량 10종. OCR 인식률이 아니라 판독 이후의 품목·함량 보존을 확인한다.
        names = ["가상" + letter + "정" for letter in "가나다라마바사아자차"]
        catalog = redact.Catalog([[name + str(mg) + "밀리그램", "예시제약", None, None]
                                  for name in names for mg in range(10, 101, 10)])
        for name in names:
            for mg in range(10, 101, 10):
                with self.subTest(name=name, mg=mg):
                    label = f"{name} {mg}mg"
                    image = io.BytesIO()
                    redact.render_labels([label, "가상고객"]).save(image, "PNG")
                    self.ocr.readtext.return_value = [([], label, .99), ([], "가상고객", .98)]
                    sanitized = redact.sanitize(image.getvalue(), catalog, self.ocr)
                    expected = io.BytesIO()
                    redact.render_labels([f"{name}  {mg}mg"]).save(expected, "PNG")
                    self.assertEqual(sanitized, expected.getvalue())

    def test_no_original_pixels_or_metadata_even_when_ocr_misses_personal_data(self):
        self.ocr.readtext.return_value = [([], "예시정 50mg", 0.93), ([], "가상고객", 0.99)]
        result = redact.sanitize(fixture(), self.catalog, self.ocr)
        expected = io.BytesIO()
        redact.render_labels(["예시정  50mg"]).save(expected, "PNG")
        self.assertEqual(result, expected.getvalue())
        self.assertNotIn(b"private-id", result)

    def test_rejects_mixed_line_unknown_drug_and_wrong_dose(self):
        for text in ("가상고객 예시정", "예시정01000000000", "예시정 150mg", "미등록정", "예시정 타사"):
            self.assertIsNone(self.catalog.label(text))
        self.assertEqual(self.catalog.label("예시정 50mg 예시제약"), "예시정  50mg  예시제약")

    def test_package_prefix_stays_local_and_never_joins_other_lines(self):
        names = ["콜대원콜드큐시럽", "콜대원코프큐시럽", "이지엔6예시연질캡슐", "가상약50mg정"]
        catalog = redact.Catalog([[name, "", None, None] for name in names])
        for text in ("콜대원", "콜대원 콜드큐", "이지엔6"):
            self.ocr.readtext.return_value = [([], text, .96), ([], "가상고객", .99),
                                              ([], "01000000000", .99), ([], "20mL", .99)]
            result = redact.sanitize(fixture(), catalog, self.ocr)
            self.assertEqual(json.loads(result), [text.replace(" ", "")])
        for text in ("콜대", "콜대원010", "가상약5", "콜대원 가상고객", "콜대원콜드큐시럽 90mg"):
            self.assertIsNone(catalog.package_prefix(text))
        self.ocr.readtext.return_value = [([], "콜대원", .6)]
        with self.assertRaises(redact.Unreadable):
            redact.sanitize(fixture(), catalog, self.ocr)

    def test_package_retries_require_consistent_readings(self):
        catalog = redact.Catalog([["콜대원예시시럽", "", None, None], ["가상약스프레이", "", None, None]])
        box = [[30,30], [500,30], [500,150], [30,150]]
        self.ocr.readtext.return_value = [(box, "콜대원", .72)]
        self.ocr.recognize.return_value = [([], "콜대원", .82)]
        self.assertEqual(json.loads(redact.sanitize(fixture(), catalog, self.ocr)), ["콜대원"])
        self.ocr.recognize.return_value = [([], "콜대언", .95)]
        with self.assertRaises(redact.Unreadable):
            redact.sanitize(fixture(), catalog, self.ocr)
        self.ocr.readtext.return_value = [(box, "가상악스프레이", .84)]
        correct = [([], "가상약스프레이", .85)]
        self.ocr.recognize.side_effect = [correct, [([], "가상악스프레이", .91)]]
        with self.assertRaises(redact.Unreadable):
            redact.sanitize(fixture(), catalog, self.ocr)
        self.ocr.recognize.side_effect = [correct, correct]
        result = redact.sanitize(fixture(), catalog, self.ocr)
        expected = io.BytesIO()
        redact.render_labels(["가상약스프레이"]).save(expected, "PNG")
        self.assertEqual(result, expected.getvalue())

    def test_package_forms_and_full_label_precedence(self):
        names = ["가상약시럽", "가상약연고", "가상약점안액", "가상약스프레이",
                 "가상약플라스타", "가상약로션", "가상약흡입제", "가상약현탁액"]
        catalog = redact.Catalog([[name, "", None, None] for name in names])
        for name in names:
            self.assertEqual(catalog.label(name), name)
        self.ocr.readtext.return_value = [([], "가상약", .99), ([], names[0], .95)]
        expected = io.BytesIO()
        redact.render_labels([names[0]]).save(expected, "PNG")
        self.assertEqual(redact.sanitize(fixture(), catalog, self.ocr), expected.getvalue())

    def test_no_positive_match_never_releases_document(self):
        for words in ([], [([], "예시정", 0.1)], [([], "000000-0000000", 0.99)]):
            self.ocr.readtext.return_value = words
            with self.assertRaises(redact.Unreadable):
                redact.sanitize(fixture(), self.catalog, self.ocr)

    def test_only_known_imprint_inside_one_pill(self):
        box = [[360,275],[560,275],[560,380],[360,380]]
        self.ocr.readtext.return_value = [(box, "AB", 0.99)]
        result = redact.sanitize(fixture(True), self.catalog, self.ocr)
        self.assertNotIn(b"private-id", result)
        self.assertNotEqual(Image.open(io.BytesIO(result)).size, (920,650))
        for words in ([(box, "ZZ", 0.99)], [(box, "AB", 0.2)], [(box,"AB",1), (box,"CD",1)]):
            self.ocr.readtext.return_value = words
            with self.assertRaises(redact.Unreadable):
                redact.sanitize(fixture(True), self.catalog, self.ocr)

    def test_corrupt_and_oversized_input_never_reaches_ocr(self):
        for data in (b"", b"broken", bytes(redact.MAX_BYTES+1)):
            with self.assertRaises((redact.Unreadable, OSError)):
                redact.sanitize(data, self.catalog, self.ocr)
        self.ocr.readtext.assert_not_called()

    def test_ruler_frame_and_background_text_do_not_change_the_pill(self):
        image = Image.new("RGB", (780, 600), (190, 205, 220))
        draw = ImageDraw.Draw(image)
        draw.ellipse((290, 210, 470, 390), fill=(225, 176, 28))
        pill = ([[332, 278], [420, 278], [420, 320], [332, 320]], "A B", 0.97)
        expected = redact.pill_image(np.asarray(image), [pill], self.catalog)
        draw.rectangle((0, 0, 779, 599), outline="black", width=2)
        draw.line((0, 80, 780, 80), fill="black", width=2)
        for x in range(10, 770, 20):
            draw.line((x, 55, x, 80), fill="black", width=2)
        words = [([[x,10], [x+42,10], [x+42,48], [x,48]], label, 1.0)
                 for x, label in [(10, "10"), (140, "(mm)"), (290, "개인정보")]]
        actual = redact.pill_image(np.asarray(image), words + [pill], self.catalog)
        self.assertEqual(actual.tobytes(), expected.tobytes())

    def test_two_pills_never_share_imprints_or_lines(self):
        image = Image.new("RGB", (1200, 620), "white")
        draw = ImageDraw.Draw(image)
        for x in (100, 740):
            draw.ellipse((x, 200, x+200, 400), fill="gold")
        left = ([[155,270], [245,270], [245,320], [155,320]], "AB", 0.92)
        right = ([[795,270], [885,270], [885,320], [795,320]], "CD", 0.93)
        rgb = np.asarray(image)
        self.assertEqual(len(redact.pill_regions(rgb)), 2)
        single = redact.pill_image(rgb, [left], self.catalog)
        self.assertEqual(single.size, (760,760))
        double = redact.pill_image(rgb, [left, right], self.catalog)
        self.assertEqual(double.size, (1080,540))
        # 문자 하나씩 서로 다른 약에 찍혀 있어도 합쳐서 AB를 만들지 않는다.
        with self.assertRaises(redact.Unreadable):
            redact.pill_image(rgb, [(left[0], "A", 1), (right[0], "B", 1)], self.catalog)

    def test_unmarked_pink_tablets_return_only_local_appearance(self):
        image = Image.new("RGB", (600, 500), "white")
        draw = ImageDraw.Draw(image)
        for y in (75, 260):
            draw.rounded_rectangle((125, y, 405, y+110), radius=55, fill=(247, 168, 170))
        stream = io.BytesIO()
        image.save(stream, "PNG")
        self.ocr.readtext.return_value = []
        result = json.loads(redact.sanitize(stream.getvalue(), self.catalog, self.ocr))
        self.assertEqual(result["pills"], [dict(shape="장방형", colors=["분홍"],
                                               imprintFront=None, lineFront=None)] * 2)

    def test_opencv_line_array_shapes(self):
        rgb = np.asarray(Image.open(io.BytesIO(fixture(True))).convert("RGB"))
        words = [([[360,275],[560,275],[560,380],[360,380]], "AB", 0.99)]
        line = np.array([[245, 20, 245, 470]], dtype=np.int32)
        with patch.object(redact.cv2, "HoughLinesP", side_effect=[line, line[:,None,:], None]):
            flat = redact.pill_image(rgb, words, self.catalog)
            nested = redact.pill_image(rgb, words, self.catalog)
            blank = redact.pill_image(rgb, words, self.catalog)
        self.assertEqual(flat.tobytes(), nested.tobytes())
        self.assertNotEqual(flat.tobytes(), blank.tobytes())

    def test_local_vector_is_separate_from_rendered_image_and_no_metadata(self):
        box = [[360,275],[560,275],[560,380],[360,380]]
        self.ocr.readtext.return_value = [(box, "AB", .99)]
        data = redact.sanitize(fixture(True), self.catalog, self.ocr, local=True)
        result = json.loads(data)
        self.assertNotIn(b"private-id", data)
        self.assertEqual(result["pills"][0]["imprintFront"], "AB")
        self.assertNotIn("preview", result)
        self.assertEqual(len(result["vectors"]), 1)

    def test_cached_official_vector_is_used_and_untrusted_keys_are_rejected(self):
        import pill_vectors as vectors
        from tempfile import TemporaryDirectory
        import base64
        with TemporaryDirectory() as temp, patch.object(vectors, "CACHE", Path(temp)), \
                patch.object(vectors, "fetch", return_value=fixture(True)) as fetch:
            self.assertIsNone(vectors.lookup("../outside"))
            reference = vectors.lookup("ref22")[0]
            value = base64.b64encode(reference.tobytes()).decode()
            scores = vectors.compare([dict(position=1, keys=["ref22"], vector=value)])
            self.assertAlmostEqual(scores[1]["ref22"], 1., places=4)
            fetch.assert_called_once_with("ref22")

    def test_short_imprint_requires_agreement(self):
        gray = np.full((120, 120), 128, np.uint8)
        read = [(None, "AB", .99)]
        self.ocr.readtext.side_effect = [read, [], [], []]
        self.assertIsNone(redact.retry_imprint(gray, self.ocr, self.catalog, False))
        self.ocr.readtext.side_effect = [read, [], read, []]
        self.assertEqual(redact.retry_imprint(gray, self.ocr, self.catalog, False), "AB")

    def test_worker_keeps_unreadable_frame_separate_from_next_request(self):
        import struct
        first = json.dumps(CATALOG).encode()
        second = json.dumps([["별도품목정", None, "XY", None]]).encode()
        image = fixture(True)
        data = b"".join(struct.pack(">II", len(catalog), len(image)) + catalog + image
                        for catalog in (first, second))
        self.ocr.readtext.return_value = [([[360,275],[560,275],[560,380],[360,380]], "XY", .99)]
        results = io.BytesIO()
        redact.serve(io.BytesIO(data), results, self.ocr)
        results.seek(0)
        self.assertEqual(struct.unpack(">I", results.read(4))[0], 0)
        size = struct.unpack(">I", results.read(4))[0]
        self.assertEqual(json.loads(results.read(size))["pills"][0]["imprintFront"], "XY")
        self.assertEqual(results.read(), b"")

    def test_weak_long_mark_needs_repeated_unique_support(self):
        catalog = redact.Catalog([["시험정", None, "ABCDEF", "125"]])
        readings = [(2, "ABCXEF", .41), (5, "ABCBEF", .51)]
        self.assertEqual(redact.consensus(readings, catalog), "ABCDEF")
        self.assertIsNone(redact.consensus(readings[:1], catalog))
        self.assertIsNone(redact.consensus([(2, "126", .9), (5, "126", .9)], catalog))
        catalog.marks.add("ABCGEF")
        self.assertIsNone(redact.consensus(readings, catalog))

    def test_compares_the_entire_allowed_set_before_shortlisting(self):
        import pill_vectors as vectors
        import base64
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as temp, patch.object(vectors, "CACHE", Path(temp)), \
                patch.object(vectors, "fetch", side_effect=AssertionError("unexpected network")):
            keys = ["img" + str(i) for i in range(20)] + ["IMG0"]
            for i, key in enumerate(keys):
                matrix = np.zeros((2, vectors.LENGTH), dtype="<f4")
                matrix[:, 0] = .4
                matrix[:, 1:7] = 128
                matrix[0, 7+i] = 1
                matrix[1, 7+i+32] = 1
                np.save(vectors.cache_file(key), matrix)
            vectors.pack(keys)
            query = base64.b64encode(matrix[1].tobytes()).decode()
            for order in (keys, keys[::-1]):
                scores = vectors.compare([dict(position=1, keys=order, vector=query)])[1]
                self.assertEqual(len(scores), 10)
                self.assertEqual(max(scores, key=scores.get), "IMG0")
            self.assertNotEqual(vectors.cache_file("img0"), vectors.cache_file("IMG0"))

    def test_official_image_preserves_side_view_and_ignores_border_color(self):
        import pill_vectors as vectors
        image = Image.new("RGB", (780, 426), (180, 202, 225))
        draw = ImageDraw.Draw(image)
        draw.rectangle((0, 0, 779, 9), fill=(230, 212, 225))
        for x in (40, 285, 530):
            draw.ellipse((x, 100, x+200, 300), fill=(201, 214, 215))
        contours = vectors.low_contrast_regions(np.asarray(image))
        self.assertEqual(len(contours), 3)
        self.assertTrue(all(vectors.cv2.boundingRect(c)[1] >= 95 for c in contours))
