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
| Dataset 384 ảnh | Seed | Một bàn, một ánh sáng — không đủ |
| `new_model_v2.h5` | Không | Input 56×56, dataset quá nhỏ, `predict_classes` đã bị bỏ ở TF2 |
| HoughCircles bán kính cố định 18px | Không | Không chịu được góc xiên / scale khác |
| MySQL, `Test_Image`, camera IP, `AdjustCameraLocation.py` | Không | |
| `cnn_model.py` | Tham khảo | Train lại bằng PyTorch/Keras mới |

## 3. Pipeline

```
Video → decode frame (~4 fps)
      → xác định 4 góc bàn
      → perspective warp về ảnh chuẩn (900×1000, lưới 9×10)
      → crop 90 giao điểm (64×64)
      → TFLite classifier 15 lớp (batch 90)
      → board state (90 ô)
      → lọc state ổn định (N frame liên tiếp giống nhau → loại frame tay che)
      → diff với state đã commit → suy ra nước đi → validate luật
      → move list → replay UI → render MP4
```

### 3.1 Xác định lưới bàn cờ
- v1: người dùng tua tới frame thấy rõ bàn, kéo 4 góc của lưới 9×10 overlay cho khớp. Góc được phép nằm ngoài khung hình (xử lý `khuat`). Homography tính từ 4 góc lưới.
- Video tĩnh (`thang`, `nghieng` không rung): một homography dùng cho cả video.
- Video `rung`: track homography mỗi frame bằng feature matching (ORB + RANSAC) trên texture bàn so với frame tham chiếu; mất track → giữ homography cũ, cho người dùng chỉnh lại.
- v2: model keypoint TFLite tự detect góc/giao điểm → bỏ bước kéo tay.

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
- Board UI vẽ bằng Compose Canvas, animation từng nước.
- Export: render từng frame replay ra Bitmap → MediaCodec H.264 qua Surface → MediaMuxer → MP4.
- Không dùng MediaProjection (screen record): cần permission runtime, chất lượng phụ thuộc màn hình, không chạy nền được.

## 4. Stack đề xuất
- Kotlin + Jetpack Compose, minSdk 26.
- Decode video: `MediaMetadataRetriever` (đơn giản) hoặc `MediaCodec` (nhanh hơn).
- Warp: `android.graphics.Matrix.setPolyToPoly` (perspective 4 điểm) — chưa cần OpenCV ở v1.
- Inference: LiteRT (TensorFlow Lite) + GPU/NNAPI delegate.
- Export: `MediaCodec` + `MediaMuxer`.
- Training (desktop): Python, PyTorch → ONNX → TFLite, hoặc Keras → TFLite.
- OpenCV Android SDK chỉ thêm khi cần auto corner detection cổ điển.

## 5. Giai đoạn

| Giai đoạn | Việc | Đầu ra |
|---|---|---|
| 0. Prototype Python | Pipeline mục 3 trên desktop với video thật, chạm 4 góc thủ công | Xác nhận khả thi, số accuracy, move list từ video mẫu |
| 1. Dataset + model | Thu video, auto-label, train, export TFLite | `model.tflite` + accuracy theo từng domain |
| 2. App core | Import video, chọn góc, inference, move list | APK chạy end-to-end (chưa export) |
| 3. Replay + export | Board UI, animation, MP4 | APK hoàn chỉnh |
| 4. Auto corner (tùy chọn) | Keypoint model | Bỏ bước chạm tay |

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

## 9. Việc tiếp theo
- Giai đoạn 0 bắt đầu với `real/sample-thang-cotay.mp4` và `app-rec/2.mp4` (2 case dễ nhất, 2 domain), rồi mở rộng dần sang 5 video còn lại.
