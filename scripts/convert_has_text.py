"""
HaS_Text (Qwen3 0.6B) safetensors → ONNX 转换脚本

使用方法:
1. 安装依赖:
   pip install torch transformers optimum onnx onnxruntime

2. 运行:
   python convert_has_text.py \
     --model_dir ../app/src/main/assets/HaS_Text_0209_0.6B \
     --output_dir ../app/src/main/assets/has_text_onnx

输出: has_text_onnx/model.onnx (FP32) + has_text_onnx/model_int4.onnx (INT4量化)
"""

import argparse
import os
import shutil
from pathlib import Path


def export_onnx(model_dir: str, output_dir: str):
    """将 safetensors 模型导出为 ONNX 格式"""
    from optimum.onnxruntime import ORTModelForCausalLM

    print(f"[1/3] 加载模型: {model_dir}")
    # optimum 会自动读取 config.json + model.safetensors
    model = ORTModelForCausalLM.from_pretrained(
        model_dir,
        export=True,  # 触发 PyTorch → ONNX 导出
    )

    os.makedirs(output_dir, exist_ok=True)
    print(f"[2/3] 保存 ONNX 模型到: {output_dir}")
    model.save_pretrained(output_dir)

    # 复制 tokenizer 文件（推理时需要）
    for f in ["tokenizer.json", "tokenizer_config.json", "special_tokens_map.json",
              "vocab.json", "merges.txt", "chat_template.jinja"]:
        src = os.path.join(model_dir, f)
        if os.path.exists(src):
            shutil.copy2(src, output_dir)
            print(f"  复制 {f}")

    print("[3/3] ONNX 导出完成")
    return output_dir


def quantize_int8(onnx_dir: str):
    """将 ONNX 模型量化为 INT8（兼容性好，体积约为FP32的1/4）"""
    from onnxruntime.quantization import quantize_dynamic, QuantType

    onnx_path = os.path.join(onnx_dir, "decoder_model.onnx")
    if not os.path.exists(onnx_path):
        candidates = list(Path(onnx_dir).glob("*.onnx"))
        if candidates:
            onnx_path = str(candidates[0])
        else:
            print("[错误] 未找到 .onnx 文件")
            return

    output_path = os.path.join(onnx_dir, "model_quantized.onnx")
    print(f"[量化] {onnx_path} → {output_path}")

    quantize_dynamic(
        model_input=onnx_path,
        model_output=output_path,
        weight_type=QuantType.QInt8,
        per_channel=True,
    )

    size_before = os.path.getsize(onnx_path) / (1024 * 1024)
    size_after = os.path.getsize(output_path) / (1024 * 1024)
    print(f"[完成] FP32: {size_before:.1f}MB → INT8: {size_after:.1f}MB")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="HaS_Text safetensors → ONNX 转换")
    parser.add_argument("--model_dir", required=True, help="HaS_Text_0209_0.6B 目录路径")
    parser.add_argument("--output_dir", required=True, help="ONNX 输出目录")
    parser.add_argument("--skip_quantize", action="store_true", help="跳过量化")
    parser.add_argument("--quantize_only", action="store_true", help="跳过导出，只做量化（output_dir中已有.onnx）")
    args = parser.parse_args()

    if not args.quantize_only:
        export_onnx(args.model_dir, args.output_dir)

    if not args.skip_quantize:
        quantize_int8(args.output_dir)
