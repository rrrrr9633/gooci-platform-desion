# AI 原生应用平台设计（草案 第二版）

> 状态：草案，2026-10-28 初稿；2026-10-29 补充数据模型归属，完成 M0、M1 与 M2 的运行时部分（见 [M1 说明](m1-functions.md)、[M2 说明](m2-schema.md)）；2026-10-30 完成 M1、M2 的插件侧（gooci-dsh-plugins 的 `gooci-dsh-app-studio-plugin`）。**2026-10-30 按用户要求调整设计方向（第二版）**：平台只提供“AI 生成应用的基础环境”，不再提供终端用户、登录、角色和应用网关。第 2 节为已确认的决策。2026-10-30 完成 M3，2026-11-02 完成 M4（发布、回滚、prod 调用与发布链接，见 [M4 说明](m4-publishing.md) 与 [M4 验收](m4-verification.md)）；M5 尚未实施。

本文说明如何在 DSH 中让 AI 建表与维护表、编写业务函数和页面，并由本仓库执行函数、管理数据库。它在 [架构说明](architecture.md) 和 [P2 数据资源与事务 SDK](p2-data-sdk.md) 的基础上补充 P3 之后的目标，并调整 [README](../README.md) 中“下一阶段”的推进顺序。

### 第二版的变化（2026-10-30）

| 主题 | 初稿 | 第二版 |
| --- | --- | --- |
| 平台定位 | 平台托管并对外提供带登录的独立应用 | 平台是 AI 生成应用的基础环境：数据库与业务脚本能力，加上应用管理、发布链接与分析 |
| 终端用户 | 平台内置用户表、固定登录、按“应用 + 角色”授权，dev 测试用户 | 平台不提供。应用可以不需要用户；需要时（包括接入 DSH 现有用户体系）属于应用内部业务 |
| 网关 | 本仓库新建 `runtime-gateway` 托管页面与登录 | 不建设。发布链接由 DSH 插件提供，函数调用经插件转发到本仓库 |
| 数据库组织 | 一个租户一个业务 schema，表名哈希化 | 一个应用每个环境一个 schema，名称可读，表名即实体名 |
| 数据库 | 与 AIOS 共用 `aios_v2026` | 独立库 `gooci_dsh_apps` |

## 1. 目标与范围

目标是做一个 **AI 生成应用的基础环境**：AI 在 DSH 会话中生成和修改一个可自由设计的 Web 应用，平台提供它运行所需的数据库和复杂业务脚本能力，以及应用的管理、发布与分析。

| 部分 | 位置 | 提供 |
| --- | --- | --- |
| 应用运行时 | 本仓库 `dsh-app-runtime` | **JS 运行时**：沙箱中执行同步业务函数，事务化数据 SDK，试运行与诊断；**数据库建模与修改**：实体定义、迁移计划、受控 DDL、类型文件，每个应用独立 schema |
| 应用插件 | gooci-dsh-plugins 的 `gooci-dsh-app-studio-plugin` | **「AI原生应用开发助手」预设**：AI 生成与修改应用的工具与说明；**应用管理**：当前租户下有哪些应用；**发布链接**：托管已发布的页面并转发函数调用；**应用分析**：执行记录与统计 |

AI 完成一个应用的过程：定义和修改数据表 → 编写同步 JS 业务函数 → 编写零构建静态页面 → 在 dev 试运行、测试和预览 → 经审批发布到 prod，得到发布链接。

**不在范围**：终端用户账号、登录、会话、角色授权（应用需要时自行实现）；独立应用网关；读取 MOM 等现有业务数据；报表（需要统计时用页面 + 函数实现）；跨数据源事务；异步 JS 与 npm 依赖。

## 2. 已确定的决策

| 主题 | 决策 |
| --- | --- |
| 分工 | 本仓库只提供 JS 运行时与数据库建模/修改能力；预设、应用管理、发布链接、分析在 DSH 插件侧 |
| 终端用户 | 平台不提供终端用户、登录与角色。应用不一定需要用户；需要用户或接入 DSH 现有用户体系时，由应用用自己的表、函数和页面实现 |
| 网关 | 不建设独立网关；已发布应用通过 DSH 插件的发布链接访问 |
| 平台身份 | 只有开发与管理身份：DSH 用户经现有令牌交换获得本仓库的短期令牌（P1），按 DSH 租户与应用授权使用 |
| 数据库 | 独立库 `gooci_dsh_apps`，与 AIOS 的 `aios_v2026` 完全隔离 |
| 数据库组织 | 固定的平台 schema `dsh_runtime_control` 保存租户、应用目录等平台信息；每个应用每个环境一个 schema，名称可读，表名即实体名（第 6.0 节） |
| 数据来源 | 只用本平台自建表，不接入 MOM |
| 页面技术 | Preact + htm 零构建组件套件，视觉对齐 aios-ui |
| 报表 | 不单独建设 |
| 数据模型 | 定义格式、校验、迁移计划、DDL 与版本由本仓库负责；DSH 插件只编辑期望状态、编排工具与审批，见第 4.4 节 |
| 部署 | 不使用 Kubernetes；dev / prod 是应用的数据与版本环境，不是部署基础设施 |

## 3. 基础

M0 时评估并保留、后续阶段继续遵守的约束：

- **执行沙箱**：`SandboxPolicy.UNTRUSTED`、独立 isolate、CPU/堆/语句/墙钟预算，无降级路径；Worker 可被强制终止。不提供公共 eval 接口，只执行已登记修订中的函数。
- **数据隔离**：每个应用每个环境一个无特权运行角色，精确列授权；脚本不接触 SQL、连接、物理名和凭据。M5 起（已实现）运行角色不能登录，由 API 进程中的可信数据代理用共享登录角色逐事务 `SET LOCAL ROLE` 切换，Worker 不持有口令和连接（[M5 容量与排队设计](m5-capacity.md) 第 4 节）。
- **事务语义**：一个函数调用一个事务，失败状态锁存；提供 `updateIfVersion`、`decrementIfEnough`；提交中断返回 `COMMIT_UNKNOWN`。
- **开发者身份**：服务 JWT + 主体 JWT 换取短期令牌，每次请求复查授权。

复用 gooci-dsh-plugins 中两个已验证的模式：

- **静态项目**（AI 大屏，见该仓库 `docs/dashboard-presentation.md`）：AI 用原生文件工具编辑会话工作区中的项目文件，平台保存内容寻址快照、发布固定快照；页面在沙箱 iframe 中运行，数据经 MessageChannel 传递。分享链接的做法同样用于应用的发布链接。
- **变更审批**（MOM 低代码，见 `packages/gooci-dsh-lowcode-plugin`）：先生成不可变草稿与差异，经 DSH 原生审批后执行并回读核对；结果不确定时不盲目重试。

## 4. 总体架构

### 4.1 身份

平台只有一种身份：**开发与管理者**，即 DSH 租户中使用「AI原生应用开发助手」的成员，以及管理应用和发布链接的人。他们通过 DSH 登录，插件经 P1 令牌交换以其身份调用本仓库，权限按 DSH 租户成员关系与应用授权（OWNER / EDITOR / VIEWER）判断。

已发布应用的访问者对平台是匿名的：平台只认发布链接本身（第 9.2 节）。应用若需要区分访问者，在应用内部实现。

DSH 租户与本平台租户一一对应。`tenants` 记录 DSH 租户引用与不可修改的租户编码；DSH 插件在令牌交换时确保开发者成员关系存在。

### 4.2 组件

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| `gooci-dsh-app-studio-plugin` | gooci-dsh-plugins | 「AI原生应用开发助手」预设与 AI 工具、应用模板、工作区同步、预览、审批；应用管理、发布链接（页面托管与函数转发）、应用分析；不实现数据模型语义 |
| `runtime-api` | 本仓库 | 开发与管理接口：应用、表结构计划与应用、类型文件、dev 试运行、发布、prod 调用（仅限 DSH 服务）、执行记录 |
| `runtime-contract` | 本仓库 | 实体定义格式及其 JSON Schema |
| `runtime-migration` | 本仓库 | 实体定义校验、版本比较、迁移计划与受控 DDL；应用 schema 与数据库角色 |
| `runtime-control` | 本仓库 | 平台 schema：租户、应用目录、修订与环境指针、表结构版本与迁移计划、发布记录、执行记录 |
| `runtime-dispatcher` | 本仓库 | 签发执行信封、Worker 调度与池化、超时与终止、并发配额 |
| `runtime-worker` / `runtime-sdk` | 本仓库 | 沙箱执行、数据 SDK、诊断 |

只有 Worker 进程加载 GraalJS。本仓库的接口只对 DSH 服务开放，不直接面向公网。

`gooci-dsh-apps-plugin` 是 DSH 内的通用应用中心，app-studio 通过 `goociApps.register` 接入，不把业务逻辑放进应用中心。

### 4.3 开发与发布链路

```mermaid
flowchart LR
    AI[DSH 会话中的 AI<br/>AI原生应用开发助手] -->|原生文件工具| WS[会话工作区 apps/应用编码]
    AI -->|app/schema/fn 工具| PLUGIN[app-studio 插件]
    PREVIEW[DSH 预览 iframe] -->|MessageChannel| PLUGIN
    LINK[发布链接页面] -->|链接范围内的调用| PLUGIN
    PLUGIN -->|开发者令牌：dev| API[runtime-api]
    PLUGIN -->|DSH 服务身份：prod| API
    API --> DISP[runtime-dispatcher]
    DISP --> WORKER[Worker]
    WORKER --> DEV[(应用 dev schema)]
    WORKER --> PROD[(应用 prod schema)]
```

- 开发时，插件以开发者身份调用 dev 接口；预览页面的调用经 MessageChannel 交给插件。
- 发布后，访问者打开发布链接，页面由插件托管；页面的函数调用和只读查询发给插件的链接接口，插件以 DSH 服务身份调用本仓库的 prod 接口。浏览器不持有本仓库的任何凭据。

### 4.4 数据模型的归属

实体定义决定应用 DML 角色的列授权、查询编译和 SDK 字段校验，也是 prod 迁移的依据。迁移计划要读取目标库的现有数据，DDL 凭据也只在本仓库。因此模型的权威放在本仓库，DSH 插件只编辑期望状态、编排工具与审批，不实现模型语义。

| 层 | 位置 | 内容 |
| --- | --- | --- |
| 定义格式 | `runtime-contract` | 实体定义的 Java 契约；同时发布 JSON Schema，供模板和插件引用格式说明 |
| 校验、比较与迁移计划 | `runtime-migration`、`runtime-api` | 校验完整目标定义，与已应用版本比较，生成分类计划，检查现有数据，执行受控 DDL |
| 已应用版本 | `runtime-control` | 表结构版本与迁移计划；可导出当前定义 |
| 执行期约束 | `runtime-persistence-pg`、`runtime-sdk` | 列授权、查询编译、字段校验 |
| 类型文件 | `runtime-api` | 按 SDK 语义生成 `.dsh/types.d.ts`，如 DECIMAL 为字符串、REF 为 UUID |
| 期望状态 | 会话工作区 `schema/*.json` | AI 用原生文件工具编辑 |
| 工具、审批与提示 | app-studio 插件 | 读取文件、调用接口、展示计划与诊断；需审批的变更走 DSH 原生审批；模板提供 AGENTS.md 与示例 |

规则：

- 插件只检查 JSON 语法，不判断字段类型、约束或兼容性，避免两套规则分叉。语义错误由本仓库返回结构化诊断，包含实体、字段、违反的规则和修改提示，插件原样转给 AI。
- 工作区文件是期望状态，平台中的版本是已应用状态。工作区缺少 `schema/` 时，`app_read` 从平台导出当前定义重建。
- 计划接口接收应用的完整实体集合而不是单表增量，才能识别删除、重命名和 REF 依赖。

## 5. 应用工程

应用源码是会话工作区中的普通文件。AI 用原生 read/write/edit/grep 工具修改，平台工具只负责计划、校验、试运行与发布。

```text
apps/<应用编码>/
  AGENTS.md            平台规则、SDK 与示例（模板提供）
  app.json             应用清单：页面、可调用的函数、页面可查询的实体
  schema/*.json        实体定义
  functions/*.mjs      业务函数，同步 ESM，默认导出
  lib/*.mjs            共享模块；同步到平台时与函数打包为单文件
  pages/               零构建页面
  tests/*.json         函数用例
  .dsh/types.d.ts      平台按当前表结构生成，只读
```

`app.json` 示例：

```json
{
  "code": "orders",
  "name": "订单管理",
  "pages": [
    {"path": "index.html", "title": "订单列表"},
    {"path": "approve.html", "title": "订单审批"}
  ],
  "functions": {"createOrder": {}, "approveOrder": {}},
  "entities": {"orders": {"pageRead": true}, "inventory": {"pageRead": true}}
}
```

规则：

- `functions` 列出页面可以调用的函数，每个名称对应 `functions/<名称>.mjs`；未列出的不能被调用。`code` 创建后不可修改，它决定应用 schema 名。
- 页面不能直接写数据；所有写入经由函数，业务规则集中在函数里。
- `entities.<实体>.pageRead: true` 只开放结构化只读查询，仍受字段可读性约束。能打开页面的人（预览时是开发者，发布后是持有链接的访问者）都能构造任意查询读取该实体的全部可读字段。
- 应用内部的访问控制（例如应用自己的登录、审批人）由应用的表、函数和页面实现，平台不解释。

函数用例 `tests/create-order.json`：

```json
{
  "function": "createOrder",
  "seed": {"inventory": [{"sku": "A-1", "available": 5}]},
  "cases": [
    {"name": "库存足够", "input": {"sku": "A-1", "quantity": 2}, "expect": {"status": "SUCCEEDED"}},
    {"name": "库存不足", "input": {"sku": "A-1", "quantity": 9}, "expect": {"status": "FAILED", "code": "INSUFFICIENT_STOCK"}}
  ]
}
```

每个用例在 dev 环境的一个事务中先写入 seed 再执行函数，结束后整体回滚，不留下数据。

## 6. 数据模型

### 6.0 数据库组织

运行时连接独立数据库 `gooci_dsh_apps`（与 AIOS 的 `aios_v2026` 隔离）。库中只有两类 schema：

| schema | 名称 | 内容 |
| --- | --- | --- |
| 平台 schema | 固定为 `dsh_runtime_control` | 平台级公共信息：租户与开发者成员、授权，**租户下有哪些应用**（应用目录与编码），数据源登记，修订与函数，表结构版本与迁移计划，发布记录，执行记录。不放任何应用的业务数据 |
| 应用 schema | `<租户编码>_<应用编码>_<环境>`，例如 `acme_stock_orders_dev` | 一个应用在一个环境中的全部业务表，表名即实体名（`orders`、`inventory`）；另有运行时自己的版本标记表（`_dsh_` 前缀） |

命名规则：

- 全部小写，只含 `[a-z0-9_]`，不超过 63 字节。租户编码 2–16 位小写字母或数字（不含下划线），应用编码沿用 app.json 的 `code`（2–32 位小写字母、数字或连字符），连字符转为下划线；环境为 `dev` 或 `prod`。第一个下划线之前是租户编码，最后一段是环境，因此名称不会歧义。
- 租户编码和应用编码在运行时登记时确定，之后不可修改；schema 名以 `dsh_`、`pg_` 开头或与平台 schema 同名时拒绝。
- 约束与索引按“表 + 列”确定性命名。实体重命名执行 `ALTER TABLE … RENAME`，字段重命名执行 `RENAME COLUMN`。

角色与隔离：

- 每个应用 schema 有一个 owner 角色（NOLOGIN，拥有 schema 与表，迁移 DDL 时切换到它执行）和一个应用 DML 角色。角色名由 schema 名派生，创建前确认不存在。M5 起（已实现）DML 角色为 NOLOGIN，授予 runtime 的共享登录角色（只允许切换、不继承），列授权不变；M5 之前创建的绑定在首次使用时转换（[M5 容量与排队设计](m5-capacity.md) 第 4.3 节）。
- 应用 DML 角色只对本应用 schema 有 USAGE，按列授权；看不到其他应用的 schema。
- REF 只能指向同一应用 schema 内的实体。

生命周期：删除应用时先废弃，再 `DROP SCHEMA … CASCADE`；备份、迁移、清理都以应用 schema 为单位；dev 与 prod 是同一应用的两个 schema，可位于不同数据源。

### 6.1 实体定义

| 项 | 规则 |
| --- | --- |
| 字段数 | 1–100 |
| 类型 | TEXT、INTEGER、DECIMAL、BOOLEAN、UUID、TIMESTAMP、JSON、DATE；ENUM（固定选项与显示名，CHECK 约束）；REF（引用同一应用的实体，生成外键 `ON DELETE RESTRICT` 与索引） |
| 系统字段 | `id`、`version`、`created_at`、`updated_at`，由宿主维护。平台没有用户身份，不再有 `created_by` / `updated_by`；应用需要记录操作人时自行加字段 |
| 索引 | `indexes: [{fields, unique}]`，每表最多 8 个 |
| 列名 | 逻辑名即物理列名，重命名直接执行 `RENAME COLUMN`（元数据操作，数据不丢），不引入映射层 |
| 字段可见性 | `readable` / `writable`：不可读字段不出现在查询结果与页面查询中，不可写字段只能由宿主维护 |

示例：

```json
{
  "name": "orders",
  "label": "订单",
  "fields": [
    {"name": "order_no", "type": "TEXT", "required": true, "unique": true},
    {"name": "customer", "type": "TEXT", "required": true},
    {"name": "inventory", "type": "REF", "target": "inventory", "required": true},
    {"name": "quantity", "type": "INTEGER", "required": true},
    {"name": "amount", "type": "DECIMAL"},
    {"name": "delivery_date", "type": "DATE"},
    {"name": "status", "type": "ENUM", "required": true,
     "options": [{"value": "draft", "label": "草稿"}, {"value": "approved", "label": "已审批"}]}
  ],
  "indexes": [{"fields": ["status", "delivery_date"]}]
}
```

### 6.2 表结构演进

工作区的 `schema/*.json` 是期望状态。`schema_plan` 把应用的全部实体定义提交给 `POST /v1/tenants/{t}/apps/{a}/envs/dev/schema:plan`，由本仓库校验并与 dev 当前版本比较，生成分类后的迁移计划（M2 已实现，细节见 [M2 说明](m2-schema.md)）：

| 类别 | 操作 | 应用到 dev |
| --- | --- | --- |
| 安全 | 新增实体、可空字段、索引；新增 ENUM 选项；修改显示名、可读/可写标记；恢复已废弃的字段或实体 | 直接应用 |
| 需数据检查 | 新增必填字段、设为必填、新增唯一约束；INTEGER 扩为 DECIMAL | 先检查现有数据，不满足时拒绝并报告违规行数 |
| 需审批 | 重命名、废弃字段或实体、物理删除、删除 ENUM 选项 | DSH 审批后应用 |

- 计划保存在平台 schema，不可修改，记录基准版本与目标定义摘要。`schema:apply` 只接受计划 ID；版本在此期间变化时拒绝，需要重新生成计划。全部 DDL 在一个目标库事务中执行。
- 重命名用 `renamedFrom` 声明；未声明时按废弃加新增处理。
- 删除分两阶段：先废弃（不可读写，数据保留，可恢复），在之后的版本中显式 `purge` 才物理删除。
- 只支持 INTEGER→DECIMAL、ENUM→TEXT 两种类型扩宽；其他类型转换待补充（需要数据检查与回填）。
- prod 迁移只在发布时随发布版本执行（第 11 节）：目标为 dev 当前定义，dev 中的重命名在 prod 中仍是重命名，只 purge 在 prod 中已于更早发布中废弃的项（M4 实现，见 [M4 说明](m4-publishing.md)）。

### 6.3 不提供终端用户体系

第二版删除初稿中的 `_users`、`_user_app_roles`、租户共用用户与自定义用户字段、应用角色、OWNER 行策略（只看自己创建的行）、dev 测试用户和固定登录。原因：

- 应用是可自由设计的 Web 应用，许多应用不需要用户；
- 用户与权限一旦由平台规定，就会限制应用设计，并与“一个应用一个 schema”冲突；
- 需要用户的应用可以自行设计：例如建会员表与会话表、由函数校验，或接入 DSH 现有用户体系，这些都是应用内部业务。

后果：

- 数据行不再关联平台用户；函数不再有 `ctx.user`；所有行对应用自身可见，行级的访问控制由应用的函数实现。
- dev 试运行、预览、`page_check`、`data_query` / `data_seed` 都以开发者身份执行，不再选择测试用户。
- 如果应用自建登录需要平台补充 SDK 能力（例如密码哈希、安全随机数），按需求在第 7.7 节增加，不在平台层内置用户表。

### 6.4 查询能力

结构化查询，函数（`ctx.db`）与页面只读查询（`app.query`）共用。`where` 接受单个条件、数组（AND）或 `and` / `or` 嵌套。

```json
{
  "where": {"and": [
    {"field": "status", "op": "IN", "value": ["draft", "approved"]},
    {"or": [
      {"field": "customer", "op": "CONTAINS", "value": "华东"},
      {"field": "order_no", "op": "STARTS_WITH", "value": "SO2026"}
    ]}
  ]},
  "fields": ["id", "order_no", "customer", "status"],
  "include": {"inventory": ["sku"]},
  "orderBy": [{"field": "created_at", "descending": true}],
  "limit": 20,
  "offset": 0,
  "withTotal": true
}
```

- 操作符含 `CONTAINS`、`STARTS_WITH`（转义通配符后用 ILIKE）、`BETWEEN`、`IN` / `NOT_IN` 等；最多 3 层嵌套、32 个条件。
- `withTotal: true` 时返回 `{rows, total}`；另提供 `ctx.db.count(entity, where)`。
- `ctx.db.aggregate(entity, {where, groupBy, metrics: [{fn, field, as}]})`，fn 为 count、sum、avg、min、max；最多 3 个分组字段、1000 组。
- `include` 只能沿 REF 字段展开一层；被引用实体同样受字段可读性约束。
- `CONTAINS` 不能使用普通索引。大表是否启用 pg_trgm 另行评估，本期不默认启用。

## 7. 函数执行

### 7.1 修订与发布版本

平台 schema 中：

| 表 | 内容 |
| --- | --- |
| `app_blobs` | 按 SHA-256 存储的函数打包结果与页面文件，相同内容复用 |
| `app_revisions` | 不可变修订：清单、函数哈希集合、页面文件清单、表结构版本 |
| `app_environments` | 应用 + 环境的当前修订指针，以及 prod 的发布历史 |

- 每次 `fn_run`、`app_test` 或预览前，DSH 插件同步工作区，生成新的 dev 修订并移动 dev 指针。
- 发布把一个 dev 修订提升为 prod 当前版本（第 11 节）。修订从发布开始包含页面文件，供发布链接托管；限制沿用大屏：每个应用最多 256 个文件、总计 64 MiB、单文件 32 MiB。

### 7.2 调用接口

| 接口 | 调用方 | 说明 |
| --- | --- | --- |
| `POST /v1/tenants/{t}/apps/{a}/envs/dev/functions/{name}:run` | DSH 插件，开发者令牌 | 默认 `dryRun: true`；可带只在本次试运行中存在的 `seed` |
| `POST /v1/tenants/{t}/apps/{a}/envs/prod/functions/{name}:call` | DSH 插件，DSH 服务身份（代发布链接的访问者） | 只执行 prod 当前修订中 `app.json` 声明的函数；提交事务；不返回内部诊断 |

两者都只执行已登记修订中的函数，不接受源码。prod 接口不接受开发者令牌直接调用，避免绕过发布链接的开关与限流。

### 7.3 执行信封

调用方校验权限后，由调度器签发执行信封交给 Worker：

```json
{
  "executionId": "…",
  "tenantId": "…", "appId": "…", "environment": "prod",
  "revisionId": "…", "function": "createOrder", "sourceSha256": "…",
  "channel": "publish",
  "dryRun": false,
  "deadlineMs": 5000,
  "issuedAt": "…", "expiresAt": "…"
}
```

`channel` 为 `dev`（开发者试运行与预览）或 `publish`（发布链接）。Worker 校验签名、有效期和源码哈希后执行。数据绑定与 DML 凭据由调度器经私有管道提供，不出现在信封或日志中。

### 7.4 Worker 池

一次性 Worker JVM 每次调用约 0.8–1 秒。分三步改进：

1. **预热的一次性 Worker**（已实现，见 [M1 说明](m1-functions.md) 第 1、6 节）：调度器预先启动若干已加载 JVM 和 GraalJS 的 Worker 进程等待信封；每个进程只执行一次后退出并补充新进程。保留“执行后销毁、可强制终止”的语义，把 JVM 启动移出请求路径。开发机实测单次查询函数从约 1.1–1.4 秒降到约 0.85–1 秒。
2. **常驻 Worker**（已实现，见 [M1 说明](m1-functions.md) 第 1、6 节）：进程按应用环境（租户 + 应用 + 环境）常驻，每次调用新建 context（同一 Worker 共用一个 UNTRUSTED isolate，编译代码在调用间复用）；M5 起 Worker 不再持有业务库连接，数据操作经 dispatcher 的数据代理执行；平台失败、超出限制、调用次数、存活时间或空闲超时后回收。复用同一 Worker 的查询函数约 65–90 ms。
3. **多线程 Worker 池**（M5 第三阶段，已实现，见 [M1 说明](m1-functions.md) 第 1 节与 [M5 容量与排队设计](m5-capacity.md) 第 5.2、5.3、13.5 节）：固定数量的 Worker 进程，不绑定租户、应用或环境，每个进程同时执行多个调用（默认 8 个执行槽），每次调用一个新 context，同一进程的 context 共用一个 isolate；新的应用环境不再需要启动 JVM。取代第 2 步的按应用环境常驻。

目标（待验证）：不含业务 SQL 时调用延迟 p95 < 300 ms。容量与排队改为一个全局“数据库并发”，用满后排队最多 1 秒、租户之间公平出队，不设每租户硬上限，取代原定的“每租户并发上限、超出快速失败”（已实现）。数据库身份改为共享登录角色加可信数据代理：业务库访问集中在 API 进程，Worker 只执行 JS，不持有口令和连接。见 [M5 容量与排队设计](m5-capacity.md)。

### 7.5 试运行

dev 调用默认 `dryRun: true`：函数正常执行，宿主在结束时一律回滚事务，返回结果、日志和数据操作轨迹：

```json
{
  "status": "SUCCEEDED",
  "dryRun": true,
  "result": {"orderId": "…"},
  "logs": [],
  "trace": [
    {"op": "db.decrementIfEnough", "entity": "inventory", "affected": 1, "ms": 4},
    {"op": "db.insert", "entity": "orders", "affected": 1, "ms": 3}
  ]
}
```

AI 可以反复试运行而不污染 dev 数据；需要保留数据时显式传 `dryRun: false`，或用 `data_seed` 写入示例数据。

### 7.6 诊断

失败统一返回：

```json
{
  "status": "FAILED",
  "executionId": "…",
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "字段 quantity 为必填",
    "operation": "db.insert",
    "entity": "orders",
    "field": "quantity",
    "location": {"file": "functions/createOrder.mjs", "line": 12, "column": 7},
    "hint": "insert 前检查 input.quantity"
  }
}
```

- dev 调用返回完整诊断，包括 GraalJS 报告的源码位置；`lib/` 打包保留行映射，映射回工作区原文件。
- 发布链接的调用只返回 `code`、`ctx.fail` 给出的业务提示和 `executionId`；完整诊断写入执行记录，开发者在 DSH 中按 executionId 查看。
- 数据库原始错误不外传。诊断由宿主根据校验规则和约束映射生成。

### 7.7 SDK

| 能力 | 说明 |
| --- | --- |
| `ctx.db` | `select`、`get`、`insert`、`update`、`delete`、`count`、`aggregate`、`updateIfVersion`、`decrementIfEnough`，见第 6.4 节 |
| `ctx.fail(code, message)` | 业务失败并回滚；`message` 可展示给页面，`code` 供页面判断 |
| `ctx.decimal` | 基于十进制字符串的加减乘除、比较、舍入 |
| `ctx.time` | 当前时间、按租户时区格式化与日期计算 |
| `ctx.log` | 写日志，出现在试运行结果与执行记录中 |
| `lib/` 共享模块 | DSH 插件把函数与其引用的 `lib/*.mjs` 打包为单个模块（只允许 `lib/` 内的相对导入）；运行时仍不支持 import |

不再提供 `ctx.user`。

## 8. 页面

### 8.1 技术与组件

- 页面是零构建静态项目：HTML、CSS、原生 ES modules；Preact 与 htm 存放在本地 vendor 目录，不访问 CDN，不运行 npm。
- 模板提供组件套件：布局与导航、表格（分页、排序、选择）、表单与校验、输入/数字/日期/选择/开关、弹窗、抽屉、消息提示、确认框、空状态与加载状态。视觉变量对齐 aios-ui。
- htm 模板默认转义文本；组件套件不提供 HTML 字符串注入接口。

### 8.2 页面 SDK

```js
import { app } from './_sdk/app.js'

const page = await app.query('orders', {          // 仅 pageRead 开放的实体
  where: [{field: 'status', op: 'EQ', value: 'draft'}], limit: 20, withTotal: true })
const res = await app.call('createOrder', {sku: 'A-1', quantity: 2})
// 业务失败时抛出 AppError，含 code、message、executionId
```

| 接口 | 说明 |
| --- | --- |
| `app.call(name, input)` | 调用 `app.json` 声明的函数 |
| `app.query(entity, query)` | 只读结构化查询 |
| `app.nav()` | `app.json` 中的页面 |
| `app.navigate(path)` | 打开本应用的另一个页面 |

SDK 由平台提供，有两种传输，页面代码无需区分：

- **预览**：页面在 DSH 的沙箱 iframe 中运行，请求经 MessageChannel 交给预览播放器，由插件以开发者身份调用 dev 接口；工具栏可勾选“试运行”。
- **发布链接**：页面在链接播放器（与 DSH 同源、无需登录）的沙箱 iframe 中运行，请求同样经 MessageChannel 交给播放器，由播放器请求同一链接下的接口，插件以 DSH 服务身份调用 prod 接口（第 9.2 节）。

模板不再包含登录页，SDK 不再有 `app.auth`。

### 8.3 安全要求

- 预览与发布链接的页面都带沙箱 CSP（`sandbox allow-scripts allow-forms`，不透明源）：只允许本快照的脚本，无内联脚本、无 eval、无远程资源，`form-action 'none'`；页面拿不到 DSH 的 Cookie 或任何平台凭据。正式部署时发布链接宜使用与 DSH 不同的域名（如大屏分享所用的 `GOOCI_SHARE_ORIGIN`）。
- `app_validate` 拒绝内联脚本与内联事件属性，拒绝 `innerHTML`、`outerHTML`、`insertAdjacentHTML`、`document.write`，以及远程资源。
- 应用会展示访问者录入的数据，以上规则用于防止存储型 XSS 滥用页面调用函数。

## 9. 应用管理、发布链接与分析（DSH 插件）

### 9.1 应用管理

- 应用中心「AI 应用」列出当前 DSH 租户下的应用（来自平台 schema 的应用目录与插件记录）：名称、编码、工作区目录、dev 修订、表结构版本、发布状态与链接。
- 支持在预览中打开、发布与回滚、停用或重新启用发布链接、删除应用（先停用链接，再废弃并删除应用 schema，需审批）。
- 新建与修改应用在对话中由「AI原生应用开发助手」完成；管理操作也可以在对话中以工具完成。

### 9.2 发布链接

- 首次发布成功后插件为应用生成链接 `/gooci/shared/apps/<随机令牌>/`（`GOOCI_SHARE_ORIGIN` 决定域名），令牌为不可猜测的能力标识（24 字节随机数），可停用、轮换。访问链接无需 DSH 登录。
- 插件按发布记录中的页面摘要托管不可变的页面快照：链接地址是同源的播放器页面，全屏嵌入沙箱 iframe（与预览相同的 CSP）；页面的 `app.call` / `app.query` 经 MessageChannel 交给播放器，播放器请求同一链接下的接口，插件校验链接状态与限流后，以 DSH 服务身份调用本仓库的 prod 接口。页面不能直接请求链接接口：DSH 对公开路由的 POST 会校验 `Origin`，而沙箱页面是不透明源。
- 限流：按“链接 + 来源 IP”和按链接限制每分钟请求数，并限制每个链接的并发调用，超限返回 429。停用与轮换在下一次请求时生效。
- 发布页面与预览一样运行在不透明源中，没有 Cookie、`localStorage`、`sessionStorage`；需要跨页面或跨会话保留的状态放在应用自己的表里。
- 需要访问控制的应用在应用内部实现（第 6.3 节）。是否提供“仅限当前 DSH 租户成员访问”的链接选项，待定。

### 9.3 应用分析

- 本仓库为每次函数调用写执行记录：应用、环境、渠道（dev / publish）、函数、修订、开始时间、耗时、状态、错误码、数据操作轨迹摘要；完整诊断只保存在执行记录中，按保留期清理。
- 插件提供统计视图与工具：调用量、成功率、耗时分布、错误分布（按函数和修订）、各实体数据量；`execution_read` 按 executionId 读取完整诊断。
- 「AI原生应用开发助手」可以读取这些统计，辅助定位问题与改版。具体指标与页面待细化。

## 10. AI 工具

app-studio 插件注册以下工具。它们只由专用预设「AI原生应用开发助手」（`preset:app-studio`，只含文件、提问、待办与 AI 应用工具，不含 shell）挂载，不出现在「标准模式」中；平台管理员直接选择该预设，租户以它发布业务方案授予开发者角色。

| 工具 | 作用 | 审批 |
| --- | --- | --- |
| `app_create` | 从模板创建应用并登记到平台，返回工作目录与 readFirst | – |
| `app_read` | 返回应用状态、工作目录、dev/prod 修订、表结构版本与发布链接；工作区缺少 `schema/` 时从平台导出当前定义 | – |
| `schema_plan` | 把 `schema/*.json` 提交给平台计划接口，展示分类迁移计划与诊断；插件不自行比较 | – |
| `schema_apply` | 按计划 ID 应用到 dev，成功后写入平台生成的 `.dsh/types.d.ts` | “需审批”类别需要 |
| `app_validate` | 检查清单、函数（禁止 async/Promise/越界 import/网络）、页面安全规则、实体与字段引用（以平台当前定义为准） | – |
| `fn_run` | 同步工作区并在 dev 执行函数；默认试运行；返回结果、日志、轨迹和诊断 | – |
| `app_test` | 执行 `tests/`，每个用例独立回滚 | – |
| `data_query` / `data_seed` | 查询或写入 dev 数据 | – |
| `page_check` | 无头 Chrome 打开 dev 预览，返回控制台错误、失败调用和截图 | – |
| `app_publish` | 生成发布计划（prod 迁移、函数与页面变化），审批后执行，返回发布链接；也用于回滚到历史发布 | 必须 |
| `app_stats` / `execution_read` | 读取调用统计；按 executionId 读取执行记录与完整诊断 | – |

典型流程：`app_create` → 编辑 `schema/` → `schema_plan` / `schema_apply` → 编写函数 → `app_validate` → `fn_run` / `app_test` → 编写页面 → `page_check` 与预览 → `app_publish` → 通过发布链接使用，用 `app_stats` 观察。

审批沿用低代码插件的方式：先生成不可变计划和差异，审批请求展示摘要，执行时校验计划版本未变化。表结构计划和发布计划由本仓库生成并保存，插件只负责展示和发起审批。

模板自带的 `AGENTS.md` 说明 SDK、同步约束、查询格式、DECIMAL 处理、页面安全规则和常见示例；`.dsh/types.d.ts` 让 AI 写代码前看到准确的实体与字段。

## 11. 发布与环境

- dev 与 prod 是同一应用的两个 schema（可位于不同数据源），数据不互通；dev 数据只用于开发。
- 发布把一个 dev 修订提升为 prod 当前版本：
  1. 计算 prod 迁移计划（相对 prod 当前表结构），以及函数与页面差异；
  2. DSH 审批；
  3. 在一个目标库事务中执行 prod 迁移：扩展类步骤、本次发布中的废弃，以及已满足两阶段条件（在更早的发布中已废弃）的物理删除；
  4. 在一个控制库事务中记录发布并切换 prod 指针，发布链接后续请求使用新修订。
- 回滚只切换函数与页面指针，表结构不回退。因此迁移必须至少向前兼容一个版本（先扩展后收缩）。
- 已经开始的调用继续使用开始时的修订。

## 12. 里程碑

| 里程碑 | 内容 | 验收 |
| --- | --- | --- |
| M0 准备 | 提交 P0–P2 现有代码 | 有可回溯的基线（已完成） |
| M1 最小闭环 | 函数修订与 dev 指针、dev 调用、一次性 Worker、试运行与诊断；插件与模板、页面预览（2026-10-29/30 已完成，含后来删除的测试用户与角色） | AI 在一个会话中建表、写函数与页面，在预览中真实下单；试运行不留数据；写错字段时诊断带文件与行号（2026-10-30 真实模型验收通过） |
| M2 维护表 | 实体定义扩展、迁移计划与应用、查询扩展、`ctx.decimal` / `ctx.time`、`lib/` 打包、`app_test` / `app_validate` / `page_check`、`app.query`、`data_query` / `data_seed`、类型文件（已完成） | 已有数据的表加字段、改必填、重命名后数据不丢；列表页支持模糊搜索与总数 |
| M3 结构调整 | 一个应用一个 schema、可读命名、平台 schema 记录租户与应用编码；删除终端用户体系（第 12.1 节清单）；插件与模板同步 | 新建应用的 schema 与表名可读；应用角色看不到其他应用的 schema；模板、预设和工具中不再有用户、角色与测试用户；运行时远程验收与插件端到端通过 |
| M4 发布链接与应用管理 | prod 迁移计划与应用、prod 修订指针与发布历史、prod 调用接口（DSH 服务身份）；插件 `app_publish`、链接托管页面与转发调用、限流、停用与轮换、应用列表显示发布状态（2026-11-02 已完成，第 12.2 节） | 发布后无需登录通过链接使用应用；改版再发布与回滚经审批；停用链接后立即不可访问 |
| M5 分析与生产化 | 执行记录与保留清理、`app_stats` / `execution_read` 与统计视图；容量与排队（[设计](m5-capacity.md)：全局数据库并发、1 秒排队、共享登录角色与可信数据代理、多线程 Worker、多节点）；幂等、提交结果恢复与 outbox；监控告警；备份恢复演练 | 能按函数和修订看到调用量、成功率、耗时与错误；有压测数据与容量结论，满足 m5-capacity.md 第 10 节验收标准；故障注入下无重复提交 |

### 12.1 M3 实施清单

> 已于 2026-10-30 完成，验收见 [M3 验收记录](m3-verification.md)。

本仓库：

- 平台 schema 新的 Flyway 版本：`data_namespaces` 改为按“应用 + 环境”；`tenants`、`apps` 增加不可修改的 `code`；`data_resources.physical_table` 改为实体名；删除用户字段相关列（`user_fields`、`users_granted` 等）。`gooci_dsh_apps` 中的现有测试数据直接重置。
- `DataResourceService`、`SchemaPlanner` / `SchemaDdl`：按应用 schema 建表与迁移，可读命名，实体重命名改为 `ALTER TABLE … RENAME`；只允许同应用 REF；去掉 `rowPolicy`（OWNER）与 `created_by` / `updated_by`；删除 `users` 计划段与用户字段迁移。
- 删除 `TestUserService` 与 `…/test-users` 接口；dev 调用、`data:query` / `data:seed` 去掉 `actAs`；`BusinessSession` 不再设置 `dsh.principal_id`、不建 RLS 用户策略；`ManifestRules` 去掉 `roles`，`functions` 不带角色，`entities.*.pageRead` 改为布尔。
- 执行信封与 Worker：去掉 `user`，增加 `channel`；SDK 去掉 `ctx.user`。
- 测试与文档：远程集成测试、`m1-functions.md`、`m2-schema.md`、OpenAPI 同步。

DSH 插件：

- 运行时登记租户与应用时传入编码；删除 `test_users` 工具与 `actAs` 参数；`data_query` / `data_seed` / `page_check` / 预览不再选择测试用户；`_users.json` 不再有效。
- 预设说明、模板 `AGENTS.md`、示例 `app.json`、`tests/` 格式去掉用户与角色；删除模板登录页与 SDK 的 `app.auth`；预览工具栏去掉测试用户选择。

### 12.2 M4 实施清单

> 已于 2026-11-02 完成，验收见 [M4 验收记录](m4-verification.md)，运行时说明见 [M4 说明](m4-publishing.md)。

实施中确定的做法：

- **页面字节归插件，页面清单归运行时**：发布请求带页面文件清单（路径、SHA-256、大小），运行时校验数量与大小上限、`app.json` 声明的页面都在清单中，并把清单与摘要写入发布记录；页面内容由插件按摘要保存为不可变快照，回滚时按记录取回。dev 同步不上传页面。
- **prod 迁移计划由运行时生成**：目标是 dev 当前已应用的实体定义；运行时从“上次发布对齐的 dev 版本”之后的 dev 计划历史中合成 `renamedFrom`，使重命名在 prod 中仍是重命名；只 purge 在 prod 中已在更早版本废弃、且 dev 中已不存在的项（两阶段）。prod 的数据检查用 prod 数据，不满足时发布计划被阻塞。DDL 在一个目标库事务中执行，成功后在同一控制库事务中切换 prod 指针并写发布记录。
- **DSH 服务身份**：新增 `client_credentials` 授权（只有服务断言，没有主体断言），必须指定租户和应用，作用域只有 `publish:call`。服务令牌只能调用 prod 的函数与页面查询接口；开发者令牌不能调用这些接口。
- **发布链接**：`/gooci/shared/apps/<令牌>/` 是同源的链接播放器页面，全屏嵌入沙箱 iframe，页面 SDK 经 MessageChannel 交给播放器，由播放器请求同一链接下的接口（DSH 对公开路由的 POST 会校验 `Origin`，不透明源的页面不能直接请求）。

本仓库：

- 平台 schema V6：`publish_plans`（不可变，记录基准发布、prod 表结构版本与对齐的 dev 版本、prod 迁移计划、函数与页面差异）、`app_releases`（发布与回滚记录，按应用递增编号）、`app_environments.release_id`。
- `PublishService`：`publish:plan`、`rollback:plan`、`publish:apply`（必须 `confirm: true`）、发布历史与当前发布；prod 迁移计划复用 `schema_plans` 与 `SchemaDdl`（`schema:apply` 接口不接受 prod 计划）。
- `TokenService` 的服务令牌；`FunctionDispatcher` 的 prod 调用（渠道 `publish`、不试运行、只返回 `code`、业务提示与 `executionId`）；prod 页面查询（按 prod 修订的 `pageRead`）。
- 测试：组合重命名的单元测试、服务令牌测试，以及远程集成测试（发布、链接调用、改名再发布后 prod 数据保留、回滚、令牌边界）；OpenAPI 与 `docs/m4-publishing.md`。

DSH 插件：

- 服务令牌与 prod 调用；首次发布时由租户主体绑定 prod 数据环境（与 dev 同一数据源）。
- `app_publish`（发布或回滚，先同步并执行 `app_validate` 的检查、生成计划，DSH 审批后执行）、`app_link`（查看、停用、启用、轮换，不需要审批：停用是保护性操作，启用与轮换只作用于已经审批发布的内容）；`app_read` 返回发布状态与链接。
- 链接播放器与页面托管（与预览相同的沙箱 CSP）、按链接与来源 IP 的限流和并发上限、停用与轮换立即生效；`GOOCI_SHARE_ORIGIN` 决定链接地址。
- 应用中心列出发布状态与链接，可停用、启用、轮换；预设说明与模板 `AGENTS.md` 补充发布规则（链接公开、prod 数据独立、访问控制在函数中实现）。

## 13. 风险与待定事项

- **发布链接公开可调用**：持有链接的人都能调用应用声明的函数、查询 `pageRead` 实体。需要限流、可停用与轮换；应用需要保护的数据和操作必须在函数中自行控制，AI 生成应用时应提示这一点。
- **页面与 DSH 同源**：发布页面若由 DSH 主域托管，必须保持沙箱 CSP 隔离；正式部署宜用独立的分享域名。
- **应用自建登录的质量**：平台不提供用户体系后，需要登录的应用由 AI 编写，容易出现弱实现（明文密码、可伪造会话）。如果这类应用多，再评估在 SDK 中提供密码哈希、安全随机数与签名会话等基础能力。
- **Worker 延迟与隔离**：隔离从“每次调用一个进程”逐步放宽：先是“每个应用环境的 Worker 进程与 isolate，每次调用一个 context”（每次调用一个 isolate 会因编译代码不释放而让常驻进程持续增长），M5 第三阶段（D2，已实现）起是“Worker 进程不绑定应用，同一进程的 context 共用一个 isolate，每次调用一个 context”。Worker 不持有凭据和连接、可以不给网络（数据代理，已实现）；沙箱被突破时，影响的是同一进程中正在执行的调用，可能属于其他租户：能看到它们的输入与结果，并在它们运行期间以其身份发结构化数据操作。另一个代价是查询编译器的 SQL 注入可以切换到其他应用的运行角色（[M5 容量与排队设计](m5-capacity.md) 第 4.5、5.3 节）。一个应用的源码第一次在某个进程中执行时仍要编译。纯读取页面应优先用 `app.query`。
- **容量**：以 8 核 / 16 GB PG 为基准、runtime 用满数据库并发后排队的方案见 [M5 容量与排队设计](m5-capacity.md)。2026-11-09 实测 runtime 每次调用的 CPU 是 PG 的 10–50 倍，在完成该文第一阶段的开销优化并增加 runtime 节点之前，先到瓶颈的是 runtime 而不是 PG。数据库身份已定为共享登录角色加可信数据代理（D1）；不绑定应用的多线程 Worker 的租户隔离方式（D2）待决策，50 个租户的规模依赖它。
- **页面直接查询**：开放 `pageRead` 后，访问者可以在浏览器中构造任意结构化查询，读取该实体的所有可读字段。敏感字段应标记为不可读，或改由函数返回。
- **应用 schema 数量**：每个应用每个环境一个 schema 与两个数据库角色，数量随应用增长；需要在 M5 评估目录规模与清理策略。
- **与 apix 的关系**：apix 现有的 GraalJS 脚本与自定义页面不迁移；本平台继续不依赖 apix。

## 14. 对现有文档的影响

- README“下一阶段”按第 12 节推进：M3 结构调整、M4 发布链接与应用管理、M5 分析与生产化。
- [M1 说明](m1-functions.md)、[M2 说明](m2-schema.md) 与 [P2 说明](p2-data-sdk.md) 中的测试用户、角色、`_users`、OWNER 行策略、`created_by` / `updated_by` 与租户 schema 已随 M3 修订。
- [P2 数据资源与事务 SDK](p2-data-sdk.md) 中的离线绑定文件由第 7.3 节的执行信封取代；“已 READY 的资源定义不可覆盖”由第 6.2 节的迁移计划取代。
