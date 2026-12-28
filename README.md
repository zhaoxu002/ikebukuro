# Ontology Model / v2.0

[ModelDraft v2 使用与验收](docs/ModelDraft-v2.md) 包含规则、知识覆盖、样例校验与 SHACL 导出说明。

已完成 [P4 本地验收](docs/P4.md)，支持查看每版用量和下载复核记录。线上模型与业务准确性尚未验证。构建时系统会自动复核原文和候选本体。支持在 PostgreSQL 保存工作区、资料版本、问答和候选模型，回查证据、采用历史版本和下载 TTL。首次构建需联网下载依赖。

## 构建和自动复核

选好资料并保存工作区，在「澄清与生成」点击「生成初稿」。系统先核对资料，生成概念、属性和关系，再补充规则。随后独立审查业务语义，针对发现的问题修复并复查。生成的版本供审阅，不会自动采用。

已有采用版本时，保存新增或更新的资料后点击「更新本体」。系统会保留原模型和历史依据，自动选择所需上下文。旧资料无需重复勾选。遇到关键歧义时，保存回答后再次点击「更新本体」。仅调整已有模型时可在版本中提交修订意见。详见 [增量构建范围与验收](docs/P5.md)。

确认提交后，模型服务可能多次接收选定资料、回答、候选内容和复核问题。每次构建最多调用 15 次，最多修复 5 轮，连续两轮没有改善就停止。点击「停止后续调用」可终止任务，不保存半成品，当前请求仍可能计费。用量以模型服务返回为准。

在版本页查看仍需核对的业务问题。展开「自动复核记录」可查看用量、修复内容和停止原因。「知识覆盖」列出各类覆盖情况。关联校验会核对章节依据、目标种类和部分条件。冲突与部分覆盖仍需核实业务含义。详见 [复核协议](docs/ModelDraft-v2.md)。

## 导入外部 TTL

保存工作区后，在「建模设置」点击「导入外部 TTL」，选择文件或粘贴原文。预览并创建候选版本，采用后即可用新资料更新。详见 [导入范围、数据保留与验收](docs/P6.md)。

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
4. 在「目标与资料」保存工作区，进入「澄清与生成」，点击「生成初稿」或「更新本体」。在弹窗中确认预算后会把目标、解析后的选材和适用的已答内容发送给模型服务。请只使用获准外发的材料。生成结果默认是候选，确认采用前可以先查看证据。
5. 在「审阅与采用」打开一个版本，默认进入「模型可视化」。全景图可切换环形、网格和力导向布局。选中概念、属性或连线后点「提意见」，也可以对整体模型留言。保存草稿后切换到「继续改进」，勾选本轮要提交的意见，点击「提交意见并修订」。确认后，后端还会向模型服务发送起点模型及所选意见的对象和正文。未选草稿留在原版本。
6. 在「版本比较」中对照原意见查看本轮变化，或切换比较起点。新版本不会自动采用。要回退，打开历史版本并重新确认采用即可，后续版本仍保留。
7. 在「版本历史」选择要复核的版本，分别下载 TTL 与复核记录。后者包含意见原文，分享前请检查。可用 [sources.sql](tests/samples/sources.sql) 和 [guide.md](tests/samples/guide.md) 试跑资料管理场景，两个文件都通过工作台导入，勿执行样本 SQL。

默认使用 https://api.deepseek.com 的 deepseek-flash。可在后端覆盖 DEEPSEEK_MODEL 和 DEEPSEEK_BASE_URL，地址不含 /chat/completions。除本地回环测试外仅支持 HTTPS。没有密钥仍可管理资料并估算预算，提交任务返回 MODEL_NOT_CONFIGURED。预算按字节保守估算，实际用量以供应商为准。

### 设置模型预算

默认上下文为 131072 tokens。智能解析和建模的单次输出上限默认为 32768，澄清最多 4096。设置 `backend/.env` 后重启后端。已有环境变量优先。只有供应商和网关均支持时才设置 `DEEPSEEK_OUTPUT_LIMIT=100000`，同时按实际部署填写 `DEEPSEEK_CONTEXT_LIMIT` 和 `DEEPSEEK_TIMEOUT_SECONDS`（默认 600 秒）。服务端不会探测供应商上限。

预留 100000 时，默认上下文还剩 31072，含输入和安全余量。请求变大时程序会减少预留，至少保留 8192（配置更低时取配置值），仍超限就停止。长输出可能超时、截断或额外计费。智能解析会拆批，后续建模仍需容纳所选资料和候选模型。

### 排查生成任务

在后端控制台搜索 `LLM run=任务编号`。自动复核默认记录以下诊断，无需打开调试开关。

- `start`、`returned` 标明调用序号、阶段、请求字节数、耗时、结束原因、响应字符数、供应商返回的用量和累计 Token 数。请求字节数不等于 Token 数。
- `inspect` 显示本批章节数、可核实摘录数、缺失编号和实际改动数。即使 changes 为空，仍须通过 checked 核对原文摘录。
- `normalizedEvidence` 显示自动转换和去重的条数，前 20 项附路径及前后编号。骨架预检的前 30 处错误会显示路径和错误码，未知证据附原始短编号，非编号格式的值会被遮盖。需要详细核对时，在任务或版本中展开「自动复核记录」查看全部错误。
- `CORE_FIX` 表示只请求修复错误字段。`errorsBefore`、`errorsAfter` 和 `accepted` 说明是否采用本轮结果。`candidate`、`auditIssues` 和 `complete` 分别给出覆盖情况、语义问题和停止原因。

仅在使用测试数据时，可在 `backend/.env` 写入 `IKEBUKURO_LLM_DEBUG=true` 后重启后端。旧版单次调用可在同一编号下对照 expectedIds 与 coverage。旧版调试日志还会打印模型最终回复片段，包括未能解析的回复。单条分别截取前 4096、8192、16384 个字符，换行使用 JSON 转义。不会主动打印请求、鉴权头或推理字段，但模型回复可能包含资料原文。调试结束后删除该设置或改为 false 并重启，妥善清理调试日志。


## 批量导入 Markdown 与后台解析

1. 在「目标与资料」点「批量导入与后台解析」，一次选择多个 .md 或 .markdown 文件。文件逐份静态保存，请等待导入进度完成。此时尚未调用模型，可以关闭弹窗，稍后再启动。
2. 勾选要处理的最新版本，每次最多 100 份。新导入的可用文件会在额度内自动勾选。检查列表并确认资料允许外发后点「启动智能解析」。
3. 关闭页面后后端仍逐份处理。资料列表显示排队、解析中、完成或失败，可单独重试。期间可以继续导入，建模任务需等待本体的解析队列完成。
4. 点「查看解析结果」核对摘录，选入新版并保存工作区。未手动切换的工作区继续使用原有版本。

## 单份 Markdown 解析方式

在「目标与资料」导入或替换 Markdown 时，默认使用静态解析。选择「智能解析（LLM）」后，后端将过滤后的章节发送给配置的 DeepSeek 服务，消耗模型额度。仅上传允许外发的资料。智能解析保留原文，并展示知识点与原文摘录，使用前请核对。超出上下文时请拆分文档或改用静态解析。

每份最多 32 批，每批至多重试一次，按实际请求计费，另计于建模预算。长文档建议用后台解析。部分批次或知识点失败时，仍可能得到部分解析版本。在「原文核对」中筛选未处理、部分提取、定位歧义，点击即可定位原句或表格行。摘录匹配无法证明语义完整。选用部分解析版本需要明确确认。旧版本原样保留，无需迁移数据库。

在「查看原文与版本」选择历史版本，点「重新解析」可切换方式并新增版本。要用于后续建模，请选入新版本并保存工作区。

## 离线评测

`python tests/extraction_eval.py` 自检评分器。[合成集](fixtures/extraction.json) 有 20 个短案例和 24 条参考事实。将每个案例作为独立资料，按案例 ID 汇总知识点数组到 JSON 文件，再执行 `python tests/extraction_eval.py predictions.json`。评分按标注字段逐一精确匹配，每条预测只用一次，同时要求摘录存在于原文。缺失案例按零召回处理。等义改写也可能失分，需另做业务抽查。评分器不会联网或提交资料。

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
