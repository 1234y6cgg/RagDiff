# 自动化回归与质量监控

## 五分钟演示

1. 在项目根目录用 JDK 17 运行 `./mvnw clean verify`（Windows 可用 `.\mvnw.cmd clean verify`）。直接启动 `java -jar target/ragdiff.jar`，进入[质量监控](http://127.0.0.1:8080/monitor.html)，点击「试跑示例」。内置两个本机模拟接口共 18 题，候选召回率约 89.29%，会触发示例的 100% 门槛。预览不写历史，不用模型或外部通知。
2. 要保存计划，请关闭预览实例，在 Docker Desktop 运行时执行 `.\start-queue.ps1`，或按[队列指南](queue.md)配置 MySQL 和 Redis。首次连接时创建 `rd_monitor` 和 `rd_monitor_run` 表。原有历史与题集保留。服务仅适合在本机或有访问控制的可信环境运行。
3. 新建计划，选择「本机演示」。默认策略要求召回率 ≥ 80%、答案 F1 ≥ 70%，每项允许退化 2 个百分点。保存后先点击「立即执行」。要试验拦截，可新建一份计划将召回率下限改成 0.95。点击「启用定时」后首次运行在一个间隔之后。暂停不会取消已提交的批次。
4. 真实项目先[发布评测版本](datasets.md)，在启动服务的同一个终端按[接口协议](batch.md)配置 `RAGDIFF_BASELINE_URL` 和 `RAGDIFF_CANDIDATE_URL` 及可选密钥。选择 LIVE 或 JUDGE、固定版本、难度和 Top K。JUDGE 沿用[裁判配置](panel.md)，门禁使用主裁判的成对分数。每个周期都会重复调用服务，留意费用和配额。

![本地模拟接口触发的退化告警](monitor.png)

截图使用测试库和本机 HTTP 模拟接口。四题中有一题没有召回标注文档，答案文字依然正确。召回率 75% 低于 80% 下限，也低于基线与上次通过结果对应的 98% 放行线。三条失败检查归属于一次告警。

## 调度与故障恢复

- 间隔为 1–10080 分钟，按实际自动提交时间计算下一次。服务每 3 秒扫描到期计划。服务停止时不会评测，重启后对错过的周期合并补跑一次。手动执行通常保留原定时刻，若已经到期则同时消费本次到期机会。运行耗时超过间隔时，上一批完成后最多补一次。
- 新计划默认暂停。计划保存已发布题集的副本和目标配置摘要。题集更新后不会自动跟随最新版本。需更改数据、规则或服务地址时，暂停旧计划并创建新计划。真实接口地址或裁判配置变更会触发原队列的配置校验，防止误发旧任务。
- MySQL 行锁串行化同计划提交。同一事务写入计划游标、运行记录和队列任务。Redis 由已有 worker 从 MySQL 补投。跨进程只会有一个活动批次，其他手动请求返回 409。多实例需要使用相同数据库、Redis、接口和通知配置。任务积压或基础服务不可用会延后检查，建议另行监控服务存活与队列积压。
- 运行记录按全局最近 50 条展示。页面按计划筛选，支持查看每次门禁明细和实验快照。历史实验中的原始题集门槛与监控策略分开保存。发布判断以监控或 CLI 的最终决策为准。队列里的单独补跑不推进监控参考批次。

## 门禁语义

[默认 CI 规则](../examples/regression-policy.json)可直接使用。每个指标写一条规则，至少填写 `limit` 和 `maxRegression` 之一。

```json
{
  "rules": [
    {"metric":"recall","limit":0.85,"maxRegression":0.02},
    {"metric":"p95Ms","limit":1500,"maxRegression":200},
    {"metric":"hallucinationRate","limit":0.05,"maxRegression":0.01}
  ]
}
```

最后一项仅用于 JUDGE。比例均使用 0–1 的数值，0.02 表示 2 个百分点。延迟单位为毫秒。边界相等时通过。

| 指标 | 绝对阈值 | 退化判定 |
| --- | --- | --- |
| recall、precision、mrr、ndcg、citationRecall、citationPrecision、answerF1、exactMatch、abstention | 最低值 | 参考值减候选值超过允许值 |
| faithfulness、relevance | 最低值 | 参考值减候选值超过允许值 |
| p95Ms、hallucinationRate | 最高值 | 候选值减参考值超过允许值 |

- LIMIT 检查候选绝对值。BASELINE 与同批基线比较。PREVIOUS 与同计划上一次通过的候选比较。有退化规则时两种参考都检查，首次只检查同批基线。手动与定时运行共用参考。通过才推进参考，连续小幅下降仍需绝对阈值兜底。
- 历史比较复用[可比性校验](history.md)，检查题目与标注、来源、Top K、指标有效样本 ID 及适用的裁判模型和评分规则。缺少有效样本或历史不可比时拦截。只包含应拒答题的计划应使用 abstention 等可用指标。
- PASS 要求原评测与附加规则全部通过。BLOCK 表示原门槛或附加规则未通过。ERROR 表示执行异常、取消或配对不完整。后两者都不能放行，不推进参考。检查项提供 actual、reference、operator、threshold 和 passed，threshold 为计算后的实际放行线。分数按原始精度判定，页面显示时四舍五入。

## Webhook

在启动服务前通过环境变量设置 `RAGDIFF_WEBHOOK_URL`，建议同时配置 `RAGDIFF_WEBHOOK_SECRET`。请用密钥管理工具注入，勿提交到 Git。地址只由服务端读取，支持 HTTPS，本机测试允许 HTTP 的 127.0.0.1 或 [::1]，不跟随重定向。新建计划时需勾选通知。演示计划如果勾选也会发送。

每个 BLOCK、ERROR 和异常后第一次恢复通过的 RECOVERED 事件独立发送一次 JSON POST。示例为取消导致的异常。

```json
{
  "eventId": "对应的批次 UUID",
  "monitorId": "计划 UUID",
  "type": "ERROR",
  "finishedMs": 1798000000000,
  "decision": {"status": "ERROR", "checks": [], "issues": ["批次已取消"]}
}
```

- 通知只含 ID、时间和判定。不发原始问题、答案、上下文、接口地址或密钥。接收端用 `X-RagDiff-Event` 或 eventId 幂等去重。启用签名时，`X-RagDiff-Signature` 为前缀 `sha256=` 加 HMAC-SHA256 的小写十六进制值，密钥取 UTF-8 字节，消息取收到的原始请求体。验签前不要重新序列化 JSON。
- 只接受 2xx。连接超时 3 秒、等待响应头最多 5 秒。失败约 10 秒、60 秒后重试，最多 3 次。投递状态与门禁结果一起落库，进程中断后可在 30 秒租约到期后重领。重试可能重复或乱序，使用 finishedMs 判断事件先后。失败不改变质量判定，页面单独展示 FAILED 和尝试次数。

## HTTP API

请求体为 JSON，写操作设置 `Content-Type: application/json`。

| 请求 | 用途 |
| --- | --- |
| GET /api/monitors | enabled 表示队列已配置，webhook 表示通知地址已配置，同时返回 schedules 和 runs |
| POST /api/monitors/preview | 传规则对象，运行本机演示，返回决策 |
| POST /api/monitors | 创建暂停计划，返回 id |
| PUT /api/monitors/{id} | 传 `{"enabled":true}` 开启，false 暂停 |
| POST /api/monitors/{id}/runs | 传 `{}` 手动执行，返回 jobId，根据 runs 中的 jobId 查结果 |

```json
{
  "name":"客服召回回归",
  "mode":"DEMO",
  "intervalMinutes":60,
  "webhook":false,
  "policy":{"rules":[{"metric":"recall","limit":0.8,"maxRegression":0.02}]}
}
```

LIVE 和 JUDGE 另需 datasetId 和 version。可选 difficulty 为 EASY、MEDIUM、HARD 或 null，k 默认为 3。DEMO 固定使用内置题集，省略这四项。

## CI/CD

```bash
java -jar target/ragdiff.jar batch-demo target/batch.json
java -jar target/ragdiff.jar gate examples/regression-policy.json target/batch.json target/decision.json
# 可选，用上次已放行的完整批次作第二参考
java -jar target/ragdiff.jar gate examples/regression-policy.json target/batch.json data/previous.json target/comparison.json
```

gate 读取 batch-demo、batch 或 batch-judge 的完整输出。仅使用可信流水线生成的文件，参考文件由流水线在成功后留存，切勿传入 decision.json。输出路径必须不存在。退出码 0 表示 PASS，2 表示 BLOCK，1 表示执行异常或输入输出错误。流水线应同时检查批次命令和 gate 命令，任何非零退出码都阻止发布。

- [常规 CI](../.github/workflows/ci.yml) 在 push 和 PR 中执行测试、本机模拟回归与门禁，保留报告及决策。默认不使用线上密钥。
- [真实接口工作流](../.github/workflows/regression.yml) 支持默认分支手动运行，以及由默认分支 push 或手动发布流水线复用。先在 GitHub 创建受保护的 `ragdiff-regression` environment，限制默认分支并配置同名 secrets。必填 RAGDIFF_BASELINE_URL、RAGDIFF_CANDIDATE_URL，按需配置 RAGDIFF_BASELINE_API_KEY、RAGDIFF_CANDIDATE_API_KEY。启用 judge 时配置 RAGDIFF_JUDGE_URL、RAGDIFF_JUDGE_MODEL 和所需的 RAGDIFF_JUDGE_API_KEY。接口须可由 runner 访问。
- 默认使用 `examples/suite.json` 和 `examples/regression-policy.json`，应替换为适用的脱敏题集与策略。线上工作流只归档 decision.json，保留 7 天。启用模型只增加评分，要拦截幻觉需在该工作流的独立策略中加入 hallucinationRate 等规则。不要把需要模型的规则加入离线演示策略。
- 在现有发布工作流的 jobs 下添加以下任务，并在部署任务声明 `needs: [regression]`，保留默认的成功条件。项目不包含对具体生产环境的部署操作。

```yaml
regression:
  uses: ./.github/workflows/regression.yml
  with:
    judge: false
  permissions:
    contents: read
```
