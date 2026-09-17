# Căn lưới 9x10 lên video: nhập 4 góc (hoặc kéo chuột), snap, lưu calib/<tag>.json + ảnh kiểm tra
import argparse, os, sys
import cv2
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
import frames, grid, autogrid


def tag_of(video):
    return os.path.splitext(os.path.basename(video))[0]


def interactive(frame, corners):
    # Kéo 4 góc bằng chuột; Enter: xong, s: snap, r: reset
    win = "calib (keo goc, s=snap, Enter=xong)"
    c = np.float32(corners)
    state = dict(drag=None)
    scale = min(1.0, 1000 / max(frame.shape[:2]))

    def on_mouse(ev, x, y, flags, _):
        p = np.float32([x, y]) / scale
        if ev == cv2.EVENT_LBUTTONDOWN:
            d = np.linalg.norm(c - p, axis=1)
            state["drag"] = int(d.argmin()) if d.min() < 40 / scale else None
        elif ev == cv2.EVENT_MOUSEMOVE and state["drag"] is not None:
            c[state["drag"]] = p
        elif ev == cv2.EVENT_LBUTTONUP:
            state["drag"] = None

    cv2.namedWindow(win)
    cv2.setMouseCallback(win, on_mouse)
    while True:
        img = grid.draw_grid(frame, c)
        cv2.imshow(win, cv2.resize(img, None, fx=scale, fy=scale))
        k = cv2.waitKey(20) & 0xFF
        if k in (13, 10):
            break
        if k == ord("s"):
            c[:] = np.float32(grid.snap(frame, c)[0])
        if k == ord("r"):
            c[:] = np.float32(corners)
    cv2.destroyWindow(win)
    return c.tolist()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("--frame", type=int, default=0)
    ap.add_argument("--corners", help="x,y x4 theo TL,TR,BR,BL")
    ap.add_argument("--snap", action="store_true")
    ap.add_argument("--gui", action="store_true")
    ap.add_argument("--auto", action="store_true", help="tự dò lưới (quét vài frame đầu), có thể kết hợp --gui để chỉnh lại")
    ap.add_argument("--out", default="calib")
    a = ap.parse_args()

    if a.auto:
        r = autogrid.detect_video(a.video, verbose=True)
        if r is None:
            sys.exit("Không tự dò được lưới, dùng --gui.")
        a.frame, corners = r[0], r[1]
        print(f"auto: frame {a.frame}, score={r[2]:.2f}" + ("  (điểm thấp, nên kiểm tra ảnh .grid.jpg)" if r[2] < 1.5 else ""))
    frame = frames.read_frame(a.video, a.frame)
    h, w = frame.shape[:2]
    if a.auto:
        pass
    elif a.corners:
        v = [float(x) for x in a.corners.split(",")]
        corners = [v[i:i + 2] for i in range(0, 8, 2)]
    else:
        corners = [[w * 0.1, h * 0.1], [w * 0.9, h * 0.1], [w * 0.9, h * 0.9], [w * 0.1, h * 0.9]]
    if a.gui:
        corners = interactive(frame, corners)
    if a.snap:
        corners, score = grid.snap(frame, corners)
        print("snap score:", round(score, 2))
    os.makedirs(a.out, exist_ok=True)
    tag = tag_of(a.video)
    grid.save_calib(os.path.join(a.out, tag + ".json"), a.video, a.frame, corners)
    cv2.imwrite(os.path.join(a.out, tag + ".grid.jpg"), grid.draw_grid(frame, corners), [cv2.IMWRITE_JPEG_QUALITY, 85])
    cv2.imwrite(os.path.join(a.out, tag + ".warp.jpg"), grid.warp(frame, grid.homography(corners)), [cv2.IMWRITE_JPEG_QUALITY, 85])
    print("corners:", [[round(x, 1), round(y, 1)] for x, y in corners])


if __name__ == "__main__":
    main()
