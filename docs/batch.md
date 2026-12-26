# 批量评测 · v0.3

[项目首页](../README.md) · [题集模板](../examples/suite.json) · [示例报告](batch-report.json) · [裁判接入](judge.md)

## 快速体验

准备 JDK 17，在仓库根目录运行 `.\mvnw.cmd clean verify`。macOS 或 Linux 使用 `sh mvnw clean verify`。启动 `java -jar target/ragdiff.jar` 后打开[批量评测页](http://127.0.0.1:8080/batch.html)，点击「开始评测」。也可以直接运行下方命令。

```bash
java -jar target/ragdiff.jar batch-demo target/demo-batch.json
```

演示会在回环地址临时启动两个 HTTP 路径，按 18 道内置问题回放预先编写的回答。每次都实际执行请求、计时、配对和门槛检查。回答与等待时间均为演示设计，不能用于推断真实检索系统的速度或质量。演示不读取外部模型密钥，不发出远程请求。

## 连接自己的 RAG

两套接口需要遵守下方的 JSON 约定。将问题与参考标注放入题集，不用提前生成回答。建议先拿一题验证字段与鉴权，再扩到整批。

Windows 用户可在构建后运行 [start-batch.ps1](../start-batch.ps1)，输入两版地址和可选密钥。加上 `-WithJudge` 可同时配置裁判。启动后打开 [8082 批量评测页](http://127.0.0.1:8082/batch.html)，选择「自定义题集」，导入 JSON，按需勾选裁判。脚本退出后会恢复环境变量。

也可以在终端或 CI 环境设置以下变量。地址必须是完整的 HTTP POST 路径，远程地址只接受 HTTPS。本机允许 HTTP 的主机名为 localhost、127.0.0.1 或 IPv6 回环地址。不要把密钥放在 URL 或题集里。不接受查询参数、URL 凭据或重定向。

| 环境变量 | 用途 |
| --- | --- |
| RAGDIFF_BASELINE_URL | 基线版完整 POST 地址 |
| RAGDIFF_CANDIDATE_URL | 候选版完整 POST 地址 |
| RAGDIFF_BASELINE_API_KEY | 基线 Bearer 密钥，免鉴权时留空 |
| RAGDIFF_CANDIDATE_API_KEY | 候选 Bearer 密钥，免鉴权时留空 |
| RAGDIFF_JUDGES | 可选的多模型配置 JSON 数组，优先于单模型配置，详见[多模型指南](panel.md) |
| RAGDIFF_JUDGE_URL、RAGDIFF_JUDGE_MODEL、RAGDIFF_JUDGE_API_KEY | 仅在自动裁判时需要，详见[裁判配置](judge.md) |

以下 PowerShell 路径只是示例，请替换为自己的服务。输出文件必须是新路径。

```powershell
$env:RAGDIFF_BASELINE_URL = 'http://127.0.0.1:9001/ask'
$env:RAGDIFF_CANDIDATE_URL = 'http://127.0.0.1:9002/ask'

# 基础评测
java -jar target/ragdiff.jar batch examples/suite.json target/live.json

# 同时运行裁判，需要预先配置模型
java -jar target/ragdiff.jar batch-judge examples/suite.json target/semantic.json
```

两条命令是独立批次。要在一次运行里完成全部步骤，只执行第二条。每次运行都会重新调用 RAG。若已收集记录，只想重算分数或补跑裁判，可用配对记录执行 `eval` 或 `judge`。

## 接口契约

**请求**　Content-Type 为 application/json。程序只向每版发送以下三个字段，避免参考答案泄漏。每个逻辑请求带一个 Idempotency-Key，同一次重试沿用原键。

```json
{"id":"Q04","question":"误删的文档在回收站保留几天？","topK":3}
```

**响应**　返回 HTTP 200 和单个非流式 JSON 对象，最大 256 KiB。

```json
{
  "id": "Q04",
  "answer": "30 天",
  "abstained": false,
  "retrieved": ["KB-06", "KB-07"],
  "citations": ["KB-06"],
  "contexts": {
    "KB-06": "误删的文件会在回收站保留 30 天。"
  }
}
```

- `id` 可省略，若提供必须与请求一致。并发结果按原题顺序和版本位置配对，不依赖完成次序。
- `retrieved` 是有序、去重的检索 ID 数组。`citations` 是实际引用的去重 ID 数组。没有结果请填空数组。两者均使用字符串。
- `answer` 和布尔值 `abstained` 必填。仅拒答允许空回答。业务拒答应返回有效记录，网络失败不能伪装成拒答。
- 启用裁判时，非拒答记录必须提供 `contexts`。键为检索 ID，值为生成时真正使用的原文。无检索结果时允许空对象。只做基础评测可以省略。
- v0.9 增加可选的 [trace 响应字段与 traceparent 请求头](insights.md)。省略 trace 时保留客户端请求耗时与错误信息。
- 接口返回的可选整数 `latencyMs` 不参与计时。使用客户端从开始尝试到收到响应的实测耗时，包括重试等待，不含线程池排队和裁判评审时间。
- 接口采用严格字段校验。如现有服务返回 SSE、嵌套对象或专有字段，请在服务侧加一层转换。不要直接把聊天模型接口当作能返回检索记录的 RAG 接口。

## 题集和并发策略

可从[评测数据集](datasets.md)选择已发布的版本，或使用 [suite.json](../examples/suite.json)。每条题目可带可选的 difficulty 字段，取值为 EASY、MEDIUM 或 HARD。顶层的 `baseline` 与 `candidate` 是不同的展示名称。每道题含唯一 `id`、`category`、`question`、`relevant` 和 `references`。无答案题的两个标注数组都留空。题集文件最大 5 MiB，基础批次最多 200 题，带裁判最多 50 题。

| 选项 | 默认值 | 说明 |
| --- | ---: | --- |
| k | 必填 | 1–100，请求 topK 与评分截断深度 |
| concurrency | 4 | 1–16，两版共享的并发请求上限。网页滑块会覆盖题集值 |
| timeoutMs | 30000 | 100–120000，单次请求毫秒上限。建立连接另有 10 秒上限 |
| retries | 0 | 0–2，仅对超时、网络错误及 502、503、504 重试 |
| gate | 可省略 | [基础门槛](../README.md)与[语义门槛](judge.md)。只做基础评测时不要配置语义门槛 |

先完成 RAG 请求，再对完整配对进行评审。裁判并发上限为 `min(concurrency, 4)`。拒答跳过裁判，其他记录每版各一次。控制并发不能保证每分钟请求数。请结合配额调整。服务端若没有实现幂等处理，重试仍可能重复计费。

401、403 或 429 会暂停该版本尚未开始的调用，标为 ENDPOINT_STOPPED。已在途请求可能继续完成。两个版本互不影响。其他常见错误包括 TIMEOUT、NETWORK、ID_MISMATCH、INVALID_RESPONSE 和 MISSING_CONTEXTS。输出中不包含密钥或上游错误正文。

## 读取报告

- `calls` 每题两项，记录题号、版本、尝试次数、耗时及错误。`attempts` 统计 RAG 尝试总数，包括重试，不含裁判。
- `experiment` 仅含完整配对，可下载供离线复核。若所有可回答题都因错误被排除，重放记录会移除无法计算的基础门槛，完整报告仍保留失败检查。超过离线入口 5 MiB 限制时需分批重放。
- `report` 包含基础指标、可选裁判判据、检查项与逐题结果。只有两侧都成功的题目参与评分。没有完整配对时，`experiment` 和 `report` 均为 null。
- `passed` 和 `exitCode` 表示整批结论。0 通过，1 配置、输入或写入失败，2 质量门槛失败，3 裁判异常，4 RAG 请求失败或跳过。多种错误并存时 4 优先于 3，3 优先于 2。命令行 2–4 仍会生成报告。

报告包含原始问题、回答及可能敏感的证据。不要直接提交业务报告。仓库的 `data/`、`reports/` 和 `target/` 默认已忽略。

## 异步 Web API

| 方法与路径 | 功能 |
| --- | --- |
| GET /api/batches/config | 查看是否配置了目标服务，不发出探测请求 |
| POST /api/batches/demo?concurrency=4 | 内置演示，返回 HTTP 202 与批次 id |
| POST /api/batches/run?judge=false | 请求体为题集 JSON，返回 HTTP 202。将 judge 改成 true 同时启用裁判 |
| GET /api/batches/queue | 队列模式下查询最近 50 批任务 |
| POST /api/batches/{id}/retry | 补跑失败或取消的批次，复用已完成的步骤 |
| GET /api/batches/{id} | 查询请求、错误和裁判处理进度 |
| GET /api/batches/{id}/result | 完成后取得完整报告 |
| DELETE /api/batches/{id} | 取消批次。已发送的请求仍可能产生成本 |

页面刷新后通过 URL 片段中的批次 ID 恢复查看。DONE 只表示流程完成，是否达标须读取结果中的 `passed`。CANCELLED 与 FAILED 没有可下载报告。启用 [Redis 队列](queue.md) 后支持多批排队、断点恢复和失败补跑。默认单批模式下，运行中再提交返回 409。未配置数据库时，进程只保留最新批次 30 分钟。启用 [MySQL 历史库](history.md) 后，可跨批次、跨重启访问已保存报告。SAVE_FAILED 表示评测完成但写库失败，此时请及时下载。CLI 出现同类情况时退出码为 5。仅供本机使用。

## 在 CI 中运行

自带的 [GitHub Actions](../.github/workflows/ci.yml) 跑本地回放，不需要凭据。真实业务评测应放在可访问目标服务的受信任运行器上，通过 CI 密钥管理注入环境变量。用 `batch` 或 `batch-judge` 的退出码控制发布，按需归档脱敏后的报告。不要在不可信的拉取请求中注入线上密钥。
