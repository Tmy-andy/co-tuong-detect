# Pick a random benchmark set of YouTube xiangqi videos, disjoint from the CNN training videos, and download them
import argparse, glob, json, os, random, re, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
import yt_dlp

QUERIES = [
    "cờ tướng hay", "cờ tướng khai cuộc", "cờ tướng tàn cuộc", "cờ tướng bàn cờ thật", "cờ tướng online", "cờ tướng shorts",
    "象棋 实战", "象棋 布局", "象棋 残局 实战", "天天象棋 对局", "xiangqi game", "chinese chess game",
]


def training_ids():
    # Video ids that contributed crops to dataset_auto or were harvested before
    ids = set()
    for f in glob.glob("dataset_auto/*/*.png"):
        ids.add(re.sub(r"_[0-9.]+_.*$", "", os.path.basename(f)))
    for f in glob.glob("bench*/videos.json"):
        ids.update(v["id"] for v in json.load(open(f, encoding="utf-8"))["videos"])
    for f in glob.glob("sample/yt/*.mp4") + glob.glob("calib/*.json"):
        ids.add(os.path.basename(f).split(".")[0].removeprefix("yt_").split("_480")[0])
    return ids


def search(per_query, min_sec, max_sec, queries):
    out = {}
    opts = dict(quiet=True, no_warnings=True, skip_download=True, extract_flat=True,
                extractor_args={"youtube": {"player_client": ["android"]}})
    with yt_dlp.YoutubeDL(opts) as ydl:
        for q in queries:
            try:
                info = ydl.extract_info(f"ytsearch{per_query}:{q}", download=False)
            except Exception as e:
                print(f"  search '{q}' failed: {str(e)[:80]}")
                continue
            for e in info.get("entries") or []:
                d = e.get("duration") or 0
                if min_sec <= d <= max_sec and e["id"] not in out:
                    out[e["id"]] = dict(id=e["id"], sec=int(d), title=(e.get("title") or "")[:80], query=q)
    return list(out.values())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=20)
    ap.add_argument("--seed", type=int, default=2026)
    ap.add_argument("--per-query", type=int, default=15)
    ap.add_argument("--extra", nargs="*", default=[], help="additional search queries")
    ap.add_argument("--min-sec", type=int, default=60)
    ap.add_argument("--max-sec", type=int, default=900)
    ap.add_argument("--out", default="bench")
    ap.add_argument("--jobs", type=int, default=4, help="parallel downloads")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    skip = training_ids()
    cands = sorted((c for c in search(a.per_query, a.min_sec, a.max_sec, QUERIES + a.extra) if c["id"] not in skip), key=lambda c: c["id"])
    print(f"{len(cands)} candidates after removing {len(skip)} known ids")
    picked = random.Random(a.seed).sample(cands, min(a.n, len(cands)))
    vdir = os.path.join("sample", os.path.basename(a.out))
    os.makedirs(vdir, exist_ok=True)
    def download(c):
        path = os.path.join(vdir, c["id"] + ".mp4")
        # Same stream choice as the app: shorter side <= 480, H.264; the android client when web is refused (403)
        for client in ("web", "android"):
            if os.path.exists(path):
                break
            subprocess.run([sys.executable, "-m", "yt_dlp", "-q", "--no-warnings", "-f", "bv*[ext=mp4][vcodec^=avc1]",
                            "-S", "res:480", "--extractor-args", f"youtube:player_client={client}",
                            "-o", path, f"https://www.youtube.com/watch?v={c['id']}"])
        c["video"] = path.replace(os.sep, "/")
        print(f"  {c['id']} {c['sec']:4d}s {'ok' if os.path.exists(path) else 'FAILED'}  {c['title']}", flush=True)

    with ThreadPoolExecutor(a.jobs) as ex:
        list(ex.map(download, picked))
    picked = [c for c in picked if os.path.exists(c["video"])]
    json.dump(dict(seed=a.seed, queries=QUERIES + a.extra, videos=picked), open(os.path.join(a.out, "videos.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
