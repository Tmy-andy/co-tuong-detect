# Hướng dẫn mở giao diện chạy thử và xem log

Prototype chưa có web/app; "giao diện" là 2 cửa sổ OpenCV: **căn lưới** (`calib.py --gui`) và **xem nhận diện trực tiếp** (`run.py --show`). Lệnh dưới viết cho PowerShell, chạy tại thư mục gốc project.

## 0. Chuẩn bị (làm một lần)
```powershell
python -m venv .venv
.venv\Scripts\python -m pip install opencv-python numpy
```
Mỗi lần mở terminal mới:
```powershell
$env:PYTHONUTF8 = 1          # bắt buộc, log có tiếng Việt
```
Video mẫu nằm ở `sample\` (local, không có trên git). Tag = tên file video không đuôi, ví dụ `sample\app-rec\2.mp4` → tag `2`.

## 1. Giao diện căn lưới — `calib.py --gui`
```powershell
.venv\Scripts\python proto\calib.py sample\app-rec\2.mp4 --frame 0 --gui
```
- `--frame N`: frame dùng để căn, chọn frame thấy rõ bàn (video có intro thì tăng N).
- Trong cửa sổ: **kéo chuột** 4 góc lưới cho khớp 4 góc ngoài của lưới 9×10 · **s** = snap tự động · **r** = reset · **Enter** = lưu.
- Kết quả: `calib\<tag>.json` (4 góc + video + frame), `calib\<tag>.grid.jpg` (lưới đè lên frame), `calib\<tag>.warp.jpg` (bàn sau warp — phải thấy 9×10 giao điểm thẳng hàng).
- Video bắt đầu giữa ván: thêm `"ref_state"` (10 dòng × 9 ký tự, nhìn từ phía dưới) vào file json.

## 2. Giao diện chạy thử nhận diện — `run.py --show`
```powershell
.venv\Scripts\python proto\run.py calib\2.json --show --debug
```
- Cửa sổ hiện bàn cờ đã warp, mỗi giao điểm ghi mã quân + độ tin cậy. Góc trên trái: thời điểm video, số nước đã nhận, số resync. **q** = thoát sớm.
- Màu chữ: **đỏ** = quân đỏ (mã in hoa) · **đen** = quân đen (in thường) · **xanh `.`** = ô trống · **tím `?`** = ô không rõ (bị che, dưới `--min-conf`).
- Mã quân: `R/r` xe · `H/h` mã · `E/e` tượng · `A/a` sĩ · `K/k` tướng · `C/c` pháo · `P/p` tốt.

Tùy chọn hay dùng:

| Tùy chọn | Ý nghĩa |
|---|---|
| `--start S --end E` | chỉ chạy đoạn S→E giây (thử nhanh) |
| `--fps 4` | số frame lấy mỗi giây (mặc định 4) |
| `--min-conf 0.35` | ngưỡng tin cậy, dưới đó ô thành `?` |
| `--debug` | lưu ảnh mỗi lần commit state vào `out\<tag>_debug\` |
| `--export dataset_auto` | xuất crop 64×64 có nhãn |

## 3. Log

### 3.1 Log console
```
2: 1080x1920 46s, red_at_bottom=True, quân ở frame mẫu=32, R=48, offset=(0,0)
[    0.5s] state đầu tiên = thế khởi đầu
[    2.1s]   1. r h2h4
[    4.0s]   2. b b7e7 2-ply
[   12.3s]   ? 3 ô khác: c3:.>P e4:P>. h6:h>.
[   15.1s] RESYNC (3 state, 3.2s): quay về thế sau nước 5
174 frame (0 bị che), 11.1s (15.7 fps). 25 nước, 0 resync
```
- Dòng đầu: thông tin video + frame mẫu; `thiếu template: [...]` nghĩa là frame mẫu không có đủ loại quân → nên chọn `--frame` khác lúc calib.
- `N. side move note`: nước thứ N, `r`/`b` bên đi, nước đi dạng ICCS (`h2h4` = cột h hàng 2 → cột h hàng 4, cột a–i trái→phải, hàng 0–9 từ phía đỏ lên). `note` = `2-ply`/`3-ply` khi phải suy nhiều nước cùng lúc (bị che).
- `? k ô khác: ô:cũ>mới`: state ổn định nhưng không giải thích được bằng ≤4 nước hợp lệ — chưa commit, đang chờ.
- `RESYNC (...)`: chờ quá lâu → chấp nhận state mới; `quay về thế sau nước N` = nhận ra thế cũ (thường là video tua lại / quân đặt lại), ngược lại `k ô khác — nhận state mới` = mất dấu, nước đi trong lúc che có thể bị thiếu.
- Dòng cuối: tổng frame, số frame bị gate loại vì che, tốc độ, tổng nước/resync.

### 3.2 Ghi log ra file
```powershell
New-Item -ItemType Directory -Force logs | Out-Null
.venv\Scripts\python -u proto\run.py calib\2.json --show --debug 2>&1 | Tee-Object -FilePath logs\2.log
```
- `-u`: in ngay từng dòng khi pipe (không có thì log dồn tới cuối mới hiện).
- `Tee-Object` vừa hiện màn hình vừa ghi `logs\2.log`. Chỉ cần file, không cần xem: thay bằng `| Out-File -Encoding utf8 logs\2.log`.
- `logs\` đã nằm trong `.gitignore`.

### 3.3 File kết quả
- `out\<tag>.moves.json`: `moves[]` (t, side, move, iccs, note), `events[]` (resync: t, diff, why, back_to), `final` (state cuối dạng text).
- `out\<tag>_debug\NNN_TTTTT.T.jpg`: ảnh bàn tại lần commit thứ NNN, thời điểm T giây — mở để đối chiếu với log khi có nước sai.

## 4. Lỗi hay gặp
- `UnicodeEncodeError` khi in: chưa set `$env:PYTHONUTF8 = 1`.
- Không hiện cửa sổ / lỗi `cv2.imshow`: đang cài `opencv-python-headless`, gỡ rồi cài `opencv-python`.
- `read_frame` trả `None` / lỗi ngay dòng đầu: sai đường dẫn video trong calib json hoặc `--frame` vượt quá số frame.
- Chạy `--show` chậm: bỏ `--show`, dùng `--debug` rồi xem ảnh trong `out\<tag>_debug\`.
