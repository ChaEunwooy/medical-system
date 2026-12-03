"""
模糊短句增强 + 分类头重训（仅增强训练集 train.jsonl，严禁触碰验证集 dev.jsonl）
"""
import json
import os
import random
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, TensorDataset
from transformers import AutoModel, AutoTokenizer

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRAIN_PATH = os.path.join(ROOT, "ai-training", "train.jsonl")
DEV_PATH = os.path.join(ROOT, "ai-training", "dev.jsonl")
CACHE_PATH = os.path.join(ROOT, "ai-training", "emb_cache.pt")
BASE_MODEL = os.path.join(ROOT, "ai-training", "bge-small-zh-v1.5")
MODEL_DIR = os.path.join(ROOT, "src", "main", "resources", "model")


def load_jsonl(path):
    queries, labels = [], []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                obj = json.loads(line)
                queries.append(obj["query"])
                labels.append(obj["label"])
    return queries, labels


@torch.no_grad()
def encode_texts(model, tokenizer, texts, batch_size=64, max_len=64):
    model.eval()
    all_embs = []
    for i in range(0, len(texts), batch_size):
        batch = texts[i : i + batch_size]
        enc = tokenizer(batch, padding=True, truncation=True, max_length=max_len, return_tensors="pt")
        out = model(**enc)
        cls_emb = torch.nn.functional.normalize(out.last_hidden_state[:, 0], p=2, dim=1)
        all_embs.append(cls_emb)
    return torch.cat(all_embs, dim=0)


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
    random.seed(42)
    torch.set_num_threads(max(4, os.cpu_count() or 4))

    cache = torch.load(CACHE_PATH, weights_only=True)
    full_x, full_y = cache["train_x"], cache["train_y"]
    dev_x, dev_y = cache["dev_x"], cache["dev_y"]

    train_q, train_l = load_jsonl(TRAIN_PATH)
    dev_q, dev_l = load_jsonl(DEV_PATH)
    labels = sorted(set(train_l) | set(dev_l))
    label2id = {l: i for i, l in enumerate(labels)}

    # 仅对训练集生成 5000 条模糊截断短句（15~30字）
    tokenizer = AutoTokenizer.from_pretrained(BASE_MODEL)
    encoder = AutoModel.from_pretrained(BASE_MODEL)

    indices = list(range(len(train_q)))
    random.shuffle(indices)
    pick = indices[:5000]
    short_q = [train_q[i][:random.randint(15, 30)] for i in pick]
    short_y = torch.tensor([label2id[train_l[i]] for i in pick], dtype=torch.long)

    print("正在编码 5000 条训练集模糊短句...")
    short_x = encode_texts(encoder, tokenizer, short_q)
    dev_short_q = [q[:28] for q in dev_q]
    print("正在编码验证集模糊短句（仅用于评估）...")
    dev_short_x = encode_texts(encoder, tokenizer, dev_short_q)

    mix_x = torch.cat([full_x, short_x], dim=0)
    mix_y = torch.cat([full_y, short_y], dim=0)

    head = TriageHead(hidden_size=mix_x.shape[1], num_classes=len(labels))
    optimizer = torch.optim.AdamW(head.parameters(), lr=3e-3, weight_decay=1e-3)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=40)
    criterion = nn.CrossEntropyLoss()

    loader = DataLoader(TensorDataset(mix_x, mix_y), batch_size=128, shuffle=True)
    best_score = 0.0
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
            full_acc = (head(dev_x).argmax(dim=1) == dev_y).float().mean().item()
            short_acc = (head(dev_short_x).argmax(dim=1) == dev_y).float().mean().item()
        combo = 0.5 * full_acc + 0.5 * short_acc
        if combo > best_score:
            best_score = combo
            best_state = {k: v.clone() for k, v in head.state_dict().items()}

    head.load_state_dict(best_state)
    head.eval()
    with torch.no_grad():
        full_acc = (head(dev_x).argmax(dim=1) == dev_y).float().mean().item()
        short_logits = head(dev_short_x)
        short_top1 = (short_logits.argmax(dim=1) == dev_y).float().mean().item()
        short_top2 = (short_logits.topk(2, dim=1).indices == dev_y.unsqueeze(1)).any(dim=1).float().mean().item()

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

    print(f"重训完成! 完整句验证集 Top-1: {full_acc:.2%} | 28字模糊短句 Top-1: {short_top1:.2%} | Top-2: {short_top2:.2%}")


if __name__ == "__main__":
    main()
