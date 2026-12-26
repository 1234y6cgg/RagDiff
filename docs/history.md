# MySQL 与实验历史 · v0.4

[项目首页](../README.md) · [表结构](../src/main/resources/history.sql) · [历史库实现](../src/main/java/dev/ragdiff/HistoryStore.java) · [对比规则](../src/main/java/dev/ragdiff/HistoryAnalysis.java)

## 在 Windows 上启动

需要 JDK 17 和运行中的 Docker Desktop。在项目根目录打开 PowerShell，执行以下命令。

```powershell
.\mvnw.cmd clean verify
.\start-history.ps1
```

脚本首次启动时在项目根目录生成 Git 忽略的 `.env`，创建名为 `ragdiff` 的独立 Compose 项目，使用 MySQL 8.4 和持久卷 `ragdiff_history`。MySQL 仅绑定 127.0.0.1 的 13316 端口，Java 默认监听 8080。应用端口被占用时可运行 `.\start-history.ps1 -Port 8083`。

打开 [实验历史](http://127.0.0.1:8080/history.html)。在空库中点击「生成模拟实验」，可将内置 18 道客服题的六组回答保存为实际实验。每组从不同位置切换基线与候选回答，所有指标均由评估器现场计算。样例明确标为模拟实验，不调用外部服务。重复点击会再新增六条。

**想同时使用真实 RAG 和裁判**，可在同一 PowerShell 窗口运行以下命令。

```powershell
.\init-mysql.ps1
. .\mysql-env.ps1
.\start-batch.ps1 -WithJudge
```

此时使用 [8082 批量页](http://127.0.0.1:8082/batch.html) 和 [8082 历史页](http://127.0.0.1:8082/history.html)。多个进程可以连接同一数据库。每个进程的并发控制独立，正在运行的任务不会自动迁移。

**命令行写库**，在项目根目录执行以下命令。输出路径应是新文件。

```powershell
. .\mysql-env.ps1
java -jar target/ragdiff.jar batch-demo target/recorded-batch.json
```

Java 不自动加载 `.env`。关闭 PowerShell 后，下一次运行 CLI 需再次载入环境变量。仅双击 JAR 或直接运行未配置环境变量的 Java 进程，不会连接 MySQL。

## 接入现有 MySQL

使用独立的 UTF-8 数据库。预先运行[建表脚本](../src/main/resources/history.sql)，或允许应用建表。启动时会执行幂等的 CREATE TABLE IF NOT EXISTS。运行账户需要在对应库中创建、读取、插入和更新数据的权限。

| 环境变量 | 内容 |
| --- | --- |
| RAGDIFF_DB_URL | MySQL JDBC URL，格式如 `jdbc:mysql://db.example.com:3306/ragdiff?sslMode=VERIFY_IDENTITY` |
| RAGDIFF_DB_USER | 应用账号，默认 ragdiff |
| RAGDIFF_DB_PASSWORD | 账号密码，配置 URL 后必填 |

本机脚本的连接参数专用于回环端口。远程数据库应配置证书校验，避免在 URL 中嵌入密码。凭据通过进程环境变量注入，不进入报告。数据库配置缺失时仍能离线评测，若已配置但连接失败，启动会报错。

## 数据何时保存

| 入口 | 启用 MySQL 后的行为 |
| --- | --- |
| 网页基础看板 | 手动点击「保存到历史」。打开看板、导入文件或反复调整 K 不会自动新增实验 |
| Web 批量评测 | 完成后自动保存，包括未达标、部分失败和全部请求失败的批次 |
| Web 在线裁判 | 自动保存。内置人工裁判演示只读，不会自动写库 |
| CLI 的 eval、judge、batch、batch-judge、batch-demo | 先生成本地报告，再保存数据库 |
| 历史页 | 可生成六组模拟实验，可改显示名称或备注、归档与恢复。原始评测记录不会随备注变化 |

未启用队列时，Web 批次写库失败返回 SAVE_FAILED，此时应在最新批次被替换或 30 分钟缓存过期前下载。直接裁判写库失败时仍返回结果，附带 X-History-Error 响应头。CLI 写库失败时保留本地文件并返回 5。默认单批模式不保存中间进度。启用 [Redis 队列](queue.md) 后，任务和检查点分别保存在 rd_job 和 rd_step，异常退出可续跑，主动取消后可手动补跑。

数据库包含原始问题、回答、参考答案及证据。归档只影响可见性，不能清除敏感内容。快照采用 GZIP 压缩，未额外加密。此版本面向本机单用户，不提供账号隔离，请勿直接暴露至公网。

## 读懂趋势与对比

1. 点击记录名称，将其作为趋势分组依据。图表对比同组实验的基线与候选值，可查看最近 10、30 或 100 次。横轴是保存顺序，悬停查看数值，点击数据点可打开该次快照。列表筛选用于找记录，趋势图展示该分组的全部匹配记录，包含未达标实验。
2. 依次勾选方案 1 和方案 6，点「对比实验」。对比的是两次实验中的候选版本。可交换顺序。比例变化以百分点 pp 展示，P95 延迟和疑似幻觉率越低越好。
3. 切换逐题指标，优先查看退化题。点击 Q09 可展开两版回答、检索文档排名和引用。选择延迟时，汇总对比 P95，逐题展示单次耗时。
4. 点击「管理」可编辑、归档或下载完整快照。切到「已归档」后可恢复。历史详情为只读，打开时不会重新发送问题或调用模型。

![两次实验中的同一道题](comparison.png)

### 可比性规则

- 根据题目 ID、问题文本、相关文档集合和参考答案集合计算 SHA-256 题集指纹。忽略题目顺序、标注排列和分类名称。
- 各指标再按来源组、题集指纹、K、实际参与计分的题号集合与评分规则版本分组。语义指标还核对裁判模式、模型名与评分提示词版本。
- 实验来源分为本机 HTTP 演示、人工模拟、实际接口调用、已有运行记录四组。前两组独立，不与后两组混画。
- 发生裁判或接口异常的批次保留供排查，不进入趋势。归档记录也从趋势移除。不同口径只展示共有指标的原值与原因，不输出变化量或逐题比较。
- 历史语义趋势采用两侧都成功计分的配对分数。裁判卡片和语义门槛仍采用各版本全部有效回答。请留意两个分母的差异。
- 系统无法判断知识库快照、模型供应商的内部版本、并发负载等是否一致。建议在备注记录语料日期、部署版本、Prompt 版本和压测参数。

## 存储与 API

HikariCP 连接池最多 5 个连接。单个实验的元数据、各项指标和完整快照在同一个 InnoDB 事务内写入，任一阶段失败会回滚。分页列表读取摘要，趋势查询按指标与分组索引取数，查看详情或逐题对比时再加载快照。

| 路径 | 用途 |
| --- | --- |
| GET /api/history/costs?days=30 | [多模型费用汇总](panel.md)，含近期实验与未完成批次的已记录用量 |
| GET /api/history/config | 是否启用数据库 |
| GET /api/history | 分页与筛选，支持 q、mode、status、archived、page、size。status 可用 passed、failed、error，size 为 1 至 100 |
| GET /api/history/{id} | 实验摘要、口径与备注 |
| GET /api/history/{id}/result | 读取完整快照，含 experiment、report 和 calls |
| PATCH /api/history/{id} | 部分更新 title、note、archived |
| GET /api/history/{id}/trend?metric=answerF1&limit=30 | 查询同口径时间序列，最多 200 条 |
| GET /api/history/compare?from=A&to=B&metric=answerF1 | 比较两次候选版本，返回共有指标与指定指标逐题变化 |
| POST /api/history/examples | 新增六组模拟实验 |
| POST /api/evaluate?save=true | 评测并保存，成功后从 X-Experiment-Id 响应头读取 ID |

## 停止与维护

按 Ctrl+C 停止终端中的 Java 程序，执行 `docker compose stop mysql` 停止数据库。再次运行 `.\start-history.ps1` 会复用之前的卷。请妥善保管 `.env`，已有数据卷的初始密码不会随文件修改自动变化。不要把本地配置、数据卷或业务快照提交到 GitHub。

集成测试要求单独的 `ragdiff_test` 数据库和同名应用账号 ragdiff。设置 `RAGDIFF_TEST_DB_URL` 及 `RAGDIFF_TEST_DB_PASSWORD` 后运行 `.\mvnw.cmd clean verify`。测试会写入模拟实验，请使用独立测试环境。未设置测试 URL 时跳过 MySQL 专用测试。GitHub Actions 配置了临时 MySQL 服务。
