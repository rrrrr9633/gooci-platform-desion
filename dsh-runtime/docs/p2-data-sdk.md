# P2 数据资源与事务 SDK

> M2 起：实体定义扩展到 DATE、ENUM、REF、索引和 100 个字段，已存在的实体通过 `schema:plan` / `schema:apply` 迁移，查询支持嵌套条件、总数、聚合与 REF 展开，见 [M2 说明](m2-schema.md)。本文中 24 个字段、只有 AND 条件、“已 READY 定义不可覆盖”等描述为 P2 当时的状态。
>
> M3 起：一个应用一个 schema、表名即实体名，取消行策略、`created_by` 与 principal 上下文，见下文“数据库隔离”与 [设计文档](ai-native-app-plan.md) 第 12.1 节。

本轮实现数据源注册/连接检查/停用/凭据更新、租户和环境 schema、应用 DML 角色、资源目录、受控建表、CRUD、字段与行策略，以及同步 JS 事务 SDK。继续使用授权远程 PostgreSQL，不使用本机 PG、PG 容器或 apix。

## 模块与凭据边界

| 模块 | 内容 |
| --- | --- |
| runtime-control | V2 数据源、命名空间、绑定、资源目录迁移；当前角色与 scope 检查 |
| runtime-migration | 加密凭据管理、目标允许列表、schema/角色与表初始化、目录查询 |
| runtime-persistence-pg | 有界 Hikari 池、结构化 SQL 编译、受控 JDBC 事务 |
| runtime-sdk | JS 能力桥、事务执行器、可信 Worker 绑定文件读取 |
| runtime-api | 管理和通用 CRUD HTTP 接口；不加载 GraalJS |
| runtime-worker | 独立 JVM 中执行同步 JS；只接收当前应用的 DML 凭据 |

初始化凭据使用 AES-256-GCM 加密后存入控制库。每次加密使用随机 nonce，AAD 绑定租户、资源 ID 和秘密用途，不能把另一个数据源或租户的密文直接搬来使用。32 字节主密钥来自外部私有文件；启动时不自动生成、不回退到固定密钥。接口不返回密码或密文。

`./scripts/prepare-dev.sh` 显式生成开发主密钥 `.local/keys/data-master.key` 和 `.local/application-data.yml`，并升级旧脚本生成的默认 scope 列表。自定义客户端配置需要明确允许 `datasource:manage`、`schema:manage`、`data:read`、`data:write`。主密钥需与控制库一起纳入独立备份策略；丢失它将无法解密已有凭据。开发脚本不会覆盖已有主密钥。

允许目标默认严格为 `192.168.0.223:5432/gooci_dsh_apps`。输入拆分为 host/port/database/user/sslMode，不接受任意 JDBC URL、驱动类或连接参数。`sslMode` 支持 `disable`、`require`、`verify-full`。生产环境由部署配置明确设置目标与证书。

P2 采用平台管理的初始化方式，需要初始化账户有 CREATE ROLE、CREATE SCHEMA 和切换至所创建 owner 角色的权限。使用用户已提供的远程管理员完成测试。DBA 预绑定已有 schema、本机外密钥服务和无停机主密钥轮换尚未实现。

## 数据库隔离

- M3 起一个应用的一个环境对应一个 schema，名称可读：`<租户编码>_<应用编码>_<环境>`（应用编码中的 `-` 换成 `_`，最长 57 字符），例如 `acme_order_center_dev`。表名就是实体名。租户编码全局唯一、应用编码租户内唯一，两者都在创建时给定且不可修改。测试使用对象前缀 `dsh_rt_test_<8位>_`。
- schema owner 是 NOLOGIN 角色 `<schema>_owner`；应用运行角色是独立 LOGIN `<schema>_app`，明确禁用超级用户、CREATEDB、CREATEROLE、继承和 BYPASSRLS，不属于其他角色。
- 运行角色仅有本 schema 的 USAGE 和本应用表的精确列权限，没有 schema CREATE、表所有权、平台标记表或其他应用 schema 的权限。不使用 schema 全表默认授权。
- 宿主始终使用目录解析出的完全限定表名。逻辑名、字段、排序、操作符经过校验，数据值全部绑定为 JDBC 参数。脚本不能输入物理 schema、角色、SQL 或 Connection。
- 业务连接直接以受限 DML 用户登录，不能通过 RESET ROLE 恢复管理员权限。

初始化先持久化 PENDING 预留名称与加密秘密，再以独立目标库事务执行 DDL。目标 schema 内的 `_dsh_app`（绑定、应用、环境、运行角色）、`_dsh_resources`（资源 id 与定义摘要）、`_dsh_schema`（已应用的迁移计划）记录归属。DDL 提交但控制库激活失败时，可以重试同一绑定或同名、同定义资源；不会创建第二套角色和表。数据库中已有同名但不属于该绑定的 schema 或角色时返回 409，不会接管。已 READY 的资源定义不可覆盖，后续变更走发布迁移阶段。

这一状态机不把控制库与业务库宣称为分布式事务。PENDING 不可执行，首次注册失败与重试保留的目录项可以检查；没有提供自动 DROP schema 或 DROP ROLE 的公共接口。

## 资源和权限

资源定义示例：

```json
{
  "name": "orders",
  "fields": [
    {"name": "name", "type": "TEXT", "required": true, "unique": true},
    {"name": "quantity", "type": "INTEGER", "required": true},
    {"name": "price", "type": "DECIMAL"},
    {"name": "secret", "type": "TEXT", "readable": false},
    {"name": "server_note", "type": "TEXT", "writable": false}
  ]
}
```

字段类型：TEXT（最多 4096 字符）、INTEGER（JS 安全整数）、DECIMAL（numeric(28,8)，输入和输出使用精确十进制字符串）、BOOLEAN、UUID、TIMESTAMP（带时区 ISO 时间）、JSON（单值最多 8192 字符）。每表 1–24 个业务字段。`required`、`unique` 默认 false，`readable`、`writable` 默认 true。不可写字段不能同时 required。首版不允许 JSON 唯一键、原始 SQL 或任意数据库默认表达式。

平台自动生成 `id`、`version`、`created_at`、`updated_at`，客户端不能通过值对象修改这些系统字段。每次更新自动增加 version。隐藏字段既不出现在返回值，也不能用于查询条件或排序；受限数据库角色没有这些列的 SELECT 权限。

数据属于应用，没有平台级行归属或行策略（M3 删除了 OWNER/ALL 与 RLS）：已获该应用授权的开发者看到同样的数据，仍受读写权限与字段限制。应用如需“只看自己的数据”，在自己的表中设计用户字段并在函数中过滤。运行角色密码不得交给网页或脚本，不开放任意 SQL 接口。

| 当前权限 | 数据能力 |
| --- | --- |
| 租户 OWNER/ADMIN，租户范围 token | 数据源管理、绑定、建表、CRUD |
| 应用 OWNER，应用范围 token | 当前应用建表、CRUD；不能管理租户数据源 |
| 应用 EDITOR，应用范围 token | 当前应用 CRUD |
| 应用 VIEWER，应用范围 token | 当前应用只读 |

每次 API 操作复查当前授权与数据源状态；写操作提交前再检查一次。已经进入提交的请求属于在途操作。撤权不把已提交事务倒退，也不会依靠 token 自然到期才生效。

## HTTP 联调步骤

先 `./scripts/prepare-dev.sh`、加载远程数据库环境变量，再 `./scripts/run-api.sh`。首次正式启动会迁移控制 schema，测试不会保留默认控制 schema。

1. 使用 P1 接口创建租户和应用。
2. `POST /v1/tenants/{tenantId}/datasources` 注册连接；秘密通过请求体提交，不能出现在 URL 或命令参数。
3. `POST /v1/tenants/{tenantId}/apps/{appId}/bindings`，请求 `{ "datasourceId": "...", "environment": "dev" }`。
4. `POST .../bindings/{bindingId}/resources` 提交资源定义。
5. 使用 `.../bindings/{bindingId}/data/{entity}` 下的 CRUD 接口。

开发客户端新增 `--data-file`，可以从私有 JSON 文件或 stdin 读取。以下命令从环境读取密码，不输出凭据，也不把密码写进进程参数：

```bash
python3 - <<'PY' | ./scripts/dev-client.py /v1/tenants/TENANT_ID/datasources \
  --tenant-id TENANT_ID --method POST --data-file -
import json, os
print(json.dumps({"name":"remote-pg", "host":"192.168.0.223", "port":5432,
  "database":"gooci_dsh_apps", "username":os.environ["DB_MASTER_USERNAME"],
  "password":os.environ["DB_MASTER_PASSWORD"], "sslMode":"disable"}))
PY
```

把占位 ID 换成实际返回值。查询使用 POST `.../data/orders/query`：

```json
{
  "where": [{"field":"quantity","op":"GTE","value":1}],
  "fields": ["id","name","quantity","version"],
  "orderBy": [{"field":"created_at","descending":true}],
  "limit": 50,
  "offset": 0
}
```

条件以 AND 组合，支持 EQ、NE、LT、LTE、GT、GTE、IN、IS_NULL。IN 最多 50 值、条件最多 16 个、排序最多 3 个，查询默认 50/最多 100 行，offset 最多 10000。JSON 字段暂不提供过滤。更新用 PATCH `.../data/orders`，请求 `{values, where}`；删除用 POST `.../data/orders/delete`，请求 `{where}`。修改/删除必须有显式条件，超过 100 行会回滚整次修改。HTTP JSON 总体限制 128 KiB，业务结果限制 64 KiB。

数据源还提供 GET 列表、POST `/{id}/test`、PATCH `/{id}` 停用/启用，以及 PUT `/{id}/credential` 更新初始化密码。初始化密码更新前检查新凭据；应用 DML 密码不随它改变。停用不会删除数据。

## JS 事务 SDK

```javascript
export default function (ctx, input) {
  return ctx.tx(db => {
    const order = db.insert('orders', {name: input.name, quantity: 1});
    db.insert('items', {name: input.itemName, quantity: 2});
    return {orderId: order.id};
  });
}
```

平台在脚本外开启一个本地事务。`ctx.db` 直接操作同一事务；`ctx.tx(callback)` 是同步作用域，加入外层事务，不产生独立连接、嵌套事务或提前提交。所有回调、脚本执行、日志和结果验证成功后才由宿主提交。支持：

```javascript
ctx.db.select(entity, query)
ctx.db.get(entity, id)
ctx.db.insert(entity, values)
ctx.db.update(entity, values, where)
ctx.db.delete(entity, where)
ctx.db.updateIfVersion(entity, id, expectedVersion, values)
ctx.db.decrementIfEnough(entity, where, integerField, positiveAmount)
ctx.tx(db => { /* 同步数据库操作 */ })
ctx.fail() // 宿主标记 rollback-only 并抛错
```

第二步失败、SQL/权限错误、参数错误、SDK 超限、显式 fail、Promise/非法结果或 JS 超时均回滚。宿主失败状态不可由 JS 清除，catch 后返回成功仍不能提交。不同数据源、异步事务、嵌套 tx 和脚本控制 COMMIT/ROLLBACK 均不支持。

业务代码使用单文件同步 ESM 子集。执行前由随包固定版本的 Acorn 解析完整模块，拒绝 async、await、动态 import 和名为 Promise 的标识符（包括同名属性和变量），所以这些代码会在任何业务写入前被拒绝。静态 import 与从外部模块重新导出同样禁止，确保所有运行代码都经过检查。全局 Promise、微任务、定时器、Atomics 与 SharedArrayBuffer 不开放；`js.allow-eval=false` 禁用 eval 和函数构造器生成代码。解析器在同一 UNTRUSTED context 内运行并消耗同一份 CPU、内存和语句预算。SDK 还检查调用阶段，函数返回后的数据调用不能提交。本版不提供 Node.js 或通用异步 JS 兼容性。

`updateIfVersion` 在 SQL WHERE 中检查版本；冲突会令事务失败。`decrementIfEnough` 用一条条件 UPDATE 扣减，不先读后写。示例见 [create-order.mjs](../examples/p2/create-order.mjs) 及同目录资源定义；幂等和通知 Outbox 尚未接入该例子。

## Worker 使用和限制

> M5 起移除：Worker 不再持有任何数据库凭据（D1，见 [M5 容量与排队设计](m5-capacity.md) 第 4 节）。离线绑定文件 `--data-binding`、`WorkerBindingFile` 与 `DSH_WORKER_DB_PASSWORD` 已删除；数据操作只在调度模式下经 dispatcher 的数据代理执行。单次模式（`WorkerMain` 的 `--module`）只运行不访问数据的函数。

`scripts/run-worker.sh` 清理继承环境，仅保留运行所需 PATH/HOME/LANG。Worker JAR 不包含控制库、迁移模块或加密主密钥；API JAR 不包含 GraalJS/Worker。Worker 不需要任何网络，启动器应不给它网络。

每进程最多 16 个绑定池，每池最多 2 个连接、获取等待最多 3 秒（与 JDBC 建连期限一致，覆盖容器中 Worker 首次连接的初始化）；运行角色连接上限 4。池数已满时，新绑定会关闭最久未用且没有借出连接的池，所以上限约束的是同时在用的绑定，而不是进程启动以来用过的绑定。事务最多 100 次 SDK 数据操作，默认总期限 5 秒（包含获取连接），SQL 最长 2 秒、锁等待最长 500ms。数据库设置 statement_timeout、lock_timeout、idle_in_transaction_session_timeout（事务开始时与登录角色检查一次往返完成；剩余期限低于 2 秒后，每条语句前把 statement_timeout 降到剩余期限），宿主 watchdog 取消在途 Statement。空闲连接保留 3 分钟。16 个池都在使用、池内连接耗尽、锁争用或超时会失败并回滚，未实现自动重试或跨实例总配额。

COMMIT 的连接错误返回 `COMMIT_UNKNOWN`，不能声称已经回滚，也不能盲目重试。幂等记录、提交结果恢复、Outbox、故障重试、动态改表/发布迁移及生产容量验证仍属于后续阶段。本轮强杀测试只证明明确未提交的事务会回滚，不把它推广成提交阶段故障恢复已完成。
