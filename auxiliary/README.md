# auxiliary — 原始资料与规划文档

本目录只放“背景材料”，不参与构建。构建只需要仓库根目录的 `app/`、`privacy-demo-target/`、`bench/`、`scripts/`。

## 内容

| 路径 | 说明 |
|---|---|
| `thesis/` | 熊沂冰毕设终稿（`面向 Android 的 AI 个人小助手`，PrivacyAgent 原型） |
| `papers/` | 相关论文 5 篇 + 项目介绍；`Anonymization-Enhanced` 是清华同方向工作，`AndroidLab` 是评测框架，`AutoGLM` 是决策模型路线 |
| `archives/` | 原始毕设材料 zip（含源代码与过程文档，供溯源） |
| `planning/` | 团队方向与路线图、启动汇报 PPT、升级执行清单 |

## 没放什么

- **模型权重**（HaS-Text 378 MB、HaS-Image `.pt` 119 MB、ONNX/PP-OCR）不入库，用 `scripts/fetch_models.py` 与 `docs/RUNBOOK.md §2` 复现。
- **APK** 不入库（构建产物），`./gradlew :app:assembleDebug` 可重新生成。
- **论文 RAR 压缩包** 没有重复放，内容已解压为 `papers/*.pdf`。

## 注意

- `papers/` 是第三方论文，版权归原作者/出版方；如果仓库公开，请确认这些 PDF 的再分发权限，必要时在公开前移除。
- 本目录不含真人隐私数据；demo App 里的是合成数据。
