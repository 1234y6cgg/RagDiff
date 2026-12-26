# 团队版部署与权限

[返回首页](../README.md) · [架构图](architecture.svg) · [压测与验收](performance.md)

## 一键启动

准备 JDK 17、运行中的 Docker 和 Compose v2。首次构建会下载 Maven 依赖和容器镜像。Windows 在仓库根目录运行 `.\release.ps1`。Linux 和 macOS 准备 OpenSSL 后运行 `sh release.sh`。脚本会构建 JAR、创建本机凭据、启动三个服务并等待健康检查。已有构建产物时，可把 JAR 放到 `target/ragdiff.jar`，运行 `.\release.ps1 -UseJar` 或 `sh release.sh --use-jar` 跳过 Maven 构建。

1. 打开[账号页](http://127.0.0.1:18090/account.html)，用 `admin` 和根目录 `.env.release` 的 `RAGDIFF_ADMIN_PASSWORD` 登录。请勿把文件、容器环境变量或 Swagger 登录响应发到公开仓库。
2. 首次登录后修改密码，再次登录。设置文件里的密码只在空库初始化时生效。更新文件不会重置数据库密码或已有账号密码。
3. 新建工作空间，系统会自动创建默认项目。选定项目后，添加成员并指定角色。新账号需要初始密码，已有账号只填用户名和角色。
4. 切换项目，打开实验历史检查项目名称及数据。可在一个项目导入演示历史，再切换到另一个空项目验证隔离。

![团队登录](login.png)

![工作空间、项目切换与成员授权](team.png)

默认通过 `127.0.0.1:18090` 访问。要改端口，在启动前设置环境变量 `RAGDIFF_RELEASE_PORT`。MySQL 和 Redis 仅在 Compose 网络内开放，数据保存在命名卷。下列命令依次用于查看状态、停止服务和恢复运行。

```bash
docker compose --env-file .env.release -f compose.release.yaml ps
docker compose --env-file .env.release -f compose.release.yaml stop
docker compose --env-file .env.release -f compose.release.yaml up -d --wait
```

备份数据库、命名卷以及凭据，分别保管。不要对有用的实例执行 `down -v`。源码更新后重新运行发布脚本。部署脚本跳过测试，发布前请单独运行 `sh mvnw clean verify` 或 `.\mvnw.cmd clean verify`，数据库和队列测试环境见 [CI](../.github/workflows/ci.yml)。

## 谁能做什么

| 项目内操作 | VIEWER | EDITOR | ADMIN |
| --- | :---: | :---: | :---: |
| 查看项目数据、历史、费用、诊断 | ✓ | ✓ | ✓ |
| 即时离线评分，不保存 | ✓ | ✓ | ✓ |
| 保存实验、维护题集、调用模型和提交批次、配置监控 | — | ✓ | ✓ |
| 查看成员、授予角色、移除成员 | — | — | ✓ |

站点管理员可创建工作空间，空间所有者可创建项目。项目管理员不能修改自己或空间所有者的成员关系。授权只在选中的项目生效，同一账号可以在不同项目担任不同角色。移除成员后，下一次项目请求会重新检查成员关系。已入队任务仍属于原项目。

工作空间是项目的上级，数据按项目做逻辑隔离。实验、任务、幂等键、数据集与版本、用量统计和监控都沿项目边界查询。后台工作线程和定时任务恢复对应项目，执行后清理上下文。服务共用数据库和 Redis，RAG、模型、Webhook 配置也由部署统一管理。不同组织若需要独立的密钥、网络和数据库，应分别部署。启用外部接口前核对允许发送的数据和费用预算，具体变量见 [Compose](../compose.release.yaml)。

## 从 Swagger 调用 API

访问 [Swagger UI](http://127.0.0.1:18090/swagger-ui/index.html) 或下载 [OpenAPI JSON](http://127.0.0.1:18090/v3/api-docs)。在 `POST /api/auth/login` 提交 `username` 和 `password`。从结果中复制 `token` 和 `profile.projects` 中有权访问的 `id`。点击 **Authorize**，Bearer 栏仅填令牌，项目栏填项目编号。尝试 `GET /api/history`。

已将令牌和项目编号分别保存在终端变量 `TOKEN` 和 `PROJECT_ID` 时，可在仓库根目录调用以下接口。

```bash
curl -fsS http://127.0.0.1:18090/api/evaluate \
  -H "Authorization: Bearer $TOKEN" \
  -H "X-Project-Id: $PROJECT_ID" \
  -H "Content-Type: application/json" --data-binary @examples/demo.json
```

- `GET /api/auth/status` 和登录无需身份。`GET /api/auth/me` 可刷新项目清单。业务接口和成员管理需要项目头。缺少项目编号返回 400，身份无效返回 401，项目或角色无权访问返回 403。
- `PUT /api/auth/members` 接受 `username`、`role` 及仅创建账号时提供的 `initialPassword`。`DELETE /api/auth/members/{userId}` 解除本项目授权。
- `PUT /api/auth/password` 接受 `current` 和 `replacement`。改密或 `POST /api/auth/logout` 会撤销该账号的所有会话。

## 运行边界与迁移

团队模式需要 `RAGDIFF_AUTH=team`、MySQL、Redis，以及由至少 32 个随机字节编码得到的 Base64 密钥 `RAGDIFF_JWT_SECRET`。登录密码长度为 12 至 128 个字符。密码使用随机盐和 PBKDF2-HMAC-SHA256，迭代 600,000 次。JWT 有效期一小时，固定 HS256，校验签发方、受众、过期时间和账号版本。设计参考 [OWASP 密码存储指南](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)与 [JWT BCP](https://www.rfc-editor.org/rfc/rfc8725.html)。

浏览器把令牌和项目选择放在当前标签页的 `sessionStorage`。登录限流按应用实例和来源 IP 计数，每分钟最多 15 次，反向代理可能使多个用户共享限额。对外提供访问前需部署 HTTPS、限制文档和管理入口、配置代理限流与备份，并审查外部服务权限。默认部署为单实例。

直接执行 `java -jar target/ragdiff.jar` 进入本机单人模式，默认 8080，无登录。CLI 面向受信任的操作者，不经过 HTTP 权限层，数据库凭据仅限运维人员掌握。旧版 `compose.yaml` 和团队版各有自己的卷。新部署不会自动复制旧实验。若选择复用旧库，请先停写、备份并在副本演练。启动时会为旧记录补上项目编号 1，初始化团队账号后，单人 Web 模式拒绝连接该库。回退时恢复升级前备份。
