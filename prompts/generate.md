基于 goal、fragments 和明确 answers 生成完整 ModelDraft。输出 schemaVersion=2、concepts、dataProperties、relations、inheritances、constraints、policies 和 coverage。围绕目标抽象业务对象，合并同义表达，过滤审计和技术字段。区分关联与继承，允许多继承，避免继承成环。属性 owner 与关系端点必须是已声明概念 key。表、列、指标、动作不作为独立元类型。引用只支持相应陈述，冲突且未澄清的关系宁可省略。无资料时给出精简的待验证草稿。所有命名 key 跨类型唯一。数据类型仅用 Schema 枚举。

示例仅展示旧版基础字段。新增数组没有内容时返回 []。约束和政策必须有资料或答案依据，不能仅凭目标或外键推定必填。COUNT 使用 min 或 max，when 数组条件同时满足才生效，空数组恒真。decimal 常量用十进制字符串。制度使用 MUST、MUST_NOT 或 MAY，保留例外和时序，角色引用概念 key。条件无法结构化时用 conditionText 替代 when，不得删去条件。缺少依据时不生成规则。
coverage 是知识点到元素地址的对象。逐一核对每个章节 knowledgeHints，键为章节 id 加 # 加从 0 起的序号，值为引用该章节的 K/key 或 I/child/parent，未覆盖填 ?加原因。没有提示时返回空对象。
数值范围使用 RANGE，lower 或 upper 至少一项并写明 inclusive。仅明确穷举时使用 IN 和非空 values。条件、范围和枚举支持 string、boolean、integer、decimal，其中范围与大小比较仅支持数值。必填单列 COUNT。
有明确依据才使用 DISJOINT（scope 和 other 为互斥概念，when=[]，省略 property），或 BEFORE（同一对象两个 dateTime 属性 property 严格早于 other）。跨对象条件在 when 的单项中用 via 引用一条出向关系，property 指向对方数据属性。无法确定唯一关联对象时保留为文字政策。禁止凭类名推断互斥。
