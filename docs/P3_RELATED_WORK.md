# P3 Related Work — 机制：EntityStore + NTK 按需披露

> 范围：`PROJECT_SNAPSHOT.md` §9 的 **P3「机制」**（EntityStore Phase 0、NTK v1 能力菜单 / 本地 gatekeeper / 轨迹级预算、与无保护 / Anonymization-Enhanced / DualTAP 的 Pareto 对比）。
> 状态：草稿，随 P3 推进增补；2026-12-20 新增 SecureGate（ACL 2026）、FKL（IEEE TMC 2026）、PPFedIT（ACM TIST 2026）、GAM+LPP（ACL 2026）、SHE-LoRA（ICLR 2026）。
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

### 2.3 PPFedIT（ACM TIST 2026）——少样本联邦指令微调：合成、隔离、混合

- **出处**：Zhang, Z., Zhang, J., Huang, J., Wang, H., Yu, Y., Zhang, H., Zhou, X., Qu, L., & Xu, Z. *PPFedIT: Towards Privacy-preserving Federated Instruction Tuning with Few-shot Local Examples.* ACM TIST, 17(5), Article 106, 23 pages, 2026. DOI 10.1145/3806196（前作 FewFedPIT, arXiv:2403.06131）。
- **问题**：联邦指令微调（FedIT）默认每个客户端数据充足；现实中很多客户端只有**几条本地样本**：样本少 → 过拟合 / 性能退化，且模型容易**记住**这几条样本，联邦聚合下的训练数据提取攻击（training data extraction）风险反而更高。
- **方法**（三个客户端侧步骤）：
  1. **合成数据生成**：每轮用当前共享模型 + 本地少量示例生成与本地任务相关的合成指令数据，扩充本地可训练内容；
  2. **参数隔离训练**：本地私有样本训练**本地模型**，筛选后的合成数据训练**共享模型**，两条路径分别更新参数，避免合成噪声污染本地知识、也避免私有数据直接参与共享路径；
  3. **先本地混合再上传**：客户端把本地模型参数与共享模型参数按比例混合后再上传服务器聚合，混合系数同时影响任务表现与数据提取风险。
- **评测**：三个开源数据集；较基线平均性能 **+8.4%**，数据提取攻击风险降低约 **20%**（摘要口径）。隐私仍靠**经验攻击评测**，不是密码学/DP 保证；作者也指出生成与筛选开销、以及不同攻击下的泄漏程度需额外评估。
- **边界**：据原文摘要与公众号解读整理，具体筛选规则、混合系数范围与攻击设置待精读原文实验表后再补数字。

**与 NTK 的关系**：

1. **同属「数据受限 + 防训练记忆」的问题域**，但 PPFedIT 在**训练层、多客户端联邦聚合**内做合成/隔离/混合；NTK 在**推理层、单机**上做类型化能力查询，**不训练、不共享参数**，原值不离开本地——从结构上绕开「少样本记忆 → 提取攻击」的路径。
2. **可借用的写作点**：① 合成/扩增数据不天然安全，必须配筛选与隔离——对应我们「本地抽象 / 能力化不等于自动安全，必须用 `leakage_audit`（ASR）与 `profile_audit`（AIA）实测」；② 它用训练数据提取攻击评估隐私，与我们 `leakage_audit.py` 的攻击式审计同一评测哲学；③ 它承认「少样本记忆」是联邦微调的固有风险，正好反衬不走训练的推理层披露方案。

### 2.4 GAM + LPP（ACL 2026）——零阶优化的联邦 LLM 微调与数据异构

- **出处**：Chen, Z., Yang, H. H., Quek, T. Q. S., & Chong, K. F. E. *Global Adaptive Momentum Meets Local Personalized Perturbation: Efficient Federated LLM Fine-Tuning with Zeroth-Order Gradients.* ACL 2026 (Long), pp. 39861–39875. DOI 10.18653/v1/2026.acl-long.1851。
- **问题**：联邦微调 LLM 的一阶（反向传播）梯度计算需保存大量激活，**内存开销**在端侧/跨设备场景举步维艰；零阶（ZO，仅前向）优化省内存，但**数据异构**下性能明显退化——直接把 ZO 替换进为一阶设计的跨客户端差异策略并不兼容。
- **方法**：重做整条 ZO 梯度流水线：本地**个性化扰动采样**（Local Personalized Perturbation, LPP）→ ZO 梯度传输 → 服务器端**全局自适应动量**（Global Adaptive Momentum, GAM）重建与聚合，统一处理低效与跨客户端差异；并给出收敛分析。
- **评测**：OPT-1.3B、LLaMA-3.2-3B（正文 Table 1 记 LLaMA 3B）等底座，SST-2 / SST-5 / MNLI / RTE / QNLI 等任务、多种异构划分（$\rho=0.3$ 等）；异构越强相对 FedKSeed 等 ZO 基线越稳；LLaMA-3.2-3B 本地峰值显存 **39.1 GB → 7.9 GB**（原文 Table 3：FedAvg 39.1、FFA LoRA 19.1、Ours 7.9 GB，已对 ACL 2026 PDF 核实；OPT-1.3B 上 SST-2 84.02）。
- **边界**：**没有独立的隐私保护机制**——隐私只建立在「数据留在本地」与「不需要反向传播」上，共享的仍是梯度/扰动更新；文中明确把下行通信开销列为未解问题。

**与 NTK 的关系**：它是**训练层 + 资源受限**的对照：即使 ZO 把内存压到前向级，端侧要微调 LLM 依然昂贵，且「数据不上传 ≠ 更新不泄漏」（见 2.5 SHE-LoRA）。在论文中可与 SHE-LoRA 一起引，用来说明：**推理层的按需披露（NTK 不训练、不共享参数）是比「联邦训练 + 传输保护」更轻的本地隐私路径**；同时它对「跨客户端异构」的处理思路（本地个性化 + 全局聚合）只是工程类比，不直接迁移到 NTK。

### 2.5 SHE-LoRA（ICLR 2026）——异构 LoRA 的「只加密敏感参数」

- **出处**：Liu, J., Yan, L., Li, B., Yu, L., & Shen, C. *SHE-LoRA: Selective Homomorphic Encryption for Federated Tuning with Heterogeneous LoRA.* ICLR 2026. arXiv:2505.21051。
- **问题**：联邦微调 LLM（LoRA）时客户端私有数据可被**梯度反演攻击**（如 DAGER）从共享更新中重建。现有防护各有硬伤：DP 噪声在 LoRA 的矩阵乘法下被放大、伤性能；全量同态加密（HE）通信与计算过重；已有**选择性 HE（SHE）**在 LoRA 下加密位置会经矩阵乘法扩散，且异构客户端（手机 vs 服务器）各自选择加密位置，聚合时并集膨胀、HE 开销反而上升。
- **方法**：
  1. **参数敏感度评估**：借用 Wanda 剪枝的重要性指标，按列估计 $\Omega(W_{ij}) = |W_{ij}| \cdot \lVert x_j \rVert_2$（仅需一次前向）；敏感列既是最影响效用的列，也是泄漏互信息最多的列；
  2. **加密子集协商**：每个客户端按自身算力/带宽与隐私需求选「付得起」的列子集，用**保序加密（OPE）**隐藏后发给服务器，服务器协商出**全局加密列子集**；
  3. **列交换 + 列感知安全聚合**：通过**列置换**把明/密文列各自聚类（既方便批量加密，又对加密位置结构做混淆，抬高攻击者不确定性）；服务器按列对齐聚合明文列与密文列；
  4. **重参数化**：客户端用 SVD 把聚合结果拆回适配本机 rank 的 LoRA 矩阵。
- **评测**（数字已按 arXiv v2 / ICLR 2026 版原文核对）：
  - **开销**：摘要 / §1 / §4.3 / §5 统一口径为相对 HE 基线**通信开销 -99.71%、加密耗时 -99.87%**（上限值，OpenLLaMA-3B）。§4.3 完整区间：通信 OpenLLaMA-3B 99.71%~98.18%、BERT-Large 98.78%~98.18%；加密耗时 OpenLLaMA-3B 99.87%~98.10%、BERT-Large 99.81%~99.31%（分别对比全量 HE Baseline 与 MaskCrypt）。**v1（arXiv 2505.21051v1，2025-05）摘要是 94.901% / 99.829%，已被 v2（2026-02）/ ICLR 2026 版取代，不再引用。**
  - **DAGER 反演**（Table 2，OpenLLaMA-3B，$r=256$，SST-2 与 Rotten Tomatoes，B=4/8/16）：弱设备预算 $\gamma=0.125\%$（Table 1 最弱档；BERT-Large 为 0.4%）下，SHE-LoRA SST-2 R-1/R-2 为 B=4: 0.72/0.12、B=8: 0.98/0.14、B=16: 0/0，Rotten Tomatoes 全为 0；对照 MaskCrypt SST-2 B=4: 89.16/87.93、B=8: 61.49/61.49、B=16: 10.91/6.79。§4.4 称最弱预算下 DAGER 在所有设置下完全失败（scores=0）；继续降 $\gamma$，**$\gamma<0.3‰$ 时 DAGER 才开始部分得手**（仅消耗一个密文包）；原文「batch size 大于 8 时即使只加密 0.3‰ 参数，DAGER 也完全失败」；B=1（最易反演）用 $\gamma=0.3‰$ 作图（Fig. 9）。附录可扩展性实验亦称「加密超过 0.125% 参数即抗 DAGER」。
  - **MIA**：7 种 MIA（Loss / Lowercase / Zlib / Min-k 0.1 / Min-k 0.5 / Recall / PAC，Table 11–13）；$\gamma=1‰$ 时平均 FPR@95 90.27%、TPR@5 14.57%，接近 base（95.44% / 7.16%），原文称 AUROC 较 Vanilla LoRA 降 20.9%–30.9%、近随机猜测。
  - **效用**：对齐非隐私基线 Flex-LoRA——MMLU 平均 28.2 vs 27.4（Table 7）；视觉五任务 $r=8$ 平均 91.73% vs 91.84%（$r=16$ 时 91.94%，Table 9）。
- **边界（作者自述）**：假设**半诚实服务器**、**所有客户端共享同一 HE 密钥**、需可信第三方分发 OPE/HE 密钥；服务器与受控客户端**共谋、投毒/后门攻击不在范围**；多密钥/门限 HE 留作未来工作。

**与 NTK 的关系**：

1. **同构的设计原则：「选择性保护最敏感的一小部分」**。SHE-LoRA 只加密按敏感度排序后的少数列（弱设备预算 0.125%）就挡住了 SOTA 反演，NTK 也只对「这一步、这个实体」选择披露 / 抽象 / 掩码 / 本地算 / 拒绝，而不是全量遮蔽；这为 NTK 的「按需最小披露」提供了最直接的同侪证据。
2. **不同的层与威胁模型**：SHE-LoRA 保护**训练期的适配器更新**，靠密码学原语（HE + OPE + 列混淆）在半诚实假设下给**密码学级**保证；NTK 保护**推理期每步的截图 / OCR / 无障碍上下文与 prompt**，靠类型化能力抽象（无密码学假设）并接受**经验审计**（ASR / AIA + 轨迹预算）。两者不可直接比数值，只能在「选择性保护是否值得」这一论点上互相印证。
3. **可借用的写作点**：① 「敏感度度量必须跨轮/跨步稳定」——SHE-LoRA 用跨 50 轮稳定的敏感度图论证协商列子集的合理性，对应 NTK 的实体敏感度分级与 gatekeeper 策略需可解释、可审计；② 它提示「只保护高敏感子集」的前提是**选得准**（选错列 = 既有泄漏又白花钱），对应 NTK 的实体识别漏检/误分类风险，必须用 `profile_audit` / `leakage_audit` 兜底；③ 它明确把共谋、投毒排除在范围外——提醒我们在论文的 Threat Model 里同样要写清楚「不防什么」。

### 2.6 小结（可直接落进 P3 写作）

| 工作 | 保护对象 | 披露单位 | 访问控制 / 保护手段 | 评测 |
|---|---|---|---|---|
| SecureGate [5] | 联邦 LLM 训练数据 / 适配器 | 原始或脱敏视图训练的 LoRA 路径 | 授权令牌 + 门控路由 | 任务效用 + 推断/提取攻击 + 路由准确率 |
| FKL [6] | 跨机构模型与知识片段 | 任务触发的知识请求 / 回答 | 服务器任务分解 + 客户端去标识化 + 聚合 | 任务效果 + 命名实体密度 |
| PPFedIT [7] | 联邦指令微调中的本地 few-shot 指令数据 | 合成指令 + 混合后的模型参数 | 合成扩增 + 参数隔离 + 本地混合后再聚合 | 任务性能（平均 +8.4%）+ 数据提取攻击（约 -20%） |
| GAM+LPP [8] | 联邦 ZO 微调中的前向梯度估计 | 扰动方向上的 ZO 梯度 | 本地个性化扰动 + 全局自适应动量（非隐私机制） | 准确率 / 峰值显存 / 异构鲁棒性 |
| SHE-LoRA [9] | 联邦 LoRA 适配器更新 | 按列选出的敏感参数（HE 密文） | Wanda 敏感度 + OPE 协商 + 列交换混淆 + 列感知聚合 + SVD | 效用（MMLU/GLUE/视觉）+ DAGER 反演 + 7 种 MIA + 通信/加密开销 |
| **NTK（本工作）** | 单机 GUI Agent 每步观测与 prompt | 类型化能力（compare / filter / format / validate / fill / rank）的结果 | 本地 gatekeeper + 策略校验 + 轨迹级预算 | 成功率 / 延迟 / ASR / 画像 AUC / Pareto |

## 3. 论文 Related Work 英文草稿（供 P3 机制论文直接改写）

> **Selective disclosure and gated access.** Recent work has started to separate what can be shared from what must remain local. SecureGate [5] trains a revealing adapter on original data and a secure adapter on redacted data, keeps the former local, and routes inference requests through a token-gated module. While it targets federated LLM fine-tuning and protects training-time adapters, its two-path design anticipates the local/shared split required at inference time. FKL [6] instead exchanges task-triggered knowledge snippets between heterogeneous models rather than parameters, showing that sharing can be driven by task needs. Neither work, however, operates on per-step GUI observations or bounds cumulative disclosure along an agent trajectory. Our NTK exposes typed capabilities (e.g., compare, filter, validate) answered by a local gatekeeper and charges each disclosure against a trajectory-level budget, evaluated with both entity-level extraction and profile-inference attacks.

> **Protecting less, but protecting the right part.** A parallel line of work asks how little needs protection at all. SHE-LoRA [9] ranks LoRA columns by Wanda-style sensitivity, negotiates a global encrypted subset via order-preserving encryption, and clusters plaintext/ciphertext columns by swapping; with a weak-device encryption budget of 0.125% of parameters, DAGER reconstruction scores on OpenLLaMA-3B drop to 0–1 ROUGE points (zero at batch size 16 and on Rotten Tomatoes), while communication overhead and encryption time fall by 99.71% and 99.87% relative to full homomorphic encryption. It operates on training-time adapter updates under a semi-honest server with a shared HE key (collusion and poisoning are out of scope). PPFedIT [7] targets few-shot federated instruction tuning, where clients hold only a handful of examples: it generates synthetic instructions, trains local and shared parameters in isolation, and mixes them locally before upload, improving average performance by 8.4% while reducing extraction-attack risk by about 20%; privacy is still established empirically. GAM+LPP [8] makes federated zeroth-order fine-tuning viable under data heterogeneity by combining global adaptive momentum with local personalized perturbations, reducing peak memory by roughly 5x, but it offers no dedicated privacy mechanism beyond keeping data local. Together these works support two premises of NTK: protecting a small, well-chosen subset can be disproportionately effective, and neither "data stays local" nor synthetic augmentation is sufficient without leak testing. NTK differs by operating at inference time, without training or sharing parameters: it exposes typed capability answers (e.g., compare, filter, validate) computed by a local gatekeeper, charges every disclosure to a trajectory-level budget, and evaluates protection empirically with extraction and profile-inference audits rather than cryptographic assumptions.

> **Scope note.** SecureGate itself notes that PII detection can miss entities and that a gate does not replace authentication or audit. We therefore treat redaction as imperfect and rely on empirical leakage audits (ASR, AIA) rather than assuming that placeholders or gating are safe.

## 4. 待补

- [ ] GUIGuard 正式引用；
- [ ] 精读 Anonymization-Enhanced / DualTAP / CORE / PriMobiBench 后把第 1 节从「标题级」补成「方法 + 数字」；
- [ ] 若与 SecureGate 对比，在论文中明确「不同威胁模型，不可直接比数值」，只借其设计论点。
- [ ] PPFedIT（筛选规则、混合系数细节仍据公众号解读 + ACM DL 摘要，需核 §4 实验表）与 GAM+LPP（峰值显存与主表已按 ACL 2026 PDF 核实，其余细节引用前再过一遍）进论文前补页码。
- [x] ~~SHE-LoRA 的通信/加密开销两处口径 99.71%/99.87% 与 94.901%/99.829% 选一~~ → 已核对（2026-12-20，arXiv v2 / ICLR 2026 PDF）：**用 99.71% / 99.87%**（摘要/§4.3/§5 一致）；94.901% / 99.829% 是 v1 旧值，弃用。
- [x] ~~精读 SHE-LoRA 原文 §4 与附录，确认「加密 0.125% / 0.3‰」与 batch-size 条件的准确对应~~ → 已核对：Table 1 最弱设备预算 $\gamma=0.125\%$（BERT 0.4%）；§4.4 + Table 2：该预算下 B=4/8/16 重建分数近 0（SST-2 B=8 R-1 0.98、B=16 为 0；Rotten Tomatoes 全 0）；$\gamma<0.3‰$ 时 DAGER 才开始部分得手；B=1 用 $\gamma=0.3‰$（Fig. 9）；附录可扩展性实验「>0.125% 即抗 DAGER」。

## 参考文献

1. Anonymization-Enhanced Privacy Protection for Mobile GUI Agents: Available but Invisible. arXiv 2602.10139. https://arxiv.org/abs/2602.10139
2. DualTAP: A Dual-Task Adversarial Protector for Mobile MLLM Agents. arXiv 2511.13248.
3. PriMobiBench: Characterizing Visual Privacy Leakage in VLM-Driven Mobile GUI Agents. CCS 2026. arXiv 2609.13873. https://arxiv.org/abs/2609.13873
4. CORE: Reducing UI Exposure in Mobile Agents via Collaboration between Cloud and Local LLMs. NeurIPS 2026.
5. Shaaban, M., & Elmahallawy, M. SecureGate: Learning When to Reveal PII Safely via Token-Gated Dual-Adapters for Federated LLMs. ACL 2026, 42593–42610.
6. Sun, W., et al. Efficient and Privacy-Preserving Federated Knowledge Learning for Distributed LLM. IEEE Transactions on Mobile Computing, 25(8), 12653–12669, 2026.
7. Zhang, Z., Zhang, J., Huang, J., Wang, H., Yu, Y., Zhang, H., Zhou, X., Qu, L., & Xu, Z. PPFedIT: Towards Privacy-preserving Federated Instruction Tuning with Few-shot Local Examples. ACM Transactions on Intelligent Systems and Technology, 17(5), Article 106, 2026. https://doi.org/10.1145/3806196
8. Chen, Z., Yang, H. H., Quek, T. Q. S., & Chong, K. F. E. Global Adaptive Momentum Meets Local Personalized Perturbation: Efficient Federated LLM Fine-Tuning with Zeroth-Order Gradients. ACL 2026 (Long), pp. 39861–39875. https://doi.org/10.18653/v1/2026.acl-long.1851
9. Liu, J., Yan, L., Li, B., Yu, L., & Shen, C. SHE-LoRA: Selective Homomorphic Encryption for Federated Tuning with Heterogeneous LoRA. ICLR 2026. arXiv:2505.21051. https://arxiv.org/abs/2505.21051
