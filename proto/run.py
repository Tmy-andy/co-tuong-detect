# Chạy end-to-end: video + calib -> danh sách nước đi (out/<tag>.moves.json)
import argparse, json, os, sys, time
import cv2
sys.path.insert(0, os.path.dirname(__file__))
import frames, grid, board, classify, moves, occlusion


def draw_state(canon, state, conf, red_at_bottom):
    img = canon.copy()
    view = state if red_at_bottom else board.rotate180(state)
    cview = conf if red_at_bottom else conf[::-1, ::-1]
    for r in range(board.RANKS):
        for f in range(board.FILES):
            x, y = grid.canon_point(f, r)
            code = view[r][f]
            col = (255, 0, 255) if code == board.UNKNOWN else (0, 0, 255) if code.isupper() else (0, 0, 0) if code else (0, 160, 0)
            cv2.putText(img, code or ".", (x - 10, y + 8), cv2.FONT_HERSHEY_SIMPLEX, 0.8, col, 2)
            cv2.putText(img, f"{cview[r][f]:.2f}", (x - 22, y + 30), cv2.FONT_HERSHEY_SIMPLEX, 0.35, (80, 80, 80), 1)
    return img


def cell_image(canon, f, r, offset, size=int(grid.STEP), out_px=64):
    x, y = grid.canon_point(f, r)
    x, y = int(round(x + offset[0])), int(round(y + offset[1]))
    h = size // 2
    crop = canon[max(0, y - h):y + h, max(0, x - h):x + h]
    if crop.shape[0] < size * 0.8 or crop.shape[1] < size * 0.8:
        return None
    return cv2.resize(crop, (out_px, out_px), interpolation=cv2.INTER_AREA)


def export_cells(root, tag, t, canon, state, red_at_bottom, offset, only=None, label_override=None):
    # Lưu crop ô (tâm = giao điểm + offset) với nhãn từ state đã commit; only = tập (f, r) cần xuất
    view = state if red_at_bottom else board.rotate180(state)
    n = 0
    for r in range(board.RANKS):
        for f in range(board.FILES):
            if only is not None and (f, r) not in only:
                continue
            img = cell_image(canon, f, r, offset)
            if img is None:
                continue
            label = label_override or board.CODE_TO_CLASS[view[r][f]]
            d = os.path.join(root, label)
            os.makedirs(d, exist_ok=True)
            cv2.imwrite(os.path.join(d, f"{tag}_{t:07.1f}_{f}{r}.png"), img)
            n += 1
    return n


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("calib")
    ap.add_argument("--fps", type=float, default=4)
    ap.add_argument("--start", type=float, default=None)
    ap.add_argument("--end", type=float, default=None)
    ap.add_argument("--debug", action="store_true", help="lưu ảnh state mỗi lần commit")
    ap.add_argument("--show", action="store_true", help="hiện cửa sổ bàn cờ đã warp + nhận diện (q để thoát)")
    ap.add_argument("--min-conf", type=float, default=0.35, help="ô dưới ngưỡng này coi là không rõ")
    ap.add_argument("--export", help="thư mục xuất crop ô có nhãn (dataset cho giai đoạn 1)")
    ap.add_argument("--model", help="thư mục model CNN (models/); bỏ trống = kNN template từ frame mẫu")
    ap.add_argument("--dump-states", action="store_true", help="ghi out/<tag>.states.jsonl (t, state) làm dữ liệu test cho bản port Kotlin")
    ap.add_argument("--export-every", type=float, default=3.0, help="giây tối thiểu giữa 2 lần xuất cùng một state")
    a = ap.parse_args()

    c = grid.load_calib(a.calib)
    tag = os.path.splitext(os.path.basename(a.calib))[0]
    H = grid.homography(c["corners"])
    info = frames.video_info(c["video"])
    ref = frames.read_frame(c["video"], c["frame"])
    ref_canon = grid.warp(ref, H)
    ref_state = board.from_text(chr(10).join(c["ref_state"])) if c.get("ref_state") else None
    if a.model:
        clf = classify.CnnClassifier(a.model, ref_canon)
        rab = clf.red_at_bottom
    else:
        rab = classify.detect_red_at_bottom(ref_canon)
        clf = classify.TemplateClassifier(ref_canon, rab, ref_state)
    print(f"{tag}: {info['width']}x{info['height']} {info['frames']/info['fps']:.0f}s, red_at_bottom={rab}, "
          f"quân ở frame mẫu={clf.n_ref}, R={clf.radius:.0f}, offset=({clf.offset[0]:.0f},{clf.offset[1]:.0f})" + (f", thiếu template: {clf.missing}" if clf.missing else ""))

    os.makedirs("out", exist_ok=True)
    dbg_dir = os.path.join("out", tag + "_debug")
    if a.debug:
        os.makedirs(dbg_dir, exist_ok=True)
    tracker = moves.MoveTracker()
    dump = open(os.path.join("out", tag + ".states.jsonl"), "w", encoding="utf-8") if a.dump_states else None
    gate = occlusion.CleanGate()
    n_occluded = 0
    last_export = (None, -1e9)
    last_unknown = -1e9
    n_export = 0
    start = a.start if a.start is not None else c["frame"] / info["fps"]
    t0 = time.time()
    n = 0
    last_commit = None
    for idx, t, fr in frames.iter_frames(c["video"], a.fps, start, a.end):
        canon = grid.warp(fr, H)
        n += 1
        if not gate.is_clean(canon):
            n_occluded += 1
            continue    # tay / vật che bàn
        state, conf = clf.predict_state(canon)
        state = tuple(tuple(board.UNKNOWN if conf[r][f] < 0 or 0 < conf[r][f] < a.min_conf else state[r][f]
                            for f in range(board.FILES)) for r in range(board.RANKS))   # ô không rõ = wildcard
        n_pieces = sum(1 for row in state for x in row if x and x != board.UNKNOWN)
        n_committed = sum(1 for row in tracker.committed for x in row if x) if tracker.committed else 0
        if n_pieces < 4 or n_pieces < 0.6 * n_committed:
            continue    # không thấy bàn / bị che gần hết
        if dump:
            dump.write(json.dumps(dict(t=round(t, 3), state=["".join(c or "." for c in row) for row in state])) + chr(10))
        tracker.feed(t, state)
        if a.show:
            img = draw_state(canon, state, conf, rab)
            cv2.putText(img, f"{t:6.1f}s  {len(tracker.moves)} nuoc  {len(tracker.events)} resync", (10, 30),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.8, (255, 0, 0), 2)
            cv2.imshow(tag, cv2.resize(img, None, fx=0.6, fy=0.6))
            if cv2.waitKey(1) & 0xFF == ord("q"):
                break
        if a.export and tracker.committed is not None and tracker.since_resync >= 3                 and board.UNKNOWN not in sum(state, ()) and board.matches(tracker.committed, state)                 and (tracker.committed != last_export[0] or t - last_export[1] >= a.export_every):
            n_export += export_cells(a.export, tag, t, canon, tracker.committed, rab, clf.offset)
            last_export = (tracker.committed, t)
        if a.export and tracker.committed is not None and t - last_unknown >= 1.0:
            cview = conf if rab else conf[::-1, ::-1]
            unk = [(f, r) for r in range(board.RANKS) for f in range(board.FILES) if cview[r][f] < 0][:8]
            if unk:
                n_export += export_cells(a.export, tag, t, canon, tracker.committed, rab, clf.offset, only=set(unk), label_override="unknown")
                last_unknown = t
        if a.debug and tracker.committed is not None and tracker.committed != last_commit:
            last_commit = tracker.committed
            cv2.imwrite(os.path.join(dbg_dir, f"{len(tracker.moves):03d}_{t:07.1f}.jpg"),
                        draw_state(canon, state, conf, rab), [cv2.IMWRITE_JPEG_QUALITY, 80])
    if a.show:
        cv2.destroyAllWindows()
    if dump:
        dump.close()
    el = time.time() - t0
    print(f"{n} frame ({n_occluded} bị che), {el:.1f}s ({n/el:.1f} fps). {len(tracker.moves)} nước, {len(tracker.events)} resync"
          + (f", xuất {n_export} crop" if a.export else ""))
    for e in tracker.events:
        e.pop("back_to", None) if e.get("back_to") is None else None
    with open(os.path.join("out", tag + ".moves.json"), "w", encoding="utf-8") as fh:
        json.dump(dict(video=c["video"], red_at_bottom=rab, moves=tracker.moves, events=tracker.events,
                       final=board.to_text(tracker.committed) if tracker.committed else None), fh, indent=1, ensure_ascii=False)


if __name__ == "__main__":
    main()
