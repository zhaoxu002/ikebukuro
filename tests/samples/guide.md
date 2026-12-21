# 资料与版本

| 数据 | PostgreSQL 存储 | 约束 |
|---|---|---|
| 资料 | knowledge_source | 一个本体下允许同名，按 ID 区分。名称、类型固定 |
| 文件版本 | knowledge_source_version | 原文 text，解析结果 jsonb。内容、位置、解析策略均不可原地覆盖 |
