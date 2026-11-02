# Benchmark 20 video YouTube ngẫu nhiên — lần 1 (2026-09-27)

Bộ video: `bench/videos.json` (12 từ khoá Việt/Trung/Anh, video 1–15 phút, loại 48 video đã dùng để train, rút ngẫu nhiên seed 2026).
Chạy: `proto/bench_pick.py` (chọn + tải, cạnh ngắn ≤480 như app) → `proto/bench_run.py` (tự căn lưới + nhận diện từ giây 0).
Pipeline Python dùng cùng logic tracker với app; CNN giống app, khác cách lấy mẫu ô.

## Kết quả

| Video | Loại | Nước | Resync | Quân thấy (trung vị) | Ô không rõ | Frame đủ 2 tướng | Nhận xét |
|---|---|---|---|---|---|---|---|
| xtashJ7CLdw | bàn vẽ gỗ (Thiên Thiên Tượng Kỳ), nhiều ván | 168 | 2 | 17 | 0 | 100% | dùng được |
| f08ZkPYViZU | như trên | 183 | 2 | 24 | 0 | 99% | dùng được |
| r5I7QznIq_Q | app Thiên Thiên Tượng Kỳ, video dọc | 42 | 1 | 27 | 0 | 100% | dùng được |
| 1NF9Fx4jvjk | bàn vẽ giải đấu, chữ đậm | 18 | 5 | 21 | 6 | 99% | thiếu nước |
| lwgzrMkT3zk | bàn vẽ giảng tàn cuộc | 60 | 27 | 11 | 6 | 98% | resync liên tục |
| o4W-FLKmeyY | bàn vẽ giải nữ, quân viền màu | 31 | 17 | 14 | 4 | 57% | resync liên tục |
| YBtaTnvGxug | bàn vẽ hoa văn, video dọc | 0 | 0 | 20 | 18 | 99% | quá nhiều ô không rõ nên không lập được state đầu |
| yyCFmc83rLs | bàn vẽ gỗ, chữ khác kiểu | 0 | 0 | 14 | 11 | 0% | CNN không nhận ra tướng |
| 7lTuJg2B6aU | bàn vẽ nền xanh | 0 | 0 | 17 | 60 | 1% | CNN không nhận ra kiểu quân |
| 8FON5TYobKM | xiangqi.com, quân biểu tượng | 0 | 0 | 6 | 24 | 0% | kiểu quân chưa từng gặp |
| n6kOGwMqptY | xiangqi.com, quân biểu tượng | 0 | 0 | 7 | 20 | 0% | như trên |
| 7eK565Ot4rk | bàn vẽ tàn cuộc | 0 | 0 | 9 | 1 | 0% | không nhận ra tướng |
| ceVBsSlNn5g | bàn thật quay nghiêng, video dọc | 0 | 0 | 8 | 47 | 0% | quân nhìn xiên, CNN không nhận |
| jbYEIzw0_as | bàn thật ngoài phố, rất nghiêng | 0 | 0 | 5 | 39 | 0% | lưới chưa chắc đúng |
| ISiXeUnRUw4 | bàn treo tường, người giảng | 0 | 0 | 4 | 1 | 0% | người giảng che bàn, bàn ít quân |
| IpV4gjqnKRk | bàn treo tường, người giảng | 0 | 0 | 5 | 12 | 5% | như trên |
| R7VbxsLol90 | bàn treo tường, người giảng | 0 | 0 | 4 | 12 | 50% | như trên, chỉ 6 state qua được bộ lọc che |
| sRvvRRUgR3o | bàn treo tường, người giảng | 0 | 0 | 5 | 2 | 0% | như trên |
| fxqnvOj7Zdk | video dạy luật, bàn 3D tối | 0 | 0 | 5 | 85 | 0% | không phải ván đấu, 0 nước là đúng |
| nApZihrdQGo | video dạy luật, bàn 3D | 0 | 0 | 11 | 79 | 0% | không phải ván đấu, 0 nước là đúng |

## Kết luận

- Tự căn lưới: đúng ~19/20 (chỉ `jbYEIzw0_as` rất nghiêng là chưa chắc). Không phải nút thắt.
- Nhận quân (CNN): nút thắt chính. Chỉ giao diện giống dữ liệu train (bàn gỗ Thiên Thiên Tượng Kỳ) mới chạy tốt.
  Giao diện lạ → không nhận ra tướng/nhiều ô không rõ → tracker không có điểm xuất phát → 0 nước.
- Dùng được: 3/18 video ván đấu (17%). Có kết quả nhưng sai nhiều: 3/18. Không ra gì: 12/18.
- Chưa tính tỉ lệ nước đúng so với biên bản thật: với 12/18 video không ra nước nào, con số đó chưa có ý nghĩa.

## Lần 2 — tự học giao diện theo từng video (Python, `proto/run.py`)

Thay đổi:
- Tìm thế khởi đầu không cần CNN: 32 ô có quân phải tách rõ khỏi 58 ô trống theo màu/độ đậm (`classify.initial_score`,
  thế khởi đầu ~83–90/90, giữa ván ≤ ~75). Lấy frame ở giữa đoạn thế khởi đầu (tránh chữ phủ đầu video, tránh nước đầu).
- Lưới lệch một ô: thử lưới gốc trước, chỉ khi không đạt mới thử dịch ±1 ô.
- CNN đọc thế khởi đầu đúng ≥ 28/32 quân → giữ CNN như cũ; kém hơn → kNN học mẫu từ chính frame đó
  (dò quân bằng Hough; Hough thiếu quân → kNN theo 90 giao điểm, có mô hình màu đỏ/đen).

| Video | Lần 1 | Lần 2 | Bộ phân loại |
|---|---|---|---|
| xtashJ7CLdw | 168 nước / 2 resync | 168 / 2 | CNN (29/32) |
| f08ZkPYViZU | 183 / 2 | 183 / 2 | CNN (29/32) |
| r5I7QznIq_Q | 42 / 1 | 42 / 1 | CNN (31/32) |
| 7lTuJg2B6aU | 0 / 0 | 161 / 8 | kNN, lưới tự sửa lệch 1 cột |
| yyCFmc83rLs | 0 / 0 | 99 / 0 | kNN |
| o4W-FLKmeyY | 31 / 17 | 138 / 7 | kNN |
| 8FON5TYobKM | 0 / 0 | 80 / 5 | kNN (quân biểu tượng) |
| YBtaTnvGxug | 0 / 0 | 102 / 31 | kNN, lưới tự sửa lệch 1 cột |
| n6kOGwMqptY | 0 / 0 | 30 / 7 | kNN (quân biểu tượng) |
| 1NF9Fx4jvjk | 18 / 5 | 18 / 5 | CNN (28/32, sát ngưỡng; thử kNN từng ra 108 / 10) |
| lwgzrMkT3zk | 60 / 27 | 60 / 27 | CNN (tàn cuộc, không có thế khởi đầu) |
| 7eK565Ot4rk, ceVBsSlNn5g, jbYEIzw0_as | 0 | 0 | không có thế khởi đầu / bàn thật quay nghiêng |
| ISiXeUnRUw4, IpV4gjqnKRk, R7VbxsLol90, sRvvRRUgR3o | 0 | 0 | bàn treo tường, người giảng che bàn |
| fxqnvOj7Zdk, nApZihrdQGo (không phải ván đấu) | 0 / 0 | 0 / 33 và 1 / 1 | sinh resync/nước ảo — cần chặn |

Tóm lại: 3 video tốt giữ nguyên; video ra biên bản đáng dùng (nhiều nước, ít resync) tăng từ 3 lên 7–9 trên 18 ván đấu.
Vẫn chưa có tỉ lệ nước đúng so với biên bản thật. Ngưỡng 28/32 chưa tinh chỉnh trên bộ test để tránh "học tủ".

## Lần 3 — chọn bộ phân loại theo chất lượng đọc + nhận diện "lùi bàn" (2026-09-27)

Thay đổi so với lần 2:
- Chọn CNN/kNN bằng tỉ lệ frame đọc ra thế cờ hợp lệ (đủ 2 tướng, số quân đúng luật, ≤ 2 ô không rõ) trên 30 frame rải
  khắp video; CNN chỉ bị thay khi kNN hơn ≥ 10 điểm. (Ngưỡng "CNN đúng ≥ 28/32 ở thế khởi đầu" bị bỏ: `1NF9` đạt 28/32 nhưng
  giữa ván CNN đọc hợp lệ 0% frame.)
- Tracker: thế mới trùng một thế cũ trong lịch sử mà phải cần ≥ 2 nước mới giải thích được → coi là người bình luận lùi bàn
  (hiện "↩"), không ghi thành nước đi. Lùi đúng 1 nước vẫn tính là nước đi (ván thật hay đi qua đi lại). Có ở cả Python và Kotlin.

| Video | Lần 1 | Lần 3 | Bộ phân loại (frame hợp lệ CNN / kNN) |
|---|---|---|---|
| xtashJ7CLdw | 168 / 2 | 170 / 2 | CNN (77% / 80%) |
| f08ZkPYViZU | 183 / 2 | 182 / 2 | CNN (87% / 87%) |
| r5I7QznIq_Q | 42 / 1 | 42 / 1 | CNN (93% / 87%) |
| 7lTuJg2B6aU | 0 / 0 | 152 / 24 | kNN (0% / 97%), lưới tự sửa |
| o4W-FLKmeyY | 31 / 17 | 138 / 7 | kNN (0% / 90%) |
| 1NF9Fx4jvjk | 18 / 5 | 104 / 15 | kNN (0% / 100%) |
| yyCFmc83rLs | 0 / 0 | 99 / 0 | kNN (0% / 83%) |
| YBtaTnvGxug | 0 / 0 | 97 / 40 | kNN (0% / 67%), lưới tự sửa |
| 8FON5TYobKM | 0 / 0 | 74 / 10 | kNN (0% / 90%) |
| n6kOGwMqptY | 0 / 0 | 31 / 6 | kNN (0% / 97%) |
| lwgzrMkT3zk | 60 / 27 | 60 / 27 | CNN (tàn cuộc, không có thế khởi đầu) |
| 7eK5, ceVB, jbYE, ISiX, IpV4, R7Vb, sRvv | 0 | 0 | không có thế khởi đầu / quay nghiêng / người giảng che bàn |
| fxqnvOj7Zdk, nApZihrdQGo (không phải ván đấu) | 0 | 0 | không sinh nước ảo |

Resync ở lần 3 phần lớn là "lùi bàn" thật của người bình luận (vd. 7lTu: 24 resync thì 19 là lùi bàn).

## Độ chính xác (so với biên bản dựng tay từ ảnh điểm ảnh, không qua CNN/kNN)

Công cụ: `proto/bench_sheet.py` (cặp ảnh trước/sau mỗi lần bàn thay đổi, có nhãn toạ độ). Chấm các nước đầu của ván.

| Video | Bộ phân loại | Nước đúng | Ghi chú |
|---|---|---|---|
| r5I7QznIq_Q | CNN | 20/20 | cả lần lùi và đi lại nước "tượng ăn tốt" |
| yyCFmc83rLs | kNN | 17/17 | |
| 7lTuJg2B6aU | kNN | 19/19 | lùi bàn giây 155 đúng |
| o4W-FLKmeyY | kNN | 8/8 | |
| 8FON5TYobKM | kNN | 7/7 | + 2 lần lùi bàn đúng |
| YBtaTnvGxug | kNN | 9/12 | 3 nước đi liền trong < 5 s bị gộp vào 1 resync |
| 1NF9Fx4jvjk | kNN | 13/13 | |
| n6kOGwMqptY | kNN | 8/8 | sau đó là minh hoạ chiến thuật, không phải ván đấu |
| **Tổng** | | **101/104 (97%)** | |

Hạn chế: mới chấm phần đầu ván (8–20 nước/video); người chấm đối chiếu với kết quả pipeline nên có thể bỏ sót lỗi tinh vi.

## Hướng xử lý đề xuất

1. Tự học giao diện theo từng video: phần lớn ván đấu bắt đầu từ thế khởi đầu, vị trí 32 quân đã biết trước →
   lấy ảnh quân ở thế khởi đầu làm mẫu (tự gán nhãn), rồi phân loại phần còn lại của video bằng mẫu đó (kNN như bản Python cũ)
   hoặc kết hợp với CNN.
2. Mở rộng dữ liệu train CNN bằng nhiều giao diện (dùng chính cách tự gán nhãn ở bước 1 trên nhiều video).
3. Video có người giảng che bàn cố định: cho phép lập state đầu khi phần bị che ổn định, không chỉ khi thấy rõ gần hết bàn.

## Lần 4 — port sang app + bộ 30 video mới (2026-09-28)

### App (bản debug trên LDPlayer) so với Python

Đã port sang app: tìm thế khởi đầu + tự sửa lưới lệch một ô, kNN học mẫu theo video (dò quân bằng Hough, bộ mẫu rút gọn
xoay mỗi 30°, 5 vị trí lệch — trên Python bộ rút gọn cho kết quả gần như y hệt bộ đầy đủ), chọn CNN/kNN trên 30 frame.

| Video | App so với Python | Thời gian cả video (LDPlayer) |
|---|---|---|
| xtashJ7CLdw (CNN) | khớp 100% | 213 s / 706 s video |
| yyCFmc83rLs (kNN) | khớp 100% | 213 s / 689 s |
| r5I7QznIq_Q (CNN) | khớp 100% | 71 s / 154 s |
| 7lTuJg2B6aU (kNN, lưới tự sửa) | khớp 100% | 265 s / 632 s |
| 8FON5TYobKM (kNN) | khớp 98,6% (chạy trước 2 lần sửa cuối) | ~220 s / 710 s |

Lỗi tìm ra khi chạy trên máy và đã sửa: frame dùng để chấm CNN/kNN lấy qua MediaMetadataRetriever bị lệch màu so với
frame từ MediaCodec (quân đỏ bị xếp nhầm sang đen) → lấy qua đúng bộ giải mã; mẹo "frame không đổi thì dùng lại kết quả"
giữ kết quả lúc quân đang trượt → đổi sang so sai khác lớn nhất; khung video chặn thao tác cuộn trang → chỉ bắt kéo gần góc.

### Tracker (Python và Kotlin như nhau, kiểm bằng golden test)

- Không resync sang thế vô lý (thiếu/thừa tướng, quân vượt số lượng) — chặn bảng kết quả, cảnh cuối video.
- Trước khi resync: giải thích theo vị trí quân (ô có quân/trống) — đọc nhầm loại quân không còn gây resync.
- Quân "ma" xuất hiện trên ô trống (hiệu ứng chữ "Chiếu", logo): bỏ qua tối đa 2 ô nếu phần còn lại khớp ≤ 2 nước.
- Đã thử và bỏ: bỏ qua ô có quân nhưng đọc sai loại (kém đi).

### Kết quả (resync tách 3 loại: lùi bàn ↩ đúng nội dung; nhảy cảnh ≥ 6 ô; mất dấu < 6 ô = lỗi)

Bộ 20 video cũ: mất dấu 14, gồm lwgzrMkT3zk 10 (tàn cuộc, không có thế khởi đầu), n6kOGwMqptY 3, 8FON5TYobKM 1;
9 video còn lại 0.

Bộ 30 video mới (`bench2/`, loại mọi video đã dùng trước đó): 18 video ra nước đi, 12 video 0 nước (dạy luật, Shogi,
tàn cuộc đường phố không có thế khởi đầu). Mất dấu tổng 45:

| Video | Nước | Lùi bàn | Nhảy cảnh | Mất dấu | Ghi chú |
|---|---|---|---|---|---|
| t6XUYjnLi9Q | 159 | 0 | 0 | 1 | |
| OlJ2CoWG71s | 149 | 19 | 0 | 1 | |
| JpWY4dRQ-uk | 124 | 0 | 0 | 0 | |
| I1FI67zoGco | 112 | 0 | 0 | 0 | |
| 7cX3IPO3lQk | 110 | 10 | 0 | 1 | |
| VqJ3XUN9W9M | 102 | 11 | 0 | 2 | |
| o9mfFlSR95c | 99 | 5 | 2 | 2 | |
| SVEjj33X-ps | 98 | 10 | 1 | 1 | |
| JnRxBOtrcTQ | 87 | 0 | 0 | 0 | |
| XV_EAJaPcUs | 68 | 13 | 0 | 0 | |
| 8OSpD1Lo-P8 | 63 | 0 | 0 | 1 | hiệu ứng "Chiếu" xử lý đúng |
| GrlL5s7mmMs | 53 | 0 | 0 | 15 | không có thế khởi đầu, CNN đọc sai kéo dài |
| mKKorSEC1Zw | 50 | 6 | 0 | 0 | |
| n6AibKmFJ-8 | 47 | 1 | 1 | 4 | |
| R-3yGxfU-Xc | 44 | 1 | 12 | 11 | bình luận nhảy cảnh, vẽ mũi tên, tay chỉ |
| pFe4rfn786U | 44 | 1 | 0 | 0 | |
| RkTKTa_5730 | 38 | 4 | 0 | 0 | |
| x1cXZy3y3Pc | 12 | 0 | 1 | 6 | tàn cuộc, không có thế khởi đầu |

Mục tiêu "tối đa 1 resync trên 20–30 video" chưa đạt. Trong 18 video ra nước đi: 12 video ≤ 1 mất dấu, 2 video 2 lần,
4 video nặng. Lỗi còn lại dồn vào
video không có thế khởi đầu (CNN đọc sai giao diện lạ) và video bình luận có vẽ/tay che.

## Lần 5 - tự học giao diện từ thế giữa ván (chỉ Python)

Video không có thế khởi đầu: lượt 1 chạy CNN, gom frame mốc (≥ 6 nước hợp lệ từ resync gần nhất, khớp thế đã ghi,
≤ 12 ô không rõ, ô không rõ bỏ nhãn), học kNN từ tối đa 5 frame mốc. Chấm chất lượng cho phép thêm số ô bị che
cố định; kNN hơn CNN > 10% frame hợp lệ mới chạy lượt 2 bằng kNN.

| Video | Trước (nước / mất dấu) | Sau | Ghi chú |
|---|---|---|---|
| lwgzrMkT3zk | 60 / 10 | 106 / 8 | kNN 80% vs CNN 0%, đọc được từ giây 38 thay vì 375; nước 1–9 và 2 lần lùi đúng ground truth |
| GrlL5s7mmMs | 53 / 15 | 53 / 15 | kNN 63% < CNN 73%, giữ CNN; ép kNN thử thì mất dấu 45 |
| x1cXZy3y3Pc | 6 / 8 | 6 / 8 | CNN đọc quá kém, không có frame mốc |

Video có thế khởi đầu không đi qua nhánh này (I1FI chạy lại cho kết quả giống hệt).

Port sang app (LDPlayer, bản debug):

| Video | Lượt 1 CNN (nước / lùi / nhảy / mất dấu) | Lượt 2 kNN | Ghi chú |
|---|---|---|---|
| lwgzrMkT3zk | 124 / 0 / 15 / 13 | 122 / 18 / 13 / 2 | 33 frame mốc, kNN 27/30 vs CNN 11/30; nước 1–12 khớp Python và ground truth; tổng 488 s |
| 7lTuJg2B6aU | 152 nước, 23 resync | - | có thế khởi đầu, không chạy lượt 2; khớp Python 150/152 nước (2 nước đảo thứ tự cùng thế) |

## Lần 6 - luật "nhầm quân" (Python + Kotlin)

Khi thế quan sát không giải thích được bằng nước đi: ô đang có quân mà bị đọc thành loại quân vượt số lượng cho phép
(vd 3 mã đen) thì giữ quân đã ghi rồi thử giải thích lại (≤ 2 nước). Thử 3 biến thể áp thẳng cho mọi quan sát: tổng
mất dấu giảm hơn (10/44, 11/42) nhưng che mất nước ăn quân thật (SVEj) hoặc tạo nước ăn sai (JnRx), nên chỉ giữ dạng dự phòng.

| | Trước | Sau |
|---|---|---|
| bench mất dấu | 12 | 12 |
| bench2 mất dấu | 47 | 46 |
| YBtaTnvGxug | 111 nước, 1 nhảy | 114 nước, 0 nhảy (nhận lại 3 nước đầu ván bị bỏ sót) |
| Video giảm mất dấu | | x1cX 8→7 |

Không video nào tệ đi. GrlL không đổi: ô c6 bị đọc nhầm cả màu lẫn loại (tốt đen thành pháo đỏ) mà không vượt số lượng.
Golden YBta tạo lại, test core 7/7.

## Lần 7 - tăng tốc quét (bản 1.0.0)

Thử học kiểu quân sớm giữa lượt 1 rồi dừng lượt: frame mốc dồn vào một đoạn ngắn, kNN học kém (lwgz 58 nước / 58 resync so với
110 / 35 khi học cuối lượt) nên bỏ. Thay vào đó tăng tốc từng bước bằng OpenCV native, kết quả nhận diện giữ nguyên:
dựng ảnh bàn cờ và lấy mẫu ô (remap + đổi màu BT.601), CleanGate (GaussianBlur + connectedComponents), trung vị bằng
histogram, nhận quân gộp một phép nhân ma trận mỗi bên.

| Video (LDPlayer, bản debug) | Trước | Sau | Kết quả |
|---|---|---|---|
| 7lTuJg2B6aU (kNN) | 163 s | 81 s | 152 nước / 23 resync, không đổi |
| lwgzrMkT3zk (2 lượt) | 488 s | 244 s | 122 / 33, không đổi |
| r5I7QznIq_Q (CNN) | 71 s | 51 s | khớp Python 42/42 |
| xtashJ7CLdw (CNN) | 213 s | 112 s | khớp Python 164/170 (6 nước là 2 cặp đảo thứ tự, cùng thế) |

Bản release arm64 trên LDPlayer chạy qua giả lập ARM nên chậm hơn (lwgz 315 s); máy thật arm64 không bị điều này.

## Lần 8 - luật "đổi lượt" (Python + Kotlin)

Nhiều lần mất dấu là nước đi hợp lệ bình thường nhưng bị từ chối vì tracker tính sai lượt (sót hoặc thừa một nước trước đó).
Trước khi resync, thử giải thích thế quan sát bằng 1–2 nước bắt đầu từ bên kia; nhường cho "quay lại thế cũ" nếu thế đó đã có
trong lịch sử. Thế cờ sau đó giống hệt thế resync sẽ nhận, chỉ khác là biên bản có nước đi thay vì một lần mất dấu.

| | Trước | Sau |
|---|---|---|
| bench mất dấu | 12 | 7 (n6k0 3→0, lwgz 8→6) |
| bench2 mất dấu | 46 | 41 (GrlL 15→13, 7cX3 1→0, VqJ3 2→1, n6Ai 4→3) |

Không video nào tệ đi. Golden n6kOGwMqptY thêm vào test core (8/8, có 3 nước "đổi lượt").
Đã thử và bỏ: giữ quân đã ghi cho mọi ô bị đọc sai loại (không chỉ khi vượt số lượng) - bench2 41→48, GrlL 13→20.

## Lần 9 - huấn luyện lại CNN với video mới (không dùng)

22 video ngẫu nhiên mới (`train3/`, không trùng bench), tự gán nhãn ô từ thế tracker đã xác nhận, kèm "mẫu khó" (lệch ≤ 2 ô so
với thế đã xác nhận bằng ≥ 6 nước); bỏ 4 video nhãn kém → 104 080 crop mới (`dataset_new/`). Train 12 epoch trên cũ + mới
(`models_new/`), đo lại toàn bộ bench/bench2 vào `eval1/`, `eval2/`.

| Trên 29 video mô hình cũ ra nước | Mô hình cũ | Mô hình mới |
|---|---|---|
| Mất dấu | 48 | 63 |
| Số nước | 2679 | 2585 |

Tệ đi rõ: lwgz 6→20 mất dấu, o9mf 2→7; mô hình mới còn thấy bàn cờ ở video không phải ván đấu (sRvv, 7eK5).
Tốt lên: n6Ai 3→0, t6XU 1→0. Giữ mô hình cũ. Nghi nhãn tự động (nhất là mẫu khó) có sai, và dữ liệu mới ngang dữ liệu cũ nên kéo lệch.

## Lần 10 - kiểm các luật tracker trên 22 video mới (train3) + sửa nước bằng tay (bản 1.1.0)

Các luật "nhầm quân", "đổi lượt" được chỉnh trên bench/bench2; đo lại trên 22 video chưa dùng (`train3/`, 12 video ra nước):

| Tracker | Mất dấu |
|---|---|
| trước "nhầm quân" | 57 |
| + "nhầm quân" | 51 (Iuqj 2→0, kuI4 45→41) |
| + "đổi lượt" (hiện tại) | 51 (không kích hoạt ở bộ này) |

Không video nào tệ đi; các nước "nhầm quân" của Iuqj (tốt đen c2 bị đọc thành sĩ suốt đoạn) đối chiếu ảnh ground truth đều đúng.

App thêm sửa nước bằng tay trong biên bản: chọn nước → "Sửa nước này" → chạm quân, chạm ô đích (chấm xanh = ô hợp lệ), hoặc
"Xoá nước này". Các nước sau được áp lại trên thế mới; nước không còn hợp lệ hoặc lần nhận lại thế cờ thì từ đó giữ kết quả
nhận diện (hiện "↻"). Logic trong core (`Correction.kt`, 4 test); đã thử sửa và xoá trên LDPlayer (r5I7).

## Lần 11 - thử chọn nước theo điểm lệch (không dùng)

Ý tưởng: khi thế quan sát không khớp đúng, xét mọi chuỗi 0–2 nước hợp lệ, chấm điểm lệch (sai có/không có quân 3, sai loại quân 1,
ô bị nước đi đụng tới phải khớp đúng), nhận phương án thấp nhất nếu ≤ 2 và duy nhất. Mục tiêu: quân đứng yên bị đọc sai kéo dài
không còn chặn các nước khác. Đo trên bench + bench2 + train3 (mốc 99 mất dấu):

| Biến thể | Mất dấu |
|---|---|
| ô đích được lệch loại quân | 105 (nhận nhầm "ăn quân" khi quân vừa nhấc lên) |
| ô nước đi đụng tới phải khớp đúng | 101 (GrlL 13→12, R-3y 11→10; 7cX3, p-zd 0→1: nuốt mất lần quay lại thế cũ) |
| + nhường thế cũ trong lịch sử | 101 |

Không vượt mốc nên gỡ. Các luật vá hiện có ("nhầm quân", "bỏ ô lạ", "đổi lượt", đoán theo vị trí quân) đã phủ gần hết phần lợi.

## Lần 12 - đi lại ván trên app Cờ Tướng ohvui + quay màn hình (2026-10-28, 2026-11-02)

Chạy trọn luồng trong app trên LDPlayer 720×1600 dpi 320: chia sẻ link YouTube → tải → tự căn lưới → nhận diện →
"Đi lại trên app Cờ Tướng" (cài đặt mặc định, tốc độ Vừa, có quay màn hình). Chi tiết tính năng: `docs/auto-ohvui.md`.

| Video | Nhận diện (nước / resync / thời gian) | Đi lại trên ohvui | Bấm lại (cú chạm bị nuốt) | Video quay | Khung cuối |
|---|---|---|---|---|---|
| r5I7QznIq_Q | 42 / 1 (lùi bàn) / 44 s, CNN | 41/41 trong 83 s | 6 | 540×1200, 4,7 khung/s | X6.1 ăn sĩ, ohvui báo "Chiến Thắng" |
| yyCFmc83rLs | 99 / 0 / 96 s, kNN | 99/99 trong ~190 s | 7 | 540×1200, 40 khung/s | P5-6 = C5=6 trong biên bản |
| JnRxBOtrcTQ | 87 / 0 / 60 s, kNN | 87/87 trong 146 s | 3 | 540×1200, 43 khung/s | M7.6 = H7+6 trong biên bản |

- 3/3 ra MP4 đúng biên bản. Không cần sửa nước bằng tay: resync duy nhất (r5I7) là lùi bàn 1 nước, tự bỏ khỏi đường đi chính.
- Lỗi tìm ra và đã sửa: lần chạy đầu yyCF dừng ở nước 1 vì Android từ chối một lần chụp màn hình (mã 4, chụp quá dày)
  đúng lúc kiểm bàn cờ ban đầu, bước căn lưới bị bỏ qua và nước 1 bấm khi bàn chưa hiện. Nay chụp lại tối đa 3 lần,
  thiếu ảnh ở bước căn lưới thì báo lỗi thay vì bỏ qua.
- Số khung/s của video trên LD dao động theo phiên LD (4,7 ở phiên 2026-10-28; ~40 sau khi khởi động lại LD 2026-11-02,
  cùng encoder phần mềm, cùng 540×1200). Cần đo trên máy thật.
