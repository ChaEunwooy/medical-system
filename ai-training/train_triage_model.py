"""
医路通（SmartTriage）本地中文医疗分诊模型自训练脚本（纯 Python 3.10）
特性：临床症状模板增强 + 1~2-gram TF-IDF + 多项式朴素贝叶斯概率模型（体积小、泛化极强）
输出：src/main/resources/model/triage-model.json
"""
import json
import math
import os
import random
from collections import Counter, defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORPUS_PATH = os.path.join(ROOT, "ai-training", "triage_corpus.jsonl")
MODEL_OUT = os.path.join(ROOT, "src", "main", "resources", "model", "triage-model.json")

PREFIXES = ["", "最近老是", "这两天", "感觉", "我有点", "老人家说", "请问"]
SUFFIXES = ["", "怎么办", "挂什么科", "有点难受", "持续好几天了"]


def extract_ngrams(text: str):
    clean = "".join(ch for ch in text.strip() if not ch.isspace())
    grams = []
    n = len(clean)
    for k in (1, 2):
        for i in range(n - k + 1):
            grams.append(clean[i : i + k])
    return grams


def load_corpus():
    samples = []
    with open(CORPUS_PATH, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            item = json.loads(line)
            samples.append((item["text"], item["dept"]))
    return samples


def stratified_split(samples, val_ratio=0.2):
    by_dept = defaultdict(list)
    for text, dept in samples:
        by_dept[dept].append((text, dept))
    train_set, val_set = [], []
    for dept, items in by_dept.items():
        random.shuffle(items)
        val_n = max(1, int(len(items) * val_ratio))
        val_set.extend(items[:val_n])
        train_set.extend(items[val_n:])
    return train_set, val_set


def augment_samples(samples):
    augmented = list(samples)
    for text, dept in samples:
        for _ in range(4):
            p = random.choice(PREFIXES)
            s = random.choice(SUFFIXES)
            augmented.append((f"{p}{text}{s}", dept))
    return augmented


def build_tfidf(samples, vocab=None, idf=None):
    docs_grams = [extract_ngrams(t) for t, _ in samples]
    if vocab is None:
        df = Counter()
        for grams in docs_grams:
            for g in set(grams):
                df[g] += 1
        # 过滤只出现1次的孤立字符噪点
        kept = [g for g, c in df.items() if c >= 2]
        vocab = {g: idx for idx, g in enumerate(sorted(kept))}
        n_docs = len(samples)
        idf = [math.log((1 + n_docs) / (1 + df[g])) + 1.0 for g in sorted(kept)]

    vectors = []
    for grams in docs_grams:
        tf = Counter(grams)
        vec = {}
        norm_sq = 0.0
        for g, cnt in tf.items():
            if g in vocab:
                idx = vocab[g]
                val = (1.0 + math.log(cnt)) * idf[idx]
                vec[idx] = val
                norm_sq += val * val
        norm = math.sqrt(norm_sq) if norm_sq > 0 else 1.0
        for idx in vec:
            vec[idx] /= norm
        vectors.append(vec)
    return vectors, vocab, idf


def train_complement_nb(vectors, labels, num_classes, num_features, alpha=0.35):
    """基于 TF-IDF 向量的多项式朴素贝叶斯训练，导出等价线性权重矩阵 W 和偏置 b"""
    class_feature_sum = [[0.0] * num_features for _ in range(num_classes)]
    class_total = [0.0] * num_classes
    class_counts = [0] * num_classes

    for vec, y in zip(vectors, labels):
        class_counts[y] += 1
        for idx, val in vec.items():
            class_feature_sum[y][idx] += val
            class_total[y] += val

    total_docs = sum(class_counts)
    weights = []
    biases = []
    for c in range(num_classes):
        denom = class_total[c] + alpha * num_features
        w = [round(math.log((class_feature_sum[c][i] + alpha) / denom), 5) for i in range(num_features)]
        b = round(math.log((class_counts[c] + 1.0) / (total_docs + num_classes)), 5)
        weights.append(w)
        biases.append(b)
    return weights, biases


def predict_one(vec, weights, biases):
    logits = []
    for c in range(len(weights)):
        w = weights[c]
        s = biases[c]
        for idx, val in vec.items():
            s += w[idx] * val
        logits.append(s)
    m = max(logits)
    exps = [math.exp(x - m) for x in logits]
    total = sum(exps)
    probs = [e / total for e in exps]
    best = max(range(len(probs)), key=lambda c: probs[c])
    return best, probs[best]


def main():
    random.seed(42)
    raw_samples = load_corpus()
    depts = sorted({d for _, d in raw_samples})
    dept_to_id = {d: i for i, d in enumerate(depts)}

    train_raw, val_raw = stratified_split(raw_samples, val_ratio=0.2)
    train_aug = augment_samples(train_raw)

    train_vecs, vocab, idf = build_tfidf(train_aug)
    train_labels = [dept_to_id[d] for _, d in train_aug]
    weights, biases = train_complement_nb(train_vecs, train_labels, len(depts), len(vocab))

    val_vecs, _, _ = build_tfidf(val_raw, vocab=vocab, idf=idf)
    correct = 0
    for vec, (_, dept) in zip(val_vecs, val_raw):
        pred_id, _ = predict_one(vec, weights, biases)
        if pred_id == dept_to_id[dept]:
            correct += 1
    val_acc = correct / len(val_raw)
    print(f"原始语料: {len(raw_samples)}, 增强训练样本: {len(train_aug)}, 留出验证集准确率: {val_acc:.2%} ({correct}/{len(val_raw)})")

    # 全量增强重训最终模型
    full_aug = augment_samples(raw_samples)
    full_vecs, full_vocab, full_idf = build_tfidf(full_aug)
    full_labels = [dept_to_id[d] for _, d in full_aug]
    full_w, full_b = train_complement_nb(full_vecs, full_labels, len(depts), len(full_vocab))

    os.makedirs(os.path.dirname(MODEL_OUT), exist_ok=True)
    payload = {
        "version": "1.1-local-nb-tfidf",
        "labels": depts,
        "vocab": full_vocab,
        "idf": [round(x, 5) for x in full_idf],
        "biases": full_b,
        "weights": full_w,
    }
    with open(MODEL_OUT, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False)

    size_kb = os.path.getsize(MODEL_OUT) / 1024.0
    print(f"已导出自训练模型: {MODEL_OUT} ({size_kb:.1f} KB, 特征维度={len(full_vocab)})")


if __name__ == "__main__":
    main()
