# Tải video từ link YouTube về file mp4 local (chỉ luồng video, không audio, không cần ffmpeg)
import argparse, os, re, sys
import yt_dlp


def fetch(url, out_dir="sample/yt", max_height=1080, clients=("web", "android")):
    # Thử client web trước; bị chặn "not a bot" thì fallback client android (thường chỉ có 360p)
    os.makedirs(out_dir, exist_ok=True)
    last = None
    for client in clients:
        opts = dict(
            format=f"bestvideo[ext=mp4][vcodec^=avc1][height<={max_height}]/bestvideo[ext=mp4][height<={max_height}]/best[ext=mp4]/best",
            outtmpl=os.path.join(out_dir, "%(id)s.%(ext)s"),
            quiet=True, noprogress=True, no_warnings=True,
            extractor_args={"youtube": {"player_client": [client]}},
        )
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=True)
                path = ydl.prepare_filename(info)
            return path, dict(id=info.get("id"), title=info.get("title"), duration=info.get("duration"),
                              width=info.get("width"), height=info.get("height"), fps=info.get("fps"), client=client)
        except yt_dlp.utils.DownloadError as e:
            last = e            # web bị chặn (not a bot / không có format) -> thử client kế
    raise last


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("url")
    ap.add_argument("--out", default="sample/yt")
    ap.add_argument("--max-height", type=int, default=1080)
    a = ap.parse_args()
    path, meta = fetch(a.url, a.out, a.max_height)
    print(path)
    print(meta)


if __name__ == "__main__":
    main()
