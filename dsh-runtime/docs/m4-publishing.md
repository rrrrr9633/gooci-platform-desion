# M4 发布与 prod 调用

本文说明 [AI 原生应用平台设计](ai-native-app-plan.md) 第 12 节 M4 中由本仓库实现的部分：把 dev 修订发布为 prod 的编号发布、prod 表结构迁移、回滚、发布历史，以及只接受 DSH 服务身份的 prod 函数调用与页面查询。发布链接、页面托管、限流与链接管理在 DSH 插件侧（`gooci-dsh-app-studio-plugin`）。

## 1. 模型

| 概念 | 存放 | 说明 |
| --- | --- | --- |
| 发布计划 `publish_plans` | 控制库 | 不可变；记录目标修订、页面文件清单与摘要、生成时的当前发布（基准）、prod 表结构版本、对齐的 dev 表结构版本、prod 迁移计划（复用 `schema_plans`）、函数与页面差异、提醒；30 分钟有效 |
| 发布 `app_releases` | 控制库 | 每个应用从 1 递增编号；`PUBLISH` 或 `ROLLBACK`（`rollback_of` 指向被恢复的发布）；记录修订、页面清单与摘要、发布后的 prod 表结构版本与对齐的 dev 版本 |
| prod 指针 | `app_environments`（`environment = 'prod'`） | `revision_id` 与 `release_id` 一起切换；dev 行没有 `release_id` |
| 页面文件 | DSH 插件 | 运行时只记录清单（路径、SHA-256、大小）与摘要；内容由插件按摘要保存为不可变快照 |

页面清单规则：至少一个 `.html`；最多 256 个文件、单个 32 MiB、总计 64 MiB；路径相对于 `pages/`，每段为字母、数字或 `_.-`（不以 `.` 开头），类型与插件托管的类型一致，不能位于 `_sdk/`、`__gooci/`；`app.json` 的每个 `pages[].path` 都必须在清单中。摘要是按路径排序后 `路径 TAB sha256 LF` 拼接的 SHA-256。

## 2. 接口

路径前缀 `/v1/tenants/{tenantId}/apps/{appId}/envs/prod`。契约见 [openapi-apps.yml](../runtime-api/src/main/resources/openapi-apps.yml)。

| 方法与路径 | 身份与权限 | 说明 |
| --- | --- | --- |
| `POST /publish:plan` | 开发者，应用 OWNER（`app:manage`） | `{revisionId, pages}`；`revisionId` 必须是当前 dev 修订；需要已绑定 prod 数据 |
| `POST /rollback:plan` | 同上 | `{releaseId}`：恢复该发布的函数与页面，表结构不变 |
| `GET /publish-plans/{planId}` | `app:read` | 读取计划（插件在请求审批前读取） |
| `POST /publish:apply` | 应用 OWNER | `{planId, confirm: true}`；已应用的计划返回其发布 |
| `GET /releases`、`GET /release` | `app:read` | 发布历史（新到旧，最多 100 个）与当前发布；未发布时 404 `not_published` |
| `POST /functions/{name}:call` | 仅 DSH 服务令牌 | `{input}`；执行当前发布的函数并提交 |
| `POST /data/{entity}:query` | 仅 DSH 服务令牌 | `{query}`；只允许发布的 app.json 中 `pageRead: true` 的实体 |

`publish:apply` 的冲突（409，`details.rule`）：`approval_required`（缺少 `confirm: true`）、`plan_expired`、`plan_blocked`、`nothing_to_publish`（内容与当前发布相同且没有迁移）、`plan_stale`（生成计划后 prod 已有新的发布或表结构已变化）。`publish:plan` 的 `revision_stale` 表示 dev 修订已变化。`…/envs/prod/schema:plan` 与 prod 计划的 `schema:apply` 被拒绝（`dev_only`、`publish_only`）：prod 表结构只随发布变化。

## 3. prod 表结构迁移

发布计划的目标是 dev 当前已应用的实体定义；比较对象是 prod 当前的表结构，数据检查使用 prod 数据。

- **重命名保持为重命名**：存储的定义不含 `renamedFrom`。运行时读取“当前发布对齐的 dev 版本”之后应用的 dev 计划（请求与步骤），按顺序追踪每个 prod 实体和字段的名称，为目标定义补上 `renamedFrom`。同一计划内的互换、跨多个版本的连续改名都能还原；只对 prod 中仍然有效的实体和字段补 `renamedFrom`。
- **两阶段收缩**：只 `purge` 在 prod 中已于更早版本废弃、且 dev 中已不存在的实体或字段。dev 在两次发布之间先废弃再 purge 的项，在第一次发布时于 prod 中废弃，下一次发布才物理删除。
- **数据检查**：新增必填字段、设为必填、新增唯一约束等在 prod 数据不满足时阻塞计划（`blocked`，步骤带 `violations`）。处理方式是先发布可空或非唯一的版本，用函数补齐 prod 数据，再发布收紧后的版本。
- **执行**：DDL 在一个目标库事务中执行；随后在同一个控制库事务中写入目录与表结构版本、新发布、prod 指针并把计划标记为已应用。控制库事务失败时，重试同一计划只补写目录而不重复执行 DDL（`_dsh_schema` 标记）。
- **回滚**：只切换函数与页面，表结构不回退。回滚计划的 `warnings` 列出目标发布之后在 prod 中执行过的不兼容步骤（重命名、废弃、删除、类型扩宽等）；旧函数引用已改名的表或字段时，调用以 `DATA` 类错误失败。
- 计划切换前仍在执行的调用继续使用原修订；包含重命名或废弃的发布会在计划中提醒。

## 4. DSH 服务身份与 prod 调用

DSH 插件以 `client_credentials` 申请服务令牌：只有服务断言（`private_key_jwt`，与令牌交换相同的密钥和受众），没有主体断言；必须指定 `tenant_id` 和 `app_id`（应用须存在且有效），作用域只能是 `publish:call`，服务客户端的 `allowed-scopes` 必须包含它。令牌没有主体（`sub = service:<client_id>`，`token_use = service`），每次请求都会复查应用与租户仍有效。

| 令牌 | prod 调用与查询 | 其他接口 |
| --- | --- | --- |
| DSH 服务令牌 | 允许（只限令牌中的应用） | 401：所有开发与管理接口都要求有效主体 |
| 开发者令牌 | 403 `service_only` | 按原有授权 |

prod 调用在一次性 Worker 中执行，信封 `environment = prod`、`channel = publish`、`dryRun = false`，并发配额与 dev 共用。响应只含 `executionId`、`status` 与成功时的 `result`；失败时只给 `error.category`、`error.code`，以及 `BUSINESS`（`ctx.fail`）的提示文本，其他类别使用固定文案（`数据操作失败`、`函数执行超出限制，请稍后重试`、`函数执行失败`）。日志、数据轨迹与源码位置不返回；失败的执行 ID、函数、类别与错误码写入服务端日志，完整执行记录属于 M5。

## 5. 配置

服务客户端需要 `publish:call`：

```yaml
runtime:
  auth:
    clients:
      dsh-local:
        allowed-scopes: [tenant:read, tenant:create, member:read, member:write, app:read, app:create, app:manage, action:execute, datasource:manage, schema:manage, data:read, data:write, publish:call]
```

`./scripts/prepare-dev.sh` 生成的本地配置已包含它，并会把旧版本脚本生成的列表升级。prod 数据绑定与 dev 相同，通过 `POST /v1/tenants/{t}/apps/{a}/bindings`（`environment: prod`）创建，schema 为 `<租户编码>_<应用编码>_prod`。
