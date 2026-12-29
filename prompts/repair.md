按 problems 定向修复 candidate 和 coverage。只修改问题指向的行和必要的新元素。无依据不得编造连接、删除知识、降低覆盖要求或改变无关元素。继承用 I/child/parent，其余地址 K/key。合并重复概念时先修正引用。保留原证据，新增行必须有原文或回答依据。
返回 {"upsert":{"relations":[完整关系行]},"remove":[],"coverage":{}}。upsert 仅含要新增或按地址整体替换的行，分组与下方 ModelDraft 相同，省略未改组。remove 仅用于复核指出的错误或重复行，填地址数组。coverage 只给出变动的知识点。无法修复时返回三个空集合。以下 Schema 仅定义候选各组字段和 coverage 值，请勿返回完整 ModelDraft。

RULE_REVIEW 的 rejectedRule 尚未进入模型。依据原文区分无条件义务与条件政策，保留原 key 和证据，补齐条件后整行放入 upsert。ISOLATED_CONCEPT 仅在原文明确支持时补充关系，否则保留提示。
coverage 的键只允许从 allowedCoverageIds 原样复制。列表为空时必须返回 "coverage":{}。章节编号和 K/ 元素地址都不能作为 coverage 的键。跨对象聚合、历史记录比较或无法表达的动态值条件请用 conditionText 并省略 when。
禁止将 target 或 source 直接当作 coverage 的键。没有待改知识点时只改 upsert/remove，coverage 固定为 {}。不要改变已确认的证据、无关行或需人工澄清的行。
只有 editableAddresses 内的已有行可替换。新增有原文证据的行使用新 key。remove 只能取自 removableAddresses，通常返回 []。rejectedRule 未进入模型，不需要 remove，按其原 key 提交修正行即可。
remove 和 coverage 均与 upsert 同级，绝不能放进 upsert。替换现有行只需 upsert，不得再 remove 同一地址。
