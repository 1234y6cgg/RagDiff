# v0.5 · 异步批次与断点恢复

[项目首页](../README.md) · [题集与接口格式](batch.md) · [任务调度](../src/main/java/dev/ragdiff/BatchQueue.java) · [持久化](../src/main/java/dev/ragdiff/JobStore.java) · [表结构](../src/main/resources/history.sql)

## 在本机试一次补跑

需要 JDK 17 和 Docker Desktop。在项目根目录运行以下命令。

```powershell
.\mvnw.cmd clean verify
.\start-queue.ps1
```

打开[批量评测](http://127.0.0.1:8080/batch.html)，选择「本机演示」，把并发调到 1 后点击「加入队列」。等进度到 3 / 36 左右，取消当前批次。点击「补跑失败和未完成项」。如果取消时已有 3 个成功请求，后续任务会复用这 3 项，只需再执行 33 次。可以刷新页面或点队列里的任意一行切换查看。界面仅列出最近 50 批，早期任务可通过批次链接查看。

脚本默认只在本机回环地址开放 Web 8080、MySQL 13316 和 Redis 16389。可传 `-Port 8083` 修改 Web 端口。新建安装会生成随机密码。已有安装保留原 MySQL 配置和数据卷，并在本地 `.env` 中补充 Redis 密码。请妥善保存此文件。使用 Ctrl+C 停应用，运行 `docker compose --profile queue stop` 停容器并保留数据。

## 连接业务接口

首次启动队列完成初始化后，停止演示进程，在同一目录运行以下命令。每个新 PowerShell 窗口都需重新加载环境变量。

```powershell
. .\queue-env.ps1
.\start-batch.ps1 -WithJudge
```

按提示输入两版 RAG 地址、裁判地址、模型以及密钥。仅做双接口回归时去掉 `-WithJudge`。进入 [8082 批量页](http://127.0.0.1:8082/batch.html) 上传题集。脚本会向所配置的服务发送问题，裁判还会收到回答和文档内容，可能产生费用。

也可在 [MySQL 环境变量](history.md) 基础上设置 `RAGDIFF_REDIS_HOST`、`RAGDIFF_REDIS_PORT`（默认 6379）、`RAGDIFF_REDIS_PASSWORD`，再运行 `java -jar target/ragdiff.jar`。连接使用普通 TCP，适用于受信任的本机网络。显式启用队列时需要两个服务都可连接。省略 Redis 主机时仍可用 v0.4 的单批模式。命令行评测始终同步执行。

V0.6 启用[多个裁判](panel.md)时，各模型共享并发上限，检查点按题、回答侧和模型分别保存。已保存的调用会纳入费用统计，补跑复用不再计费。

## 队列接口

所有路径以 `/api/batches` 开头。服务默认仅供本机使用，没有多用户隔离。

| 请求 | 行为 |
| --- | --- |
| GET /config | `queue` 表示队列已开启，`enabled` 表示两版业务接口配置有效 |
| POST /demo?concurrency=1 | 以本机 HTTP 回放提交 18 题，返回 202 和批次状态 |
| POST /run?judge=true | 上传 JSON 题集，是否评审由 judge 指定，默认 false |
| GET /queue | 返回最近 50 条任务，按提交序号倒序 |
| GET /{id} | 查看阶段、调用进度、裁判进度、失败数、复用数和来源 ID |
| DELETE /{id} | 取消排队或执行中的批次，保存已提交的步骤，终态保持不变 |
| POST /{id}/retry | 为异常、取消、接口失败或裁判失败的任务创建后续批次。重复请求返回同一批次。仅质量门槛未通过时返回 409 |
| GET /{id}/result | DONE 后读取原始报告。完成前返回 409 |

提交时可带 `Idempotency-Key` 请求头，支持 1–128 个英文字母、数字和 `._:-`。同一键、相同题集、模式与配置返回原 ID，配置不一致返回 409。键随任务保留。有意独立复测时应使用新键。

```powershell
$base = 'http://127.0.0.1:8080/api/batches'
$headers = @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$job = Invoke-RestMethod "$base/demo?concurrency=2" -Method Post -Headers $headers
Invoke-RestMethod "$base/$($job.id)"
Invoke-RestMethod "$base/queue"
```

## 恢复机制和边界

1. 提交先把题集和配置指纹写入 MySQL。Redis 有序集合仅保存批次 ID 与提交序号，使用 ZPOPMIN 取任务。每个进程一次执行一批，批内并发 1–16，裁判并发最多 4。空闲时约每 3 秒从 MySQL 补投待处理或执行权已过期的任务。运行中 Redis 断开后，已入库任务等待重连。
2. 领取时通过条件更新生成独占执行权，每秒续期，有效期 15 秒。新进程可在超时后接管原 ID。写入检查点和最终报告时检查执行者标识，过期进程不能覆盖结果。完成状态、实验摘要、指标和快照在同一事务提交。
3. 每题每侧按原题序和步骤类型分别保存。崩溃恢复会跳过所有已提交步骤，包括已经返回的错误。主动补跑则创建新 ID，只复制成功步骤，补齐其他步骤。拒答跳过属于正常结果。重试仍有错误时可从最新子批次继续补跑。
4. `attempts` 仅统计已写入检查点的 RAG 尝试。复用项沿用原回答和延迟，本批尝试数为 0。补跑报告混合不同时间采集的数据，性能对比建议重新完整跑一批。进程中断时，远端已接收却未落库的请求可能再次发出。RAG 请求在同一批次使用稳定的幂等键，去重取决于服务端支持。裁判也可能重复计费。
5. 同一数据库的工作进程应使用相同接口和裁判配置。应用核对地址、模型和裁判规则指纹，变化时阻止旧任务继续发送。密钥不写入任务。相同地址背后的模型或知识库变化无法自动识别。题集、回答、证据和失败记录保留在 MySQL，归档实验不会清除检查点。

## 自动验证

[QueueTest](../src/test/java/dev/ragdiff/QueueTest.java) 使用独立 MySQL 测试库、Redis 和本机模拟 HTTP 接口。可参考 [CI 配置](../.github/workflows/ci.yml) 设置 `RAGDIFF_TEST_DB_URL`（数据库名为 ragdiff_test）、`RAGDIFF_TEST_DB_PASSWORD`、`RAGDIFF_TEST_REDIS_PORT`，Redis 配置密码时再设置 `RAGDIFF_TEST_REDIS_PASSWORD`。测试库需要预先创建并向 ragdiff 账号授权。未设置测试环境变量时，Maven 会跳过依赖外部服务的测试。

构建后使用 Node 20+ 运行 `node scripts/recovery-smoke.cjs`。脚本在 18976 端口启动独立 Java 测试进程，保存部分结果后强制终止它，随后重启并检查所有已保存的请求键均只出现一次，同时核对排队中取消的任务没有重新执行。请使用专用测试服务，脚本会留下测试记录。
