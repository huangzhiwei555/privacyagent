"""
HaS_Image (YOLO11-seg) .pt → ONNX 转换脚本

使用方法:
1. 安装依赖:
   pip install ultralytics onnx onnxruntime

2. 运行:
   python convert_has_image.py \
     --model_path ../app/src/main/assets/HaS_Image_0209_FP32/sensitive_seg_best.pt \
     --output_dir ../app/src/main/assets/has_image_onnx

输出: has_image_onnx/sensitive_seg_best.onnx
"""

import argparse
import os
import shutil


def export_onnx(model_path: str, output_dir: str, img_size: int = 640):
    """将 YOLO .pt 模型导出为 ONNX"""
    from ultralytics import YOLO

    os.makedirs(output_dir, exist_ok=True)

    print(f"[1/2] 加载 YOLO 模型: {model_path}")
    model = YOLO(model_path)

    # 打印模型信息
    print(f"  模型类型: {model.task}")
    print(f"  类别数: {len(model.names)}")
    print(f"  类别: {model.names}")

    print(f"[2/2] 导出 ONNX (输入尺寸: {img_size}x{img_size})")
    export_path = model.export(
        format="onnx",
        imgsz=img_size,
        simplify=True,   # 简化计算图
        opset=13,         # ONNX Runtime Android 兼容
        dynamic=False,    # 固定输入尺寸，移动端更快
    )

    # 移动到目标目录
    onnx_name = os.path.basename(export_path)
    target = os.path.join(output_dir, onnx_name)
    if export_path != target:
        shutil.move(export_path, target)

    size_mb = os.path.getsize(target) / (1024 * 1024)
    print(f"[完成] 输出: {target} ({size_mb:.1f}MB)")

    # 保存类别映射（Android端需要）
    labels_path = os.path.join(output_dir, "labels.txt")
    with open(labels_path, "w", encoding="utf-8") as f:
        for idx, name in model.names.items():
            f.write(f"{idx}:{name}\n")
    print(f"  类别映射: {labels_path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="HaS_Image YOLO .pt → ONNX 转换")
    parser.add_argument("--model_path", required=True, help="sensitive_seg_best.pt 路径")
    parser.add_argument("--output_dir", required=True, help="ONNX 输出目录")
    parser.add_argument("--img_size", type=int, default=640, help="输入图像尺寸 (默认640)")
    args = parser.parse_args()

    export_onnx(args.model_path, args.output_dir, args.img_size)
