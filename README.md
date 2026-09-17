# co-tuong-detect

App Android nhận diện nước đi cờ tướng từ video, phát lại trên bàn cờ trong app và xuất video replay.

## Mục tiêu
- Input: video bàn cờ thật (quay camera, mọi góc) hoặc screen record app/web cờ tướng.
- Output: danh sách nước đi → replay trong app → export MP4.
- Xử lý hoàn toàn on-device, không cần server.

## Trạng thái
Giai đoạn 0 xong, giai đoạn 1 gần xong: prototype Python (`proto/`) nhận link YouTube → tự căn lưới → nhận diện nước đi (kNN theo video hoặc CNN 19 kiểu bàn); chưa có code Android.
Kiến trúc, stack, các giai đoạn, kết quả và việc tiếp theo: [PLAN.md](PLAN.md).

## Cấu trúc

| Đường dẫn | Nội dung |
|---|---|
| `PLAN.md` | Kế hoạch chi tiết + kết quả từng giai đoạn |
| `proto/` | Prototype Python: `fetch.py` link YouTube → mp4, `ingest.py` link → nhãn, `calib.py` căn lưới (`--auto`/`--gui`), `autogrid.py`, `run.py` video → nước đi, `board.py` luật cờ, `classify.py` (kNN + CNN), `moves.py`, `occlusion.py`, `train.py` |
| `models/` | CNN phân loại ô (`cell_cnn.pt`, `.onnx`, `classes.json`) |
| `calib/` | Lưới đã căn cho từng video mẫu (`<tag>.json`) |
| `out/`, `dataset_auto/` | Sinh ra khi chạy: nước đi JSON, crop có nhãn — không đưa lên git |
| `real_time_test.py`, `AdjustCameraLocation.py` | Code gốc từ Chinese-Chess, chỉ để tham khảo thuật toán |
| `CNN_Classification_Model/` | Script train CNN gốc (Keras) |
| `Dataset/` | 384 ảnh quân cờ gốc, 15 lớp (14 quân + ô trống) — dùng làm seed dataset |
| `h5_file/new_model_v2.h5` | Model gốc, không dùng lại |
| `Sources/` | Ảnh/video minh họa của repo gốc |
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
.venv\Scripts\python proto\calib.py video.mp4 --auto                        # chỉ tự căn lưới (thêm --gui để chỉnh tay)
.venv\Scripts\python proto\calib.py video.mp4 --frame 0 --gui               # kéo 4 góc, s = snap, Enter = lưu
.venv\Scripts\python proto\run.py calib\2.json --show --debug              # → out\2.moves.json, cửa sổ xem trực tiếp
.venv\Scripts\python proto\run.py calib\2.json --model models              # dùng CNN thay kNN
.venv\Scripts\python proto\train.py --final                                 # train CNN từ dataset_auto\
```
Video bắt đầu giữa ván: thêm `ref_state` (10 dòng × 9 ký tự, theo hướng nhìn) vào file calib. Hướng dẫn chi tiết 2 cửa sổ chạy thử: [HUONG_DAN_CHAY_THU.md](HUONG_DAN_CHAY_THU.md).

## Nguồn
Khởi đầu từ [zhwuer/Chinese-Chess](https://github.com/zhwuer/Chinese-Chess): nhận diện nước đi bằng frame diff + HoughCircles + CNN phân loại quân.
Phần nào được tái dụng, phần nào bỏ: xem mục 2 trong [PLAN.md](PLAN.md).
