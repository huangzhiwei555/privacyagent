# PROJECT_SNAPSHOT — PrivacyAgent

> 生成日期：2026-12-15
> 最近更新：2026-12-17（Round 23：APK 用最新源码重打并替换 Release，包含 Round 17–22 的提示词/采样/预算改动）
> 仓库：https://github.com/huangzhiwei555/privacyagent
> Release：https://github.com/huangzhiwei555/privacyagent/releases/tag/v0.1.0
> 写快照前的 `main`：`06ef7d3`（本文件随后续提交入库）
> 权威变更记录：`docs/UPGRADE_LOG.md`（先读它，再看本文件）

---

## 0. 给下一位 AI 的 30 秒摘要

- 这是一个 Android 端云协同 GUI Agent 原型：截图/OCR/无障碍 → 端侧隐私脱敏 → 掩码图 → 模型决策 → 无障碍执行 → 逐步留证。
- 我们已经把它从“毕设演示”推进成“可构建、可测试、可审计”的 testbed：
  - Kotlin 编译通过；**Round 23（2026-12-17）完整 debug APK 按最新源码重打成功**：`app-debug.apk` **712,785,510 B（679.7 MiB）**，含 Round 17–22 的 few-shot / 采样默认值 / 提示词模板与 4k 预算改动，内置 GGUF + ONNX + PP-OCR 3×`.nb` + `libppocr_demo.so`/`libpaddle_light_api_shared.so`/`libllama-jni.so`，debug 签名 + zipalign 校验通过（旧基线 36.1 MB 为不含权重的降级包；上一版 Round 15 为 712,671,286 B）；
  - **47 个 Kotlin 单测 + 32 个 Python 单测全部通过**（Round 17 few-shot 4 个 + Round 18 采样默认值 3 个 + Round 19 模板冻结/截断 4 个 + Round 20 总预算 3 个；Round 21 将估算改为精确 Qwen tokenizer，测试数不变）；
  - 有 bench runner、泄漏抽取审计（正则 + LLM）、画像审计、Pareto 汇总、时序分析、外部评测器接口；
  - 有 EntityStore Phase 0 和 ActionSink 执行边界。
- **还没真机跑过**（`adb devices` 可运行但无设备连接）；**ONNX 已转换校验通过（Round 13），PP-OCR 资产已补齐（Round 14，9/9 ready），完整 APK 已用最新源码重打（Round 23）**；**AndroidLab/AndroidWorld 还没接**。
- 下一步请从「第 9 节」开始：真机安装 Round 23 APK 做五级冒烟、跑第一张测量表。（Release `v0.1.0` 的 `app-debug.apk` 已于 2026-12-17 替换为 Round 23 最新源码包，712,785,510 B，SHA-256 `08af8d20…`，GitHub asset digest 一致；发行说明已同步更新。）
- 硬约束：**权重/APK/工具链不进 git**；`entity_store_enabled` 默认关；审计默认只允许本地/私网 LLM endpoint；不要上传真实用户数据。

---

## 1. 项目目标

### 1.1 团队背景

- 端侧智能团队，在清华大学任炬老师指导下开展工作。
- 长期方向：**可信端侧智能体运行时（Trusted On-Device Agent Runtime）**，聚焦三块：
  - 控制面 **NTK**：隐私按需披露（把“给原始值”变成“给受限能力”）；
  - 记忆面 **VaultMem**：跨模态实体、加密索引、可遗忘；
  - 执行面 **Agent-Serve**：OCR/脱敏/规划流水线、动作边界。
- 更长的方向对齐任老师团队的四个方向：端侧推理 infra、端侧记忆、端侧强化学习、端侧具身智能。

### 1.2 当前工程目标（会话 goal）

> 持续把 PrivacyAgent 从演示原型推进为可复现、可比较、可攻击验证的端侧 Agent testbed：完成模型/构建跑通、benchmark 与批量评测、泄漏攻击评估、性能优化，并保持代码、脚本与文档同步演进。

当前会话的 goal 处于 **paused**（roundsStarted=10/12）；恢复后从第 9 节继续。

### 1.3 源材料

- 毕设：熊沂冰《面向 Android 的 AI 个人小助手》（湖南人文科技学院，2026 届），工程代号 PrivacyAgent。
- 相关论文 5 篇与原始材料在 `auxiliary/`。
- 项目当前状态以代码 + `docs/UPGRADE_LOG.md` 为准，不要相信旧聊天记录里的测试数量/构建结论。

---

## 2. 必须遵守的约定规则

### 2.1 仓库与版本

1. 分支：`main`；远端 `origin` = `https://github.com/huangzhiwei555/privacyagent.git`。
2. 提交信息用前缀：`build:`、`docs:`、`bench:`、`audit:`、`entity:`、`action:`、`models:`，说清“改了什么/为什么”。
3. **不要提交**：权重（`*.gguf/*.onnx/*.nb/*.so/*.pt`）、APK、`app/build/`、`.gradle/`、`local.properties`、`tools/`、日志、`bench/results/`、`bench/tests/_work/`。
4. 大文件只放 GitHub Release 或说明下载方式；当前 Release 已放 APK，权重靠 `scripts/fetch_models.py`。
5. `auxiliary/papers/` 是第三方论文，公开仓库的再分发权限需自行确认；仓库目前**没有 LICENSE**。
6. 任何行为变化都用开关隔离（默认关），并更新 `docs/UPGRADE_LOG.md` 与 `docs/RUNBOOK.md`。

### 2.2 构建与测试

1. 改 Kotlin 后至少跑：
   ```bash
   python scripts/android_env.py --compile
   ```
   它使用 `-PskipNative`，不需要 NDK。
2. 改 Python 后跑：
   ```bash
   python scripts/verify_all.py     # py_compile + 32 个 Python 测试 + JSON + 资产检查
   ```
3. 改 JVM 测试/核心纯 Kotlin 类后跑：
   ```bash
   ./gradlew -PskipNative :app:testDebugUnitTest --no-daemon
   ```
4. 完整 APK（含 llama.cpp 原生构建）：
   ```bash
   python scripts/android_env.py --assemble
   ```
   需要 NDK + CMake；受限沙箱会卡在 CMake 的 `try_compile`，需普通终端或完整权限。
5. 环境要求：JDK 17、compileSdk 34、targetSdk 34、minSdk 26（**实际截图需要 Android 11 / API 30+**）、只编 `arm64-v8a`。
6. 不要在没有编译/测试证据时声称“通过”。

### 2.3 隐私与安全默认值

1. 原始截图默认不落盘（`save_original_screenshots=false`）；**基线模式**才会保存并发送原图，仅用于对照实验。
2. `strict_outbound_gate` 默认 true：prompt 里出现任何原始敏感值就阻断该步。
3. `entity_store_enabled` 默认 false（Phase 0 只观察，不改行为）。
4. LLM 审计（`leakage_audit` / `profile_audit`）默认只允许 localhost / 私网 endpoint；公网必须显式 `--allow-remote`。
5. 不得把真实用户 PII 上传到公网/第三方模型；测试用 `privacy-demo-target` 的合成数据。
6. 本机 `models_download_manifest.json` 只记录路径/大小/SHA-256，不记原文。
7. 不要为了“跑通”绕过无障碍/风控/验证码。

### 2.4 代码风格

- Kotlin：现有风格即可；新类放进 `com.privacy.agent.<domain>` 对应包。
- 纯 JVM 逻辑优先（例如 EntityStore），方便单测；Android 依赖放适配器。
- 新增行为先加开关，默认关；保证旧任务回归。
- 测试放 `app/src/test/java/...` 或 `bench/tests/`，不要在测试里依赖外网/真实设备。

---

## 3. 已完成内容（有证据）

### 3.1 构建

| 项 | 结果 |
|---|---|
| Kotlin 编译 | `BUILD SUCCESSFUL`（`compileDebugKotlin`） |
| 完整 APK | `BUILD SUCCESSFUL in 1m 8s`，`app-debug.apk` **36.1 MB** |
| 完整 APK（Round 15，内置权重） | `BUILD SUCCESSFUL in 30s`（43 tasks: 6 executed / 37 up-to-date），`app-debug.apk` **712,671,286 B**，SHA-256 `59d8be8ae94b78f637862234f895aa0e9658e308c189524329cedfbdee521d3b`；`apksigner verify` 通过（Debug 证书 `aef88419…` / `f7a603f4…`）；`zipalign -c -v 4` 通过；935 entries |
| 完整 APK（Round 23，最新源码，2026-12-17） | `BUILD SUCCESSFUL in 18s`（43 tasks: 6 executed / 37 up-to-date），`app-debug.apk` **712,785,510 B**，SHA-256 `08af8d2094648a41f371b4005565e0445ba8d71a501189007ea06faa3b7b390f`；含 Round 17–22 提示词/采样/预算改动及全部权重；`apksigner verify` 通过（Debug 证书 `aef88419…`）；`zipalign -c -v 4` 通过；935 entries |
| 包内关键资产（Round 15） | GGUF 396,704,576 B；ONNX 248,496,826 B；`.nb` det 5,001,214 / rec 16,718,470 / cls 1,054,222；`libppocr_demo.so` 16,889,832、`libpaddle_light_api_shared.so` 3,729,624、`libllama-jni.so` 63,589,624、`libonnxruntime.so`、`libc++_shared.so` 等 |
| 原生库 | `libllama-jni.so`、`libc++_shared.so`、`libomp.so`、`libonnxruntime.so`、`libonnxruntime4j_jni.so`、`libsqlcipher.so` |
| demo App | `privacy-demo-target-debug.apk` **0.8 MB** |
| aapt2 校验 | `com.privacy.agent`，versionName 1.0，minSdk 26，targetSdk 34 |
| Release | `v0.1.0`：`app-debug.apk` 已替换为 Round 23 最新源码包（712,785,510 B，2026-12-17 上传，asset digest = SHA-256 `08af8d2094648a41f371b4005565e0445ba8d71a501189007ea06faa3b7b390f`）；`privacy-demo-target-debug.apk` 812,176 B |

> Release 的 `app-debug.apk` 已替换为 Round 23 最新源码包（712,785,510 B，含 GGUF + ONNX + PP-OCR 及 Round 17–22 提示词改动，2026-12-17 上传，GitHub 显示的 digest 与本地 SHA-256 一致），发行说明已改为“权重已内置 / 47 Kotlin tests / 已纳入提示词稳定化”；APK 本身仍不入 git（`.gitignore` 排除），只做 Release 附件。

### 3.2 测试

| 套件 | 数量 | 结果 |
|---|---|---|
| Kotlin JVM 单测 | 47（10 个测试类） | 0 failure / 0 error（Round 21：`-PskipNative :app:testDebugUnitTest` 47/47，BUILD SUCCESSFUL in 18s；其中 3 个精确 token 测试需 `tools/tokenizers/qwen2.5/tokenizer.json`，缺失时 JUnit skip） |
| Python 单测 | 32（7 个测试文件） | OK（`python -S -m unittest discover -s bench/tests` 32/32；sandbox 下 `verify_all` 的 unittest 因 safe-delete 批量删除守卫 3/4，非代码失败） |
| `scripts/verify_all.py` | 4 项检查 | 4/4 passed（2026-12-14 基线）；2026-12-15 sandbox 下 3/4（unittest 被 safe-delete 守卫拦，见上） |

Kotlin 测试类：`ActionExecutorTest`(6)、`AutoGlmActionParserTest`(5)、`CoordinateMapperTest`(3)、`ModelResponseParserTest`(3)、`PrivacyDetectionEvaluatorTest`(2)、`EntityStoreTest`(10)、`PrivacyGatekeeperTest`(4)、`PromptFewShotTest`(4)、`ModelRequestOptionsTest`(3)、`PromptStabilityTest`(7)。

### 3.3 代码/工具产出

- **bench**：任务集、批量 runner、可插拔评测器、泄漏审计、画像审计、Pareto、时序分析。
- **scripts**：资产检查、资产放置/SHA manifest、ModelScope 权重下载、Qwen tokenizer 下载（`fetch_qwen_tokenizer.py`）、ONNX 转换脚本、构建环境入口、一键离线自检。
- **Android 端**：EntityStore Phase 0、EntityStore 观察接线（默认关）、ActionSink 边界、坐标空间显式配置、文本适配器补占位符上下文、按需 mask 编码、debug 启动入口、`prompt/PromptFewShot.kt`（Round 17：AutoGLM/JSON 系统提示固定 few-shot 示例）、采样默认值中性化（Round 18：`top_p=1.0`、`frequency_penalty=0.0`，`temperature=0.0` 不变）、提示模板冻结与历史截断（Round 19：`prompt/PromptTemplate.kt` + `prompt/PromptBudget.kt`）、总预算上限与精确 tokenizer 计数（Round 20/21：`prompt/QwenTokenizer.kt` 加载 Qwen2.5 `tokenizer.json` 的 ByteLevel BPE，删除启发式 `estimateTokens`）、按 Qwen token 下调到 4k 档（Round 22：任务 160 字、观察 5×120、最近步 3×90/70、历史 4×120、已知 4×150、分析块 7×120、OCR 20×80、元素 16×60；实测最坏 **3,592 字 / 3,419 Qwen tokens**，典型 306 字 / **150 tokens**，`TOTAL_PROMPT_MAX_CHARS=4500`、`TOTAL_PROMPT_MAX_TOKENS_QWEN=4096`，与 Python tiktoken 交叉验证一致）。
- **文档**：RUNBOOK、UPGRADE_LOG、EntityStore 设计、P3 Related Work（`docs/P3_RELATED_WORK.md`，已纳入 SecureGate ACL 2026、FKL TMC 2026、PPFedIT TIST 2026、GAM+LPP ACL 2026、SHE-LoRA ICLR 2026，含对比表与英文 Related Work 草稿）、GitHub 指南。
- **auxiliary**：毕设论文、5 篇论文、原始毕设 zip、方向路线图/启动 PPT/升级清单。

### 3.4 已下载的权重（本地，未入库）

| 文件 | 大小 | 状态 |
|---|---|---|
| `HaS_Text_0209_0.6B_Q4_K_M.gguf` | 378.3 MB | 已放 `app/src/main/assets/HaS_Text_0209_0.6B_Q4/` |
| `sensitive_seg_best.pt` | 119.0 MB | 已放 workspace `tools/models/HaS_Image_0209_FP32/` |
| `sensitive_seg_best.onnx` | 237.0 MB | **已转换**（2026-12-15，Round 13），放 `app/src/main/assets/has_image_onnx/`；opset 13，输入 `images (1,3,640,640)`，onnxruntime 推理校验通过 |
| PP-OCRv5 `.nb` ×3 | 5.0 MB / 16.7 MB / 1.05 MB | **已获取**（Round 14），放 `app/src/main/assets/ppocr_lite/models/`：`PP-OCRv5_mobile_det.nb` / `_rec.nb` / `PP-LCNet_x0_25_textline_ori.nb` |
| `libppocr_demo.so` | 16.9 MB | **已编译**（Round 14），Paddle-Lite-Demo `develop` 源码 + NDK 26，放 `app/src/main/jniLibs/arm64-v8a/` |
| `libpaddle_light_api_shared.so` | 3.7 MB | **已获取**（Round 14，`libppocr_demo.so` 的 `DT_NEEDED` 依赖），放 `app/src/main/jniLibs/arm64-v8a/` |

`scripts/check_assets.py` 当前结果：**9/9 ready**（GGUF + ONNX + PP-OCR det/rec/cls `.nb` + `libppocr_demo.so` + labels/config 全部就位；`libpaddle_light_api_shared.so` 不在该脚本清单内，但同样必须放在 jniLibs）。

---

## 4. 仓库文件清单（关键项）

### 4.1 根目录

```
README.md                       项目入口
gradle/ gradlew gradlew.bat     Gradle 8.7 wrapper
build.gradle.kts                AGP 8.5 / Kotlin 1.9.24
settings.gradle.kts             :app + :privacy-demo-target
gradle.properties               JDK 17 / JVM 参数
models_download_manifest.json   权重路径/大小/SHA-256（相对路径）
.gitignore                      权重/APK/构建/日志排除
```

### 4.2 app（主程序）

- 主循环：`app/src/main/java/com/privacy/agent/agent/AgentLoop.kt`
- 执行边界：`.../action/ActionExecutor.kt`（`ActionSink`、`AccessibilityActionSink`）
- 无障碍：`.../accessibility/PrivacyAgentAccessibilityService.kt`
- 隐私管线：`.../privacy/`
  - `PrivacyProcessor.kt`、`PrivacyPipeline.kt`
  - `RuleBasedRedactor.kt`、`HaSTextRedactor.kt`、`HaSYoloDetector.kt`
  - `PrivacyKVStore.kt`、`PrivacyGatekeeper.kt`、`PlaceholderFormatter.kt`
  - `Entity.kt`、`EntityStore.kt`（Phase 0）
  - `FillFieldCategory.kt`、`MaskedRegion.kt`、`PixelTextLocator.kt`、`TextRegionLocator.kt`
- 上下文：`.../context/PrivacyAgentProgram.kt`、`PrivacyAwareSTP.kt`、`SemanticRole.kt`
- Prompt 适配：`.../prompt/PrivacyContextOrchestrator.kt`、`AgentPromptBuilder.kt`
- 模型请求/解析：`.../cloud/`（`OpenAICompatibleProvider.kt`、`ModelResponseParser.kt`、`AutoGlmActionParser.kt`、`CoordinateMapper.kt`）
- 模型配置：`.../model/`（`ModelConfigProfile.kt`、`ModelConfigRepository.kt`、`ModelRequestOptions.kt`、`SecureApiKeyStore.kt`）
- 记录/归档：`.../util/StepDataStore.kt`、`.../storage/SessionStore.kt`
- 评估：`.../eval/`（`MetricsCollector.kt`、`PrivacyDetectionEvaluator.kt`、`EvaluationHelper.kt`）
- 原生：`app/src/main/cpp/`（`CMakeLists.txt`、`native-lib.cpp`、完整 `llama_cpp/`）
- 原生库（不在 git，`.gitignore` 的 `app/src/main/jniLibs/`）：`app/src/main/jniLibs/arm64-v8a/`（`libppocr_demo.so`、`libpaddle_light_api_shared.so`）
- 测试：`app/src/test/java/com/privacy/agent/...`

### 4.3 bench

```
bench/run.py               adb 批量任务 runner（app/demo/command 评测器）
bench/evaluate.py          可插拔评测器
bench/leakage_audit.py     泄漏抽取审计（正则 + LLM 抽取）
bench/profile_audit.py     画像推断审计（AIA）
bench/pareto.py            隐私-效用汇总
bench/analyze.py           六段耗时 + 失败分类
bench/llm_client.py        共享 OpenAI 兼容客户端
bench/tasks/tasks.json     10 个 demo 任务
bench/ground_truth/demo_pages.json  demo 6 页 PII 真值 + attributes
bench/tests/               32 个 Python 测试 + fixtures
```

### 4.4 scripts

```
scripts/check_assets.py        检查 9 项资产
scripts/bootstrap_models.py    从目录/单文件放置权重 + SHA manifest
scripts/fetch_models.py        从 ModelScope 下载 GGUF 与 .pt（断点续传）
scripts/convert_has_text.py    HF safetensors→ONNX（应用实际走 GGUF）
scripts/convert_has_image.py   YOLO .pt→ONNX（需 ultralytics）
scripts/android_env.py         定位 JDK/SDK，--check/--compile/--assemble
scripts/verify_all.py          离线一键检查
```

### 4.5 docs

```
docs/RUNBOOK.md      构建、权重、权限、模型配置、五级冒烟、评测、排障
docs/UPGRADE_LOG.md  12 轮变更记录（权威）
docs/ENTITY_STORE.md 实体模型设计与 5 个迁移阶段
docs/USING_GITHUB.md 上传/后续提交
```

### 4.6 auxiliary（辅助材料，62 MB）

```
auxiliary/thesis/        毕设终稿 docx
auxiliary/papers/        5 篇论文 + 介绍 txt
auxiliary/archives/      原始毕设材料 zip
auxiliary/planning/      方向路线图、启动 PPT、升级执行清单
```

### 4.7 本地环境（不在 git）

当前机器的工具链与权重：

```
<workspace>/tools/jdk                        Amazon Corretto 17
<workspace>/tools/android-sdk                platform 34/build-tools 34/CMake/NDK
<workspace>/tools/gradle-home                Gradle 8.7 缓存
<workspace>/tools/gh                         GitHub CLI（本会话用）
<workspace>/tools/gh-config                  gh 登录配置
<workspace>/tools/models/HaS_Image_0209_FP32/sensitive_seg_best.pt
```

`<workspace>` = `C:\Users\huangzhiwei\Documents\deepseek-harness\default-workspace`。

---

## 5. 运行架构（一次任务的流程）

```
MainActivity(task)
  → AgentForegroundService
  → AgentLoop.executeTask
      任务文本先脱敏 → 按标点/连接词拆子任务（最多 20 步/子任务，步间 1.5s）
      每一步：
        1. 截图（隐藏悬浮窗）→ OCR + 无障碍节点树
        2. PrivacyPipeline:
           正则 → 标签-值邻近 → HaS-Text 批量语义脱敏 → YOLO 视觉 →
           占位符（PHONE_1…）+ TEXT_n 块 + 掩码图/诊断图
        3. 上下文适配：AutoGLM（0–1000 坐标）/ 视觉 JSON / 文本 JSON
        4. 出站守门（PrivacyGatekeeper）
        5. 模型请求 → 解析（AutoGLM/JSON）→ 坐标映射
        6. 入站守门：占位符还原、字段类别校验、拦截编造 PII
        7. ActionSink 执行（默认 AccessibilityActionSink）
        8. StepDataStore 记录
      结束：填表校验/子任务推进 → SessionStore 归档
```

关键开关（`SharedPreferences` 名 `privacy_agent`）：

- `strict_outbound_gate`（默认 true）
- `entity_store_enabled`（默认 false）
- `save_original_screenshots`（默认 false）
- `save_debug_overlays`（默认 false）
- `enable_ppocr_engine` / `enable_yolo_image_model` / `enable_llama_text_model`（默认 true）
- `baseline_experiment_mode`（默认 false）、`split_task_mode`（默认 true）
- 模型配置里还有 `coordinate_space`（auto/pixel/normalized_1000）

debug 包 intent 入口（`MainActivity`）：

```bash
adb shell am start -n com.privacy.agent/.ui.MainActivity \
  --es task "..." --ez auto_start true \
  --ez baseline false --ez split_task true --ez save_assets true \
  [--es model_profile <id>] [--es coordinate_space pixel]
```

`privacy-demo-target` 支持 `--ei page 0..5`（个人资料/聊天/订单/表单/图片隐私/长页面）。

---

## 6. 构建、运行与验证命令

### 6.1 本机（当前 workspace）

```powershell
cd "C:\Users\huangzhiwei\Documents\deepseek-harness\default-workspace\materials\src\app\PrivacyAgent"
python scripts/verify_all.py
python scripts/android_env.py --check
python scripts/android_env.py --compile
python scripts/android_env.py --assemble      # 需要完整权限，沙箱会卡 CMake
```

`android_env.py` 会设置 `JAVA_HOME/ANDROID_HOME/ANDROID_USER_HOME/GRADLE_USER_HOME`，避免写 `~/.gradle`、`~/.android`。

### 6.2 权重

```bash
python scripts/fetch_models.py               # 下载 HaS-Text GGUF 与 HaS-Image .pt
python scripts/check_assets.py               # 9/9 ready（当前；ONNX + PP-OCR 已补齐）
python scripts/bootstrap_models.py --from-dir <已整理目录>
```

手动补 PP-OCR：

- `app/src/main/assets/ppocr_lite/models/PP-OCRv5_mobile_det.nb`
- `.../PP-OCRv5_mobile_rec.nb`
- `.../PP-LCNet_x0_25_textline_ori.nb`
- `app/src/main/jniLibs/arm64-v8a/libppocr_demo.so`
- `app/src/main/jniLibs/arm64-v8a/libpaddle_light_api_shared.so`（`libppocr_demo.so` 的 `DT_NEEDED` 依赖，必须一起放）

ONNX：

```bash
pip install ultralytics onnx onnxruntime
python scripts/convert_has_image.py \
  --model_path <workspace>/tools/models/HaS_Image_0209_FP32/sensitive_seg_best.pt \
  --output_dir app/src/main/assets/has_image_onnx
```

### 6.3 测试

```bash
python scripts/verify_all.py
./gradlew -PskipNative :app:testDebugUnitTest --no-daemon
```

### 6.4 真机（还没做）

1. `adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. `adb install -r privacy-demo-target/build/outputs/apk/debug/privacy-demo-target-debug.apk`
3. 开启无障碍服务；按需授予悬浮窗。
4. 模型配置页填 provider（AutoGLM/DeepSeek/Ollama 等）。
5. 按 `docs/RUNBOOK.md` §6 跑五级冒烟。

---

## 7. 评测与审计用法

```bash
# 批量任务（默认用 app 自评；demo/command 可换）
python bench/run.py --task T01 --repeat 3 --label smoke --evaluator demo
python bench/run.py --all --repeat 3 --baseline on --label baseline

# 泄漏抽取（正则 + 可选 LLM）
python bench/leakage_audit.py --results bench/results/<timestamp>
python bench/leakage_audit.py --results ... --llm-endpoint http://127.0.0.1:8000/v1 --llm-model qwen3-8b

# 画像推断（LLM）
python bench/profile_audit.py --results ... --llm-endpoint ... --llm-model ...

# 时序/失败、Pareto
python bench/analyze.py --results ...
python bench/pareto.py --results ...
```

输出：`runs.csv`、`summary.md`、`leakage.json/md`、`profile.json/md`、`analysis.json/md`、`pareto.csv/md`。

---

## 8. 已知 bug / 限制（按严重度）

### Blocker

1. **没有真机运行验证**：`adb` 现已可启动（2026-12-16，`adb devices` 正常输出），但没有设备连接；APK 从未安装到手机，五级冒烟/bench 都没做。
2. ~~Release 仍是不含权重的旧 APK~~ → **已解决（2026-12-16 / Round 16，2026-12-17 / Round 23 再次替换为最新源码包）**：`v0.1.0` 的 `app-debug.apk` 当前为 Round 23 包（712,785,510 B，SHA-256 `08af8d20…`，含 Round 17–22 提示词改动），GitHub asset digest 一致，发行说明已同步；APK 不入 git，只做 Release 附件。

### High

3. **工作区路径硬编码**：`scripts/android_env.py` 和 `scripts/fetch_models.py` 用 `WORKSPACE = REPO.parents[3]` 找 `tools/`。如果仓库被 clone 到其它目录层级，`tools/` 与 `.pt` 下载位置会错，甚至 `parents[3]` 越界。建议改成环境变量（如 `PRIVACYAGENT_TOOLS`）或仓库内 `.tools/`。
4. **`.pt` 放在仓库外**：`fetch_models.py` 下载到 `<workspace>/tools/models/...`；`models_download_manifest.json` 记的是 `tools\...` 相对路径。clone 后不存在，需要重新下载/转换。

### Medium

5. **HaS 文本模型只用了简化 prompt**：当前是 `Redact private info with [NAME], [ADDRESS], [SENSITIVE]`，没有用满模型卡里的 6 种原子能力/三级标签；回填靠前后 12 字符锚点，长文本/重复词会失配；每 session 最多 32 次、24 条/批、1600 字符。
6. **任务拆分是启发式**：`AgentLoop.splitTaskDescription` 按中文/英文标点 + “然后/再/接着/随后” 拆，地址、带逗号的句子可能被拆散。
7. **`PrivacyGatekeeper.replaceNormalized` 最坏 O(n²)**：长 prompt 可能变慢。
8. **占位符/实体两套计数器**：`PlaceholderFormatter` 全局按 type 计数，`TEXT_n` 跨步增长不重置；`EntityStore` 另有独立计数器。开启 `entity_store_enabled` 后两套 ID 不会自动一致。
9. **EntityStore 没有持久化/没有接 prompt**：目前只在 `PrivacyProcessor` 里观察，默认关；`StepDataStore/SessionStore` 没有写出 `entities.json`；`PrivacyProcessor` 构造时读一次开关，改配置需重启。
10. **benchmark 仍是自评**：`--evaluator app` 用 `summary.taskSuccess`；`demo` 是启发式；AndroidLab/AndroidWorld 外部评测器未接；`AdbActionSink` 未实现。
11. **OCR 每步起子进程**：`OCRProcessor` 每步 `ProcessBuilder` 启 `libppocr_demo.so`，没有常驻化；性能数据未测（无设备）。
12. **模型选择与协议差异**：AutoGLM 是 `do(...)` + 0–1000；JSON 是像素坐标；坐标 `auto` 仍用启发式，异常模型需显式 `coordinate_space`；UI 没有该设置入口（只有 debug extra / profile 字段）。
13. **文本/视觉/AutoGLM 适配器暴露的上下文不同**：文本路线刚补了 `已知隐私上下文` 和 `隐私占位符` 段，但未真机验证；视觉路线主要依赖 mask 图；AutoGLM 路线最完整。

### Low / 流程

14. **strict outbound gate 会让整步失败**（默认 true）：一旦 prompt 出现原始值，该步直接 ERROR，适合安全但不利于调试。
15. **minSdk 26 但截图 API 需要 Android 11+**；只编 `arm64-v8a`。
16. **会话之间不共享记忆**：`PrivacyKVStore.newSession()` 清空映射；这是当前设计，非 bug。
17. 仓库没有 `LICENSE`；`auxiliary/papers/` 第三方论文版权需确认（Release APK 自 2026-12-16 起已含权重）。
18. **Windows 沙箱测试残留**：`bench/tests/_work` 下部分目录清理失败（`Permission denied`），已 `.gitignore`。
19. **`fetch_models.py` 依赖 ModelScope 网络**；镜像/URL 可能变化。
20. **没有真实 App 数据**：所有指标/审计只在 fixture 或 demo 上验证过，不能对外称实现了 SOTA。

---

## 9. 待办（按优先级）

### P0：让真机跑起来（下一步第一件事）

- [x] 解决 ONNX：已转换 `sensitive_seg_best.onnx`（237 MB，opset 13）放入 `app/src/main/assets/has_image_onnx/`，onnxruntime 推理校验通过（2026-12-15 / Round 13）。
- [x] 解决 PP-OCR：3 个 `.nb` 从 Paddle-Lite-Demo `feature/paddle-x` 下载（det 5.0 MB / rec 16.7 MB / cls 1.05 MB）；`libppocr_demo.so` 由 `develop` 的 `ocr/android/shell/ppocr_demo/src` 用 NDK 26 编译（16.9 MB），连同 `libpaddle_light_api_shared.so`（3.7 MB）放 `jniLibs/arm64-v8a/`；`check_assets` **9/9 ready**（Round 14）。
- [x] 重新 `assembleDebug`（带 GGUF + ONNX + PP-OCR）：Round 15（2026-12-16）`BUILD SUCCESSFUL in 30s`，`app-debug.apk` 712,671,286 B（SHA-256 `59d8be8a…`）；Round 23（2026-12-17）按最新源码（含 Round 17–22 提示词改动）重打 `BUILD SUCCESSFUL in 18s`，`app-debug.apk` **712,785,510 B**（SHA-256 `08af8d20…`），`apksigner` 与 `zipalign -c 4` 通过并已上传替换 Release；构建要点见 `docs/RUNBOOK.md` §1.1（JDK 完整性标签 / 构建目录与 .buildtmp 位置）。
- [ ] 五级冒烟：Mock → 规则 → YOLO → HaS → 真模型；记录每级模型状态。（`adb` 可启动，但当前无设备连接，未执行）
- [ ] 跑 T1–T4 各 3 次，导出一份 report.md。
- 验收：能看到掩码图、模型加载状态、五段耗时；无原始值出站。

### P1：第一次真实测量

- [ ] `bench/run.py --all --repeat 3 --evaluator demo`（隐私开/关各一组）。
- [ ] 跑 `leakage_audit`（正则；有条件接本地 Ollama）。
- [ ] 跑 `profile_audit`（本地 LLM）。
- [ ] `analyze.py` / `pareto.py` 生成第一张表。
- 验收：一张包含成功率、耗时、ASR/AIA 的可复现表。

### P2：可比较

- [ ] AndroidLab 任务桥（先 10 个任务）与官方 evaluator。
- [ ] 明确 `ActionSink`/`AdbActionSink` 是否用于另一条代理架构，还是只做直跑 App。
- 验收：10 个任务有外部判定。

### P3：机制

- [ ] EntityStore Phase 0 双写 + prompt 集成 + debug 开关。
- [ ] NTK v1：能力菜单（compare/rank/validate/format）+ 本地 gatekeeper + 轨迹级预算。
- [ ] Related Work 草稿：`docs/P3_RELATED_WORK.md`（已纳入 SecureGate ACL 2026 双 LoRA 门控披露、FKL TMC 2026 联邦知识学习、PPFedIT TIST 2026 少样本联邦指令微调、GAM+LPP ACL 2026 零阶联邦微调、SHE-LoRA ICLR 2026 选择性同态加密；含对比表与英文段落草稿）。
- [ ] 与无保护 / Anonymization-Enhanced / DualTAP 对比 Pareto。
- 验收：隐私-效用曲线 + 攻击结果。

### P4：性能与收尾

- [ ] OCR 常驻化、流水线并行。
- [ ] 本地 4B 决策模型、单步延迟。
- [ ] 测量论文初稿、开源、更新 Release。

---

## 10. 待决策

1. benchmark 策略：先做自有真机任务，还是直接投入 AndroidLab/AndroidWorld？（建议先 10 个 AndroidLab 任务，同时保留真机任务。）
2. 论文第一篇：建议先“真机泄漏测量/攻击”再“NTK 机制”。
3. `LICENSE` 选型（仓库目前没有）；第三方论文是否长期放 Public 仓库。
4. 是否把 `tools/` 改成环境变量/仓库内 `.tools/`（修复 P0 bug 3/4）。
5. 团队 8–10 人分工见 `auxiliary/planning/PrivacyAgent_升级执行清单_2026-12.md`。

---

## 11. 接手检查清单（clone 后）

```bash
git clone https://github.com/huangzhiwei555/privacyagent.git
cd privacyagent
python scripts/check_assets.py --warn-only     # 预期 9/9 ready（ONNX + PP-OCR 已补齐）
python scripts/fetch_models.py                 # 补 GGUF/.pt（注意 WORKSPACE 路径问题）
python scripts/fetch_qwen_tokenizer.py         # 补 Qwen2.5 tokenizer.json（仅精确 token 预算测试用，7 MB）
python scripts/verify_all.py                   # 预期 4/4
./gradlew -PskipNative :app:testDebugUnitTest --no-daemon   # 预期 47 passed（缺 tokenizer 时 44 passed + 3 skipped）
```

然后按 P0 执行。开始前先读 `docs/UPGRADE_LOG.md` 最后两轮和 `docs/RUNBOOK.md`。

> 构建注意（2026-12-16）：若工作区目录带 `Low Mandatory Label`，`tools\jdk\bin\java.exe` 会以 Low 完整性运行（只能写工作区、删目录 `AccessDenied`），SDK 的 `aapt2.exe` 同样带 Low 标签。做法：把 JDK 复制到工作区外（如 `<parent>\pa_build\jdk`，普通完整性）或直接用普通终端；`TEMP/TMP` 与 `-Djava.io.tmpdir` 指向工作区内 `.buildtmp`；构建目录留在工作区内。详见 `docs/RUNBOOK.md` §1.1 与 `UPGRADE_LOG.md` Round 15。

**不要做**：不要直接把权重/APK 提交进 git；不要在没有设备的情况下声称“跑通了”；不要用公网 LLM 审计真实 prompt（除非明确授权并 `--allow-remote`）。

---

## 12. 证据与链接

- 仓库：https://github.com/huangzhiwei555/privacyagent
- Release：https://github.com/huangzhiwei555/privacyagent/releases/tag/v0.1.0
- 关键提交：
  - `06ef7d3` docs: GitHub repo/release URL
  - `08ea3ab` auxiliary materials
  - `88e0ea4` models: weight fetcher + downloaded weights
  - `f5b7c48` action: ActionSink boundary + 6 tests
  - `21645af` entity: EntityStore wiring behind flag + evaluators
  - `7303cc4` entity: Phase 0 EntityStore + 10 tests
  - `588932c` build: full APK + native libs
  - `552a7c5` docs: first compile + sandbox blocker
  - `a021e47` build: android_env + skipNative
- 测试证据（2026-12-15）：Kotlin `tests=33 failures=0 errors=0`；Python `Ran 32 tests ... OK`；`verify_all 4/4`；`check_assets 9/9`（Round 13 ONNX + Round 14 PP-OCR 已补齐）。
- ONNX 转换证据（Round 13）：`sensitive_seg_best.onnx` 237.0 MB，opset 13 / IR 7，输入 `images (1,3,640,640)`，输出 `output0 (1,57,8400)` + `output1 (1,32,160,160)`；`onnx.checker` 通过、onnxruntime CPU 推理有限值通过。
- PP-OCR 证据（Round 14）：`check_assets.py` **9/9 ready**；`PP-OCRv5_mobile_det.nb` 5,001,214 B、`PP-OCRv5_mobile_rec.nb` 16,718,470 B、`PP-LCNet_x0_25_textline_ori.nb` 1,054,222 B（Paddle-Lite-Demo `feature/paddle-x` bcebos 源）；`libppocr_demo.so` 16,889,832 B（ELF64 AArch64，`INTERP=/system/bin/linker64`，`DT_NEEDED` 含 `libpaddle_light_api_shared.so`）；`python -S -m unittest discover -s bench/tests` 32/32 OK（sandbox 下 `verify_all` 的 unittest 因 safe-delete 守卫 3/4，非代码失败）。
- APK 重打证据（Round 15，2026-12-16）：`BUILD SUCCESSFUL in 30s`（43 tasks: 6 executed / 37 up-to-date）；`app-debug.apk` 712,671,286 B，SHA-256 `59d8be8ae94b78f637862234f895aa0e9658e308c189524329cedfbdee521d3b`，935 entries（GGUF 396,704,576 / ONNX 248,496,826 / det 5,001,214 / rec 16,718,470 / cls 1,054,222 / `libppocr_demo.so` 16,889,832 / `libpaddle_light_api_shared.so` 3,729,624 / `libllama-jni.so` 63,589,624）；`apksigner verify` 通过、`zipalign -c -v 4` 通过；`adb devices` 可运行但列表为空（无设备，未做真机冒烟）。
- APK 重打证据（Round 23，2026-12-17，最新源码含 Round 17–22 提示词改动）：`BUILD SUCCESSFUL in 18s`（43 tasks: 6 executed / 37 up-to-date）；`app-debug.apk` **712,785,510 B**，SHA-256 `08af8d2094648a41f371b4005565e0445ba8d71a501189007ea06faa3b7b390f`，935 entries；`apksigner verify` 通过（Debug 证书 `aef88419…`）、`zipalign -c -v 4` 通过；已上传 Release `v0.1.0` 替换旧包（`--clobber`）。
- 本地环境：`<workspace>/tools/`（JDK/SDK/NDK/CMake/Gradle/gh），不在仓库。
