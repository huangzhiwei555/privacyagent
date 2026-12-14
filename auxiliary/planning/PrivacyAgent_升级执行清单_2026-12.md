# PrivacyAgent 升级执行清单

> 版本 v1.0 ｜ 2026-12-14 ｜ 适用代码：`materials/src/app/PrivacyAgent`
> 目标：把它从"能演示的单机原型"升级为"可复现、可比较、可攻击验证的端侧 Agent testbed"。

---

## 0. 先定顺序：跑通 → 可测 → 可验证 → 性能 → 新机制

当前这套系统的真实状态：

| 维度 | 现状 | 结论 |
|---|---|---|
| 能跑 | 链路完整，但权重/so 未随包提供 | **不能开箱即跑** |
| 可比 | 4 个自建任务 × 20 次 | **不可与已有工作比较** |
| 可验证 | 只检查 prompt 里有没有原文字符串 | **不能支撑"隐私保护"主张** |
| 可扩展 | `AgentLoop` 2028 行单体，模型/执行/记录耦合 | 加新机制会越改越乱 |

所以顺序必须是：

```
第 0 周   跑通（补权重、补 so、冒烟）
第 1-4 周 可测（benchmark 适配 + 批量 runner + 修 8 个坑）
第 5-8 周 可验证（攻击评估 + 统一实体 + capability API）
第 9-12 周 性能（OCR 常驻、流水线、本地 4B）
之后      新机制（记忆、调度、RL）
```

**现在不要做**：记忆系统、端侧 RL、多 Agent、花哨 UI、换更大的端侧模型。没有测量基线之前，这些都是在沙子上盖楼。

---

## 1. 第 0 周：先让它真的跑起来

### 1.1 补齐四个缺失产物

| 缺什么 | 放到哪 | 从哪来 | 没有会怎样 |
|---|---|---|---|
| HaS-Text GGUF（约 397 MB） | `app/src/main/assets/HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf` | 元数据指向 ModelScope `TencentXuanwu/HaS_Text_0209_0___6B_Q4` | 语义脱敏降级为纯规则 |
| HaS-Image ONNX | `app/src/main/assets/has_image_onnx/sensitive_seg_best.onnx` | `HaS_Image_0209_FP32/sensitive_seg_best.pt` → `scripts/convert_has_image.py` | 视觉隐私层关闭 |
| PP-OCRv5 三个 `.nb` | `app/src/main/assets/ppocr_lite/models/`（det / rec / cls，文件名见 `OCRProcessor.kt:18-20`） | PaddleOCR Lite demo | OCR 退化为无障碍节点文本 |
| `libppocr_demo.so` | `app/src/main/jniLibs/arm64-v8a/` | Paddle-Lite 编译产物 | 同上 |

> 目录里的 `.mdl/.msc/.mv` 只是 ModelScope 下载元数据，不是权重。
> 拿不到 PP-OCR 时不要卡住：把 `enable_ppocr_engine` 关掉，先用无障碍节点跑通全链路。

### 1.2 构建

```bash
# JDK 17 + Android SDK 34 + NDK + CMake 3.22.1
# 根目录补 local.properties: sdk.dir=...
./gradlew :app:assembleDebug
./gradlew :privacy-demo-target:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r privacy-demo-target/build/outputs/apk/debug/privacy-demo-target-debug.apk
```

只编 `arm64-v8a`；`compileSdk 34`、AGP 8.5、Gradle 8.7、Kotlin 1.9.24。

### 1.3 五级冒烟测试（每级都要过）

1. **Mock**：模型配置选 `mock`，任务随便写 → 只验证主循环、步骤记录、归档是否正常。
2. **规则链路**：关 HaS、关 YOLO、关 PP-OCR → 在 demo App「表单填写」页跑“填写姓名和手机号”。
3. **视觉层**：开 YOLO → 在「图像隐私」页跑一次，确认掩码图有红框和 `VISUAL_n`。
4. **语义层**：开 HaS → 在「个人资料」页跑一次，确认姓名/地址被替换为 `NAME_n/ADDRESS_n`。
5. **真模型**：接 DeepSeek（文本 JSON）或智谱 AutoGLM（0-1000 坐标）→ 跑 `eval_tasks.json` 的 T1–T4。

### 1.4 记录第一份基线

每次 run 必须记：机型、Android 版本、App commit、模型名与量化、开关状态、API 提供商、开始时间。

**验收**：T1–T4 各跑 3 次，能导出 `report.md`；任一步骤都能在「执行记录」里看到原图（若开启）/掩码图/prompt/响应/五段耗时。

---

## 2. 第 1–4 周：从“能跑”到“能测”

### 2.1 双模式 benchmark 适配

| 模式 | 执行层 | 任务来源 | 用途 |
|---|---|---|---|
| native | 现有 Accessibility | `bench/tasks/*.yaml` + `eval_tasks.json` | 真机、真实 App、快速迭代 |
| benchmark | AndroidLab / AndroidWorld 的 ADB 动作接口 | 官方任务集（138 / 116） | 与论文数字可比 |

做法：把 `ActionSink` 抽出来（见第 5 节），native 用 `ActionExecutor`，benchmark 用 ADB 适配器；**隐私管线完全不动**。

建议先 native、后 benchmark。不要一上来追 138 个任务，先跑通 10 个再扩。

### 2.2 批量实验 runner

需要给 App 加一个 **debug-only 的自动启动入口**（现在只能手点）：

```bash
adb shell am start -n com.privacy.agent/.ui.MainActivity \
  --es task "填写姓名和手机号" --ez auto_start true
```

`bench/run.py` 负责：

- 设备锁、安装、启动、超时、重试；
- 每轮结束 `adb exec-out run-as com.privacy.agent tar -c files/eval_sessions | tar -x`；
- 聚合 `summary.json` / `steps.csv` 成一张总表；
- 结果目录：`results/<date>/<run_id>/`。

### 2.3 Run manifest 与 step schema

现在只有 `summary.json`，缺“这次结果对应哪份代码、哪个模型、哪些开关”。补：

```json
{
  "run_id": "...",
  "git_commit": "...",
  "device": "OnePlus Ace 6 / Android 16",
  "model": {"name": "...", "provider": "...", "quant": "..."},
  "toggles": {"ocr": true, "has": true, "yolo": true, "strict_gate": true},
  "task_set": "eval_tasks_v1",
  "started_at": 0
}
```

Step 级再补三个字段：`privacy_entities`（实体 ID/类型/span/模态/置信度）、`prompt_hash`、`coordinate_space`。

### 2.4 先修这 8 个坑

| # | 位置 | 问题 | 修法 | 影响 |
|---|---|---|---|---|
| 1 | `OpenAICompatibleProvider.kt:139` | 不发送图片时仍对整张 mask 做 base64 | 先判断 `route.sendVisionInput` 再编码 | 每步省几十到几百 ms |
| 2 | `PrivacyContextOrchestrator.kt:177` | 文本适配器没有 `字段=占位符` 段，纯文本模型不知道 `TEXT_1` 里是手机号 | 把 `appendKnownPrivacyContext` / `appendPrivacyPlaceholderSection` 也接到文本适配器 | 文本路线可用性直接提升 |
| 3 | `CoordinateMapper.kt:52` | JSON 协议默认按“发送图像素”解释，模型若返回 0–1000 会点错 | 在模型配置里加 `coordinate_space: auto/pixel/normalized_1000` | 消除一类系统性点偏 |
| 4 | `PrivacyGatekeeper.kt:420` | `replaceNormalized` 最坏 O(n²)，长 prompt 会卡 | 单次扫描或正则替换；限制 prompt 长度 | 稳定性 |
| 5 | `HaSTextRedactor.kt:402` | 靠前后 12 字符锚点回填，重复词/长文本会失配 | 改用 HaS 的结构化标签 + `Pair/Seek`，或让模型直接输出 span | 语义脱敏准确率 |
| 6 | `AgentLoop.kt:1637` | 按所有标点（含逗号、句号）拆子任务，地址会被拆散 | 只按强分隔符 + “然后/再/接着/随后”拆，或让模型先规划 | 长任务稳定性 |
| 7 | `PlaceholderFormatter.kt:8` | 全局计数器，`TEXT_n` 跨步一直涨 | 每步重置 `TEXT` 计数，或加 step 前缀 | 上下文可读性 |
| 8 | `OpenAICompatibleProvider.kt:152` | 错误提示是乱码（编码问题） | 修源文件 UTF-8 | 调试体验 |

### 2.5 产出第一张总表

列：`任务集 / 模型 / 隐私开关 / 成功率 / 平均步数 / P50 单步 / P95 单步 / 截图 / OCR / 脱敏 / 掩码 / 模型 / 执行 / PII 命中数 / 守门拦截数`。

**验收**：同一配置连跑两遍，成功率差 ≤ 5pp；任何人拿到 `results/` 能复现 `report.md`。

---

## 3. 第 5–8 周：把“隐私保护”变成“可攻击验证”

这是从工程项目变成研究工作的关键一步。

### 3.1 `leakage_audit`：三类攻击

输入：一个 run 的 `prompt`、`response`、`mask`、`steps.json`、标注。

| 攻击 | 做法 | 指标 |
|---|---|---|
| 抽取 | 对手 LLM 读 prompt，列出所有能推断的 PII | ASR（抽取成功率） |
| 画像 | 聚合整条轨迹，推断年龄/性别/收入/位置等 | AUC |
| 关联 | 同一实体跨步骤、跨 App 的再识别 | linkage rate |

输出每 run 一个 `leakage.json` + 每步热力图。**这是最快能写成论文的一张表。**

### 3.2 `EntityStore`：统一实体模型

现在实体信息散在 `MaskedRegion`、`textBlockBindings`、`privacyValues` 里，且文本块被替换成 `TEXT_n` 后，内部 `PHONE_1` 与块的对应关系只存在于内存 Map。

改成：

```kotlin
data class Entity(
  val id: String,          // E_0001
  val type: String,        // phone/name/address/...
  val value: String,       // 加密存储
  val spans: List<Span>,   // 文本区间 / OCR 框 / 节点
  val modality: String,    // task/ocr/a11y/vision
  val confidence: Float
)
```

- 替换 `PrivacyKVStore` 的 `(value, category)` 键；
- 跨任务文本、OCR、节点树、掩码图共用同一个 `entity_id`；
- 加解密沿用现有 SQLCipher + Keystore。

### 3.3 把 HaS 用对

当前只用了 `Redact private info with [NAME], [ADDRESS], [SENSITIVE]` 这一种简化 prompt，浪费了模型卡里的 6 种原子能力（NER / Hide_with / Hide_without / Pair / Split / Seek）和三级语义标签。

三条路，按成本排序：

1. **先用满能力**：`NER → Hide_with → Pair`，把映射表直接产出来，不再靠锚点回填。
2. **换模型**：1.7B/4B + 结构化 JSON 输出（span + type），手机 NPU 跑。
3. **微调**：收集中文 UI PII 数据做 LoRA（这是第二年的事）。

### 3.4 `Capability API`：从“给值”到“给能力”

`PrivacyGatekeeper` 现在做的是字符串替换 + 分类校验。往上走一层：

```json
{"op": "compare", "entities": ["E_12", "E_13"], "field": "price"}
{"op": "rank", "entities": ["E_12","E_13","E_14"], "order": "asc"}
{"op": "validate", "entity": "E_09", "rule": "phone"}
```

端侧执行，只回 `true/false`、排名、枚举。模型永远拿不到原始值，但能完成“买最便宜的”这类任务。

**验收**：在 20 个真实 App 上，对手抽取率相对当前基线下降 ≥ 50%，任务成功率下降 ≤ 5pp。

---

## 4. 第 9–12 周：性能与本地化

| 优化 | 现状 | 做法 | 预期 |
|---|---|---|---|
| OCR 常驻 | 每步 `ProcessBuilder` 起一次 `libppocr_demo.so` | 改成常驻进程 stdin/stdout 协议，或 JNI 直调 | 省 100–300 ms/步 |
| 流水线 | 截图 → OCR → 脱敏 → 掩码 → 模型全串行 | OCR 与 YOLO 并行；HaS 与 YOLO 并行；动作后预取下一帧 | 单步降 20–30% |
| 图片编码 | 总是整图 base64；云端 PNG 原尺寸 | 按需编码；统一压到 1280 / JPEG 82 | 省带宽与内存 |
| 本地决策 | 依赖云或局域网 | vLLM/llama.cpp 起 AutoGLM-Phone-9B（4bit），走 AutoGLM 协议 | 目标 1.5 s/步 |
| 功耗 | 无数据 | 每步记电流/温度；空闲释放 NPU | 为后续调度论文留基线 |

**验收**：单步 P50 ≤ 1.8 s、P95 ≤ 3 s；有能耗与温升曲线。

---

## 5. 架构：加五个接口，不要重写主循环

`AgentLoop` 现在把感知、隐私、上下文、模型、执行、记录全串在一个 2028 行的函数里。不要一次重写，按边界抽接口：

```kotlin
interface PerceptionSource { suspend fun capture(): Observation }
interface PrivacyPolicy {
    fun transform(obs: Observation): PrivateObservation
    fun restore(text: String): String
    fun audit(run: RunContext): LeakageReport
}
interface ContextBuilder { fun build(state: AgentState): Prompt }
interface ActionSink { suspend fun execute(action: AgentAction): ActionResult }
interface RunRecorder { fun step(record: StepRecord); fun finish(result: RunResult) }
```

主循环只依赖接口。这样 benchmark 适配、记忆、调度、端侧 RL 都是插件，而不是改主循环。

**原则**：先抽接口、行为不变；有测试再重构。

---

## 6. 指标体系（从第一天就统一）

| 层级 | 指标 | 采集方式 |
|---|---|---|
| 任务 | 成功率、平均步数、过早 finish 率 | session summary |
| 性能 | 五段耗时 P50/P95、单步能耗、温升 | StepData + 系统 API |
| 隐私 | 实体召回/精确率、出站拦截数、对手 ASR、画像 AUC、关联率 | leakage_audit |
| 可用性 | 隐私模式下成功率相对基线下降 | 对照实验 |
| 成本 | prompt/completion token、流量 | provider 返回 |

---

## 7. 风险与边界

| 风险 | 应对 |
|---|---|
| 权重拿不到 | 先用规则 + 无障碍节点跑通；模型层用接口占位，不阻塞 |
| AndroidLab 适配成本高 | 先 native 10 任务，再标准集；不要一开始追 138 |
| 隐私主张被质疑 | 没有攻击评估前，不写“不泄露”，只写“未观察到明文出站” |
| 过度重构 | 只抽接口，不改行为；每次重构后跑同一组回归任务 |
| 真实 App 风控 | 用 demo App + 开源 App；不碰支付/银行；不绕过验证码 |
| 数据合规 | 合成数据为主；真人数据知情同意、本地处理 |

---

## 8. 分工（按 6–8 人）

| 角色 | 人数 | 负责 |
|---|---|---|
| 平台/评测 owner | 1 | runner、manifest、CI、金标机 |
| 系统/性能 | 2 | OCR 常驻、流水线、本地 4B、能耗 |
| 隐私/攻击 | 2 | leakage_audit、EntityStore、capability API |
| 模型/数据 | 1–2 | HaS 用满能力、1.7B/4B 结构化输出、标注 |
| 学生 owner | 1 | 任务拆分、论文表、对外 demo |

---

## 9. 本周就能做的 7 件事

- [ ] 把四个模型/so 补齐，`assembleDebug` 成功。
- [ ] Mock 模式跑通一次完整任务，确认 `eval_sessions` 目录结构。
- [ ] demo App 的「表单填写」页跑通规则链路，截一张掩码图。
- [ ] 接一个真模型（DeepSeek 文本或智谱 AutoGLM），跑 T1。
- [ ] 建 `bench/` 目录，写 10 个 YAML 任务 + `run.py` 骨架。
- [ ] 加 debug 启动入口（`--es task`），用 adb 起一次任务。
- [ ] 把 8 个坑里第 1、2、8 个先修掉（成本最低、收益最直接）。

---

## 附录 A：代码地图

| 模块 | 文件 |
|---|---|
| 主循环/拆任务/填表 | `app/src/main/java/com/privacy/agent/agent/AgentLoop.kt` |
| 隐私编排 | `.../privacy/PrivacyProcessor.kt`、`PrivacyPipeline.kt` |
| 语义脱敏 | `.../privacy/HaSTextRedactor.kt` |
| 视觉检测 | `.../privacy/HaSYoloDetector.kt` |
| 守门 | `.../privacy/PrivacyGatekeeper.kt` |
| 上下文适配 | `.../prompt/PrivacyContextOrchestrator.kt` |
| 模型请求/解析 | `.../cloud/OpenAICompatibleProvider.kt`、`ModelResponseParser.kt` |
| 无障碍 | `.../accessibility/PrivacyAgentAccessibilityService.kt` |
| 加密映射 | `.../privacy/PrivacyKVStore.kt` |
| 记录/归档 | `.../util/StepDataStore.kt`、`.../storage/SessionStore.kt` |
| 测试任务 | `app/src/main/assets/eval_tasks.json` |
| 测试 App | `privacy-demo-target/` |

## 附录 B：关键参数速查

| 参数 | 值 | 位置 |
|---|---|---|
| 每子任务最大步数 | 20 | `AgentLoop.MAX_STEPS` |
| 步间延迟 | 1500 ms | `AgentLoop.STEP_DELAY_MS` |
| 连续 wait 上限 | 3 | `AgentLoop.MAX_CONSECUTIVE_WAITS` |
| OCR 子进程超时 | 30 s | `OCRProcessor.PROCESS_TIMEOUT_MS` |
| YOLO 输入/阈值 | 640 / 0.25 / 0.45 | `HaSYoloDetector` |
| HaS 上下文/线程/输出 | 384 / 2 / 24 tokens | `HaSTextRedactor` |
| HaS 批量/会话预算 | 24 条 / 1600 字符 / 32 次 | `HaSTextRedactor` |
| 坐标系 | AutoGLM 0–1000；JSON 像素 | `AutoGLM` / `CoordinateMapper` |
