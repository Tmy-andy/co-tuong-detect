# Train CNN phân loại ô (15 lớp quân/trống + unknown) trên dataset_auto/, PyTorch CPU
import argparse, glob, json, os, random, time
import cv2
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

CLASSES = ["b_jiang", "b_ju", "b_ma", "b_pao", "b_shi", "b_xiang", "b_zu", "grid",
           "r_bing", "r_ju", "r_ma", "r_pao", "r_shi", "r_shuai", "r_xiang", "unknown"]
APP_TAGS = {"1", "2", "3"}
MEAN = np.float32([0.45, 0.45, 0.45])
STD = np.float32([0.25, 0.25, 0.25])


def tag_of(path):
    name = os.path.basename(path)
    return name.split("_0")[0] if "_0" in name else name.split("_")[0]


def load_index(root, cap_grid=600, cap_piece=400, cap_unknown=300, seed=0):
    # Danh sách (path, label_idx, tag), cân bằng theo (video, lớp)
    rng = random.Random(seed)
    items = []
    for ci, cls in enumerate(CLASSES):
        files = glob.glob(os.path.join(root, cls, "*.png"))
        by_tag = {}
        for f in files:
            t = tag_of(f)
            if cls == "unknown" and t in APP_TAGS:
                continue
            by_tag.setdefault(t, []).append(f)
        cap = cap_grid if cls == "grid" else cap_unknown if cls == "unknown" else cap_piece
        for t, fs in by_tag.items():
            rng.shuffle(fs)
            items += [(f, ci, t) for f in fs[:cap]]
    return items


def augment(img, rng):
    h, w = img.shape[:2]
    ang = rng.uniform(0, 360)
    sc = rng.uniform(0.85, 1.15)
    M = cv2.getRotationMatrix2D((w / 2, h / 2), ang, sc)
    M[:, 2] += (rng.uniform(-5, 5), rng.uniform(-5, 5))
    img = cv2.warpAffine(img, M, (w, h), borderMode=cv2.BORDER_REFLECT)
    if rng.random() < 0.3:
        img = cv2.GaussianBlur(img, (0, 0), rng.uniform(0.5, 1.5))
    hsv = cv2.cvtColor(img, cv2.COLOR_BGR2HSV).astype(np.float32)
    hsv[..., 0] = (hsv[..., 0] + rng.uniform(-6, 6)) % 180
    hsv[..., 1] = np.clip(hsv[..., 1] * rng.uniform(0.7, 1.3), 0, 255)
    hsv[..., 2] = np.clip(hsv[..., 2] * rng.uniform(0.6, 1.4) + rng.uniform(-25, 25), 0, 255)
    img = cv2.cvtColor(hsv.astype(np.uint8), cv2.COLOR_HSV2BGR)
    if rng.random() < 0.3:
        img = np.clip(img.astype(np.float32) + np.random.normal(0, rng.uniform(2, 8), img.shape), 0, 255).astype(np.uint8)
    return img


def to_tensor(img):
    x = cv2.cvtColor(img, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
    x = (x - MEAN) / STD
    return torch.from_numpy(x.transpose(2, 0, 1).copy())


class CellDataset(torch.utils.data.Dataset):
    def __init__(self, items, train):
        self.items, self.train = items, train
        self.rng = random.Random(1)

    def __len__(self):
        return len(self.items)

    def __getitem__(self, i):
        path, label, _ = self.items[i]
        img = cv2.imread(path)
        if self.train:
            img = augment(img, self.rng)
        return to_tensor(img), label


class CellNet(nn.Module):
    # 4 block conv, ~200k tham số, input 64x64x3
    def __init__(self, n_classes=len(CLASSES)):
        super().__init__()
        def block(i, o):
            return nn.Sequential(nn.Conv2d(i, o, 3, padding=1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.features = nn.Sequential(
            block(3, 24), nn.MaxPool2d(2),          # 32
            block(24, 48), nn.MaxPool2d(2),         # 16
            block(48, 96), nn.MaxPool2d(2),         # 8
            block(96, 128), nn.AdaptiveAvgPool2d(1))
        self.head = nn.Linear(128, n_classes)

    def forward(self, x):
        return self.head(self.features(x).flatten(1))


def evaluate(model, loader):
    model.eval()
    correct, total = 0, 0
    conf = np.zeros((len(CLASSES), len(CLASSES)), int)
    with torch.no_grad():
        for x, y in loader:
            pred = model(x).argmax(1)
            correct += int((pred == y).sum())
            total += len(y)
            for a, b in zip(y.tolist(), pred.tolist()):
                conf[a, b] += 1
    return correct / max(1, total), conf


def train(items_train, items_val, epochs, out_path, bs=128, lr=2e-3):
    torch.manual_seed(0)
    tl = torch.utils.data.DataLoader(CellDataset(items_train, True), batch_size=bs, shuffle=True, num_workers=0)
    vl = torch.utils.data.DataLoader(CellDataset(items_val, False), batch_size=256, shuffle=False) if items_val else None
    model = CellNet()
    opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=lr, total_steps=epochs * len(tl))
    for ep in range(epochs):
        model.train()
        t0, loss_sum, n = time.time(), 0.0, 0
        for x, y in tl:
            opt.zero_grad()
            loss = F.cross_entropy(model(x), y, label_smoothing=0.05)
            loss.backward()
            opt.step()
            sched.step()
            loss_sum += float(loss) * len(y)
            n += len(y)
        msg = f"epoch {ep + 1}/{epochs} loss={loss_sum / n:.3f} ({time.time() - t0:.0f}s)"
        if vl:
            acc, _ = evaluate(model, vl)
            msg += f" val_acc={acc:.4f}"
        print(msg, flush=True)
    torch.save(model.state_dict(), out_path)
    return model


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="dataset_auto", help="dataset folders, comma separated")
    ap.add_argument("--out", default="models")
    ap.add_argument("--epochs", type=int, default=12)
    ap.add_argument("--holdout", default="3,sample-thang-cotay-2", help="video giữ lại để đo (rỗng = train tất cả)")
    ap.add_argument("--final", action="store_true", help="train trên toàn bộ data sau khi đo")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    items = [it for root in a.data.split(",") for it in load_index(root)]
    tags = sorted({t for _, _, t in items})
    print(f"{len(items)} crop, video: {tags}")
    hold = set(x for x in a.holdout.split(",") if x)
    if hold:
        tr = [it for it in items if it[2] not in hold]
        va = [it for it in items if it[2] in hold]
        print(f"train {len(tr)} / val {len(va)} (giữ lại {sorted(hold)})")
        model = train(tr, va, a.epochs, os.path.join(a.out, "cell_cnn_holdout.pt"))
        for t in sorted(hold):
            sub = [it for it in va if it[2] == t]
            acc, conf = evaluate(model, torch.utils.data.DataLoader(CellDataset(sub, False), batch_size=256))
            print(f"  {t}: acc={acc:.4f} n={len(sub)}")
            errs = [(CLASSES[i], CLASSES[j], int(conf[i, j])) for i in range(len(CLASSES)) for j in range(len(CLASSES)) if i != j and conf[i, j] > 0]
            errs.sort(key=lambda e: -e[2])
            print("   nhầm nhiều nhất:", errs[:6])
    if a.final or not hold:
        model = train(items, [], a.epochs, os.path.join(a.out, "cell_cnn.pt"))
        with open(os.path.join(a.out, "classes.json"), "w", encoding="utf-8") as fh:
            json.dump(dict(classes=CLASSES, mean=MEAN.tolist(), std=STD.tolist(), input=64), fh)
        model.eval()
        torch.onnx.export(model, torch.zeros(1, 3, 64, 64), os.path.join(a.out, "cell_cnn.onnx"),
                          input_names=["input"], output_names=["logits"], dynamic_axes={"input": {0: "n"}, "logits": {0: "n"}},
                          opset_version=17, dynamo=False)
        print("đã lưu", os.path.join(a.out, "cell_cnn.pt"), "+ .onnx")


if __name__ == "__main__":
    main()
