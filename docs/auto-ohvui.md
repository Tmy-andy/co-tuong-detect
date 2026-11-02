# Tự động đi lại ván cờ trên app ohvui và quay màn hình

App đích: `com.ohvui.cotuong` (Cờ Tướng - ohvui 3.8.0, viết bằng Unity).
Mục tiêu: một ván đã nhận diện xong trong app của mình (`cotuong.app`) → bấm **"Đi lại trên app Cờ Tướng"** → app tự mở ohvui,
vào Hai Người Chơi, chọn màu cho khớp hướng bàn trong video, áp cài đặt hiển thị (nếu có), đi lần lượt từng nước bằng touch,
kiểm tra bàn cờ sau mỗi nước, quay màn hình suốt quá trình → MP4 trong `Movies/CoTuong`.

## Kiến trúc (chạy hoàn toàn trên máy, không cần PC)

| File | Vai trò |
|---|---|
| `core/Ohvui.kt` | Kotlin thuần, có test: `line()` lấy chuỗi nước chính (bỏ nước bị quay lại, báo chỗ resync cần sửa), `Layout` toạ độ nút theo kích thước màn, `readCells()` đọc ô trống/đỏ/đen từ ảnh chụp, `fitGrid()` tự căn lưới, `screenOf()` nhận màn (chính / Ván Mới / hộp xác nhận), `firstOf()` đọc ô Đi Trước |
| `core/Correction.kt` | Thêm `editTimeline()` (chèn / thay / xoá nước hoặc chỗ resync, dựng lại phần sau) cho màn sửa |
| `app/Fix.kt` | Màn sửa chỗ lỗi: đoạn video quanh chỗ lỗi (tự lặp), bàn cờ trước chỗ lỗi để thêm nước, danh sách nước lân cận để xoá, Bỏ resync, Hoàn tác, OK (chỉ bật khi cả ván liền mạch) |
| `app/AutoPlayUi.kt` | Bảng cài đặt: hướng bàn (Theo video / Đỏ dưới / Đen dưới), Xoay Bàn, Xoay Quân Cờ, tốc độ, quay màn hình; tiến trình + kết quả; hướng dẫn bật Trợ năng |
| `app/AutoPlay.kt` | `AutoPlay` (trạng thái chung, lưu cài đặt) + `AutoPlayService` (AccessibilityService: `dispatchGesture` để tap, `takeScreenshot` để kiểm tra) + `Driver` (luồng thao tác ohvui) |
| `app/Recorder.kt` | `RecordService`: foreground service, MediaProjection + MediaRecorder (máy có encoder H.264 phần cứng: theo màn hình, tối đa rộng 1080 px; chỉ có encoder phần mềm như LD: rộng 540 px; 30 fps), lưu qua `ReplayExport.save` |
| `app/GameStore.kt` | Thêm file `<id>.meta`: hướng bàn của video + đường dẫn video gốc (cho màn sửa) |

## Luồng thao tác trong ohvui (`Driver`)

1. Mở ohvui bằng task mới (`CLEAR_TASK`): ohvui đang mở sẵn (kể cả giữa ván, màn kết quả) hay chưa mở đều khởi động lại từ splash → màn chính → **Hai Người Chơi**.
   Chỉ bấm khi cùng một màn nhận được ở 2 lần chụp liên tiếp (ohvui nuốt cú chạm lúc màn đang hiện dần). Quảng cáo toàn màn (AdActivity) được đóng qua nút "Tiếp tục đến ứng dụng"/Đóng/Bỏ qua đọc bằng Trợ năng, không có nút thì Back.
2. Nếu hiện "chơi tiếp ván cờ trước?" → **Không**.
3. Hộp **Ván Mới**: bấm Màu (Đỏ nếu đen phải ở trên, Đen nếu đen ở dưới); đọc ô **Đi Trước** (app nhớ giá trị cũ,
   xoay vòng ĐỎ → ĐEN → TỰ ĐỘNG) và bấm mũi tên tới khi đúng; **Bắt Đầu**.
4. Chụp màn, `fitGrid` khớp thế khởi đầu (0 ô lệch). Nếu bật: menu ≡ → **Xoay Bàn** (khớp lại lưới) / **Xoay Quân Cờ**.
5. Mỗi nước: tap ô đi → 450 ms → tap ô đến → chụp màn tới khi 90 ô khớp thế mong đợi (tối đa 2,5 s).
   Bàn giữ nguyên thế cũ ~0,9 s → coi là cú chạm bị nuốt, bấm lại ngay (cả hai ô, rồi riêng ô đến, rồi cả hai; cách 300 ms); khác cả hai → đóng quảng cáo nếu có, đọc lại sau 1,5 s rồi mới dừng, báo nước lệch.
   Nước cuối: chấp nhận khi bàn khớp hoặc đã khác thế cũ (hộp kết quả ván có thể che bàn).
   Nghỉ tối thiểu 600 ms giữa hai nước (ohvui bỏ cú chạm khi hiệu ứng quân hạ / chiếu tướng chưa xong).
6. Xong → chờ 3,5 s → dừng quay, lưu MP4, đưa app về trước và hiện kết quả.

Android 10 (không có `takeScreenshot`): đi theo thời gian cố định, không kiểm tra; ô Đi Trước không đọc được nên giả định ĐỎ.

## Hai trường hợp theo thế cờ đầu ván

| Trường hợp | Chế độ ohvui | Trạng thái |
|---|---|---|
| A. Ván có thế khởi đầu chuẩn | **Hai Người Chơi** | Đang làm |
| B. Video bắt đầu giữa ván | **Xếp Quân**: bày thế đầu tiên đọc được, rồi đi tiếp như A | Chỉ bắt đầu sau khi A đạt trên mọi máy; hiện tại màn sửa báo "chưa hỗ trợ" |

## Thiết bị mục tiêu

| Nhóm | Màn hình | Máy | Android |
|---|---|---|---|
| HD+ 20:9 | 720×1600 | **Galaxy A06** (ưu tiên), Galaxy A08, Oppo A53 | A06: 14 · A08: 17 · Oppo A53: 10–12 |
| FHD+ 19.5:9 | 1080×2340 | **Galaxy A35**, **Galaxy A37** (ưu tiên), Galaxy A17 | A35: 14 · A37: 16 · A17: 15 |

Đo trên LD ở cả hai độ phân giải cho thấy ohvui co giãn giống nhau nên **một công thức chung** dùng cho mọi máy
(`Ohvui.Layout(w, h)`), không đo riêng từng nhóm:
- Hộp thoại và nút: tỉ lệ cố định theo màn hình (sai lệch giữa hai độ phân giải < 0,01).
- Bàn cờ: rộng theo chiều ngang (`dx = 0,1106·W`, `dy = 0,99·dx`, cột 0 ở `0,0583·W`), tâm dọc ở `0,5405·H`;
  `fitGrid` còn tự căn lại từ ảnh chụp nên chịu được máy lệch thêm.
- Menu ≡: bám đáy, co theo chiều ngang (Xoay Bàn ở `y(≡) − 0,423·W`, Xoay Quân ở `y(≡) − 0,295·W`).
- Ảnh chụp thu về rộng 720 px trước khi đọc (ảnh 1080×2340 đầy đủ làm tràn heap 192 MB).
- Cửa sổ ohvui do Trợ năng báo có thể lệch vài px (LD báo `(0,17)–(1080,2357)`), nên cửa sổ phủ ≥ 95% màn hình được coi là toàn màn.

Ảnh mẫu dùng cho test nằm ở `sample/ohvui/` (local, không đưa lên git, test tự bỏ qua khi thiếu).

## Điều kiện để một ván được phép chạy (trường hợp A)

- Thế đầu là thế khởi đầu chuẩn.
- Mọi nước hợp lệ, đúng lượt (đỏ trước, hoặc đen trước nếu video vậy); nước bị video quay lại (`↩`) được bỏ.
- Không còn chỗ app nhận lại thế cờ khác thế đang có (resync) — còn thì nút "Đi lại" mở màn sửa.

## Thứ tự làm và tiến độ

| # | Việc | Kiểm tra đạt khi | Trạng thái |
|---|---|---|---|
| 0 | Cài ohvui, chụp các màn ở 720×1600 và 1080×2340 | Có ảnh mọi màn | Xong 2026-10-21 |
| 1 | `Ohvui.Layout` + đọc bàn cờ từ ảnh | Đọc đúng 90/90 ô trên mọi ảnh mẫu, cả hai hướng bàn | Xong: 11 test `OhvuiTest` |
| 2 | `Ohvui.line` + đổi ô → toạ độ theo hướng bàn | Test ván thường, quay lại, resync, đen đi trước | Xong |
| 3 | `editTimeline` + màn sửa (`Fix.kt`) | Thêm nước bù chỗ resync → ván liền mạch | Đạt trên LD 2026-10-27: biên bản thiếu nước 11-12 → thêm h4e4, g9e7 trên bàn → resync mất, OK bật, Hoàn tác đúng; chạy 25/25 |
| 4 | Bảng cài đặt + lưu SharedPreferences | Để mặc định → chạy đúng | Đạt: mặc định, và Đen dưới + Xoay Bàn + Xoay Quân (video xác nhận từng bước) |
| 5 | `AutoPlayService` tap theo luồng trên | Ván đi đúng hết trên LD | Đạt ở 1080×2340: `out/2.moves.json` 25/25 (3 lần), `OkJ7evGqo6I` 41/41 |
| 6 | `RecordService` quay song song | MP4 từ màn chính ohvui đến nước cuối | Đạt: MP4 720×1560 trong `Movies/CoTuong`, khung cuối đúng thế cờ |
| 7 | Kiểm tra sau mỗi nước | Lệch → bấm lại / dừng | Đạt: bấm lại khi cú chạm bị nuốt; chen tay 1 nước đen sau nước 5 → app dừng ở nước 6, báo "Dừng ở nước 6/25" |
| 8 | 3 video bench từ đầu đến cuối, ghi `bench/REPORT.md` | 3/3 ra MP4 đúng biên bản | Đạt trên LD 720×1600: r5I7 41/41, yyCF 99/99, JnRx 87/87 (`bench/REPORT.md` lần 12) |
| 9 | Lặp cho 720×1600, rồi máy thật theo bảng thiết bị | Mỗi máy 3/3 đạt | LD 720×1600 dpi 320: 25/25, 41/41 (3 lần, gồm ohvui đang mở giữa ván và ohvui chưa mở). Máy thật: chưa |
| 10 | Trường hợp B (Xếp Quân) | Lập kế hoạch riêng | Chưa |

## Rủi ro đã biết

- **Quyền Trợ năng** phải bật tay; trên Android 13+ app cài từ APK bị khoá mục này cho tới khi bật
  "Cho phép cài đặt hạn chế" trong thông tin ứng dụng (hướng dẫn có trong app). Trên LD bật bằng `adb shell settings put secure enabled_accessibility_services`.
- **Quay màn hình**: Android 14+ hỏi đồng ý mỗi lần, app yêu cầu chế độ toàn màn hình (`createConfigForDefaultDisplay`).
- **Hộp thoại bất ngờ** (quảng cáo toàn màn, hết cờ): bước kiểm tra sau mỗi nước sẽ dừng thay vì tap mù. Mới thấy banner ở mép trên, không che bàn.
- **Đang có ván dở trong ohvui**: xử lý bằng nút Không ở hộp "chơi tiếp?"; nếu kẹt ở màn khác > 5 s thì bấm ← thoát rồi Có.
  Hộp "chơi tiếp?" có lúc hiện không tối nền phía sau → nhận theo thân hộp màu kem (ảnh mẫu `fhd_confirm_undimmed.png`).
- **Quảng cáo mở ứng dụng**: ohvui hiện quảng cáo toàn màn khi được đưa từ nền lên; có nút "Tiếp tục đến ứng dụng" đọc được qua Trợ năng.
- **Android từ chối chụp màn hình** khi chụp quá dày (mã 4): `shot()` chụp lại tối đa 3 lần; bước căn lưới thiếu ảnh thì báo lỗi, không bỏ qua.
- **Video trên LD giật**: LD chỉ có encoder phần mềm (`c2.android.avc.encoder`): 720×1600 ≈ 1,6 khung/s, 540×1200 ≈ 3,8, 360×800 ≈ 9 (ohvui vẫn vẽ 60 khung/s). Sau khi khởi động lại LD (2026-11-02) cùng 540×1200 đo được ~40 khung/s, nên số này dao động theo phiên LD. Máy thật có encoder phần cứng, cần đo lại trên máy.
