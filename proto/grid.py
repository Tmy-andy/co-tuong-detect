# Hình học bàn cờ: homography từ 4 góc lưới, warp về ảnh chuẩn, crop ô
import json
import cv2
import numpy as np

FILES, RANKS = 9, 10
STEP = 100          # bước lưới trong ảnh chuẩn (px)
MARGIN = 100        # lề quanh lưới
CANON_W = (FILES - 1) * STEP + 2 * MARGIN
CANON_H = (RANKS - 1) * STEP + 2 * MARGIN


def canon_point(f, r):
    return (MARGIN + f * STEP, MARGIN + r * STEP)


def canon_corners():
    return np.float32([canon_point(0, 0), canon_point(FILES - 1, 0),
                       canon_point(FILES - 1, RANKS - 1), canon_point(0, RANKS - 1)])


def homography(corners):
    # corners: 4 điểm TL, TR, BR, BL của lưới (giao điểm ngoài cùng) trong ảnh gốc
    src = np.float32(corners)
    return cv2.getPerspectiveTransform(src, canon_corners())


def warp(frame, H):
    return cv2.warpPerspective(frame, H, (CANON_W, CANON_H))


def cell_crop(canon, f, r, size=90):
    x, y = canon_point(f, r)
    h = size // 2
    return canon[y - h:y + h, x - h:x + h]


def all_cells(canon, size=90):
    # Trả về mảng (RANKS, FILES, size, size, 3)
    out = np.empty((RANKS, FILES, size, size, 3), dtype=canon.dtype)
    for r in range(RANKS):
        for f in range(FILES):
            out[r, f] = cell_crop(canon, f, r, size)
    return out


def project_grid(H):
    # Toạ độ 90 giao điểm trong ảnh gốc, shape (RANKS, FILES, 2)
    Hinv = np.linalg.inv(H)
    pts = np.float32([[canon_point(f, r) for f in range(FILES)] for r in range(RANKS)])
    return cv2.perspectiveTransform(pts.reshape(-1, 1, 2), Hinv).reshape(RANKS, FILES, 2)


def draw_grid(frame, corners, color=(0, 255, 0)):
    img = frame.copy()
    pts = project_grid(homography(corners))
    for r in range(RANKS):
        for f in range(FILES):
            p = tuple(int(v) for v in pts[r, f])
            if f + 1 < FILES:
                cv2.line(img, p, tuple(int(v) for v in pts[r, f + 1]), color, 1)
            if r + 1 < RANKS:
                cv2.line(img, p, tuple(int(v) for v in pts[r + 1, f]), color, 1)
            cv2.circle(img, p, 3, (0, 0, 255), -1)
    for i, c in enumerate(corners):
        cv2.circle(img, tuple(int(v) for v in c), 6, (255, 0, 0), 2)
    return img


def _line_score(edge, corners):
    # Điểm khớp = trung bình biên độ cạnh dọc theo các đường lưới
    pts = project_grid(homography(corners))
    samples = []
    h, w = edge.shape
    for r in range(RANKS):
        for f in range(FILES):
            if f + 1 < FILES:
                samples.append(np.linspace(pts[r, f], pts[r, f + 1], 20))
            if r + 1 < RANKS:
                samples.append(np.linspace(pts[r, f], pts[r + 1, f], 20))
    s = np.concatenate(samples)
    x = np.clip(s[:, 0], 0, w - 1).astype(int)
    y = np.clip(s[:, 1], 0, h - 1).astype(int)
    inside = (s[:, 0] >= 0) & (s[:, 0] < w) & (s[:, 1] >= 0) & (s[:, 1] < h)
    return float(edge[y, x][inside].mean()) if inside.any() else 0.0


def snap(frame, corners, steps=(8, 4, 2, 1)):
    # Tinh chỉnh 4 góc bằng coordinate descent trên bản đồ cạnh làm mờ
    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    gx = cv2.Sobel(gray, cv2.CV_32F, 1, 0, ksize=3)
    gy = cv2.Sobel(gray, cv2.CV_32F, 0, 1, ksize=3)
    edge = cv2.GaussianBlur(cv2.magnitude(gx, gy), (0, 0), 2.0)
    c = np.float32(corners).copy()
    best = _line_score(edge, c)
    for step in steps:
        improved = True
        while improved:
            improved = False
            for i in range(4):
                for d in range(2):
                    for sgn in (-1, 1):
                        trial = c.copy()
                        trial[i, d] += sgn * step
                        s = _line_score(edge, trial)
                        if s > best + 1e-6:
                            best, c, improved = s, trial, True
    return c.tolist(), best


def save_calib(path, video, frame_idx, corners, extra=None):
    data = dict(video=video, frame=frame_idx, corners=[[float(x), float(y)] for x, y in corners])
    if extra:
        data.update(extra)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(data, fh, indent=2)


def load_calib(path):
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)
