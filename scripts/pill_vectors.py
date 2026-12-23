"""식약처 공개 낱알 사진의 방향 정규화 특징 벡터. 사용자 사진은 메모리에서만 처리한다."""
import base64
import shutil
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import http.client
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import threading
import time

import cv2
import numpy as np
from PIL import Image

CACHE = Path(__file__).resolve().parents[1] / ".venv-photo" / "pill-index-v1"
PATH = "/pbp/cmn/itemImageDownload/"
SIZE = 16
LENGTH = 1 + 6 + SIZE * SIZE


def pill_regions(rgb, threshold=40):
    """얇은 눈금과 테두리를 제거하고 사진 크기에 관계없이 낱알 후보를 각각 찾는다."""
    height, width = rgb.shape[:2]
    # 바깥 한 줄이 캡처 테두리일 수 있어 가장자리 띠 전체의 중앙값으로 배경색을 추정한다.
    band = max(1, min(height, width) // 20)
    border = np.vstack([side.reshape(-1, 3) for side in
                        (rgb[:band], rgb[-band:], rgb[:, :band], rgb[:, -band:])])
    background = np.median(border, axis=0).astype(np.int16)
    distance = np.max(np.abs(rgb.astype(np.int16) - background), axis=2)
    mask = (distance > threshold).astype(np.uint8) * 255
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
    if not regions and threshold == 40:
        return pill_regions(rgb, 25)
    return sorted(regions, key=lambda c: cv2.boundingRect(c)[:2])


def descriptor(rgb, contour):
    # 긴 축을 가로로 맞춘다. 눈금, 그림자와 흰 테두리는 벡터에서 제외한다.
    (cx, cy), (w, h), angle = cv2.minAreaRect(contour)
    if w < h:
        w, h, angle = h, w, angle + 90
    transform = cv2.getRotationMatrix2D((cx, cy), angle, 1)
    transform[:, 2] += (w / 2 - cx, h / 2 - cy)
    transform[0] *= 96 / w
    transform[1] *= 96 / h
    crop = cv2.warpAffine(rgb, transform, (96, 96))
    mask = np.zeros((96, 96), np.uint8)
    cv2.drawContours(mask, [cv2.transform(contour, transform)], -1, 1, -1)
    inside = cv2.erode(mask, np.ones((9, 9), np.uint8), borderValue=0).astype(bool)
    lab = cv2.cvtColor(crop, cv2.COLOR_RGB2LAB)
    colors = [np.median(lab[:, a:b][inside[:, a:b]], axis=0) for a, b in ((0, 48), (48, 96))]
    # 음각과 양각은 밝기 부호가 달라질 수 있으므로 국소 대비의 크기를 사용한다.
    light = lab[:, :, 0].astype(np.float32)
    light[~inside] = np.median(light[inside])
    detail = np.abs(light - cv2.GaussianBlur(light, (0, 0), 3))
    detail[~inside] = 0
    detail = cv2.resize(detail, (SIZE, SIZE), interpolation=cv2.INTER_AREA)
    detail /= max(float(np.linalg.norm(detail)), 1.)
    return np.concatenate(([h / w], *colors, detail.ravel())).astype("<f4")


def vector(rgb, contour):
    return base64.b64encode(descriptor(rgb, contour).tobytes()).decode("ascii")


def similarities(query, vectors):
    # 한 낱알에 대해 후보 전체를 행렬로 대조한 뒤, 품목별로 더 비슷한 면을 택한다.
    aspect = np.exp(-6 * np.abs(query[0] - vectors[:, 0]))
    sample = query[1:7].reshape(2, 3)
    colors = vectors[:, 1:7].reshape(-1, 2, 3)
    distance = np.minimum.reduce([np.linalg.norm((colors - side) * [.35, 1, 1], axis=(1, 2))
                                  for side in (sample, sample[::-1])])
    patch = query[7:].reshape(SIZE, SIZE)
    angles = range(4) if query[0] > .85 else (0, 2)
    turns = np.stack([np.rot90(patch, n).ravel() for n in angles])
    texture = (vectors[:, 7:] @ turns.T).max(axis=1)
    return np.clip(.20 * aspect + .35 * np.exp(-distance / 35) + .45 * texture, 0, 1)


def low_contrast_regions(rgb):
    # 식약처 단색 배경에서 청색 정제와 눈금이 이어지는 경우를 위한 보조 분리기.
    height, width = rgb.shape[:2]
    smoothed = cv2.GaussianBlur(rgb, (5, 5), 0)
    # 위쪽 테두리가 다른 색인 촬영판도 있어 화면 전체에서 대표 배경을 잡는다.
    bg = np.median(smoothed[::8, ::8], axis=(0, 1))
    distance = np.linalg.norm(smoothed.astype(np.float32) - bg, axis=2)
    for threshold in (22, 16, 10, 7, 5):
        mask = (distance > threshold).astype(np.uint8)
        for op, size in ((cv2.MORPH_OPEN, 7), (cv2.MORPH_CLOSE, 15)):
            mask = cv2.morphologyEx(mask, op, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (size, size)))
        regions = []
        for c in cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)[0]:
            x, y, w, h = cv2.boundingRect(c)
            area = cv2.contourArea(c)
            if (not 0 < x < width - w or not 0 < y < height - h or min(w, h) < 32
                    or area < .005 * mask.size or area > .45 * mask.size
                    or max(w, h) > 10 * min(w, h) or area < .5 * cv2.contourArea(cv2.convexHull(c))):
                continue
            regions.append(c if max(w,h) > 4 * min(w,h) else cv2.convexHull(c))
        if 1 <= len(regions) <= 3:
            return regions
    return []


def official_vectors(data):
    with Image.open(io.BytesIO(data)) as image:
        if image.format not in ("JPEG", "PNG", "WEBP") or image.width * image.height > 16_000_000:
            raise ValueError("지원하지 않는 식약처 사진")
        image.thumbnail((1600, 1600))
        rgb = np.asarray(image.convert("RGB"))
    # 사용자 사진과 같은 외곽 추출 규칙을 사용한다.
    regions = pill_regions(rgb)
    if not regions:
        # 오래된 식별 사진의 눈금과 옅은 그림자를 제거한 후 작은 낱알도 재검토한다.
        bg = np.median(rgb[:10], axis=(0, 1))
        for threshold in (30, 18, 55):
            diff = np.max(np.abs(rgb.astype(np.int16) - bg), axis=2)
            mask = cv2.morphologyEx((diff > threshold).astype(np.uint8), cv2.MORPH_OPEN,
                                    cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (9, 9)))
            for c in cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)[0]:
                x, y, w, h = cv2.boundingRect(c)
                area = cv2.contourArea(c)
                if (x > 0 and y > 0 and x+w < rgb.shape[1] and y+h < rgb.shape[0]
                        and min(w,h) >= 36 and area > .004 * mask.size
                        and area > .80 * cv2.contourArea(cv2.convexHull(c))):
                    regions.append(c)
            if regions:
                break
    # 다층정은 앞뒤 외에 두께를 보여주는 측면이 함께 등록되기도 한다.
    if not 1 <= len(regions) <= 3:
        regions = low_contrast_regions(rgb)
    if not 1 <= len(regions) <= 3:
        raise ValueError("공식 사진의 양면 분리 실패")
    data = np.stack([descriptor(rgb, c) for c in regions])
    if not np.isfinite(data).all():
        raise ValueError("유효하지 않은 공식 사진 벡터")
    return data


_local = threading.local()


def fetch(key):
    # 식약처 공개 키만 요청하고 리다이렉트는 따르지 않는다. 일괄 준비 중에는 연결을 재사용한다.
    if not re.fullmatch(r"[a-zA-Z0-9_-]{1,160}", key):
        raise ValueError("잘못된 이미지 키")
    if not hasattr(_local, "connection"):
        _local.connection = http.client.HTTPSConnection("nedrug.mfds.go.kr", timeout=5)
    connection = _local.connection
    try:
        connection.request("GET", PATH + key)
        response = connection.getresponse()
        if response.status in (429, 503):
            time.sleep(30)
        if response.status != 200:
            raise ValueError(f"HTTP {response.status}")
        data = response.read(4_194_305)
        if len(data) > 4_194_304:
            raise ValueError("사진 크기 초과")
        return data
    except Exception:
        connection.close()
        del _local.connection
        raise


def cache_file(key):
    # 대소문자를 구별하지 않는 파일 시스템에서도 공식 이미지 키의 동일성을 보존한다.
    encoded = key.encode("ascii").hex()
    if len(encoded) > 200:
        return CACHE / encoded[:160] / (encoded[160:] + ".vector.npy")
    return CACHE / (encoded + ".vector.npy")


def lookup(key):
    if not re.fullmatch(r"[a-zA-Z0-9_-]{1,160}", key):
        return None
    path = cache_file(key)
    try:
        if path.exists():
            cached = np.load(path, allow_pickle=False)
            if cached.shape in ((1, LENGTH), (2, LENGTH), (3, LENGTH)) and np.isfinite(cached).all():
                return cached
        vectors = official_vectors(fetch(key))
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as out:
            np.save(out, vectors, allow_pickle=False)
        os.replace(out.name, path)
        return vectors
    except (OSError, ValueError, http.client.HTTPException, cv2.error, EOFError) as error:
        if getattr(_local, "batch", False):
            reason = type(error).__name__ if not isinstance(error, ValueError) else str(error)[:60]
            _errors[reason] += 1
        return None


def compare(requests):
    keys = set(key for request in requests for key in request["keys"])
    path = CACHE / "catalog.npz"
    names, matrices = [], []
    if path.is_file():
        with np.load(path, allow_pickle=False) as catalog:
            names = catalog["keys"].tolist()
            matrices.append(catalog["vectors"])
    missing = keys.difference(names)
    # 대규모 요청은 준비한 색인으로만 계산한다. 소수 누락분은 전체를 보충할 수 있을 때만 받는다.
    if 0 < len(missing) <= 10:
        with ThreadPoolExecutor(max_workers=3) as pool:
            for key, data in zip(missing, pool.map(lookup, missing)):
                if data is not None:
                    names.extend([key] * len(data))
                    matrices.append(data)
    if not matrices:
        return {}
    vectors = np.concatenate(matrices)
    result = {}
    for request in requests:
        query = np.frombuffer(base64.b64decode(request["vector"], validate=True), dtype="<f4")
        if query.size != LENGTH or not np.isfinite(query).all():
            continue
        eligible = set(request["keys"])
        indices = [i for i, key in enumerate(names) if key in eligible]
        if not indices:
            continue
        scores = {}
        for i, score in zip(indices, similarities(query, vectors[indices])):
            key = names[i]
            scores[key] = max(scores.get(key, 0.), float(score))
        if len(eligible) > 10:
            if len(scores) < .90 * len(eligible):
                continue
            best = sorted(scores, key=scores.get, reverse=True)
            # 경계의 모든 사진이 사실상 같다면 순번으로 선택하지 않는다.
            if len(best) > 10 and scores[best[0]] - scores[best[10]] < .01:
                continue
            scores = {key: scores[key] for key in best[:10]}
        result[request["position"]] = scores
    return result


_errors = Counter()


def prepare_one(key):
    _local.batch = True
    return lookup(key)


def prepare(keys):
    # 한 번에 500개씩 진행 상황을 기록한다. 기존 벡터는 캐시에서 불러온다.
    keys = list(dict.fromkeys(keys))
    ready = 0
    CACHE.mkdir(parents=True, exist_ok=True)
    # 기존 캐시 중 대소문자가 충돌할 수 없는 항목만 재사용한다.
    folded = Counter(k.lower() for k in keys)
    for k in keys:
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,160}", k):
            continue
        old = CACHE / (k + ".npy")
        if folded[k.lower()] == 1 and old.exists() and not cache_file(k).exists():
            cache_file(k).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(old, cache_file(k))
    with ThreadPoolExecutor(max_workers=4) as pool:
        for i in range(0, len(keys), 500):
            batch = keys[i:i+500]
            count = sum(v is not None for v in pool.map(prepare_one, batch))
            ready += count
            if _errors:
                print(_errors.most_common(5), flush=True)
            if count == 0 and len(batch) >= 100:
                print("일괄 수집 중 단일 배치 전체 실패. 기존 벡터를 유지합니다.", flush=True)
                break
            print(f"공식 사진 벡터 {ready}/{i+len(batch)} (전체 {len(keys)})", flush=True)
    pack(keys)


def pack(keys):
    names, vectors = [], []
    for key in keys:
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,160}", key):
            continue
        path = cache_file(key)
        if not path.is_file():
            continue
        data = np.load(path, allow_pickle=False)
        names.extend([key] * len(data))
        vectors.extend(data)
    if not names:
        raise ValueError("사용 가능한 벡터가 없습니다")
    with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as out:
        np.savez(out, keys=np.array(names), vectors=np.stack(vectors))
    os.replace(out.name, CACHE / "catalog.npz")
    print(f"색인 품목 {len(set(names))}, 낱알 면 {len(names)}", flush=True)


if __name__ == "__main__":
    cv2.setNumThreads(1)
    if sys.argv[1:] in (["--prepare"], ["--pack"]):
        # 표준 입력에 한 줄당 공식 사진 URL 하나. 중단 후 재실행해도 완료한 벡터를 재사용한다.
        prefix = "https://nedrug.mfds.go.kr" + PATH
        keys = [line.strip().removeprefix(prefix) for line in sys.stdin]
        (prepare if sys.argv[1] == "--prepare" else pack)(keys)
    else:
        json.dump(compare(json.load(sys.stdin)), sys.stdout, allow_nan=False)
