# -*- coding: utf-8 -*-
"""
在 RTX 3060 6GB 上使用 4-bit QLoRA 微调 Qwen/Qwen3-1.7B，
训练完成后自动合并 LoRA 权重保存到 e:/smart-triage/ai-training/merged_qwen3_1.7b。
"""
import os
from pathlib import Path
import torch
from datasets import load_dataset
from modelscope import snapshot_download
from peft import LoraConfig, PeftModel, get_peft_model, prepare_model_for_kbit_training
from transformers import AutoModelForCausalLM, AutoTokenizer, BitsAndBytesConfig, TrainingArguments
from trl import SFTConfig, SFTTrainer

BASE_DIR = Path(__file__).resolve().parent
DATA_FILE = BASE_DIR / "sft_medical_triage.jsonl"
BASE_MODEL_DIR = BASE_DIR / "base_qwen3_1.7b"
LORA_OUT_DIR = BASE_DIR / "lora_qwen3_1.7b"
MERGED_OUT_DIR = BASE_DIR / "merged_qwen3_1.7b"


def main():
    assert torch.cuda.is_available(), "未检测到 CUDA GPU，无法执行 QLoRA 训练"
    print(f"使用显卡: {torch.cuda.get_device_name(0)}")

    if not BASE_MODEL_DIR.exists() or not (BASE_MODEL_DIR / "config.json").exists():
        print("正在从 ModelScope 下载 Qwen/Qwen3-1.7B 基座模型...")
        snapshot_download("Qwen/Qwen3-1.7B", local_dir=str(BASE_MODEL_DIR))

    tokenizer = AutoTokenizer.from_pretrained(str(BASE_MODEL_DIR), trust_remote_code=True)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    bnb_config = BitsAndBytesConfig(
        load_in_4bit=True,
        bnb_4bit_quant_type="nf4",
        bnb_4bit_use_double_quant=True,
        bnb_4bit_compute_dtype=torch.bfloat16 if torch.cuda.is_bf16_supported() else torch.float16,
    )

    model = AutoModelForCausalLM.from_pretrained(
        str(BASE_MODEL_DIR),
        quantization_config=bnb_config,
        device_map="auto",
        trust_remote_code=True,
    )
    model = prepare_model_for_kbit_training(model)

    lora_config = LoraConfig(
        r=16,
        lora_alpha=32,
        lora_dropout=0.05,
        bias="none",
        task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    )

    dataset = load_dataset("json", data_files=str(DATA_FILE), split="train")
    print(f"加载训练样本数: {len(dataset)}")

    def format_chat(example):
        text = tokenizer.apply_chat_template(
            example["messages"],
            tokenize=False,
            add_generation_prompt=False,
            enable_thinking=False,
        )
        return {"text": text}

    dataset = dataset.map(format_chat, remove_columns=dataset.column_names)

    use_bf16 = torch.cuda.is_bf16_supported()
    sft_config = SFTConfig(
        output_dir=str(LORA_OUT_DIR),
        per_device_train_batch_size=2,
        gradient_accumulation_steps=8,
        learning_rate=2e-4,
        max_steps=260,
        logging_steps=10,
        save_steps=130,
        warmup_steps=15,
        bf16=use_bf16,
        fp16=not use_bf16,
        optim="paged_adamw_8bit",
        max_length=768,
        dataset_text_field="text",
        report_to="none",
    )

    trainer = SFTTrainer(
        model=model,
        processing_class=tokenizer,
        train_dataset=dataset,
        peft_config=lora_config,
        args=sft_config,
    )

    print("开始 4-bit QLoRA 训练...")
    trainer.train()
    trainer.model.save_pretrained(str(LORA_OUT_DIR))
    tokenizer.save_pretrained(str(LORA_OUT_DIR))
    print(f"LoRA 权重已保存至: {LORA_OUT_DIR}")

    # 释放 4-bit 模型显存后，以 fp16 加载基座并合并 LoRA 权重
    del trainer, model
    torch.cuda.empty_cache()

    print("正在合并 LoRA 权重到 FP16 基座模型...")
    base_fp16 = AutoModelForCausalLM.from_pretrained(
        str(BASE_MODEL_DIR),
        torch_dtype=torch.float16,
        device_map="cpu",
        trust_remote_code=True,
    )
    merged = PeftModel.from_pretrained(base_fp16, str(LORA_OUT_DIR))
    merged = merged.merge_and_unload()
    MERGED_OUT_DIR.mkdir(parents=True, exist_ok=True)
    merged.save_pretrained(str(MERGED_OUT_DIR), safe_serialization=True)
    tokenizer.save_pretrained(str(MERGED_OUT_DIR))
    print(f"合并完成！导出目录: {MERGED_OUT_DIR}")


if __name__ == "__main__":
    main()
