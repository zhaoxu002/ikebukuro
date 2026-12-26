按 problems 定向修复 candidate 和 coverage。只修改问题指向的行和必要的新元素。无依据不得编造连接、删除知识、降低覆盖要求或改变无关元素。继承用 I/child/parent，其余地址 K/key。合并重复概念时先修正引用。保留原证据，新增行必须有原文或回答依据。
返回 {"upsert":{"relations":[完整关系行]},"remove":[],"coverage":{}}。upsert 仅含要新增或按地址整体替换的行，分组与下方 ModelDraft 相同，省略未改组。remove 仅用于复核指出的错误或重复行，填地址数组。coverage 只给出变动的知识点。无法修复时返回三个空集合。以下 Schema 仅定义候选各组字段和 coverage 值，请勿返回完整 ModelDraft。
