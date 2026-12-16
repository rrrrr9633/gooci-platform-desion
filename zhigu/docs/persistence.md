# 持久化接口

这版复用 DSH 的工作区与会话，没有另一套工作区数据库或文件门户。

## 身份域：GoociStore

契约位于 `libs/gooci-dsh-storage/index.d.ts`，当前 `version: 8`。账号插件和组织插件只依赖此异步接口，不导入 SQLite：

- `createAccount` 原子创建用户、组织及成员关系；同租户内重复账号抛出公共 `StoreConflict`，跨租户可重名。
- `bootstrapAdmin` 在事务内检查并初始化唯一超级管理员；`getSuperAdmin` 查询管理员状态。该操作可重复执行，后续启动不重置密码。
- `listUsers` 返回分页的安全摘要，不含密码哈希或登录 token。`updateUser` 在同一事务中变更状态/密码和撤销登录；管理员账号受保护。`changePassword` 使用旧哈希比较后原子更新，支持管理员修改自己的密码。
- `getUser(userId)` 读取全局账号用于密码校验；`findUser(username, tenantId)` 按租户解析账号，省略租户时只解析超级管理员。`getPrincipal` 拒绝禁用账号或缺失的有效成员关系。
- `listLoginTenants` 返回登录选择器需要的正常租户 ID 与名称；`listTenants(userId)` 查询该全局账号已有的成员关系。
- `putSession` / `getSession` / `deleteSession` / `deleteExpiredSessions` 管理登录会话。只保存随机 token 的 SHA-256 摘要；查询同时校验有效期、用户状态及成员关系。
- `consumeLoginAttempt` 原子累加固定窗口计数；`clearLoginAttempts` 清理成功登录的账号计数。
- `close` 释放数据库资源。

租户成员通过角色使用已授权的不可变方案，运行隔离键为 `(tenantId,userId)`。账号可以属于多个租户，登录或切换时验证所选成员关系。RBAC 表、迁移规则、凭证加密和接口见 [多租户 RBAC](tenant-rbac.md)。

SQLite provider 在 `packages/gooci-dsh-storage-sqlite-plugin`，通过 `ctx.provide('goociStore', store)` 发布服务，通过 Cordis effect 关闭。`node:sqlite` 的本地实现使用同步事务，但公共方法保持 Promise，允许未来使用真正异步的 PostgreSQL 驱动。数据库启用外键、WAL、busy_timeout，文件权限为 0600。

SQLite schema version 为 12；旧版原型的 v1 数据库升级保留用户、组织、登录等数据，也保留旧 workspaces 表以避免破坏既有数据，但新实现完全不读取该表。旧原型的工作区目录不会自动导入原生 DSH；新原生运行环境在 `gooci/users/<userId>/` 中初始化。接口 v2 已移除旧原型的工作区 CRUD 方法。v3 增加 users.role（user / superadmin），原有账号默认保持普通用户；唯一约束保证最多一个超级管理员。v4 增加租户角色、资源授权与业务方案。v5 将登录名唯一性从全局账号转到成员关系的 `(tenant_id, login_name)`（不区分大小写），允许不同租户独立创建同名账号；平台管理员使用独立登录入口。升级保留全局账号 UUID、密码和现有成员、会话、权限及凭证，事务提交前校验所有外键。初始化不会提升同名租户账号，而是创建独立的超级管理员身份。

实现 PostgreSQL 时：

1. 在 `packages/gooci-dsh-storage-pg-plugin/` 实现同一接口、事务和迁移。
2. 在新 provider 上运行 `tests/persistence-contract.mjs` 的共享契约。
3. 用组合 patch 禁用 `gooci-storage`，插入新的 provider。不能靠同 id 改 name 来替换实现；DSH patch 中 name 是守卫条件。
4. 保留 `gooci-auth` 和 `gooci-multi-tenant` 的 `goociStore` 依赖，无须重写登录和组织逻辑。

## DSH 原生域

个人运行环境使用 DSH 自带 `storage-domain` 服务，其 `backend: sqlite` 指向上游 `@deepseek-ai/dsh-storage-sqlite`。每个租户成员独享 `dsh/domains.sqlite`，原生 WorkspaceRegistry 和 SessionProjectionCache 使用这里的数据。

原生会话的权威日志仍由 `@deepseek-ai/dsh-session-persistence-jsonl` 管理，按原生 Session 格式持久化。投影缓存仅用于快速列表读取，不能替代会话日志。组合将投影缓存配置为每个事件写入，减少刚改名就退出时的冷列表滞后；高吞吐部署可评估 DSH 自身的写入频率配置。

如要把原生工作区元数据迁移到 PostgreSQL，需要另行实现 DSH `StorageBackend` 接口并在个人组合中替换 backend。若还要迁移 Session 权威日志，则需要实现 DSH `SessionPersistence` / `SessionHandle` 契约、检查点及格式迁移。仅替换 GoociStore 不会将 DSH 所有数据自动移入 PG。

文件、附件和工作目录保留原生文件系统行为。备份、恢复或未来迁移必须同时考虑身份库、各个人 DSH_HOME 和工作目录。

SQLite schema v6 新增 `mcp_connections(resource_id,tenant_id,headers)`，保存 MCP 所有权与加密默认请求头。租户覆盖请求头存于既有绑定配置中，使用同一 AES-256-GCM 密钥加密；管理接口仅返回配置状态，不返回密文或明文。GoociStore 接口仍为 v5，并增加 `mcpAccess` 权限查询。迁移在单一事务内完成，不改变账号、成员、方案和原生会话。

SQLite schema v7 为 `resources` 增加 `description` 与 `description_manual`，在迁移中回填内置工具和预设的中文用途说明。MCP 发现更新自动描述时尊重手工编辑标记（包括手工清空）；旧调用方省略描述字段会保留现有内容。描述与资源配置、修订号和方案快照分离，更新描述不改变授权范围，GoociStore 接口保持 v5。


SQLite schema v8 增加通用分析控制面：数据源及其不可变版本、元数据快照、数据集及其版本、大屏及其版本、数据绑定、ACL、校验报告、发布记录、分析检查点/事件、查询审计和幂等操作记录。v8 曾将 `resources.kind` 扩展为 `data-source`（v9 已移除这层重复登记）；`role_solution_capabilities` 独立保存每个角色对精确方案版本的分析操作能力，撤销角色的方案使用权会同时清理这些能力。

`GoociStore` 契约升级至 v6；SQLite provider 另外提供 `goociAnalyticsStore` 服务（仓库版本 1）。宿主分析服务通过此仓库读写控制面，业务 MCP 中的原始表数据不会导入账号数据库。数据集只保存 SQL、参数声明、口径和输出结构，查询结果只进入有界内存缓存；查询审计不保存原始 SQL 参数、业务行和凭证明文。运行中检查点在服务重启后标记为 `interrupted`，可从工作台查看并续做。

v8 迁移在 provider 的原有事务内执行，保留用户、成员、会话、角色、旧方案版本和 MCP 加密配置，并在提交前检查外键。新增分析工具仅登记为资源，不自动授予旧角色或修改旧方案。产物草稿/发布指针独立，保存草稿不会覆盖当前发布版本。分享、版本写入与业务审计在同一事务内保存；版本冲突返回 409。

SQLite schema v9 将数据源收回大屏插件内部：`analytics_sources` 不再持有通用资源外键，`resources.kind` 恢复为预设、MCP 和工具。旧方案 analytics v1 的 `resourceId` 引用转换为 v2 的 `sourceId`，保留全部源版本、方案版本、数据集、产物和会话绑定 ID；旧资源描述也迁入内部源表。旧资源停用或租户源授权已撤销时，迁移后的数据源保持停用，避免恢复访问。转换引用、清理重复资源和授权、重建表在同一事务内完成，提交前验证外键，重启不会重复迁移。

数据源的配置、停用及版本管理只通过 AI 大屏接口；通用资源管理和租户资源授权只管理其依赖的 MCP 与工具。停用数据源不影响 MCP 及其他插件，撤销底层 MCP/工具授权仍使分析方案和查询不可用。分析方案不能跨租户直接复制内部源引用，目标租户须在应用内配置自己的源。

SQLite schema v12 直接初始化接入应用、外部身份、一次性票据、嵌入会话关联和应用内原生会话绑定。用户字段 local_login_enabled 控制本地密码登录，自动注册用户关闭密码登录。契约 v8 提供 integrations 仓库和 Principal.integration。接入应用使用管理员输入的 Client ID，并通过不区分大小写的唯一索引约束；secret_hash 与 secret_encrypted 均必填，创建或更新密钥时一起写入。密钥使用已有 gooci/credential.key 做 AES-256-GCM 加密。超管可随时读取，列表不返回密钥；审计只记录操作与应用 ID。接入功能是开发版本，不提供历史接入库迁移或认证补齐路径。备份与恢复应包含数据库及凭证加密密钥。详见 [第三方接入](third-party-integration.md)。
