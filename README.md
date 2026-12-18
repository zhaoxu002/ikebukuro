# Ontology Model / v2.0

基于 v2.0 工程包实现的采购本体离线演示。使用固定样例，无需数据库、登录或模型密钥。首次构建需联网下载依赖。

| 路径 | 用途 |
|---|---|
| AGENTS.md | 开工约束、P0 任务与交付要求 |
| docs/Ontology-Model.md | 产品行为、任务状态、反馈、技术选型与验收 |
| docs/Ontology-Sources.md | 文件导入、解析与历史依据 |
| contracts/Ontology-Sources.openapi.yaml | 全部 25 个正式操作，OpenAPI 3.1。文件名沿用历史链接，接口前缀仍为 /api/v1 |
| database/Ontology-Sources.sql | PostgreSQL 15+ 空库建表，六张表 |
| prompts/ | 公共约束和三个任务模板 |
| fixtures/ | 固定采购样例、期望 RDF、澄清输出、正式请求 |
| prototypes/Ontology-Workflow.html | 离线交互参考，内置数据与逻辑均为演示 |
| tests/ | Python 契约检查、PostgreSQL 约束测试 |
| backend/、frontend/ | P0 实现位置 |

## 复核

在工程根目录执行以下命令。应用无需依赖 Python，脚本仅检查交付物。

```sh
python -m pip install -r tests/requirements.txt
python tests/check.py
```

数据库检查只在新建的空白测试库执行。测试数据事务会回滚，序列仍会推进，不要对现有库重复执行。

```sh
psql "$TEST_DATABASE_URL" -v ON_ERROR_STOP=1 -f database/Ontology-Sources.sql -f tests/smoke.sql
```

## 本地启动

安装完整 JDK 21 和 Node.js 22。分别在两个终端从仓库根目录执行。Windows 使用 mvnw.cmd。

```sh
cd backend
./mvnw test
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

```sh
cd frontend
npm ci
npm test
npm run build
npm run dev
```

打开 http://localhost:5173，点击「生成样例草稿」，选择采购订单或所属供应商连线查看依据，下载 procurement.ttl。页面刷新会清空结果。意见功能仅展示入口。

Vite 将 /api 转发至 127.0.0.1:8080。仅 demo 且未启用 prod 时提供演示接口。可在根目录复核草稿。

```sh
curl http://127.0.0.1:8080/api/demo/context
curl -X POST http://127.0.0.1:8080/api/demo/generate
curl -H 'Content-Type: application/json' --data-binary @fixtures/draft.json http://127.0.0.1:8080/api/demo/preview
```

验收结果见 [P0](docs/P0.md)。正式数据管理、真实模型与修订按产品文档分阶段实现。
