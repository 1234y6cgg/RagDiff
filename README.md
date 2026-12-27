# RagDiff · RAG 回归评测平台

[![RagDiff CI](https://github.com/1234y6cgg/RagDiff/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/1234y6cgg/RagDiff/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/1234y6cgg/RagDiff)](https://github.com/1234y6cgg/RagDiff/releases/latest)
[![License MIT](https://img.shields.io/badge/license-MIT-19705c)](LICENSE)

**改了检索策略，哪些问题反而答错了？**

用同一套问题并发评测两版 RAG，比较检索、答案、引用和耗时。点击退化样本，沿 Trace 追踪丢失的证据，再用质量门禁拦截回归。内置 18 道模拟题，无需模型密钥即可运行。

**[v1.1.0 正式版](https://github.com/1234y6cgg/RagDiff/releases/tag/v1.1.0)** · Java 17 · Spring Boot 3 · MySQL 8.4 · Redis 7 · JWT / RBAC · OpenAPI

[English](docs/README.en.md) · [团队部署与 API](docs/team.md) · [单人快速运行](#快速运行) · [压测报告](docs/performance.md) · [版本说明](CHANGELOG.md)

## v1.1.0 更新 · RAG 实验室

**两套方案都找到了备份手册，为什么一个回答 7 天，另一个回答 30 天？** 打开实验室的第一道示例题，展开两边的引用片段。固定分块切断了专业版条款，摘答选中了基础版的期限。

| 这次可以做什么 | 如何体验 |
| --- | --- |
| 直接用自己的文档试问 | 在数据集导入 PDF、DOCX、Markdown 或 TXT，点击「实验室试问」 |
| 并排比较两套检索方案 | 调整分块、重叠和 Top K，切换 BM25、TF-IDF 或混合检索，查看原文位置与评分 |
| 区分文档命中和证据完整性 | 在已发布题集运行配对评测。内置示例的两组文档召回率均为 100%，完整原文覆盖分别为 5/6 和 6/6 |
| 复用实验参数 | 连接 MySQL 后在实验历史点击「复用参数」，也可以下载完整快照 |

**直接运行**　下载 [可执行 JAR](https://github.com/1234y6cgg/RagDiff/releases/download/v1.1.0/ragdiff-1.1.0.jar)，使用 Java 17 运行 `java -jar ragdiff-1.1.0.jar`，打开 [RAG 实验室](http://127.0.0.1:8080/lab.html)。默认示例在本机运行，无需密钥。

[源码包](https://github.com/1234y6cgg/RagDiff/releases/download/v1.1.0/ragdiff-1.1.0-source.zip) · [SHA-256 校验文件](https://github.com/1234y6cgg/RagDiff/releases/download/v1.1.0/SHA256SUMS-1.1.0.txt) · [实验室指南与模型配置](docs/lab.md) · [完整更新记录](CHANGELOG.md)

![RAG 实验室对比两套方案的分块参数、回答与引用片段](docs/lab.png)

## 评估看板

![评估看板](docs/dashboard.png)

**看一次回归**　示例中回答 F1 从 63.2% 升到 90.0%，仍有 3 道题退化。点击「3 退化」可筛出 Q02、Q07 和 Q09，逐题核对答案与文档排名。

![实机演示，从筛选退化样本、运行批次到链路诊断和门禁拦截](docs/demo.gif)

<details>
<summary>查看手机布局</summary>

<img src="docs/mobile.png" alt="手机端评估看板" width="320">

</details>

## 跑一次回归

使用上方 JAR 启动后，打开[本机评测台](http://127.0.0.1:8080/)。如需从源码构建或部署团队版，请先解压源码包，在项目根目录执行下列命令。

| 目标 | 运行方式 | 打开 |
| --- | --- | --- |
| 本机体验，无需数据库或模型密钥 | `sh mvnw package` 后运行 `java -jar target/ragdiff.jar`，Windows 用 `.\mvnw.cmd package` 构建 | [评测台](http://127.0.0.1:8080/) |
| 团队协作，启用登录、持久化和队列 | 准备 JDK 17 和 Docker Compose v2，Windows 运行 `.\release.ps1`，Linux 或 macOS 运行 `sh release.sh` | [登录](http://127.0.0.1:18090/account.html) · [Swagger UI](http://127.0.0.1:18090/swagger-ui/index.html) |

团队版首次运行会生成 `.env.release`。用 `admin` 和文件中的 `RAGDIFF_ADMIN_PASSWORD` 登录，随后修改密码。两种方式默认只开放本机端口。下文历史功能示例使用单人端口，团队登录后可在 18090 打开相同路径。

1. 打开「批量评测」，用内置模拟接口跑 18 道题，无需连接外部服务。
2. 在「链路诊断」检查 Q02，观察 KB-03 如何在重排后离开 Top 3，再对照两版回答和证据。
3. 打开「质量监控」，查看门禁判定。接入自己的数据时，用同一份[门禁策略](examples/regression-policy.json)控制 CI。

## 系统架构

![浏览器与 CLI、鉴权、项目隔离、评测内核、异步任务及存储](docs/architecture.svg)

工作空间组织项目，每个项目独立授权。HTTP 请求校验令牌与成员角色，后台任务按保存的项目编号恢复执行上下文。MySQL 保存实验、任务进度和成员关系，Redis 分发工作。CLI 可独立运行。

## 功能指南

[快速运行](#快速运行) · [链路诊断与模型报告](docs/insights.md) · [质量监控与 CI/CD](docs/monitor.md) · [数据集与出题](docs/datasets.md) · [多模型与费用](docs/panel.md) · [队列与断点恢复](docs/queue.md) · [MySQL 与实验历史](docs/history.md) · [批量评测](docs/batch.md) · [大模型裁判](docs/judge.md) · [评分口径](docs/metrics.md)

<details>
<summary>展开各版本的操作示例与截图</summary>

## v0.9 从一条错误回答追到丢失的文档

![链路诊断与文档流转](docs/insights.png)

打开[链路诊断](http://127.0.0.1:8080/insights.html)，查看 18 道模拟题的回放。Q02 问的是更换手机号需要哪些验证。候选只答出登录密码，粗召回列表里有 KB-03，重排后它没进 Top 3。可以直接切换基线，对照两版的阶段时长、证据流转和答案。

- **Trace 追踪**　关联 HTTP 尝试、重试和各模型裁判调用，支持接收改写、向量编码、召回、重排、上下文组装、生成和后处理阶段。服务未上报的内部时长留空。
- **失败归因与聚类**　根据阶段文档、接口错误、逐题分数和裁判断言查找复核线索。演示中 5 道待复核题分为 4 簇，Q02 与 Q09 都在重排后丢失相关文档。
- **质量报告**　默认离线生成诊断和建议。可单独配置分析模型，按需发送汇总统计，返回对应问题簇的优化方案与验证方法。支持 MySQL 保存、JSON 和文本导出。

```bash
java -jar target/ragdiff.jar batch-demo target/trace-batch.json
java -jar target/ragdiff.jar insights target/trace-batch.json target/insights.json
```

[Trace 接入协议与模型配置](docs/insights.md) · [模拟批次诊断 JSON](docs/insights-example.json) · [归因实现](src/main/java/dev/ragdiff/Diagnosis.java) · [测试用例](src/test/java/dev/ragdiff/InsightTest.java)

## v0.8 自动化回归与质量监控

![RagDiff 本机模拟回归与质量门禁](docs/monitor.png)

打开[质量监控](http://127.0.0.1:8080/monitor.html)，点击「试跑示例」。18 道本机模拟题的候选召回率约为 89.29%，严格门禁会拦截这次运行。普通 JAR 即可体验，无需外部接口。

- 用 `.\start-queue.ps1` 启动持久化队列。固定已发布的题集版本和难度，先手动验证，再启用间隔调度。
- 13 项指标可配置绝对门槛和允许退化量。候选同时对比同批基线与上次通过的结果，异常和拦截不覆盖参考批次。
- 可选 Webhook 支持签名、失败重试和恢复通知。GitHub Actions 在推送和 PR 中检查离线示例，另提供受保护的真实接口回归工作流。
- CI 使用与监控页面相同的判定逻辑。以下命令在构建后执行，第二条命令返回非零时应阻止部署。

```bash
java -jar target/ragdiff.jar batch-demo target/batch.json
java -jar target/ragdiff.jar gate examples/regression-policy.json target/batch.json target/decision.json
```

[调度、告警与发布集成](docs/monitor.md) · [门禁策略](examples/regression-policy.json) · [判定示例](docs/decision.json) · [集成测试](src/test/java/dev/ragdiff/MonitorTest.java)

## v0.7 从文档到可复用的回归题集

![RagDiff 数据集管理与难度分布](docs/datasets.png)

启动后进入[评测数据集](http://127.0.0.1:8080/datasets.html)，点击「载入演示数据」。本机规则会从[模拟客服手册](src/main/resources/dataset-demo.md)生成 12 道题。选择一道困难题，核对高亮原文、修订答案并通过审核。发布 v1 后可以下载标准题集，或直接带入批量评测。

- 导入 TXT、Markdown、DOCX、文本型 PDF 或粘贴正文。默认离线生成，也可以单独配置出题模型。
- 支持参考答案、应拒答题、分类、证据和审核备注。只发布已通过的题目，可对比相邻版本或从旧版恢复草稿。
- 可按简单、中等、困难分别评测，也可运行完整题集，在看板按难度比较检索与回答指标。
- 不连接数据库时可在内存中体验。希望重启后保留草稿和版本，请用 MySQL 模式启动。

[导入、出题与版本 API](docs/datasets.md) · [审核页面](docs/annotation.png) · [生成逻辑](src/main/java/dev/ragdiff/QuestionGenerator.java) · [测试](src/test/java/dev/ragdiff/DatasetTest.java)

## v0.6 多模型裁判与评测费用

![RagDiff 多模型裁判、Token 用量与费用示例](docs/costs.png)

一个裁判发现回答里有未经证实的承诺，另一个只检查了正确的部分。怎么找到这些分歧？要为交叉评审多花多少钱？

启动后打开[三模型裁判演示](http://127.0.0.1:8080/#judge)，点击 **J02 · 候选**，对照三份断言和证据。再打开[费用示例](http://127.0.0.1:8080/costs.html#demo)，查看每个模型的用量、费用占比和判定一致性。示例中的模型、判定、价格和用量均为模拟数据，无需密钥。

- 通过[配置文件](examples/judges.json)接入 1–4 个模型。首位负责原有语义门槛，其他模型独立复核。任一模型出错会触发错误检查。
- 按同一道题、同一侧回答配对，计算忠实度与相关性平均绝对差、幻觉判断一致率和 Cohen’s κ。分歧可直接追溯到证据。
- 按裁判返回的输入和输出 Token 估算美元费用，单独标记缺失的用量或单价。MySQL 模式支持历史汇总，队列补跑按模型复用成功记录。

[接入指南与指标定义](docs/panel.md) · [评分分歧截图](docs/panel.png) · [统计代码](src/main/java/dev/ragdiff/Panel.java) · [验证用例](src/test/java/dev/ragdiff/PanelTest.java)

## v0.5 异步任务队列与失败补跑

![RagDiff 批次列表与补跑结果，使用本机模拟服务](docs/queue.png)

一次评测要调两版 RAG，有时还要分别调用裁判。如果只失败了一次，怎样避免重新请求所有接口？RagDiff 把每道题、每一侧的调用和评审分开保存。Redis 按提交顺序调度，MySQL 负责恢复进度和保存报告。

```powershell
# Windows · JDK 17 · Docker Desktop
.\mvnw.cmd clean verify
.\start-queue.ps1
```

进入[批量评测](http://127.0.0.1:8080/batch.html)，把并发调到 1，点击「加入队列」。试着取消正在运行的演示，再点「补跑失败和未完成项」。补跑会复用已成功的请求，实际复用数量取决于取消时的进度。

- 服务重启后，过期任务会从最后一次写入的步骤继续。手动补跑会生成新 ID，保留原始记录。仅质量分数不达标时不会补跑。
- 提交接口支持 `Idempotency-Key`。停机时已发出但尚未落库的请求仍可能重发，收费接口需留意这一点。
- 队列是可选功能。无需 Docker 也可[直接运行](#快速运行)离线看板、本机演示与 CLI。

[运行配置和 API](docs/queue.md) · [混合故障测试](src/test/java/dev/ragdiff/QueueTest.java) · [进程中断恢复测试](scripts/recovery-smoke.cjs)

## v0.4 实验历史与跨版本对比

![RagDiff 实验历史与趋势，使用六次模拟评测](docs/history.png)

构建后，Windows 用户可以运行 `.\start-history.ps1` 启动独立的 MySQL 8.4 容器和评测应用。打开[实验历史](http://127.0.0.1:8080/history.html)，点击「生成模拟实验」，依次勾选方案 1 和方案 6。点击「对比实验」可查看指标变化与退化题，再点问题展开两次回答、检索排名和引用。

- 连接 MySQL 后，Web 批次、真实裁判和 CLI 自动保存。网页离线评测可手动保存。未配置数据库仍可直接运行原有功能。
- 支持分页、关键词搜索、来源与状态筛选、改名、备注、归档恢复和 JSON 下载。打开历史快照不会重新请求模型。
- 趋势展示同题集、同 K、同来源组和同计分样本的结果。口径不一致时只展示原值和原因，防止因样本发生变化而误判进步。

[配置、数据生命周期与 API](docs/history.md) · [跨实验逐题对比截图](docs/comparison.png) · [建表 SQL](src/main/resources/history.sql)

## v0.3 从题集到回归报告

![RagDiff 批量评测，展示双接口调用进度、通过状态和逐题耗时](docs/batch.png)

启动后进入[批量评测](http://127.0.0.1:8080/batch.html)，点击「开始评测」。内置演示通过临时的本机 HTTP 服务回放两版回答，完成 18 题、36 次调用。切换并发数可观察调度耗时变化。模拟答案不能用于判断真实系统性能。

```bash
# 只需要 JDK 17，无须启动网页服务
java -jar target/ragdiff.jar batch-demo target/batch.json
```

接入业务时，配置两个 POST 地址，提供[只有问题和标注的题集](examples/suite.json)。也可运行 Windows 脚本 `.\start-batch.ps1`，按提示输入地址与密钥。启用自动裁判时使用 `.\start-batch.ps1 -WithJudge`。

- 两版接口共享 1–16 个并发名额，支持超时、可选重试、进度查询与取消。
- 只比较完整配对。即使已完成的题目全部达标，任何一侧请求失败都会让整批未通过。
- 报告包含调用明细、配对记录与评分。可在原有看板查看单题，也能通过命令行自动执行。

[接口契约与命令行](docs/batch.md) · [批次报告示例](docs/batch-report.json) · [GitHub Actions](.github/workflows/ci.yml)

## v0.2 大模型裁判

![人工样例的裁判界面](docs/judge.png)

启动后打开 [裁判演示](http://127.0.0.1:8080/#judge)，点选 **02**。文档说文件会保留 30 天，回答又承诺到期后免费恢复。两项断言中一项有依据，另一项缺少证据。忠实度为 50%，这条回答会进入疑似幻觉列表。

演示使用人工编写的 6 组问答与判定，完全离线。要评审自己的数据，请参阅[模型接入、评分规则与隐私说明](docs/judge.md)。Windows 用户构建后可执行 `.\start-judge.ps1` 交互配置服务。启用在线裁判后，提交或恢复相应任务时会向裁判服务发送问题、回答和证据。

[带原文的输入](examples/judge-demo.json) · [人工样例报告](docs/judge-report.json) · [逐断言复核截图](docs/claims.png)

</details>

## 用一分钟看懂一次回归

示例是 18 条手工构造的客服问答，包含 14 条可回答问题和 4 条应拒答问题。BM25 和 Hybrid + Rerank 是模拟版本名。这些数字只演示如何阅读报告，不代表两种算法的真实性能。

| 指标 | 基线 | 候选 | 变化 |
| --- | ---: | ---: | ---: |
| Recall@3 | 67.9% | 89.3% | +21.4 个百分点 |
| 回答 F1 | 63.2% | 90.0% | +26.8 个百分点 |
| 无答案拒答率 | 50.0% | 75.0% | +25.0 个百分点 |
| P95 延迟 | 1260 ms | 1420 ms | +160 ms |

四项门槛都通过了，但仍有三道题的回答 F1 下降。打开看板后，试试下面几步。

1. 在「逐题变化」点击 **09**。相关文档 KB-12 从第 1 位跌到第 4 位，掉出了 Top 3。候选回答写成了 10 GB，参考答案是 100 GB。两者共享 GB，F1 仍有 50%。「数字不一致」会提示人工检查。
2. 将 Top K 调到 **4** 重算。Q09 的检索召回恢复，但记录中的错误答案保持不变。要验证增加上下文能否修正回答，需要重新运行生成流程。
3. 将指标切到「无答案拒答率」，点击 **18**。没有周年庆折扣资料时，候选版本仍然承诺八折。
4. 将 Top K 改成 **1**，点击「质量门槛」查看失败的规则。

<details>
<summary>展开 Q09 的单题对照</summary>

![Q09 对照，展示文档排名、引用、数字复核提示与单题得分](docs/detail.png)

</details>

## 快速运行

准备 JDK 17。仓库附带 Maven Wrapper，首次构建需访问 Maven 仓库。Windows PowerShell 在项目根目录运行以下命令。

```powershell
.\mvnw.cmd clean verify
java -jar target/ragdiff.jar
```

macOS 或 Linux 使用以下命令。

```bash
sh mvnw clean verify
java -jar target/ragdiff.jar
```

打开 [http://127.0.0.1:8080](http://127.0.0.1:8080)。端口被占用时可在启动命令末尾加 `--server.port=8090`。按 Ctrl+C 停止。使用 IntelliJ IDEA 时，打开 `pom.xml` 导入 Maven 项目，选 JDK 17 后运行 `RagDiff.main`。

## 接入自己的数据

若要直接调用服务，使用[批量评测流程](docs/batch.md)。以下步骤适用于已经收集好两版运行记录的情况。

1. 固定一批评测问题、参考答案和相关文档 ID，让基线版与候选版分别作答。尽量固定语料快照与计时条件。
2. 按问题 ID 对齐两版记录，复制 [最小输入](examples/minimal.json) 或 [完整示例](examples/demo.json) 的结构，保存为 UTF-8 JSON。离线评估只读取记录。
3. 点击「导入 JSON」。用分类、变化状态或候选版本的复核提示筛选样本。筛选只影响明细表。点击「导出报告」可下载完整分数、提示与门槛结果。原始问题和答案保留在输入文件中。

| 层级 | 字段 | 约定 |
| --- | --- | --- |
| 实验 | `name`, `baseline`, `candidate`, `k` | 实验名、两个不同的版本名和截断深度 1–100 |
| 实验 | `cases`, `gate` | 1–2000 条配对记录，质量门槛可选，文件最大 5 MiB |
| 样本 | `id`, `category`, `question` | 唯一编号、分组、问题文本 |
| 样本 | `relevant`, `references` | 相关文档 ID 和可接受答案列表。应拒答时两者都填空数组 |
| 样本 | `baseline`, `candidate` | 两个同构的运行对象 |
| 运行 | `retrieved`, `citations` | 按排名排列的检索 ID 和实际引用 ID，分别去重，每组最多 100 项 |
| 运行 | `answer`, `abstained`, `latencyMs` | 回答文本、是否明确拒答、非负整数毫秒耗时。仅拒答允许空回答 |

文档 ID 用字符串，大小写敏感。若新版改了切块策略，先把两版 chunk ID 映射到同一套标注 ID，按首次出现的排名去重。否则召回率可能只反映 ID 变化。

默认只监听本机。未配置 MySQL 时，网页在本机 Java 服务中计算，重启后不保留内存数据。启用 MySQL 后会保存题集、批次和历史快照。请勿公开部署未加访问控制的本地服务。真实评测集可放到 Git 已忽略的 `data/` 目录，提交前检查文件和截图是否包含客户数据。

## 命令行和 CI

```bash
java -jar target/ragdiff.jar eval examples/demo.json target/report.json
java -jar target/ragdiff.jar eval examples/minimal.json target/failure.json
```

第一条命令应通过。第二条使用故意退化的单题样本，应返回 2。输出目录须已存在，程序拒绝覆盖已有文件。重复运行请换文件名或重新执行 `clean verify`。

| 退出码 | 含义 |
| ---: | --- |
| 0 | 评估成功，已配置的检查全部通过，或没有配置门槛 |
| 1 | 参数、输入、校验、文件读写错误或 gate 判定为 ERROR |
| 2 | 评估成功，至少一条门槛未通过，报告仍会写入 |
| 3 | 裁判服务或输出校验失败，保留错误和已完成的结果 |
| 4 | 批量评测中至少一条 RAG 请求失败或被跳过，保留完整配对与失败明细 |
| 5 | 已生成本地报告，但写入已配置的 MySQL 历史库失败 |

```json
"gate": {
  "minRecall": 0.8,
  "minAnswerF1": 0.7,
  "maxAnswerDrop": 0.02,
  "maxP95Ms": 1500
}
```

以上是输入对象中的可选字段片段。每条规则可单独设置，等于门槛时通过。`maxAnswerDrop` 为 F1 绝对降幅，0.02 表示最多下降 2 个百分点。[GitHub Actions](.github/workflows/ci.yml) 会构建项目、跑测试、检查演示数据并留存报告。接入业务时，可在受信任的流水线中运行 `batch` 或 `batch-judge`，按退出码决定是否放行。

## HTTP API

团队版请先按[鉴权示例](docs/team.md)获取 JWT 和项目编号。单人版启动后，将同一份 JSON 发送给评估接口。Windows PowerShell 可使用 `curl.exe`。

```bash
curl -sS -H "Content-Type: application/json" --data-binary @examples/demo.json http://127.0.0.1:8080/api/evaluate
```

评估完成返回 HTTP 200。调用方读取 `passed` 和 `checks` 判断门槛。输入不合法时返回 HTTP 400 和 `error`。汇总指标在 `metrics`，逐题结果在 `rows`，可以按 ID 关联原始记录。

## 代码导览

- [AccessWeb](src/main/java/dev/ragdiff/AccessWeb.java) 校验请求和角色，[Accounts](src/main/java/dev/ragdiff/Accounts.java) 管理身份与成员，[ProjectScope](src/main/java/dev/ragdiff/ProjectScope.java) 绑定请求或后台任务所属项目。
- [Experiment](src/main/java/dev/ragdiff/Experiment.java) 定义输入、标注约束与门槛。
- [Scoring](src/main/java/dev/ragdiff/Scoring.java) 实现单题评分、分词与复核提示。
- [Evaluator](src/main/java/dev/ragdiff/Evaluator.java) 做配对汇总、Bootstrap 区间和门槛判断。
- [Web API](src/main/java/dev/ragdiff/EvaluationController.java) 和 [CLI](src/main/java/dev/ragdiff/RagDiff.java) 共享同一个评估器。[前端](src/main/resources/static) 用原生 JavaScript，不依赖 CDN。
- [测试](src/test/java/dev/ragdiff) 覆盖手算排序、拒答分母、重复 ID、边界条件、API 与 CLI 一致性。

## 使用边界

F1 衡量词面重合，引用指标核对文档 ID。裁判给出基于已提供证据的判断，可能漏掉断言或误读证据。对于关键结论，请直接核对原文。详见[基础评分口径](docs/metrics.md)和[裁判限制](docs/judge.md)。

## 许可证

RagDiff 原创代码和文档使用 [MIT 许可证](LICENSE)。第三方组件、构建工具和容器镜像各自保留上游许可，详见[第三方说明](THIRD_PARTY.md)。
