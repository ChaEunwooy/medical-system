"""
基于 BAAI/bge-small-zh-v1.5 (~95MB) 的中文医疗分诊模型训练与 ONNX 导出脚本
1. 从 hf-mirror.com 加载轻量中文语义模型 BAAI/bge-small-zh-v1.5
2. 提取 10,615 条真实问诊训练集和 1,874 条验证集的语义向量
3. 训练 24 科室分类头并输出留出验证集真实准确率（Top-1 / Top-2）
4. 将 BGE 主干 + 分类头合并导出为单个 ONNX 模型（src/main/resources/model/triage-bert.onnx）
   并保存词表 vocab.txt 与标签 labels.json
"""
import json
import os
import time
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, TensorDataset

os.environ.setdefault("HF_ENDPOINT", "https://hf-mirror.com")

from transformers import AutoModel, AutoTokenizer

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRAIN_PATH = os.path.join(ROOT, "ai-training", "train.jsonl")
DEV_PATH = os.path.join(ROOT, "ai-training", "dev.jsonl")
MODEL_DIR = os.path.join(ROOT, "src", "main", "resources", "model")
BASE_MODEL = os.path.join(ROOT, "ai-training", "bge-small-zh-v1.5")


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
    t0 = time.time()
    for i in range(0, len(texts), batch_size):
        batch = texts[i : i + batch_size]
        enc = tokenizer(batch, padding=True, truncation=True, max_length=max_len, return_tensors="pt")
        out = model(**enc)
        # BGE 使用 [CLS] 向量并做 L2 归一化
        cls_emb = out.last_hidden_state[:, 0]
        cls_emb = torch.nn.functional.normalize(cls_emb, p=2, dim=1)
        all_embs.append(cls_emb)
        if (i // batch_size + 1) % 30 == 0:
            print(f"  已编码 {min(i + batch_size, len(texts))}/{len(texts)} 条 ({time.time() - t0:.1f}s)")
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


class EndToEndTriageModel(nn.Module):
    def __init__(self, encoder, head):
        super().__init__()
        self.encoder = encoder
        self.head = head

    def forward(self, input_ids, attention_mask, token_type_ids):
        out = self.encoder(input_ids=input_ids, attention_mask=attention_mask, token_type_ids=token_type_ids)
        cls_emb = out.last_hidden_state[:, 0]
        cls_emb = torch.nn.functional.normalize(cls_emb, p=2, dim=1)
        return self.head(cls_emb)


def main():
    torch.set_num_threads(max(4, os.cpu_count() or 4))
    print(f"正在加载中文语义底座 {BASE_MODEL} (HF_ENDPOINT={os.environ.get('HF_ENDPOINT')})...")
    tokenizer = AutoTokenizer.from_pretrained(BASE_MODEL)
    encoder = AutoModel.from_pretrained(BASE_MODEL)
    hidden_size = encoder.config.hidden_size
    print(f"底座加载成功! hidden_size={hidden_size}")

    train_q, train_l = load_jsonl(TRAIN_PATH)
    dev_q, dev_l = load_jsonl(DEV_PATH)
    labels = sorted(set(train_l) | set(dev_l))
    label2id = {l: i for i, l in enumerate(labels)}

    cache_file = os.path.join(ROOT, "ai-training", "emb_cache.pt")
    if os.path.exists(cache_file):
        print("检测到语义向量缓存，直接加载...")
        cache = torch.load(cache_file, weights_only=True)
        train_x, train_y = cache["train_x"], cache["train_y"]
        dev_x, dev_y = cache["dev_x"], cache["dev_y"]
    else:
        print("正在编码训练集语义向量...")
        train_x = encode_texts(encoder, tokenizer, train_q)
        train_y = torch.tensor([label2id[l] for l in train_l], dtype=torch.long)

        print("正在编码验证集语义向量...")
        dev_x = encode_texts(encoder, tokenizer, dev_q)
        dev_y = torch.tensor([label2id[l] for l in dev_l], dtype=torch.long)
        torch.save({"train_x": train_x, "train_y": train_y, "dev_x": dev_x, "dev_y": dev_y}, cache_file)

    head = TriageHead(hidden_size=hidden_size, num_classes=len(labels))
    optimizer = torch.optim.AdamW(head.parameters(), lr=3e-3, weight_decay=1e-3)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=35)
    criterion = nn.CrossEntropyLoss()

    loader = DataLoader(TensorDataset(train_x, train_y), batch_size=128, shuffle=True)
    best_acc = 0.0
    best_state = None

    for epoch in range(1, 36):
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
            best_state = {k: v.clone() for k, v in head.state_dict().items()}
        if epoch % 5 == 0 or epoch == 35:
            print(f"Epoch {epoch:02d}/35 | 验证集 Top-1 准确率: {top1:.2%} | Top-2 准确率: {top2:.2%}")

    head.load_state_dict(best_state)
    head.eval()
    encoder.eval()

    os.makedirs(MODEL_DIR, exist_ok=True)
    tokenizer.save_vocabulary(MODEL_DIR)
    with open(os.path.join(MODEL_DIR, "labels.json"), "w", encoding="utf-8") as f:
        json.dump(labels, f, ensure_ascii=False, indent=2)

    e2e = EndToEndTriageModel(encoder, head)
    e2e.eval()
    dummy = tokenizer("头疼发热流鼻涕", padding="max_length", max_length=64, return_tensors="pt")
    onnx_path = os.path.join(MODEL_DIR, "triage-bert.onnx")
    print(f"正在导出 ONNX 模型至 {onnx_path} ...")
    torch.onnx.export(
        e2e,
        (dummy["input_ids"], dummy["attention_mask"], dummy["token_type_ids"]),
        onnx_path,
        input_names=["input_ids", "attention_mask", "token_type_ids"],
        output_names=["logits"],
        dynamic_axes={
            "input_ids": {0: "batch", 1: "seq"},
            "attention_mask": {0: "batch", 1: "seq"},
            "token_type_ids": {0: "batch", 1: "seq"},
            "logits": {0: "batch"},
        },
        opset_version=14,
        dynamo=False,
    )
    size_mb = os.path.getsize(onnx_path) / (1024.0 * 1024.0)
    print(f"导出完成！模型大小: {size_mb:.1f} MB，验证集最佳 Top-1 准确率: {best_acc:.2%}")


if __name__ == "__main__":
    main()
