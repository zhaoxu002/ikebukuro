# ModelDraft v2 使用与验收

正式 p1 环境沿用 README 的数据库和启动步骤。已有后台解析版无需迁移。历史四组草稿仍按原格式读取。新生成和修订使用 v2.1 提示词，要求 schemaVersion 为 2，并返回 constraints、policies 两个数组。旧版 demo 固定样例继续用于兼容测试。

## 从采购制度到样例校验

1. 导入包含采购订单、供应商与规则的资料。可选择 Markdown 知识解析。建模时说明关注的对象、数量、条件和例外。
2. 在新版本的元素表查找约束与业务规则，或从所属概念详情进入。核对证据，特别注意是否漏了“提交后”“仅限”“除外”等限定语。每个规则和每个例外均需真实的非目标依据 ID。证据存在不保证语义正确。
3. 查看知识覆盖提示。每条已提取知识点以章节短 ID 加 # 加序号定位。生成时的 coverage 对象只用于任务 findings。后端检查元素地址与章节依据，缺失或不匹配记为未覆盖。未提取、未选中和已过滤的资料不计入覆盖。没有提示不代表没有遗漏。
4. 打开“样例数据校验与 SHACL 导出”。填写数组并校验。下例假定模型存在相应 key，实际输入要使用所选模型的标识符。

```json
[
  {"id":"o1","types":["PurchaseOrder"],"values":{
    "amount":["10001.00"],"hasSupplier":["s1"],"submitted":[true],
    "approvedAt":["2026-01-01T08:00:00+08:00"],"sentAt":["2026-01-01T01:00:00Z"]
  }},
  {"id":"s1","types":["Supplier"],"values":{"active":[true]}}
]
```

API 为 POST /api/v1/ontologies/{ontologyId}/model-versions/{modelVersionId}/validate，请求对象的 instances 字段为上面数组。上限 200 条、256 KiB。ID 在批内唯一，允许英文、数字、下划线和短横线。值为数组，decimal 用字符串，integer 用整数，boolean 用布尔值。关系引用同批目标 ID。无外部读取、持久化或模型调用。缺少必填值时省略属性或传空数组。空批次仅生成形状。

## 语义和边界

| 项目 | 实现 |
|---|---|
| COUNT、RANGE、IN | Jena SHACL 按不同 RDF 值节点计数。范围、枚举只约束已有值。数值范围用 lower、upper 和 inclusive。十进制去除多余尾零。必填需另加 COUNT。 |
| 条件 | when 全部成立，空数组无条件。via 可跨一条出向关系，如 {"via":"hasSupplier","property":"active","op":"EQ","value":true}。单值或关联对象缺失、多值时无法判定。任一条件明确为假则未触发。 |
| DISJOINT | scope 与 other 两类互斥，when 必须为空。写入 owl:disjointWith。继承闭包包含双方的样例违规。存在已声明共同子类时拒绝生成。 |
| BEFORE | property 严格早于 other。两者均为本对象 dateTime。使用含时区时间，比较实际时刻。相等违规，缺失、多值或无时区无法判定。 |
| 推理 | 从样例声明的多个类型沿显式继承关系递推所有父类，用于属性归属、关联目标和规则适用性检查。报告 inferred 列出新增类型。未实现通用 OWL 推理器。 |
| 政策 | MUST、MUST_NOT、MAY 结合例外给出待复核提示。文字条件无法自动判定。不会执行审批或据此推断审批已经完成。 |
| 冲突 | 检查单项范围、相同条件和无条件下的继承数量冲突。不同表达式的逻辑等价、复杂区间交集仍需人工核对。 |

## 存储与交换

完整 TTL 通过 md:version 标记草稿格式。每条扩展记录有稳定 IRI、类型、适用概念、顺序和 rdf:JSON 定义。证据独立存于 evidence_map，例外地址为 K/key/exceptions/index。写入前验证图同构和草稿往返相等。修订时按版本重新绑定，失效依据显示 EVIDENCE_DROPPED。新规则不能使用空依据。版本比较按来源身份识别证据变化。

导出的 SHACL 仅包含无条件 COUNT、RANGE、IN。其余记录在 omitted 列出。外部验证器需自行提供对应命名空间、类型及继承信息和规范化数据。导出的完整 TTL 中应用词汇仅供理解该格式的软件读取。仍不接受任意 TTL 上传。

与初始提案的差异包括使用图内版本标识、RDF JSON 定义和任务 findings，避免新增数据库字段。当前下载提供完整 TTL 和无条件 SHACL。没有单独的基础 OWL 下载、自动审批或全领域规则引擎。
