# Ontology Model / v2.0

当前实现到 P1。工作台支持在 PostgreSQL 保存本体、工作区、Markdown 和 SQL DDL 版本，按解析片段预览原文。无需模型密钥。首次构建需联网下载依赖。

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
| backend/、frontend/ | Spring Boot 服务和 React 工作台 |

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

## P1 本地启动

准备完整 JDK 21、Node.js 22、PostgreSQL 15+ 和一个由当前应用用户拥有的空库。以下 Bash 示例假设已有本地 PostgreSQL 用户 ikebukuro，可按实际环境替换用户名与地址。Windows 使用 mvnw.cmd。

```sh
export P1_DB_USER=ikebukuro
export P1_DB_URL=jdbc:postgresql://127.0.0.1:5432/ikebukuro
read -rsp "PostgreSQL password " P1_DB_PASSWORD
export P1_DB_PASSWORD
# 首次在空库执行一次，后续启动跳过此行
PGPASSWORD="$P1_DB_PASSWORD" psql -h 127.0.0.1 -U "$P1_DB_USER" -d ikebukuro -v ON_ERROR_STOP=1 -f database/Ontology-Sources.sql
cd backend
./mvnw test
./mvnw spring-boot:run -Dspring-boot.run.profiles=p1
```

可通过 P1_NAMESPACE_PREFIX 指定绝对 IRI 前缀，默认 https://example.org/ontology/ 。后端只监听本机，不自动修改表结构。另开终端启动前端。

```sh
cd frontend
npm ci
npm test
npm run build
npm run dev
```

打开 http://localhost:5173/ontologies ，新建本体后导入资料，在预览中选择版本，再点「保存工作区」。替换只追加新版本，原选材保持不变。归档资料会隐藏全部版本并移除已保存的相关选择。归档本体后无法通过界面恢复。P1 尚未提供真实模型生成。

## P0 独立演示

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

打开 http://localhost:5173/demo ，点击「生成样例草稿」，选择采购订单或所属供应商连线查看依据，下载 procurement.ttl。页面刷新会清空结果。意见功能仅展示入口。

Vite 将 /api 转发至 127.0.0.1:8080。仅 demo 且未启用 prod 时提供演示接口。可在根目录复核草稿。

```sh
curl http://127.0.0.1:8080/api/demo/context
curl -X POST http://127.0.0.1:8080/api/demo/generate
curl -H 'Content-Type: application/json' --data-binary @fixtures/draft.json http://127.0.0.1:8080/api/demo/preview
```

验收结果见 [P0](docs/P0.md) 和 [P1](docs/P1.md)。
