# PrivacyAgent

Android 上的端云协同 GUI Agent 原型：截图 → OCR/无障碍感知 → 端侧隐私脱敏 → 掩码图 → 云端/局域网模型决策 → 无障碍执行 → 逐步留证。

- GitHub: https://github.com/huangzhiwei555/privacyagent
- Release v0.1.0: https://github.com/huangzhiwei555/privacyagent/releases/tag/v0.1.0

本仓库在原始毕设代码基础上做了工程化整理，目标是把它推进成**可复现、可比较、可攻击验证的端侧 Agent testbed**。

## 现在能做什么

- 真机跑通「任务输入 → 多步执行 → 会话归档」闭环。
- 四层隐私处理：正则、标签-值邻近、HaS-0.6B 语义脱敏、YOLO 视觉检测。
- 三类模型适配：AutoGLM 协议（0–1000 坐标）、视觉 JSON、文本 JSON。
- 逐步证据链：原图（可选）/掩码图/诊断图/prompt/响应/五段耗时。
- `bench/` 批量跑任务，输出 CSV + Markdown 汇总。

## 快速开始

```bash
# 0. 自检缺失资产（权重/so 不随仓库提供）
python scripts/check_assets.py

# 0.1 也可以从本地模型目录一次性放置（可选）
python scripts/bootstrap_models.py --from-dir D:\models

# 0.2 或直接从 ModelScope 下载 HaS 权重（可选）
python scripts/fetch_models.py

# 1. 构建（需要 JDK 17 / SDK 34 / NDK / CMake 3.22.1）
./gradlew :app:assembleDebug
./gradlew :privacy-demo-target:assembleDebug

# 2. 安装
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r privacy-demo-target/build/outputs/apk/debug/privacy-demo-target-debug.apk
# 3. 设备上开启无障碍，配置模型，然后跑
python bench/run.py --list
python bench/run.py --task T01 --repeat 3 --dry-run
```

详细步骤、模型放置、排障见 **[docs/RUNBOOK.md](docs/RUNBOOK.md)**。

## 文档

| 文档 | 内容 |
|---|---|
| [PROJECT_SNAPSHOT.md](PROJECT_SNAPSHOT.md) | 项目快照：目标、规则、已完成、文件清单、已知 bug、待办（交给下一个 AI 的入口） |
| [docs/RUNBOOK.md](docs/RUNBOOK.md) | 环境、模型资产、构建、权限、配置、五级冒烟、评测、排障 |
| [docs/UPGRADE_LOG.md](docs/UPGRADE_LOG.md) | 每轮改了什么、验证到哪、下一轮计划 |
| [docs/ENTITY_STORE.md](docs/ENTITY_STORE.md) | 统一实体模型的设计、表结构、迁移阶段与验收标准 |
| [docs/USING_GITHUB.md](docs/USING_GITHUB.md) | 如何把本地上传到 GitHub（含 Private 建议与排除项） |
| [bench/README.md](bench/README.md) | 任务格式、runner 参数、结果字段、当前限制 |

## 目录

```
app/                    Agent 主程序（Kotlin）
privacy-demo-target/    隐私测试目标 App（6 个页面）
scripts/                模型转换、资产自检
bench/                  任务集与批量评测
docs/                   Runbook 与升级日志
auxiliary/              毕设论文、相关论文、原始材料、规划文档（不参与构建）
```

关键代码入口：

- 主循环：`app/src/main/java/com/privacy/agent/agent/AgentLoop.kt`
- 隐私管线：`app/src/main/java/com/privacy/agent/privacy/`
- 上下文/提示词：`app/src/main/java/com/privacy/agent/prompt/`
- 模型请求/解析：`app/src/main/java/com/privacy/agent/cloud/`
- 无障碍：`app/src/main/java/com/privacy/agent/accessibility/`
- 记录/归档：`app/src/main/java/com/privacy/agent/util/StepDataStore.kt`、`storage/SessionStore.kt`

## 重要边界

1. **决策模型不在手机上**：手机上跑 OCR / HaS / YOLO；决策走云 API 或局域网 Ollama/vLLM。
2. **权重不随仓库提供**：HaS GGUF、YOLO ONNX、PP-OCR `.nb`、`libppocr_demo.so` 需要自行放置。
3. **隐私保护目前是「未观察到明文出站」**，不是可证明的非干扰性；攻击评估在路线图中。
4. **任务成功是 App 自评**（模型 finish + 填表校验），接 AndroidLab/AndroidWorld 前不能对外声称 benchmark 成绩。
5. 原始截图默认不落盘；基线模式会保存并发送原图，仅用于对照实验。
