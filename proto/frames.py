# Đọc frame từ video theo fps mong muốn
import cv2


def video_info(path):
    cap = cv2.VideoCapture(path)
    info = dict(
        width=int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)),
        height=int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT)),
        fps=cap.get(cv2.CAP_PROP_FPS),
        frames=int(cap.get(cv2.CAP_PROP_FRAME_COUNT)),
    )
    cap.release()
    return info


def read_frame(path, index):
    cap = cv2.VideoCapture(path)
    cap.set(cv2.CAP_PROP_POS_FRAMES, index)
    ok, frame = cap.read()
    cap.release()
    return frame if ok else None


def iter_frames(path, sample_fps=4.0, start_sec=0.0, end_sec=None):
    # Yield (frame_index, t_sec, frame); đọc tuần tự, bỏ frame thừa
    cap = cv2.VideoCapture(path)
    src_fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    step = max(1, int(round(src_fps / sample_fps)))
    idx = 0
    if start_sec > 0:
        idx = int(start_sec * src_fps)
        cap.set(cv2.CAP_PROP_POS_FRAMES, idx)
    while True:
        ok = cap.grab()
        if not ok:
            break
        t = idx / src_fps
        if end_sec is not None and t > end_sec:
            break
        if idx % step == 0:
            ok, frame = cap.retrieve()
            if ok:
                yield idx, t, frame
        idx += 1
    cap.release()
