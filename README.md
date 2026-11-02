# co-tuong-detect

App Android nhận diện nước đi cờ tướng từ video, phát lại trên bàn cờ trong app và xuất video replay.

## Mục tiêu
- Input: video bàn cờ thật (quay camera, mọi góc) hoặc screen record app/web cờ tướng.
- Output: danh sách nước đi → replay trong app → export MP4.
- Xử lý hoàn toàn on-device, không cần server.

## Trạng thái
Giai đoạn 0–3 xong. Prototype Python (`proto/`) nhận link YouTube → tự căn lưới → nhận diện nước đi (kNN theo video hoặc CNN) và sinh dữ liệu train. App Android (`android/`) chạy end-to-end trên máy: link YouTube/file → kéo 4 góc + snap → nhận diện bằng CNN ONNX → phát lại trên bàn cờ (biên bản ký pháp WXF, chỉnh tốc độ) → tải video MP4 → đi lại ván trên app Cờ Tướng ohvui (chế độ Hai Người Chơi) kèm quay màn hình ([docs/auto-ohvui.md](docs/auto-ohvui.md)).
Kết quả kiểm thử và các vòng cải tiến: [bench/REPORT.md](bench/REPORT.md).

## Cấu trúc

| Đường dẫn | Nội dung |
|---|---|
| `bench/`, `bench2/`, `train3/` | Bộ video YouTube ngẫu nhiên để kiểm thử, `bench/REPORT.md` ghi kết quả |
| `proto/` | Prototype Python: `fetch.py` link YouTube → mp4, `ingest.py` link → nhãn, `harvest.py` tự tìm video, `calib.py` căn lưới (`--auto`/`--gui`), `autogrid.py`, `run.py` video → nước đi, `board.py` luật cờ, `classify.py` (kNN + CNN), `moves.py`, `occlusion.py`, `train.py` |
| `android/` | App Android: `core/` (luật, theo dõi nước đi, ký pháp WXF — Kotlin thuần, có test), `app/` (tải video, nhận diện, replay, xuất MP4, đi lại trên ohvui qua Trợ năng + quay màn hình) |
| `tools/` | `setup_android.ps1` cài toolchain, `build_android.ps1` build/cài APK lên LDPlayer, `serve_apk.py` phát APK qua mạng LAN cho điện thoại |
| `web/` | Trang tải APK tĩnh (deploy Netlify): `index.html`, `logo.png`, `co-tuong.apk` (build copy vào, không đưa lên git) |
| `models/` | CNN phân loại ô (`cell_cnn.pt`, `.onnx`, `classes.json`) |
| `calib/` | Lưới đã căn cho từng video mẫu (`<tag>.json`) |
| `out/`, `dataset_auto/` | Sinh ra khi chạy: nước đi JSON, crop có nhãn — không đưa lên git |
| `sample/` | Video mẫu để test — giữ ở local, không đưa lên git |

## Video mẫu (`sample/`)
- `sample/app-rec/`: screen record app cờ tướng.
- `sample/real/`: bàn cờ thật. Tên file ghi đặc điểm của video:
  - `thang` / `nghieng`: góc quay thẳng từ trên xuống / xiên
  - `cotay`: có tay che bàn
  - `rung`: camera rung
  - `khuat`: có góc bàn nằm ngoài khung hình
  - `bayco`: quân bị đụng bay rồi đặt lại
  - `che`: bàn bị che hẳn một lúc

## Chạy prototype
```
python -m venv .venv
.venv\Scripts\python -m pip install opencv-python numpy yt-dlp
.venv\Scripts\python -m pip install torch --index-url https://download.pytorch.org/whl/cpu && .venv\Scripts\python -m pip install onnx   # chỉ cần cho CNN
set PYTHONUTF8=1
.venv\Scripts\python proto\ingest.py https://www.youtube.com/watch?v=...   # tải → tự căn lưới → nước đi → nhãn
.venv\Scripts\python proto\harvest.py --max-videos 20                    # tự tìm YouTube, giữ video ≥30 nước
.venv\Scripts\python proto\calib.py video.mp4 --auto                        # chỉ tự căn lưới (thêm --gui để chỉnh tay)
.venv\Scripts\python proto\calib.py video.mp4 --frame 0 --gui               # kéo 4 góc, s = snap, Enter = lưu
.venv\Scripts\python proto\run.py calib\2.json --show --debug              # → out\2.moves.json, cửa sổ xem trực tiếp
.venv\Scripts\python proto\run.py calib\2.json --model models              # dùng CNN thay kNN
.venv\Scripts\python proto\train.py --final                                 # train CNN từ dataset_auto\
```
Video bắt đầu giữa ván: thêm `ref_state` (10 dòng × 9 ký tự, theo hướng nhìn) vào file calib.

## Nguồn
Khởi đầu từ [zhwuer/Chinese-Chess](https://github.com/zhwuer/Chinese-Chess): nhận diện nước đi bằng frame diff + HoughCircles + CNN phân loại quân.
