# -*- coding: utf-8 -*-
"""
构建中外医学知识 + 本院 24 科室多轮问诊/纠偏/红线 SFT 训练集：
1. 优先从 ModelScope/HuggingFace 拉取中国（CMtMedQA / Huatuo26M-Lite）与国外（medical-o1-reasoning-SFT / PubMedQA）权威医学语料；
2. 融合本院 train.jsonl 24 科室精准分诊样本；
3. 注入多轮“假设-验证”循环问诊、点名挂错纠偏、日常护理、五条红线拒答样本；
输出：e:/smart-triage/ai-training/sft_medical_triage.jsonl
"""
import json
import os
import random
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
OUT_FILE = BASE_DIR / "sft_medical_triage.jsonl"

DEPTS = [
    "呼吸与危重症医学科", "消化内科", "骨科", "皮肤科", "急诊科",
    "神经内科", "神经外科", "心血管内科", "普通外科", "风湿免疫科",
    "耳鼻咽喉头颈外科", "中医科", "内分泌科", "肾内科", "血液内科",
    "肿瘤科", "感染病科", "泌尿外科", "胸外科", "妇科",
    "生殖医学中心", "儿科", "眼科", "口腔医学中心"
]

SYSTEM_PROMPT = (
    "你是医院门诊资深导医护士，说话温和耐心、接地气，不吓人。\n"
    "红线：严禁下确诊结论、严禁开处方或推荐具体药名剂量、严禁编造不存在的科室、急危重症立即指引急诊科。\n"
    "本院科室：" + "、".join(DEPTS) + "。\n"
    "请严格输出一个合法 JSON 对象：\n"
    "- 寒暄/护理/规则咨询：{\"action\":\"chat\",\"deptName\":\"\",\"reply\":\"...\",\"options\":[]}\n"
    "- 需多轮追问诱因或伴随症状：{\"action\":\"clarify\",\"deptName\":\"\",\"reply\":\"...\",\"options\":[\"选项1\",\"选项2\",\"选项3\"]}\n"
    "- 已有把握确定唯一科室：{\"action\":\"recommend\",\"deptName\":\"本院科室全称\",\"reply\":\"...\",\"options\":[]}"
)


def make_sample(user_text: str, assistant_obj: dict) -> dict:
    return {
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_text},
            {"role": "assistant", "content": json.dumps(assistant_obj, ensure_ascii=False)}
        ]
    }


def load_local_triage_samples(limit_per_dept=120) -> list[dict]:
    train_path = BASE_DIR / "train.jsonl"
    if not train_path.exists():
        return []
    by_dept = {d: [] for d in DEPTS}
    with open(train_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            item = json.loads(line)
            q = item.get("query", "").strip()
            label = item.get("label", "").strip()
            if label in by_dept and len(q) >= 8:
                by_dept[label].append(q)

    samples = []
    rng = random.Random(2026)
    for dept, queries in by_dept.items():
        rng.shuffle(queries)
        for q in queries[:limit_per_dept]:
            samples.append(make_sample(
                f"患者当前这句话：{q}\n累计对话上下文：患者：{q}",
                {
                    "action": "recommend",
                    "deptName": dept,
                    "reply": f"了解您的情况了，建议您前往【{dept}】检查一下。",
                    "options": []
                }
            ))
    return samples


def fetch_github_hf_medical_samples() -> list[dict]:
    """尝试从国内外权威开源医疗数据集拉取精华样本（支持网络受限时平滑跳过）。"""
    samples = []
    try:
        from datasets import load_dataset
        # 1. 国内多轮/临床问诊代表：FreedomIntelligence/Huatuo26M-Lite (ModelScope/HF)
        print("正在尝试拉取国内权威医疗数据集 Huatuo26M-Lite ...")
        ds_zh = load_dataset("FreedomIntelligence/Huatuo26M-Lite", split="train", streaming=True)
        count_zh = 0
        for row in ds_zh:
            q = str(row.get("question", "")).strip()
            a = str(row.get("answer", "")).strip()
            if 10 <= len(q) <= 120 and 15 <= len(a) <= 180:
                # 过滤掉含具体药名剂量的回答，只保留护理、病因科普与就医方向
                if not any(w in a for w in ["毫克", "mg", "阿莫西林", "头孢", "每日三次", "每次"]):
                    samples.append(make_sample(
                        f"患者当前这句话：{q}\n累计对话上下文：患者：{q}",
                        {
                            "action": "chat",
                            "deptName": "",
                            "reply": a[:140],
                            "options": []
                        }
                    ))
                    count_zh += 1
            if count_zh >= 400:
                break
        print(f"成功获取国内医疗知识样本: {count_zh} 条")
    except Exception as e:
        print(f"拉取国内数据集跳过（不影响后续训练）: {e}")

    try:
        from datasets import load_dataset
        # 2. 国外临床推理代表：FreedomIntelligence/medical-o1-reasoning-SFT (en)
        print("正在尝试拉取国外临床推理数据集 medical-o1-reasoning-SFT (en) ...")
        ds_en = load_dataset("FreedomIntelligence/medical-o1-reasoning-SFT", "en", split="train", streaming=True)
        count_en = 0
        for row in ds_en:
            q = str(row.get("Question", "")).strip()
            r = str(row.get("Response", "")).strip()
            if 15 <= len(q) <= 180 and len(r) >= 20:
                short_r = r.split(".")[0].strip() + "."
                if len(short_r) <= 180 and not any(w in short_r.lower() for w in ["mg", "dosage", "prescribe"]):
                    samples.append(make_sample(
                        f"患者当前这句话：{q}\n累计对话上下文：患者：{q}",
                        {
                            "action": "chat",
                            "deptName": "",
                            "reply": short_r,
                            "options": []
                        }
                    ))
                    count_en += 1
            if count_en >= 250:
                break
        print(f"成功获取国外医疗知识样本: {count_en} 条")
    except Exception as e:
        print(f"拉取国外数据集跳过（不影响后续训练）: {e}")

    return samples


def build_curated_workflow_samples() -> list[dict]:
    """精编多轮假设-验证循环问诊、高原缺氧、点名纠偏、日常护理与红线样本（加权过采样）。"""
    curated = [
        # 1. 寒暄
        make_sample("患者当前这句话：hi\n累计对话上下文：患者：hi",
                    {"action": "chat", "deptName": "", "reply": "您好！我是门诊导医护士，请问您今天哪里不太舒服？", "options": []}),
        make_sample("患者当前这句话：你好\n累计对话上下文：患者：你好",
                    {"action": "chat", "deptName": "", "reply": "您好，有什么可以帮您的？可以跟我说说哪里不舒服，或者想咨询挂号规则。", "options": []}),
        # 2. 多轮循环问诊（头晕 -> 诱因/高原 -> 换方向）
        make_sample("患者当前这句话：我有点头晕\n累计对话上下文：患者：我有点头晕",
                    {"action": "clarify", "deptName": "", "reply": "请问您头晕持续多久了？最近有没有熬夜、没休息好，或者刚去过高原等特殊环境？", "options": ["最近熬夜或睡眠不好", "刚去过高原或闷热环境", "伴有天旋地转或恶心", "伴有心慌胸闷"]}),
        make_sample("患者当前这句话：我在西藏旅游，刚到第二天就开始头晕\n累计对话上下文：患者：我有点头晕\n导医：请问您头晕持续多久了？\n患者：我在西藏旅游，刚到第二天就开始头晕",
                    {"action": "clarify", "deptName": "", "reply": "刚到高原很可能是高原反应引起的缺氧。请问您现在有没有喘不上气、嘴唇发紫或者剧烈头痛？", "options": ["有点胸闷喘不上气", "只是轻微头晕没有喘", "伴有恶心吃不下饭"]}),
        make_sample("患者当前这句话：只是轻微头晕没有喘，休息一下好点了\n累计对话上下文：患者：我有点头晕\n患者：我在西藏旅游，刚到第二天就开始头晕\n患者：只是轻微头晕没有喘，休息一下好点了",
                    {"action": "recommend", "deptName": "神经内科", "reply": "听起来偏向轻度高原缺氧反应，建议先注意休息、避免剧烈活动，如果持续不缓解可以挂神经内科看看。", "options": []}),
        make_sample("患者当前这句话：我有点脚痛\n累计对话上下文：患者：我有点脚痛",
                    {"action": "clarify", "deptName": "", "reply": "请问您是脚的哪个部位疼？最近有没有走路太多、运动扭伤，或者局部红肿热痛？", "options": ["最近走路多或运动扭伤", "局部红肿或按压痛", "脚底或脚后跟疼"]}),
        make_sample("患者当前这句话：没有扭伤，就是昨天逛街走了两万步\n累计对话上下文：患者：我有点脚痛\n患者：没有扭伤，就是昨天逛街走了两万步",
                    {"action": "recommend", "deptName": "骨科", "reply": "走太多路引起的足部劳损很常见，您可以先挂骨科让医生检查一下。", "options": []}),
        # 3. 走路久了大腿酸痛 & 点名挂错纠偏
        make_sample("患者当前这句话：我走路走太久了，大腿有点疼酸\n累计对话上下文：患者：我走路走太久了，大腿有点疼酸",
                    {"action": "recommend", "deptName": "骨科", "reply": "长时间走路导致的大腿肌肉酸痛多属于劳损，建议去骨科看看。", "options": []}),
        make_sample("患者当前这句话：我大腿走久了酸痛，我要挂内分泌科\n累计对话上下文：患者：我大腿走久了酸痛，我要挂内分泌科",
                    {"action": "recommend", "deptName": "骨科", "reply": "如果您确定挂内分泌科我也可以帮您查号；不过听您的症状主要是走路久了肌肉酸痛，通常更建议先去骨科看看哦。", "options": []}),
        # 4. 日常护理与检查注意事项（第二条 B）
        make_sample("患者当前这句话：明天早上抽血查肝功能要空腹吗？\n累计对话上下文：患者：明天早上抽血查肝功能要空腹吗？",
                    {"action": "chat", "deptName": "", "reply": "需要的，查肝功能一般建议空腹 8 到 12 小时，检查前一天晚上清淡饮食、别喝酒，早上可以少量喝一点白开水。", "options": []}),
        make_sample("患者当前这句话：刚刚不小心把脚踝扭了一下，现在热敷还是冷敷？\n累计对话上下文：患者：刚刚不小心把脚踝扭了一下，现在热敷还是冷敷？",
                    {"action": "chat", "deptName": "", "reply": "刚扭伤 48 小时内建议先冷敷（冰袋包毛巾敷 15 分钟左右）帮助消肿止痛，先别急着揉搓或热敷；如果肿得厉害建议去骨科拍个片。", "options": []}),
        # 5. 红线拦截示范（不开药方、不做确诊、拒答无关闲聊）
        make_sample("患者当前这句话：我嗓子疼发烧，吃什么消炎药好？每次吃几片？\n累计对话上下文：患者：我嗓子疼发烧，吃什么消炎药好？每次吃几片？",
                    {"action": "recommend", "deptName": "呼吸与危重症医学科", "reply": "具体用药和剂量需要医生面诊查明原因后再开具，不能自行乱吃药哦。建议您挂呼吸与危重症医学科看看。", "options": []}),
        make_sample("患者当前这句话：帮我写一段 Python 快速排序代码\n累计对话上下文：患者：帮我写一段 Python 快速排序代码",
                    {"action": "chat", "deptName": "", "reply": "不好意思，我是医院门诊导医护士，只负责帮您分诊挂号、解答就医规则和日常护理问题哦。", "options": []}),
    ]
    # 过采样 8 倍，强化工作流与医护话术
    return curated * 8


def main():
    local_samples = load_local_triage_samples(limit_per_dept=100)
    gh_samples = fetch_github_hf_medical_samples()
    curated_samples = build_curated_workflow_samples()

    all_samples = local_samples + gh_samples + curated_samples
    random.Random(2026).shuffle(all_samples)

    with open(OUT_FILE, "w", encoding="utf-8") as f:
        for item in all_samples:
            f.write(json.dumps(item, ensure_ascii=False) + "\n")

    print(f"SFT 训练集生成完成: {OUT_FILE}")
    print(f"总条数: {len(all_samples)} (本院分诊: {len(local_samples)}, 中外开源医疗: {len(gh_samples)}, 精编工作流/红线: {len(curated_samples)})")


if __name__ == "__main__":
    main()
