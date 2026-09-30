# Chạy end-to-end: video + calib -> danh sách nước đi (out/<tag>.moves.json)
import argparse, json, os, sys, time
import cv2
import numpy as np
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


SHIFTS = [(0, 0), (1, 0), (-1, 0), (0, 1), (0, -1)]


def shifted(H, df, dr):
    # Grid moved by whole cells: canonical content slides by (df, dr) steps
    return np.array([[1, 0, df * grid.STEP], [0, 1, dr * grid.STEP], [0, 0, 1]], float) @ H


def find_initial(video, H, max_sec=180.0, fps=2.0, hold=3, min_score=82, max_run=60.0):
    # Opening position held for `hold` samples (no CNN); also tries the grid one cell off, a common auto-calibration miss.
    # The template frame is the middle of that stretch: intro overlays sit at its start, the first move at its end.
    # Returns (canonical frame, grid shift in cells) or (None, None)
    run, last, t0, kept, shift = 0, None, None, [], None
    for _, t, fr in frames.iter_frames(video, fps, 0.0, max_sec):
        # The calibrated grid wins whenever it passes; shifted grids are only tried when it does not
        shifts = [shift] if shift else SHIFTS
        best = (classify.initial_score(grid.warp(fr, shifted(H, *shifts[0]))), shifts[0])
        if best[0] < min_score and len(shifts) > 1:
            best = max([best] + [(classify.initial_score(grid.warp(fr, shifted(H, *s))), s) for s in shifts[1:]], key=lambda x: x[0])
        ok = best[0] >= min_score
        if shift and (not ok or t - t0 > max_run):
            break
        run = run + 1 if ok and best[1] == last else (1 if ok else 0)
        last = best[1]
        if run >= hold:
            t0, shift = (t0 if shift else t), best[1]
            kept.append(fr)
    if not shift:
        return None, None
    return grid.warp(kept[len(kept) // 2], shifted(H, *shift)), shift


def initial_hits(clf, canon):
    # Opening-position pieces the CNN reads correctly on that frame
    state, _ = clf.predict_state(canon)
    ref = board.initial_state()
    return sum(1 for r in range(board.RANKS) for f in range(board.FILES) if ref[r][f] and state[r][f] == ref[r][f])


def sample_canons(video, H, n=30):
    # n canonical frames spread over the whole video
    info = frames.video_info(video)
    dur = info["frames"] / info["fps"]
    return [grid.warp(fr, H) for _, _, fr in frames.iter_frames(video, n / max(dur, 1.0), 0.0, None)][:n]


def quality(clf, canons, min_conf):
    # Share of frames read as a plausible board with at most 2 unclear cells
    ok = 0
    for canon in canons:
        state, conf = clf.predict_state(canon)
        unclear = int(((conf < 0) | ((conf > 0) & (conf < min_conf))).sum())
        ok += unclear <= 2 and moves.plausible(state)
    return ok / max(1, len(canons))


ANCHOR_PLIES = 6     # plies since the last resync before a frame counts as a confirmed label
ANCHOR_UNKNOWN = 12  # unclear cells allowed in an anchor frame; they get no label
MAX_ANCHORS = 5


def anchor_classifier(anchors, rab):
    # kNN templates from confirmed mid-game frames: the fullest board first, then others spread over time
    main_i = max(range(len(anchors)), key=lambda i: sum(1 for row in anchors[i][2] for x in row if x and x != board.UNKNOWN))
    rest = [x for i, x in enumerate(anchors) if i != main_i]
    if len(rest) > MAX_ANCHORS - 1:
        rest = [rest[int(k * len(rest) / (MAX_ANCHORS - 1))] for k in range(MAX_ANCHORS - 1)]
    view = (lambda st: st) if rab else board.rotate180
    shifts5 = [(0, 0), (-4, 0), (4, 0), (0, -4), (0, 4)]
    try:
        return classify.TemplateClassifier(anchors[main_i][1], rab, view(anchors[main_i][2]), rotations=range(0, 360, 30),
                                           shifts=shifts5, extra=[(cn, view(st)) for _, cn, st, _ in rest])
    except ValueError:
        return None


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
    ap.add_argument("--export-hard", action="store_true", help="also export frames up to 2 cells off a well-confirmed state")
    a = ap.parse_args()

    c = grid.load_calib(a.calib)
    tag = os.path.splitext(os.path.basename(a.calib))[0]
    H = grid.homography(c["corners"])
    info = frames.video_info(c["video"])
    ref = frames.read_frame(c["video"], c["frame"])
    ref_canon = grid.warp(ref, H)
    ref_state = board.from_text(chr(10).join(c["ref_state"])) if c.get("ref_state") else None
    if a.model:
        # Unfamiliar piece style: learn templates from the video's own opening position when the CNN misreads it
        init_canon, shift = find_initial(c["video"], H) if not ref_state else (None, None)
        if shift and shift != (0, 0):
            H = shifted(H, *shift)
            ref_canon = grid.warp(ref, H)
            print(f"{tag}: lưới lệch một ô {shift}, đã tự sửa theo thế khởi đầu")
        clf = classify.CnnClassifier(a.model, ref_canon)
        rab = clf.red_at_bottom
        if init_canon is not None:
            cnn_ok = initial_hits(clf, init_canon)
            knn_rab = classify.detect_red_at_bottom(init_canon)
            # Same phone-sized template set as the app: rotations every 30 degrees, 5 shifts
            shifts5 = [(0, 0), (-4, 0), (4, 0), (0, -4), (0, 4)]
            try:
                knn = classify.TemplateClassifier(init_canon, knn_rab, rotations=range(0, 360, 30), shifts=shifts5)
            except ValueError:
                knn = None      # no piece found for one side
            # Hough misses this piece style: templates straight from the 90 intersections instead (disc offset applied)
            if knn is None or knn.n_ref < 30:
                knn = classify.GridTemplateClassifier(init_canon, knn_rab, rotations=(-15, 0, 15), shifts=shifts5,
                                                      offset=classify.opening_offset(init_canon))
            # Pick by how often each reads a plausible, fully visible board across the video; CNN wins ties
            samples = sample_canons(c["video"], H)
            q_cnn, q_knn = quality(clf, samples, a.min_conf), quality(knn, samples, a.min_conf)
            if q_knn > q_cnn + 0.1:
                clf, rab = knn, knn_rab
            print(f"{tag}: thế khởi đầu tìm thấy, CNN đúng {cnn_ok}/32, frame hợp lệ CNN {q_cnn:.0%} / kNN {q_knn:.0%}"
                  f" -> {'kNN theo video' if clf is knn else 'CNN'}")
    else:
        rab = classify.detect_red_at_bottom(ref_canon)
        clf = classify.TemplateClassifier(ref_canon, rab, ref_state)
    print(f"{tag}: {info['width']}x{info['height']} {info['frames']/info['fps']:.0f}s, red_at_bottom={rab}, "
          f"quân ở frame mẫu={clf.n_ref}, R={clf.radius:.0f}, offset=({clf.offset[0]:.0f},{clf.offset[1]:.0f})" + (f", thiếu template: {clf.missing}" if clf.missing else ""))

    os.makedirs("out", exist_ok=True)
    dbg_dir = os.path.join("out", tag + "_debug")
    if a.debug:
        os.makedirs(dbg_dir, exist_ok=True)
    start = a.start if a.start is not None else c["frame"] / info["fps"]
    t0 = time.time()

    def track(clf, rab, log=print):
        # One recognition pass; also collects anchors (frames agreeing with a well-confirmed committed state)
        tracker = moves.MoveTracker(log=log)
        anchors = []
        dump = open(os.path.join("out", tag + ".states.jsonl"), "w", encoding="utf-8") if a.dump_states else None
        gate = occlusion.CleanGate()
        n_occluded = 0
        last_export = (None, -1e9)
        last_unknown = -1e9
        n_export = 0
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
            n_unknown = sum(1 for row in state for x in row if x == board.UNKNOWN)
            if tracker.since_resync >= ANCHOR_PLIES and n_unknown <= ANCHOR_UNKNOWN and board.matches(tracker.committed, state)                     and (not anchors or anchors[-1][3] != tracker.committed):
                label = tuple(tuple(board.UNKNOWN if o == board.UNKNOWN else x for x, o in zip(rc, ro)) for rc, ro in zip(tracker.committed, state))
                anchors.append((t, canon, label, tracker.committed))
            if a.show:
                img = draw_state(canon, state, conf, rab)
                cv2.putText(img, f"{t:6.1f}s  {len(tracker.moves)} nuoc  {len(tracker.events)} resync", (10, 30),
                            cv2.FONT_HERSHEY_SIMPLEX, 0.8, (255, 0, 0), 2)
                cv2.imshow(tag, cv2.resize(img, None, fx=0.6, fy=0.6))
                if cv2.waitKey(1) & 0xFF == ord("q"):
                    break
            # Labels: frames read exactly as a confirmed position, plus hard ones a few cells off a well-confirmed position
            easy = tracker.since_resync >= 3 and board.UNKNOWN not in sum(state, ()) and board.matches(tracker.committed, state)                 if tracker.committed is not None else False
            hard = a.export_hard and tracker.committed is not None and tracker.since_resync >= ANCHOR_PLIES and n_unknown <= 2                 and len(board.diff_cells(tracker.committed, state)) <= 2
            if a.export and (easy or hard) and (tracker.committed != last_export[0] or t - last_export[1] >= a.export_every):
                # Unclear cells of a hard frame may be hidden by a hand: not exported
                keep = None if easy else {(f, r) if rab else (board.FILES - 1 - f, board.RANKS - 1 - r)
                                          for r in range(board.RANKS) for f in range(board.FILES) if state[r][f] != board.UNKNOWN}
                n_export += export_cells(a.export, tag, t, canon, tracker.committed, rab, clf.offset, only=keep)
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
        return tracker, anchors, (n, n_occluded, n_export)

    def learn(anchors):
        # kNN from anchors when it reads plausible boards clearly more often than the CNN, else None
        knn = anchor_classifier(anchors, rab)
        samples = sample_canons(c["video"], H)
        q_cnn, q_knn = quality(clf, samples, a.min_conf), quality(knn, samples, a.min_conf) if knn else 0.0
        print(f"{tag}: học từ {len(anchors)} thế giữa ván, frame hợp lệ CNN {q_cnn:.0%} / kNN {q_knn:.0%}"
              f" -> {'kNN theo video' if q_knn > q_cnn + 0.1 else 'CNN'}")
        return knn if q_knn > q_cnn + 0.1 else None

    lines = []
    tracker, anchors, stats = track(clf, rab, lines.append)
    if a.model and init_canon is None and not ref_state and tracker.events and anchors:
        # No opening to learn from: learn from the mid-game positions the CNN pass confirmed, then re-run if better
        knn = learn(anchors)
        if knn is not None:
            clf, lines = knn, []
            tracker, _, stats = track(clf, rab, lines.append)
    print(chr(10).join(lines))
    n, n_occluded, n_export = stats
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
