# 链路诊断与质量报告

[首页](../README.md) · [RAG 请求与响应](batch.md) · [多模型评审](panel.md) · [质量监控](monitor.md)

## 先看一次诊断

使用 JDK 17 构建并启动项目，打开[链路诊断](http://127.0.0.1:8080/insights.html)。首次加载会在回环地址执行 18 题 HTTP 回放，结果缓存在当前进程，不写实验历史。无需数据库、API Key 或模型。

1. 选择 C1。Q02 和 Q09 都在粗召回时命中某份相关文档，但重排后未进入 Top 3。Q02 的候选回答只提到了登录密码，漏掉另一项验证。切换到「基线」查看另一条链路。
2. 在「样本列表」搜索问题、样本 ID 或完整 Trace ID。选择「含正常样本」可查看没有触发复核规则的题目。多次尝试可逐次查看，选择前一次尝试时，最终检索、答案和评分仍属于最终结果。
3. 打开「质量报告与建议」。点击簇编号可返回具体问题。文本导出包含指标、样本编号和实验建议，JSON 导出还包含逐题证据和调用记录。导出文件可能含敏感内容，请妥善保管。
4. 在[批量评测](http://127.0.0.1:8080/batch.html)、[实验历史](http://127.0.0.1:8080/history.html)或[质量监控](http://127.0.0.1:8080/monitor.html)中打开已完成的实验。演示中的阶段和文档流转为模拟数据，客户端 HTTP 耗时为实测。该示例的性能不能用于推断线上耗时。

![本机回放中 Q02 的阶段时间轴和文档流转](insights.png)

## 被测服务如何上报阶段

原有请求体仍只有 id、question、topK。每题每侧分配独立 Trace ID。每次 HTTP 尝试增加下列格式的请求头。重试沿用 Trace ID 和 Idempotency-Key，换用新的 Span ID。

```http
traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
```

被测服务取第二段作为 traceId，使用单调时钟记录从本次请求进入服务起经过的毫秒数。在原有响应上增加可选 trace 字段。例如这次请求使用 topK=1。

```json
{
  "id": "Q02",
  "retrieved": ["KB-04"],
  "answer": "登录密码",
  "abstained": false,
  "citations": ["KB-04"],
  "contexts": {"KB-04":"需要输入登录密码。"},
  "trace": {
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
    "spans": [
      {"id":"a","stage":"REWRITE","startMs":0,"durationMs":5,"status":"OK"},
      {"id":"b","stage":"EMBED","startMs":5,"durationMs":10,"status":"OK"},
      {"id":"c","stage":"RETRIEVE","startMs":15,"durationMs":22,"status":"OK","documents":["KB-04","KB-03"]},
      {"id":"d","stage":"RERANK","startMs":37,"durationMs":18,"status":"OK","documents":["KB-04"]},
      {"id":"e","stage":"CONTEXT","startMs":55,"durationMs":4,"status":"OK","documents":["KB-04"]},
      {"id":"f","stage":"GENERATE","startMs":59,"durationMs":92,"status":"OK"},
      {"id":"g","stage":"POSTPROCESS","startMs":151,"durationMs":3,"status":"OK"}
    ]
  }
}
```

- 上面七种 stage 可按实际路径选用。status 为 OK 或 ERROR。每次响应允许 1–32 个阶段。id 在本次响应内唯一，使用 1–64 个字母、数字、下划线或短横线。可选 parentId 指向同一 spans 数组内的父节点，子区间必须在父区间内，不允许环。没有 parentId 表示挂在本次 HTTP 尝试下。
- startMs 和 durationMs 均为非负整数，结束时间最大 600000 ms。各阶段可并行，不能简单相加。时间轴以服务端相对时间绘制。客户端单独记录请求开始时间、每次尝试偏移和时长、错误码与总耗时。可通过相邻尝试的时间差查看重试间隔。裁判在配对后执行，沿用对应 RAG 侧的 Trace ID，独立记录各模型调用时长、状态和返回的 Token 数。拒答跳过、熔断等未调用模型的情况不会生成评审计时。
- documents 为阶段输出的有序文档 ID。RETRIEVE 应返回截断前候选，RERANK 返回重排结果，CONTEXT 返回真正交给生成模型的文档。省略表示未知，空数组表示确认没有文档。每段最多 100 个去重 ID，每个最多 200 字符，全部阶段 ID 文本总长最多 16000 字符。响应整体仍受 256 KiB 限制。
- 只有与本次请求匹配的合法 trace 才进入诊断。阶段字段错误、ID 不匹配、重复 ID、非法父子关系会使本次阶段数据被忽略并标记 INVALID_TRACE，合法回答仍按原规则评分。无效 JSON 或超限的整个响应仍算接口失败。非 200 响应也可以附上 trace 以定位失败阶段。
- Trace 保存在 calls[].capture 和队列断点里。补跑复用成功请求时仍保留原始 ID 与耗时，不重复计请求次数。已执行的批量裁判在逐题判断中携带 timing。旧版快照、纯日志实验以及未接入 trace 的接口只展示已有证据。候选阶段覆盖表示最后一次尝试至少有一条有效阶段记录的题数，不等同于所有阶段均上报。

## 自动归因与聚类

复核规则在原始分数上运行，不修改实验和门禁。基线或候选接口失败、阶段 ERROR、裁判异常也会保留，避免只分析成功配对的样本。业务质量信号以候选为主。只根据最后一次尝试的阶段判断，早期失败仍可在尝试列表查看。

| 线索 | 判据 |
| --- | --- |
| 粗召回缺失 | 标注文档在粗召回和最终 Top K 中均不存在，后续快照也没有该文档 |
| 重排后丢失 | 粗召回存在，后续重排前 K 和最终前 K 均缺失，上下文没有反例 |
| 上下文遗漏 | 标注文档在最终前 K，且上一步有该文档，后续明确上报的上下文列表缺失 |
| Top K 缺失，待定位 | 只有最终未命中的事实，关键阶段记录不完整、重复或顺序无法确认 |
| 回答与引用 | F1 低于 0.6、相对基线下降至少 0.15、数字不同、引用为空或无效、误拒和误答 |
| 裁判信号 | 主裁判标记了冲突或无依据断言，或相关性低于 0.5。其他模型的异常也会列出 |
| 耗时线索 | 单题高于题集 maxP95Ms 参考线。实际门禁以整批 P95 和配置的策略为准 |

这些都是排查线索。词面差异可能来自同义表达，检索缺失还可能来自标注不全。判断阶段损失需要完整的文档列表，服务只上报部分 ID 时应省略该列表，避免错误归因。

每题保留全部发现。聚类按首条发现归类，优先检查执行链路与评审异常，再检查检索、回答与引用。按样本 ID 排序，以每簇首题作为代表，先限制主类型相同，再计算相似度。问题文本取中文相邻双字与英文词等至多 64 个词项，使用批内 TF-IDF 余弦相似度乘以 0.54，同业务分类加 0.1，同一已知故障特征加 0.36。相似度最高且大于 0.35 时加入已有簇，否则形成新簇。各簇按规模排序，提取最多三个高权重词项。每题仅计入一个簇，编号只在当前报告内有效。方法不依赖外部向量服务。

## 可选大模型分析

使用独立的 Chat Completions 兼容接口。在启动应用的同一个终端配置环境变量，按需从密钥管理工具注入 RAGDIFF_ANALYST_API_KEY。

```powershell
$env:RAGDIFF_ANALYST_URL = 'http://127.0.0.1:9000/v1/chat/completions'
$env:RAGDIFF_ANALYST_MODEL = 'your-analysis-model'
.\start-queue.ps1
```

网页中打开「质量报告与建议」后确认生成。只有主动调用才会产生模型请求，普通回归、定时任务与预览不会自动生成。应用只发题数、配对数、待复核数、阶段覆盖数、汇总指标及最大的 12 个簇的编号、类型和数量。分析模型不会收到原始问答、证据、问题关键词、Trace ID 或题集名称。被测 RAG 和裁判仍按各自原有协议接收评测内容。

模型须返回单个 JSON 对象，如下所示。

```json
{
  "summary":"重排后文档缺失是最常见的复核线索，需通过回放确认。",
  "actions":[{"clusterId":"C1","change":"对同一候选池调整截断深度。","validation":"比较两次回放的召回率和 P95。"}]
}
```

若存在问题簇，要求 1–5 条建议，无问题簇时使用空数组。服务拒绝不存在或重复的簇编号和超长文本。模型无法保证因果判断正确，建议需通过对照实验验证。模型失败时本地诊断和上次报告仍保留。分析模型用量在报告中单独展示，不进入裁判费用看板。MySQL 的 rd_quality_report 保存每个历史实验最近一次成功生成的报告。演示或未启用 MySQL 时请自行导出保存。

## API 与 CI

| 操作 | 接口 |
| --- | --- |
| 本机模拟 | GET /api/insights/demo |
| 读取本机最近批次或已保存实验 | GET /api/insights/{id} |
| 主动生成模型报告 | POST /api/insights/{id}/report，请求体为 JSON 对象 {}，Content-Type 为 application/json |

```bash
java -jar target/ragdiff.jar batch-demo target/trace-batch.json
java -jar target/ragdiff.jar insights target/trace-batch.json target/insights.json
# 配置模型后才运行以下命令
java -jar target/ragdiff.jar insights target/trace-batch.json target/ai-insights.json --model
```

命令使用可信的完整批次 JSON，输出路径须不存在。成功退出码为 0，失败为 1。诊断不会拦截发布，继续用 [gate 命令](monitor.md)控制发布。默认 CI 仅归档模拟题的诊断文件。业务实验请避免公开上传原始报告。服务没有内置登录，仅供本机或受控环境使用。
