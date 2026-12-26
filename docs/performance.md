# 团队版 HTTP 压测

[原始 JSON](performance.json) · [负载脚本](../scripts/load-test.cjs) · [权限验收](../scripts/team-smoke.cjs)

2026-12-26 在 Windows 本机使用 Docker Desktop 运行团队版。应用容器上限 2 CPU、1 GiB，MySQL 8.4 和 Redis 7 各自运行在单独的容器。Node.js 24.10.0 通过回环地址访问已开启 JWT 和项目权限检查的服务。测试前登录一次，计时阶段每个请求都带令牌与项目编号。

| 接口 | 并发 | 请求数 | 失败 | 成功请求/秒 | P50 ms | P95 ms | P99 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| GET /api/history | 1 | 2400 | 0 | 283.20 | 3.37 | 5.07 | 6.44 |
| GET /api/history | 8 | 2400 | 0 | 936.40 | 5.23 | 40.36 | 52.62 |
| GET /api/history | 16 | 2400 | 0 | 808.97 | 10.67 | 61.18 | 67.90 |
| POST /api/evaluate | 1 | 1200 | 0 | 169.03 | 5.62 | 8.30 | 9.92 |
| POST /api/evaluate | 8 | 1200 | 0 | 429.37 | 8.00 | 70.95 | 75.88 |
| POST /api/evaluate | 16 | 1200 | 0 | 403.08 | 14.96 | 85.34 | 89.50 |

历史项目有 6 条模拟记录。离线评测每次提交 [18 道题](../examples/demo.json)，不保存结果。每个接口先预热 100 次，再按并发 1、8、16 顺序运行。固定数量的客户端完成一次请求就立即发起下一次。延迟包括接收和解析 JSON，百分位取排序后的最近秩。HTTP 非 200、超时 10 秒、响应无法解析、题数或列表结构不符合预期均计失败。

共 10,800 次计时请求，失败 0 次。在这轮测试中，两个接口在并发 8 时吞吐量最高。并发进一步升到 16 时，吞吐量下降且尾延迟升高。单次短测只能用来复现实验条件和对比版本，不能推算长期容量、海量数据查询、外部 RAG 或模型调用性能。

## 复现

请在全新的源码目录、独立终端和空闲端口 18091 上运行，避免复用已有环境的凭据或数据卷。需要 Node.js 20+ 和[团队版构建环境](team.md)。验收脚本会写入模拟账号、项目和实验，并注销测试管理员的全部会话。压测脚本会给空的默认项目导入示例历史。两个脚本都只访问本机 18091。

```bash
export COMPOSE_PROJECT_NAME=ragdiff-qa-v1 RAGDIFF_RELEASE_PORT=18091
sh release.sh
export RAGDIFF_TEST_ADMIN_PASSWORD="$(sed -n 's/^RAGDIFF_ADMIN_PASSWORD=//p' .env.release)"
node scripts/team-smoke.cjs
node scripts/load-test.cjs
docker compose --env-file .env.release -f compose.release.yaml stop
unset RAGDIFF_TEST_ADMIN_PASSWORD COMPOSE_PROJECT_NAME RAGDIFF_RELEASE_PORT
```

Windows PowerShell 可使用以下命令。

```powershell
$env:COMPOSE_PROJECT_NAME='ragdiff-qa-v1'
$env:RAGDIFF_RELEASE_PORT='18091'
.\release.ps1
$env:RAGDIFF_TEST_ADMIN_PASSWORD=(Get-Content .env.release | Where-Object { $_.StartsWith('RAGDIFF_ADMIN_PASSWORD=') }).Split('=',2)[1]
node scripts/team-smoke.cjs
node scripts/load-test.cjs
docker compose --env-file .env.release -f compose.release.yaml stop
Remove-Item Env:RAGDIFF_TEST_ADMIN_PASSWORD, Env:COMPOSE_PROJECT_NAME, Env:RAGDIFF_RELEASE_PORT
```

完整报告写到 `reports/load-test.json`。CI 用 `--quick` 执行每接口 4 次预热和 20 次请求，只检查可用性。前端验证可在单人版 8080 启动后运行 `node scripts/ui-smoke.cjs`，默认使用 Playwright 的 Chromium。

重新录制截图和演示时，请在**另一个空白团队环境**中使用端口 18091，设置测试管理员变量后直接运行 `node scripts/record-demo.cjs`。本脚本要求只有默认项目，会写入模拟实验和题集、取消并补跑一个演示批次、覆盖 docs 下的演示图。请勿与上述权限验收环境混用。需要 Playwright、Chromium 和 sharp。只使用模拟数据，录制后检查截图再发布。
