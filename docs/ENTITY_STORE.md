# EntityStore 设计稿

> 状态（2026-12-14）：Phase 0 已实现为纯 JVM 的 `EntityStore` + 10 个单测（全部通过）；已以 `entity_store_enabled` 开关接入 `PrivacyProcessor`（默认关、只观察不改行为）。

> 目标：把「实体」变成一等公民。现在同一份隐私值在任务文本、OCR、无障碍节点、掩码图里各有一份表示，靠 `(value, category)` 临时对齐；一旦要做跨模态一致性、攻击评估、记忆，就会散架。

---

## 1. 现在的问题

| 现状 | 位置 | 后果 |
|---|---|---|
| 实体只有 `MaskedRegion(originalText, placeholder, category, box)` | `privacy/MaskedRegion.kt` | 没有实体 ID，跨模态无法引用 |
| 映射表键是 `(session, value, category)` | `privacy/PrivacyKVStore.kt` | OCR 错一个字、全半角差异就变成新实体 |
| 文本块被替换成 `TEXT_n`，内部 `PHONE_1` 只存在于字符串里 | `PrivacyProcessor` + `textBlockBindings` | 模型看到 `TEXT_3`，不知道里面有几个实体、是什么类型 |
| 视觉实体 `VISUAL_n` 只有类别，没有值 | `HaSYoloDetector` | 无法与文本实体关联，也无法审计 |
| StepData 的 `privacyValues.originalValue` 永远是空 | `AgentLoop.buildPrivacyValueRecords` | 审计只能回读 prompt，不能按实体统计 |
| 任务文本实体与屏幕实体分开注册 | `AgentLoop.buildRuntimeTasks` | 同一人/号码可能拿到两个占位符 |

---

## 2. 目标模型

```kotlin
enum class Modality { TASK, OCR, A11Y, VISION, TEXT_BLOCK }

data class Entity(
    val id: String,            // E_0001，会话内稳定
    val type: String,          // phone/name/address/email/idcard/bankcard/code/order/account/visual:* 
    val canonical: String,     // 归一化后的匹配键（不落明文盘）
    val value: String,         // 明文，仅内存；落盘走加密列
    val confidence: Float,
    val createdAt: Long
)

data class Occurrence(
    val entityId: String,
    val modality: Modality,
    val surface: String,       // 该模态下的原始写法
    val box: RectI?,           // OCR/视觉才有
    val step: Int?,            // 任务级为 null
    val source: String         // rule / has_text / yolo / task / a11y
)

data class Placeholder(
    val entityId: String,
    val text: String           // PHONE_1 / NAME_2 / VISUAL_3
)
```

**关键约束**

1. 同一会话内，同一实体（同类型 + 归一化值相等/高相似）只有一个 `id` 和一个占位符。
2. 任务文本、OCR、节点树、视觉检测都是这个实体的 **occurrence**，不是新实体。
3. 占位符可读（`PHONE_1`），但 ID 才是主键；`TEXT_n` 只是「一块文本」的渲染占位符，必须带 `entityIds`。
4. 明文只存在内存与加密列；日志/导出默认只出现占位符与 ID。

---

## 3. 存储

新增三张表（SQLCipher，沿用 `PrivacyDbKeyManager` 的密钥）：

```sql
CREATE TABLE entities (
  id             TEXT PRIMARY KEY,
  session_id     TEXT NOT NULL,
  type           TEXT NOT NULL,
  canonical_hash TEXT NOT NULL,   -- SHA-256(normalize(value) + type)
  value_enc      BLOB NOT NULL,   -- 明文加密列
  confidence     REAL NOT NULL,
  created_at     INTEGER NOT NULL
);
CREATE INDEX idx_entities_lookup ON entities(session_id, type, canonical_hash);

CREATE TABLE occurrences (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  entity_id  TEXT NOT NULL,
  session_id TEXT NOT NULL,
  modality   TEXT NOT NULL,
  surface    TEXT NOT NULL,
  box        TEXT,                -- "l,t,r,b"
  step       INTEGER,
  source     TEXT NOT NULL
);
CREATE INDEX idx_occurrences_entity ON occurrences(session_id, entity_id);

CREATE TABLE placeholders (
  session_id  TEXT NOT NULL,
  placeholder TEXT NOT NULL,
  entity_id   TEXT NOT NULL,
  UNIQUE(session_id, placeholder)
);
```

保留 `privacy_kv` 作为迁移期兼容层，Phase 4 再删除。

---

## 4. 匹配规则

```
observe(candidate):
  1. type + canonical_hash 精确命中 -> 复用 entity_id
  2. 同 type 下做归一化 Levenshtein >= 0.85 且长度差 <= 20% -> 复用
  3. 否则新建 entity，分配 TYPE_n 占位符（每 type 独立计数器）
  4. 追加 occurrence（同 modality + 同 surface + 同 box 去重）
```

补充规则：

- **任务文本优先**：任务里先出现的实体先分配占位符，屏幕实体复用它。
- **视觉实体**：`type = visual:<class>`，`canonical = class + "@" + 粗粒度 box`，不参与文本模糊匹配。
- **同名不同人**：当前按 `(type, canonical)` 合并，会误并；Phase 2 再引入「上下文键」（邻近手机号/包名）做消歧，先记录为已知限制。
- **归一化**：NFKC、全角转半角、去掉空格/`-`/`—`/`_`/`.`/`·`/中英文标点、拉丁小写；中文保留。

---

## 5. 接口

```kotlin
interface EntityStore {
    fun newSession(): String
    fun observe(candidate: EntityCandidate, step: Int? = null): Entity
    fun find(value: String, type: String? = null): Entity?
    fun byId(id: String): Entity?
    fun placeholderOf(entityId: String): String
    fun resolve(text: String): String                 // 占位符 -> 明文
    fun entities(): List<Entity>
    fun occurrences(entityId: String): List<Occurrence>
    fun eraseSession()
}
```

`EntityCandidate` 由各检测层产出：

```kotlin
data class EntityCandidate(
    val type: String,
    val value: String,
    val modality: Modality,
    val box: RectI? = null,
    val confidence: Float = 1.0f,
    val source: String
)
```

---

## 6. 接入点（按改动顺序）

| 步骤 | 文件 | 改动 |
|---|---|---|
| 1 | `privacy/MaskedRegion.kt` | 增加 `entityId: String?`，保留 `placeholder` 供 UI 兼容 |
| 2 | 新增 `privacy/EntityStore.kt`、`Entity.kt` | 先包一层 `PrivacyKVStore`，双写 |
| 3 | `privacy/PrivacyProcessor.kt` | 规则/标签/语义/YOLO 都改成 `observe(candidate)`；`MaskedRegion` 填 `entityId` |
| 4 | `privacy/PrivacyGatekeeper.kt` | 用 `entityId` 查类别，不再靠占位符前缀猜 |
| 5 | `prompt/PrivacyContextOrchestrator.kt` | 渲染 `entities` 表；`TEXT_n` 行附 `entities=[E_1,E_2]` |
| 6 | `util/StepDataStore.kt` | `StepData` 增加 `entityIds`；导出 `entities.json` |
| 7 | `storage/SessionStore.kt` | 会话目录写 `entities.json` / `occurrences.json` |
| 8 | `bench/leakage_audit.py` | 优先读 `entities.json` 做真值对齐，prompt 解析作为兜底 |

---

## 7. 迁移阶段

- **Phase 0（不改变行为）**：`EntityStore` 内部仍用 `PrivacyKVStore`；每次 `observe` 同时写旧表。跑现有 bench，结果应完全一致。
- **Phase 1**：`PrivacyProcessor` 改为 `observe`；prompt 仍用旧格式。对比成功率/延迟。
- **Phase 2**：prompt 加实体表；`TEXT_n` 带 `entityIds`。这是对模型可见行为的变化，需要重跑基线。
- **Phase 3**：`StepData`/`SessionStore` 落 `entities.json`；审计切到实体真值。
- **Phase 4**：删旧表与 `textBlockBindings` 的字符串耦合。

每一阶段都要保留回滚开关（`entity_store_enabled`），默认关，bench 里 A/B。

---

## 8. 验收标准

- [ ] 同一手机号在「任务文本 + 个人资料页 OCR + 聊天页 OCR」中是**同一个 entity_id / 占位符**。
- [ ] OCR 少一位、全角/半角差异，仍归并到同一实体（模糊匹配）。
- [ ] `TEXT_n` 在 prompt 中能展开为 `entities=[E_x,E_y]`，模型可据此填表。
- [ ] `entities.json` 含 6 个 demo 页面的全部 ground-truth 实体，审计不再依赖 prompt 反推。
- [ ] 会话结束 `eraseSession()` 后数据库无明文残留。
- [ ] 现有 15 个 Python 测试 + bench 任务全部通过（行为不回退）。

---

## 9. 风险

| 风险 | 缓解 |
|---|---|
| 模糊匹配置信度过低导致误并 | 阈值 0.85 + 长度约束；误并记入 `merge_log`，可回放 |
| 同名不同人被合并 | 先文档化为已知限制；Phase 2 引入上下文键 |
| SQLCipher 迁移失败 | 沿用现有「打开失败即重建」逻辑；新表单独建，不动旧表 |
| 双写拖慢每步 | 只写内存索引 + 批量落盘；实测 >20ms 就改为异步 |
| UI 依赖 `placeholder` | `MaskedRegion` 同时保留 `entityId` 与 `placeholder`，渐进替换 |
