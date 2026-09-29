# Ground-truth helper: pixel-only change events (no CNN) rendered as before/after sheets with file/rank labels
import argparse, json, os, sys
import cv2
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
import grid, frames

S = 0.4                      # canonical board scale for sheets (1000x1100 -> 400x440)
FILES = "abcdefghi"


def small_board(fr, H):
    return cv2.resize(grid.warp(fr, H), None, fx=S, fy=S, interpolation=cv2.INTER_AREA)


def cell_diff(a, b):
    # Mean abs gray difference per cell (10 ranks x 9 files) around each intersection
    ga = cv2.cvtColor(a, cv2.COLOR_BGR2GRAY).astype(np.float32)
    gb = cv2.cvtColor(b, cv2.COLOR_BGR2GRAY).astype(np.float32)
    d = np.abs(ga - gb)
    h = int(grid.STEP * S * 0.4)
    out = np.zeros((10, 9), np.float32)
    for r in range(10):
        for f in range(9):
            x, y = (int(v * S) for v in grid.canon_point(f, r))
            out[r, f] = d[y - h:y + h, x - h:x + h].mean()
    return out


def label(img, red_bottom, changed=()):
    # ICCS labels in the red-at-bottom convention, changed cells outlined
    img = img.copy()
    for r in range(10):
        for f in range(9):
            x, y = (int(v * S) for v in grid.canon_point(f, r))
            ff, rr = (f, 9 - r) if red_bottom else (8 - f, r)
            if (r, f) in changed:
                cv2.rectangle(img, (x - 18, y - 18), (x + 18, y + 18), (0, 0, 255), 2)
            if r == 9:
                cv2.putText(img, FILES[ff], (x - 5, y + 32), 0, 0.5, (255, 0, 0), 2)
            if f == 0:
                cv2.putText(img, str(rr), (x - 36, y + 5), 0, 0.5, (255, 0, 0), 2)
    return img


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("calib")
    ap.add_argument("--fps", type=float, default=4)
    ap.add_argument("--max-events", type=int, default=24)
    ap.add_argument("--start", type=float, default=0)
    ap.add_argument("--thresh", type=float, default=18)
    ap.add_argument("--red-bottom", type=int, default=-1, help="1/0 overrides the saved orientation")
    ap.add_argument("--shift", default="0,0", help="grid shift in cells (file,rank), as auto-corrected by run.py")
    ap.add_argument("--out", default="bench/sheets")
    a = ap.parse_args()
    c = json.load(open(a.calib, encoding="utf-8"))
    tag = os.path.splitext(os.path.basename(a.calib))[0]
    df, dr = (int(v) for v in a.shift.split(","))
    H = np.array([[1, 0, df * grid.STEP], [0, 1, dr * grid.STEP], [0, 0, 1]], float) @ grid.homography(np.float32(c["corners"]))
    rb = bool(a.red_bottom) if a.red_bottom >= 0 else c.get("red_at_bottom", True)
    os.makedirs(a.out, exist_ok=True)
    stable, prev, pending, events = None, None, None, []
    for idx, t, fr in frames.iter_frames(c["video"], a.fps, a.start, None):
        b = small_board(fr, H)
        if prev is not None:
            moving = (cell_diff(b, prev) > a.thresh).sum()
            if moving == 0:
                if stable is None:
                    stable = (t, b)
                else:
                    ch = {tuple(p) for p in np.argwhere(cell_diff(b, stable[1]) > a.thresh)}
                    # A change that stays put for one more sample is an event; big blobs (hands, cuts) are kept too
                    if ch:
                        if pending is not None and pending[2] == ch:
                            events.append((stable[0], t, stable[1], b, ch))
                            stable, pending = (t, b), None
                            if len(events) >= a.max_events:
                                break
                        else:
                            pending = (t, b, ch)
                    else:
                        pending = None
        prev = b
    panels = []
    for k, (t0, t1, b0, b1, ch) in enumerate(events):
        top = np.hstack([label(b0, rb, ch), label(b1, rb, ch)])
        cv2.putText(top, f"#{k + 1}  {t0:.1f}s -> {t1:.1f}s  ({len(ch)} cells)", (8, 22), 0, 0.7, (0, 0, 0), 3)
        cv2.putText(top, f"#{k + 1}  {t0:.1f}s -> {t1:.1f}s  ({len(ch)} cells)", (8, 22), 0, 0.7, (0, 255, 255), 1)
        panels.append(top)
    for s in range(0, len(panels), 6):
        page = panels[s:s + 6]
        while len(page) % 2:
            page.append(np.zeros_like(panels[0]))
        cv2.imwrite(os.path.join(a.out, f"{tag}_{s // 6 + 1}.jpg"),
                    np.vstack([np.hstack(page[i:i + 2]) for i in range(0, len(page), 2)]), [cv2.IMWRITE_JPEG_QUALITY, 80])
    print(f"{tag}: {len(events)} events -> {(len(panels) + 5) // 6} sheet(s)")


if __name__ == "__main__":
    main()
