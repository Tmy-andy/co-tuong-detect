# Run auto-calibration + recognition on every benchmark video; results go to bench/calib and bench/out
import json, os, shutil, subprocess, sys, time

PY = sys.executable
B = os.environ.get("BENCH", "bench")    # benchmark folder: videos.json, calib/, out/


def main():
    vids = json.load(open(f"{B}/videos.json", encoding="utf-8"))["videos"]
    os.makedirs(f"{B}/calib", exist_ok=True)
    os.makedirs(f"{B}/out", exist_ok=True)
    only = set(sys.argv[1:])
    for v in vids:
        if only and v["id"] not in only:
            continue
        tag, cal = v["id"], f"{B}/calib/{v['id']}.json"
        t0 = time.time()
        if not os.path.exists(cal):
            r = subprocess.run([PY, "proto/calib.py", v["video"], "--auto", "--out", f"{B}/calib"], capture_output=True, text=True)
            if not os.path.exists(cal):
                print(f"{tag}: calibration failed ({(r.stdout + r.stderr).strip().splitlines()[-1:]})", flush=True)
                continue
        r = subprocess.run([PY, "proto/run.py", cal, "--model", "models", "--start", "0", "--dump-states"], capture_output=True, text=True)
        with open(f"{B}/out/{tag}.log", "w", encoding="utf-8") as fh:
            fh.write(r.stdout + r.stderr)
        for ext in ("moves.json", "states.jsonl"):
            src = f"out/{tag}.{ext}"
            if os.path.exists(src):
                shutil.copy(src, f"{B}/out/{tag}.{ext}")
        d = json.load(open(f"{B}/out/{tag}.moves.json", encoding="utf-8"))
        print(f"{tag}: {len(d['moves'])} moves, {len(d['events'])} resync, {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
