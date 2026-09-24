# Kế hoạch: App Android nhận diện cờ tướng từ video

## 1. Mục tiêu
- Input: video bàn cờ thật (camera, mọi góc) hoặc screen record app/web cờ tướng.
- Output: danh sách nước đi → replay trên bàn cờ trong app → export MP4.
- Xử lý hoàn toàn on-device, không server.

## 2. Tái dụng từ repo Chinese-Chess

| Thành phần | Dùng lại? | Ghi chú |
|---|---|---|
| Taxonomy 15 lớp (14 quân + `grid` trống) | Có | Giữ nguyên tên lớp |
| Logic diff state → nước đi, check luật (`savePath`, `CalculateTrace`) | Ý tưởng | Viết lại Kotlin, mở rộng luật đầy đủ |
| Dataset 384 ảnh | Không | Một bàn, một ánh sáng — thay bằng `dataset_auto/` (auto-label từ video) |
| `new_model_v2.h5` | Không | Input 56×56, dataset quá nhỏ, `predict_classes` đã bị bỏ ở TF2 |
| HoughCircles bán kính cố định 18px | Không | Không chịu được góc xiên / scale khác |
| MySQL, `Test_Image`, camera IP, `AdjustCameraLocation.py` | Không | |
| `cnn_model.py` | Không | Thay bằng `proto/train.py` (PyTorch) |

Code, model và ảnh gốc (`real_time_test.py`, `AdjustCameraLocation.py`, `CNN_Classification_Model/`, `h5_file/`, `Sources/`, `Dataset/`) đã xoá khỏi thư mục làm việc ngày 2026-09-24; bản cũ còn trong lịch sử git.

## 3. Pipeline

```
Video → decode frame (~4 fps)
      → xác định 4 góc bàn
      → perspective warp về ảnh chuẩn (900×1000, lưới 9×10)
      → crop 90 giao điểm (64×64)
      → CNN ONNX 16 lớp (15 + `unknown` = ô bị che), batch 90
      → board state (90 ô)
      → lọc state ổn định (N frame liên tiếp giống nhau → loại frame tay che)
      → diff với state đã commit → suy ra nước đi → validate luật
      → move list → replay UI → render MP4
```

### 3.1 Xác định lưới bàn cờ
- v1: người dùng tua tới frame thấy rõ bàn, kéo 4 góc của lưới 9×10 overlay cho khớp. Góc được phép nằm ngoài khung hình (xử lý `khuat`). Homography tính từ 4 góc lưới.
- Video tĩnh (`thang`, `nghieng` không rung): một homography dùng cho cả video.
- Video `rung`: track homography mỗi frame bằng feature matching (ORB + RANSAC) trên texture bàn so với frame tham chiếu; mất track → giữ homography cũ, cho người dùng chỉnh lại.
- v2: model keypoint tự detect góc/giao điểm → bỏ bước kéo tay.

### 3.2 Classifier
- Input 64×64 RGB, 15 lớp. MobileNetV3-Small hoặc CNN nhỏ 4 conv. Mục tiêu < 2 MB, < 5 ms/ô CPU.
- Bàn thật + bàn số: train chung một model, augment mạnh (rotation, color jitter, blur, scale, perspective).
- Phải phủ biến thể chữ: 車/俥, 馬/傌, 象/相, 士/仕, 將/帥, 卒/兵, 砲/炮, font thư pháp lẫn font in, chữ đỏ/đen trên nền trắng/kem/gỗ.
- Góc `nghieng` với quân dày: mặt quân (chữ) lệch khỏi giao điểm sau khi warp. Crop ô rộng hơn (1.4× bước lưới) và train bằng chính data warp từ video nghiêng để model tự học độ lệch.
- Auto-label: frame đầu ván ở thế khởi đầu → 32 crop có nhãn + 58 crop trống, không cần label tay. Mỗi video mới cho thêm 90 mẫu miễn phí.

### 3.3 Suy ra nước đi
- Đi thường: đúng 1 ô mất quân X + 1 ô trống thành X.
- Ăn quân: 1 ô mất quân X + 1 ô đổi từ Y sang X.
- Validate bằng move generator đầy đủ: cản chân mã, cản mắt tượng, pháo phải nhảy đúng 1 quân, tướng/sĩ trong cung, tướng không đối mặt, đúng lượt.
- Diff > 2 ô hoặc nước không hợp lệ → coi frame nhiễu, giữ state cũ. Xử lý luôn `che`, `cotay`, `bayco` (quân bay rồi đặt lại → state quay về như cũ → không có nước đi).
- Resync: state ổn định lâu (> T giây) nhưng không giải thích được bằng 1 nước → thử tìm chuỗi 2–3 nước hợp lệ từ state đã commit tới state mới (nước đi bị mất khi bàn bị che). Không tìm được → đánh dấu điểm cần người dùng sửa tay.
- Không giả định ván bắt đầu từ thế khởi đầu: replay bắt đầu từ state ổn định đầu tiên nhận diện được.

### 3.4 Replay + export MP4
- Bàn cờ vẽ bằng `android.graphics` (`BoardRenderer`), màn hình Compose và video xuất ra dùng chung một hàm vẽ.
- Animation: quân trượt theo quãng đường (220 ms + 55 ms/ô, FastOutSlowIn), quân bị ăn mờ ở 15% cuối; lùi/tua/chọn nước thì hiện thẳng thế cờ. Tốc độ 0,25×–3×.
- Biên bản theo ký pháp WXF (`core/Notation.kt`): `1. C2=5 H8+7`, hai quân cùng cột dùng `+`/`-`, ≥3 tốt cùng cột đánh số.
- Export: render từng frame ra Bitmap → I420 → `MediaCodec` H.264 (ghi qua `getInputImage`, tự đặt pts) → `MediaMuxer` → `Movies/CoTuong/` (Android ≤ 9: thư mục riêng của app). 720×880, 30 fps, theo tốc độ đang chọn.
- Không dùng MediaProjection (screen record): cần permission runtime, chất lượng phụ thuộc màn hình, không chạy nền được.

## 4. Stack
- Kotlin + Jetpack Compose, minSdk 26.
- Lấy video: NewPipeExtractor + OkHttp (YouTube, trên máy) hoặc file chọn từ máy.
- Decode video: `MediaCodec` tuần tự trên luồng riêng; `MediaMetadataRetriever` chỉ cho frame xem trước.
- Warp: homography 4 góc, lấy mẫu 90 ô thẳng từ YUV — chưa cần OpenCV.
- Inference: ONNX Runtime Android + NNAPI, chạy thẳng `cell_cnn.onnx` (bỏ bước TFLite).
- Export: `MediaCodec` + `MediaMuxer`.
- Training (desktop): Python, PyTorch → ONNX.
- OpenCV Android SDK chỉ thêm khi cần auto corner detection cổ điển.

## 5. Giai đoạn

| Giai đoạn | Việc | Đầu ra | Trạng thái |
|---|---|---|---|
| 0. Prototype Python | Pipeline mục 3 trên desktop với video thật, chạm 4 góc thủ công | Xác nhận khả thi, số accuracy, move list từ video mẫu | Xong (mục 9) |
| 1. Dataset + model | Thu video, auto-label, train, export ONNX | `cell_cnn.onnx` + accuracy theo từng domain | Xong (mục 10); `harvest.py` chạy tiếp để thêm bàn thật |
| 2. App core | Import video, chọn góc, inference, move list | APK chạy end-to-end (chưa export) | Xong v1 (mục 11) |
| 3. Replay + export | Board UI, animation, MP4 | APK hoàn chỉnh | Xong (mục 11) |
| 4. Auto corner (tùy chọn) | Keypoint model | Bỏ bước chạm tay | Chưa |

Giai đoạn 0 làm trước Android: vòng lặp thử nghiệm nhanh hơn nhiều lần và tận dụng được code Python của repo.

## 6. Rủi ro
- Dữ liệu là bottleneck lớn nhất. Cần tối thiểu ~20–30 video bàn thật (nhiều bàn, ánh sáng, góc) + ~10 video app số. Thiếu data thì model chỉ đúng trong điều kiện train.
- Tay che / quân cầm lơ lửng: lọc bằng state ổn định, nhưng nước đi nhanh hơn khoảng sample có thể bị mất → sample ≥ 4 fps.
- Cầm tay rung mạnh: v1 (chạm góc + track) có thể trôi, cần v2 keypoint.
- Hiệu năng: 90 ô × 4 fps = 360 inference/s → batch 90 một lần, ước ~20–40 ms/frame CPU điện thoại tầm trung. Chấp nhận được.

## 7. Giả định
- Không cần nhận diện đồng hồ, không cần audio.
- Một ván / một video.
- Video có thể có menu/intro/subtitle/UI xung quanh; người dùng tua tới frame thấy bàn để căn lưới, phần ngoài lưới bị bỏ qua.
- Auto-label chỉ áp dụng cho video bắt đầu từ thế khởi đầu (5/8 sample hiện có).

## 8. Sample hiện có (`sample/`)

Quy ước tên: `nghieng`/`thang` góc quay · `cotay` tay che · `rung` camera rung · `khuat` góc bàn ngoài khung · `bayco` quân bị đụng bay rồi đặt lại · `che` bàn bị che hẳn một lúc.

| File | Kích thước | Dài | Đặc điểm | Ưu tiên |
|---|---|---|---|---|
| app-rec/1.mp4 | 576×1280 | 31 s | App có menu intro, bàn chiếm một phần màn, UI xung quanh | v1 |
| app-rec/2.mp4 | 1080×1920 | 46 s | Shorts, bàn full width, highlight ô chọn | v1 |
| app-rec/3.mp4 | 480×632 | 34 s | App nền đá, quân có bóng 3D, chữ 俥傌 | v1 |
| real/sample-thang-cotay.mp4 | 1280×720 | 9.6 min | Top-down sạch, viền đen 2 bên, quân dẹt | v1 — dễ nhất |
| real/sample-thang-cotay-2.mp4 | 720×1280 | 52 s | Top-down, text overlay trên, tay áo hồng | v1 |
| real/sample-nghieng-cotay-khuat-bayco.mp4 | 720×1280 | 52 s | Xiên ~45°, cạnh phải sát mép khung, subtitle | v1 |
| real/sample-nghieng-cotay-khuat-che.mp4 | 1080×1920 | 29 s | Xiên, bàn vải xanh, 2 cạnh bên sát mép, có lúc bị che | v1 |
| real/sample-nghieng-cotay-rung.mp4 | 640×360 | 23 min | Xiên nhìn từ cạnh bàn (bàn xoay 90°), rung, quân dày, đồng hồ, độ phân giải thấp | v2 |

Video `rung` cần đủ 3 thứ chưa có ở v1: track homography mỗi frame, model chịu được quân dày nhìn xiên ở 640×360, và tự nhận hướng bàn. Làm sau khi 7 video kia chạy ổn.

## 9. Kết quả giai đoạn 0 (prototype Python, `proto/`)

Pipeline đã chạy end-to-end trên 7/8 video: căn lưới 4 góc + snap tự động → warp → Hough tìm đĩa (bán kính bó quanh R tham chiếu, bù offset quân dày) → màu theo mực/đĩa → loại quân bằng kNN vùng chữ (template từ frame mẫu của chính video) → ô không rõ (tay che) làm wildcard → suy chuỗi ≤4 nước hợp lệ → resync có nhận diện quay về thế cũ.

| Video | Nước | Resync | Ghi chú |
|---|---|---|---|
| app-rec/1 | 5 | 0 | |
| app-rec/2 | 25 | 0 | state cuối khớp video |
| app-rec/3 | 10 | 5 | đĩa gỗ cùng màu, mực nâu/đỏ khó tách |
| real/thang-cotay | 69 | 8 | 9.6 phút; 2 resync là "quay về thế cũ" của video phân tích (đúng); state cuối khớp video |
| real/thang-cotay-2 | 22 | 1 | |
| real/nghieng-khuat-bayco | 13 | 7 | blitz ~1 nước/giây, tay che liên tục |
| real/nghieng-khuat-che | 3 | 5 | vải nhăn, mực đỏ nhạt, tay luôn ở gần bàn |

Kết luận: kiến trúc đúng; điểm nghẽn là **classifier** (kNN template + quy tắc màu thủ công) và **phát hiện che**. Cả hai đều là việc của model huấn luyện ở giai đoạn 1. Các cơ chế tracker (wildcard, k-ply, resync theo lịch sử) giữ nguyên sang Kotlin.

Đã có sẵn cho giai đoạn 1: `proto/run.py --export` xuất crop 64×64 có nhãn từ các state đã commit (nhãn sạch vì đã qua kiểm tra luật) → `dataset_auto/`, ~21.8k crop, 15 lớp, 6 kiểu bàn.

## 10. Giai đoạn 1 — trạng thái

Đầu vào đổi thành **link YouTube** (`proto/fetch.py`, yt-dlp, chỉ tải luồng video ≤1080p, không cần ffmpeg).

Đã làm:
- `proto/autogrid.py` — tự căn lưới: LSD → 2 chùm đường → điểm tụ → khử phối cảnh → ứng viên lưới từ chu kỳ vị trí quân + chu kỳ biên → chấm điểm theo hoa văn bàn (10 ngang, cột bị sông cắt, chéo cung, phạt lòng sông và nửa ô ngoài biên) + đĩa quân rơi đúng giao điểm → refine. Kết quả trên 7 video mẫu: **5/7 đúng** (≤8 px), 2 video nghiêng+khuất sai (bayco 56 px, che hỏng) → vẫn kéo tay. Dùng: `calib.py --auto` (quét vài frame, chọn frame điểm cao nhất).
- `proto/ingest.py` — link/file → tự căn lưới ở frame có **thế khởi đầu** (kiểm tra bằng Hough 32 quân) → chạy pipeline → export nhãn. Chỉ dùng được với video bắt đầu từ thế khởi đầu, camera/app tĩnh.
- `proto/train.py` + `classify.CnnClassifier` + `run.py --model` — CNN 4 block (~200k tham số), 16 lớp (15 + `unknown` = ô bị che), augment xoay 360°/scale/màu/mờ. Data: `dataset_auto/` từ 7 video mẫu (~10k crop sau cân bằng).

Vòng data thứ 2 (2026-09-16/17): người dùng gửi 23 link YouTube. YouTube chặn "not a bot" với client web sau vài chục lượt tải → `fetch.py` fallback client `android` (chỉ 360p). Kết quả `ingest`: 9/23 vào pipeline ngay (có thế khởi đầu trong 120 s đầu), 14 video bắt đầu giữa ván/intro dài → quét mở rộng cả video.

Sửa quan trọng trong vòng này:
- Màu quân **thích nghi theo video** (`classify.ColorModel`): centroid đặc trưng màu mực/đĩa của 2 bên học từ frame thế khởi đầu, phân loại bằng centroid gần nhất; heuristic cố định chỉ còn dùng để biểu quyết bên nào đỏ. Lý do: ngưỡng cố định không thể đúng cho mọi bộ quân (mực nâu trên gỗ sáng, đĩa xám chữ trắng, hai bên cùng bộ chữ khác màu...).
- Chỉ xuất nhãn từ state đã đi ≥ 3 nước hợp lệ kể từ resync gần nhất (tránh nhiễu nhãn ở video giảng bài nhảy thế).

kNN pipeline sau sửa (nước/resync): 1: 5/0 · 2: 25/0 · 3: 14/4 · thang: 66/7 · thang-2: 22/1 · bayco: 14/5 · che: 9/4 · xfX: 150/14 · 63It: 103/4 · O4x: 72/9 · 4y8k: 19/0 · OkJ7: 41/0 · cUQK: 37/0 · jqp5: 47/0 · RD_t: 104/0 · 67-e: 33/8.

Dataset sau vòng 2: 16 video, ~80k crop (29.5k sau cân bằng), 16 lớp.

Số đo CNN (giữ lại 2 video để đo, train 25 epoch):

| Video giữ lại | Vòng 1 (6 video) | Vòng 2 (14 video) |
|---|---|---|
| app-rec/3 (accuracy ô) | 86% | **100%** |
| thang-cotay-2 (accuracy ô) | 60% | **77.8%** |
| app-rec/3 chạy end-to-end bằng CNN | 0 nước | **23 nước / 0 resync** (kNN: 14/4) |
| thang-cotay-2 end-to-end bằng CNN | 0 nước | 0 nước |

Kết luận vòng 2: CNN đã **vượt kNN trên kiểu app chưa từng thấy**; bàn thật vẫn thiếu data (đa số link là app).

Vòng 3 (2026-09-17): 13 video không có thế khởi đầu → `ingest.py` fallback chạy **CNN cho cả video** (không cần template). 3 video dài ra nhãn: `e7zO` 168 nước/0 resync, `bMun` 249/0, `IVJq` (bàn thật, tay che 25% frame) 150/2 → +69k crop. 8 shorts 360p overlay dày: 0 nước (Hough chỉ thấy 8–13 quân, lưới sai); 2 shorts không dò được lưới. Nới điều kiện lập state đầu tiên (vote 12 frame, chấp nhận ≤2 ô không rõ) để CNN chạy được khi tay che rải rác.

Dataset sau vòng 3: **19 video, ~146k crop** (43k sau cân bằng), 16 lớp. Model final: `models/cell_cnn.pt` + `.onnx` (665 KB).

| Đo (holdout 3 video, 25 epoch) | Accuracy ô | End-to-end bằng model holdout |
|---|---|---|
| app-rec/3 | 100% | 23 nước / 0 resync (kNN 14/4) |
| IVJq (bàn thật, chưa học) | 95.5% | **139 nước / 29 resync** (kNN: không chạy được vì không có thế khởi đầu) |
| thang-cotay-2 (kem trên kem) | 72% | 0 nước (kNN 22/1) |

Model final trên 7 video mẫu (nước/resync, so với kNN): 1: 5/0 (5/0) · 2: 25/0 (25/0) · 3: 23/0 (14/4) · thang: 70/6 (66/7) · thang-2: 21/1 (22/1) · bayco: 22/3 (14/5) · che: 0 (9/4).

Kết luận vòng 3: CNN ngang hoặc hơn kNN ở 6/7 video mẫu và chạy được video giữa ván; kNN vẫn cần cho kiểu bàn CNN chưa học (thang-2, che). Hybrid giữ nguyên: có thế khởi đầu → kNN theo video, không có → CNN; về lâu dài CNN thay hẳn khi đủ kiểu bàn thật.

Vòng 4 (2026-09-17): `proto/harvest.py` tự tìm YouTube theo từ khoá bàn thật → tải → ingest → giữ video ≥30 nước (video kém giữ file, xoá crop). Lượt đầu 11 ứng viên: giữ 2 (`zQ8` 116 nước, `Cj1` 192 nước); 3 video "街头象棋" (bàn vải trải sàn, góc quay sát mặt bàn, tràn khung, quân xa ~15 px) → tự căn lưới sai, 0 nước — nhóm v2; 5 video bị YouTube chặn bot (chặn theo IP, hết sau vài giờ). Thêm: state đầu bỏ qua dải biên bị khuất (cột/hàng ngoài cùng ngoài khung) → video app cắt mất một cột từ 0 lên 40 nước/6 resync.

Holdout với 21 video (3 giữ lại): app 3 **99.8%**, IVJq bàn thật **97.4%**, thang-2 **76.6%** (nhầm chủ yếu quân → `unknown`, tức thiếu tự tin chứ không sai loại). Model final 21 video: `models/cell_cnn.pt` + `.onnx`.

## 11. Giai đoạn 2–3 — app Android (bắt đầu 2026-09-17)

Quyết định: sang giai đoạn 2 vì nhận diện đã đủ để xây app quanh nó; rủi ro chưa lộ nằm ở phía thiết bị. Data engine (`harvest.py`) chạy song song bất cứ lúc nào.

Stack: Kotlin + Jetpack Compose, minSdk 26, **ONNX Runtime Android** (chạy thẳng `cell_cnn.onnx`, bỏ bước TFLite), NewPipeExtractor + OkHttp lấy luồng YouTube trên máy, `MediaMetadataRetriever` đọc frame, `Matrix.setPolyToPoly` warp phối cảnh. Toolchain portable không cần admin: `tools/setup_android.ps1` (JDK 17, cmdline-tools + platform 35, Gradle 8.10.2 vào `%LOCALAPPDATA%\Android`); build/cài lên LDPlayer: `tools/build_android.ps1 -Install`.

Cấu trúc `android/`:
- `core/` — Kotlin thuần: `Board.kt` (luật, port 1:1 `board.py`), `MoveTracker.kt` (port `moves.py`, thêm `timeline` = thế cờ sau từng nước/resync cho replay), `Notation.kt` (ký pháp WXF), `Geometry.kt` (lưới chuẩn + homography DLT). Test `GoldenTrackerTest`: replay chuỗi state Python (`run.py --dump-states`) phải ra đúng move list + timeline khớp state cuối; test WXF.
- `app/` — `Source.kt` (YouTube + frame), `Vision.kt` (warp, CNN ONNX, snap), `Pipeline.kt`, `Replay.kt` (bàn cờ, phát lại, tốc độ, biên bản WXF), `Export.kt` (xuất MP4), `MainActivity.kt` (link/file → kéo 4 góc + snap → chạy → phát lại/tải video).

Chưa có trong app: gate che theo frame, bù offset quân dày, tự căn lưới.

Tối ưu tốc độ (2026-09-23), đo trên LDPlayer x86 với `sample/app-rec/2.mp4` (46 s):

| Bước | Tốc độ | Ghi chú |
|---|---|---|
| Bản đầu: `MediaMetadataRetriever.getFrameAtTime` mỗi frame + warp bitmap + CNN 90 ô | 0,08× | seek phải giải mã lại từ keyframe |
| Giải mã tuần tự MediaCodec | 0,6× | |
| Lấy mẫu 90 ô thẳng từ YUV qua bảng pixel dựng sẵn (4 góc cố định) | 0,6× → lấy mẫu 240 ms còn 4 ms | CNN thành nút thắt |
| CNN chỉ chạy lại ô có pixel đổi + NNAPI | ~1,0× | CNN 950 ms → 85 ms |
| Giải mã chạy luồng riêng, chồng lấn với CNN | **1,2×** | còn lại: chờ giải mã 110 ms/frame |

Kết quả nhận diện không đổi: 25 nước / 0 resync, khớp đúng bản Python. Tải video: 480p + 4 luồng Range song song (YouTube bóp băng thông theo từng kết nối).

UX căn lưới: kính lúp phóng 3× khi kéo góc, thả tay tự snap, chip TL/TR/BR/BL + nút mũi tên chỉnh từng 2 px.

Giai đoạn 3 (2026-09-24): replay + xuất MP4 như mục 3.4; log nước đi lúc đang chạy đã ẩn, chỉ còn biên bản WXF. Đo trên LDPlayer với `app-rec/2.mp4` (25 nước): video 1× dài 29,8 s, 2× dài 15,9 s; xuất mất ~46 s.

Lỗi đã gặp: tải YouTube trên điện thoại một lần báo "The page needs to be reloaded." (thông báo của YouTube, qua NewPipeExtractor v0.26.5 — bản mới nhất). Không tái hiện được trên LDPlayer lẫn desktop cùng link; `MainActivity.fetch` đã `Log.e` stack trace để lấy logcat khi gặp lại.

## 12. Việc tiếp theo
- Chạy `harvest.py` định kỳ (mỗi lượt ≤20 video, cách nhau vài giờ để tránh chặn bot) tới khi bàn thật đủ nhiều kiểu; đo holdout sau mỗi lượt.
- Tự căn lưới v2 (keypoint model) cho bàn góc thấp/tràn khung: 3 video 街头象棋 đã có sẵn trong `sample/yt/` làm test.
- Shorts 360p overlay dày: cần lọc ứng viên lưới bằng CNN (đếm quân nhận ra được) thay vì Hough.
- Muốn tải 720p thay vì 360p: cần cookie đăng nhập YouTube của người dùng (`yt-dlp --cookies-from-browser`), chưa dùng vì là dữ liệu tài khoản.
- Tự căn lưới v2 cho bàn nghiêng/khuất: model keypoint hoặc dùng CNN nhận quân để lấy điểm tựa.
- App: gate che theo frame, bù offset quân dày, tự căn lưới (port `autogrid.py`) để bỏ bước kéo 4 góc.
