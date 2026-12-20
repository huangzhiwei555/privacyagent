# P3 Related Work — 机制：EntityStore + NTK 按需披露

> 范围：`PROJECT_SNAPSHOT.md` §9 的 **P3「机制」**（EntityStore Phase 0、NTK v1 能力菜单 / 本地 gatekeeper / 轨迹级预算、与无保护 / Anonymization-Enhanced / DualTAP 的 Pareto 对比）。
> 状态：草稿，随 P3 推进增补；2026-12-20 新增 SecureGate（ACL 2026）与 FKL（IEEE TMC 2026）。
> 一句话定位：P3 不训练、不共享模型参数，而是在**单设备推理时**把「给原始值」换成「给受限能力」，以步为单位做披露计量与预算。

---

## 1. 移动 GUI Agent 的脱敏与泄漏评测（P3 基线）

路线图已列、待 P3 精读后补细节：

- **Anonymization-Enhanced** [1]：面向移动 GUI Agent 的匿名化隐私保护；
- **DualTAP** [2]：面向移动多模态 LLM Agent 的双任务对抗保护器；
- **PriMobiBench** [3]：刻画 VLM 驱动移动 GUI Agent 的视觉隐私泄漏；
- **CORE** [4]：云-端 LLM 协作以减少 UI 暴露；
- **GUIGuard 式泛化标签**：基线之一，正式引用待补。

**与 P3 的差异**：这些工作主要按屏/整段做遮蔽、替换或保护；NTK 想把披露控制细化到「每一步、每种能力」，配合类型化能力菜单、本地 gatekeeper 与轨迹级预算做按需可见（详见路线图 §5.1）。

## 2. 选择性披露与跨模型知识共享

### 2.1 SecureGate（ACL 2026）——双 LoRA + 授权令牌门控

- **出处**：Shaaban, M., & Elmahallawy, M. *SecureGate: Learning When to Reveal PII Safely via Token-Gated Dual-Adapters for Federated LLMs.* ACL 2026, 42593–42610.
- **问题**：机构间联邦微调 LLM 时，即使不直接共享原始数据，模型仍可能记住姓名、身份信息等 PII；但本地业务又需要合法使用这些信息。
- **方法**：
  - 把机构数据分成**原始视图**和**脱敏视图**，训练两个 LoRA：
    - `revealing adapter`：用原始数据训练，**留在本地、不上传**；
    - `secure adapter`：用脱敏数据训练，参与服务器联邦聚合；
  - 推理时用**可学习的授权令牌 + 门控**，把请求路由到本地敏感路径或共享安全路径；
  - 联邦结束后再将全局安全适配器与本地安全适配器融合成个性化安全路径。
- **评测**：任务效用 + 推断攻击、文本提取攻击 + 门控路由准确率（多种模型与数据集）。
- **作者自己也强调的边界**：脱敏识别可能漏检，`secure` 只是名字，仍需实际泄漏测试；门控不能替代鉴权、密钥管理和访问审计。

**与 NTK 的关系**：

1. **相同的直觉**：把「可共享的脱敏路径」和「本地敏感路径」分开，通过门控决定何时走哪条路径；这为 NTK 中「本地 gatekeeper 持有原值、只向云端返回受限结果」以及 EntityStore 的本地敏感面设计提供了直接佐证。
2. **不同的维度**：
   - SecureGate 的保护对象是**联邦训练数据与适配器参数**，输出仍是自然语言回答；NTK 的保护对象是**每一步的截图 / OCR / 无障碍上下文和发给规划器的 prompt**，输出是**类型化能力结果**（布尔 / 类别 / 序数等有界值）；
   - SecureGate 的决策单位是「请求路由到哪个适配器」；NTK 的决策单位是「这一步允许哪种披露方式：披露 / 抽象 / 掩码 / 本地算 / 拒绝」，并累计到**轨迹级预算**；
   - SecureGate 在 ACL 文中没有轨迹级隐私预算；NTK 把它作为约束 MDP 的目标之一，并以任务成功率、单步延迟、ASR、画像推断 AUC 的 Pareto 前沿评估。
3. **可借用的写作点**：引用它来支撑「门控必须与鉴权/审计配套」「脱敏识别漏检属常态、需红队实测」——正好呼应我们 `leakage_audit.py` 的 ASR 与 `profile_audit.py` 的 AIA。

### 2.2 FKL（IEEE TMC 2026）——不换参数的联邦知识学习

- **出处**：Sun, W., et al. *Efficient and Privacy-Preserving Federated Knowledge Learning for Distributed LLM.* IEEE Transactions on Mobile Computing, 25(8), 12653–12669, 2026.
- **问题**：各客户端模型结构、规模、分词器不一致时，参数聚合既难做又有通信和隐私代价。
- **方法**：服务器把任务拆成知识需求 → 客户端用本地模型生成回答并经去隐私模块处理 → 只向服务器返回知识片段 → 服务器做知识聚合生成最终答案；用 FLAN-T5-Large 做需求分解与知识聚合。
- **评测/边界**：GLUE 与私有数据；对照 LoRA 参数交换的联邦微调；用命名实体密度衡量隐私风险，但作者明确这不是形式化隐私保证；通信比较要算长周期累计。

**与 NTK 的关系**：同样主张「协作由任务需求触发，只交换完成任务所需的最小信息」，但 FKL 是跨机构、多轮的知识片段协作，由服务器 LLM 分解与聚合；NTK 是单机端侧、每步的类型化能力查询与预算控制，且隐私不是只靠实体密度，而是 ASR + AIA + 轨迹累计。二者可作为「按任务最小披露」思路的两端（跨机构协作 vs 端云推理）。

### 2.3 小结（可直接落进 P3 写作）

| 工作 | 保护对象 | 披露单位 | 访问控制 | 评测 |
|---|---|---|---|---|
| SecureGate [5] | 联邦 LLM 训练数据 / 适配器 | 原始或脱敏视图训练的 LoRA 路径 | 授权令牌 + 门控路由 | 任务效用 + 推断/提取攻击 + 路由准确率 |
| FKL [6] | 跨机构模型与知识片段 | 任务触发的知识请求 / 回答 | 服务器任务分解 + 客户端去标识化 + 聚合 | 任务效果 + 命名实体密度 |
| **NTK（本工作）** | 单机 GUI Agent 每步观测与 prompt | 类型化能力（compare / filter / format / validate / fill / rank）的结果 | 本地 gatekeeper + 策略校验 + 轨迹级预算 | 成功率 / 延迟 / ASR / 画像 AUC / Pareto |

## 3. 论文 Related Work 英文草稿（供 P3 机制论文直接改写）

> **Selective disclosure and gated access.** Recent work has started to separate what can be shared from what must remain local. SecureGate [5] trains a revealing adapter on original data and a secure adapter on redacted data, keeps the former local, and routes inference requests through a token-gated module. While it targets federated LLM fine-tuning and protects training-time adapters, its two-path design anticipates the local/shared split required at inference time. FKL [6] instead exchanges task-triggered knowledge snippets between heterogeneous models rather than parameters, showing that sharing can be driven by task needs. Neither work, however, operates on per-step GUI observations or bounds cumulative disclosure along an agent trajectory. Our NTK exposes typed capabilities (e.g., compare, filter, validate) answered by a local gatekeeper and charges each disclosure against a trajectory-level budget, evaluated with both entity-level extraction and profile-inference attacks.

> **Scope note.** SecureGate itself notes that PII detection can miss entities and that a gate does not replace authentication or audit. We therefore treat redaction as imperfect and rely on empirical leakage audits (ASR, AIA) rather than assuming that placeholders or gating are safe.

## 4. 待补

- [ ] GUIGuard 正式引用；
- [ ] 精读 Anonymization-Enhanced / DualTAP / CORE / PriMobiBench 后把第 1 节从「标题级」补成「方法 + 数字」；
- [ ] 若与 SecureGate 对比，在论文中明确「不同威胁模型，不可直接比数值」，只借其设计论点。

## 参考文献

1. Anonymization-Enhanced Privacy Protection for Mobile GUI Agents: Available but Invisible. arXiv 2602.10139. https://arxiv.org/abs/2602.10139
2. DualTAP: A Dual-Task Adversarial Protector for Mobile MLLM Agents. arXiv 2511.13248.
3. PriMobiBench: Characterizing Visual Privacy Leakage in VLM-Driven Mobile GUI Agents. CCS 2026. arXiv 2609.13873. https://arxiv.org/abs/2609.13873
4. CORE: Reducing UI Exposure in Mobile Agents via Collaboration between Cloud and Local LLMs. NeurIPS 2026.
5. Shaaban, M., & Elmahallawy, M. SecureGate: Learning When to Reveal PII Safely via Token-Gated Dual-Adapters for Federated LLMs. ACL 2026, 42593–42610.
6. Sun, W., et al. Efficient and Privacy-Preserving Federated Knowledge Learning for Distributed LLM. IEEE Transactions on Mobile Computing, 25(8), 12653–12669, 2026.
