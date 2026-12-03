"""
从缓存向量训练 24 科室分类头并导出轻量权重 JSON（~500KB）
配合官方 BGE ONNX 模型实现 Java 端纯本地深度语义推理
"""
import json
import os
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, TensorDataset

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRAIN_PATH = os.path.join(ROOT, "ai-training", "train.jsonl")
DEV_PATH = os.path.join(ROOT, "ai-training", "dev.jsonl")
CACHE_PATH = os.path.join(ROOT, "ai-training", "emb_cache.pt")
MODEL_DIR = os.path.join(ROOT, "src", "main", "resources", "model")
VOCAB_SRC = os.path.join(ROOT, "ai-training", "bge-small-zh-v1.5", "vocab.txt")


def load_labels(path):
    labels = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                labels.append(json.loads(line)["label"])
    return labels


class TriageHead(nn.Module):
    def __init__(self, hidden_size=512, num_classes=24):
        super().__init__()
        self.net = nn.Sequential(
            nn.Linear(hidden_size, 256),
            nn.GELU(),
            nn.Dropout(0.15),
            nn.Linear(256, num_classes),
        )

    def forward(self, x):
        return self.net(x)


def main():
    cache = torch.load(CACHE_PATH, weights_only=True)
    train_x, train_y = cache["train_x"], cache["train_y"]
    dev_x, dev_y = cache["dev_x"], cache["dev_y"]

    train_l = load_labels(TRAIN_PATH)
    dev_l = load_labels(DEV_PATH)
    labels = sorted(set(train_l) | set(dev_l))

    head = TriageHead(hidden_size=train_x.shape[1], num_classes=len(labels))
    optimizer = torch.optim.AdamW(head.parameters(), lr=3e-3, weight_decay=1e-3)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=40)
    criterion = nn.CrossEntropyLoss()

    loader = DataLoader(TensorDataset(train_x, train_y), batch_size=128, shuffle=True)
    best_acc = 0.0
    best_top2 = 0.0
    best_state = None

    for epoch in range(1, 41):
        head.train()
        for bx, by in loader:
            optimizer.zero_grad()
            loss = criterion(head(bx), by)
            loss.backward()
            optimizer.step()
        scheduler.step()

        head.eval()
        with torch.no_grad():
            logits = head(dev_x)
            top1 = (logits.argmax(dim=1) == dev_y).float().mean().item()
            top2_idx = logits.topk(2, dim=1).indices
            top2 = (top2_idx == dev_y.unsqueeze(1)).any(dim=1).float().mean().item()
        if top1 > best_acc:
            best_acc = top1
            best_top2 = top2
            best_state = {k: v.clone() for k, v in head.state_dict().items()}

    head.load_state_dict(best_state)
    os.makedirs(MODEL_DIR, exist_ok=True)
    with open(VOCAB_SRC, "r", encoding="utf-8") as sf, open(os.path.join(MODEL_DIR, "vocab.txt"), "w", encoding="utf-8") as df:
        df.write(sf.read())

    sd = head.state_dict()
    head_json = {
        "labels": labels,
        "w1": [[round(x, 6) for x in row] for row in sd["net.0.weight"].tolist()],
        "b1": [round(x, 6) for x in sd["net.0.bias"].tolist()],
        "w2": [[round(x, 6) for x in row] for row in sd["net.3.weight"].tolist()],
        "b2": [round(x, 6) for x in sd["net.3.bias"].tolist()],
    }
    head_path = os.path.join(MODEL_DIR, "triage-head.json")
    with open(head_path, "w", encoding="utf-8") as f:
        json.dump(head_json, f, ensure_ascii=False)

    print(f"分类头训练完成! 1874条验证集 Top-1: {best_acc:.2%} | Top-2: {best_top2:.2%}")
    print(f"已导出分类头: {head_path} ({os.path.getsize(head_path) / 1024:.1f} KB)")


if __name__ == "__main__":
    main()
