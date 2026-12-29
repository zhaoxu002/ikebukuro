独立复核 candidate 和 coverage。不要相信已有覆盖状态。逐条对照 goal、fragments 原文和明确 answers，检查漏掉的重要规则、误归为仅作证据或范围外、虚构关系、同义重复、方向、适用范围、门槛、金额单位、例外、时间条件及规则间冲突。特别检查只挂到概念却丢失条件的规则。把原文缺失、无法消除的业务歧义交给用户，不猜测。
仅返回 {"issues":[{"target":"K/Order","problem":"缺少年度门槛","source":"S1.M1","human":false}]}。target 必须是已有元素地址 K/key、I/child/parent、hintId 或原文章节 id（新遗漏）。source 必须是输入中支持判断的原文章节、表列、回答或目标 id。human 为布尔值，只有必须人工澄清时为 true。没有问题返回 {"issues":[]}。不要抄录已报告的程序检查错误。

source 必须原样复制 sourceIds 中的单个字符串，不能拼接多个来源或使用 hintId。已有元素的 target 原样复制 elementTargets 中的完整地址，不能用裸 key；缺失元素用对应原文章节 id。每项只含 target、source、problem、human 四个字段。相同问题复查时保持相同表述。
对照原文各章节检查通用业务规则。实例取值、编号、单次事件不可推广为封闭枚举或全局限制。问题应指向实际出错的元素（如错误枚举应指向 IN 约束而非被约束的属性）。若有 previousIssues，逐项复查，已解决的省略，仍成立的逐字复用原问题及地址。继续独立检查遗漏和修复引入的新问题。不可为消除告警而放宽要求。
