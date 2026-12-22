# ModelDraft v2 表达能力扩展提案

评审稿 · 基线 9ce1d5b · 未修改现行契约。v2 指草稿格式版本，与 HTTP API 版本独立。

## 1. 要解决的业务问题

假设采购制度规定“草稿允许不填供应商，提交后必须且只能有一个供应商。采购金额超过 10000 元须由部门经理审批。紧急采购可先执行，后补审批。”仅保留订单到供应商的关系会漏掉数量和生效条件。把紧急采购标成免审批则会改变制度含义。

建议保留 concepts、dataProperties、relations、inheritances，增加 constraints 和 policies 两个数组。前者定义可针对一份数据快照检查的要求，后者记录业务义务、禁止、许可及例外。界面将两者挂在所属概念详情中，图上只显示摘要。规则有独立证据和版本地址，不作为业务概念节点。此提案调整 Ontology-Model.md 的 D08 和 §4.1，继续排除指标计算、流程执行和任意脚本。

## 2. 一份贯穿示例

以下为合并到原四组上的增量，假设已有 PurchaseOrder、DepartmentManager、关系 hasSupplier，以及单值属性 submitted（布尔）、amount（人民币元，decimal）、urgent（布尔）。假设属性含义、币种和单值性已获确认。短 ID 仅用于示例。

```json
{
  "schemaVersion": 2,
  "constraints": [
    {
      "key": "SubmittedSupplierCount",
      "scope": "PurchaseOrder",
      "when": [{"property":"submitted","op":"EQ","value":true}],
      "kind": "COUNT",
      "property": "hasSupplier",
      "min": 1,
      "max": 1,
      "evidenceIds": ["S1.M0"]
    }
  ],
  "policies": [
    {
      "key": "HighAmountApproval",
      "scope": "PurchaseOrder",
      "when": [{"property":"amount","op":"GT","value":"10000"}],
      "modality": "MUST",
      "requirement": "由部门经理审批",
      "actor": "DepartmentManager",
      "exceptions": [
        {
          "when": [{"property":"urgent","op":"EQ","value":true}],
          "effect": "允许先执行，仍须补办部门经理审批",
          "evidenceIds": ["S1.M1","A1"]
        }
      ],
      "evidenceIds": ["S1.M1"]
    }
  ]
}
```

草稿不触发此约束，不代表草稿允许多个供应商。若所有阶段至多一个有独立依据，再加无条件 max=1。若资料只说“提交后”，没有可靠的 submitted 字段或状态映射，应保留文字并询问怎样认定已提交，不能猜测状态码。金额等于 10000 不触发本条，其他审批要求仍可能适用。

## 3. 建议契约

v2 六个数组均必填，新增两组允许为空。所有对象关闭额外字段。新条目沿用已有 key 和 evidenceIds 格式，key 跨组唯一且修订时保持稳定。scope 指向概念，适用于其显式子类。每个条目独立引用依据。例外随父条目修订，单独保留来源。

| 字段 | 约定 |
|---|---|
| when | 空数组表示无条件。非空数组为全部满足，首期只允许单值数据属性与常量比较。条件必须适用于 scope 或其祖先。布尔和字符串支持 EQ、NE，数值另支持 GT、GE、LT、LE。十进制用规范十进制字符串按数值比较，禁止浮点近似。 |
| COUNT | property 可指数据属性或出向关系。min、max 至少一个，均为非负整数，min ≤ max。按不同 RDF 值节点计数，缺失计 0。 |
| RANGE | 数值数据属性。lower、upper 至少一个，均为 {value, inclusive}。每个已有值都要满足，必填另加 COUNT。 |
| IN | 数据属性。values 为非空、同类型、无重复的允许值集合。仅在原文明示穷举时生成。 |
| policies | modality 为 MUST、MUST_NOT、MAY。requirement 为非空业务陈述，actor 可选且须引用概念。exceptions 为条件、影响原文和依据的数组。禁止执行文本。 |

为防止条件无法形式化时被误读为无条件，另定义 policies 的文字分支。使用 conditionText 取代 when，二者严格互斥，例外同理。文字分支标记为“需人工解读”。例如“已取消订单禁止付款”可记录为 MUST_NOT，conditionText 为“订单已取消”，requirement 为“付款”。无法确定语义时保留原文并列为待澄清。类互斥另列后续公理扩展，须有明确依据才映射 owl:disjointWith，不能仅从名称不同推断。

## 4. 从资料到模型的保护措施

1. Markdown 知识提取保留阈值、单位、否定、时序和例外。生成时继续传章节原文。DDL 外键可支持关系，单凭外键不能推出业务必填。数据库非空约束与业务阶段要求分开核对。
2. 新增约束和规则必须有可解析的资料或明确问答依据。目标不能单独证明事实。证据 ID 校验只证明来源存在，业务人员仍需核对含义。资料冲突时展示两边依据，优先澄清，直接生成时留下未解决项。
3. 建议给已提取知识点分配版本内稳定 ID，在生成响应外层增加 coverage，与 draft 并列，记录每个知识点对应的元素地址或未采用原因。后端补齐未返回项为“未覆盖”，检查地址和引用。复核页可从未覆盖项跳回章节。coverage 随任务保存，不写入领域图。它只能衡量已提取知识点，无法发现所有漏读的原文或被过滤章节，应另列解析警告。
4. 校验悬空引用、类型、上下界、同一条件下冲突约束及继承后的明显矛盾。无法证明兼容的重叠条件给出复核提示。修订时若证据失效，保留历史版本，新版本将无依据条目移入待复核清单，显示移除差异，禁止静默转成无条件或沿用过期 ID。

## 5. 保存、导出和还原

沿用 model_version.turtle 与 evidence_map。建议增加 draft_schema_version，旧行按 1 读取。保留原四组 OWL/RDFS 映射。新增项使用固定应用词汇、稳定 IRI 和显式类型，分别记录 scope、property、条件、上下界、义务和例外。条件及例外使用有序 RDF 列表，值携带 XSD 类型。声明这些记录为应用元数据，通用 OWL 工具不会自动执行。证据沿用 K/<key>，例外用 K/<key>/exceptions/<index> 在版本内定位，比较时按内容对齐。证据 ID 仍留在版本元数据，单独 TTL 不含完整溯源。

建议提供两个下载选项。完整 TTL 包含应用词汇并支持系统内部还原。基础 OWL 仅导出原四组，明确提示省略数量。后续可额外导出 SHACL 形状供实例校验，无条件 COUNT 映射 sh:minCount 和 sh:maxCount，RANGE 映射含边界或不含边界的范围，IN 映射 sh:in。带条件条目只在能保持原语义时编译，否则列明未导出项。不能去掉条件后导出。OWL 开放世界推理无法直接用来判定记录漏填。

Codec 按版本选择投影器，旧 TTL 不回写。新版本同时检查 RDF 图同构和规范化 draft → TTL + evidence_map → draft 深度相等，防止编码前遗漏字段。旧版本读取时在内存补空数组。新旧版本比较先统一投影。旧客户端不能无提示覆盖 v2 数据。生成、修订、详情、比较、反馈地址及前端类型一起升级。当前项目保留 TTL 为事实来源，无需再维护第二份可编辑草稿。

## 6. 交付顺序和验收

| 阶段 | 工作与通过标准 |
|---|---|
| A 先保留语义 | 更新 OpenAPI、InputsPrompt、生成与修订提示词、Validation、Codec、Versions、Diffs、Feedback 及详情页。支持 COUNT 和带例外 policies，附来源及未覆盖清单。旧版可读可修订，新版能无损往返。仅校验草稿结构，不宣称已检查真实订单。 |
| B 增加可检查范围 | 加入 RANGE、IN、SHACL 导出和离线样例校验。定义数据集完整性与子类处理。条件属性缺失、多值或类型错误报告“无法判定”，不当作通过。 |
| C 按需要扩展 | 评估类互斥、跨对象条件和时序规则。审批是否按时完成需要事件、时间及实例数据，单靠本体无法判断。 |

验收样例包括已提交订单供应商数 0、1、2 分别违规、通过、违规。未提交不触发，提交状态缺失无法判定。金额 10000 与 10000.01 分别不触发和触发该审批条款。紧急订单保留补审批义务。删除例外、将 GT 改成 GE、只修改证据均应能在版本比较中发现。错误引用、倒置范围、缺失条件和重复 key 应被拒绝。用固定样例验证，不调用线上模型。
