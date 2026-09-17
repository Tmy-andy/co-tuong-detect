# Tự căn lưới: LSD -> 2 chùm đường -> điểm tụ -> khử phối cảnh -> ứng viên chu kỳ lưới
# -> chấm điểm bằng hoa văn bàn cờ + vị trí quân cờ
import cv2
import numpy as np
import grid

MIN_DISCS = 8


def _segments(gray, min_len_frac=0.035):
    lsd = cv2.createLineSegmentDetector()
    seg = lsd.detect(gray)[0]
    if seg is None:
        return np.zeros((0, 4), np.float32)
    seg = seg.reshape(-1, 4)
    d = np.hypot(seg[:, 2] - seg[:, 0], seg[:, 3] - seg[:, 1])
    return seg[d > min_len_frac * max(gray.shape)]


def _two_families(seg, bins=180):
    # Hai hướng trội trong histogram góc (mod 180), lệch nhau ít nhất 25 độ
    ang = np.degrees(np.arctan2(seg[:, 3] - seg[:, 1], seg[:, 2] - seg[:, 0])) % 180
    w = np.hypot(seg[:, 2] - seg[:, 0], seg[:, 3] - seg[:, 1])
    hist = np.zeros(bins)
    np.add.at(hist, (ang / 180 * bins).astype(int) % bins, w)
    hist = cv2.GaussianBlur(hist.reshape(-1, 1), (0, 0), 3).ravel()
    order = np.argsort(hist)[::-1]
    a1 = int(order[0])
    for a2 in order[1:]:
        if 25 < abs(int(a2) - a1) % bins < bins - 25:
            a2 = int(a2)
            break
    else:
        return None
    centers = np.array([a1, a2]) * 180.0 / bins
    d = np.abs((ang[:, None] - centers[None, :] + 90) % 180 - 90)
    fam = d.argmin(axis=1)
    keep = d.min(axis=1) < 20
    return [seg[keep & (fam == k)] for k in (0, 1)]


def _vanishing_point(seg, iters=12):
    # v tối thiểu hoá tổng w*(l.v)^2, IRLS với trọng số theo độ dài đoạn
    if len(seg) < 2:
        return None
    p1 = np.column_stack([seg[:, 0], seg[:, 1], np.ones(len(seg))])
    p2 = np.column_stack([seg[:, 2], seg[:, 3], np.ones(len(seg))])
    lines = np.cross(p1, p2)
    lines /= np.linalg.norm(lines[:, :2], axis=1, keepdims=True) + 1e-9
    length = np.hypot(seg[:, 2] - seg[:, 0], seg[:, 3] - seg[:, 1])
    w = length.copy()
    v = None
    for _ in range(iters):
        M = (lines * w[:, None]).T @ lines
        v = np.linalg.eigh(M)[1][:, 0]
        r = np.abs(lines @ v) / (np.linalg.norm(v[:2]) + 1e-9)
        w = length / (1.0 + (r / 3.0) ** 2)
    return v


def _rectify(shape, v1, v2, out_size):
    h, w = shape[:2]
    l_inf = np.cross(v1, v2)
    if abs(l_inf[2]) < 1e-12:
        return None
    Hp = np.array([[1, 0, 0], [0, 1, 0], l_inf / l_inf[2]], float)
    dirs = []
    for v in (v1, v2):
        u = Hp @ v
        n = np.hypot(u[0], u[1])
        if n < 1e-12:
            return None
        dirs.append(u[:2] / n)
    if abs(dirs[0][0] * dirs[1][1] - dirs[0][1] * dirs[1][0]) < 0.2:
        return None
    H = np.eye(3)
    H[:2, :2] = np.linalg.inv(np.column_stack(dirs))
    H = H @ Hp
    # Chuẩn hoá: đưa 4 góc ảnh vào khung out_size, không lật gương
    c = cv2.perspectiveTransform(np.float32([[[0, 0]], [[w, 0]], [[w, h]], [[0, h]]]), H).reshape(-1, 2)
    if not np.isfinite(c).all():
        return None
    lo, hi = c.min(axis=0), c.max(axis=0)
    span = float((hi - lo).max())
    if not 1e-6 < span < 1e9:
        return None
    s = out_size / span
    H = np.array([[s, 0, -lo[0] * s], [0, s, -lo[1] * s], [0, 0, 1]], float) @ H
    if np.linalg.det(H[:2, :2]) < 0:
        H = np.array([[-1, 0, out_size], [0, 1, 0], [0, 0, 1]], float) @ H
    return H


def _profiles(rect, mask):
    g = cv2.cvtColor(rect, cv2.COLOR_BGR2GRAY).astype(np.float32)
    gx = np.abs(cv2.Sobel(g, cv2.CV_32F, 1, 0, ksize=3)) * mask
    gy = np.abs(cv2.Sobel(g, cv2.CV_32F, 0, 1, ksize=3)) * mask
    px = cv2.GaussianBlur(gx.sum(axis=0).reshape(-1, 1), (0, 0), 2).ravel()
    py = cv2.GaussianBlur(gy.sum(axis=1).reshape(-1, 1), (0, 0), 2).ravel()
    return px, py


def _series_sum(prof, n, o, s):
    return float(prof[np.clip((o + np.arange(n) * s).astype(int), 0, len(prof) - 1)].sum())


def _candidates(prof, n, s_range, top_k=6, coarse=2.0):
    # Top-K ứng viên (offset, spacing) rời nhau, mỗi cái đã tinh chỉnh cục bộ
    L = len(prof)
    found = []
    for s in np.arange(s_range[0], s_range[1], coarse):
        span = s * (n - 1)
        if span >= L:
            break
        base = np.arange(n) * s
        for o in np.arange(0.0, L - span, coarse):
            found.append((_series_sum(prof, n, o, s), o, s))
    found.sort(reverse=True)
    out = []
    for v, o, s in found:
        if all(abs(o - o2) < 0.5 * s2 and abs(s - s2) < 0.15 * s2 for _, o2, s2 in out) and out:
            continue
        if any(abs(o - o2) < 0.5 * s2 and abs(s - s2) < 0.15 * s2 for _, o2, s2 in out):
            continue
        for step in (1.0, 0.4, 0.15):
            improved = True
            while improved:
                improved = False
                for do, ds in ((step, 0), (-step, 0), (0, step), (0, -step)):
                    o2, s2 = o + do, s + ds
                    if s2 <= 2 or o2 < 0 or o2 + s2 * (n - 1) >= L:
                        continue
                    if _series_sum(prof, n, o2, s2) > _series_sum(prof, n, o, s) + 1e-9:
                        o, s, improved = o2, s2, True
        out.append((v, o, s))
        if len(out) >= top_k:
            break
    return out


def _hough(gray, m, rmin, rmax, param2=26):
    circ = cv2.HoughCircles(gray, cv2.HOUGH_GRADIENT, dp=1, minDist=int(m * 0.045), param1=120, param2=param2,
                            minRadius=int(rmin), maxRadius=int(rmax))
    return np.zeros((0, 3), np.float32) if circ is None else circ[0]


def find_discs(frame):
    # Đĩa quân cờ, dải bán kính rộng. Không lọc theo bán kính ở đây: mỗi ứng viên lưới
    # tự chọn các đĩa có bán kính hợp với bước lưới của nó (xem disc_score).
    gray = cv2.medianBlur(cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY), 5)
    m = min(frame.shape[:2])
    return _hough(gray, m, m * 0.018, m * 0.08)


def disc_score(discs, corners):
    # Đĩa có bán kính hợp bước lưới rơi đúng giao điểm (đã bù lệch tâm hệ thống của quân dày)
    if len(discs) < MIN_DISCS:
        return 0.0
    H = grid.homography(corners)
    pts = np.concatenate([discs[:, :2], np.column_stack([discs[:, 0] + discs[:, 2], discs[:, 1]])])
    m = cv2.perspectiveTransform(pts.reshape(-1, 1, 2).astype(np.float32), H).reshape(-1, 2)
    if not np.isfinite(m).all():
        return 0.0
    p, q = m[: len(discs)], m[len(discs):]
    rad = np.hypot(q[:, 0] - p[:, 0], q[:, 1] - p[:, 1]) / grid.STEP
    f = np.round((p[:, 0] - grid.MARGIN) / grid.STEP)
    r = np.round((p[:, 1] - grid.MARGIN) / grid.STEP)
    rad_ok = (rad > 0.28) & (rad < 0.58)
    keep = (f >= 0) & (f < grid.FILES) & (r >= 0) & (r < grid.RANKS) & rad_ok
    if keep.sum() < MIN_DISCS:
        return 0.0
    dx = (p[:, 0] - (grid.MARGIN + f * grid.STEP))[keep]
    dy = (p[:, 1] - (grid.MARGIN + r * grid.STEP))[keep]
    # bù lệch tâm hệ thống (quân dày nhìn xiên), giới hạn 0.3 ô để không "chữa" được lưới sai
    dx -= np.clip(np.median(dx), -0.3 * grid.STEP, 0.3 * grid.STEP)
    dy -= np.clip(np.median(dy), -0.3 * grid.STEP, 0.3 * grid.STEP)
    align = float(np.clip(1.0 - np.hypot(dx, dy) / (0.35 * grid.STEP), 0, 1).mean())
    return align * float(keep.sum()) / float(rad_ok.sum())     # đĩa hợp lệ rơi ngoài bàn = lưới lệch/thiếu


def _contrast(a, b):
    return float((a - b) / (a + b + 1e-6))


LINES = ([((0, r), (8, r)) for r in range(10)]
         + [((f, 0), (f, 9)) for f in (0, 8)]
         + [((f, 0), (f, 4)) for f in range(1, 8)]
         + [((f, 5), (f, 9)) for f in range(1, 8)])
PALACE = [((3, 0), (5, 2)), ((5, 0), (3, 2)), ((3, 7), (5, 9)), ((5, 7), (3, 9))]
RIVER = [((f, 4), (f, 5)) for f in range(1, 8)]
OUTSIDE = ([((0, r), (8, r)) for r in (-0.5, 9.5)] + [((f, 0), (f, 9)) for f in (-0.5, 8.5)])   # nửa ô ngoài biên
CENTERS = [((f + 0.5, r + 0.5), (f + 0.5, r + 0.5)) for f in range(8) for r in range(9)]


def line_score(frame_edge, corners):
    # Hoa văn thật của bàn cờ: + đường lưới (so với nền tâm ô), + chéo cung, - lòng sông,
    # - vùng ngay ngoài biên bàn (chặn lệch 1 ô). Số hạng phụ tính theo tỉ lệ với mức đường lưới.
    Hinv = np.linalg.inv(grid.homography(corners))
    h, w = frame_edge.shape

    def sample(pairs, n=24, need=0.9):
        pts = np.concatenate([np.linspace(grid.canon_point(*a), grid.canon_point(*b), n) for a, b in pairs])
        p = cv2.perspectiveTransform(pts.reshape(-1, 1, 2).astype(np.float32), Hinv).reshape(-1, 2)
        if not np.isfinite(p).all():
            return None, 0.0
        inside = (p[:, 0] >= 0) & (p[:, 0] < w) & (p[:, 1] >= 0) & (p[:, 1] < h)
        cov = float(inside.mean())
        if cov < need or inside.sum() < n:
            return None, cov
        x = np.clip(p[:, 0], 0, w - 1).astype(int)
        y = np.clip(p[:, 1], 0, h - 1).astype(int)
        return float(np.median(frame_edge[y, x][inside])), cov

    s_line, cov = sample(LINES)
    s_bg, _ = sample(CENTERS, n=2)
    if s_line is None or s_bg is None or s_line <= 1e-6:
        return 0.0, cov
    # cường độ đường lưới (đã chuẩn hoá theo khung hình) nhân độ nổi so với nền tâm ô
    total = min(1.5, s_line) * max(0.0, 1.0 - s_bg / s_line)
    v, _ = sample(PALACE)
    if v is not None:
        total += 0.4 * min(1.0, v / s_line)
    v, _ = sample(RIVER)
    if v is not None:
        total -= 0.6 * min(1.0, v / s_line)
    outs = [sample([ln], need=0.6)[0] for ln in OUTSIDE]
    outs = [o for o in outs if o is not None]
    if outs:
        total -= 0.8 * min(1.0, float(np.mean(outs)) / s_line)
    return total, cov


def edge_map(frame):
    g = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    e = cv2.magnitude(cv2.Sobel(g, cv2.CV_32F, 1, 0, ksize=3), cv2.Sobel(g, cv2.CV_32F, 0, 1, ksize=3))
    e = cv2.GaussianBlur(e, (0, 0), 2.0)
    return e / (np.percentile(e, 90) + 1e-6)


def _cell_aspect(corners):
    # Tỉ lệ cạnh ô (cao/rộng) đo trên ảnh gốc; bàn cờ thật gần vuông
    c = np.float32(corners)
    wid = (np.hypot(*(c[1] - c[0])) + np.hypot(*(c[2] - c[3]))) / 2 / (grid.FILES - 1)
    hei = (np.hypot(*(c[3] - c[0])) + np.hypot(*(c[2] - c[1]))) / 2 / (grid.RANKS - 1)
    return float(hei / (wid + 1e-9))


def score(frame, corners, discs=None, edge=None):
    if not 0.65 < _cell_aspect(corners) < 1.55:
        return -1e9, 0.0
    edge = edge_map(frame) if edge is None else edge
    discs = find_discs(frame) if discs is None else discs
    ls, cov = line_score(edge, corners)
    return 2.0 * disc_score(discs, corners) + ls, cov


def _lattice_candidates(x, r_med, top_k=3):
    # Chu kỳ lưới từ vị trí quân: với mỗi bước s, pha tối ưu là arg của tổng exp(2*pi*i*x/s).
    # Bán kính quân cho khoảng bước hợp lý (quân chiếm ~0.4 ô).
    if len(x) < MIN_DISCS:
        return []
    out = []
    for s in np.arange(2.0 * r_med, 3.0 * r_med, 0.01 * r_med):
        z = np.exp(2j * np.pi * x / s).sum()
        out.append((abs(z) / len(x), s, (np.angle(z) / (2 * np.pi) * s) % s))
    out.sort(reverse=True)
    picked = []
    for v, s, ph in out:
        if any(abs(s - s2) < 0.08 * s2 for _, s2, _ in picked):
            continue
        picked.append((v, s, ph))
        if len(picked) >= top_k:
            break
    return picked


def _windows(x, s, ph, n_lines, top_k=3):
    # Cửa sổ n_lines vạch liên tiếp phủ được nhiều quân nhất (bền với đĩa nhiễu ngoài bàn)
    idx = np.round((x - ph) / s).astype(int)
    lo, hi = idx.min(), idx.max()
    scored = []
    for start in range(lo - n_lines + 1, hi + 1):
        scored.append((int(np.sum((idx >= start) & (idx < start + n_lines))), start))
    scored.sort(reverse=True)
    return [ph + start * s for _, start in scored[:top_k]]


def _from_discs(frame, discs, Hr, out_size, edge):
    # Ứng viên lưới suy từ vị trí + bán kính quân trong ảnh đã khử phối cảnh
    if len(discs) < MIN_DISCS:
        return []
    pts = np.concatenate([discs[:, :2], np.column_stack([discs[:, 0] + discs[:, 2], discs[:, 1]])])
    m = cv2.perspectiveTransform(pts.reshape(-1, 1, 2).astype(np.float32), Hr).reshape(-1, 2)
    if not np.isfinite(m).all():
        return []
    p, q = m[: len(discs)], m[len(discs):]
    r = np.hypot(q[:, 0] - p[:, 0], q[:, 1] - p[:, 1])
    keep = (p[:, 0] > 0) & (p[:, 0] < out_size) & (p[:, 1] > 0) & (p[:, 1] < out_size)
    p, r = p[keep], r[keep]
    if len(p) < MIN_DISCS:
        return []
    r_med = float(np.median(r))
    cx = _lattice_candidates(p[:, 0], r_med)
    cy = _lattice_candidates(p[:, 1], r_med)
    Hr_inv = np.linalg.inv(Hr)
    out = []
    for _, sx, phx in cx:
        for _, sy, phy in cy:
            for n_x, n_y in ((9, 10), (10, 9)):
                # không lọc tỉ lệ ở đây: khử phối cảnh bằng điểm tụ không bảo toàn tỉ lệ hai trục
                for ox in _windows(p[:, 0], sx, phx, n_x):
                    for oy in _windows(p[:, 1], sy, phy, n_y):
                        quad = np.float32([[ox, oy], [ox + sx * (n_x - 1), oy],
                                           [ox + sx * (n_x - 1), oy + sy * (n_y - 1)], [ox, oy + sy * (n_y - 1)]])
                        quad = cv2.perspectiveTransform(quad.reshape(-1, 1, 2), Hr_inv).reshape(-1, 2)
                        rots = ((0, 1, 2, 3),) if n_x == 9 else ((1, 2, 3, 0),)
                        for rot in rots:
                            out.append(quad[list(rot)])
    return out


def detect(frame, out_size=1200, verbose=False, fast=False, max_dim=900):
    # Trả về (corners, score, coverage) hoặc None. fast: bỏ refine (dùng khi quét nhiều frame).
    # Ảnh lớn được thu nhỏ để dò rồi nhân toạ độ trở lại.
    scale = min(1.0, max_dim / max(frame.shape[:2]))
    if scale < 1.0:
        small = cv2.resize(frame, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
        r = detect(small, out_size, verbose, fast, max_dim=10 ** 9)
        if r is None:
            return None
        cor = (np.float32(r[0]) / scale)
        if not fast:
            cor, sc = refine(frame, cor)
            return cor.tolist(), sc, score(frame, cor)[1]
        return cor.tolist(), r[1], r[2]
    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    seg = _segments(gray)
    if len(seg) < 20:
        return None
    fams = _two_families(seg)
    if fams is None or min(len(f) for f in fams) < 4:
        return None
    vps = [_vanishing_point(f) for f in fams]
    if any(v is None for v in vps):
        return None
    Hr = _rectify(frame.shape, vps[0], vps[1], out_size)
    if Hr is None:
        return None
    rect = cv2.warpPerspective(frame, Hr, (out_size, out_size))
    mask = (cv2.warpPerspective(np.full(gray.shape, 255, np.uint8), Hr, (out_size, out_size)) > 0).astype(np.float32)
    px, py = _profiles(rect, mask)
    Hr_inv = np.linalg.inv(Hr)
    edge, discs = edge_map(frame), find_discs(frame)
    s_range = (out_size * 0.02, out_size * 0.14)

    cands = list(_from_discs(frame, discs, Hr, out_size, edge))       # ưu tiên: suy từ vị trí quân
    for n_x, n_y in ((9, 10), (10, 9)):                               # dự phòng: suy từ chu kỳ biên ảnh
        for _, ox, sx in _candidates(px, n_x, s_range):
            for _, oy, sy in _candidates(py, n_y, s_range):
                if not 0.7 < (sy / sx if n_x == 9 else sx / sy) < 1.4:
                    continue
                quad = np.float32([[ox, oy], [ox + sx * (n_x - 1), oy],
                                   [ox + sx * (n_x - 1), oy + sy * (n_y - 1)], [ox, oy + sy * (n_y - 1)]])
                quad = cv2.perspectiveTransform(quad.reshape(-1, 1, 2), Hr_inv).reshape(-1, 2)
                cands.append(quad[[0, 1, 2, 3]] if n_x == 9 else quad[[1, 2, 3, 0]])

    best = None
    for cand in cands:
        sc, cov = score(frame, cand, discs, edge)
        if best is None or sc > best[1]:
            best = (np.float32(cand), sc, cov)
            if verbose:
                print(f"  score={sc:.2f} cov={cov:.2f} corners={np.float32(cand).round(0).tolist()}")
    if best is None:
        return None
    if fast:
        return best[0].tolist(), best[1], best[2]
    cor, sc = refine(frame, best[0], discs, edge)
    return cor.tolist(), sc, score(frame, cor, discs, edge)[1]


def refine(frame, corners, discs=None, edge=None, steps=(32, 16, 8, 4, 2)):
    # Coordinate descent trên 8 toạ độ góc, mục tiêu = score() đầy đủ (đĩa + hoa văn)
    edge = edge_map(frame) if edge is None else edge
    discs = find_discs(frame) if discs is None else discs
    c = np.float32(corners).copy()
    best = score(frame, c, discs, edge)[0]
    for step in steps:
        improved = True
        while improved:
            improved = False
            for i in range(4):
                for d in range(2):
                    for sgn in (-1, 1):
                        t = c.copy()
                        t[i, d] += sgn * step
                        v = score(frame, t, discs, edge)[0]
                        if v > best + 1e-6:
                            best, c, improved = v, t, True
    return c, best


def detect_video(video, max_sec=40.0, n_frames=6, verbose=False):
    # Thử vài frame rải trong max_sec giây đầu, lấy kết quả điểm cao nhất; trả về (frame_idx, corners, score, cov)
    import frames as _frames
    info = _frames.video_info(video)
    dur = min(max_sec, info["frames"] / info["fps"])
    best = None
    for k in range(n_frames):
        idx = int((k + 0.5) / n_frames * dur * info["fps"])
        fr = _frames.read_frame(video, idx)
        if fr is None or fr.mean() < 20:
            continue
        r = detect(fr)
        if verbose:
            print(f"  frame {idx}: " + ("none" if r is None else f"score={r[1]:.2f} cov={r[2]:.2f}"))
        if r is not None and (best is None or r[1] > best[2]):
            best = (idx, r[0], r[1], r[2])
    return best
