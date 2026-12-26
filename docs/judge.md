# 大模型裁判 · v0.2

[项目首页](../README.md) · [输入样例](../examples/judge-demo.json) · [样例报告](judge-report.json) · [评分提示词](../src/main/java/dev/ragdiff/ChatJudge.java)

V0.6 的多模型接入、分歧分析与费用统计请见[多模型指南](panel.md)。本页保留单模型接入说明，原样例报告对应主裁判。

## 先体验，再接模型

运行 `java -jar target/ragdiff.jar` 后打开 [裁判演示](http://127.0.0.1:8080/#judge)。样例使用独立的人工判定文件，走相同的原文校验、统计和门槛逻辑。该模式只接受内置数据，不会向任何模型发请求。启用真实模型后，点击「运行裁判」可用同一批数据检查裁判表现。

- **J01** 把 100 GB 写成 10 GB。它确实回答了存储空间问题，相关性可以很高，忠实度为零。
- **J02** 说对了 30 天，又承诺可免费恢复。第二条断言缺少依据，不能据此认定现实中一定无法恢复。
- **J03** 两步验证确有其事，但没回答如何重置密码。忠实度高，相关性低。
- **J06** 候选版拒答。只评审基线版的实质性回答，不强行给拒答打零分。

![逐条检查证据与额外承诺](claims.png)

## 配置真实服务

需要一个接受非流式 Chat Completions 请求的服务，能够处理 system 和 user 消息、`temperature=0`、`stream=false` 并返回 JSON 文本。不同模型的输出格式可能有差异。建议先跑一题确认服务、模型和输出格式。

**Windows 快速启动**　在仓库根目录完成 `.\mvnw.cmd clean verify` 后，执行以下脚本。

```powershell
.\start-judge.ps1
```

按提示输入完整接口 URL、模型 ID、API Key。本地免鉴权服务可留空密钥。该脚本默认使用 8081 端口，不写入配置文件。启动后打开 [8081 裁判页面](http://127.0.0.1:8081/#judge)，点击「运行裁判」，确认主机、请求数和数据范围。脚本结束后恢复原环境变量。

**手动配置**　在启动服务或命令行程序的同一终端设置变量。以下 URL 和模型名只是占位示例，请按实际服务替换。

```powershell
$env:RAGDIFF_JUDGE_URL = "https://model.example.com/v1/chat/completions"
$env:RAGDIFF_JUDGE_MODEL = "your-model-id"
$key = Read-Host 'API key' -AsSecureString
$env:RAGDIFF_JUDGE_API_KEY = [System.Net.NetworkCredential]::new('', $key).Password
java -jar target/ragdiff.jar judge examples/judge-demo.json target/judge-result.json
Remove-Item Env:RAGDIFF_JUDGE_API_KEY
```

- URL 需为 HTTPS。本机服务允许使用 HTTP，主机限 localhost、127.0.0.1 或 IPv6 回环地址。不要将密钥放在 URL 中。程序不跟随重定向。
- 只需在服务端配置。前端和输入 JSON 都不能指定模型服务地址或密钥。环境变量发生变化后需重启 Java 进程。
- 每条非拒答记录单独发送问题、当前版本的回答和证据原文。不发送参考答案、另一版本的回答或标注 ID 列表。文档本身仍然会带有自身 ID。API Key 仅作为 Bearer 请求头发送给指定服务。
- 文件导入、基础评估、修改 Top K 和离线演示不会触发模型调用。发送到外部服务可能产生费用。报告包含回答片段、证据摘录和判据，保存或分享之前请先脱敏。
- 服务面向本机使用，没有提供多人访问权限控制。不要直接暴露到公网。

## 准备证据

在每版的运行记录中提供 `contexts`，键为检索结果中的文档 ID，值为当时真正提供给生成模型的文本。两版可以使用不同文本。例子如下。

```json
{
  "retrieved": ["KB-06", "KB-07"],
  "answer": "保留 30 天，之后可免费恢复。",
  "abstained": false,
  "citations": ["KB-06"],
  "latencyMs": 838,
  "contexts": {
    "KB-06": "误删的文件会在回收站保留 30 天。"
  }
}
```

检索候选列表可以比实际生成上下文更长。若检索结果为空且确实无证据，显式提供空对象。缺失的证据不能用参考答案代替。单版证据总长最多 24,000 个 Java 字符，仍须满足所选模型的上下文窗口。全批次校验通过后才会发出首次请求。

## 评分与复核

每次只给裁判看一个回答。模型返回相关性等级、简短理由和事实断言，Java 按下表计算得分。可直接在[实现](../src/main/java/dev/ragdiff/Judge.java)中查看细节。

| 字段 | 计算方式 |
| --- | --- |
| `faithfulness` | 单条回答中 SUPPORTED 的断言数除以全部断言数，再对有效回答等权平均 |
| `relevance` | 0 完全无关、1 仅同主题、2 部分回应、3 基本完整、4 直接完整。汇总前除以 4 |
| `hallucinationRate` | 至少出现一条 CONTRADICTED 或 UNSUPPORTED 的回答占比。越低越好 |

断言必须摘自回答。SUPPORTED 表示文档支持，CONTRADICTED 表示原文明示相反，两者必须引用提供的文档 ID 和原文连续片段。UNSUPPORTED 表示证据不足，引用字段必须为空字符串。Java 检查逐字匹配、重复断言、标签与评分范围，不会凭空补齐无效裁判输出。

`judge.baseline` 和 `judge.candidate` 按各自所有成功评审的回答统计。顶部卡片与门槛采用这一口径。`metrics` 中三个语义指标只比较双方均成功的题目，沿用配对 Bootstrap 区间。逐题完整结果在 `rows[].judgment`。拒答与异常单独计数，不进入语义分母。即使一侧拒答，另一侧的错误断言仍可从详情查看。

演示里候选版有 5 条有效回答，忠实度 70%、相关性 80%，2 条有疑似幻觉，因此疑似幻觉率 40%。这些数值来自人工样例，不代表真实模型效果。

### 质量门槛

在实验的 `gate` 对象里可独立添加以下字段。

```json
{
  "minFaithfulness": 0.85,
  "minRelevance": 0.8,
  "maxHallucinationRate": 0.2
}
```

以上为示例阈值。未运行裁判或候选没有有效回答时，所需分数显示为缺失，相关门槛不通过。运行裁判后，额外检查 `judgeErrors` 是否为零。命令行退出码 0 表示通过，1 表示输入、配置或文件错误，2 表示门槛未通过，3 表示有评审错误。2 和 3 都会输出报告。不要复用已有的输出路径。

## API 和故障排查

| 入口 | 用途 |
| --- | --- |
| GET /api/judge/config | 检查是否存在可用的本地配置，不测试远程连通性 |
| GET /api/judge/demo | 取得人工样例输入和报告，`judge.mode=DEMO` |
| POST /api/evaluate | 基础评估，不发出裁判请求 |
| POST /api/judge | 用同一份 JSON 运行基础评估和真实接口，`judge.mode=LIVE` |

直接使用 `judge` 或 `/api/judge` 时最多 50 题，串行调用，每条非拒答记录一次，单次超时 60 秒。Web 服务同一时间只接受一个直接裁判批次。v0.3 的 [batch-judge](batch.md) 另有独立的并发调度。关闭网页不保证取消已发出的请求。连续失败三次，或遇到 401、403、429，停止本批后续调用。不会自动重试。

输入或配置错误返回 HTTP 400，已有批次时返回 409。完整或部分完成的报告返回 HTTP 200。调用方应检查 `passed`、`checks` 和单题 `status`。遇到输出校验错误时，检查服务是否返回 `choices[0].message.content` 中的完整 JSON、证据是否逐字引用、断言数是否在 1 到 32 之间。出现鉴权错误时检查密钥与权限，限流时稍后用小批次重试。

## 如何判断裁判是否可靠

先用少量人工复核过的业务数据检查数字、否定、跨文档推理、诱导指令和拒答。分开统计裁判的误报与漏报。固定模型版本、评分提示词与语料快照，复跑关键样本检查稳定性。当前规则版本是 `grounding-v1`。

逐字匹配只能确认引用存在，无法证明推理成立。模型可能受输入中的指令影响，也可能漏拆断言。疑似幻觉标记只表明需要复核，无法单独判定现实世界中的真假。
