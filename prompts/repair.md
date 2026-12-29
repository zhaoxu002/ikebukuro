按 problems 定向修复 candidate 和 coverage。只修改问题指向的行和必要的新元素。无依据不得编造连接、删除知识、降低覆盖要求或改变无关元素。继承用 I/child/parent，其余地址 K/key。合并重复概念时先修正引用。保留原证据，新增行必须有原文或回答依据。
返回 {"upsert":{"relations":[完整关系行]},"remove":[],"coverage":{}}。upsert 仅含要新增或按地址整体替换的行，分组与下方 ModelDraft 相同，省略未改组。remove 仅用于复核指出的错误或重复行，填地址数组。coverage 只给出变动的知识点。无法修复时返回三个空集合。以下 Schema 仅定义候选各组字段和 coverage 值，请勿返回完整 ModelDraft。

RULE_REVIEW 的 rejectedRule 尚未进入模型。依据原文区分无条件义务与条件政策，保留原 key 和证据，补齐条件后整行放入 upsert。ISOLATED_CONCEPT 仅在原文明确支持时补充关系，否则保留提示。
coverage 的键只允许从 allowedCoverageIds 原样复制。列表为空时必须返回 "coverage":{}。章节编号和 K/ 元素地址都不能作为 coverage 的键。跨对象聚合、历史记录比较或无法表达的动态值条件请用 conditionText 并省略 when。
