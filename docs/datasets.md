# 评测数据集与自动生成 · v0.7

[项目首页](../README.md) · [示例手册](../src/main/resources/dataset-demo.md) · [生成逻辑](../src/main/java/dev/ragdiff/QuestionGenerator.java) · [版本存储](../src/main/java/dev/ragdiff/DatasetStore.java) · [自动化测试](../src/test/java/dev/ragdiff/DatasetTest.java)

## 从一份手册开始

使用 JDK 17 构建。Windows 用户可用以下命令启动带有 MySQL 的版本，需要 Docker Desktop。

```powershell
.\mvnw.cmd clean verify
.\start-history.ps1
```

也可以运行 `java -jar target/ragdiff.jar` 在内存中体验。未配置 MySQL 时关闭 Java 进程会丢失草稿和版本，请提前导出。需要 Redis 批量队列时使用 [start-queue.ps1](queue.md)。

1. 打开[评测数据集](http://127.0.0.1:8080/datasets.html)，点击「载入演示数据」。每次点击都会新建一份独立草稿。内置规则从 8 条信息中生成 12 道模拟客服题，全部待审核。
2. 选一道题，在原文高亮处检查证据。可以修改问题、分类、参考答案、证据、难度或备注。点击「保存并通过」，再审核另一道题。也可手动添加问题。
3. 点击「发布新版本」。只有已通过题目进入 v1。新版本保留发布时的来源文档、题目和标注，待审核与驳回题保留在草稿。
4. 在「发布版本」选择「导出或评测」，配置两版名称、K 值和难度。下载题集 JSON，或打开[批量评测](http://127.0.0.1:8080/batch.html)使用已配置的真实 RAG 接口。打开页面不会自动请求模型。内置 RAG 回放只支持原来的固定演示题集。

![审核、标注和证据核对](annotation.png)

## 导入与出题

- 支持粘贴文本、UTF-8 TXT、Markdown、DOCX 正文和文本型 PDF。每个文件最多 5 MiB，PDF 最多 100 页，扫描件请先 OCR。只保存提取的文本，复杂版式、表格和跨栏内容可能改变阅读顺序，请打开「来源文档」检查。使用可信文件。
- 每个数据集最多 20 份文档，单份最多 6 万字符，合计最多 20 万字符。每份文档需要唯一 ID。**文档 ID 必须匹配被测系统返回的检索 ID**。如果系统返回切片 ID，请按切片导入并用相同 ID。导入只建立测评标注，不会替你向业务知识库写入内容。
- 在来源文档上选择「生成问答」，每次从一份文档生成 1–20 题，草稿最多 200 题。题干忽略大小写、空白和问号去重。实际数量会受文档内容、难度、去重和剩余容量影响。
- 本地规则优先提取「字段：值」、定义和数字，普通文本可能生成补全题。简单题直接取单个事实，中等题依据条件词识别，困难题组合相邻事实。Markdown 标题可用于分类。规则生成的难度是初始建议，需要人工检查。
- 模型生成要求返回连续证据，服务端会核对原文是否存在，无法据此确认所有答案正确。审核时要检查数字、限制条件、是否有歧义及题干是否泄露答案。

## 可选的出题模型

生成服务使用独立的 Chat Completions 兼容配置。未配置时本地生成照常可用。以下均为占位值，请换成自己的服务。

```powershell
$env:RAGDIFF_GENERATOR_URL = 'https://model.example.com/v1/chat/completions'
$env:RAGDIFF_GENERATOR_MODEL = 'your-model-id'
$secret = Read-Host 'Generator API key' -AsSecureString
try {
    $env:RAGDIFF_GENERATOR_API_KEY = [System.Net.NetworkCredential]::new('', $secret).Password
    .\start-history.ps1
} finally {
    $secret.Dispose()
    Remove-Item Env:RAGDIFF_GENERATOR_API_KEY -ErrorAction SilentlyContinue
}
```

本机免鉴权接口可以省略密钥。网页选择「模型出题」后会提示目标主机。确认后发送所选文档全文、数量和难度，单份最多 12000 字符。请确认数据可发往该服务。单次调用可能收费，当前[费用看板](panel.md)仅统计裁判费用。出题服务失败不会自动改用其他提供方。每个 Java 进程同时接受一个生成任务。

## 标注与版本规则

- 每道可回答题对应一个相关文档 ID，需要连续证据和 1–5 个不重复的等价答案。每行一种等价表述。多问组合题请在同一行写出完整答案。不同答案是可替代的参考表述。
- 「应拒答」题在导出时把 references 和 relevant 同时置空。审核人应确认测试范围内无法回答，不能仅凭某个段落缺少答案就判定为应拒答。
- 状态为 PENDING、APPROVED、REJECTED。编辑已通过的题目时，点击「保存为待审」可撤回通过状态。被引用的文档要先解除草稿引用才能移除。归档后可查看和导出已发布版本，恢复后可编辑。
- 发布使用连续版本号。对比以题目 ID 对齐当前发布版与上一个发布版，列出新增、修改、未变和移除。恢复会用旧版的文档和已通过题目替换当前草稿，未发布编辑会丢失，请在确认前核对。已发布版本保留，下次发布仍递增。
- MySQL 以 rd_dataset 保存草稿和修订号，rd_dataset_version 保存只读快照。发布和修订号更新处于同一事务。不同页面同时写入时，过期修订返回 409，请先保留自己的修改再刷新。
- 标准题集只导出评测字段，不含来源正文、证据摘录和审核备注。题目和答案本身也可能含敏感内容。发送给 RAG 的请求仍然只有 id、question、topK。启用大模型裁判时每批最多 50 题。
- difficulty 可选，取 EASY、MEDIUM 或 HARD。旧题集无需修改。看板「分难度表现」按当前指标计算同一难度的有效配对均值，延迟列展示均值。无难度记录仍计入原有整体评分。点击难度可以筛选逐题明细。

## HTTP 接口

以下路径以 /api/datasets 为前缀。除新建和示例外，所有写操作都要带当前草稿的 `?revision=N`。成功写入后使用响应中的新 revision。所有数据只面向本机单用户环境。

| 请求 | 用途 |
| --- | --- |
| GET /api/datasets | 读取存储模式、生成服务摘要和数据集列表 |
| POST /api/datasets | 新建，JSON 传 name |
| POST /demo | 新建内置演示草稿 |
| GET /{id} | 当前草稿，含来源与题目 |
| PUT /{id} | 修改 name、archived |
| POST /{id}/documents | JSON 传 id、name、text，或 multipart 传 code、name、file |
| DELETE /{id}/documents?code=KB-01 | 移除未引用的草稿文档 |
| POST /{id}/generate | 传 sourceId、mode（LOCAL 或 MODEL）、count 和可选 difficulty |
| POST /{id}/items | 手动添加标注 |
| PUT 或 DELETE /{id}/items/{itemId} | 整体更新标注或移除草稿题目 |
| GET 或 POST /{id}/versions | 列出版本，或传 note 发布版本 |
| GET /{id}/versions/{n} | 阅读快照 |
| POST /{id}/versions/{n}/restore | 从版本恢复草稿 |
| GET /{id}/versions/{n}/suite | 获取批量题集，可传 difficulty、baseline、candidate、k |

示例标注可以直接作为新增或更新题目的 JSON 请求体。

```json
{
  "sourceId": "KB-01",
  "question": "专业版每月存储配额是多少？",
  "category": "存储与备份",
  "answers": ["100 GB", "100GB"],
  "quote": "专业版每月存储配额：100 GB。",
  "difficulty": "EASY",
  "state": "APPROVED",
  "note": "已检查单位"
}
```
