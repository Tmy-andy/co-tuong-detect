# Classifier giai đoạn 0: Hough tìm đĩa quân -> màu theo tỉ lệ đỏ/đen -> loại quân bằng kNN vùng chữ (template từ frame khởi đầu)
import cv2
import numpy as np
import board, grid

FEAT = 28
CHAR_SIDE = int(0.6 * grid.STEP)    # cạnh vùng chữ (px ảnh chuẩn)
R_TOL = 5                          # bó bán kính Hough quanh bán kính tham chiếu
ASSIGN_DIST = 0.5 * grid.STEP


def detect_pieces(canon, rmin=None, rmax=None, param2=25):
    # Hough tìm đĩa quân; rmin/rmax None = dải rộng (chỉ dùng cho frame mẫu)
    gray = cv2.medianBlur(cv2.cvtColor(canon, cv2.COLOR_BGR2GRAY), 5)
    rmin = int(grid.STEP * 0.32) if rmin is None else int(rmin)
    rmax = int(grid.STEP * 0.5) if rmax is None else int(rmax)
    circ = cv2.HoughCircles(gray, cv2.HOUGH_GRADIENT, dp=1, minDist=int(grid.STEP * 0.7), param1=120, param2=param2,
                            minRadius=rmin, maxRadius=rmax)
    return [] if circ is None else [tuple(map(float, c)) for c in circ[0]]


def assign_to_cells(circles, offset=(0.0, 0.0)):
    # Trả về dict (f, r) -> (x, y, rad); offset = độ lệch tâm đĩa so với giao điểm (quân dày nhìn xiên)
    cells = {}
    for x, y, rad in circles:
        gx, gy = x - offset[0], y - offset[1]
        f = int(round((gx - grid.MARGIN) / grid.STEP))
        r = int(round((gy - grid.MARGIN) / grid.STEP))
        if not (0 <= f < grid.FILES and 0 <= r < grid.RANKS):
            continue
        cx, cy = grid.canon_point(f, r)
        d = ((gx - cx) ** 2 + (gy - cy) ** 2) ** 0.5
        if d < ASSIGN_DIST and (cells.get((f, r)) is None or d < cells[(f, r)][3]):
            cells[(f, r)] = (x, y, rad, d)
    return {k: v[:3] for k, v in cells.items()}


def estimate_offset(circles):
    # Median độ lệch (dx, dy) của tâm đĩa so với giao điểm gần nhất
    if not circles:
        return (0.0, 0.0)
    dx, dy = [], []
    for x, y, _ in circles:
        f = round((x - grid.MARGIN) / grid.STEP)
        r = round((y - grid.MARGIN) / grid.STEP)
        cx, cy = grid.canon_point(min(max(f, 0), grid.FILES - 1), min(max(r, 0), grid.RANKS - 1))
        dx.append(x - cx)
        dy.append(y - cy)
    return (float(np.median(dx)), float(np.median(dy)))


def cell_stats(canon, f, r):
    # (màu median Lab, std xám) của vùng CHAR_SIDE quanh giao điểm
    x, y = grid.canon_point(f, r)
    h = CHAR_SIDE // 2
    crop = canon[y - h:y + h, x - h:x + h]
    lab = cv2.cvtColor(crop, cv2.COLOR_BGR2LAB).reshape(-1, 3)
    gray = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY)
    return np.median(lab, axis=0), float(gray.std())


def char_crop(canon, x, y):
    h = CHAR_SIDE // 2
    x, y = int(round(x)), int(round(y))
    crop = canon[max(0, y - h):y + h, max(0, x - h):x + h]
    return cv2.resize(crop, (48, 48), interpolation=cv2.INTER_AREA) if crop.size else np.zeros((48, 48, 3), np.uint8)


def color_of(crop):
    # Chữ sáng hơn đĩa (đĩa màu/tối, chữ trắng) -> quyết định theo màu đĩa;
    # chữ tối/màu trên đĩa sáng -> quyết định theo màu mực.
    hsv = cv2.cvtColor(crop, cv2.COLOR_BGR2HSV).reshape(-1, 3).astype(np.int32)
    disc = np.median(hsv, axis=0)
    lab = cv2.cvtColor(crop, cv2.COLOR_BGR2LAB).reshape(-1, 3).astype(np.int32)
    ink = hsv[np.linalg.norm(lab - np.median(lab, axis=0), axis=1) > 40]
    if len(ink) < 20:
        return board.RED if disc[1] > 140 and (disc[0] < 15 or disc[0] > 150) else board.BLACK
    h, s, v = np.median(ink, axis=0)
    if v > disc[2] + 40:
        return board.RED if disc[1] > 100 and (disc[0] < 15 or disc[0] > 150) else board.BLACK
    red_hue = h < 20 or h > 150
    return board.RED if (v >= 140 and s >= 60) or (red_hue and s >= 100 and v >= 90) else board.BLACK


def color_features(crop):
    # [cos h, sin h, s, v của mực; s, v của đĩa; chênh sáng mực-đĩa] — đầu vào cho mô hình màu theo video
    hsv = cv2.cvtColor(crop, cv2.COLOR_BGR2HSV).reshape(-1, 3).astype(np.float32)
    disc = np.median(hsv, axis=0)
    lab = cv2.cvtColor(crop, cv2.COLOR_BGR2LAB).reshape(-1, 3).astype(np.float32)
    ink_px = hsv[np.linalg.norm(lab - np.median(lab, axis=0), axis=1) > 40]
    ink = np.median(ink_px, axis=0) if len(ink_px) >= 20 else disc
    ang = ink[0] / 180.0 * 2 * np.pi
    return np.float32([np.cos(ang) * 100, np.sin(ang) * 100, ink[1], ink[2], disc[1], disc[2], ink[2] - disc[2]])


class ColorModel:
    # Centroid đỏ/đen học từ frame mẫu của video; phân loại theo khoảng cách chuẩn hoá
    def __init__(self, red_feats, black_feats):
        self.red = np.mean(red_feats, axis=0)
        self.black = np.mean(black_feats, axis=0)
        pooled = np.concatenate([red_feats - self.red, black_feats - self.black])
        self.scale = pooled.std(axis=0) + 8.0
        self.ok = len(red_feats) >= 3 and len(black_feats) >= 3

    def __call__(self, crop):
        x = color_features(crop)
        dr = np.linalg.norm((x - self.red) / self.scale)
        db = np.linalg.norm((x - self.black) / self.scale)
        return board.RED if dr < db else board.BLACK


def feature(crop):
    g = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY)
    g = cv2.GaussianBlur(g, (0, 0), 0.8)
    g = cv2.resize(g, (FEAT, FEAT), interpolation=cv2.INTER_AREA).astype(np.float32)
    g -= g.mean()
    n = np.linalg.norm(g)
    return (g / n if n > 0 else g).ravel()


def _augment(crop, rotations, shifts):
    h, w = crop.shape[:2]
    out = []
    for ang in rotations:
        M = cv2.getRotationMatrix2D((w / 2, h / 2), ang, 1.0)
        for dx, dy in shifts:
            M2 = M.copy()
            M2[:, 2] += (dx, dy)
            out.append(cv2.warpAffine(crop, M2, (w, h), borderMode=cv2.BORDER_REPLICATE))
    return out


def _redness(crop):
    hsv = cv2.cvtColor(crop, cv2.COLOR_BGR2HSV).reshape(-1, 3).astype(np.int32)
    h, s_, v = hsv[:, 0], hsv[:, 1], hsv[:, 2]
    return float((((h < 20) | (h > 150)) & (s_ > 90) & (v > 70)).mean() - (v < 70).mean())


def detect_red_at_bottom(canon):
    # Bên đỏ: biểu quyết heuristic màu trên các quân của mỗi nửa bàn; hoà thì so độ đỏ trung bình
    pieces = assign_to_cells(detect_pieces(canon))
    top = [(f, r) for (f, r) in pieces if r <= 4]
    bot = [(f, r) for (f, r) in pieces if r >= 5]
    if not top or not bot:
        return True
    crops = {k: char_crop(canon, pieces[k][0], pieces[k][1]) for k in pieces}
    vt = np.mean([color_of(crops[k]) == board.RED for k in top])
    vb = np.mean([color_of(crops[k]) == board.RED for k in bot])
    if abs(vb - vt) > 0.15:
        return bool(vb > vt)
    return bool(np.mean([_redness(crops[k]) for k in bot]) > np.mean([_redness(crops[k]) for k in top]))


class TemplateClassifier:
    def __init__(self, canon, red_at_bottom, ref_view_state=None, rotations=range(0, 360, 10), shifts=None, extra=()):
        # Template từ frame mẫu; nhãn = ref_view_state (toạ độ nhìn) hoặc thế khởi đầu
        init = ref_view_state
        if init is None:
            init = board.initial_state()
            if not red_at_bottom:
                init = board.rotate180(init)
        wide_circles = detect_pieces(canon)
        self.radius = float(np.median([c[2] for c in wide_circles])) if wide_circles else grid.STEP * 0.4
        self.rmin, self.rmax = self.radius - R_TOL, self.radius + R_TOL
        self.offset = estimate_offset(detect_pieces(canon, self.rmin, self.rmax))
        pieces = self.detect(canon)
        self.n_ref = len(pieces)
        self.missing = [(f, r) for r in range(board.RANKS) for f in range(board.FILES) if init[r][f] and (f, r) not in pieces]
        feats, labels = {board.RED: [], board.BLACK: []}, {board.RED: [], board.BLACK: []}
        cfeats = {board.RED: [], board.BLACK: []}
        shifts = shifts or [(dx, dy) for dx in (-4, 0, 4) for dy in (-4, 0, 4)]
        # Extra (canon, view state) pairs add templates from other confirmed positions
        for img, lab, pcs in [(canon, init, pieces)] + [(c2, s2, self.detect(c2)) for c2, s2 in extra]:
            for (f, r), (x, y, rad) in pcs.items():
                code = lab[r][f]
                if not code or code == board.UNKNOWN:
                    continue
                side = board.side_of(code)
                cfeats[side].append(color_features(char_crop(img, x, y)))
                for a in _augment(char_crop(img, x, y), rotations, shifts):
                    feats[side].append(feature(a))
                    labels[side].append(code)
        self.feats = {s: np.stack(v) for s, v in feats.items()}
        self.labels = {s: np.array(v) for s, v in labels.items()}
        self.red_at_bottom = red_at_bottom
        self.prev_canon, self.prev_pieces = None, {}
        self._fit_empty_model(canon, init, pieces)
        cm = ColorModel(np.stack(cfeats[board.RED]) if cfeats[board.RED] else np.zeros((0, 7), np.float32),
                        np.stack(cfeats[board.BLACK]) if cfeats[board.BLACK] else np.zeros((0, 7), np.float32))
        self.color = cm if cm.ok else color_of

    def _fit_empty_model(self, canon, init, pieces):
        # Thống kê màu/độ nhiễu của ô trống trên frame mẫu để phân biệt "trống" với "bị che"
        stats = [cell_stats(canon, f, r) for r in range(board.RANKS) for f in range(board.FILES)
                 if not init[r][f] and (f, r) not in pieces]
        cols = np.array([st[0] for st in stats])
        stds = np.array([st[1] for st in stats])
        self.board_color = np.median(cols, axis=0)
        dist = np.linalg.norm(cols - self.board_color, axis=1)
        self.color_tol = float(dist.max() * 1.5 + 12)
        self.std_max = float(stds.max() * 1.5 + 4)

    def is_empty(self, canon, f, r):
        col, std = cell_stats(canon, f, r)
        return np.linalg.norm(col - self.board_color) <= self.color_tol and std <= self.std_max

    def detect(self, canon):
        return assign_to_cells(detect_pieces(canon, self.rmin, self.rmax), self.offset)

    def detect_tracked(self, canon, keep_thresh=10.0):
        # Hough + giữ lại quân của frame trước nếu vùng chữ ở đó gần như không đổi (Hough bỏ sót tạm thời)
        pieces = self.detect(canon)
        if self.prev_canon is not None:
            for cell, (x, y, rad) in self.prev_pieces.items():
                if cell in pieces:
                    continue
                a = char_crop(self.prev_canon, x, y)
                b = char_crop(canon, x, y)
                if float(cv2.absdiff(a, b).mean()) < keep_thresh:
                    pieces[cell] = (x, y, rad)
        self.prev_canon, self.prev_pieces = canon, pieces
        return pieces

    def classify_piece(self, crop):
        side = self.color(crop)
        sim = self.feats[side] @ feature(crop)
        i = int(sim.argmax())
        return str(self.labels[side][i]), float(sim[i])

    def predict_state(self, canon):
        # Trả về state chuẩn (đỏ luôn ở dưới) + confidence: >0 quân, 0 ô trống, -1 ô không rõ (bị che)
        codes = [[""] * board.FILES for _ in range(board.RANKS)]
        conf = np.zeros((board.RANKS, board.FILES), np.float32)
        pieces = self.detect_tracked(canon)
        for (f, r), (x, y, rad) in pieces.items():
            codes[r][f], conf[r, f] = self.classify_piece(char_crop(canon, x, y))
        for r in range(board.RANKS):
            for f in range(board.FILES):
                if (f, r) not in pieces and not self.is_empty(canon, f, r):
                    conf[r, f] = -1
        state = tuple(tuple(row) for row in codes)
        if not self.red_at_bottom:
            state = board.rotate180(state)
            conf = conf[::-1, ::-1]
        return state, conf


class GridTemplateClassifier:
    # Per-video kNN over all 90 intersections (32 pieces + 58 empty cells of the opening), no Hough; for styles Hough misses
    def __init__(self, canon, red_at_bottom, min_sim=0.35, rotations=range(-20, 21, 10), shifts=None, offset=(0.0, 0.0)):
        init = board.initial_state() if red_at_bottom else board.rotate180(board.initial_state())
        shifts = shifts or [(dx, dy) for dx in (-4, 0, 4) for dy in (-4, 0, 4)]
        self.offset = offset
        feats, labels, cfeats = [], [], {board.RED: [], board.BLACK: []}
        for r in range(board.RANKS):
            for f in range(board.FILES):
                x, y = grid.canon_point(f, r)
                crop = char_crop(canon, x + offset[0], y + offset[1])
                if init[r][f]:
                    cfeats[board.side_of(init[r][f])].append(color_features(crop))
                for a in _augment(crop, rotations, shifts):
                    feats.append(feature(a))
                    labels.append(init[r][f])
        self.feats, self.labels = np.stack(feats), np.array(labels)
        # Glyphs can be identical for both sides, so the side comes from a colour model learnt on the opening pieces
        self.side = np.array([board.side_of(c) if c else "" for c in labels])
        self.color = ColorModel(np.stack(cfeats[board.RED]), np.stack(cfeats[board.BLACK]))
        self.red_at_bottom, self.min_sim = red_at_bottom, min_sim
        self.n_ref, self.radius, self.missing = 32, grid.STEP * 0.4, []

    def predict_state(self, canon):
        ox, oy = self.offset
        crops = [char_crop(canon, grid.canon_point(f, r)[0] + ox, grid.canon_point(f, r)[1] + oy)
                 for r in range(board.RANKS) for f in range(board.FILES)]
        sim = np.stack([feature(c) for c in crops]) @ self.feats.T
        empty = self.side == ""
        codes = [[""] * board.FILES for _ in range(board.RANKS)]
        conf = np.zeros((board.RANKS, board.FILES), np.float32)
        for k in range(len(crops)):
            r, f = divmod(k, board.FILES)
            e, p = sim[k][empty].max(), sim[k][~empty].max()
            if max(e, p) < self.min_sim:
                conf[r, f] = -1
            elif p > e:
                own = self.side == self.color(crops[k])
                i = int(np.where(own, sim[k], -9).argmax())
                codes[r][f], conf[r, f] = str(self.labels[i]), float(sim[k, i])
        state = tuple(tuple(row) for row in codes)
        if not self.red_at_bottom:
            state, conf = board.rotate180(state), conf[::-1, ::-1]
        return state, conf


def opening_offset(canon):
    # Median disc-centre offset of the 32 opening pieces, from Hough on each 64 px cell crop (same as the app); canonical px
    dx, dy = [], []
    h = grid.STEP // 2
    for (f, r) in INITIAL_CELLS:
        x, y = grid.canon_point(f, r)
        crop = cv2.resize(canon[y - h:y + h, x - h:x + h], (64, 64), interpolation=cv2.INTER_AREA)
        g = cv2.medianBlur(cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY), 5)
        circ = cv2.HoughCircles(g, cv2.HOUGH_GRADIENT, dp=1, minDist=64, param1=120, param2=18, minRadius=17, maxRadius=32)
        if circ is not None:
            cx, cy, _ = min(circ[0], key=lambda c: (c[0] - 32) ** 2 + (c[1] - 32) ** 2)
            dx.append((cx - 32) * grid.STEP / 64)
            dy.append((cy - 32) * grid.STEP / 64)
    if len(dx) < 8:
        return (0.0, 0.0)
    lim = 0.3 * grid.STEP
    return (float(np.clip(np.median(dx), -lim, lim)), float(np.clip(np.median(dy), -lim, lim)))


INITIAL_CELLS = {(f, r) for r in range(board.RANKS) for f in range(board.FILES) if board.INITIAL[r][f] != "."}


def initial_match(canon):
    # Mức khớp thế khởi đầu: (số ô khởi đầu có đĩa, số đĩa nằm ngoài ô khởi đầu)
    circles = detect_pieces(canon)
    if not circles:
        return 0, 0
    rad = float(np.median([c[2] for c in circles]))
    cells = assign_to_cells(detect_pieces(canon, rad - R_TOL, rad + R_TOL), estimate_offset(circles))
    hit = len(INITIAL_CELLS & set(cells))
    return hit, len(cells) - hit


def is_initial_position(canon, min_hit=30, max_extra=1):
    hit, extra = initial_match(canon)
    return hit >= min_hit and extra <= max_extra


INITIAL_MASK = np.array([[board.INITIAL[r][f] != "." for f in range(board.FILES)] for r in range(board.RANKS)]).ravel()


def _cell_feats(canon):
    # Per intersection: median Lab of the centre patch, gray std, mean |Laplacian| (style-agnostic piece evidence)
    out = []
    h = int(grid.STEP * 0.3)
    for r in range(board.RANKS):
        for f in range(board.FILES):
            x, y = grid.canon_point(f, r)
            c = canon[y - h:y + h, x - h:x + h]
            lab = cv2.cvtColor(c, cv2.COLOR_BGR2LAB).reshape(-1, 3).astype(np.float32)
            g = cv2.cvtColor(c, cv2.COLOR_BGR2GRAY).astype(np.float32)
            out.append(np.concatenate([np.median(lab, 0), [g.std(), np.abs(cv2.Laplacian(g, cv2.CV_32F)).mean()]]))
    f = np.array(out)
    return (f - f.mean(0)) / (f.std(0) + 1e-6)


def initial_score(canon):
    # Cells (of 90) matching the opening occupancy by leave-one-out nearest centroid; the opening scores ~85+, mid-game <= ~75
    F, M = _cell_feats(canon), INITIAL_MASK
    s1, s0, n1, n0 = F[M].sum(0), F[~M].sum(0), M.sum(), (~M).sum()
    ok = 0
    for i in range(len(F)):
        c1 = (s1 - F[i]) / (n1 - 1) if M[i] else s1 / n1
        c0 = s0 / n0 if M[i] else (s0 - F[i]) / (n0 - 1)
        ok += (np.linalg.norm(F[i] - c1) < np.linalg.norm(F[i] - c0)) == M[i]
    return int(ok)


class CnnClassifier:
    # Phân loại 90 ô bằng CNN (proto/train.py); crop tâm = giao điểm + offset, không cần Hough khi suy luận
    def __init__(self, model_dir, canon_ref, red_at_bottom=None, min_prob=0.5):
        import json, torch, train
        self.torch = torch
        with open(f"{model_dir}/classes.json", encoding="utf-8") as fh:
            meta = json.load(fh)
        self.classes = meta["classes"]
        self.mean, self.std = np.float32(meta["mean"]), np.float32(meta["std"])
        self.model = train.CellNet(len(self.classes))
        self.model.load_state_dict(torch.load(f"{model_dir}/cell_cnn.pt", map_location="cpu"))
        self.model.eval()
        self.min_prob = min_prob
        circles = detect_pieces(canon_ref)
        self.radius = float(np.median([c[2] for c in circles])) if circles else grid.STEP * 0.4
        self.rmin, self.rmax = self.radius - R_TOL, self.radius + R_TOL
        self.offset = estimate_offset(detect_pieces(canon_ref, self.rmin, self.rmax))
        self.n_ref = len(circles)
        self.missing = []
        if red_at_bottom is None:
            view, prob = self._predict_view(canon_ref)
            bot = [c for r in range(5, 10) for c in view[r] if c]
            top = [c for r in range(0, 5) for c in view[r] if c]
            red_at_bottom = (sum(c.isupper() for c in bot) / max(1, len(bot))) > (sum(c.isupper() for c in top) / max(1, len(top)))
        self.red_at_bottom = bool(red_at_bottom)

    def _crops(self, canon):
        out = np.zeros((board.RANKS * board.FILES, 64, 64, 3), np.uint8)
        h = grid.STEP // 2
        for r in range(board.RANKS):
            for f in range(board.FILES):
                x, y = grid.canon_point(f, r)
                x, y = int(round(x + self.offset[0])), int(round(y + self.offset[1]))
                crop = canon[max(0, y - h):y + h, max(0, x - h):x + h]
                if crop.size:
                    out[r * board.FILES + f] = cv2.resize(crop, (64, 64), interpolation=cv2.INTER_AREA)
        return out

    def _predict_view(self, canon):
        x = self._crops(canon)[..., ::-1].astype(np.float32) / 255.0
        x = (x - self.mean) / self.std
        t = self.torch.from_numpy(x.transpose(0, 3, 1, 2).copy())
        with self.torch.no_grad():
            prob = self.torch.softmax(self.model(t), 1).numpy()
        idx = prob.argmax(1)
        pmax = prob.max(1)
        view = [[""] * board.FILES for _ in range(board.RANKS)]
        conf = np.zeros((board.RANKS, board.FILES), np.float32)
        for k in range(len(idx)):
            r, f = divmod(k, board.FILES)
            cls = self.classes[idx[k]]
            if cls == "unknown" or pmax[k] < self.min_prob:
                conf[r, f] = -1
            elif cls == "grid":
                conf[r, f] = 0
            else:
                view[r][f], conf[r, f] = board.CLASS_TO_CODE[cls], pmax[k]
        return view, conf

    def predict_state(self, canon):
        view, conf = self._predict_view(canon)
        state = tuple(tuple(row) for row in view)
        if not self.red_at_bottom:
            state, conf = board.rotate180(state), conf[::-1, ::-1]
        return state, conf
