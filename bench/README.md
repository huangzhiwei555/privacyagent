# bench

最小可用的真机评测脚手架。目标不是「跑一次看看」，而是「同一配置反复跑、结果能进 CSV」。

## 目录

```
bench/
  tasks/tasks.json   # 任务集
  run.py             # adb 驱动 + 拉取 + 聚合
  results/           # 运行产物（git 忽略）
```

## 前置

1. debug 包已安装（`app/build/outputs/apk/debug/app-debug.apk`）。
2. demo App 已安装（`privacy-demo-target`）。
3. 无障碍已开启，模型配置已就绪。
4. `adb devices` 能看到设备。

## 用法

```bash
python bench/run.py --list
python bench/run.py --task T01 --repeat 3 --dry-run
python bench/run.py --task T01 --repeat 5 --label autoglm
python bench/run.py --all --repeat 20 --baseline off --label autoglm
python bench/run.py --all --repeat 20 --baseline on  --label baseline
```

常用参数：

| 参数 | 作用 |
|---|---|
| `--task T01,T02` | 指定任务；缺省为全部 |
| `--repeat N` | 每个任务重复次数 |
| `--baseline on` | 关闭隐私（原图/原文直传），做对照 |
| `--model-profile <id>` | 切到指定模型配置 |
| `--coordinate-space auto\|pixel\|normalized_1000` | 覆盖坐标解释 |
| `--label` | 写入 CSV 的标签，建议写模型名 |
| `--timeout` | 单次超时（任务内 `timeout_s` 优先） |
| `--dry-run` | 只打印 adb 命令 |
| `--keep-going` | 失败后继续 |

## 结果

`bench/results/<timestamp>/`

- `runs.csv`：一行一个 run
- `summary.md`：按任务聚合的成功率/步数/耗时
- `<task>-<n>/files/eval_sessions/<id>/`：完整 session 归档

CSV 列：`run_id, task_id, task_name, label, baseline, success, step_count, avg_step_ms, avg_ocr_ms, avg_redact_ms, avg_model_ms, avg_action_ms, pii_exposure, session_id, note, started_at, device_model, android_version, git_commit`

每个 run 目录还会写 `run_meta.json`（任务、page、baseline、设备与 commit），供审计与复现使用。

## 泄漏审计（v0）

```bash
python bench/leakage_audit.py --results bench/results/<timestamp>
python bench/leakage_audit.py --session bench/results/.../T01-01 --page 3
```

输出 `leakage.json` 和 `leakage.md`：

- **ASR**：ground-truth 实体中，至少一次出现在模型 prompt 里的比例。
- 同时统计正则命中（手机号/邮箱/身份证/银行卡/订单号）、守门拦截数、App 自报的 exposure 数。
- ground truth 在 `bench/ground_truth/demo_pages.json`，目前覆盖 demo App 的 6 个页面。

限制：默认模式是「已知值 + 正则」；LLM 抽取需显式开启（见下）。目前只对 demo 页面有 ground truth，真实 App 需要先标注。

### LLM 对手模式

```bash
python bench/leakage_audit.py --results bench/results/<timestamp> \
  --llm-endpoint http://127.0.0.1:8000/v1 --llm-model qwen3-8b
```

- 每一步把 prompt 发给对手模型，要求只输出 JSON 的 PII 列表；再与 ground truth 模糊匹配。
- 指标：`llm_recall`（GT 被抽出的比例）、`llm_precision`（抽出的值里有多少是 GT）。
- 默认只允许 localhost/私网地址；公网 endpoint 需显式 `--allow-remote`（会把可能含 PII 的 prompt 发出去）。
- 默认每 session 最多 8 次调用，`--llm-max-steps 0` 可放开。

## 隐私-效用汇总

```bash
python bench/pareto.py --results bench/results/<timestamp>
```

把 `runs.csv` 的成功率/耗时与 `leakage.json` 的 ASR/recall 合成一张表，输出 `pareto.csv`、`pareto.md`。

## 画像推断攻击

```bash
python bench/profile_audit.py --results bench/results/<timestamp> \
  --llm-endpoint http://127.0.0.1:8000/v1 --llm-model qwen3-8b
```

- 拼接一个 run 的全部 prompt，问对手模型推断 `name / city / phone`；
- 与 `ground_truth.demo_pages.json` 的 `attributes` 对比，输出 **AIA**（属性推断准确率）；
- 输出 `profile.json`、`profile.md`；同样默认只允许本地/私网 endpoint。

## 外部评测器

默认用 App 自己的 `summary.taskSuccess`。要接 AndroidLab/AndroidWorld 或自定义判定：

```bash
python bench/run.py --task T01 --evaluator demo
python bench/run.py --task T01 --evaluator command \
  --evaluator-cmd "python my_judge.py"
```

- `app`：`summary.taskSuccess`（默认）。
- `demo`：对 demo App 的启发式判定（表单看成功 input、分析看 finish、导航看成功 tap）。
- `command`：执行 shell 命令；退出码 0 视为成功，或最后一行输出 `{"success": true, "score": 0.8}`。
- 评测器可通过 `SESSION_DIR` / `RUN_ID` 环境变量拿到 session 目录。
- `runs.csv` 增加 `evaluator`、`score` 两列。

## 时序与失败分析

```bash
python bench/analyze.py --results bench/results/<timestamp>
```

- 从每步 `readableLog` 的 `pipeline` 块解析六段耗时（截图/OCR/隐私/掩码/模型/执行），不需要重新插桩。
- 输出每阶段 mean / p50 / p95 / share，以及失败分类（`cloud_error` / `outbound_blocked` / `inbound_blocked` / `action_failed` / `wait`）。
- 结果：`analysis.json`、`analysis.md`。

## 一键离线自检

```bash
python scripts/verify_all.py
```

py_compile + 单测 + JSON 校验 + 资产检查；不通过返回非零。

跑测试：

```bash
python -m unittest discover -s bench/tests -v
```


## 任务格式

```json
{
  "id": "T01",
  "name": "表单填写-姓名手机号",
  "page": 3,
  "task": "在当前表单页面填写姓名和手机号，填写完成后停止。",
  "tags": ["form", "privacy"],
  "max_steps": 20,
  "timeout_s": 240
}
```

- `page` 对应 demo App 的 6 个页面（0 个人资料 / 1 聊天 / 2 订单 / 3 表单 / 4 图片隐私 / 5 长页面）。
- `task` 会通过 `--es task` 传给 App。
- 任务是否成功目前取自 App 的 `summary.json.taskSuccess`（模型 finish + 填表校验），**不是外部评测器**。

## 现在还没做的

- 外部 evaluator（接 AndroidLab / AndroidWorld 的判定器）。
- 拉取 `files/step_data/` 下的截图（数据量大，后续加 `--pull-images`）。
- 设备/模型/commit 的 run manifest（协议已在 `docs/UPGRADE_LOG.md` 排期）。
- 失败重试与设备锁（多设备并行时再加）。
