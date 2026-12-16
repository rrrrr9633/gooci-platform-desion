# 通用 AI 大屏插件设计方案

设计基线：2026 年 10 月 15 日的当前工作区。首期支持数据 MCP，预留数据库直连和 Excel 接入。本文定义目标架构、模块职责、数据模型、权限与执行链，以及分阶段实施和验收范围；所列新增接口和类型均为待实现设计。

插件面向通用的数据分析和大屏生成。管理员组合数据源与能力并授权，用户以自然语言表达需求，AI 探索真实库表、数据字典和必要样本，通过交互确定统计口径，生成查询与大屏。工单、库存、出入口都是验收场景，不作为平台内置业务前提。

## 1 核心决策和首期范围

采用一个 DSH 原生业务插件，内部划分数据源中心、AI 分析生成、产物中心三个模块。数据集与统一查询服务连接三个模块；运行时独立于生成它的聊天会话。沿用现有登录、多租户、业务方案、原生模型服务和单公开端口。

| 决策 | 具体规则 |
| --- | --- |
| 数据源独立建模 | MCP 是连接器类型之一；数据源不等同于 MCP，也不等同于某个工具 |
| AI 根据真实数据探索 | 不要求管理员预建行业模型、指标库或 SQL 模板；这些内容可作为可选增强 |
| 查询成为数据集 | 保存查询定义、参数、输出结构、口径与依赖版本，供大屏运行时调用 |
| 大屏成为正式产物 | 保存草稿、发布版本、访问范围与运行状态，支持独立打开和继续编辑 |
| 配置驱动渲染 | AI 输出版本化 DashboardSpec；首期不执行 AI 生成的任意 JavaScript |
| 生成和运行分离 | AI 参与探索、创建、修改；普通打开、筛选、下钻、刷新不调用模型 |
| 权限实时检查 | 冻结内容版本不冻结访问权；分享不继承创建者凭证和数据权限 |
| 首期单数据源 | 一个大屏使用一个数据源的多个数据集；允许该源执行库内关联，跨源关联后续实现 |

首期交付：MCP 数据源登记与验证、元数据探索、自然语言生成 SQL、受控预览、基础组件和参数筛选、简单下钻、局部自然语言修改、产物列表、发布与同租户分享、版本回滚、登录态下定时刷新。

首期不包含：数据库驱动、Excel 实际导入、跨源联邦查询、复杂拖拽设计器、第三方组件市场、匿名公开分享、无人值守定时分析、写库操作。连接器协议和资产模型应允许后续增加这些能力，其中公开分享、后台执行、写入需要各自独立的授权设计。

## 2 当前项目基础和需要补齐的部分

| 当前实现 | 可以复用的能力 | 本插件需要补齐的能力 |
| --- | --- | --- |
| `gooci-dsh-auth-plugin` | 服务端登录身份、Host/Origin 检查、受保护的 `goociAuth.route()` | 在该入口注册数据源与产物 API |
| `gooci-dsh-access-control-plugin` | 租户资源上限、角色方案授权、不可变方案、MCP 凭证加密、撤权失效 | 业务操作权限、无需 Agent 的执行授权、MCP 与工具依赖展开 |
| `gooci-dsh-multi-tenant-plugin` | 单进程、按 `(tenantId,userId)` 隔离的个人上下文、模型通道 | 注入受身份约束的分析服务 facade；装配客户端和 Agent 工具 |
| `gooci-dsh-ui-plugin` | `dsh.client`、原生侧栏和主面板扩展 | 独立业务客户端提供数据源中心、产物中心和预览面板 |
| `gooci-dsh-storage-sqlite-plugin` | 同一数据库事务、外键、审计、迁移、异步接口 | 数据源、数据集、产物及执行记录的持久化 |
| `gooci-dsh-app-bundle` | 声明式插件装配和依赖构建 | 增加业务插件及 Host、个人上下文两侧配置 |

当前 `Resource.kind` 只有 `preset / mcp / tool`，方案清单包含 `preset / tools / mcps / instructions / snapshots`。`RuntimeAccess` 的普通用户工具检查要求 `exec.agent`；直接复用它不能满足独立大屏的定时查询。需要抽取共用授权服务，而不是伪造聊天 Agent 或通过管理员上下文执行。

当前 GoociStore 接口版本为 5，SQLite schema 为 7。新增设计以这两个不同的版本号为基线；实施时重新确认最新迁移号。平台/租户共享产物不能存放在创建者个人 `domains.sqlite` 或工作目录中。

源码依据：[存储契约](../libs/gooci-dsh-storage/index.d.ts)、[版本检查](../libs/gooci-dsh-storage/index.mjs)、[工具守卫](../packages/gooci-dsh-access-control-plugin/src/runtime.mjs)、[认证路由](../packages/gooci-dsh-auth-plugin/src/service.mjs)、[个人上下文装配](../packages/gooci-dsh-multi-tenant-plugin/src/single-runtimes.mjs)、[现有持久化设计](persistence.md)。

## 3 模块架构和部署边界

```mermaid
flowchart TD
    U[用户自然语言与后续修改] --> N[DSH 原生会话和模型]
    N --> A[AI 分析生成工具]
    A --> S[数据源中心与元数据目录]
    A --> D[数据集服务]
    A --> P[产物中心]
    P --> R[大屏编辑预览与运行时]
    R --> D
    S --> G[统一授权与查询网关]
    D --> G
    G --> M[MCP 适配器 首期]
    G --> B[数据库适配器 后续]
    G --> X[Excel 适配器 后续]
    M --> E[已授权的数据 MCP]
    B --> DB[业务数据库]
    X --> F[源文件与导入查询存储]
```

| 模块 | 拥有的职责 | 边界 |
| --- | --- | --- |
| 数据源中心 | 数据源生命周期、连接器、能力描述、工具映射、元数据版本、连接健康 | 不决定图表和业务统计口径 |
| AI 分析生成 | 需求理解、发现证据、澄清口径、规划指标、生成查询和配置、局部修订 | 通过受控工具访问服务，不直接取凭证或创建网络连接 |
| 数据集与查询服务 | 查询版本、参数契约、静态校验、执行、结果标准化、缓存、配额 | 查询计划须适配源能力；不负责 UI 布局 |
| 产物中心 | 草稿、版本、发布、ACL、依赖、复制、归档、运行入口 | 不承载数据库凭证和原始模型上下文 |
| 大屏渲染器 | 布局、组件、过滤、联动、加载/错误/过期状态 | 只调用受保护的数据集执行接口 |
| 共用授权服务 | 可信身份、方案和资源依赖、操作权限、数据范围、撤权检查 | 每条入口必须经过；组件隐藏不代替权限检查 |

### 3.1 Host 和个人运行上下文

Host 只创建一份分析服务、连接器注册表、查询调度器和业务存储端口。数据源连接和缓存仍按租户、身份和配置版本隔离。HTTP API 通过 `goociAuth.route()` 获得可信 Principal。

个人上下文加载 AI 工具和客户端插件。Host 在创建上下文时注入绑定当前身份的窄接口 `goociAnalyticsClient`，服务端再从原生会话绑定解析方案。模型参数不得指定实际 `tenantId`、`actorId`、凭证或任意目标 URL。后台服务不依赖创建者个人上下文仍然存活。

AI 工具、HTTP 预览和已发布大屏取数调用同一个查询网关，但具有不同的 operation 和授权条件。Host 不新增监听端口，不修改 `deepseek-harness` 源码，不复制模型调用基础设施。

### 3.2 推荐工程组织

```text
gooci-dsh-plugins/
├── packages/gooci-dsh-dashboard-plugin/
│   ├── src/host/                 # Host 服务、路由、生命周期
│   ├── src/datasources/          # 数据源和元数据服务
│   ├── src/connectors/mcp/       # MCP 工具映射和结果适配
│   ├── src/datasets/             # 查询定义、校验、执行和缓存
│   ├── src/analysis/             # 阶段状态、证据和工具编排
│   ├── src/artifacts/            # 版本、发布、访问和依赖
│   ├── src/tools/                # 个人上下文中的原生工具
│   ├── src/client/               # 三个入口、编辑预览、播放器
│   ├── src/widgets/              # 基础组件注册
│   └── presets/                 # 通用数据分析预设
├── libs/gooci-dsh-analytics-core/ # Schema、DTO、连接器/组件/存储契约
└── packages/gooci-dsh-storage-sqlite-plugin/
    └── src/analytics/            # 业务表、迁移和存储实现
```

首期保持一个业务插件，避免按页面拆成多个发布包。数据库和 Excel 连接器后续可拆为独立插件，注册到同一连接器接口。共享库不依赖 React、SQLite、MCP SDK 或数据库驱动。

## 4 产品入口和角色流程

### 4.1 数据源中心

管理员在目标租户内创建数据源，选择已登记的 MCP，测试连接，确认探索/查询工具映射、数据库方言和结果结构，设置查询限制，发布数据源配置版本，再加入业务方案。已有 MCP 地址和凭证沿用资源管理，不重复填写两份。

普通用户只看到当前方案可探索的数据源摘要、可用状态和授权的目录。首期不允许普通用户管理连接。管理数据源不自动获得业务数据读取权；管理员测试真实数据同样需要明确的数据访问上下文。

数据源详情包含基本信息、能力、对象目录、工具映射、配置版本、健康状态和被哪些数据集/大屏使用。健康检查与业务查询分开，成功列出工具不代表查询结果已经可用于分析。

### 4.2 AI 工作台

复用原生新会话及方案选择器。用户输入需求后，AI 在可用数据源中选择候选；只有多个来源含义不清或关键口径无法确认时才询问。界面展示探索进度、已确认口径、待确认问题、查询诊断和大屏预览。

首期预览可以通过原生主面板和产物链接实现；有合适的并排布局扩展点时再增强为聊天与大屏同时展示。不要将新增体验依赖于修改上游 UI 私有实现。

### 4.3 产物中心

提供“我的产物”“分享给我的”和按权限显示的“租户管理视图”，支持搜索、标签、状态筛选。列表显示名称、类型、所有者、发布状态、最近修改和当前访问者范围内的取数状态。缩略图使用布局占位或脱敏内容，避免把创建者数据展示给其他成员。

打开产物后可使用已发布版本；有编辑权限者可进入草稿，通过自然语言或基础属性面板修改。删除聊天不会删除产物；再次编辑可建立新的原生会话并关联产物，而不是读取其他人的原始聊天。

## 5 数据源中心设计

### 5.1 数据源和连接器

连接器是部署端安装的实现；数据源是租户内可授权的实例。首期所有业务数据源均有 `tenantId`，可引用已授予该租户的平台 MCP 或本租户 MCP。超级管理员可以进入目标租户管理数据源，不创建隐式的全租户数据访问身份。

一个 MCP 可以暴露多个数据库，允许建立多个数据源实例以限制目录范围；一个数据源首期引用一个 MCP。数据库直连和文件数据源使用同一模型，连接器差异放在版本化配置中。

连接器接口示意，参数类型由共享库定义：

```typescript
interface DataSourceAdapter {
  kind: 'mcp' | 'database' | 'file';
  protocolVersion: 1;
  capabilities(binding: ResolvedBinding): Promise<SourceCapabilities>;
  test(ctx: TrustedExecutionContext, binding: ResolvedBinding): Promise<HealthResult>;
  listEntities(ctx: TrustedExecutionContext, request: ListEntitiesRequest): Promise<EntityPage>;
  describeEntity(ctx: TrustedExecutionContext, request: DescribeEntityRequest): Promise<EntitySchema>;
  profileEntity(ctx: TrustedExecutionContext, request: ProfileRequest): Promise<ProfileResult>;
  validateQuery(ctx: TrustedExecutionContext, query: QueryDefinition): Promise<QueryDiagnostics>;
  executeQuery(ctx: TrustedExecutionContext, query: BoundQuery): Promise<QueryResult>;
  cancelQuery?(ctx: TrustedExecutionContext, executionId: string): Promise<void>;
  dispose(): Promise<void>;
}
```

`TrustedExecutionContext` 和 `ResolvedBinding` 由 Host 创建，不接受浏览器或模型反序列化输入；包含身份、固定方案、操作、策略版本、截止时间、取消信号及审计关联。源不支持的能力返回明确的 `CAPABILITY_UNAVAILABLE`，不通过模型猜测补齐。

能力描述至少包含：元数据能力、`queryMode: sql | structured-tool`、方言及版本、参数绑定能力、分页方式、结果 Schema 可用性、取消支持、刷新模式和只读保障方式。只读声明与实际验证分别记录。

### 5.2 首期 MCP 工具映射

MCP 没有统一的数据库查询工具名，也不保证工具结果都是表格。工具定义有输入 Schema，可选输出 Schema，结果可能是结构化对象或文本；应验证和标准化结果。[MCP 工具协议](https://modelcontextprotocol.io/specification/2025-06-18/server/tools)

接入过程为：读取工具目录 → 根据 Schema 和已知适配配置提出映射 → 管理员确认 → 受限试调用 → 保存映射版本。AI 可辅助建议映射，但不能自行确认远端工具可信或扩大授权。工具列表需要处理分页；当前 `connectMcp()` 的单次 `listTools` 调用应补齐分页，并保留总量和响应大小限制。

```json
{
  "adapterId": "mcp-data-v1",
  "mcpResourceId": "mcp:tenant-business",
  "dialect": "postgresql",
  "catalogScope": ["business"],
  "operations": {
    "listEntities": { "toolResourceId": "tool:db:list-tables" },
    "describeEntity": { "toolResourceId": "tool:db:describe-table" },
    "executeQuery": {
      "toolResourceId": "tool:db:query",
      "sqlArgument": "query",
      "parametersArgument": "params",
      "resultMapping": { "rowsPath": "rows", "columnsPath": "columns" }
    }
  }
}
```

以上名称和方言仅用于说明结构，实际取值来自目标 MCP。映射只允许结构化参数和字段路径，不支持管理员输入可执行转换脚本。工具输入/输出 Schema 快照及 schemaHash 一并冻结；新工具发现、参数结构变化不会静默替换已发布映射。当前 MCP 管理主要登记工具身份和说明，数据源接入时还需采集并保存这些调用契约。

只有 SQL 工具时，可以通过已支持方言的系统目录查询获取元数据；这仍然是受权的数据查询。无法取得结构时，可导入字典或让用户补充对象说明，但产物必须显示证据不足，不能编造表字段。

首期自然语言生成 SQL 的验收针对具备 SQL 执行和可获得元数据能力的 MCP。只有固定业务接口的 MCP 可以后续接入 `structured-tool` 路径，不据此承诺任意 MCP 都支持任意分析。

结构化结果优先；文本结果只有在已登记、可测试的确定性解析器下才转为表格。拒绝把任意文本交给模型在每次刷新时临时解析。`isError`、RPC 错误、截断结果、无 Schema 的空结果均单独处理。

### 5.3 查询规范与只读边界

先识别并显式支持目标方言，再进行单语句 AST 校验、对象与函数约束、结果预算检查。允许经过检查的只读 CTE；不能只判断 SQL 是否以 SELECT 开头。参数使用原生绑定；不支持绑定的 MCP 必须采用经过测试的方言编码与类型白名单，禁止直接拼接用户字符串。暂不支持安全参数传递的适配器不能发布带动态参数的查询。

源端只读身份、受限视图或可靠的数据权限策略是正式接入条件。AST 检查不能阻止所有有副作用的函数，也不能代替行级业务权限。若同一用户从其他方案获得原始 SQL 工具，源端限制仍需生效。

超时和取消区分“客户端停止等待”与“上游查询已终止”；MCP 不支持取消时明确记录能力限制，并依靠源端语句超时、并发限制控制负载。目录注释、工具说明和查询结果都作为数据处理，不能成为变更权限或执行额外指令的依据。

### 5.4 后续连接器扩展

| 接入类型 | 配置和执行 | 版本及更新策略 |
| --- | --- | --- |
| 数据库直连 | 数据库类型、端点、TLS、数据库名、凭证引用、只读身份；服务端驱动和连接池执行 | 连接配置版本、Schema 指纹；凭证轮换使连接池和缓存失效 |
| Excel | 原文件资产、工作表、表头范围、列类型、导入选项；解析后进入独立分析查询存储 | 文件版本、导入版本、字段结构版本；重传先预览，验证后切换 |

直连时复用查询和结果契约，新增方言编译/校验实现；“业务数据库直连”与“把平台自身 SQLite 换成 PostgreSQL”是两项独立工作。

Excel 数据不导入账号/RBAC SQLite。后续独立导入任务提供表头和类型预览、日期/空值处理、公式值策略；不运行宏。文件资产使用 tenantId 下的不可猜测 ID 与授权下载接口，不能接受任意宿主路径。旧文件版本保留到依赖解除，数据集显式绑定导入版本；更新后验证兼容性，再选择升级，不能无提示替换已发布产物。

## 6 核心数据模型

除连接器目录及现有平台资源外，新增业务表均包含 `tenant_id`。JSON 配置通过 Schema 校验；参与授权、关联和列表筛选的字段独立建列。下表为逻辑模型，SQL 字段名可按现有项目风格转换。

### 6.1 数据源模型

| 实体 | 关键字段 | 约束与用途 |
| --- | --- | --- |
| DataSource | `id, tenantId, name, description, kind, adapterId, currentVersionId, disabled, revision, createdBy, createdAt` | 插件内部的连接映射；kind 为 mcp/database/file；不注册通用资源；revision 用于并发更新和失效 |
| DataSourceVersion | `id, tenantId, sourceId, version, config, capabilitySnapshot, dependencyResources, toolContracts, createdAt` | 不可变；config 含 MCP ID、工具映射、目录范围及方言；toolContracts 含输入/输出 Schema 及哈希；不含凭证明文 |
| MetadataSnapshot | `id, tenantId, sourceVersionId, scopeKey, schemaHash, entities, relations, observedAt, expiresAt` | scopeKey 区分可见元数据范围；首期按用户隔离，不能把全库目录共享给受限用户 |
| SemanticNote | `id, tenantId, sourceVersionId, schemaHash, subjectRef, statement, evidenceKind, evidenceRefs, confirmedBy, visibility, revision` | evidenceKind 为 observed/inferred/confirmed；过期或 Schema 不匹配时重新验证 |

DataSource 的禁用立即影响所有版本；编辑工具映射或目录范围产生新版本。旧数据集保留旧版本引用，但必须通过当前源状态与依赖检查。现有 MCP 地址可更新，不能把同一个 MCP ID 误认为数据结构永远不变；端点变化使健康验证与元数据检查失效。

MCP 凭证只保存在现有 MCP 连接和租户绑定中，数据源保存资源引用。后续数据库凭证通过统一加密凭证端口引用。凭证轮换不必重发大屏内容版本，但必须重建连接并使相关缓存失效。

元数据事实、AI 推断和用户确认分开保存。普通用户的确认默认是个人分析口径；显式发布为租户共享知识需要管理权限，防止一次猜测污染所有人的后续分析。

### 6.2 数据集模型

| 实体 | 关键字段 | 约束与用途 |
| --- | --- | --- |
| Dataset | `id, tenantId, name, ownerId, authoringSolutionVersionId, latestVersionId, archived, revision` | 数据集逻辑身份，首期通过产物数据面板管理 |
| DatasetVersion | `id, tenantId, datasetId, version, sourceVersionId, queryDefinition, parameterSchema, outputSchema, semantics, metadataSnapshotId, queryPolicy, contentHash, createdBy, createdAt` | 不可变；首期一个数据集引用一个源版本 |
| QueryRun | `id, tenantId, actorId, solutionVersionId, datasetVersionId, analysisRunId, artifactVersionId, operation, status, startedAt, finishedAt, durationMs, rowCount, truncated, cacheHit, errorCode, correlationId, policyFingerprint` | 记录执行状态和统计；候选预览可无 datasetVersionId，保存候选哈希和受控诊断引用 |

`queryDefinition` 使用可区分类型：`sql` 含 dialect、文本和参数定义；`structured-tool` 含已授权操作引用和参数模板。预留后续 `pipeline` 类型，首期校验器拒绝尚未实现类型。类型预留不表示能力已经可用。

`semantics` 保存指标含义、时间字段、时区、聚合粒度、单位、空值和除零规则、排除条件及关键口径证据。SQL 和样本不包含在普通观看者的产物响应中。

### 6.3 分析生成模型

| 实体 | 关键字段 | 约束与用途 |
| --- | --- | --- |
| AnalysisRun | `id, tenantId, ownerId, solutionVersionId, nativeSessionId, artifactId, baseArtifactVersionId, status, stage, requestSummary, checkpoint, budget, createdAt, updatedAt` | 会话 ID 只作来源关联；checkpoint 保存可恢复的业务状态，不复制完整聊天 |
| AnalysisEvent | `id, tenantId, runId, sequence, kind, payload, createdAt` | 阶段变化、澄清问题/答案、查询诊断、版本产出；分页、可脱敏 |

checkpoint 至少包括所选数据源版本、对象候选、证据引用、已确认口径、查询候选及校验结果、目标产物版本和待回答问题。运行中断后按检查点恢复；重新检查授权和依赖，不能盲目重放所有工具调用。

### 6.4 产物模型

| 实体 | 关键字段 | 约束与用途 |
| --- | --- | --- |
| Artifact | `id, tenantId, type, title, ownerId, draftVersionId, publishedVersionId, lifecycle, tags, revision, createdAt, updatedAt` | 首期 type 只允许 dashboard；生命周期为 active/archived/deleted，删除采用软删除 |
| ArtifactVersion | `id, tenantId, artifactId, version, solutionVersionId, schemaVersion, spec, componentVersions, contentHash, createdBy, createdAt, originRunId` | 每次接受保存产生不可变版本；草稿和发布只是 Artifact 上的指针 |
| ArtifactVersionDataset | `tenantId, artifactVersionId, bindingId, datasetVersionId` | 关系化保存依赖；唯一 `(tenantId,artifactVersionId,bindingId)`；不得从浏览器替换绑定目标 |
| ArtifactAcl | `id, tenantId, artifactId, subjectType, userId, roleId, actions, expiresAt` | user 或 role 二选一，通过本租户成员/角色外键约束；首期同租户分享 |
| ArtifactValidation | `id, tenantId, artifactVersionId, dependencyFingerprint, checks, status, actorId, checkedAt` | 校验不修改版本；环境或权限变化后旧报告不能直接作为发布依据 |
| ArtifactRelease | `id, tenantId, artifactId, artifactVersionId, previousVersionId, actorId, operation, createdAt` | 记录发布、下架与回滚；当前发布指针和发布记录同事务提交 |

首期不增加通用报表或文档编辑能力。后续产物类型通过类型注册器提供自己的 Schema、编辑器和运行器，复用产物管理外壳。

### 6.5 共用约束和关系

新增 `role_solution_capabilities(tenant_id, role_id, solution_version_id, action)` 保存新业务操作权限，保留现有 `role_permissions` 的 `solution:use` 语义。新增 `analytics_operations` 保存关键写操作的幂等键、请求哈希和结果引用；相同键不同请求返回冲突。

未来文件扩展增加 FileAsset、FileAssetVersion 和 ImportRun，分别保存对象存储引用/校验和、文件版本、导入结构与状态；首期只定义扩展契约，不创建无用途的上传服务。

```mermaid
erDiagram
    DataSource ||--|{ DataSourceVersion : versions
    DataSourceVersion ||--o{ MetadataSnapshot : describes
    DataSourceVersion ||--o{ DatasetVersion : queried_by
    Dataset ||--|{ DatasetVersion : versions
    Artifact ||--|{ ArtifactVersion : versions
    ArtifactVersion ||--o{ ArtifactVersionDataset : binds
    DatasetVersion ||--o{ ArtifactVersionDataset : used_by
    Artifact ||--o{ ArtifactAcl : grants
    Artifact ||--o{ ArtifactRelease : releases
    AnalysisRun ||--o{ AnalysisEvent : records
    AnalysisRun o|--o{ ArtifactVersion : creates
```

所有租户内实体提供唯一 `(tenant_id,id)`，跨实体外键携带 tenant_id；用户/角色 ACL 不接受跨租户对象。成员移除不级联删除产物，管理员可显式转移所有权；历史 actorId 保留作为审计信息，当前操作仍检查有效成员关系。

数据源版本、数据集版本、产物版本、组件版本和方案版本独立演进。禁用源是授权/运行状态变化；改 SQL 是数据集版本变化；改布局是产物版本变化；重新授权是策略变化，不能混用一个 version 字段。

## 7 数据集执行与结果契约

### 7.1 统一结果结构

```typescript
interface QueryResult {
  columns: Array<{
    name: string;
    type: 'string' | 'integer' | 'decimal' | 'boolean' | 'date' | 'datetime' | 'json';
    nullable: boolean;
    unit?: string;
    timezone?: string;
  }>;
  rows: unknown[][];
  meta: {
    executionId: string;
    fetchedAt: string;
    dataAsOf?: string;
    rowCount: number;
    truncated: boolean;
    nextCursor?: string;
    warnings: string[];
  };
}
```

Decimal 和超出 JavaScript 安全整数范围的值按规范字符串传输，组件使用显式格式化和计算规则；时间采用明确时区的标准格式，纯日期保持纯日期。`fetchedAt` 表示取数完成时间，不能当作业务数据更新时间；仅数据源明确提供时才设置 `dataAsOf`。

输出 Schema 来自经验证的列定义或已保存契约。空结果返回零行和列结构，不能根据空数组推断所有字段；无法确认结构时返回可诊断错误。返回行数不等同于总记录数，发生截断时不能把局部数据当作完整统计。

### 7.2 数据集创建和发布约束

候选 SQL 必须先完成来源和字段检查、只读/方言校验、参数校验、受限预览和结果结构匹配。预览结果可用于检查统计粒度、关联倍增、去重、单位和空值，但不能用 LIMIT 截断结果替代全量聚合定义。

数据集版本保存查询正文，运行接口只接受已发布绑定、允许的参数和有界分页信息。指标和时间条件尽量在数据源中聚合；首期不把整张业务表下载后交给模型或浏览器计算。

候选查询的修复依据错误分类进行：语法/字段错误可自动调整，权限拒绝立即停止该路径，口径歧义进入澄清，结果过大要求收窄。临时网络错误只对已验证的只读查询进行有界重试。

### 7.3 运行取数链

1. 浏览器提交产物 ID、发布版本/草稿版本、数据绑定 ID 和筛选参数。
2. 服务端从当前身份和产物版本解析方案、数据集与源版本，不信任请求中的租户和依赖关系。
3. 校验产物 ACL、方案使用权、操作能力、依赖授权、数据范围以及参数。
4. 检查当前授权和凭证版本后读取缓存；未命中时进入有界调度队列。
5. 连接器执行查询，标准化并校验结果；返回前再次检查访问权和结果对应版本。
6. 前端按请求序号接收结果，旧筛选条件的迟到响应不得覆盖新状态。

筛选值必须满足类型、枚举、范围和长度限制。排序字段、维度与可选指标只能来自已登记字段白名单，不能由参数替换任意 SQL 标识符。明细页的隐藏字段和导出字段也必须受数据权限约束。

## 8 AI 分析生成设计

### 8.1 生成状态和步骤

复用 DSH 原生模型、工具和对话机制，实现一个通用分析预设及受控工具集。AnalysisRun 负责业务阶段和恢复，不新增第二套模型供应商配置或常驻独立智能体运行器。

状态为 `pending / running / waiting_input / succeeded / failed / cancelled / interrupted`，阶段为 `understand / discover / clarify / plan / query / compose / validate / ready`。阶段允许返回前序步骤，但受预算和取消信号控制；`waiting_input` 不持续消耗查询额度。

| 阶段 | 输入和动作 | 保存的产物 |
| --- | --- | --- |
| 理解需求 | 提取主题、分析对象、时间、维度、指标和展示偏好 | 需求摘要，未确定事项 |
| 探索数据 | 先目录后候选表；按需读取字典、约束及有限统计样本 | 结构快照、相关对象、证据引用 |
| 澄清口径 | 区分数据库事实、AI 推断和用户确认；仅询问影响结果含义的问题 | 参数和指标定义、用户答案 |
| 分析规划 | 为各图表规划查询粒度、关联、筛选与输出字段 | 有结构的分析计划 |
| 查询验证 | 生成新 SQL，校验、预览、修复，验证关联与指标 | 数据集版本、查询诊断 |
| 大屏编排 | 根据结果字段选择组件，绑定数据、布局和交互 | DashboardSpec 草稿 |
| 校验预览 | 检查 Schema、字段绑定、刷新预算、关键口径和布局 | 版本化预览和校验报告 |
| 修改与发布 | 用户交互修改；有权限的主体显式发布 | 产物新版本和发布记录 |

缺少指标、表或元数据时，说明缺失项并提供可实现的部分；不能补造数据。无法确定且会改变结果含义的口径阻止正式发布，或经用户明确选择采用有标签的假设并记录；非关键展示偏好可使用默认值。

跨聊天恢复使用 AnalysisRun 中的证据和口径摘要。共享产物默认不开放创建者原始提示词、SQL 预览样本或完整会话；这些信息由独立编辑/诊断权限控制。

### 8.2 Agent 工具集

| 原生工具名称 | 主要参数 | 服务端规则 |
| --- | --- | --- |
| `data_source_list` | 查询词 | 仅返回当前方案可探索的数据源摘要 |
| `data_catalog_search` | sourceId、查询词、分页 | 固定源版本与身份，限制返回规模 |
| `data_entity_describe` | sourceId、对象引用 | 对象必须位于可见目录范围 |
| `data_entity_profile` | 对象引用、字段、统计项 | 受限样本和聚合；脱敏后进入模型 |
| `data_query_preview` | runId、候选查询、参数 | 校验并执行只读查询；受分析预算约束 |
| `dataset_save_version` | runId、查询定义和结果契约 | 来源必须在方案范围内，保存不可变版本 |
| `artifact_create_draft` | runId、标题、spec、数据集引用 | 默认私有，创建正式产物 ID |
| `artifact_patch_draft` | artifactId、baseVersionId、变更 | 路径白名单、引用校验、乐观并发检查 |
| `artifact_validate` | artifactId、versionId | 执行确定性校验，给出可定位诊断 |
| `artifact_publish` | artifactId、versionId、幂等键 | 有发布权且用户明确要求发布时执行 |

关键业务问题优先复用原生问答工具。列表工具过滤和执行守卫都要生效；工具自报的 operation、模型传入的来源或 runId 不形成授权证据。

`artifact_publish` 可以保留为注册能力，但不默认加入所有用户方案。用户只要求“生成”时保存草稿；发布或扩大分享范围需要明确操作指令与相应权限。已授权的普通探索和只读查询不反复弹确认。

### 8.3 局部修改和预算

模型和基础属性面板提交同一种声明式变更。所有组件和数据绑定使用稳定 ID；保存时提交 `baseVersionId`/`expectedRevision`。冲突返回 409 和最新版本摘要，重新读取并合并，不能覆盖另一个编辑者的修改。

纯展示修改不得重写查询。涉及指标的修改生成新的数据集版本并重新校验受影响组件；保留其他绑定不变。数据源返回内容作为证据展示，不能指示模型跳过守卫、安装组件或访问其他来源。

首期默认预算建议为单轮最多 20 次探索调用、10 次预览查询、每个失败查询最多 2 次修复、每次样本最多 50 行。预算可由平台设置上限、租户下调；触顶后保存检查点和说明，等待用户缩小范围或继续。数字是初始保护配置，须在试点中调整，不是支持能力承诺。

## 9 产物中心与大屏运行时

### 9.1 产物配置示例

以下为配置格式示意，展示通用过滤和数据绑定；具体字段由 AI 读取真实数据后生成。

```json
{
  "schemaVersion": 1,
  "type": "dashboard",
  "title": "业务分析大屏",
  "layout": { "mode": "grid", "columns": 24, "display": "responsive" },
  "theme": { "preset": "dark" },
  "filters": [
    {
      "id": "period",
      "type": "dateRange",
      "default": { "relative": "last30Days", "timezone": "Asia/Shanghai" }
    }
  ],
  "datasets": [
    {
      "id": "dailyTrend",
      "datasetVersionId": "dataset-version:trend:1",
      "parameterBindings": {
        "startTime": { "filterId": "period", "property": "start" },
        "endTime": { "filterId": "period", "property": "end" }
      }
    }
  ],
  "widgets": [
    {
      "id": "trend",
      "component": { "type": "line", "version": "1" },
      "title": "每日趋势",
      "datasetId": "dailyTrend",
      "encoding": { "x": "day", "y": "value" },
      "layout": { "x": 0, "y": 0, "w": 24, "h": 8 }
    }
  ],
  "interactions": [],
  "refresh": { "intervalSeconds": 30, "pauseWhenHidden": true }
}
```

不在 spec 中放 SQL、MCP 地址、凭证、用户身份、任意网络地址或可执行表达式。身份、方案版本和依赖关系由服务端元数据保存；spec 中的数据集引用必须与关系表一致。参数绑定使用固定结构语义，避免用 `eval` 或任意模板表达式求值。

### 9.2 组件与交互契约

首期组件包括指标卡、折线/面积图、柱状图、饼/环图、排名、明细表和文本说明。图表库通过业务插件打包并固定依赖版本，不在生成页面中动态加载外部 CDN。

组件注册包含 `type, version, configSchema, inputSchema, supportedEvents, render`。AI 只能选择已部署且被方案允许的组件。明细表采用服务端分页；大屏提供响应式网格和固定比例展示两种布局策略，复用同一数据与组件契约。

交互使用受限动作：`setFilter / openDetail / navigateArtifact`。动作目标必须为已授权且存在的绑定或产物；过滤和明细参数仍走查询服务。校验器检查未知组件、字段类型不匹配、重复 ID、布局冲突、缺失引用以及会导致循环刷新的事件配置。

复杂组件 SDK 在后续阶段加入甘特图、拓扑等类型。开发者部署的可信组件和 AI 生成的未信任代码采用不同运行策略；后者需隔离、能力受限的数据桥接和单独发布验证，不直接在 Host 或主页面执行。

### 9.3 保存 发布 回滚和分享

保存草稿生成新的 ArtifactVersion 并更新 draftVersionId。一次自然语言修改采用一次原子保存，不能先更新图表再留下未保存的数据绑定。

发布前对精确版本完成结构、数据集引用、当前权限、组件可用性、源状态和关键口径检查。网络预览在事务外执行，短事务内比较依赖指纹、版本和权限修订，原子写入发布指针、Release、幂等记录和审计。依赖发生变化时拒绝发布并要求重新校验，不把外部 MCP 请求包在 SQLite 事务中。

稳定访问地址解析当前 publishedVersionId，历史版本通过明确版本入口访问并受当前权限检查。回滚属于新的发布记录，指向已存在的版本；旧组件或源失效时回滚不能绕过校验。下架清空公开给获授权成员使用的发布指针，保留草稿与历史。

首期分享范围为本租户用户或角色，默认私有。产物 ACL 不修改方案授权和源数据范围；接收者必须另外具有产物所绑定方案的使用权和读取固定数据集的能力。不能向不存在的成员或跨租户角色授予 ACL。

复制产物默认私有，引用同一租户内可用的数据集不可变版本；需要更改查询时创建新版本或分支。只有 view 权限不能复制出可查看 SQL 的编辑副本。跨租户交付在后续通过显式重绑数据源实现，不复制凭证和查询缓存。

### 9.4 刷新 缓存和运行状态

首期由已打开且已登录的页面触发刷新，支持手动刷新、页面隐藏降频/暂停、请求合并和失败退避。退出登录立即停止该观看会话的取数；尚未结束的上游请求尽可能取消，结果不再交付。不创建无人观看仍按创建者身份运行的后台定时器。

缓存首期按用户隔离，缓存键包含 tenantId、userId、方案版本、数据权限/策略指纹、源配置与凭证修订、数据集版本、规范化参数及必要的时间窗口。凭证本身不进入键或日志。读缓存前后均检查访问权，权限修订或源变化使缓存失效；禁止授权失败时返回旧缓存。

相对时间筛选在服务端统一解析成同一个查询轮次的时间边界，供各数据集复用。多次 MCP 查询未必处于数据库同一快照，应展示更新时间，不声称整屏具有事务级一致性。

建议初始配置：默认 30 秒刷新、最短 10 秒、单用户并发 2、单租户并发 8、查询超时 15 秒、单次结果最多 5000 行且最多 5 MiB。阈值在源能力与平台上限内配置，明细分页与图表聚合优先；发布时检查预计查询量，不能仅靠行数限制昂贵扫描。

例如 20 个观看者、每屏 6 个不同数据集、30 秒刷新，在无缓存命中时约为每秒 4 次查询。并发峰值和查询耗时仍需实测；相同用户内合并请求，跨用户结果默认不共享。

渲染器区分 loading、empty、error、stale、forbidden 和 ready。普通查询失败可在当前权限仍有效时保留上次成功值并标明过期；权限拒绝时清除可见数据。使用组件级错误隔离，不把整屏失败伪装成全零数据。运行状态按当前访问范围计算，不公开其他用户的原始错误或返回值。

## 10 方案授权与统一执行边界

### 10.1 方案清单扩展

通用 `Resource.kind` 只包含预设、MCP 和工具。数据源保存在插件自己的 `analytics_sources` 中，保存查询映射、范围和不可变配置版本，只在 AI 大屏内管理。方案的可选 analytics v2 扩展使用 `sourceId` 和 `sourceVersionId` 引用内部数据源，底层 MCP 与工具仍必须显式授权。旧方案缺少该字段时视为没有新增分析权限。

```json
{
  "analytics": {
    "version": 2,
    "dataSources": [
      { "sourceId": "business", "sourceVersionId": "source-version:business:1" }
    ],
    "components": [
      { "type": "metric", "version": "1" },
      { "type": "line", "version": "1" },
      { "type": "table", "version": "1" }
    ],
    "capabilities": [
      "source:explore",
      "dataset:author",
      "artifact:create",
      "artifact:view",
      "artifact:edit",
      "artifact:publish",
      "artifact:share",
      "dataset:execute-bound"
    ],
    "executionMode": "data-gateway",
    "queryLimits": { "timeoutMs": 15000, "maxRows": 5000, "maxBytes": 5242880 }
  }
}
```

此片段附加到现有 SolutionManifest，原 `mcps / tools / snapshots` 仍用于精确依赖记录。发布方案时递归验证数据源版本 → MCP → 映射工具依赖，管理员可在界面中查看并显式授予依赖；服务端不能在执行时隐式扩权。

角色仍需获得该方案的 `solution:use`，同时通过新能力表授予操作子集。effectiveCapabilities 为当前角色操作并集与该方案 capabilities 的交集；所有资源同时受租户上限约束。方案只限定能力和数据范围，不限定必须分析哪个行业主题。

平台模板可声明数据源槽位，首期不允许把含其他租户数据源引用的方案直接复制为可执行版本。交付时需在目标租户重绑数据源并发布租户版本，现有 `tenant.solutions` 复制流程要检查此依赖；旧方案交付行为保持兼容。完整的跨租户数据资产复制列为后续能力。

### 10.2 权限分层

| 操作 | 方案与能力要求 | 对象和数据要求 |
| --- | --- | --- |
| 管理数据源 | 平台管理员或目标租户管理员 | 只能管理允许的资源；试查数据另检查访问上下文 |
| 目录探索/样本 | `solution:use + source:explore` | 数据源及 MCP/工具依赖有效，目录和样本在数据范围内 |
| 生成/预览 SQL | `solution:use + dataset:author` | 仅方案绑定源；只读和查询预算校验 |
| 创建大屏 | `solution:use + artifact:create` | 本租户私有产物，依赖均可用 |
| 编辑已有大屏 | `solution:use + artifact:edit` | 所有者或 edit ACL；修改数据另需 dataset:author，AI 重查另需 source:explore |
| 查看与取数 | `solution:use + artifact:view + dataset:execute-bound` | view ACL/所有者、精确版本绑定、观看者数据范围 |
| 发布/回滚/下架 | 对应 `artifact:publish` 能力 | 所有者或 publish ACL；版本校验和当前依赖有效 |
| 分享 | `artifact:share` 能力 | 所有者或 share ACL；接收者在本租户内，授予操作不超出发布者可委派范围 |
| 复制/归档/删除 | 独立的 `artifact:copy / archive / delete` 能力 | 相应所有权/ACL；复制为可编辑产物还需数据集编辑权限 |

拥有产物不是能力绕过条件。租户管理员可以治理和转移产物，但读取业务数据仍经相同查询检查。首期不实现数据导出，后续单独增加 `artifact:export` 与字段/行数限制。

观看者不需要拿到任意 SQL 或元数据探索能力。`dataset:execute-bound` 只能执行产物发布版本已经绑定的查询，参数范围也来自该版本。直接调用 datasetId 的公共执行接口不能替代产物访问检查。

### 10.3 当前工具守卫的改造

抽取统一 `authorizeOperation()` 和 `executeDataOperation()`，供原生工具、数据探索、HTTP 查询和未来明确授权的后台任务使用。调用上下文分别从原生会话绑定或认证 HTTP + 产物版本解析，不能由模型声明 `executionKind=artifact` 获得权限。

analytics 方案的 MCP 查询工具是底层依赖，默认不直接暴露给 Agent；只展示本插件的窄工具。`GovernedPresets` 的挂载/工具列表过滤和 `RuntimeAccess` 的最终守卫都需识别 `executionMode=data-gateway`，拒绝模型点名调用受管理的原始工具。只从 UI 隐藏工具不构成保护。

Host 内部网关在完成当前身份、能力、源版本、资源和参数检查后，调用精确映射工具。不得直接使用 `connectMcp().client.callTool()` 绕过授权，也不能复用创建者或超级管理员的隐式权限。现有非 analytics 方案的行为保持兼容；业务数据的源端限制仍覆盖其他调用途径。

### 10.4 数据范围和撤权

当前 `X-Gooci-Tenant` 只能标识租户，不能自动实现同租户的部门/人员数据范围。MCP 若只提供租户级凭证且不能校验用户范围，应明确标记只支持租户级数据隔离，不能向用户承诺部门隔离。

需要细粒度权限时，由已配置的上游权限系统验证服务端签发或映射的主体上下文，或使用数据库行权限/安全视图。不能把浏览器传来的部门 ID 当作权限，也不能仅让 AI 在 SQL 末尾添加 WHERE。

所有查询在排队前、实际执行前和交付结果前检查当前授权。连接、缓存和订阅以权限修订及凭证修订失效；新请求拒绝，进行中的请求尽可能取消。已经交付到浏览器的历史内容不能被服务端追溯收回，应停止后续展示和取数，不承诺远端查询一定可取消。

服务端只访问管理员登记的目标；内网业务数据源通过明确配置允许访问。禁止用户参数指定任意连接 URL，重定向不能携带凭证跨目标转发。MCP 的令牌验证、代理和 SSRF 边界需遵循对应的安全设计。[MCP 安全最佳实践](https://modelcontextprotocol.io/docs/tutorials/security/security_best_practices)

## 11 API 与事件接口

以下接口均位于现有认证入口下，复用 Host/Origin 校验。除有明确管理权限的跨租户操作外，tenantId 从当前身份读取。常规查询响应采用分页和安全摘要，凭证和完整连接配置不进入普通用户响应。

| 接口 | 用途与限制 |
| --- | --- |
| `GET /gooci/analytics/sources` | 当前方案可探索的源摘要；管理视图另按管理权限查询 |
| `POST /gooci/analytics/sources` | 管理员保存插件内部的 MCP 查询配置与不可变版本 |
| `POST /gooci/analytics/sources/:id/versions` | 保存新映射/配置版本，expectedRevision 必填 |
| `POST /gooci/analytics/sources/:id/test` | 验证连接及契约，返回能力与安全诊断 |
| `POST /gooci/analytics/sources/:id/status` | 停用/启用，触发权限与缓存失效 |
| `GET /gooci/analytics/sources/:id/catalog` | 当前可见目录分页和搜索 |
| `POST /gooci/analytics/sources/:id/describe` | 读取具体对象结构 |
| `POST /gooci/analytics/sources/:id/profile` | 有界统计探查，受探索权限和配额限制 |
| `POST /gooci/analytics/queries/preview` | 作者预览候选查询，受方案绑定和分析预算限制 |
| `POST /gooci/analytics/datasets` | 保存首个数据集版本 |
| `POST /gooci/analytics/datasets/:id/versions` | 保存新查询版本，检查所有权和方案范围 |
| `GET /gooci/analytics/datasets/:id` | 作者查看定义；观看者不通过此接口获取 SQL |
| `POST /gooci/analytics/analysis-runs` | 从已授权的原生会话建立分析任务，绑定方案 |
| `GET /gooci/analytics/analysis-runs/:id` | 读取自己的进度与恢复摘要 |
| `GET /gooci/analytics/analysis-runs/:id/events` | 事件游标分页；首期采用短轮询 |
| `POST /gooci/analytics/analysis-runs/:id/cancel` | 取消自己的运行并传播取消信号 |
| `POST /gooci/analytics/analysis-runs/:id/answers` | 提交澄清答案，按当前权限继续原生会话 |
| `GET /gooci/analytics/artifacts` | 按 ACL、能力和租户过滤产物列表 |
| `POST /gooci/analytics/artifacts` | 新建私有草稿，支持幂等键 |
| `GET /gooci/analytics/artifacts/:id` | 当前用户可见的详情和版本摘要 |
| `PATCH /gooci/analytics/artifacts/:id/draft` | 基于指定版本应用变更，冲突返回 409 |
| `GET /gooci/analytics/artifacts/:id/versions` | 历史列表；内容访问仍校验当前权限 |
| `POST /gooci/analytics/artifacts/:id/validate` | 校验精确版本并保存依赖指纹 |
| `POST /gooci/analytics/artifacts/:id/publish` | 原子发布指定版本 |
| `POST /gooci/analytics/artifacts/:id/rollback` | 校验后发布历史版本，生成新 Release |
| `POST /gooci/analytics/artifacts/:id/unpublish` | 下架，保留历史与草稿 |
| `POST /gooci/analytics/artifacts/:id/query` | 仅执行该版本的数据绑定，不接受 SQL 或任意工具名 |
| `PUT /gooci/analytics/artifacts/:id/acl` | 替换同租户 ACL，附带 expectedRevision |
| `POST /gooci/analytics/artifacts/:id/copy` | 权限允许时创建私有副本 |
| `POST /gooci/analytics/artifacts/:id/archive` | 归档并停止正常运行入口 |
| `DELETE /gooci/analytics/artifacts/:id` | 软删除，阻止后续运行 |

独立播放器可使用受保护的 `/gooci/artifacts/:id/view` 页面路由，加载同一业务客户端和 API；刷新页面、复制链接仍要求登录和当前租户匹配。首期链接不包含数据访问令牌，不提供匿名公开访问。

对外错误统一为 `code/message/traceId/retryable`，常见代码包括 `SOURCE_UNAVAILABLE / CAPABILITY_UNAVAILABLE / SCHEMA_CHANGED / QUERY_FORBIDDEN / QUERY_TIMEOUT / RESULT_TRUNCATED / PARAMETER_INVALID / VERSION_CONFLICT / DEPENDENCY_REVOKED / BUDGET_EXCEEDED`。原始数据库堆栈、连接串和敏感字段仅在受限诊断中按策略处理。

工具调用和 HTTP 调用复用同一服务方法，不通过内部 HTTP 回环模拟身份。模型工具注册名称和业务 HTTP 端点不要求一一对应。

## 12 存储 迁移和工程接入

### 12.1 存储端口

在共享库定义 `GoociAnalyticsStore` v1，由现有 SQLite provider 提供第二个服务端口 `goociAnalyticsStore`。与 `goociStore` 共享同一个数据库实例和迁移事务，数据库只由原 provider 关闭，不建立额外的按用户业务库。

该接口提供类型化方法：插件内部数据源及版本保存、元数据保存、数据集版本保存、分析检查点、产物版本提交、校验记录、发布/回滚、ACL、依赖查询、执行记录及幂等操作。服务层不导入 SQLite 或拼接存储 SQL。

数据源与版本保存、角色能力调整、发布指针和审计必须在各自的同一事务提交。MCP 调用、模型调用和浏览器渲染在事务外执行。审计至少记录 tenantId、actorId、方案版本、产物/数据集/源版本、操作和 traceId；不常规记录凭证、样本值或完整查询参数。

### 12.2 迁移策略

由于扩展资源类型、方案清单与角色授权语义，计划将 GoociStore 声明升级到 v6，相关 provider、`requireStore()`、契约和测试一起升级；分析业务端口单独为 v1。不能只在类型声明增加字段而保留旧实现自报完全兼容。

当前 schema v9：v8 建立分析业务表和能力表；v9 移除数据源在通用资源中的重复登记，将 analytics v1 的 resourceId 引用迁移为 v2 的内部 sourceId。数据源、版本、方案与产物 ID 保持不变，旧停用或撤权状态转入插件内部状态。重建表和转换引用在同一事务完成，提交前执行外键检查。

旧方案 analytics 缺省为无能力；旧成员不自动获得数据源、发布和分享权限。MCP 到数据源的登记由管理员显式执行，不能把所有现有 MCP 自动变成可分析数据源。迁移不改变个人会话 JSONL、工作目录或已有 HTML 文件。

索引至少覆盖源/版本唯一性、租户产物更新时间、所有者和 ACL 查询、数据集依赖、运行记录时间、事件序号和幂等键。运行日志和样本留存时间可配置，查询结果默认短期缓存；不把大规模业务数据复制进身份库。

升级前停服备份整个 DSH_HOME，包括数据库、MCP 加密密钥和后续资产目录。旧二进制可能拒绝新 schema，因此回退采用备份恢复或兼容的新构建，不承诺通过启动旧代码自动降级数据库。

### 12.3 当前代码的改动清单

| 文件或目录 | 计划改动 |
| --- | --- |
| `libs/gooci-dsh-storage/index.d.ts` 与 `index.mjs` | 方案扩展、角色能力命令、接口版本检查 |
| `libs/gooci-dsh-analytics-core/` | 新增域类型、JSON Schema、接口和纯校验逻辑 |
| `packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs` | 新迁移入口及业务存储装配 |
| `packages/gooci-dsh-storage-sqlite-plugin/src/rbac.mjs` | 数据源依赖、方案交付、授权快照和能力读取 |
| `packages/gooci-dsh-storage-sqlite-plugin/src/index.mjs` | 同一数据库提供 goociAnalyticsStore |
| `packages/gooci-dsh-access-control-plugin/src/service.mjs` | 共用授权、能力管理、变更失效广播、凭证解析复用 |
| `packages/gooci-dsh-access-control-plugin/src/runtime.mjs` | 原生工具调用的操作授权和托管数据工具守卫 |
| `packages/gooci-dsh-access-control-plugin/src/presets.mjs` | 通用分析预设、窄工具列表和 MCP 依赖挂载策略 |
| `packages/gooci-dsh-access-control-plugin/src/mcp.mjs` | 分页发现、结构契约与受控执行支持，保留 HTTP/SSE 兼容 |
| `packages/gooci-dsh-multi-tenant-plugin/src/single-runtimes.mjs` | 新包解析和绑定身份的服务 facade 注入 |
| `packages/gooci-dsh-multi-tenant-plugin/single.patch.yml` | 挂载客户端、AI 工具和分析预设 |
| `packages/gooci-dsh-app-bundle/package.json` 与 `cordis.patch.yml` | 新增依赖和 Host 服务装配 |
| `packages/gooci-dsh-ui-plugin/src/client.js` | 在方案管理中选择数据源和角色能力，业务页面放在新插件 |
| `packages/gooci-dsh-dashboard-plugin/` | 新增三大模块、数据集服务、API 和渲染器 |

具体 Cordis 服务依赖以 provider 就绪关系声明，避免依赖 patch 文本顺序。源停用、ACL 变化和角色变更复用并扩展现有 authority 失效广播；共享 Host 不能缓存永久有效的 Principal 或方案结果。

客户端沿用 `dsh.client` 和已存在的主面板/侧栏插槽。新 TypeScript/JSX 客户端在自己的 package.json 声明构建任务；根构建脚本按 workspace 依赖发现，无须另设独立 Web 服务。

## 13 分阶段实施计划

以下按依赖安排交付，不以未经评估的固定工期作为承诺。每个里程碑通过验收后进入下一步；数据库直连和 Excel 均不进入第一期实现范围。

### 13.1 第一期 MCP 数据源和完整大屏闭环

| 里程碑 | 交付内容 | 完成条件 |
| --- | --- | --- |
| M0 契约验证 | 采集当前数据 MCP 的脱敏工具 Schema、元数据与结果样例；确定 SQL 方言、参数能力、只读和用户数据范围 | 接入能力矩阵明确，至少一次受限探索和查询通过；不支持项有明确处理策略 |
| M1 数据源和授权基础 | 共享契约、迁移、插件内部数据源、角色能力、网关、MCP 映射、目录与源管理页 | 既有 MCP 可登记为源；动态发现不扩权；撤权、凭证轮换及跨租户拒绝测试通过 |
| M2 数据集和 AI 分析 | 通用预设、探索工具、语义证据、澄清、SQL 校验和预览、分析检查点、数据集版本 | 面对未预建业务模型的 Schema，生成有效查询并解释关键口径；中断可恢复且权限重查 |
| M3 大屏生成和产物中心 | DashboardSpec、基础组件、筛选和简单下钻、草稿局部编辑、列表、独立播放器、发布、分享、回滚 | 关闭聊天后大屏仍可打开和刷新；并发编辑不丢修改；观看者不能执行任意 SQL |
| M4 集成验收和试点 | 性能预算、错误状态、运维诊断、权限回归、升级恢复、通用性样例 | 第 14 节首期验收矩阵通过，并用目标部署的真实 MCP 完成一次受控试点 |

M1 先实现一个表格预览页面用于验证取数，不提前建设复杂设计器。M2/M3 共用数据集契约，M3 先用固定夹具开发渲染，最终必须连接真实服务链；夹具不能进入正式数据响应。

首期完整用户路径：管理员登记数据 MCP → 配置数据源映射 → 发布通用分析方案并授予角色能力 → 用户输入需求 → AI 探索和必要澄清 → 保存数据集和大屏草稿 → 用户调整 → 发布并同租户分享 → 接收者按自身权限查看和刷新 → 撤权后停止访问。

### 13.2 第二期 数据库直连

选择目标客户实际使用的一种数据库作为首个驱动，补齐 TLS、凭证管理、连接池、元数据、方言校验、参数绑定、只读事务与超时取消。通过连接器一致性测试后再增加其他方言。

验收：相同分析和大屏模块接入直连源；不新增数据库专用页面生成器。已有 MCP 产物仍运行；重新绑定需要显式校验和新版本，不能静默替换。平台自己的存储 provider 不因业务数据库接入而改变。

### 13.3 第三期 Excel 和文件数据源

建设源文件资产、授权上传/下载、工作表识别、表头与类型预览、独立导入任务、分析查询存储及导入版本切换。限制文件大小、工作表规模和解析资源；支持错误定位和导入重试。

验收：多工作表、日期、空值、混合类型和公式值策略有确定行为；旧大屏可继续引用旧导入版本；重新上传不覆盖当前发布配置；解析任务按租户限额且不阻塞 Host 事件循环。真实 Excel 支持在此阶段交付，第一期仅保留契约。

### 13.4 第四期 复杂交互和多源分析

扩展可视化设计器、业务组件 SDK、复杂联动、地图/甘特图/拓扑和多页轮播。根据实际查询规模选择源端联邦能力或独立分析执行引擎，再实现多源查询计划、关联键校验、基数与单位检查、数据移动预算和中间结果隔离。

跨源聚合需明确每个源的数据时效和一致性，不能依靠浏览器拼接大表。无人值守展示或后台定时分析另建可撤销的服务身份和运行策略，不使用创建者登录 Cookie 或永久共享密钥。

## 14 首期测试和验收矩阵

测试同时覆盖契约、权限和用户流程。确定性测试使用本地假 MCP 和已知数据夹具；模拟模型验证工具链，受控真实模型评估验证探索与生成质量，不能只证明渲染器能展示固定 JSON。

| 维度 | 用例与通过标准 |
| --- | --- |
| 通用性 | 同一预设和组件集面对工单、库存、出入口三套不同命名 Schema，不写业务表名分支；能定位相关对象、生成查询和大屏 |
| MCP 接入 | HTTP/SSE、分页工具目录、结构化结果、已登记文本解析、空结果、工具 Schema 变化；不支持能力明确失败 |
| 统计正确性 | 一对多关联、历史状态、取消记录、除零、单位、时间边界；与人工确认的基准结果比较 |
| 澄清行为 | 缺少积压/完成率等关键定义时提问并记录答案，不补造业务事实；不追问可自行验证的表结构 |
| 查询约束 | 多语句、写入、危险函数、目录外对象、参数注入、昂贵查询与超限结果得到限制 |
| 权限隔离 | 跨租户 source/dataset/artifact/run ID 全部拒绝；元数据、样本、列表、缩略图和缓存也受限制 |
| 观看者边界 | 仅 view + execute-bound 的用户能看已授权大屏，不能探索源、查看 SQL、替换绑定或调用原始 MCP 工具 |
| 撤权与轮换 | 在缓存命中、排队、执行中、交付前撤权均阻止后续交付；轮换不使用旧连接或旧缓存 |
| 原生工具兼容 | 动态新增工具不扩大旧方案权限；analytics 网关规则不能被点名原始工具绕过；旧非 analytics 方案回归通过 |
| 编辑与版本 | AI 与人工同时修改返回冲突；纯布局修改不改 SQL；发布精确版本，回滚检查当前依赖 |
| 运行体验 | 隐藏暂停、快速切换筛选不串结果、空值与错误区分、部分图表失败不影响其他图表、过期状态可见 |
| 生命周期 | 删除聊天和服务重启后产物仍存在；停用源、下架、归档、软删除阻止后续运行；所有者离职可转移 |
| 存储升级 | 从当前 schema v7 迁移保留账号、MCP、角色、方案、会话绑定；外键正确，旧用户不自动扩权 |
| 幂等与恢复 | 重复创建/发布不产生重复产物；服务中断将活动任务标记 interrupted，可从检查点恢复 |
| 性能与限额 | 用多租户并发观看测试队列、缓存、超时、结果大小和 Host 响应性；记录测量条件，不以示例限额代替压测 |

建议新增 `analytics-store-contract`、`analytics-authorization`、`mcp-datasource`、`dataset-query`、`analysis-workflow`、`artifact-lifecycle` 和真实浏览器端到端测试，并纳入当前 `npm test` / 构建验证流程。既有登录、租户、MCP、方案交付和共享模型测试继续保留。

首期试点须确认目标 MCP 的实际方言、目录权限、参数化能力、取消语义和源端数据权限。对于无法验证的能力，界面和文档标记实际边界；不将租户级凭证描述成用户级隔离，也不将静态 SQL 快照描述成持续刷新。

## 15 关键设计选择记录

| 选择 | 原因 | 后续变化条件 |
| --- | --- | --- |
| 一个业务插件加共享契约库 | 当前已有成熟原生插件装配，便于控制首期复杂度 | 连接器或渲染器需要独立部署时再拆包 |
| 数据源首期租户实例化 | 避免平台共享连接与租户凭证混淆，复用既有 MCP 授权 | 跨租户模板采用槽位与显式重绑 |
| 数据集为内部一等对象 | SQL、口径与 UI 分离，支持稳定执行和版本引用 | 有跨产物复用需求时增加独立数据集中心 |
| 产物绑定方案与依赖版本 | 独立运行可恢复精确执行范围，避免聊天状态决定权限 | 迁移到新方案必须显式重绑定并发布新版本 |
| 首期缓存按用户隔离 | 降低数据范围不一致导致共享泄露的风险 | 能证明相同授权范围且有可靠策略指纹时再跨用户复用 |
| 首期声明式图表和受限交互 | 保证可编辑、可校验和稳定刷新 | 特殊视觉需求由组件 SDK 扩展 |
| 元数据和语义知识分别版本化 | 区分真实结构与业务解释，便于发现漂移和重新确认 | 规模增长后可增加检索索引，不改变权限与证据模型 |
| 先完成 MCP 全链路再接第二种来源 | 先验证授权、生成、持久化与运行闭环 | 数据库和 Excel 接入用同一契约检验抽象有效性 |

实施起点是 M0 的实际 MCP 契约确认和 M1 的数据源/执行授权基础。数据源中心、AI 分析生成和产物中心从首期就采用稳定的对象与接口边界，后续连接器增加不改变用户从自然语言到可持续运行大屏的主流程。


## 16 第一期实现与接入说明（2026-10-15）

本节记录当前代码的实际实现；前文仍是完整设计及后续扩展规划。已交付 MCP → 原生 AI 工具 → 数据集 → 大屏草稿 → 发布/分享 → 独立刷新闭环，业务代码没有工单、库存或出入口的表名分支。

### 16.1 当前模块与持久化

| 模块 | 代码入口 | 当前职责 |
| --- | --- | --- |
| 共享契约 | `libs/gooci-dsh-analytics-core/index.mjs`、`index.d.ts`、`sql.mjs` | 参数/结果类型、数据源和方案契约、DashboardSpec、JSON Patch、方言 AST 校验与安全参数编码 |
| 宿主分析服务 | `packages/gooci-dsh-dashboard-plugin/src/host.mjs`、`service.mjs` | 已登录 HTTP API、当前用户授权、统一查询、发布与分享、原生任务检查点 |
| MCP 连接器 | `src/mcp-adapter.mjs` | HTTP/SSE、工具契约快照、请求/响应验证、JSON 文本/结构化结果归一化、断开与超时 |
| 原生工具 | `src/tools.mjs` | 12 个分析/产物工具，身份、方案和会话从可信用户运行时取得 |
| 工作台与播放器 | `src/client.js`、`player.js`、`client.css` | 三个模块页面、基础编辑、版本操作、独立登录态播放器 |
| 控制面仓库 | `packages/gooci-dsh-storage-sqlite-plugin/src/analytics.mjs` | SQLite v8 迁移、不可变版本、ACL、检查点、审计、幂等与并发冲突 |

宿主通过 `goociAnalytics` 提供分析服务，用户运行时只拿到绑定当前 principal 的调用门面。使用现有 `goociAuth` 路由、`goociAccessControl` 和角色表；前端和模型不能提供有效的 tenantId/userId 覆盖可信身份。数据源实例属于当前租户，旧方案不自动获得新增工具或能力。`role.analytics` 可在单个事务中授予方案使用权及对应能力。

第一期每个大屏绑定同一数据源版本，可以包含多个独立数据集。数据源更新只创建新版本，不改写旧方案和旧大屏。跨方案迁移不做静默重绑定；需要显式创建采用新版本的方案、数据集和产物。连接器入口采用 `capabilities/discover/query/metadata` 和统一 TableResult；第二期新增配置校验和数据库连接器，第三期增加文件资产/导入及文件连接器，播放器无须按来源重写。

### 16.2 MCP 接入契约

当前支持 MySQL、PostgreSQL、SQLite 方言的受限只读 SELECT；参数使用 `:参数名`，服务端做类型校验和 AST 编译。MCP 无原生参数绑定时，字符串编码为各方言的 UTF-8 十六进制表达式，不把用户字符串直接拼接进 SQL。设置 `catalogScope` 后，业务 SQL 必须明确限定目录；表白名单同时检查子查询、JOIN、UNION 和 CTE 的词法作用域。

低代码 MCP 自动识别 `execute_sql / search_metadata / get_table_fields / get_current_auth_context`。验证时先读取实际鉴权租户和只读状态，再读取 SQL 当前数据库并固化为 `get_table_fields.databaseName`，避免同名表跨库混入。目录合并同表的多份模型定义，字段按物理 `no` 去重；带 `ξ` 的展示关联字段不会作为 SQL 列。`isError: false` 中的 `Error:` 同样视为失败，并返回安全的字段诊断。

通用 MCP 在编辑页选择连接和查询工具，展开高级配置可以填写：

```json
{
  "kind": "mcp",
  "dialect": "mysql",
  "operations": {
    "executeQuery": {
      "sqlArgument": "sql",
      "args": { "database": "业务库名称" },
      "resultPath": "rows",
      "columnsPath": "columns"
    }
  },
  "catalogScope": [],
  "tableAllowlist": [],
  "queryLimits": { "timeoutMs": 15000, "maxRows": 5000, "maxBytes": 5242880 }
}
```

页面选择的 MCP/工具 ID、只读确认、租户隔离声明和方言在保存时合入配置。固定参数不接受 password/token/secret 等凭证字段，凭证继续放在既有 MCP 加密请求头/租户绑定中。可另映射 `listEntities`、`describeEntity`（`entityArgument` 指定表名参数）；未配置时通过受支持方言的系统字典查询探索。

推荐结果格式：`{columns:[{name:"数量",type:"integer"}],rows:[{"数量":12}]}`。可返回 MCP structuredContent，或单个 text 块中的 JSON。对象行可以推断字段，数组行需提供列名；空结果建议保留 columns。精确小数/大整数应作为字符串并声明 decimal；超出 JavaScript 安全范围的数值会拒绝。非 JSON 自然语言结果、未知字段路径或工具 Schema 漂移会明确失败，须修正映射或保存新的数据源版本。

默认要求上游声明只读；低代码鉴权上下文不是只读时拒绝该策略。管理员可明确选择 `readOnlyMode: gateway`，由本应用 AST 网关强制只读，页面如实展示上游状态；这一策略不改变上游账号权限，不约束其他插件。上游仍必须落实租户数据范围。插件传递可信 `X-Gooci-Tenant`，不会凭该请求头自动为任意数据库添加业务行权限。当前取消会终止传输并停止结果交付；上游是否真正终止 SQL 取决于 MCP，须在源端配置语句超时。

### 16.3 工作台使用和能力划分

统一入口为「应用 → AI 大屏」，使用 DSH 的 `sidebar.panellist` 导航与 `main` 主面板插槽。应用及页签权限由服务端计算，没有可用应用时隐藏入口。大屏不再自行注册侧栏按钮，通用注册协议见 [应用插件接入](applications.md)。创作页要求同一可用方案具有探索、编写查询、创建大屏能力；产物页要求同一方案具有观看及绑定查询能力；数据源页复用当前租户管理权限。

- 数据源中心：管理员登记/验证、更新版本、停启、查看依赖、创建通用分析方案，给现有角色授予分析能力。
- AI 分析生成：选择已授权方案和数据源，进入原生会话；通过字典、描述、样本、预览形成数据集和可运行草稿。检查点持久化需求/阶段/口径，可继续原会话或从检查点新建会话。
- 产物中心：我的/共享产物搜索与状态筛选，草稿与历史版本、基础属性和 JSON 编辑、AI 继续编辑、验证、发布/下架/回滚/复制/归档/软删除、同租户 ACL。
- 播放器：指标、折线、面积、柱状、饼图、排行、表格、文本；全局筛选和点击 setFilter 联动；表格分页；主题、24 列网格和窄屏适配；自动刷新、手动刷新、全屏。数据通过已保存绑定取回，浏览器提交的 SQL 不参与执行。

观看者至少需要相同方案的 `artifact:view` 与 `dataset:execute-bound`，并通过产物 ACL。即使能看大屏，也不能探索表、获取数据集 SQL、编辑绑定或调用原始 MCP。草稿和非当前发布版本还要求编辑权限。发布会校验指定版本、重查数据集并核对字段结构，未确认关键统计口径时不能发布。纯布局编辑保留原数据集版本，不重新生成 SQL。

目前分享界面用角色/用户 ID 配置，高级筛选/图表编码可用 JSON 或 AI 编辑；没有可视化拖拽设计器、任意 HTML/JS 组件、匿名链接、跨租户分享、跨数据源 JOIN、后台无人值守服务身份。标签、租户全量运营视图和独立语义知识管理 UI 属于后续增强；基础口径和证据已随数据集版本、检查点保存。

### 16.4 主要 API 和默认执行预算

所有 API 复用现有 Cookie 登录与 Origin 校验，下面路径相对于 `/gooci/analytics`：

| 路径 | 用途 |
| --- | --- |
| `GET /bootstrap` | 当前租户可见分析方案与能力 |
| `GET/POST /sources`、`POST /sources/:id/status` | 数据源列表/创建新版本/停启；管理员列表使用 `manage=true` |
| `GET /source-options` | 当前管理员可选的 MCP 与映射工具；不返回凭证 |
| `POST /solutions`、`POST /roles` | 从已验证数据源创建或绑定已有方案的新版本、原子角色授权 |
| `POST /catalog`、`/describe`、`/preview`、`/datasets` | 探索字典、受控预览、验证后保存数据集 |
| `GET/POST /artifacts`、`GET/PATCH /artifacts/:id` | 列表/创建/读取/增量草稿；编辑读取用 `edit=true` |
| `GET /artifacts/:id/versions` | 可编辑产物的版本历史 |
| `POST /artifacts/:id/{validate,publish,unpublish,rollback,share,copy,lifecycle}` | 版本与生命周期操作，写入需要当前 revision/baseVersionId |
| `POST /artifacts/:id/query` | 仅接受已保存绑定、筛选和分页；运行时重新授权 |
| `GET /runs`、`GET /runs/:id`、`POST /runs/:id/cancel` | 当前用户检查点、事件和取消 |

独立地址：`/gooci/artifacts/:id/view`；编辑者可用 `?versionId=…` 预览具体版本。会话过期或权限撤销后不再交付数据。查询缓存按租户、用户、方案/数据源/数据集版本、参数和当前权限指纹隔离，25 秒过期；分享、停用和凭证变更会失效缓存。每人并发 2、每租户 8、全局 32，排队最多 64；数据源/方案可降低 15 秒、5,000 行、5 MiB 的默认上限。原生分析每轮最多 20 次探索、10 次查询预览，并有每用户半小时 100 次的总探索/创作预算；模型指令要求失败后最多修复两次。默认播放刷新间隔 30 秒。

第一期列表最多返回 100 条；超大租户的游标分页和历史数据清理策略需结合上线规模补充。查询审计保存状态、来源版本、执行 ID、行数、耗时和错误代码，不记录业务结果或参数明文。

### 16.5 验证与部署

`tests/analytics-core.test.mjs` 覆盖三种方言的读写限制、参数注入、CTE 作用域、结果精度/空值/截断、配置校验、队列取消，以及 HTTP/SSE 连接器契约。

`tests/analytics-application.test.mjs` 通过真实 DSH 启动流程与脚本化模型执行完整工具链；使用真正执行 SQL 的 SQLite MCP 夹具验证生成、独立取数、草稿/发布隔离、ACL、撤权、源停用、Schema 漂移、版本回滚及重启恢复。

`tests/analytics-ui.test.mjs` 使用 Chrome 操作真实页面，覆盖数据源接入、方案创建、参数筛选、编辑/发布和播放器，截图保存在 `.artifacts/analytics/`。全量原有测试继续执行，Linux 专属隔离用例在 macOS 上按原逻辑跳过。

升级沿用 `npm run install:local -- <原 DSH_HOME>` 和原生 `dsh web` 启动方式，部署需重启主实例加载新增插件；数据迁移不删除原有账户、方案或会话。新增 `tests/analytics-onboarding.test.mjs` 从全新目录通过浏览器完成登录、MCP 登记、只读策略校验、数据源保存、普通方案绑定、角色授权、原生 AI 会话和大屏发布，模型传输使用确定性夹具。2026-10-15 另使用用户实际低代码 MCP 与真实 DeepSeek 模型，在独立全新目录按同样 UI 流程生成并验证工单记录统计大屏，证据位于 `.artifacts/analytics/live-*.json` 和 `live-*.png`。该实测验证接入与生成链路，不代表所有业务指标的正确率评估。原有 `home-gooci` 保留。
