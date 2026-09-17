# Phát hiện frame bị che (tay, vật, thẻ tiêu đề) bằng blob khác biệt lớn so với frame sạch gần nhất
import cv2
import numpy as np
import grid

SCALE = 0.25
CELL_AREA = (grid.STEP * SCALE) ** 2


def _biggest_blob(a, b, thresh):
    d = (cv2.absdiff(a, b) > thresh).astype(np.uint8)
    d = cv2.dilate(d, np.ones((3, 3), np.uint8))
    n, _, stats, _ = cv2.connectedComponentsWithStats(d, 8)
    return (stats[1:, cv2.CC_STAT_AREA].max() if n > 1 else 0) / CELL_AREA


class CleanGate:
    def __init__(self, thresh=40, max_blob_cells=6.0, static_frames=3):
        self.thresh = thresh
        self.max_blob = max_blob_cells
        self.static_frames = static_frames
        self.last = None            # frame sạch gần nhất
        self.prev = None            # frame liền trước
        self.static = 0             # số frame liên tiếp gần như không đổi
        self.last_blob = 0.0

    def _prep(self, canon):
        g = cv2.cvtColor(canon, cv2.COLOR_BGR2GRAY)
        g = cv2.resize(g, None, fx=SCALE, fy=SCALE, interpolation=cv2.INTER_AREA)
        return cv2.GaussianBlur(g, (0, 0), 1.0)

    def is_clean(self, canon):
        g = self._prep(canon)
        if self.last is None:
            self.last = self.prev = g
            return True
        self.static = self.static + 1 if _biggest_blob(g, self.prev, self.thresh) < 0.5 else 0
        self.prev = g
        self.last_blob = _biggest_blob(g, self.last, self.thresh)
        # cảnh tĩnh đủ lâu = không có tay đang di chuyển, chấp nhận làm mốc mới (sau cắt cảnh / thẻ tiêu đề)
        if self.last_blob > self.max_blob and self.static < self.static_frames:
            return False
        self.last = g
        return True
