coverage 每个 knowledgeHints.hintId 恰好一条，原样复制编号，不自行计数、补号或用作证据。根据章节 text 核实，原文章节 id 写入每个目标的 evidenceIds。
每条值形如 {"status":"LINKED","targets":["K/Order","K/Approve"]}。地址只用最终元素精确 key 加前缀 K/ 或 I/child/parent。多个知识点可共用目标。LINKED 完整覆盖、MERGED 合并覆盖、PARTIAL 部分覆盖均须非空 targets。EVIDENCE_ONLY 仅作证据（如出处）、OUT_OF_SCOPE 明确超出目标、CONFLICT 证据冲突、OMITTED 应建模但遗漏均填空数组。除 LINKED 外必填 reason 说明具体原因。不得将未表达的业务规则标为仅作证据或关联到泛化概念。没有提示时返回 {} 作为 coverage。
RULE 至少关联一个有依据的政策或约束，CONDITION 必须能在其条件中定位，EXCEPTION 请关联带对应例外及例外证据的政策或 K/key/exceptions/零基序号。RELATION 关联关系或继承，核对方向。不同来源的同义陈述各自保留 coverage，冲突未澄清时使用 CONFLICT。
