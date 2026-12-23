"""상담 사진에서 공식 자료로 확인한 글자와 낱알의 기하학적 특징만 새 PNG에 그린다."""
from bisect import bisect_left
import io
import json
import os
from pathlib import Path
import re
import sys
import unicodedata

ROOT = Path(__file__).resolve().parents[1]
os.environ["EASYOCR_MODULE_PATH"] = str(ROOT / ".venv-photo" / "ocr")

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageOps

MAX_BYTES = 10 * 1024 * 1024
MAX_PIXELS = 16_000_000
DOSE = re.compile(r"(\d{1,5}(?:\.\d{1,4})?)(밀리그램|마이크로그램|밀리리터|그램|mg|ml|mcg|μg|g|%)", re.I)
FORM = re.compile(
    r"[가-힣A-Za-z0-9]+(?:캡슐|캅셀|시럽|정|액|산|과립|연고|크림|패치|필름|겔|주사액|환|점안액|분말|"
    r"스프레이|에어로솔|흡입제|로션|카타플라스마|플라스타|좌제|트로키|현탁액|점안제|점비제|점이제|건조시럽|가글|젤|폼|유제|경고제)"
)
MARK = re.compile(r"[A-Z0-9]{1,8}")
FONTS = ("/System/Library/Fonts/AppleSDGothicNeo.ttc",
         "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
         "/usr/share/fonts/truetype/nanum/NanumGothic.ttf")


class Unreadable(Exception):
    """개인정보와 구분되는 단서를 충분히 얻지 못하면 모델 전송을 차단한다."""


def reader(prepare=False):
    import torch
    import easyocr
    # Apple Silicon에서 oneDNN의 LSTM 실행 실패를 피하고 PyTorch 기본 CPU 연산을 쓴다.
    if sys.platform == "darwin":
        torch.backends.mkldnn.enabled = False
    torch.set_num_threads(2)
    cv2.setNumThreads(1)
    return easyocr.Reader(["ko", "en"], gpu=False, quantize=False, verbose=False, download_enabled=prepare)


def normalize(text):
    text = unicodedata.normalize("NFKC", text or "")
    return re.sub(r"\s+", "", text).upper()


def dose(text):
    return (text.replace("마이크로그램", "ΜG").replace("밀리그램", "MG").replace("밀리리터", "ML")
            .replace("그램", "G").replace("MCG", "ΜG"))


class Catalog:
    def __init__(self, rows):
        self.labels = {}
        self.marks = set()
        self.fragments = set()
        names = set()
        for name, maker, front, back in rows:
            for raw in (front, back):
                self.fragments.update(part for part in (raw or "").upper().split()
                                      if MARK.fullmatch(part) and len(part) >= 3 and not part.isdigit())
                mark = normalize(raw)
                if MARK.fullmatch(mark) and not (mark.isdigit() and len(mark) > 4):
                    self.marks.add(mark)
            # 공식 품목명에서 제형까지의 이름과 뒤에 명시된 함량만 사전에 넣는다.
            text = normalize(name)
            if text:
                names.add(text)
            match = FORM.match(text)
            if not match or len(match[0]) < 3:
                continue
            drug = match[0]
            strength = DOSE.match(text, match.end())
            company = normalize(maker)
            if not re.fullmatch(r"[가-힣A-Z0-9()]{3,45}", company):
                company = ""
            self.labels.setdefault(drug, set()).add((dose(strength[0]) if strength else "", company))

        self.names = sorted(names)

    def package_prefix(self, raw):
        # 제형이 생략된 포장 전면. 한 영역 전체가 공식 품목명 앞부분일 때만 로컬 검색한다.
        # 숫자열, 함량 일부, 잘못 읽은 제형 뒤의 문자를 잘라서 브랜드로 재시도하지 않는다.
        text = normalize(raw)
        if not re.fullmatch(r"[가-힣A-Z]{3,29}[0-9]?", text) or FORM.match(text):
            return None
        index = bisect_left(self.names, text)
        for i in range(index, len(self.names)):
            name = self.names[i]
            if not name.startswith(text):
                break
            # 이지엔6 같은 브랜드의 숫자만 허용하고 50mg의 5 등 불완전한 함량은 제외한다.
            if not text[-1].isdigit() or (not DOSE.match(name, len(text) - 1)
                                         and not name[len(text):len(text)+1].isdigit()):
                return text
        return None

    def label(self, raw):
        # 한 OCR 영역 전체가 허용된 조합일 때만 출력한다. 이름·식별번호가 섞인 줄은 버린다.
        text = normalize(raw)
        match = FORM.match(text)
        if not match:
            return None
        drug = match[0]
        if drug not in self.labels:
            return None
        rest = text[match.end():]
        strength = DOSE.match(rest)
        value = dose(strength[0]) if strength else ""
        company = rest[strength.end():] if strength else rest
        for known, maker in self.labels[drug]:
            if value and value != known:
                continue
            if company and company != maker:
                continue
            return "  ".join(x for x in (drug, value.lower(), company) if x)
        return None


def render_labels(labels):
    if len(labels) > 5:
        raise Unreadable()
    path = next((font for font in FONTS if Path(font).is_file()), None)
    if not path:
        raise RuntimeError("Korean font required")
    font = ImageFont.truetype(path, 42)
    width = int(max(font.getlength(line) for line in labels)) + 80
    if width > 3000:
        raise Unreadable()
    clean = Image.new("RGB", (max(width, 640), 80 + 80 * len(labels)), "white")
    draw = ImageDraw.Draw(clean)
    for i, line in enumerate(labels):
        draw.text((40, 33 + 80 * i), line, font=font, fill="black")
    return clean


def pill_regions(rgb):
    """얇은 눈금과 테두리를 제거하고 사진 크기에 관계없이 낱알 후보를 각각 찾는다."""
    height, width = rgb.shape[:2]
    # 바깥 한 줄이 캡처 테두리일 수 있어 가장자리 띠 전체의 중앙값으로 배경색을 추정한다.
    band = max(1, min(height, width) // 20)
    border = np.vstack([side.reshape(-1, 3) for side in
                        (rgb[:band], rgb[-band:], rgb[:, :band], rgb[:, -band:])])
    background = np.median(border, axis=0).astype(np.int16)
    distance = np.max(np.abs(rgb.astype(np.int16) - background), axis=2)
    mask = (distance > 40).astype(np.uint8) * 255
    kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (7, 7))
    mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, kernel, borderType=cv2.BORDER_CONSTANT, borderValue=0)
    contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    regions = []
    for contour in contours:
        x, y, w, h = cv2.boundingRect(contour)
        if min(x, y, width-x-w, height-y-h) < 2 or min(w, h) < 55:
            continue
        area = cv2.contourArea(contour)
        rw, rh = cv2.minAreaRect(contour)[1]
        if (0.01 < area / (width * height) < 0.9 and 0.65 < area / (rw * rh) < 0.96
                and area >= 0.93 * cv2.contourArea(cv2.convexHull(contour))):
            regions.append(contour)
    return sorted(regions, key=lambda c: cv2.boundingRect(c)[:2])


def appearance_regions(rgb):
    # 밝기 차가 작거나 그림자가 이어진 경우 색차와 저채도 영역을 따로 분리한다.
    h, s, v = cv2.split(cv2.cvtColor(rgb, cv2.COLOR_RGB2HSV))
    lab = cv2.cvtColor(rgb, cv2.COLOR_RGB2LAB)
    masks = [(s < 23) & (v > 175), lab[:, :, 1] > 138,
             (s > 43) & (h > 18) & (h < 100), s > 65]
    height, width = h.shape
    kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (9, 9))
    regions = []
    for index, mask in enumerate(masks):
        binary = cv2.morphologyEx(mask.astype(np.uint8), cv2.MORPH_OPEN, kernel)
        if index != 1:
            binary = cv2.morphologyEx(binary, cv2.MORPH_CLOSE, kernel)
        for contour in cv2.findContours(binary, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)[0]:
            x, y, w, ht = cv2.boundingRect(contour)
            if min(x, y, width-x-w, height-y-ht) < 2 or min(w, ht) < 45:
                continue
            area = cv2.contourArea(contour)
            short, long = sorted(cv2.minAreaRect(contour)[1])
            if (short < 40 or long > 3.6 * short or not 0.003 < area/(width*height) < 0.75
                    or not 0.67 < area/(short*long) < 0.95
                    or area < 0.93 * cv2.contourArea(cv2.convexHull(contour))):
                continue
            regions.append(contour)
    unique = []
    for contour in sorted(regions, key=cv2.contourArea, reverse=True):
        x, y, w, ht = cv2.boundingRect(contour)
        if any(cv2.pointPolygonTest(other, (x+w/2, y+ht/2), False) >= 0 for other in unique):
            continue
        unique.append(contour)
        if len(unique) > 5:
            raise Unreadable()
    return sorted(unique, key=lambda c: cv2.boundingRect(c)[1])


def color_name(pixels):
    rgb = np.uint8([[np.median(pixels, axis=0)]])
    hue, sat, value = cv2.cvtColor(rgb, cv2.COLOR_RGB2HSV)[0, 0]
    if sat < 35:
        return "하양" if value > 165 else None
    if hue < 10 or hue >= 165:
        return "분홍" if value > 175 and sat < 145 else "빨강"
    if hue < 20:
        return "주황"
    if hue < 38:
        return "노랑"
    if hue < 95:
        return "초록"
    if hue < 130:
        return "파랑"
    return None


def retry_imprint(gray, ocr, catalog, two_colors):
    # 같은 낱알 안에서만 확대·회전한다. 임의의 글자나 저신뢰도 숫자는 검색하지 않는다.
    marks = set()
    for rotation in range(4):
        sample = np.rot90(gray, rotation).copy()
        h, w = sample.shape
        if h > 1.5*w:
            continue
        crops = (sample[:, :w//2], sample[:, w//2:]) if two_colors else (sample,)
        for crop in crops:
            zoom = min(4, 400 / max(crop.shape))
            enlarged = cv2.resize(crop, None, fx=zoom, fy=zoom, interpolation=cv2.INTER_CUBIC)
            enhanced = enlarged if two_colors else cv2.createCLAHE(4, (8, 8)).apply(enlarged)
            found = ocr.readtext(enhanced, allowlist="ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789",
                                 min_size=10, text_threshold=0.4, low_text=0.2, canvas_size=480)
            for _, text, score in found:
                mark = normalize(text)
                if (score >= .90 and len(mark) >= 3 and not mark.isdigit()
                        and (mark in catalog.marks or mark in catalog.fragments)):
                    marks.add(mark)
    return next(iter(marks)) if len(marks) == 1 else None


def appearance_clues(rgb, words, catalog, ocr):
    items = []
    for contour in appearance_regions(rgb):
        x, y, w, h = cv2.boundingRect(contour)
        roi = rgb[y:y+h, x:x+w]
        mask = np.zeros((h, w), np.uint8)
        cv2.drawContours(mask, [contour - np.array([x, y], np.int32)], -1, 255, cv2.FILLED)
        mask = cv2.erode(mask, np.ones((9, 9), np.uint8), borderType=cv2.BORDER_CONSTANT, borderValue=0)
        gray = cv2.cvtColor(roi, cv2.COLOR_RGB2GRAY)
        masked = gray.copy()
        masked[mask == 0] = np.median(gray[mask > 0])
        short, long = sorted(cv2.minAreaRect(contour)[1])
        shape = "원형" if long/short < 1.2 else "타원형" if long/short < 1.8 else "장방형"
        halves = np.indices(mask.shape)[int(w > h)] < max(w, h)/2
        colors = []
        for side in (halves, ~halves):
            color = color_name(roi[(mask > 0) & side])
            if color and color not in colors:
                colors.append(color)
        if not colors:
            continue
        mark = imprint(contour, words, catalog)
        corrected = False
        if not mark:
            mark = corrected_mark(read_mark(contour, words), catalog)
            corrected = bool(mark)
        if not mark:
            # 인식된 미등록 문자열을 지워서 유사 후보로 바꾸지 않는다.
            if len(colors) == 1 and any(len(box) == 4 and all(cv2.pointPolygonTest(contour, (float(a),float(b)), False) >= 0
                                         for a,b in box) for box, _, _ in words):
                continue
            mark = retry_imprint(gray if len(colors) == 2 else masked, ocr, catalog, len(colors) == 2)
        line = None
        edges = cv2.Canny(masked, 35, 100)
        segments = cv2.HoughLinesP(edges, 1, np.pi/180, int(short*.43),
                                   minLineLength=int(short*.6), maxLineGap=3)
        if segments is not None and len(colors) == 1:
            for a,b,c,d in segments.reshape(-1, 4):
                if abs(a+c-w) < .18*w and abs(b+d-h) < .18*h:
                    line = "-"
                    break
        item = dict(shape=shape, colors=colors, imprintFront=mark, lineFront=line)
        if corrected:
            item["ocrVariant"] = True
        items.append(item)
    return items


def read_mark(contour, words):
    # OCR 상자 전체가 한 낱알 안에 들어와야 한다. 바깥의 눈금, 로고, 개인정보는 버린다.
    parts = []
    for box, text, score in words:
        if len(box) != 4:
            continue
        distances = [cv2.pointPolygonTest(contour, (float(a), float(b)), False) for a, b in box]
        if all(d < 0 for d in distances):
            continue
        if min(distances) < 0 or score < 0.70:
            return None
        parts.append(normalize(text))
    if not 1 <= len(parts) <= 2:
        return None
    return "".join(parts)


def imprint(contour, words, catalog):
    mark = read_mark(contour, words)
    return mark if mark in catalog.marks else None


def corrected_mark(mark, catalog):
    # 사전에 있는 각인 한 개로만 복원될 때 그 공식 문자열만 로컬 검색에 사용한다.
    if not mark or not re.fullmatch(r"[A-Z0-9]{3,8}", mark) or mark.isdigit() or mark in catalog.marks:
        return None
    variants = set()
    for index, char in enumerate(mark):
        for group in ("0O", "1IL", "5S", "8B", "2Z"):
            if char not in group:
                continue
            for alternate in group.replace(char, ""):
                candidate = mark[:index] + alternate + mark[index + 1:]
                if candidate in catalog.marks and not candidate.isdigit():
                    variants.add(candidate)
    return next(iter(variants)) if len(variants) == 1 else None


def pill_image(rgb, words, catalog):
    panels = []
    for contour in pill_regions(rgb):
        mark = imprint(contour, words, catalog)
        if not mark:
            continue
        if len(panels) >= 5:
            raise Unreadable()
        x, y, w, h = cv2.boundingRect(contour)
        # 윤곽·색·분할선은 이 낱알의 좌표계 안에서만 추출한다.
        panel = render_pill(rgb[y:y+h, x:x+w], contour - np.array([x, y], np.int32), mark)
        panels.append(panel)
    if not panels:
        raise Unreadable()
    if len(panels) == 1:
        return panels[0]
    # 별개의 낱알을 한 제품의 양면으로 가정하지 않는다.
    columns = min(2, len(panels))
    clean = Image.new("RGB", (columns * 540, ((len(panels)+1)//2)*540), (130,130,130))
    for i, panel in enumerate(panels):
        panel.thumbnail((520,520))
        clean.paste(panel, ((i%2)*540 + (540-panel.width)//2, (i//2)*540 + (540-panel.height)//2))
    return clean


def render_pill(rgb, contour, mark):
    h, w = rgb.shape[:2]
    # 원본 픽셀은 복사하지 않는다. 윤곽을 단순화하고 대표색과 사전에 있는 각인만 다시 그린다.
    polygon = cv2.approxPolyDP(contour, 0.0025 * cv2.arcLength(contour, True), True)
    if not 5 <= len(polygon) <= 40:
        raise Unreadable()
    inside = np.zeros((h, w), np.uint8)
    cv2.drawContours(inside, [contour], -1, 255, cv2.FILLED)
    color = tuple(int(v) for v in np.median(rgb[inside > 0], axis=0))
    scale = 660 / max(w, h)
    size = (int(w*scale)+100, int(h*scale)+100)
    canvas = np.full((size[1], size[0], 3), 130, dtype=np.uint8)
    points = np.rint(polygon * scale + 50).astype(np.int32)
    cv2.fillConvexPoly(canvas, points, color)
    # 각인 자체가 분할선으로 인식되지 않도록 중앙의 긴 직선만 보존한다.
    edges = cv2.Canny(cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY), 60, 150)
    # 윤곽 경계가 분할선으로 검출되지 않도록 가장자리를 제외한다.
    interior = cv2.erode(inside, np.ones((7,7), np.uint8), borderType=cv2.BORDER_CONSTANT, borderValue=0)
    lines = cv2.HoughLinesP(cv2.bitwise_and(edges, interior), 1, np.pi/180, max(25, int(min(w,h)*0.4)),
                            minLineLength=int(min(w,h)*0.65), maxLineGap=3)
    if lines is not None:
        # OpenCV 버전에 따라 (N, 1, 4) 또는 (N, 4)로 반환된다.
        for a,b,c,d in np.asarray(lines).reshape(-1, 4):
            if abs(a+c-w) < w*0.15 and abs(b+d-h) < h*0.15:
                cv2.line(canvas, (int(a*scale)+50, int(b*scale)+50),
                         (int(c*scale)+50, int(d*scale)+50), (95,95,95), 4)
                break
    font = cv2.FONT_HERSHEY_SIMPLEX
    factor = min(2.4, size[0] * 0.43 / cv2.getTextSize(mark, font, 1, 2)[0][0], size[1]/180)
    tw, th = cv2.getTextSize(mark, font, factor, 3)[0]
    cv2.putText(canvas, mark, ((size[0]-tw)//2, (size[1]+th)//2), font, factor,
                (0,0,0) if sum(color)>360 else (255,255,255), 3, cv2.LINE_AA)
    return Image.fromarray(canvas)


def retry_package(rgb, box, text, catalog, ocr, prefix):
    # 로고 글꼴에 따라 폭을 바꿔 재판독한다. 사전에서 비슷한 이름을 임의로 골라내지 않는다.
    if len(box) != 4:
        return None
    x, y, w, h = cv2.boundingRect(np.asarray(box, np.int32))
    crop = cv2.cvtColor(rgb[max(0,y):y+h, max(0,x):x+w], cv2.COLOR_RGB2GRAY)
    scales = (0.75,) if prefix else (1.25, 1.5)
    agreed = prefix
    for scale in scales:
        sample = cv2.resize(crop, None, fx=scale, fy=1.0, interpolation=cv2.INTER_LINEAR)
        results = ocr.recognize(sample, reformat=False)
        if len(results) != 1:
            return None
        _, raw, score = results[0]
        found = normalize(raw)
        if score < 0.80 or len(found) != len(text):
            return None
        if prefix:
            return prefix if found == prefix else None
        # 제형까지 보인 품목명만 재판독한다. 숫자나 함량, 추가 문구는 변경하지 않는다.
        if (not re.fullmatch(r"[가-힣]+", found) or not FORM.fullmatch(found)
                or sum(a != b for a, b in zip(found, text)) != 1
                or found not in catalog.labels or (agreed and agreed != found)):
            return None
        agreed = found
    return agreed


def retry_label(rgb, box, text, catalog, ocr):
    # 영문 O와 숫자 0처럼 혼동하기 쉬운 함량은 임의로 치환하지 않고 원본 영역에서 재판독한다.
    first = FORM.match(normalize(text))
    if not first or first[0] not in catalog.labels or len(box) != 4:
        return None
    drug = first[0]
    suffix = normalize(text)[first.end():]
    if not re.fullmatch(r"[0-9OIL.]{1,8}(?:MG|ML|MCG|G|%)", suffix):
        return None
    x, y, w, h = cv2.boundingRect(np.asarray(box, np.int32))
    crop = cv2.cvtColor(rgb[max(0,y):y+h, max(0,x):x+w], cv2.COLOR_RGB2GRAY)
    # 품목명과 숫자·단위만 다시 읽되 원래 판독한 품목명, 단위, 공식 함량이 모두 일치해야 한다.
    allowed = drug + "0123456789.mgMGclCL% "
    results = set()
    for scale in (1.0, 1.5, 0.8):
        sample = cv2.resize(crop, None, fx=scale, fy=1.0, interpolation=cv2.INTER_CUBIC)
        for _, value, score in ocr.recognize(sample, allowlist=allowed, reformat=False):
            found = normalize(value)
            if score < 0.70 or not found.startswith(drug):
                continue
            tail = found[len(drug):]
            if len(tail) != len(suffix) or any(a != b and a not in "OIL" for a,b in zip(suffix, tail)):
                continue
            label = catalog.label(found)
            if label:
                results.add(label)
    return next(iter(results)) if len(results) == 1 else None


def sanitize(data, catalog, ocr):
    if not data or len(data) > MAX_BYTES:
        raise Unreadable()
    with Image.open(io.BytesIO(data)) as source:
        if source.format not in ("PNG","JPEG","WEBP") or source.width * source.height > MAX_PIXELS:
            raise Unreadable()
        image = ImageOps.exif_transpose(source).convert("RGB")
    image.thumbnail((1600,1600))
    rgb = np.asarray(image)
    words = ocr.readtext(cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR), paragraph=False, workers=0,
                         canvas_size=1600, width_ths=1.0)
    labels = []
    prefixes = []
    retries = 0
    for box, text, confidence in words:
        label = catalog.label(text) if confidence >= 0.70 else None
        normalized = normalize(text)
        prefix = catalog.package_prefix(text) if not label and confidence >= 0.70 else None
        if prefix and confidence < 0.85:
            prefix = retry_package(rgb, box, normalized, catalog, ocr, prefix) if retries < 5 else None
            retries += 1
        if not label and confidence >= 0.50 and retries < 5 and FORM.match(normalized):
            retries += 1
            if (FORM.fullmatch(normalized) and re.fullmatch(r"[가-힣]{3,30}", normalized)
                    and normalized not in catalog.labels):
                label = retry_package(rgb, box, normalized, catalog, ocr, None)
            else:
                label = retry_label(rgb, box, text, catalog, ocr)
        if label and label not in labels:
            labels.append(label)
        if prefix and prefix not in prefixes:
            prefixes.append(prefix)
    # 완전한 품목 표시를 우선한다. 불완전한 문자열은 모델에 전달하거나 다른 줄과 합치지 않는다.
    if not labels and prefixes:
        if len(prefixes) > 5:
            raise Unreadable()
        return json.dumps(prefixes, ensure_ascii=False).encode("utf-8")
    if not labels:
        items = appearance_clues(rgb, words, catalog, ocr)
        if items and (len(items) > 1 or items[0].get("ocrVariant") or not items[0]["imprintFront"] or
                      not any(imprint(c, words, catalog) for c in pill_regions(rgb))):
            return json.dumps({"pills": items}, ensure_ascii=False).encode("utf-8")
    clean = render_labels(labels) if labels else pill_image(rgb, words, catalog)
    output = io.BytesIO()
    clean.save(output, "PNG")
    return output.getvalue()


def main():
    if sys.argv[1:] == ["--prepare"]:
        reader(prepare=True)
        return
    # 표준 출력은 재구성한 PNG 또는 로컬 검색 전용 품목명 접두어 목록이다. OCR 원문과 사용자의 파일 정보는 기록하지 않는다.
    stream = sys.stdin.buffer
    catalog = Catalog(json.loads(stream.readline(64 * 1024 * 1024)))
    data = stream.read(MAX_BYTES + 1)
    sys.stdout.buffer.write(sanitize(data, catalog, reader()))


if __name__ == "__main__":
    try:
        main()
    except Unreadable:
        sys.exit(3)
    except Exception:
        # 사진, OCR 결과, 예외 원문은 로그에 남기지 않는다.
        sys.exit(1)
