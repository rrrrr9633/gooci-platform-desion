# M1 函数修订与 dev 试运行

本文说明 [AI 原生应用平台设计](ai-native-app-plan.md) 第 12 节 M1 中由本仓库实现的部分：应用修订与 dev 指针、函数调用接口、Worker 调度（备用与常驻 Worker）、试运行与诊断、`ctx.fail(code, message)`。DSH 插件（app-studio）、页面 SDK 与预览传输在插件侧。

M3 起函数没有平台终端用户：没有测试用户、`actAs`、应用角色和 `ctx.user`。应用如果需要用户与角色，作为自己的业务表设计（见设计文档第 2 节）。

## 1. 模块与执行边界

| 组件 | 进程 | 职责 |
| --- | --- | --- |
| `runtime-control` | API | V3 控制表；`AppRevisionService` 校验 app.json 与源码、内容寻址保存修订、移动 dev 指针 |
| `runtime-migration` | API | `executionAccess` 为单次调用签发应用 schema 的数据能力；`CapacityGate` 数据库并发与排队；共享登录角色 |
| `runtime-dispatcher` | API | 鉴权、取得数据库并发许可、签发执行信封、在固定的 Worker 池（`WorkerPool`）中分配执行槽、作为数据代理执行 Worker 的能力调用（`InvocationHost`）、提交或回滚与结果映射。不加载 GraalJS |
| `runtime-worker` | 独立 JVM | `--dispatch --slots N` 模式：预热后输出 `ready`，首行握手取得本进程的信封密钥；同时最多执行 N 个调用，服务任何租户、应用与环境，每个调用一个新 context；数据操作以 `call` 行交给 dispatcher。不持有任何数据库凭据或连接，不需要网络 |
| `runtime-sdk` / `runtime-engine-graal` | Worker / API | Worker：GraalJS 沙箱与纯计算能力；API：`InvocationHost`（事务、数据轨迹、锁存的失败、提交决定）；`ctx.fail(code, message)` |

```mermaid
sequenceDiagram
    participant P as DSH 插件（开发者令牌）
    participant A as runtime-api / dispatcher
    participant C as 控制库
    participant W as Worker JVM
    participant B as 应用 dev schema
    P->>A: POST .../functions/createOrder:run {input, dryRun}
    A->>C: 校验开发者权限；读取 dev 修订与函数源码（复核 SHA-256 与当前规则的校验记录）
    opt 无当前规则的成功记录
        A->>W: 独立源码校验（不执行模块、不提供数据能力）
        W-->>A: 校验结果
        A->>C: 仅持久保存成功结果
    end
    A->>A: 取得数据库并发许可（最多排队 1 秒）；用该 Worker 的密钥签名信封（channel=dev）
    A->>W: stdin：信封 + 签名 + 源码 + 输入（不含任何凭据）
    W->>W: 验签、有效期、渠道、源码/输入哈希
    W->>A: stdout：call 行（ctx.db.insert …）
    A->>B: 共享登录角色 SET LOCAL ROLE 应用运行角色，执行
    A-->>W: stdin：答复
    W-->>A: stdout 一行结果（函数返回值或引擎诊断）
    A->>B: 提交（试运行时回滚）
    A-->>P: 结果、日志、数据轨迹、诊断、耗时
```

- 只执行已登记修订中的函数；没有接收源码并执行的接口。
- 信封签名覆盖执行 ID、租户、应用、环境、修订、函数、源码与输入的 SHA-256、调用渠道（`dev`，M4 起 `publish`）、试运行标记、期限和有效期（30 秒）。M5 起签名为 HMAC-SHA256：dispatcher 启动每个 Worker 时生成一把随机密钥，作为 stdin 第一行（握手）交给它，之后该 Worker 的信封都用这把密钥签名；不再配置 Ed25519 密钥对（Ed25519 签名与验签每次调用约 0.7 ms CPU）。Worker 验签前不使用 stdin 中的任何内容。
- Worker 不持有数据库凭据或连接（M5，D1）：沙箱中的 `ctx.db`、`ctx.tx`、`ctx.fail` 与诊断位置经 `HostCapability` 以 `call` 行发给 dispatcher，dispatcher 的 `InvocationHost` 在 API 进程中执行（共享登录角色，每个事务 `SET LOCAL ROLE` 应用运行角色），把答复写回 stdin。dispatcher 只接受它派给该 Worker、尚未结束的执行 ID 与递增的序号，其他消息视为平台失败并回收 Worker。提交由 dispatcher 决定：函数正常返回且没有锁存的失败才提交，试运行一律回滚；Worker 只报告函数自身的结果（`guest: RETURNED` 或 `FAILED` 加引擎诊断），声称业务或数据失败的诊断按 Worker 失败处理。dev 的 seed 也由 dispatcher 插入。Worker 的命令可以放进没有网络的沙箱（开发机：`sandbox-exec` 拒绝网络，见 `prepare-dev.sh`）。
- Worker 的 stdout 只承载协议行（能力调用与结果）；库日志被重定向到 stderr。Worker 失败时，dispatcher 只把 stderr 尾部写入服务端日志，不返回给调用方。
- 并发：每次调用在签发信封前取得一个“数据库并发”许可（`dsh.capacity.db-concurrency`，与页面查询、dev 数据接口共用），用满后最多排队 1 秒，等待的租户中持有许可最少的先出队；超时返回 `429 RESOURCE_LIMIT`（`details.rule` 为 `queue_timeout` 或 `queue_full`，带 `Retry-After: 1`）。不按租户或应用设上限。响应的 `timing.queueMs` 是排队时间。见 [M5 容量与排队设计](m5-capacity.md)。
- Worker 池（M5 第三阶段，D2）：dispatcher 启动时就启动 `workers` 个 Worker 进程（默认为数据库并发 ÷ `worker-slots` 向上取整），每个进程同时最多执行 `worker-slots` 个调用（默认 8）。进程不绑定租户、应用或环境：
  - 每个进程一个 UNTRUSTED isolate，内存上限按槽数放大（`max(256, 128 + 槽数 × (32 + 16))` MB，8 个槽为 512 MB）；每次调用在全新的 context 中执行（后台预先建好最多 4 个干净的 context），应用代码的全局状态和对象不跨调用保留。同一进程中的调用可能属于不同租户，靠 context 互相隔开，isolate 把它们与宿主 JVM 隔开；Truffle 在 isolate 中编译的代码在 isolate 关闭时不会释放，共用 isolate 则同一源码只编译一次。
  - 分配：优先选已输出 `ready` 的进程，其次选未到期的，再选正在执行的调用最少的；新的应用环境不需要启动 JVM。
  - 能力调用、答复与结果都带执行 ID，在同一对管道上交错传输，由 dispatcher 按执行 ID 分发给各自的调用线程。
  - 期限：Worker 在 `deadline-ms` 到达时只取消对应的 context，进程继续服务其他调用；超过期限 5 秒（进程尚未 `ready` 时另加 `startup-budget-ms`）仍无回复，dispatcher 视进程为卡死并强制终止，同进程中正在执行的其他调用一起失败。
  - 应用层失败与超出限制只结束本次调用。拒绝的信封、能力通道异常、平台失败（`PLATFORM`）会让进程拒绝之后的信封并在回复中带 `retiring`，dispatcher 不再分配新调用，在途调用结束后关闭其 stdin 并启动替换进程。协议违规（不认识的输出、被拒绝的能力调用、输出超长）直接终止进程。
  - 轮换：进程服务满 `worker-reuse` 次或存活满 `worker-max-age-ms`（每个进程在 85%–100% 之间随机）后到期；到期进程继续服务，直到新进程 `ready` 后才排空并退出，避免轮换时请求落到正在预热的进程上。
  - Worker 建不起共用 isolate 时退回每次调用一个 isolate，每个回复都带 `retiring`，进程很快被替换。
- 源码检查缓存：同步修订时，先经私有签名管道交给 Worker 独立检查全部函数，再保存修订并移动 dev 指针。成功结果持久保存在 V8 控制表 `source_validations`，以租户、源码 SHA-256、校验规则版本为键；相同内容跨函数、修订和 API/Worker 重启复用。校验版本包含 acorn 与同步检查器的内容指纹；规则语义变化时还必须更新 `SourceValidation.VERSION` 的版本前缀。
- 校验只解析和检查 AST，不执行应用模块，也不提供数据库或其他宿主能力。它使用独立 context，预算为墙钟 10 秒、CPU 5 秒、guest heap 64 MiB、4000 万条语句，最多同时运行 2 个检查，复用现有 Worker 池。业务执行仍用原来的 200 万条语句、CPU 2 秒、guest heap 32 MiB 限制；源码检查不占用业务数据库并发许可或事务。
- 业务加载源码时必须找到当前规则的成功记录，签名信封才会带 `sourceChecked`。旧修订、源码变化、规则升级或缓存缺失会先补做检查；未通过或 Worker 不可用时拒绝执行。失败结果不会保存成成功记录，且同步失败不移动原来的 dev 指针。业务请求跳过 acorn/AST 解析，仍创建独立 context、执行模块并应用沙箱加固。
- `timing.workerStart`：`ready`（进程已预热）、`warming`（进程仍在预热，请求在管道中等待）或 `unavailable`（期限内没有可用进程）；`timing.workerCall` 是该进程服务的第几次调用。API 关闭时终止所有 Worker。

## 2. 配置

```bash
# 生成缺失的开发密钥和 .local/application-dispatch.yml（macOS 上 Worker 命令带拒绝网络的 sandbox-exec），不覆盖已有文件。
./scripts/prepare-dev.sh
./scripts/mvn.sh -B -ntp package -DskipTests
set -a; source .env; set +a
./scripts/run-api.sh
```

| 属性 | 默认 | 说明 |
| --- | --- | --- |
| `dsh.dispatch.enabled` | false | 开启函数调用接口；同时需要 `dsh.data.enabled=true` |
| `dsh.dispatch.worker-command` | 必填 | 启动 Worker 的命令前缀，dispatcher 自动追加 `--dispatch`；可以在前面加不给网络的沙箱 |
| `dsh.capacity.db-concurrency` | 32 | 数据库并发：同时持有业务事务的操作数，也是业务连接池大小；取代原 `max-concurrent` / `max-per-tenant`（已删除） |
| `dsh.capacity.queue-wait-ms` / `queue-limit` | 1000 / 5000 | 最长排队时间与排队数上限 |
| `dsh.dispatch.deadline-ms` | 5000 | 函数墙钟期限（数据代理中的事务上限仍为 5 秒） |
| `dsh.dispatch.startup-budget-ms` | 20000 | JVM 启动预算；超出 `startup + deadline + 2s` 时强制终止 |
| `dsh.dispatch.workers` | 数据库并发 ÷ `worker-slots`，向上取整 | Worker 进程数（1–256）。进程数 × 槽数少于数据库并发时启动告警，超出的调用持有许可等待空闲槽 |
| `dsh.dispatch.worker-slots` | 8 | 每个进程同时执行的调用数（1–64）；也决定该进程 isolate 的内存上限 |
| `dsh.dispatch.worker-reuse` | 1000000 | 一个进程服务这么多次调用后到期替换 |
| `dsh.dispatch.worker-max-age-ms` | 14400000 | 进程最长存活时间（1 分钟–24 小时），每个进程随机取 85%–100% |

不再需要 `dsh.dispatch.envelope-private-key-path` / `-public-key-path`、`standby-workers`、`idle-workers`、`worker-idle-ms`、`max-concurrent`、`max-per-tenant`，配置中保留也会被忽略。

Worker 可执行 JAR 带 `exec` 分类器：`runtime-worker/target/runtime-worker-0.1.0-SNAPSHOT-exec.jar`。

## 3. 接口

均需开发者访问令牌。路径前缀 `/v1/tenants/{tenantId}/apps/{appId}/envs`。完整契约见 [openapi-apps.yml](../runtime-api/src/main/resources/openapi-apps.yml)。

| 方法与路径 | 权限 | 说明 |
| --- | --- | --- |
| `POST /dev/revisions` | `action:execute`，应用 OWNER/EDITOR | 提交完整工作区快照，生成或复用修订并移动 dev 指针；新建 201，内容相同复用 200 |
| `GET /{dev\|prod}/revision` | `app:read` | 当前修订：清单、函数哈希与大小 |
| `POST /dev/functions/{name}:run` | `action:execute` | `{input, dryRun, seed}`；`dryRun` 默认 true；严格解析 |

### 3.1 提交修订

```json
{
  "manifest": {
    "code": "orders", "name": "订单管理",
    "pages": [{"path": "index.html", "title": "订单列表"}],
    "functions": {"createOrder": {"description": "扣减库存并下单"}},
    "entities": {"orders": {"pageRead": true}}
  },
  "functions": {"createOrder": "export default function (ctx, input) { ... }"}
}
```

请求体由本仓库严格解析：未知字段（包括已取消的 `roles`）、类型错误、重复键都会返回 `400`，并在 `details.path` 中给出位置（如 `manifest.roles`）。规则：

- `code` 必须等于应用登记时的编码（`[a-z][a-z0-9-]{1,31}`）；`name` 1–80 字符。
- 函数名为小写字母开头的 1–64 位字母、数字或 `_`；声明可为 `{}` 或 `{"description": "…"}`（≤200 字符）。`functions` 中的源码必须与清单一一对应。
- 页面为不含 `..` 的相对 `.html` 路径，最多 64 个。
- `entities.<实体>.pageRead` 为布尔值，默认 false；为 true 时页面可用 `app.query` 直接读取该实体。
- 单个函数 1 字节–256 KiB，合计不超过 4 MiB，最多 128 个函数。该接口请求体上限 5 MiB，其他 JSON 接口仍为 128 KiB。
- 清单按键排序后与各函数的 SHA-256 一起计算摘要；同一应用摘要相同则复用修订。

修订只包含清单与函数。页面文件由 DSH 插件随发布托管（M4）。

### 3.2 调用函数

```json
{"input": {"sku": "A-1", "quantity": 2}, "dryRun": true}
```

完成的调用（无论成功或失败）返回 `200`：

```json
{
  "executionId": "…", "function": "createOrder", "revisionId": "…",
  "status": "FAILED", "dryRun": true,
  "logs": [],
  "trace": [{"op": "db.decrementIfEnough", "entity": "inventory", "affected": 0, "ms": 4}],
  "error": {"category": "BUSINESS", "code": "INSUFFICIENT_STOCK", "message": "库存不足",
            "operation": "ctx.fail", "location": {"file": "functions/createOrder.mjs", "line": 3, "column": 23}},
  "timing": {"executeMs": 38, "handleMs": 41, "workerCall": 3, "workerStart": "reused", "workerMs": 44, "totalMs": 64}
}
```

`timing`：`totalMs` 为 API 收到请求到返回；`workerMs` 为交给 Worker 到收到回复；`workerStart` 见第 1 节；`workerCall` 为这是该 Worker 进程服务的第几次调用；`warmUpMs` 只在进程的第一次调用出现，为进程启动到可以接收请求的时间（备用 Worker 在请求之前完成）；`handleMs` 为 Worker 收到请求到输出结果；`executeMs` 为其中的函数执行阶段（取得业务库连接、源码检查与执行、提交或回滚）。

- 试运行：函数正常执行，宿主在提交点回滚，可以反复执行而不留下数据。`dryRun: false` 才提交。
- `seed` 只用于试运行：在函数前于同一事务插入的行，随试运行回滚（最多 16 个实体、50 行、64 KiB）。
- 开发者无权限、函数不存在、应用没有 dev 数据绑定，用 HTTP 403/404/409 返回；请求体含未知字段（如旧客户端的 `actAs`）返回 400。

## 4. 诊断

| category | code 示例 | 含义 |
| --- | --- | --- |
| `BUSINESS` | 函数自定义，如 `INSUFFICIENT_STOCK`；无参 `ctx.fail()` 为 `ACTION_FAILED` | `ctx.fail(code, message)`，`message` 可展示给应用用户 |
| `DATA` | `VALIDATION_ERROR`、`CONFLICT`、`FORBIDDEN`、`NOT_FOUND` | 数据操作失败；带 `operation`、`entity`、`field`、`rule`、`hint` |
| `SCRIPT` | `SCRIPT_ERROR`、`INVALID_RESULT`、`INVALID_FAIL_CALL` | 未捕获异常（含 JS 错误文本）、异步代码或非 JSON 返回值 |
| `MODULE` | `INVALID_MODULE` | 语法错误、`import`、缺少默认导出 |
| `INPUT` / `LIMIT` | `INVALID_INPUT`、`DEADLINE_EXCEEDED`、`RESOURCE_LIMIT` | 输入、超时、CPU/内存/日志/结果限制 |
| `PLATFORM` | `COMMIT_UNKNOWN`、`WORKER_FAILED`、`DATA_UNAVAILABLE` | 平台故障；`COMMIT_UNKNOWN` 不能盲目重试 |

- `location` 指向应用模块中的文件与行列：语法错误取解析位置，数据失败与 `ctx.fail` 取调用处，未捕获异常取最内层应用帧。
- 数据规则 `rule`：`unknown_entity`、`unknown_field`、`required`、`type`（附 `expected`）、`not_writable`、`not_readable`、`system_field`、`unique`、`where_required`、`condition`、`pagination`、`row_limit`、`version_conflict`、`decrement`、`arguments` 等。
- 被函数 `catch` 后继续执行的数据失败，仍按首个失败报告并回滚，`hint` 提示改用 `ctx.fail`。
- 诊断只包含实体、字段、规则名称和宿主生成的文字，不含数据值、SQL、schema 名、凭据或宿主堆栈。HTTP 层对带 `details` 的平台异常同样返回 `message` 与 `details`；其他异常仍只返回固定文字。
- 不保存执行记录：诊断随本次响应返回。按 executionId 查询随 M5 的执行记录与应用分析实现。

## 5. 数据库对象

函数读写应用自己的 schema（`<租户编码>_<应用编码>_<环境>`，表名即实体名，见 [P2 说明](p2-data-sdk.md)）。平台不在应用 schema 中放用户或角色表。控制库 V3 新增 `app_blobs`、`app_revisions`、`app_revision_functions`、`app_environments`。

## 6. 验证与延迟

验收结果记录在 [M1 验收记录](m1-verification.md) 与 [M3 验收记录](m3-verification.md)。一次性 Worker（未预热）在开发机上的实测：顺序 8 次空函数调用，`totalMs` p50 约 0.9–1.05 秒、p95 约 1.2–1.3 秒；其中 Worker JVM 从启动到退出约 0.8–0.9 秒，函数执行阶段（含业务库连接、isolate 创建与源码校验）约 0.5–0.6 秒。

备用 Worker（2026-11-02，开发机经局域网连接 223 的 PG，ping 5–90 ms 抖动；crm 示例应用，试运行）：

| 调用 | 改动前 `totalMs` | 改动后 `totalMs` | 改动前 `workerMs` | 改动后 `workerMs` |
| --- | ---: | ---: | ---: | ---: |
| `listCustomers`（一次查询） | 1100–1440 | 850–1030 | 970–1270 | 610–770 |
| `dashboard`（8 次数据操作） | 1470–2010 | 980–1420 | 1250–1890 | 840–1310 |
| 两个 `listCustomers` 并发 | 1530–1900 | 970–1180 | 1310–1750 | 830–1030 |

`RemoteAppFunctionIntegrationTest` 顺序 8 次空函数（带 dev 数据绑定，试运行）：`totalMs` p50 491 ms、p95 515 ms，8 次均使用备用 Worker（改动前 p50 约 0.9–1.05 秒、p95 约 1.2–1.3 秒）。直接驱动 Worker、不连接业务库的空函数：现场启动约 600 ms，使用备用 Worker 约 115 ms。

常驻 Worker、源码检查缓存与 API 侧优化（同日，同一环境）：

| 调用 | 最初 `totalMs` | 备用 Worker | 现在 |
| --- | ---: | ---: | ---: |
| `listCustomers`，复用同一应用环境的 Worker | 1100–1440 | 850–1030 | 64–73 |
| `dashboard`（8 次数据操作），复用 | 1470–2010 | 980–1420 | 133（该源码首次检查时 317） |
| 两个 `listCustomers` 并发，复用 | 1530–1900 | 970–1180 | 80–82 |
| 应用环境的首次调用（新连接、源码检查） | — | — | 约 850 |
| 页面 `app.query`（不经过 Worker） | 260–450 | — | 44–142 |

`RemoteAppFunctionIntegrationTest` 顺序 8 次空函数：`totalMs` p50 46 ms、p95 135 ms，8 次均复用同一应用环境的 Worker。

常驻 Worker 的内存（2026-11-09，macOS 开发机，ticket-lite 的 `auth` 函数顺序调用）：改为共用 isolate 之前，每次调用物理内存（phys_footprint）增长约 4.5 MB、RSS 约 15 MB，200 次后约 1 GB / 2.8 GB；同步检查一个 17 KB 新模块一次约 64 MB。共用 isolate 之后，180 次调用内物理内存在约 120 次后稳定在约 520 MB（RSS 约 600 MB），其中宿主 Java 堆只提交约 40 MB，其余是 isolate 的堆（上限 `engine.MaxIsolateMemory` 256 MB）与编译代码；每三次换一版源码的 240 次调用也稳定在 400–530 MB。备用 Worker 约 250 MB。同一调用 p50 由 64–67 ms 降到 45 ms，Worker 每次调用 CPU 约 21 ms。把 isolate 上限降到 128 MB 时测得稳定值约 300–400 MB，未改默认值。`listCustomers` 改为页面 `app.query`（同样的筛选、排序、分页、总数与负责人名称）约 60–80 ms，且没有首次调用的额外耗时。

API 侧的变化：鉴权在认证时一次查询读出主体、成员、应用与授权，同一请求内复用（之前一次函数调用约 25 次控制库查询，现在约 3 次）；修订的清单与函数源码按 ID 缓存（修订不可变，环境指针仍每次读取）；绑定、数据源与资源合并为一次查询；业务会话的四项设置与登录角色检查合并为一次往返；每条 SQL 前的 `statement_timeout` 只在剩余期限低于 2 秒时才重新设置。

## 7. 已知限制

- 一个应用的源码第一次在某个进程中执行时要编译（检查新源码时还要加载 acorn），比之后的调用慢几十到几百毫秒；没有执行记录、幂等或提交结果恢复。
- 调用占用一个 API 请求线程（虚拟线程）直到 Worker 结束。
- 只有 dev 环境的修订与调用；prod 发布与发布链接的调用在 M4。
- 函数是单文件模块；`lib/` 打包未实现。
- `deploy/` 中的 API 镜像不包含 Worker JAR 与 Java 启动器配置，生产部署形态在 M4 确定。
