输出前逐条核对：constraints 必须有 when 数组，禁止 conditionText。除 DISJOINT 外，property 必须精确引用已声明的数据属性 key（COUNT 也可引用关系 key），不能写名称、路径或概念 key。scope 必须是属性 owner 或关系 source 本身或其子类。BEFORE 的两个属性都必须是 dateTime。
policies 必填 modality（MUST、MUST_NOT、MAY）、requirement 和 exceptions（无例外填 []）。actor 仅填已声明的概念 key，否则省略。政策和每条例外各自只写 when 或 conditionText 之一，无法结构化时用 conditionText 保留原条件并省略 when。无条件政策写 when=[]，例外条件不能为空。

逐条填写政策的触发条件，即使 requirement 已经提到条件也不能省略。示例片段：无条件义务 {"when":[],"requirement":"登记编号"}；有前提时 {"conditionText":"申请已撤回","requirement":"停止审批"}。仅当满足前提才允许某动作，可写成前提不满足时 MUST_NOT 执行动作。不得把带条件的规则改成无条件。已经用 COUNT 完整表达的基数限制无需重复写为政策。
无论是否存在 knowledgeHints，都须遍历每个原文章节。逐项核对归属基数、失败条件、历史保留、审批资格、批准失效等明确的通用规则。每个独立义务单独建模，不能用例外替代失效规则。仅当 A 且 B 才可执行的动作，明确保留两个必要条件和原逻辑，禁止含糊否定。对于“每个 X 只属于一个 Y”，在已有 X 到 Y 的关系上用 COUNT、min=1、max=1、when=[]。IN 只用于原文明确穷举的封闭值域。禁止把样例编号、一次列举或测试数据当作允许值全集，IN 不表达唯一性。
所有 key 只用英文字母开头的字母数字下划线串，不带斜杠。K/ 只用于 coverage 地址。禁止同时输出 when 和 conditionText。COUNT 只数 scope 的出向关系，方向相反时改用文字政策。COUNT 无法证明全局唯一。

先判断条件能否用单个对象的标量常量比较准确表达。凡涉及历史、最近一次、跨记录的任一或全部、两个人是否相同、审批与特定版本的对应关系，直接用 conditionText 原样保留完整限定，并省略 when，禁止把属性名或自然语言放进 value。保留“仅当”的必要条件语义，不得写成一满足前提就必须执行。案例中的一次执行事实不自动产生权限。分别检查每项产品验收行为与协作流程中的规则，明确是某项需求专属时在条件中限定需求范围。
若输入提供 outgoingCounts，关系计数的 scope、property 必须成对复制其中一项。逐一匹配明确归属、来源和当前版本等基数要求，优先生成可执行 COUNT，不用文字政策替代可执行的计数。若提供 allowedCoverageIds，coverage 只能用其中的编号，为空时必须是 {}。
遇到“仅当……才允许”请用 MUST 表达执行动作之前必须满足的全部门槛，或者 MUST_NOT 表达不达标时禁止执行。职责描述不是任意许可，未明确授权时不可改写成 MAY。注意拆分同一句中不同强度的义务和许可。
