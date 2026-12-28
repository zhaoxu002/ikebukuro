# Ontology Model · 产品与工程基线 v2.0

> 更新：ModelDraft v2 的规则、约束和覆盖检查取代下文 D08 与 §4 的首版限制，详见 [实现说明](ModelDraft-v2.md)。

2026-12-18 · 单用户 MVP · 设计基线，实施进度见 [P4 本地验收](P4.md)

## 0. 开工入口

业务人员输入目标，选择 DDL 与 Markdown，得到有依据的业务图。发现问题后可以集中提出意见，比较新版，决定是否采用。成功标准是用户能解释图中关系的依据、指出遗漏、修订并导出可解析的 TTL。

先读 §1、§4 和 §10，完成 P0。正式开发再依次执行 §8。工程内 contracts/Ontology-Sources.openapi.yaml 覆盖全产品 HTTP v2，database/Ontology-Sources.sql 为完整空库脚本，docs/Ontology-Sources.md 补充解析细节。保留旧文件名便于既有链接继续使用。产品规则以本文为准，字段以 OpenAPI 为准，物理约束以 SQL 为准。发现冲突时补测试并同步修改三者。HTML 仅作交互参考。

## 1. 已确认的边界

| 编号 | 决策 | 对设计的影响 |
|---|---|---|
| D01 | 面向同一大型企业内的业务人员，团队和用户都无需掌握本体工程 | 中文名称和业务解释优先，Turtle 作为高级视图和导出格式 |
| D02 | 每个本体有独立知识库 | 生成只使用本体内选定资料。暂缓企业知识库、跨本体检索与融合 |
| D03 | 接收业务目标、问答、Markdown 和 SQL | 优先 PostgreSQL DDL。查询和视图暂缓 |
| D04 | 主要供人阅读、审阅和汇报 | 优先做好图、详情、依据、纠错和版本比较。暂不要求业务系统执行模型 |
| D05 | Spring 后端、React 前端，流程先由后端固定 | 单次生成或用户发起修订，后台不自动循环 |
| D06 | 暂无标准答案 | 保留校验结果、业务反馈和各轮记录。正式 Benchmark 待积累样本后设计 |
| D07 | 用 Turtle 交付本体 | 先表达核心概念、属性、关系和层级。DMN、BPMN、跨系统执行留到以后 |
| D08 | 现阶段不将规则、指标、动作建成独立元素 | 不实现专属节点、表单、接口、公式、独立检索或执行。相关原文可作为证据和澄清背景 |
| D09 | 表和字段不进入业务本体 | SQL 继续作为知识来源，不做技术节点、数据库结构图或映射图 |
| D10 | 使用 DeepSeek API，严格限制输出类型 | 允许发现业务概念和关系，禁止自行扩展元模型。程序校验结构，业务含义由人审阅 |
| D11 | 审阅只收集用户主动提出的意见，允许直接采用整版 | 不生成逐项确认任务。未反馈、采用版本、自动检查通过均不能作为业务事实已核实的证据 |

**开工入口**：先实现 §4、§10 的可运行演示。§2–§9 其他能力为后续迭代目标。未确认的工程方案标为默认实现，编码时可直接采用。技术库、数据结构、页面细节、迭代上限和排期均可根据原型调整。

## 2. 用户体验

### 2.1 三个页面

1. **我的本体**。列表显示名称、资料数、概念数、关系数、当前版本、最近更新时间和运行状态。可新建、打开、导出。
2. **创建向导**。填写名称和目标，上传或粘贴资料，查看解析结果，回答或跳过 AI 的问题，生成初稿。允许保存退出。没有资料时可基于目标生成，明显标出缺少依据的推断。
3. **本体工作台**。左侧切换需求、知识库、问答、模型、质量和历史。中间展示当前内容。右侧查看选中对象的详情或提交意见。生成后默认打开业务全景图，后续增补资料无需重走向导。

### 2.2 工作台的核心交互

| 视图 | 用户操作 | 展示原则 |
|---|---|---|
| 全景图 | 搜索定位、展开邻居、按关系筛选。域折叠和 SVG 后续增强 | 首屏突出主要概念和关系，属性进入详情。局部视图标明已隐藏的范围 |
| 层级树 | 展开父子类、定位到图上 | 仅表达继承，可展示多个父类。业务域分组单独处理 |
| 概念和关系表 | 搜索中文名、英文标识或来源，筛选有意见的项目 | 图、树、表通过同一元素 IRI 联动 |
| 详情 | 查看定义、属性、入边、出边、来源与关联意见 | 点击证据打开对应版本的原文片段，能分辨推断和事实 |
| Turtle | 查看、复制、下载当前版本 | 第一版可只读。开放源码编辑前需解决与来源标注的同步 |
| 版本比较 | 查看新增、删除和修改，确认采用或放弃 | 先显示业务变化，源码差异后续增强 |

澄清问题要附上提问理由、证据和可选答案，支持自由输入与“不确定”。优先询问会改变概念边界、关系或业务口径的问题。跳过后保留未决问题，不转为审阅任务。用户修改已回答的问题后，标记受影响的版本需要复查。

### 2.3 按问题反馈（D11）

1. 进入审阅直接展示图谱。用户可以直接采用、下载或继续改进。质量面板只列出检查结果与实际问题，不统计未点击项。
2. 选中概念、属性、关系或继承后，详情提供「提意见」。默认只需自由文本，自动附带对象、来源版本与原始内容。遗漏的概念可通过整体意见提出。允许修改、撤回、集中提交，无需选中所有项目。
3. 「继续改进」汇总本轮意见，支持直接构建下一轮，或回到目标、资料、澄清中的任意一步。提交前取消、运行失败或返回上轮不得丢失意见。开始运行时将意见快照与起点版本一起固定。
4. 新一轮先展示原意见和实际差异。后续真实实现应按目标对照新增、修改、移除、未变化，另列无关改动。没有变化不能伪称已解决。历史版本可回看。意见不写入 Turtle，不要求用户逐条关闭意见。

## 3. 本体、工作区与状态

所有正式路径使用 /api/v1。下文用 O 代表 /api/v1/ontologies/{ontologyId}，用 V 代表 O/model-versions/{modelVersionId}。ID 为正 bigint 的十进制字符串，缺失的可选字段省略。所有时间用 RFC 3339。完整读写类型见 OpenAPI 的 Ontology、UpdateOntology、Workspace、Run、ModelSummary、Feedback。

### 3.1 聚合边界

| 对象 | 权威数据与用途 |
|---|---|
| ontology | id、name、goal、namespace、revision、workspace、adopted_version_id、创建更新时间与 deleted_at。每个本体独立，允许重名 |
| workspace | jsonb 存 sourceVersionIds 有序数组、allowPartial、可选 clarificationRunId、decisions 数组。新建默认为空数组和 false。用户保存工作区后再执行任务 |
| knowledge_source / knowledge_source_version | 来源与不可变原文。替换产生新版本，工作区保留原选择，界面提示可切换到新版 |
| generation_run | 任务、基线、不可变快照、问题结果、诊断与用量。一次成功澄清按需提出问题（可为零）；一次成功生成或修订产生一个模型 |
| model_version | 本体 ID、生成任务、TTL、证据映射。父版本取生成任务的 base_version_id。历史版本仍可作为修订起点 |
| feedback | 每条意见只绑定一个起点版本，可针对整个模型、命名元素或继承边 |

服务端用配置的绝对 IRI 前缀加随机 UUID 与 # 创建唯一 namespace，改名不变。用户不能提交 namespace、采用指针、计数、运行状态。最新模型取当前本体最大版本 ID，最近运行取最大运行 ID。列表按 updated_at、id 倒序；资料计数排除归档，概念和关系数按采用版统计，无采用时用最新候选，无模型为 0。详情返回 activeRunId、lastRunId、latestVersionId、adoptedVersionId 中实际存在者。latestVersionId 可与 adoptedVersionId 不同。

```mermaid
erDiagram
    ONTOLOGY ||--o{ KNOWLEDGE_SOURCE : owns
    KNOWLEDGE_SOURCE ||--|{ KNOWLEDGE_SOURCE_VERSION : versions
    ONTOLOGY ||--o{ GENERATION_RUN : schedules
    GENERATION_RUN ||--o| MODEL_VERSION : produces
    MODEL_VERSION ||--o{ FEEDBACK : receives
    GENERATION_RUN o|--o{ FEEDBACK : submits
    MODEL_VERSION o|--o{ GENERATION_RUN : revises
```

### 3.2 生命周期与并发

| 操作 | 输入与结果 |
|---|---|
| POST /api/v1/ontologies | name、goal 非空，201，revision=1。创建后即可退出 |
| GET /api/v1/ontologies、GET O | 活动列表和单个工作区。归档或越权统一 404 |
| PUT O | 全量提交 name、goal、workspace、revision。成功返回更新后的 Ontology。资料版本须同本体且每来源至多一个。删除或替换选择都显式保存 |
| DELETE O?revision=… | 逻辑归档，204。隐藏全部子资源，保留快照。无物理删除、恢复接口 |
| GET O/model-versions、GET V | 历史倒序、指定版预览与 TTL。导出直接下载响应的 turtle |
| POST V/adopt | 提交本体 revision。只切换采用指针，返回 Ontology。再次采用同版为无操作。可采用旧版回退，未提交意见原样保留 |

锁顺序为本体 → 来源按 ID → 运行 → 意见按 ID。PUT、归档、切换采用检查 revision，过期 409 STALE_REVISION。有效 PUT、采用变化、归档各增加一次。归档已选来源时同步移出选择、清空本轮问答并递增 revision。普通上传、任务完成、反馈操作只更新本体 updated_at。一个本体最多一个 QUEUED 或 RUNNING。运行期间禁止修改本体、来源、采用或反馈，返回 409 RUN_ACTIVE。读取和历史导出始终可用。所有写事务由服务端检查归属，不能依赖前端隐藏按钮。

输入指纹按剔除名称和 revision 后的 goal、workspace 规范 JSON 计算。澄清依据指纹只包含 goal、sourceVersionIds、allowPartial。改变澄清依据时客户端清空 clarificationRunId 和 decisions，未清空返回 422 STALE_QUESTIONS。旧澄清运行保留。选用问题集必须来自同本体成功返回问题的 CLARIFY 或 INCREMENT 且依据匹配；无问题集时 decisions 必为空。同一问题最多一条决定，未填允许保存。ANSWERED 要求非空 text；UNSURE、SKIPPED 禁止 text。生成时未填按跳过处理，保留决定原貌。只有 ANSWERED 进入证据。修改回答或选材后，历史快照与现输入指纹不同即 needsReview=true，提示复查，仍允许明确采用。改名不触发复查。

### 3.3 前端如何恢复

不存重复的页面状态。GET O 后按下表从上到下匹配，用户主动打开历史时优先显示指定版本。

| 条件 | 页面和下一步 |
|---|---|
| activeRunId 存在 | 每 2 秒 GET O/runs/{runId}，离开页面不中止任务，终态再取 O |
| 最近任务失败 | 展示失败横幅和重试入口；下方沿用可用版本或工作区。仅用户点击重试时创建新请求 |
| 最近一次任务为成功澄清且与当前依据一致，尚未保存该问题集 | 展示问题与跳过。零问题提示可直接生成。保存选择或全部跳过后回工作区 |
| 有模型 | 新任务成功直接打开其候选。普通重入默认采用版，若无则最新候选；显著提供查看最新候选入口。可切回工作区 |
| 无模型 | 有已保存问题则恢复问答，否则显示目标与选材。资料可为空 |

本体只有活动、归档两态。版本的「已采用」由指针相等推导，其余为可读候选，旧候选无需单独放弃接口。任务和意见各自的状态见 §5、§6。退出浏览器不撤销已提交任务。

## 4. Q01 元模型实现契约

### 4.1 范围与分工

D08–D10 是产品边界。下面的 JSON、接口路径、错误码和用例是**可直接编码的默认方案**，后续经讨论可替换。第一批任务只实现 §4 和 §10。不要一次实现四周计划。

用户可以提出新业务概念，如“质量标准”。它仍可作为 Concept，不能由 LLM 新建 QualityStandard 这种元类型。遇到“准时交付率 = …”或“审批操作”保留原始资料，需要时发起澄清，禁止为了通过校验将独立指标或动作伪装成概念。模型是否理解了原文仍需人工复核。

| 业务元素 | 应用记录 | Turtle 表达 | React 展示 |
|---|---|---|---|
| 概念 | Concept | owl:Class | 图节点、树节点、概念表行 |
| 数据属性 | DataProperty | owl:DatatypeProperty，domain 指向 owner，range 指向 XSD 类型 | 所属概念详情中的字段 |
| 对象关系 | Relation | owl:ObjectProperty，domain 指向 source，range 指向 target | 从 source 到 target 的有向实线，可点击 |
| 继承 | Inheritance | child rdfs:subClassOf parent | 从子类到父类的虚线“是一种”，树中父类在上 |

单个属性只指定一个所属概念，单个关系只有一对定义域和值域。这是首版编辑范围。domain/range 用于类型推断，不表达必填、唯一或关联数量。允许多继承和普通关系成环。实例、基数约束、复杂公理、状态机、扩展词汇不在首版编辑范围。外部 TTL 的导入与保留方式见 [P6](P6.md)。

来源和审阅记录保存在版本元数据中。业务域分组、别名、布局后续按界面需求添加，均不扩展当前生成契约。图上不出现原始表、字段、文件节点。业务属性可以来自字段，例如 expected_date 可支持“预计交付日期”，原字段名只在证据中出现。

### 4.2 DeepSeek 输出契约 v1

后端在生成前分配资料片段 ID，把目标、回答、SQL 和文档作为有边界的片段提供。模型仅返回一个 JSON 对象。下述 TypeScript 作为跨语言字段规范，后端实现同等约束。四个数组均必传，空数组合法，但 concepts 至少一项。对象禁止额外字段、null、重复键及类型自动转换。

```typescript
type ValueType = "string" | "boolean" | "integer" | "decimal" | "date" | "dateTime";
type EvidenceRefs = { evidenceIds: string[] };
type Named = EvidenceRefs & {
  key: string;
  label: string;
  description?: string;
};
type Concept = Named;
type DataProperty = Named & { owner: string; dataType: ValueType };
type Relation = Named & { source: string; target: string };
type Inheritance = EvidenceRefs & { child: string; parent: string };
type ModelDraft = {
  concepts: Concept[];
  dataProperties: DataProperty[];
  relations: Relation[];
  inheritances: Inheritance[];
};
```

- key 满足 ^[A-Za-z][A-Za-z0-9_]*$，区分大小写，命名元素在同一本体中跨类型唯一。所有引用均使用概念 key。label 和可选 description 若提供则去除首尾空白后非空。label 优先中文。
- evidenceIds 是去重后的片段 ID 数组，可为空。服务端按该次 ContextSnapshot 校验归属。模型不能提交原文、行号、审阅状态、IRI、命名空间或数据库主键。后端以片段 ID 回查不可变原文。
- 每个本体由服务端分配稳定命名空间，IRI = namespace + key。继承以 (child, parent) 唯一定位，无独立 IRI。修改显示名时复用 key。跨版本改 key 当作删除加新增，须在差异中显式呈现。
- 生成和修改都返回完整草稿。已存在版本的上下文包含当前 key 清单。候选先校验，再由 Java 用 Jena API 构建 RDF 并序列化，禁止拼接 TTL 字符串。保存时以 TTL 为业务语义快照，证据和审阅信息按版本及元素键另存。图、树、表共用同一份投影。
- label 和 description 分别写为 rdfs:label、rdfs:comment，首批中文样例使用 @zh。dataType 按原大小写映射到同名 xsd 类型。证据、确认状态、资料原文和布局不写入 TTL。导出界面提示 TTL 不含审阅状态。

### 4.3 校验与失败行为

| 级别 | 错误码 | 条件与处理 |
|---|---|---|
| 阻断 | INVALID_SHAPE | 非 JSON、代码围栏、重复字段、额外字段、缺字段、空名称、非法 key 或类型不符 |
| 阻断 | EMPTY_MODEL / UNSUPPORTED_DATATYPE | 概念为空或数据类型不在枚举中 |
| 阻断 | DUPLICATE_KEY / DUPLICATE_INHERITANCE | 元素 key 冲突或父子对重复 |
| 阻断 | UNKNOWN_CONCEPT | owner、source、target、child 或 parent 引用了不存在的概念 |
| 阻断 | INHERITANCE_CYCLE | 自继承或多层继承环。此限制用于产品的层级树 |
| 阻断 | INVALID_EVIDENCE | 片段 ID 不在本次上下文白名单，禁止跨本体回查 |
| 警告 | NO_EVIDENCE | 片段列表为空，详情显示“缺少依据”，允许预览 |
| 警告 | ISOLATED_CONCEPT | 多概念模型中没有任何关系或继承连线的概念 |

先做结构校验，再做引用与图校验。错误返回具体字段路径，如 /relations/0/target。任何阻断项均不产出可采用版本，不能丢弃非法字段后静默成功。首批校验失败直接展示原因，后续自动修复也必须重跑同一校验。序列化后重新解析并比对 RDF 图，失败返回 TTL_BUILD_FAILED，保留旧版。

新生成的内容无须用户逐条确认，不对每项显示待办徽标。界面按需揭示缺证据、来源冲突等异常。用户可直接采用校验通过的候选版本。仅显式回答或人工核实的具体陈述可作为业务依据，修改陈述或依据后须重新评估其有效范围。详见 §2.3。

### 4.4 可复制的端到端测试样例

演示中的 SELECT 是固定证据，不要求解析器支持查询。以下三个片段和期望输出用作固定测试数据。首批用 FakeGenerator 返回固定草稿，验收不依赖模型密钥、网络或模型的措辞。命名空间固定为 https://example.org/ontology/procurement#，生产使用每个本体各自的命名空间。

```json
{
  "goal": "梳理采购订单与供应商的关系，区分紧急采购订单。",
  "fragments": [
    {"id":"S1","sourceVersionId":"ddl-v1","line":1,"text":"CREATE TABLE purchase_order (supplier_id BIGINT, expected_date DATE);"},
    {"id":"S2","sourceVersionId":"query-v1","line":1,"text":"SELECT o.expected_date FROM purchase_order o JOIN supplier s ON o.supplier_id = s.id;"},
    {"id":"S3","sourceVersionId":"policy-v1","line":1,"text":"采购订单是企业向供应商发出的采购凭证。紧急采购订单是一种采购订单。订单记录预计交付日期。"}
  ]
}
```

期望 ModelDraft 如下。

```json
{
  "concepts": [
    {"key":"PurchaseOrder","label":"采购订单","description":"企业向供应商发出的采购凭证。","evidenceIds":["S3"]},
    {"key":"Supplier","label":"供应商","evidenceIds":["S2","S3"]},
    {"key":"UrgentPurchaseOrder","label":"紧急采购订单","evidenceIds":["S3"]}
  ],
  "dataProperties": [
    {"key":"expectedDate","label":"预计交付日期","owner":"PurchaseOrder","dataType":"date","evidenceIds":["S1","S3"]}
  ],
  "relations": [
    {"key":"hasSupplier","label":"所属供应商","source":"PurchaseOrder","target":"Supplier","evidenceIds":["S2","S3"]}
  ],
  "inheritances": [
    {"child":"UrgentPurchaseOrder","parent":"PurchaseOrder","evidenceIds":["S3"]}
  ]
}
```

期望 TTL 共 16 条显式三元组。测试按 RDF 图同构比较，不依赖前缀、顺序、空白或缩进。

```turtle
@prefix p: <https://example.org/ontology/procurement#> .
@prefix owl: <http://www.w3.org/2002/07/owl#> .
@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

p:PurchaseOrder a owl:Class ;
    rdfs:label "采购订单"@zh ;
    rdfs:comment "企业向供应商发出的采购凭证。"@zh .
p:UrgentPurchaseOrder a owl:Class ;
    rdfs:label "紧急采购订单"@zh ;
    rdfs:subClassOf p:PurchaseOrder .
p:Supplier a owl:Class ; rdfs:label "供应商"@zh .
p:hasSupplier a owl:ObjectProperty ;
    rdfs:label "所属供应商"@zh ;
    rdfs:domain p:PurchaseOrder ; rdfs:range p:Supplier .
p:expectedDate a owl:DatatypeProperty ;
    rdfs:label "预计交付日期"@zh ;
    rdfs:domain p:PurchaseOrder ; rdfs:range xsd:date .
```

## 5. DeepSeek 调用与运行协议

### 5.1 任务与请求

静态导入、预览、保存回答、编辑意见、估算和采用都不调用模型。单份 Markdown 智能解析同步调用一次模型。批量模式先静态保存，用户确认后由独立队列逐份调用模型，详见 Ontology-Sources.md §2。用户选择一次操作，后端执行一次非流式请求。澄清、生成和修订任务共用 POST O/context-estimates（200 Budget）与 POST O/runs（202 Run），两者请求体相同。提交另带 Idempotency-Key。先 PUT 保存输入，revision 指向该次保存；服务端读取持久化内容，禁止客户端另传任意目标或原文覆盖快照。

| task | 触发与附加输入 | 模型返回 | 成功动作 |
|---|---|---|---|
| CLARIFY | 点击「分析疑问」，目标与全部选材，无旧问答 | Questions，允许空数组 | Run.result 展示问题，GET O/runs/{runId}/evidence/{evidenceId} 回查问题引用。由用户保存或跳过 |
| GENERATE | 点击「生成初稿」或明确重新从头生成，增加有效问答 | 完整 ModelDraft | 新候选，无父版本，不切换采用 |
| INCREMENT | 选择起点 baseVersionId，使用增量资料和已答内容 | ModelDelta 或待澄清问题 | 生成关联起点的候选版，或仅返回关键问题，详见 [P5](P5.md) |
| REVISE | 点击「提交意见并修订」，增加 baseVersionId、选中意见及修订号、基线完整模型 | 完整 ModelDraft | 新候选，关联起点，展示 §6 差异，保留旧版 |

REVISE 的 feedback 可为空，仅当基线输入与当前输入不同。否则 422 NOTHING_TO_REVISE。无论资料多少，均不使用 RAG、分批合并、隐式补问或自动修订。用户跳过澄清只需一次生成调用；选择澄清再生成共两次。初稿后单次修订再调用一次。

```mermaid
flowchart TD
    A[保存目标与选材] --> B{需要澄清}
    B -->|是| C[CLARIFY]
    C --> D[保存回答或跳过]
    B -->|否| E[GENERATE]
    D --> E
    E --> F[校验与 TTL 往返]
    F -->|通过| G[候选版本]
    F -->|失败| H[保留旧版和草稿]
    G --> I[采用或导出]
    G --> J[收集意见或调整输入]
    J --> K[REVISE]
    K --> F
```

### 5.2 运行与故障

1. 验证本体可访问，再按本体和请求键查重。键为 1–64 位字母数字、下划线或短横线。对 RunRequest 做键排序的紧凑 UTF-8 JSON 哈希，保留数组顺序。同键同体即使 revision 后续改变也返回原 Run，同键异体 409 IDEMPOTENCY_CONFLICT。并发冲突后在新事务回读。网络丢包重发沿用原键，终态失败后主动重试使用新键并重读意见修订号。
2. 锁本体后复核 revision、资料、问答、意见与预算。estimate 不锁定意见，也不创建任务，超限仍返回 fits=false。提交超限 422 CONTEXT_LIMIT_EXCEEDED。复核通过后将快照、QUEUED 和意见锁在同一事务提交。
3. Worker 用 FOR UPDATE SKIP LOCKED 领取 QUEUED，更新 RUNNING 和 updated_at 后提交，事务外调用。默认连接 10 秒、整次调用 180 秒，均可配置。客户端、SDK、网关均关闭自动重试。Worker 每 30 秒续写 updated_at，超过 300 秒无心跳的 RUNNING 以 WORKER_LOST 终止。终态写回先锁本体和任务，只有仍 RUNNING 可提交，迟到结果丢弃。外部超时不能保证供应商未计费。
4. 成功事务一次写问题或模型、意见状态、findings、用量、SUCCEEDED。CLARIFY 返回 result，GENERATE/REVISE 返回 modelVersionId。INCREMENT 成功时二者仅返回一个。REVISE 始终返回基线与选中反馈 ID。失败事务写 FAILED 和诊断，释放意见，保留先前版本。轮询失败任务仍是 HTTP 200。没有后台自动重跑或取消接口。

### 5.3 真实请求

后端环境变量 DEEPSEEK_BASE_URL（默认 https://api.deepseek.com）、DEEPSEEK_MODEL、DEEPSEEK_API_KEY。模型名默认 deepseek-flash，部署时只需提供密钥。密钥由后端环境变量或本地 .env 加载，禁止提交。仅向企业批准的端点发送允许外发的材料，禁止日志记录请求正文、原文、密钥和推理内容。P0 使用 FakeGenerator，P2 集成测试连接本地模拟服务。真实模式缺少配置应明确报告 MODEL_NOT_CONFIGURED，禁止回退为演示成功。

POST /chat/completions，Authorization 使用 Bearer 密钥。Content-Type 为 application/json。下面是发送前的模板，max_tokens 示例值按实际预算替换。

```json
{"model":"<DEEPSEEK_MODEL>","stream":false,"thinking":{"type":"disabled"},"response_format":{"type":"json_object"},"max_tokens":4096,"messages":[{"role":"system","content":"<公共约束、任务提示、展开后的 JSON Schema 和示例>"},{"role":"user","content":"<序列化后的输入 JSON>"}]}
```

依次拼接 prompts/common.md 与任务提示。CLARIFY 追加 clarify.md，GENERATE 追加 generate.md，REVISE 依次追加 generate.md 和 revise.md，附自包含 Schema（闭包包含引用定义，保留递归安全）与对应输出样例。INCREMENT 使用 increment.md 和 ModelDelta Schema。用户消息包含 goal、fragments、answers，修订另带 baseModel、feedback，增量另带 baseModel 及可选的 deferredQuestions。短 ID 由服务端分配，反馈内容以 target、text 表达，不带数据库 ID。估算基于同一份最终请求。默认上下文 131072 tokens，可通过后端部署配置调整。澄清最多 4096，建模和智能解析默认最多 32768，支持配置到 100000。剩余空间不足时先减少预留，详见 README。输入计数含消息边界和安全余量，使用匹配 tokenizer，未配置时按 UTF-8 字节数加 1024 保守估算并发出 ESTIMATE_APPROXIMATE。不得截断材料。

只解析 choices[0].message.content；finish_reason=length 报 OUTPUT_TRUNCATED，其他非 stop 报 MODEL_INTERRUPTED，空内容 MODEL_EMPTY，非法 JSON 或额外字段 INVALID_SHAPE。HTTP 429、超时、其他上游失败分别为 MODEL_RATE_LIMITED、MODEL_TIMEOUT、MODEL_UPSTREAM。Questions 校验问题 ID 唯一、题数按需、每题最多五个选项、选项去重和引用白名单。模型校验按 §4。所有上游故障均结束本次任务，前端展示可操作原因。JSON 模式仍需业务和结构校验。

供应商协议参考 [Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion) 与 [JSON Output](https://api-docs.deepseek.com/guides/json_mode/)。上下文预算、超时、重试策略属于项目默认值。

GET O/runs/{runId} 返回快照配置的 modelName。终态提供 durationMs，从入队计至成功或失败写入，含等待、调用与校验。usage 仅提供供应商返回的有效 promptTokens、completionTokens、totalTokens，缺失不补零。版本页按版本的 runId 查询，不能用最近一次运行代替历史版本的指标。

## 6. 意见、修订和版本比较

| 方法 | 请求与响应 |
|---|---|
| POST V/feedback | {target,text}，服务端解析基线，201 Feedback，初始 DRAFT，revision=1 |
| GET V/feedback | Feedback[]，按创建时间和 ID 升序。含已撤回记录，常规界面过滤 WITHDRAWN |
| PATCH V/feedback/{feedbackId} | {revision,text}，200 返回新意见。改目标需撤回后重建 |
| DELETE V/feedback/{feedbackId}?revision=… | 撤回草稿，204 |
| POST O/runs | task=REVISE，明确提交同一基线的 feedbackId 与 revision 数组。未选项留作草稿 |
| GET V/diff?fromVersionId=… | V 为目标版。200 Diff，任意同本体版本可比较 |

target 固定为 MODEL、K/元素key、I/子key/父key。比如 K/hasSupplier 或 I/UrgentPurchaseOrder/PurchaseOrder。意见原值从不可变起点投影解析。不得由客户端伪造用户身份、原值、依据或处理结果。目标缺失 422 INVALID_TARGET，空白文本 422 INVALID_INPUT，跨本体 404。意见 revision 与本体 revision 独立。

| 变化 | 执行条件与副作用 |
|---|---|
| DRAFT → DRAFT 或 WITHDRAWN | 仅草稿可改或撤回。各次写入递增意见 revision 和更新时间 |
| DRAFT → LOCKED | 提交时按 ID 排序加锁，检查同起点、无重复、状态和 revision。任一不符整批回滚，409 FEEDBACK_CONFLICT。冻结原文、目标和提交前修订号，设置 run_id |
| LOCKED → SUBMITTED | 成功后保留 run_id，意见只读。没有变化也记录已提交，界面明确显示未变化 |
| LOCKED → DRAFT | 失败或 Worker 丢失，清除 run_id，快照仍保留。刷新后可编辑重试 |

所有状态改变也递增意见 revision。已提交只表示参与过该轮。用户无需逐条确认，可直接采用，采用不清空草稿。再次表达相同意见需在所选版本创建新草稿。

差异由程序根据两个 ModelDraft 按 target 地址比较，禁止模型自行声明已解决。输出按地址排序。新增、删除列出全部字段，修改列出变化字段，未变化仅保留被反馈命中的目标。比较 label、description、类型、owner、dataType、source、target 等，属性顺序和序列化顺序不影响结果。证据按实际来源版本和 localId、目标文字或问答原文比较，忽略短 ID 重排，证据单独变化标记 evidenceIds。基线中仅改名称时保留 key，改 key 显示移除和新增。

只有从直接起点比较时附上本轮提交意见和匹配的 feedbackIds。MODEL 意见在整体区展示，无法机械判定是否满足。未被直接命中的改动单独列出。跨基线比较返回空 feedback 和空匹配数组。两个模型完全相同时允许保存运行及候选，发出 NO_CHANGE 警告，不自动采用。

## 7. 页面和验收标准

前端 React 19、TypeScript、Vite、Ant Design 6、CSS Modules、原生 CSS、clsx、TanStack Query、Cytoscape.js。后端 Java 21、Spring Boot、Maven Wrapper、Jena、PostgreSQL 15+。固定流程模块化单体，运行状态使用 HTTP 轮询。原型 prototypes/Ontology-Workflow.html 展示用户路径和视觉布局，内置示例、模拟文件和本地状态不作为 API 规范。早期 Studio 页面、逐项确认、无边界自动多轮、任意查询推断、RAG、SSE、自由聊天和协作权限均不进入本次 MVP。

- /ontologies 展示卡片、创建表单、空状态。归档前提示影响范围。名称和目标保存失败保留输入。
- /ontologies/:id 打开同一工作台，创建向导和工作台复用工作区。离开前提示保存未提交的编辑；成功以服务端响应覆盖缓存。409 时保留本地输入并提示刷新，禁止无条件覆盖。
- /ontologies/:id/versions/:versionId 支持历史深链。图、树、表按 key 联动，详情按证据 ID 回查。下载文件使用版本 ID 和 .ttl 后缀。图上只出现业务对象，暂无证据与来源冲突必须可见。第一版仅对明确检测出的冲突显示提醒。
- 提交时禁止重复点击，失败保留输入、反馈与可下载旧版。新候选与已采用版始终有不同标记。确认采用作用于当前查看的版本。首屏提供搜索、邻居展开、继承、详情、复制、下载与反馈。SVG 导出、业务域聚合和高级源码差异列入增强项。

## 8. 分批交付

| 阶段 | 交付与验收 |
|---|---|
| P0 | §10 T01–T05、A01–A08，离线演示。意见只需入口，明确标注后续功能 |
| P1 | PG 空库、Ontology CRUD、来源、工作区、解析和预览。按 Sources 文档验收，补并发 PUT、归档和多本体隔离测试 |
| P2 | 统一运行队列、预算、CLARIFY 与 GENERATE、证据、历史和采用。可跳过问答，覆盖零题、空内容、超限、任务中断与重复键。A09 |
| P3 | 反馈、REVISE、差异、回退。A10–A12；补过期意见原子回滚、旧短 ID 重映射和跨基线比较 |
| P4 | 真实脱敏样本走通向导与工作台、刷新重入、候选切换、下载复核。记录模型、用量、延迟和业务人员发现的问题 |

## 9. 交付与变更

v2.0 统一产品范围、工作区、本体和反馈表、任务状态及正式接口。v1 的 Selection 内联输入已经移除，迁移到 PUT O 后提交 RunRequest。原有演示接口继续仅限 demo profile。v2 SQL 面向空库，已有库需另行编写迁移。已选模型和输入 SQL 方言相互独立。最先验证 PostgreSQL DDL，其他方言用真实样本扩展。

## 10. 给 Coding Agent 的首批任务

**目标**：跑通一条可离线验收的路径。打开演示本体 → 生成样例草稿 → 查看图与证据 → 下载 TTL。首批完成不意味着已接入真实 DeepSeek、真实上传或持久化。前端标明“演示数据”。若已有仓库，先读项目说明并沿用构建工具与目录。空仓库默认采用以下布局。

| 顺序 | 交付 | 完成条件 |
|---|---|---|
| T01 | fixtures/ 下的 context.json、draft.json、expected.ttl | 从 §4.4 原样提取，供测试与后端演示共用 |
| T02 | backend/，Java 21、Spring Boot、Maven Wrapper、Jena | Generator 接口、FakeGenerator、严格 JSON 解码、引用校验、TTL 编解码与 JUnit 测试 |
| T03 | Spring REST 预览接口 | 以下正反例均能通过 HTTP 测试，校验失败不覆盖有效预览 |
| T04 | frontend/，React、TypeScript、Vite、Cytoscape.js | 单一演示页，前端调用真实本地后端，不另造图数据 |
| T05 | README、自动化测试、验收记录 | 给出可复制的启动与验证命令，列明通过、失败和未运行的检查 |

### 10.1 演示接口

仅在本地 demo 配置开放，固定演示本体 procurement，服务端从 fixtures 读取上下文。前端开发服务器把 /api 代理到 Spring 的 8080 端口。首批无需数据库和登录，正式环境不得暴露演示接口。

| 请求 | 成功返回 |
|---|---|
| GET /api/demo/context | 200，§4.4 的输入对象 |
| POST /api/demo/generate | 无请求体。调用 FakeGenerator 并执行完整校验和编解码，200 返回 Preview |
| POST /api/demo/preview | 请求体直接为 ModelDraft，使用固定上下文校验，200 返回 Preview。便于独立测试和后续替换生成器 |

Preview 为 {model: ModelDraft, turtle: string, findings: Finding[]}。model 从生成的 TTL 投影并合并原始证据 ID。Finding 为 {severity: "ERROR" 或 "WARNING", code: string, path: string, message: string}。路径用 JSON Pointer，根路径为空字符串。非法 JSON 返回 400，合法 JSON 违反契约返回 422，内部 TTL 构建失败返回 500。失败响应统一为 {findings: Finding[]}，不回传堆栈、其他本体资料或半成品。下载按钮用成功响应中的 turtle 生成 UTF-8 的 procurement.ttl，媒体类型 text/turtle。

### 10.2 验收清单

| ID | 操作或输入变化 | 可观察结果 |
|---|---|---|
| A01 | 使用原始样例生成 | 200，3 个概念、1 个属性、1 条关系、1 条继承，无警告，TTL 与参考图同构 |
| A02 | 点击采购订单，再点击所属供应商连线 | 详情显示预计交付日期；连线展示 S2、S3 的原文和提意见入口。主图只有 3 个业务节点 |
| A03 | 给根对象增加 metrics 或 tables，给概念增加 reviewStatus | 分别测试，均为 422 INVALID_SHAPE，禁止自动接受新类型或伪造确认 |
| A04 | 将关系 target 改为 Missing，再单独测试重复 key、未知数据类型和空概念模型 | 分别返回 UNKNOWN_CONCEPT、DUPLICATE_KEY、UNSUPPORTED_DATATYPE、EMPTY_MODEL |
| A05 | 添加反向继承，再单独添加合法的反向业务关系 | 前者被 INHERITANCE_CYCLE 阻断，后者通过 |
| A06 | 将证据替换为未知 ID，再改为空数组 | 前者 422 INVALID_EVIDENCE，后者 200 NO_EVIDENCE；两者均不可自动确认 |
| A07 | 改中文名并在描述中加入引号、换行 | IRI 不变，TTL 可重新解析，文字无损，导出中没有片段 ID 和 SQL 原文 |
| A08 | 成功预览后模拟一次接口失败 | 退出加载态、显示错误路径和原因、可重试，旧预览仍可下载且标清是上一次成功结果 |

后端至少覆盖全部阻断码、两类警告和 RDF 往返。前端至少覆盖加载、成功、证据展开、错误恢复和下载。空仓库提供 ./mvnw test、./mvnw spring-boot:run 及 npm ci、npm run dev、npm test、npm run build 对应脚本，分别在后端、前端目录执行。提交时说明真实 LLM 尚未验证的风险。不得用固定样例通过率代表业务准确率。

### 10.3 后续迭代验收（首批单轮演示之后）

| ID | 操作 | 通过条件 |
|---|---|---|
| A09 | 打开校验通过的结果，不点击任何项目，直接采用 | 采用成功且可导出，系统没有批量写入已核实状态 |
| A10 | 在概念和继承线上分别留言，修改其中一条，撤回后重添 | 汇总数量正确、起点和对象可追溯，未提交前不改变模型 |
| A11 | 合并提交改名和移除继承两条反馈，构建下一轮 | 同时列出原反馈及两处实际差异，旧版仍可导出，其他 key 不变 |
| A12 | 自由文本未引起变化，或生成失败 | 明示未变化或失败原因，保留原意见和上个有效模型，不要求用户完成逐项确认 |
