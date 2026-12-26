# 多模型裁判、评分一致性与费用 · v0.6

[项目首页](../README.md) · [裁判输入与评分规则](judge.md) · [配置样例](../examples/judges.json) · [统计实现](../src/main/java/dev/ragdiff/Panel.java) · [集成测试](../src/test/java/dev/ragdiff/QueueTest.java)

## 离线走一遍

在项目根目录用 JDK 17 构建，启动后访问 [三模型示例](http://127.0.0.1:8080/#judge)。不需要密钥或数据库。

```powershell
.\mvnw.cmd clean verify
java -jar target/ragdiff.jar
```

示例使用 6 道客服题、11 条未拒答的回答和 3 个虚构裁判。点击「J02 · 候选」，展开各裁判的详情。Atlas 发现「之后可免费恢复」没有证据，Cedar 只检查了「保留 30 天」。这体现了断言拆分差异对忠实度的影响。分歧按钮可用于定位需要人工复核的回答。

![主裁判评分、两两一致性和可点击的分歧回答](panel.png)

打开[费用示例](http://127.0.0.1:8080/costs.html#demo)。33 次评审、20,346 个 Token 和 0.056871 美元均为模拟数据。演示不会写入历史费用，也不会向外部服务发送数据。

## 配置真实模型

在 Windows PowerShell 中创建自己的配置文件。请使用受信任的配置，逐项检查目标服务。示例价格仅用于演示计算。

```powershell
New-Item -ItemType Directory -Force data | Out-Null
Copy-Item examples/judges.json data/judges.json
# 编辑 data/judges.json 后启动
.\start-panel.ps1
```

脚本会提示输入配置中引用且尚未设置的密钥。打开 [8081 裁判页](http://127.0.0.1:8081/#judge)，可导入带 contexts 的配对记录。点击「运行裁判」并确认后，问题、回答和证据会发送到列表中的每一个服务。使用在线模型可能产生费用。最多 50 道题、每题两版回答、4 个裁判，即最多 400 次裁判调用。拒答跳过。每个模型有独立的连续错误保护机制。

| 字段 | 约定 |
| --- | --- |
| model | 真实模型 ID，同一组内不能重复，首个模型为主裁判 |
| url | 完整的 Chat Completions 兼容 POST URL，使用 HTTPS 或本机 HTTP |
| apiKeyEnv | 密钥环境变量名称，使用 RAGDIFF_*_API_KEY 格式。本机免鉴权时省略此字段 |
| inputPerMillion、outputPerMillion | 输入和输出每百万 Token 的美元单价。两个字段一起设置或一起省略。0 表示明确免费，最多六位小数 |

勿将实际密钥写入 JSON。默认忽略 data/ 和 reports/。也可通过 `-ConfigFile` 指定配置文件，或 `-Port` 选择其他端口。

**批量、CLI 和 MySQL。** 执行 `.\init-mysql.ps1` 并在同一终端运行 `. .\mysql-env.ps1` 后，启动评测进程即可持久化费用。若已经按 [队列说明](queue.md) 启动了两个容器，改用 `. .\queue-env.ps1`。再执行 `.\start-panel.ps1 -WithRag`，根据提示配置两版 RAG 服务，上传题集并勾选裁判。不要同时启动配置不同的队列工作进程。

也可以在 Java 进程环境中设置 `RAGDIFF_JUDGES`，内容是 JSON 数组本身。请预先注入 apiKeyEnv 引用的环境变量。未设置模型列表时，仍兼容原来的 RAGDIFF_JUDGE_URL、RAGDIFF_JUDGE_MODEL、RAGDIFF_JUDGE_API_KEY，此时统计用量，不推测单价。

```powershell
$env:RAGDIFF_JUDGES = Get-Content data/judges.json -Raw -Encoding utf8
java -jar target/ragdiff.jar judge examples/judge-demo.json target/panel.json
# 需要另外配置两版 RAG 服务
java -jar target/ragdiff.jar batch-judge examples/suite.json target/batch-panel.json
```

上述命令各自独立执行，输出路径应为新文件。直接评审按顺序请求各模型，批量评测时所有裁判共享最多 4 个并发名额。队列按模型、题号和回答侧保存检查点。补跑只请求失败或缺失的步骤。配置指纹包含整个模型列表，调整顺序、价格甚至 JSON 空白后，请按新配置重新提交，或恢复原配置再补跑。

## 怎样理解一致性

- 质量门槛、逐题配对指标和历史趋势仍使用主裁判的评分。任何裁判出错都会使 judgeErrors 检查失败。只有裁判出错时退出码为 3，若同时存在 RAG 错误则为 4。
- 每个裁判单独统计两版的有效回答。两两一致性合并基线和候选两侧，匹配同一题、同一侧的回答，仅纳入两个裁判都成功的记录。不同组合的样本数可能不同。
- 忠实度和相关性先归一化到 0–1，再取同一回答两次评分的绝对差，最后取平均。页面用百分比显示，0 表示两位裁判给出的分数完全相同。
- 幻觉判断按回答是否含未获支持或与原文矛盾的断言二分。观察一致率 Po 是相同判断的比例。两位裁判分别标记幻觉的比例为 p、q，随机一致率 Pe = pq + (1−p)(1−q)。Cohen’s κ = (Po−Pe)/(1−Pe)。没有共同样本或 Pe = 1 时 κ 不可定义，显示 —。
- 一条回答有至少两份有效判定且任一评分不同，就计为一条分歧。多个模型可能同时犯同样的错误，一致性不能直接证明事实正确。建议结合样本量和原文复核。

## 用量和费用的边界

费用估算 = (输入 Token × 输入单价 + 输出 Token × 输出单价) / 1,000,000。服务端以 BigDecimal 计算并保留当次价格。只统计裁判服务返回的完整非负整数 usage.prompt_tokens 和 usage.completion_tokens。缺失或无效时标记未测量。没有单价的调用仍计入 Token。可解析的成功 HTTP 响应即使随后评分校验失败，也会保留其用量。拒答和触发错误保护后未发送的请求不计费。

[历史费用页](http://127.0.0.1:8080/costs.html) 需要 MySQL。支持按 7、30、90、365 天查看模型汇总、最近 50 批和导出 JSON。相同模型 ID 跨实验合并，费用使用每次保存的估算值求和。已完成批次按报告入库时间统计，包括归档和失败报告。未完成或取消的队列任务按已提交的检查点时间计入。任务完成后，汇总数据接替检查点，避免双计。子批次复用之前的裁判结果不会再次计费。旧版本无用量数据的快照无法追溯补计。

看板不包含被测 RAG 内部成本、供应商折扣和税费。超时、进程中断或取消时，远端可能已受理尚未保存的调用。实际支出请以账单为准。

## API 与报告

- GET /api/judge/config 返回模型数量、名称和主机。GET /api/judge/demo 返回带有人工判定的示例。
- POST /api/judge 沿用原输入。返回报告中的 judge.analysis.models 提供每个裁判的结果、单价和用量，comparisons 为两两比较。批量报告从 report.judge.analysis 读取。
- rows[].judgment.baseline 和 candidate 保存主裁判判定，others 依配置顺序保存其他裁判的分数、断言、证据和用量。查看历史快照不会再次调用模型。
- GET /api/history/costs?days=30 支持 1–365 天。models 统计整个时段，recent 只列最近 50 批。measured 表示用量完整的次数，priced 表示可计算费用的次数。costUsd 只包含可计算的部分。
