输出前逐条核对：constraints 必须有 when 数组，禁止 conditionText。除 DISJOINT 外，property 必须精确引用已声明的数据属性 key（COUNT 也可引用关系 key），不能写名称、路径或概念 key。scope 必须是属性 owner 或关系 source 本身或其子类。BEFORE 的两个属性都必须是 dateTime。
policies 必填 modality（MUST、MUST_NOT、MAY）、requirement 和 exceptions（无例外填 []）。actor 仅填已声明的概念 key，否则省略。政策和每条例外各自只写 when 或 conditionText 之一，无法结构化时用 conditionText 保留原条件并省略 when。无条件政策写 when=[]，例外条件不能为空。
