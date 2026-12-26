# Ontology Model 开发入口

先看 README、docs/Ontology-Model.md §1、§4、§8、§10。用户未另指定时从 P0 开始。T01 已提供，先核对样例。P0 使用本地 demo profile，实现 T02–T05 和 A01–A08。不要把静态 HTML 或硬编码图作为交付。已有代码先读项目说明并保留现有改动。

- backend/ 使用 Java 21、Spring Boot、Maven Wrapper、Jena。frontend/ 使用 React 19、TypeScript、Vite、Ant Design 6、CSS Modules、原生 CSS、clsx、Cytoscape.js。演示由前端代理 /api 到 8080。正式实现使用 PostgreSQL，禁止执行上传的 SQL。
- 正式功能按 P1–P4 顺序推进。产品行为查主文档，资料规则查 docs/Ontology-Sources.md，网络字段查 contracts/，数据库查 database/。demo 的 Preview 不含正式版本 ID。协议改变同步更新测试和文档。
- 全量生成允许用户确认后运行有上限、可追溯、可停止的自动复核与修复。每轮校验并拒绝退化结果，歧义交给用户。不引入 RAG、独立知识图谱、逐条审批、任意 TTL 导入。真实凭据只从后端配置加载。固定测试不可调用真实供应商。
- 交付时在对应目录执行 ./mvnw test、npm ci、npm test、npm run build，提供启动步骤和验收结果。记录失败和未运行项。完整应用未实现前勿声称已通过端到端验收。

前端目录约定见 README 的「代码导航」。入口在 frontend/src/app，页面组合在 pages，功能和同名测试放在 features 对应目录。生产代码的 domain 和 shared 不依赖页面与业务组件。后端解析器及对应测试位于 demo.sources.parser，保持解析层独立于 Spring 和持久化。
