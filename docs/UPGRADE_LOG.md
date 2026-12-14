# Upgrade Log

按「跑通 → 可测 → 可验证 → 性能」推进。每轮记录改了什么、验证到什么程度、下一轮做什么。

---

## 2026-12-14 / Round 1 — 仓库化 + 第一个可跑评测骨架

### 基线

- `git init`，baseline commit `baseline: import PrivacyAgent package as received`。
- 新增 `.gitignore`：排除权重、`jniLibs`、构建产物、`results/`。

### 代码改动

| # | 文件 | 改动 | 目的 |
|---|---|---|---|
| 1 | `app/.../cloud/OpenAICompatibleProvider.kt` | 仅在 `sendVisionInput && 非 loopback URL` 时对 mask 做 base64；文本路线用占位 `EncodedModelImage`（保留原图尺寸） | 文本路线每步省一次整图编码 |
| 2 | 同上 | 修复错误提示乱码（`妯″瀷...` → `模型请求失败`） | 可读性 |
| 3 | `app/.../prompt/PrivacyContextOrchestrator.kt` | 纯文本适配器补 `已知隐私上下文` 与 `隐私占位符` 两段 | 文本模型能看到 `字段=PHONE_1`，不再只看到 `TEXT_n` |
| 4 | `app/.../ui/MainActivity.kt` | 增加 debug-only intent 入口：`task/auto_start/baseline/split_task/save_assets/model_profile` | 让 bench 能无 UI 启动任务 |
| 5 | `privacy-demo-target/.../MainActivity.kt` | 支持 `--ei page N` 直接打开指定测试页 | bench 可固定初始页面 |

### 新增工具

- `bench/tasks/tasks.json`：10 个任务，覆盖表单、分析、导航、视觉、滚动、跨页。
- `bench/run.py`：adb 驱动、等待 `latest_session.json`、拉取归档、输出 `runs.csv` + `summary.md`，支持 `--dry-run`。
- `bench/README.md`。
- `scripts/check_assets.py`：检查 4 类缺失资产与环境，退出码可用于 CI。
- `docs/RUNBOOK.md`：环境、资产、构建、权限、模型配置、五级冒烟、评测、排障。

### 验证状态

- [x] `git` 基线可回滚。
- [x] `python -m py_compile bench/run.py scripts/check_assets.py`。
- [x] `python bench/run.py --list` / `--dry-run`。
- [ ] **未验证**：Gradle 构建与真机运行。本机没有 Android SDK / JDK / adb，需要在一台装好环境的机器上跑。
- [ ] **未验证**：Kotlin 改动的编译。改动均为局部、无新依赖，但仍需 `assembleDebug` 确认。

### 下一轮（Round 2）

优先级从高到低：

1. **坐标系显式化**：`ModelConfigProfile` 增加 `coordinateSpace`（auto / pixel / normalized_1000），打通 `ModelConfigActivity`、`ModelRequestOptions`、`CoordinateMapper`。
2. **`leakage_audit` v0**：读 `steps.json` + `logs.txt`，用对手 LLM 做抽取/画像/关联，输出 `leakage.json`；先支持离线跑。
3. **run manifest**：bench 侧记录 device / commit / model / toggles，写进 `runs.csv`。
4. **OCR 常驻化调研**：测 `ProcessBuilder` 启动占比，给出常驻协议设计。
5. **EntityStore 设计稿**：先出接口与迁移路径，不动现有 KVStore。

### 已知风险

- 没有 `adb`，bench 只做了 dry-run 验证；首次真机跑需要修 adb 引号/路径问题。
- `latest_session.json` 是完成信号；若 App 在 `finish` 前崩溃，bench 会超时（预期行为）。
- 任务成功仍是 App 自评，不是外部 evaluator；接 AndroidLab 前不能对外声称「benchmark 成绩」。
