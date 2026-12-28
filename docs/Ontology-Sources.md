# Ontology Model · 资料导入与建模 API v2

2026-12-18 · 实现设计 · Java 21 / Spring Boot / PostgreSQL / React

配套文件 **Ontology-Sources.openapi.yaml** 定义 HTTP 字段、必填项、枚举及返回码，**Ontology-Sources.sql** 提供全产品空库脚本。本文定义跨字段校验、事务和交互行为。沿用 Ontology-Model.md §4 的 ModelDraft 和 §10 的 Finding。原有 /api/demo 保持独立。采用和反馈见主文档与正式 OpenAPI。多人权限暂缓。

## 1　一次建模的边界

文件选择与粘贴共用 UTF-8 JSON 接口。前端读取文本，后端静态解析并保留原文。用户选择具体版本，提交目标和已回答的问题。服务端冻结入选资料，按构建阶段请求 DeepSeek，校验结果后用 Jena 生成 TTL。静态导入和估算不调用 LLM。没有 RAG、分批融合或中间业务知识表。

| 数据 | PostgreSQL 存储 | 约束 |
|---|---|---|
| 资料 | knowledge_source | 一个本体下允许同名，按 ID 区分。名称、类型固定 |
| 文件版本 | knowledge_source_version | 原文 text，解析结果 jsonb。内容、位置、解析策略均不可原地覆盖 |
| 建模运行 | generation_run | snapshot 固定输入，findings 保存诊断，usage_json 保存实际用量 |
| 候选版本 | model_version | 一次成功运行一个 TTL 快照及 evidence_map，失败不创建 |

表中列出与资料相关的四个对象。SQL 同时包含 ontology、feedback 及对应外键。原型的文件存储适配器直接读写 PG text，保留解码后的内容，不保证还原文件编码或 BOM。

## 2　资料解析

### 批量后台解析

批量导入逐份调用静态导入接口，单份失败不会撤销其他文件。用户确认后向 POST /api/v1/ontologies/{ontologyId}/markdown-jobs 提交 `{"versionIds":["41","42"]}`。只接受当前本体下未归档 Markdown 的最新版本，每批 1 至 100 个不同 ID。整批校验与入队在同一事务内完成。返回 202 和本次新增的 accepted 数量，重复提交已在处理的相同版本不重复入队。过期版本或旧版本正在处理返回 409。

资料列表和详情的可选 parseJob 显示当前版本相关的最新任务，含 jobId、inputVersionId、status，成功后有 outputVersionId，失败时有 message。前端在有活动任务时每两秒更新列表。工作进程按入队顺序逐份领取 QUEUED 任务，转为 RUNNING 后在数据库事务外调用模型。成功时复核当前版本，原子地追加新版本并标记 SUCCEEDED。整份任务失败标记 FAILED，保留原文和旧版，不自动重新入队。排队期间归档或替换的资料不会再发往模型。请求发出后再修改资料仍可能计费，过期结果不会覆盖新版。

后台队列使用 PostgreSQL 的 markdown_job 表。重启后继续处理排队项，运行项超过五分钟没有心跳则标为失败。建模任务和同一本体的后台解析互斥，提交冲突返回 409。任务不会修改工作区选材。

### 单份解析

新建与追加版本均接受可选的 parseMode，省略时为 STATIC。SQL 仅支持 STATIC。Markdown 的 LLM 模式先执行相同的章节划分和敏感内容过滤，再将安全章节按文档顺序分批发给后端配置的 DeepSeek 服务。每批最多 100 个片段，按双层 JSON 转义后的字节数和上下文预算分配，目标约 24000 字节。超长章节优先在换行或句末切分，保留标题路径和同章前文，尽量附表头。只允许引用当前切片的正文。单份最多 32 批、30000 个原文单元，超限在发送前拒绝。默认输出 32768 tokens，部署上限与超时见 README。过滤不能保证脱敏，请先确认资料允许外发。

新智能解析版本标记为 `markdown-llm-4`。每条知识保留独立陈述 statement 和逐字匹配同一切片的原文 quote（各 1 至 1000 字）。智能提取的知识点还包含 type 和主体 subject。一般业务字段上限 500 字。旧版本仍可读取。相同资料更新时，若最近成功的同解析器版本有唯一、标题路径和原文完全相同、各单元全部匹配且未命中上下文依赖提示的章节，可复用知识点并标记 reused，重新计算位置。与该版全文相同则重新调用模型。

| type | 含义 | 除主体外的业务字段 |
|---|---|---|
| ENTITY | 业务实体，如流程或参与角色 | 无 |
| RELATION | 主体指向客体 | predicate、object，可选 condition |
| RULE | 业务要求、许可或禁止 | effect，可选 condition |
| CONDITION | 何时触发什么结果 | condition、effect |
| EXCEPTION | 明示的豁免或替代规则 | exception、effect，可选 condition |

实体可附 aliases，主体与别名须出现在同一摘录。规则、条件、例外可附 actor、action、modality（MUST、MUST_NOT、MAY）。有 condition 时可附 threshold，包含 property、op（GT、GE、LT、LE、EQ）、原始十进制数字字符串 value 和可选 unit。数值和单位须能在摘录中找到。复杂条件仍保留原文。

例如按需产品的计费规则可以表达为

```json
{
  "type": "RULE",
  "subject": "按需产品",
  "condition": "客户直接选择开通服务",
  "effect": "事后按小时计费",
  "statement": "按需产品可直接开通服务，事后按小时计费。",
  "quote": "对按需产品，客户可以直接选择开通服务，采用事后（按小时）计费的方式，完成计费，支付。"
}
```

资料详情按类型计数并筛选。表格补录保留 origin=TABLE，不推断 type。旧版本仅有 statement 和 quote 时显示为未分类。重新解析按原文追加新版本，不更改工作区选材。

澄清、生成、修订和增量构建会把 knowledgeHints 统一成对象，移除 quote，保留 statement 及结构化字段。hintId 在当前输入快照中由章节短 ID、# 和原始零基序号组成。category 沿用提取类型，旧陈述标为 FACT，表格补录标为 TABLE，出处、来源等列标为 REFERENCE。分类仅供核对，不自动排除知识点。相同章节内陈述和限定字段相同的重复项只发送一次，保留原编号映射，不跨章节合并。知识点编号不可用作证据，仍须引用原文章节。

模型未返回有效知识点时也尝试表格补录。后端对安全章节中的常规 Markdown 表格做补录。按首个非序号列作为行名，为后续具名列中仍有文字或数字未被摘录覆盖的句子补入「行名（列名）：原句」。只认章节内唯一定位的摘录，重复值可能产生重复提示。跳过围栏代码、空值、列数不匹配及超长陈述。该检查无法发现已引用内容的语义遗漏，issues 为空也不代表知识完整。

每章 units 按句子和表格行记录 UTF-16 位置。MATCHED 表示文字已匹配。PARTIAL 表示摘录不完整或限定词有出入。AMBIGUOUS 表示重复摘录无法唯一定位。UNPROCESSED 表示缺少摘录。NO_FACT 需要模型明确给出完整单元摘录和跳过原因，命中部分条件、例外、数值信号时仍列为待核对。未解决的单元汇总为 SOURCE_GAP，建模时按相对行号 reviewLines 提醒复核。程序无法证明业务完整性。

出现漏章、单条无效记录时只重试相关片段。截断、格式错误、空响应、服务错误或超时可重试本批一次。限流、配置错误等直接停止。仍失败的批次或记录产生 BATCH_FAILED、POINT_REJECTED 等提示，有可用知识时保存 PARTIAL 并按原有规则要求确认。无安全章节、超出预算、模型未配置或没有可用知识时返回 422，供应商异常按错误类型返回。最终失败不创建版本。版本并发检查仍在写入时执行，已发出的请求可能计费。

默认单份上限 5 MiB，按清除开头 UTF-8 BOM 后的 UTF-8 字节数计算。拒绝 NUL、非法编码和纯空白。保留换行、缩进和 Unicode 原貌。contentHash 为存储文本 UTF-8 的 SHA-256 小写十六进制。SQL 方言与应用数据库独立，第一版默认解析 PostgreSQL DDL；其他方言支持范围按实际样本验证。parserVersion 包含解析器、方言、策略版本。pg-ddl-2 支持列默认值中的无参函数调用，如 DEFAULT now()。解析仅提取结构，不运行函数。历史解析结果保持原样，需重新解析时请上传新版本。

parsed_content 统一为 Parsed。以下示例对应原文 `CREATE TABLE orders (id bigint);`，区间按 Java / JavaScript 的 UTF-16 码元计，start 从 0 开始、end 不含末尾。行号从 1 起，两端含，CRLF 按一次换行计。后端从原文切片得到 quote，禁止从格式化 SQL 反推位置。

```json
{
  "fragments": [
    {"kind":"TABLE","localId":"T1","table":"orders","span":{"start":0,"end":32,"startLine":1,"endLine":1}},
    {"kind":"COLUMN","localId":"C1","table":"orders","column":"id","sqlType":"bigint","span":{"start":21,"end":30,"startLine":1,"endLine":1}}
  ],
  "issues":[]
}
```

| kind | 处理规则 |
|---|---|
| TABLE / COLUMN | 表名保留 schema 和标识符大小写语义。字段带 SQL 类型、显式可空性与注释。未知项省略。按 table 分组预览 |
| CONSTRAINT | PK、FK、UNIQUE、CHECK 独立定位。联合键保持顺序，FK 两端等长且非空，CHECK 必带 expression |
| RAW_DDL | 独立 COMMENT ON 用原语句补充依据，能识别的 ALTER TABLE 新增约束生成 CONSTRAINT。仅能确认属于安全 DDL 的未支持片段可带警告回退。禁止执行 SQL |
| SECTION | Markdown 按标题路径、文档顺序切分，保留标题和正文，父节不重复子节。无标题用空路径。表格、代码块保持完整 |

同一版本 localId 唯一，区间允许合理嵌套。多个语句分别记录证据。独立注释不拼接成虚假的连续原文。跳过 INSERT、凭据及无法判定安全的片段，记录 Issue；若父片段覆盖敏感内容也必须排除或缩小范围。文档、注释均当作数据，不能改变系统指令。不得将未经筛选的整份原文追加给模型。

- SUCCESS 有可用片段且无程序警告。PARTIAL 有可用片段和警告，须显式传 allowPartial=true。FAILED 无可用片段，保留原文和错误，禁止入选。
- 新建和替换同步解析。静态解析的有效文本即使解析失败也返回 201，当前指针指向最新上传版本，界面可改选之前可用的版本。整个流程不生成业务实体或自动确认事实。

## 3　正式 API 与联调

路径前缀 /api/v1/ontologies/{ontologyId}。请求和响应统一 UTF-8 JSON。禁止重复键、未知字段、null 和隐式转换。非法 JSON 返回 400，超大 413，语义校验失败 422，版本冲突 409，越权和不可见资源统一 404，内部错误 500。错误对象仅含 findings 数组，path 为 JSON Pointer，禁止返回内部堆栈。POST /sources 和 POST /sources/{sourceId}/versions 在静态解析时无论成功与否均返回 201 Source，按 current.parseStatus 展示。详情、历史、归档和所有正式字段见 OpenAPI。下列示例按顺序使用不同类型的 revision。

1. POST /api/v1/ontologies 创建本体，假设返回 ontologyId=7、revision=1。
2. POST /sources 上传 orders.sql，返回 sourceId=9、current.versionId=41。上传不自动选中。UI 勾选后 PUT 保存。
3. PUT /api/v1/ontologies/7，返回 revision=2。
4. 依次 POST /context-estimates 和 /runs，后者带 Idempotency-Key。成功模型假设为 91。
5. 新增意见，假设返回 feedbackId=5、revision=1。再次提交 /runs 时换新的键，提交本体 revision=2 和意见 revision=1。

```json
[
 {"name":"采购","goal":"识别采购订单"},
 {"name":"orders.sql","type":"SQL","content":"CREATE TABLE orders (id bigint);"},
 {"revision":1,"name":"采购","goal":"识别采购订单","workspace":{"sourceVersionIds":["41"],"allowPartial":false,"decisions":[]}},
 {"task":"GENERATE","revision":2},
 {"target":"MODEL","text":"请检查是否遗漏供应商关系，依据不足请保留空引用。"},
 {"task":"REVISE","revision":2,"baseVersionId":"91","feedback":[{"feedbackId":"5","revision":1}]}
]
```

示例数组各项分别作为请求体发送。若选择澄清，先发送 task=CLARIFY，成功后 PUT 保存 clarificationRunId 和 decisions，使用响应中新 revision 继续。完整路径和请求见 fixtures/requests.json。

## 4　快照与证据

generation_run.snapshot 按以下内部结构持久化，引用类型来自 OpenAPI。不可变快照保留已选输入、模板版本、格式化算法和模型配置。使用数据库主键的内部部分禁止直接交给模型。

```typescript
type Snapshot = {
  request: RunRequest
  namespace: string
  goal: string
  workspace: Workspace
  answers: {question:string,answer:string}[]
  feedback: Feedback[]
  modelName: string
  promptVersion: string
  formatterVersion: string
  budget: Budget
  refs: Record<string,
    | {kind:"FILE",versionId:Id,localId:string}
    | {kind:"GOAL"} | {kind:"ANSWER",answerIndex:number}>
}
```

- 选材按 workspace.sourceVersionIds 顺序，版本 41 的 C1 对应 S1.C1。G1 为目标，A1 起为有效问答，answerIndex 从 0 开始。澄清不包含旧回答。未明确回答、反馈、旧模型不能作为新事实来源。原始材料按片段顺序与短 ID 打包，DDL 按表分组输出紧凑的表、列、约束和注释，Markdown 提供标题路径与原文。禁止发送全部 parsed_content 或重复拼接完整原文。
- 修订时基线 TTL 投影为 ModelDraft，旧证据先解析成 (versionId,localId) 或准确的目标、问答原文，再映射到新 refs。资料已移除、版本已换或内容已变时去掉失效引用并记录 EVIDENCE_DROPPED，禁止沿用同名短 ID。refs 中仅保留实际发出的材料。历史模型的证据映射保持不变。
- evidence_map 为元素地址到短 ID 数组的映射，地址见主文档 §6。回查 model_version → generation_run → snapshot.refs → 对应版本片段；仅允许该模型引用过的 ID。问题回查只允许本次成功问题引用的 ID。归档来源不影响历史引用，本体归档后所有接口不可见。目标返回原文，回答返回问题、换行、答案，文件返回 fragment、name、sourceId、versionId、quote。证据 ID 由程序校验，语义由人评估。

- 从增量候选继续修订时，已继承的历史证据单独保留。增量输入、历史引用 B 编号与对应版本范围详见 [P5](P5.md)。

## 5　写入边界

新建来源时同一事务创建来源、首版并回填 current_version_id，提交前指针必须非空。替换和归档必须核对 baseVersionId，过期 409 VERSION_CONFLICT。版本号从 1 顺增，重复内容也允许新建。锁顺序、归档时移除选择、运行和意见规则见主文档 §3、§5、§6。禁止硬删除或更新既有版本的原文。PostgreSQL 约束无法验证 jsonb 内全部引用，必须由应用层在事务中检查。禁止记录完整 Prompt 或数据库凭据。

## 6　验收用例

| 场景 | 预期 |
|---|---|
| 同名文件、不同本体 | 不合并，跨本体读取返回 404 |
| 带中文、emoji、CRLF 的 Markdown | 前端 slice(start,end) 与后端 quote 逐字符相同 |
| 复合外键、独立注释、混入 INSERT | 键顺序保留，注释可定位，INSERT 不进入上下文，出现警告 |
| 两个标签页以同一版本提交修改 | 仅一个成功，另一个 409 |
| 空资料生成、超预算生成 | 前者允许，后者无模型调用 |
| 同键网络重试、同键改目标 | 前者同一 runId，后者 409 |
| 输出引用其他运行才有的 ID | 当前快照无此 ID 则失败。短 ID 重名时始终按本次快照解析 |
| 资料更新并归档 | 旧模型证据与原文一致，无法新选入 |
