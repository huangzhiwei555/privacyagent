# PrivacyAgent Runbook

面向第一次拿到这套代码的人：从零到跑通、再到批量评测。
配套：`docs/UPGRADE_LOG.md`（改了什么）、`bench/README.md`（评测）、`scripts/check_assets.py`（资产自检）。

---

## 1. 环境要求

| 项 | 要求 |
|---|---|
| JDK | 17 |
| Android SDK | compileSdk 34、build-tools 34 |
| NDK / CMake | NDK（r26 左右）+ CMake 3.22.1（编译 llama.cpp） |
| Gradle | 8.7（wrapper 已带） |
| 设备 | 真机 Android 11+，arm64-v8a；建议骁龙 8 Gen 3 及以上 |
| 主机 | Android Studio 或命令行 + adb |

根目录需要 `local.properties`：

```properties
sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
```

### 1.1 离线编译检查

```bash
python scripts/android_env.py --check     # 找 JDK/SDK，检查 platform 34 / build-tools 34
python scripts/android_env.py --compile   # 只编 Kotlin（-PskipNative，不需要 NDK）
python scripts/android_env.py --assemble  # 完整 APK（需要 NDK）
```

- `--compile` 使用 `-PskipNative`，跳过 CMake/NDK，适合 CI 和快速回归。
- `--assemble` 需要 NDK + CMake 3.22.1；已在完整权限下验证 `BUILD SUCCESSFUL`。无权重时为 36.1 MB 降级包；当前 Release `v0.1.0` 的 `app-debug.apk` 是 Round 23（2026-12-17）按最新源码重打的 712,785,510 B 包（SHA-256 `08af8d20…`），含 GGUF/ONNX/PP-OCR 与 Round 17–22 提示词/采样/预算改动。
- Round 23（2026-12-17）增量重打：`BUILD SUCCESSFUL in 18s`（43 tasks: 6 executed / 37 up-to-date），`app-debug.apk` 712.8 MB，`apksigner` 与 `zipalign -c 4` 通过并 `gh release upload --clobber` 替换。此前 Round 15 含权重包为 712,671,286 B（SHA-256 `59d8be8a…`）。两条环境经验：
  - 工作区目录若带 `Low Mandatory Label`，`tools\jdk\bin\java.exe` 会以 **Low 完整性** 运行（只能写工作区，且删目录 `AccessDenied`）。把 JDK 复制到工作区外（普通完整性）或在普通终端运行；`TEMP/TMP` 与 `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir` 指到工作区内可写目录（如 `<workspace>\.buildtmp`）。
  - SDK 的 `aapt2.exe` 等原生工具同样带 Low 标签，不能写工作区外的构建目录（`stableIds.txt 数据无效(13)`）——构建目录留在工作区内即可。
- 受限沙箱下 CMake 的 `try_compile` 可能卡住（子进程管道被限制），建议在普通终端或完整权限下运行。
- Gradle wrapper 的 distribution 与依赖缓存放 `tools/gradle-home`，不写用户目录。
- 首次运行会把 Gradle 8.7、AGP、Kotlin 依赖下载到该目录。

---

## 2. 模型与原生库（必须补，源码包不带）

先跑自检：

```bash
python scripts/check_assets.py
python scripts/verify_all.py   # py_compile + 单测 + JSON + 资产
```

| 文件 | 目标路径 | 来源 | 缺失后果 |
|---|---|---|---|
| HaS-Text GGUF（约 397 MB） | `app/src/main/assets/HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf` | ModelScope `TencentXuanwu/HaS_Text_0209_0___6B_Q4`（以实际可下载为准） | 语义脱敏降级为规则 |
| HaS-Image ONNX | `app/src/main/assets/has_image_onnx/sensitive_seg_best.onnx` | `HaS_Image_0209_FP32/sensitive_seg_best.pt` → `python scripts/convert_has_image.py --model_path ... --output_dir app/src/main/assets/has_image_onnx` | 视觉隐私层关闭 |
| PP-OCRv5 det/rec/cls | `app/src/main/assets/ppocr_lite/models/` 下三个 `.nb` | PaddleOCR Lite demo 包 | OCR 退化为无障碍节点 |
| `libppocr_demo.so` | `app/src/main/jniLibs/arm64-v8a/` | Paddle-Lite 编译产物（Paddle-Lite-Demo `develop` `ocr/android/shell/ppocr_demo/src`） | 同上 |
| `libpaddle_light_api_shared.so` | `app/src/main/jniLibs/arm64-v8a/` | Paddle-Lite v2.14-rc arm64-v8a 预编译库（`paddle_lite_libs_v2_14_rc.tar.gz`） | 同上（`libppocr_demo.so` 的运行时依赖） |

说明：

- `HaS_Text_0209_0.6B_Q4/` 里的 `.mdl/.msc/.mv` 只是 ModelScope 下载元数据，不是权重。
- 拿不到 PP-OCR 也能跑：模型配置页关掉 `PPOCR`，用无障碍节点文本；隐私覆盖会变弱，日志会标明。
- `llama.cpp` 源码已随包，NDK 会编译出 `libllama-jni.so`；不需要单独装。

### 2.1 一次性放置（推荐）

把文件按下面布局放好，然后让脚本复制、校验、记 SHA-256：

```
D:\models\
  HaS_Text_0209_0.6B_Q4\HaS_Text_0209_0.6B_Q4_K_M.gguf
  has_image_onnx\sensitive_seg_best.onnx
  ppocr_lite\models\PP-OCRv5_mobile_det.nb
  ppocr_lite\models\PP-OCRv5_mobile_rec.nb
  ppocr_lite\models\PP-LCNet_x0_25_textline_ori.nb
  jniLibs\arm64-v8a\libppocr_demo.so
  jniLibs\arm64-v8a\libpaddle_light_api_shared.so
```

```bash
python scripts/bootstrap_models.py --from-dir D:\models
python scripts/bootstrap_models.py --check        # 只校验
python scripts/bootstrap_models.py --from-dir D:\models --dry-run
```

脚本会写出 `assets_manifest.json`（路径、大小、SHA-256），后续论文/复现实验引用这个 manifest 即可。

也可以用单文件参数覆盖：`--has-gguf`、`--has-onnx`、`--ppocr-det/rec/cls`、`--ppocr-so`。

### 2.2 自动下载 HaS 权重

```bash
python scripts/fetch_models.py --dry-run
python scripts/fetch_models.py
```

- 从 ModelScope 下载 `HaS-Text Q4_K_M`（约 378 MB）到 assets，支持断点续传与 SHA-256 记录；
- 同时把 `HaS-Image FP32` 的 `.pt`（约 119 MB）放到 `tools/models/HaS_Image_0209_FP32/`；
- 生成 `models_download_manifest.json`（路径、大小、SHA-256）；
- `.pt` 需要 `pip install ultralytics` 后用 `scripts/convert_has_image.py` 导出 ONNX；
- PP-OCR 的 `.nb` 与 `libppocr_demo.so` 仍需从 PaddleOCR Lite demo 获取。

---

## 3. 构建与安装

```bash
./gradlew :app:assembleDebug
./gradlew :privacy-demo-target:assembleDebug

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r privacy-demo-target/build/outputs/apk/debug/privacy-demo-target-debug.apk
```

首次编译会编译 llama.cpp，耗时较长；只产出 `arm64-v8a`。

---

## 4. 权限

1. 打开 App → 按提示进入系统「无障碍」→ 开启「个人AI小助手」。
2. 若要用悬浮执行：设置里开启「悬浮执行」，并授予「显示在其他应用上层」。
3. 首次运行会请求通知权限（前台服务）。

> 截图依赖 `AccessibilityService.takeScreenshot`，实际要求 Android 11（API 30）及以上。

---

## 5. 配置决策模型

「模型与参数配置」页：

| 提供商 | 典型地址 | 说明 |
|---|---|---|
| 智谱 GLM / AutoGLM | `https://open.bigmodel.cn/api/paas/v4/chat/completions` | 勾选「AutoGLM 协议」，坐标 0–1000 |
| DeepSeek | `https://api.deepseek.com/chat/completions` | 文本路线，关闭「支持视觉」 |
| Ollama / vLLM 本地 | `http://<PC-IP>:11434/v1/chat/completions` | 局域网；需允许 cleartext 私网地址 |
| LM Studio | `http://<PC-IP>:1234/v1/chat/completions` | 同上 |
| OpenAI / DashScope / OpenRouter | 各自 endpoint | 视觉/文本按模型勾选 |
| 自定义 OpenAI Compatible | 任意 | 可配合本地 AutoGLM-Phone |

可单独开关：PPOCR、YOLO、HaS 文本模型、严格出站守门、保存原始截图、保存诊断图。

> 注意：决策模型不在手机上跑；手机上跑的是 OCR、HaS、YOLO。所谓「端侧」指隐私处理端侧。

---

## 6. 五级冒烟测试

| 级别 | 配置 | 任务 | 通过标准 |
|---|---|---|---|
| L1 | 提供商 `mock` | 任意 | 主循环结束、`eval_sessions` 有产物 |
| L2 | 关 HaS/YOLO/PPOCR | demo「表单界面」填姓名手机号 | 能点、能输入、有 `TEXT_n` |
| L3 | 开 YOLO | demo「图片隐私」上传证件照 | 掩码图有 `VISUAL_n` |
| L4 | 开 HaS | demo「个人资料」分析页面 | 姓名/地址变 `NAME_n/ADDRESS_n` |
| L5 | 真模型 | `eval_tasks.json` 的 T1–T4 | 有成功率、五段耗时、无明文出站 |

每一级都看主页日志里的 `[模型]`、`[OCR]`、`[脱敏]` 状态，确认没有静默降级。

---

## 7. 批量评测

```bash
python bench/run.py --list
python bench/run.py --task T01 --repeat 3 --dry-run
python bench/run.py --task T01 --repeat 5 --label autoglm
python bench/run.py --all --repeat 20 --baseline on --label baseline
```

- `--baseline on`：关闭隐私（原图/原文直传），用于对照。
- `--model-profile <id>`：切到指定模型配置（id 见 App 的模型配置）。
- `--coordinate-space auto|pixel|normalized_1000`：覆盖坐标解释（会写进当前模型配置）。
- 结果：`bench/results/<timestamp>/runs.csv`、`summary.md`、每个 run 的 session 归档。
- `runs.csv` 会带 `device_model / android_version / git_commit`，用于复现。
- 审计与汇总：`bench/leakage_audit.py`（抽取/ASR）、`bench/profile_audit.py`（画像/AIA）、`bench/analyze.py`（时序）、`bench/pareto.py`（隐私-效用）；用法见 `bench/README.md`。
- 前提：debug 包 + adb + 设备已授权。

App 端入口（仅 debug 生效）：

```bash
adb shell am start -n com.privacy.agent/.ui.MainActivity \
  --es task "填写姓名和手机号" \
  --ez auto_start true \
  --ez baseline false \
  --ez split_task true \
  --ez save_assets true \
  --es model_profile preset_deepseek_text
```

坐标解释（默认 `auto`）：

- `auto`：AutoGLM 协议按 0–1000，JSON 协议按发送图像素。
- `pixel`：强制按发送图像素。
- `normalized_1000`：强制按 0–1000。

如果模型返回的坐标与协议不一致，用 `--es coordinate_space pixel`（或 `normalized_1000`）覆盖；该值会写进当前模型配置，之后一直生效。

---

## 8. 产物在哪

| 路径 | 内容 |
|---|---|
| `files/step_data/` | 每步截图（可选）、掩码图、诊断图 |
| `files/eval_sessions/<sessionId>/` | `summary.json`、`steps.csv`、`report.md`、`steps.json`、`actions.json`、`privacy_values.json`、`placeholder_replacements.json`、`privacy_annotations_template.json`、`logs.txt`、`manifest.json` |
| `files/eval_sessions/latest_session.json` | 最近一次完成的会话（bench 用它判断结束） |
| `files/agent_log.txt` | 最近一次运行日志 |

拉取：

```bash
adb exec-out run-as com.privacy.agent tar -cf - files/eval_sessions | tar -xf -
```

---

## 9. 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 日志显示 `OCR引擎初始化失败` | 缺 `.nb` 或 `libppocr_demo.so` | 补资产，或关 PPOCR 用无障碍节点 |
| `文本模型加载失败` | 缺 GGUF / 路径不对 | 按 §2 放置，检查大小 |
| `图像模型不可用` | 缺 ONNX | 按 §2 转换/放置 |
| 请求失败 `CLEARTEXT` | 用了公网 HTTP | 换 HTTPS；私网 HTTP 需在 `network_security_config.xml` 白名单内 |
| 点击位置偏移 | 坐标系不匹配 | 先试 `coordinate_space=pixel` 或 `normalized_1000`；仍偏就看 `CoordinateMapper` 日志 |
| 无障碍已开但连不上 | 系统开关状态残留 | 关闭再开启；看主页状态提示 |
| 任务结束但没有步骤 | 初始化阶段就失败 | 看 `agent_log.txt` 第一屏日志 |
| 跑完 3 秒后通知消失 | 前台服务自动停止 | 正常行为；结果已归档 |

---

## 10. 已知边界（写论文前必须知道）

1. 决策模型在云或局域网，不是手机本地；本仓库的「端侧」指隐私处理。
2. 文本路线把每个含隐私的 OCR 行替换成 `TEXT_n` 块；块内 `PHONE_1` 的映射只在部分上下文里出现（已在 `PrivacyContextOrchestrator` 补强，仍需联调）。
3. HaS 目前用简化 prompt，未用满 6 种原子能力；语义召回以规则兜底。
4. 隐私保护目前是「未观察到明文出站」，不是可证明的非干扰性；已提供 `bench/leakage_audit.py`（正则 + LLM 对手）做经验评估。
5. 会话之间不共享记忆；`PrivacyKVStore.newSession()` 会清空映射。
6. 任务成功由模型 `finish` + 填表校验决定，不是外部评测器；接 AndroidLab/AndroidWorld 时需要换 evaluator。
