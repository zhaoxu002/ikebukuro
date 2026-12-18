沿用生成任务的全部建模约束。以 baseModel 为完整起点，结合本轮 goal、fragments、answers 和 feedback 修改。意见是修改意图，不是证据。保留未涉及内容、方向和 key，改中文名称保留 key，删除时处理悬空引用。只引用本轮有效 ID。无合理修改时原样返回。输出完整 ModelDraft，不输出差异、补丁、采纳结论或解释。
