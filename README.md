# Ontology Model / v2.0

[ModelDraft v2 使用与验收](docs/ModelDraft-v2.md) 包含规则、知识覆盖、样例校验与 SHACL 导出说明。

已完成 [P4 本地验收](docs/P4.md)，支持查看每版用量和下载复核记录。线上模型与业务准确性尚未验证。可以直接生成本体，或先澄清问题再生成。支持在 PostgreSQL 保存工作区、资料版本、问答和候选模型，回查证据、采用历史版本和下载 TTL。首次构建需联网下载依赖。

## 按需澄清和增量构建

全量构建可直接生成，或点击「分析疑问」。问题数按实际歧义浮动，允许零题。有已采用版本后，「澄清与生成」默认选择该版本作为增量起点。选入新增或更新资料并保存，点击「增量构建」，在估算窗口核对起点及新增、更新、跳过数量。旧资料不必重新勾选。

能直接合并时生成待审阅的候选版本。遇到关键歧义时先返回问题，保存回答或跳过后再次点击「增量构建」。每次提交独立计算用量。需要从头生成时可切换至「全量构建」。详见 [增量构建范围与验收](docs/P5.md)。

## 外部 TTL 与局部上下文

保存工作区后，在「建模设置」点击「导入外部 TTL」，选择文件或粘贴原文。预览可编辑范围，创建候选版本。在「澄清与生成」选该版本为增量起点，加入新资料即可继续构建。上下文默认为自动选择，也可指定局部或完整模型。详见 [导入范围、数据保留与验收](docs/P6.md)。

## 已有数据库升级

空库直接执行完整建表脚本，跳过以下迁移。已有库升级时，待运行中的任务结束并停止旧后端，再按顺序执行缺少的迁移。每个脚本只执行一次。

```sh
# 仅限尚无 markdown_job 表的旧库
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f database/Markdown-Jobs.sql
# 从 P4 升级，增加增量任务、变更集及冲突澄清支持
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f database/Increment.sql
# 从 P5 升级，允许创建 TTL 导入候选
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f database/Turtle.sql
```

DATABASE_URL 使用指向现有库的 PostgreSQL 连接串（postgresql:// 开头）。

1. 在 backend 目录将 [.env.example](backend/.env.example) 复制为 .env。已有 .env 时直接补充配置。
2. 填入一行 `DEEPSEEK_API_KEY=你的密钥`，无需引号。也可用同名进程环境变量覆盖。不要把密钥放入 frontend、VITE_ 变量或 Git。
3. 从 backend 目录执行 `./mvnw spring-boot:run -Dspring-boot.run.profiles=p4`，前端保持 `npm run dev`。修改配置后重启后端。p4 沿用 p1 配置，原有 p2、p3 启动命令和密钥仍可用。
4. 在「目标与资料」保存工作区，进入「澄清与生成」，选择「分析疑问」或「生成初稿」。在弹窗中确认预算后会把目标、解析后的选材和适用的已答内容发送给模型服务。请只使用获准外发的材料。生成结果默认是候选，确认采用前可以先查看证据。
5. 在「审阅与采用」打开一个版本，默认进入「模型可视化」。全景图可切换环形、网格和力导向布局。选中概念、属性或连线后点「提意见」，也可以对整体模型留言。保存草稿后切换到「继续改进」，勾选本轮要提交的意见，点击「提交意见并修订」。确认后，后端还会向模型服务发送起点模型及所选意见的对象和正文。未选草稿留在原版本。
6. 在「版本比较」中对照原意见查看本轮变化，或切换比较起点。新版本不会自动采用。要回退，打开历史版本并重新确认采用即可，后续版本仍保留。
7. 在「版本历史」选择要复核的版本，分别下载 TTL 与复核记录。后者包含意见原文，分享前请检查。可用 [sources.sql](tests/samples/sources.sql) 和 [guide.md](tests/samples/guide.md) 试跑资料管理场景，两个文件都通过工作台导入，勿执行样本 SQL。

默认使用 https://api.deepseek.com 的 deepseek-flash。可在后端覆盖 DEEPSEEK_MODEL 和 DEEPSEEK_BASE_URL，地址不含 /chat/completions。除本地回环测试外仅支持 HTTPS。没有密钥仍可管理资料并估算预算，提交任务返回 MODEL_NOT_CONFIGURED。预算按字节保守估算，实际用量以供应商为准。

### 排查生成任务

在后端控制台搜索 `LLM run=任务编号`。失败时查看 stage、code 和 path。出现 COVERAGE_IGNORED 时，日志会显示本轮知识点数、模型返回的条目数、保留条目数及忽略原因。保留条目还要核对目标和证据，最终以 linked 和 gaps 为准。

仅在使用测试数据时，可在 `backend/.env` 写入 `IKEBUKURO_LLM_DEBUG=true` 后重启后端。重新提交任务，在同一编号下对照 expectedIds 与 coverage。调试日志还会打印模型最终回复片段，包括未能解析的回复。单条分别截取前 4096、8192、16384 个字符，换行使用 JSON 转义。不会主动打印请求、鉴权头或推理字段，但模型回复可能包含资料原文。调试结束后删除该设置或改为 false 并重启，妥善清理调试日志。


## 批量导入 Markdown 与后台解析

1. 在「目标与资料」点「批量导入与后台解析」，一次选择多个 .md 或 .markdown 文件。文件逐份静态保存，请等待导入进度完成。此时尚未调用模型，可以关闭弹窗，稍后再启动。
2. 勾选要处理的最新版本，每次最多 100 份。新导入的可用文件会在额度内自动勾选。检查列表并确认资料允许外发后点「启动智能解析」。
3. 关闭页面后后端仍逐份处理。资料列表显示排队、解析中、完成或失败，可单独重试。期间可以继续导入，建模任务需等待本体的解析队列完成。
4. 点「查看解析结果」核对摘录，选入新版并保存工作区。未手动切换的工作区继续使用原有版本。

## 单份 Markdown 解析方式

在「目标与资料」导入或替换 Markdown 时，默认使用静态解析。选择「智能解析（LLM）」后，后端将过滤后的章节发送给配置的 DeepSeek 服务，消耗模型额度。仅上传允许外发的资料。智能解析保留原文，并展示知识点与原文摘录，使用前请核对。超出上下文时请拆分文档或改用静态解析。

在「查看原文与版本」选择历史版本，点「重新解析」可切换方式并新增版本。要用于后续建模，请选入新版本并保存工作区。

## 工程目录

| 路径 | 用途 |
|---|---|
| AGENTS.md | 开工约束、P0 任务与交付要求 |
| docs/Ontology-Model.md | 产品行为、任务状态、反馈、技术选型与验收 |
| docs/Ontology-Sources.md | 文件导入、解析与历史依据 |
| contracts/Ontology-Sources.openapi.yaml | 全部 26 个正式操作，OpenAPI 3.1。文件名沿用历史链接，接口前缀仍为 /api/v1 |
| database/Ontology-Sources.sql | PostgreSQL 15+ 空库建表，七张表 |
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

## P4 本地启动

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
./mvnw spring-boot:run -Dspring-boot.run.profiles=p4
```

可通过 P1_NAMESPACE_PREFIX 指定绝对 IRI 前缀，默认 https://example.org/ontology/ 。后端只监听本机，不自动修改表结构。另开终端启动前端。

```sh
cd frontend
npm ci
npm test
npm run build
npm run dev
```

打开 http://localhost:5173/ontologies ，新建本体后导入资料，在预览中选择版本，再点「保存工作区」。替换只追加新版本，原选材保持不变。归档资料会隐藏全部版本并移除已保存的相关选择。归档本体后无法通过界面恢复。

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

验收结果见 [P0](docs/P0.md)、[P1](docs/P1.md)、[P2](docs/P2.md)、[P3](docs/P3.md) 和 [P4](docs/P4.md)。

## 代码导航

前端在 `frontend/` 运行 npm 命令，后端在 `backend/` 运行 Maven Wrapper。启动方式和接口路径保持不变。

| 要修改的功能 | 前端（frontend/src） | 后端（backend/src/main/java/demo） |
|---|---|---|
| 入口、主题、全局配置 | app/main.tsx | Application.java |
| 本体目录和工作区 | pages/studio | Ontologies.java、Store.java |
| 资料导入、批量解析 | features/materials | Sources.java、MarkdownJobs.java、sources/parser |
| 澄清、生成、轮询和重试 | features/runs | Runs.java、RunWorker.java、Inputs.java |
| 版本、比较和反馈 | features/review | Versions.java、Diffs.java、Feedback.java |
| 图谱与模型类型 | features/graph、domain/model.ts | Validation.java、Rules.java、Codec.java |
| 演示页 | features/demo | DemoController.java、FakeGenerator.java |

页面负责组合功能。各功能的组件、状态逻辑、专属样式和测试放在一起。跨功能数据类型放在 `domain/`，通用请求、请求状态组件和共用样式分别放在 `shared/api`、`shared/ui`、`shared/styles`。正式页面与演示页都依赖图谱模块。图谱模块不引用页面。

后端按 Maven 约定在 `src/test/java` 下镜像生产包名。Markdown 和 SQL 解析入口为 `demo.sources.parser` 下的两个静态 parse 方法，解析器无需数据库或 Spring 上下文。

## 前端样式

React 19 和 Ant Design 6 的主题统一在 `frontend/src/app/main.tsx` 的 ConfigProvider 配置。组件优先使用 antd 的语义化 `classNames` 和 `styles`，业务样式放在同目录的 `*.module.css` 中，通过 `clsx` 组合类名。Vite 直接支持 CSS Modules，无需额外插件。

`global.css` 只处理页面基线。工作台共享布局使用 `Studio.module.css`，版本比较和演示页各自使用独立模块。原生 CSS 变量可复用主题色，例如 `var(--ant-color-primary, #087b73)`。需要覆盖 antd 内部类时，在局部类下使用 `:global(...)`。滚动定位使用稳定的 data 属性，避免依赖打包后的类名。
