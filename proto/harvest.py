# Tự tìm video YouTube theo từ khoá, tải, ingest, chỉ giữ video ra đủ nước đi (dataset tự lớn)
import argparse, glob, json, os, subprocess, sys
import yt_dlp
sys.path.insert(0, os.path.dirname(__file__))
import fetch

QUERIES = [
    "cờ tướng thực chiến bàn cờ thật", "cờ tướng giang hồ", "cờ tướng đường phố", "cờ tướng giải đấu trực tiếp",
    "象棋 实战 对局 街头", "象棋 直播 实战", "象棋 比赛 实况", "xiangqi real board game",
]


def search(queries, per_query, min_sec, max_sec):
    seen, out = set(), []
    opts = dict(quiet=True, no_warnings=True, skip_download=True, extract_flat=True,
                extractor_args={"youtube": {"player_client": ["android"]}})
    with yt_dlp.YoutubeDL(opts) as ydl:
        for q in queries:
            try:
                info = ydl.extract_info(f"ytsearch{per_query}:{q}", download=False)
            except Exception as e:
                print(f"  tìm '{q}' lỗi: {str(e)[:80]}")
                continue
            for e in info.get("entries") or []:
                d = e.get("duration") or 0
                if e["id"] in seen or not (min_sec <= d <= max_sec):
                    continue
                seen.add(e["id"])
                out.append((e["id"], int(d), (e.get("title") or "")[:60], q))
    return out


def moves_of(tag):
    p = os.path.join("out", tag + ".moves.json")
    if not os.path.exists(p):
        return 0, 0
    d = json.load(open(p, encoding="utf-8"))
    return len(d["moves"]), len(d["events"])


def discard(tag, export_dir):
    # Xoá crop đã xuất của tag bị loại; giữ video + calib để soi lỗi (calib đổi đuôi .rejected.json)
    n = 0
    for f in glob.glob(os.path.join(export_dir, "*", tag + "_*.png")):
        os.remove(f)
        n += 1
    cj = os.path.join("calib", tag + ".json")
    if os.path.exists(cj):
        os.replace(cj, os.path.join("calib", tag + ".rejected.json"))
    return n


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--per-query", type=int, default=5)
    ap.add_argument("--max-videos", type=int, default=20)
    ap.add_argument("--min-moves", type=int, default=30)
    ap.add_argument("--min-sec", type=int, default=120)
    ap.add_argument("--max-sec", type=int, default=1500)
    ap.add_argument("--export", default="dataset_auto")
    a = ap.parse_args()

    have = {os.path.splitext(os.path.basename(p))[0] for p in glob.glob("calib/*.json")}
    have |= {os.path.splitext(os.path.basename(p))[0] for p in glob.glob("sample/yt/*.mp4")}
    cands = [c for c in search(QUERIES, a.per_query, a.min_sec, a.max_sec) if c[0] not in have][: a.max_videos]
    print(f"{len(cands)} ứng viên mới")
    kept = []
    for vid, dur, title, q in cands:
        print(f"== {vid} {dur // 60}:{dur % 60:02d} {title} | {q}", flush=True)
        try:
            path, meta = fetch.fetch(f"https://www.youtube.com/watch?v={vid}", max_height=720)
        except Exception as e:
            print(f"  tải lỗi: {str(e)[:100]}")
            continue
        r = subprocess.run([sys.executable, os.path.join(os.path.dirname(__file__), "ingest.py"), path,
                            "--max-sec", "60", "--step", "2", "--export", a.export],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        tail = [ln for ln in r.stdout.splitlines() if "frame" in ln and "nước" in ln]
        n_moves, n_resync = moves_of(vid)
        if n_moves >= a.min_moves:
            kept.append((vid, n_moves, n_resync))
            print(f"  GIỮ: {n_moves} nước, {n_resync} resync | {tail[-1] if tail else ''}")
        else:
            n = discard(vid, a.export)
            print(f"  loại: {n_moves} nước (xoá {n} crop) | {tail[-1] if tail else r.stdout.strip().splitlines()[-1] if r.stdout.strip() else r.stderr.strip()[-120:]}")
    print("== giữ lại:", kept)


if __name__ == "__main__":
    main()
