# dsh-app-runtime

独立的 Java/GraalJS 业务执行器与多租户控制平台，供 DSH 中 AI 生成的应用运行业务函数。目前完成 P0/P1、P2 数据资源与同步 JS 事务 SDK，以及 AI 原生应用平台 M1–M4 的运行时部分（修订、函数试运行与诊断；表结构迁移、查询扩展、ctx.decimal / ctx.time；dev 数据读写；一个应用一个可读命名的 schema，没有平台终端用户；发布到 prod、回滚与只接受 DSH 服务身份的 prod 调用）。DSH 插件侧在 gooci-dsh-plugins 的 `gooci-dsh-app-studio-plugin`；不复用、不依赖 apix，也不通过 apix 转发请求。

AI 后续生成普通 HTML/CSS/JavaScript 静态页面，页面通过平台 API 调用业务函数。这里先实现运行时基础与授权边界，不采用配置驱动的页面渲染方式。

## 当前模块

| 模块 | 责任 | 进程边界 |
| --- | --- | --- |
| `runtime-contract` | 开发者身份、请求上下文、应用与数据模型、错误协议 | 共享纯 Java 契约 |
| `runtime-control` | Flyway、主体映射、租户成员、应用授权、JWT 防重放、应用修订与环境指针 | API 进程 |
| `runtime-api` | Token exchange、验签、HTTP 权限校验与管理接口 | 独立 Spring Boot 服务 |
| `runtime-engine-graal` | ESM 执行、受限宿主桥、UNTRUSTED isolate、资源预算 | 仅 Worker 进程 |
| `runtime-worker` | 单次任务 CLI；`--dispatch` 模式校验签名信封后执行一次函数 | 独立 JVM，可强制终止 |
| `runtime-migration` | 数据源密钥托管、应用 schema 与角色初始化、资源目录、受控建表与迁移、dev 数据 | 管理 API 进程 |
| `runtime-dispatcher` | 函数调用鉴权、签名执行信封、一次性 Worker 调度与并发配额 | API 进程，不加载 GraalJS |
| `runtime-persistence-pg` | 受限 DML 连接池、CRUD、字段权限与本地事务 | API CRUD / Worker 宿主 |
| `runtime-sdk` | 同步 JS 数据能力桥与事务执行器 | Worker 进程 |

`runtime-api` 与 `runtime-dispatcher` 不依赖执行引擎；函数调用由 dispatcher 启动独立 Worker JVM 完成。Worker 提供 `ctx.db`、`ctx.tx`、`ctx.decimal`、`ctx.time`、`ctx.log`、`ctx.fail(code, message)`，没有平台终端用户（无 `ctx.user`）；JS 没有 JDBC、网络或文件 API。平台只执行已登记修订中的函数，没有公共 eval 接口。预热 Worker 在接收首次调用前初始化密码散列提供者，避免 Linux 首次加载 JCE 计入应用的 CPU 配额；PBKDF2 迭代数和每次调用的资源上限不变。

## 环境与版本

- Java 编译目标 **21**（`maven.compiler.release`），可在 JDK 21–25 上构建和运行；开发脚本默认使用工具缓存中的 JDK 25.0.5。Maven Wrapper **3.9.11**（发行包校验和已固定）。
- Spring Boot **4.1.2**，GraalJS Community Isolate **25.4.4.1.1**。
- 已适配 macOS arm64 与 Linux amd64；原生 isolate 依赖按构建平台选择，JAR 不可跨这两个平台直接复制使用。
- PostgreSQL 使用指定远程服务上的独立数据库：`192.168.0.223:5432/gooci_dsh_apps`（控制表 `dsh_runtime_control` 与各应用的 schema `<租户编码>_<应用编码>_<环境>` 都在这里），JDBC 带 `stringtype=unspecified`。运行时与 AIOS 的 `aios_v2026` 完全隔离，不读写该库。
- 不需要、不安装、不启动本机 PostgreSQL。测试也不使用 PostgreSQL 容器。

通常设置 `JAVA_HOME` 指向 JDK 21 或 25。开发脚本也能使用本机工具缓存下的 JDK，不修改系统 Java 设置。首次 Maven 构建需要下载较大的 GraalJS 原生依赖。

## 构建和真实数据库验证

```bash
# 所有命令从仓库根目录执行。
./scripts/mvn.sh -B -ntp package

# 配置远程凭据；文件中的密码需要自行填写。
cp .env.example .env
chmod 600 .env
set -a
source .env
set +a

# 完整验收：包含真实远程 PG / HTTP 集成测试。
./scripts/verify-remote.sh
```

普通 `package` 未设置 `DSH_REMOTE_PG_TESTS=true` 时跳过数据库测试。`verify-remote.sh` 强制开启它们，并要求显式提供数据库密码。测试使用唯一 `dsh_rt_test_*` schema 和角色，结束只清理自己创建的资源；不会写已有业务表。P2 测试账户需要创建、删除测试 schema/角色以及切换到所创建 owner 角色的权限。

## 运行 P0 业务函数

```bash
./scripts/run-worker.sh \
  --tenant tenant-demo --app app-demo --environment dev \
  --module examples/p0/sum.mjs <<'JSON'
{"input":{"left":20,"right":22}}
JSON
```

成功输出一条 JSON，包含 `status: SUCCEEDED`、`sandbox: UNTRUSTED` 和 `result: {sum: 42}`。代码文件与租户身份由可信启动器选择，stdin 只能传业务输入。每次调用使用新 isolate；不支持 Node.js、npm、Promise 或任意模块导入。Worker 启动、输入读取及强制终止由外部 supervisor 限时，P0 已用独立进程测试验证这条边界。

完整协议、资源预算和失败码见 [Worker 说明](runtime-worker/README.md)。P2 数据管理、CRUD 与事务函数使用见 [P2 操作说明](docs/p2-data-sdk.md)。

## 启动管理与数据 API

```bash
# 显式生成三套开发 RSA 密钥、数据加密主密钥及本地配置；均在 git 忽略目录。
./scripts/prepare-dev.sh

# 先加载上述 .env，再运行；默认 http://localhost:8080。
./scripts/run-api.sh
```

第一次启动会在远程 `dsh_runtime_control` 中迁移平台表。可用 `DSH_CONTROL_SCHEMA` 指定其他独立 schema。签名私钥、数据库密码都不进入代码；缺少签名配置时服务拒绝启动。

另开终端使用开发客户端。它模拟 DSH 服务签名和已认证用户的主体签名，换取短期访问令牌后调用 API，不把令牌输出到终端。

```bash
# Alice 的租户列表。
./scripts/dev-client.py

# 新建租户，保存返回的 id 作为 tenantId。
./scripts/dev-client.py /v1/tenants --method POST --data '{"name":"研发团队","code":"rd"}'

# 用真实 tenantId 替换占位值；创建应用。
./scripts/dev-client.py /v1/tenants/TENANT_ID/apps \
  --tenant-id TENANT_ID --method POST --data '{"name":"工单应用","code":"tickets"}'

# 用应用返回的 id 作为 appId，获得限制到该应用的身份。
./scripts/dev-client.py /v1/tenants/TENANT_ID/apps/APP_ID \
  --tenant-id TENANT_ID --app-id APP_ID

# 查看另一个已验证开发用户对应的平台 principalId，用于成员授权。
./scripts/dev-client.py --subject developer-bob --identity
```

开发客户端和开发私钥仅供本地联调。正式 DSH 接入时由可信服务持有服务私钥，由已认证主体签发方持有主体私钥；静态网页只接触短期、受限的访问凭据。当前浏览器登录/BFF 接入留待后续插件阶段。

管理接口、请求体、错误与 OAuth 参数见 [OpenAPI](runtime-api/src/main/resources/openapi.yml)。身份、隔离和事务细节见 [架构说明](docs/architecture.md)。

## M1：应用修订与函数试运行

`prepare-dev.sh` 会生成缺失的 `.local/application-dispatch.yml`（macOS 上 Worker 运行在拒绝网络的 `sandbox-exec` 中；信封不再需要密钥对），`run-api.sh` 自动加载并让 Worker 使用同一个 JDK。先执行 `./scripts/mvn.sh -B -ntp package -DskipTests` 生成 Worker 的 `-exec.jar`。

DSH 插件（或开发客户端）的典型顺序：创建租户与应用（各带编码）→ 绑定 dev 数据源并建表 → `POST .../envs/dev/revisions` 提交 app.json 与函数源码 → `POST .../envs/dev/functions/{name}:run` 试运行（默认回滚）。结果包含函数返回值、日志、数据操作轨迹、带文件与行号的诊断和耗时。详见 [M1 说明](docs/m1-functions.md) 与 [OpenAPI](runtime-api/src/main/resources/openapi-apps.yml)。

## M2：维护表

实体定义支持 DATE、ENUM、REF（外键）、索引、显示名和最多 100 个字段，系统字段为 `id`、`version`、`created_at`、`updated_at`。`POST .../envs/dev/schema:plan` 提交完整目标实体集合，返回分为 SAFE / DATA_CHECK / APPROVAL 的步骤和数据检查结果；`POST .../schema:apply` 在一个目标库事务中执行，实体重命名即表重命名，重命名与废弃不丢数据，物理删除需在之后的版本中显式 `purge`。`GET .../schema` 导出当前定义，`GET .../schema/types.d.ts` 生成 TypeScript 声明。查询支持 and/or 嵌套、模糊匹配、BETWEEN、总数、计数、分组聚合与 REF 展开；函数新增 `ctx.decimal`、`ctx.time`，试运行可带 `seed`。`POST …/envs/dev/data/{entity}:query` 与 `…/envs/dev/data:seed` 查询或写入 dev 数据，`page: true` 时按 app.json 的 `pageRead` 检查，供预览中页面的 `app.query` 使用。详见 [M2 说明](docs/m2-schema.md)。

## M4：发布与 prod 调用

`POST …/envs/prod/publish:plan` 以当前 dev 修订和页面文件清单生成不可变的发布计划：prod 表结构迁移（目标为 dev 当前定义，dev 中的重命名在 prod 中仍是重命名，按 prod 数据检查）、函数与页面差异；`POST …/publish:apply` 带 `confirm: true` 执行，生成递增编号的发布并切换 prod 指针。`rollback:plan` 恢复较早发布的函数与页面（表结构不回退）。prod 的 `functions/{name}:call` 与 `data/{entity}:query` 只接受 DSH 服务令牌（`client_credentials`，作用域 `publish:call`，限定一个应用），只返回结果、错误码、业务提示与执行 ID。详见 [M4 说明](docs/m4-publishing.md)。

## 交付边界与后续步骤

P0/P1 历史验收见 [P0/P1 记录](docs/verification.md)，P2 验收见 [P2 验收](docs/p2-verification.md)，M1 验收与延迟测量见 [M1 验收](docs/m1-verification.md)，M2 验收（含 2026-10-30 dev 数据接口与插件侧补充）见 [M2 验收](docs/m2-verification.md)，M3 结构调整见 [M3 验收](docs/m3-verification.md)，M4 发布见 [M4 验收](docs/m4-verification.md)。数据源管理、应用 schema 隔离、受控建表与迁移、CRUD、字段权限、同步业务事务 SDK 已可用。P2 HTTP 契约见 [数据 API](runtime-api/src/main/resources/openapi-data.yml)，订单事务示例见 [create-order.mjs](examples/p2/create-order.mjs)。

后续按 [AI 原生应用平台设计](docs/ai-native-app-plan.md)（第二版：本仓库只提供 JS 运行时与数据库建模/修改，不提供终端用户、登录与网关）第 12 节推进：

1. ~~**M3 结构调整**~~（已完成）：一个应用一个 schema、可读命名；删除测试用户、角色、`_users`、OWNER 行策略等终端用户相关实现。
2. ~~**M4 发布链接与应用管理**~~（已完成）：prod 迁移与发布、回滚、prod 调用接口（仅 DSH 服务）；DSH 插件提供发布链接与应用管理。
3. **M5 分析与生产化**：执行记录与统计、容量与排队（[设计](docs/m5-capacity.md)：全局数据库并发、最多 1 秒排队与公平出队、共享登录角色与可信数据代理、Worker 无凭据无网络、不绑定应用的多线程 Worker 池已实现，见该文第 13 节；多节点待做）、幂等与提交结果恢复、outbox、监控告警。

生产镜像模板在 `deploy/`；本轮没有完成生产调度、容量评估或完整安全审计。

## 应用模板的密码与会话原语

同步函数 SDK 的 `ctx.crypto` 提供 `hashPassword(password)`、`verifyPassword(password, hash)`、`randomToken()`、`sha256(value)`。密码使用 PBKDF2-HMAC-SHA256 / 600000 次 / 16 字节随机盐 / 32 字节派生值，密码长度 12–128；编码与插件的管理员初始化一致。会话令牌使用 32 字节 SecureRandom，仅返回 URL-safe 字符串。每次执行最多 4 次密码操作、64 次加密辅助调用，不开放任意算法、宿主对象或网络。

账号、角色和会话仍是应用自己的实体；企业中后台模板在插件端初始化并编译授权入口，不把 DSH 开发者身份当作应用终端用户。部署企业模板时必须同时更新运行时 Worker。
