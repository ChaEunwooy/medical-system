"""
从 Toyhom/Chinese-medical-dialogue-data (79万条真实医患问答) 清洗、映射并均衡采样
输出标准 JSONL 格式（与 CBLUE KUAKE-QIC 结构一致）：{"id", "query", "label"}
"""
import csv
import glob
import json
import os
import random
import re
from collections import defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW_GLOB = os.path.join(ROOT, "ai-training", "raw_repo", "Data_数据", "*", "*.csv")
HAND_CORPUS = os.path.join(ROOT, "ai-training", "triage_corpus.jsonl")
OUT_TRAIN = os.path.join(ROOT, "ai-training", "train.jsonl")
OUT_DEV = os.path.join(ROOT, "ai-training", "dev.jsonl")

# 开源二级科室 -> 本院 24 个标准科室映射
DEPT_MAP = {
    "呼吸科": "呼吸与危重症医学科",
    "消化科": "消化内科",
    "骨科": "骨科",
    "皮肤科": "皮肤科",
    "皮肤顽症": "皮肤科",
    "急诊科": "急诊科",
    "神经科": "神经内科",
    "神经内科": "神经内科",
    "神经脑外科": "神经外科",
    "心血管科": "心血管内科",
    "普通外科": "普通外科",
    "肝胆科": "普通外科",
    "乳腺科": "普通外科",
    "肛肠": "普通外科",
    "风湿免疫科": "风湿免疫科",
    "耳鼻喉科": "耳鼻咽喉头颈外科",
    "中医科": "中医科",
    "内分泌科": "内分泌科",
    "肾内科": "肾内科",
    "血液科": "血液科",
    "肿瘤疾病": "肿瘤科",
    "肝病科": "感染病科",
    "感染科": "感染病科",
    "泌尿科": "泌尿外科",
    "前列腺炎": "泌尿外科",
    "胸外科": "胸外科",
    "肺癌": "胸外科",
    "食管癌": "胸外科",
    "妇产科": "妇科",
    "产科": "妇科",
    "生殖医学科": "生殖医学中心",
    "男性不育": "生殖医学中心",
    "新生儿科": "儿科",
    "儿科其他": "儿科",
    "眼科": "眼科",
    "口腔科": "口腔医学中心",
    "小儿口腔科": "口腔医学中心",
    "口腔颌面肿瘤": "口腔医学中心",
}

MAX_PER_DEPT = 600  # 每科最多采样600条保持均衡，总计约 1.2w+ 条


def clean_text(title: str, question: str) -> str:
    text = f"{title}。{question}" if title and title not in question else (question or title)
    text = re.sub(r"http\S+|www\.\S+", "", text)
    text = re.sub(r"\s+", " ", text).strip(" 。，,.;；")
    return text[:128]


def main():
    random.seed(42)
    buckets = defaultdict(list)

    for path in glob.glob(RAW_GLOB):
        with open(path, "r", encoding="gb18030", errors="ignore") as f:
            reader = csv.reader(f)
            for row in reader:
                if len(row) < 3 or row[0] == "department":
                    continue
                raw_dept = row[0].strip()
                target_dept = DEPT_MAP.get(raw_dept)
                if not target_dept:
                    continue
                text = clean_text(row[1].strip(), row[2].strip())
                if len(text) < 8:
                    continue
                buckets[target_dept].append(text)

    # 补充手写高质量临床口语/老人/部位语料，确保小科室也有充足锚点样本
    if os.path.exists(HAND_CORPUS):
        with open(HAND_CORPUS, "r", encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    obj = json.loads(line)
                    buckets[obj["dept"]].append(obj["text"])

    train_items, dev_items = [], []
    idx = 1
    for dept in sorted(buckets.keys()):
        texts = list(dict.fromkeys(buckets[dept]))  # 去重
        random.shuffle(texts)
        chosen = texts[:MAX_PER_DEPT]
        split = max(1, int(len(chosen) * 0.85))
        for t in chosen[:split]:
            train_items.append({"id": str(idx), "query": t, "label": dept})
            idx += 1
        for t in chosen[split:]:
            dev_items.append({"id": str(idx), "query": t, "label": dept})
            idx += 1
        print(f"  {dept:<12} -> 总样本 {len(chosen):>4} (train={split}, dev={len(chosen)-split})")

    random.shuffle(train_items)
    random.shuffle(dev_items)

    with open(OUT_TRAIN, "w", encoding="utf-8") as f:
        for item in train_items:
            f.write(json.dumps(item, ensure_ascii=False) + "\n")
    with open(OUT_DEV, "w", encoding="utf-8") as f:
        for item in dev_items:
            f.write(json.dumps(item, ensure_ascii=False) + "\n")

    print(f"\n清洗完成！训练集: {len(train_items)} 条 -> {OUT_TRAIN}")
    print(f"留出验证集: {len(dev_items)} 条 -> {OUT_DEV}")


if __name__ == "__main__":
    main()
