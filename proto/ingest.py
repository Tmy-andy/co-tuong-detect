# Nạp video mới (file hoặc link YouTube): tải -> tự căn lưới ở frame thế khởi đầu -> chạy pipeline -> export nhãn
import argparse, os, subprocess, sys
import cv2
sys.path.insert(0, os.path.dirname(__file__))
import frames, grid, autogrid, classify


def find_initial_frame(video, max_sec=120.0, step_sec=1.0, redetect_sec=20.0):
    # Quét max_sec giây đầu: dò lưới (chế độ nhanh) rồi dùng lại lưới đó cho các frame sau
    # (chỉ kiểm tra thế khởi đầu, rẻ); dò lại mỗi redetect_sec giây. Refine ở frame chọn.
    # Trả về (idx, corners, score, is_initial): không có thế khởi đầu thì trả frame lưới điểm cao nhất.
    cur, cur_t = None, -1e9
    best, best_grid = None, None
    for idx, t, fr in frames.iter_frames(video, sample_fps=1.0 / step_sec, end_sec=max_sec):
        if fr.mean() < 20:
            continue
        if cur is None or t - cur_t >= redetect_sec:
            r = autogrid.detect(fr, fast=True)
            if r is not None and r[1] >= 1.0 and (cur is None or r[1] >= cur[1] * 0.8 or t - cur_t >= redetect_sec):
                cur, cur_t = (r[0], r[1]), t
                if best_grid is None or r[1] > best_grid[2]:
                    best_grid = (idx, r[0], r[1])
            elif cur is None:
                continue
        canon = grid.warp(fr, grid.homography(cur[0]))
        hit, extra = classify.initial_match(canon)
        ok = hit >= 30 and extra <= 1 and cur[1] >= 1.3
        print(f"  t={t:5.1f}s score={cur[1]:.2f} khởi đầu={hit}/32 (+{extra}){'  <-- OK' if ok else ''}", flush=True)
        if ok:
            best = (idx, cur[0], cur[1])
            break
    chosen, is_initial = (best, True) if best else (best_grid, False)
    if chosen is None:
        return None
    idx, cor, _ = chosen
    cor, sc = autogrid.refine(frames.read_frame(video, idx), cor)
    return idx, cor.tolist(), sc, is_initial


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("source", help="đường dẫn mp4 hoặc link YouTube")
    ap.add_argument("--export", default="dataset_auto")
    ap.add_argument("--max-sec", type=float, default=120.0)
    ap.add_argument("--step", type=float, default=1.0, help="bước quét (giây)")
    ap.add_argument("--no-run", action="store_true", help="chỉ căn lưới, không chạy pipeline")
    ap.add_argument("--model", default="models", help="thư mục CNN dùng khi video không có thế khởi đầu")
    a = ap.parse_args()

    video = a.source
    if video.startswith("http"):
        import fetch
        video, meta = fetch.fetch(video)
        print("đã tải:", video, meta)
    tag = os.path.splitext(os.path.basename(video))[0]
    best = find_initial_frame(video, a.max_sec, a.step)
    if best is None:
        sys.exit(f"{tag}: không dò được lưới — cần calib tay")
    idx, corners, score, is_initial = best
    if not is_initial:
        print(f"{tag}: không có thế khởi đầu trong {a.max_sec:.0f}s đầu → dùng CNN ({a.model}) cho cả video")
    os.makedirs("calib", exist_ok=True)
    grid.save_calib(os.path.join("calib", tag + ".json"), video, idx, corners)
    fr = frames.read_frame(video, idx)
    cv2.imwrite(os.path.join("calib", tag + ".grid.jpg"), grid.draw_grid(fr, corners), [cv2.IMWRITE_JPEG_QUALITY, 85])
    print(f"{tag}: calib frame {idx}, score={score:.2f}")
    if not a.no_run:
        cmd = [sys.executable, os.path.join(os.path.dirname(__file__), "run.py"), os.path.join("calib", tag + ".json"), "--export", a.export]
        if not is_initial:
            cmd += ["--model", a.model]
        subprocess.run(cmd, check=False)


if __name__ == "__main__":
    main()
