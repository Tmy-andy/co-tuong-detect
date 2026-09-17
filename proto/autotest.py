# So kết quả tự căn lưới với calib thủ công đã có
import glob, os, sys, time
import cv2, numpy as np
sys.path.insert(0, os.path.dirname(__file__))
import frames, grid, autogrid

for p in sorted(glob.glob("calib/*.json")):
    c = grid.load_calib(p)
    frame = frames.read_frame(c["video"], c["frame"])
    t = time.time()
    r = autogrid.detect(frame)
    el = time.time() - t
    tag = os.path.splitext(os.path.basename(p))[0]
    if r is None:
        print(f"{tag:36s} FAIL ({el:.1f}s)")
        continue
    cor, sc, cov = r
    a, b = np.float32(cor), np.float32(c["corners"])
    err = min(float(np.abs(a[list(rot)] - b).max()) for rot in ((0, 1, 2, 3), (2, 3, 0, 1)))
    ref = autogrid.score(frame, c["corners"])[0]
    print(f"{tag:36s} score={sc:6.2f} (thu cong {ref:6.2f}) cov={cov:.2f} lech goc={err:6.1f}px ({el:.1f}s)")
    cv2.imwrite(f"calib/{tag}.auto.jpg", grid.draw_grid(frame, cor), [cv2.IMWRITE_JPEG_QUALITY, 85])
