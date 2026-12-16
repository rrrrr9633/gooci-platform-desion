# M2 维护表：实体定义、迁移、查询与 SDK

本文说明 [AI 原生应用平台设计](ai-native-app-plan.md) 第 12 节 M2 中由本仓库实现的部分。实体定义、校验、迁移计划、DDL 与版本都在本仓库（第 4.5 节）；DSH 插件只编辑工作区 `schema/*.json`，调用下列接口并发起审批。`lib/` 打包、`app_validate`、`page_check` 属于插件侧（gooci-dsh-plugins 的 `gooci-dsh-app-studio-plugin`）。

## 1. 实体定义

```json
{
  "name": "orders", "label": "订单",
  "fields": [
    {"name": "order_no", "type": "TEXT", "required": true, "unique": true, "label": "订单号"},
    {"name": "inventory", "type": "REF", "target": "inventory", "required": true},
    {"name": "quantity", "type": "INTEGER", "required": true},
    {"name": "amount", "type": "DECIMAL"},
    {"name": "delivery_date", "type": "DATE"},
    {"name": "status", "type": "ENUM", "required": true,
     "options": [{"value": "draft", "label": "草稿"}, {"value": "approved", "label": "已审批"}]},
    {"name": "customer", "type": "TEXT", "renamedFrom": "client"}
  ],
  "indexes": [{"fields": ["status", "delivery_date"]}, {"fields": ["order_no", "status"], "unique": true}]
}
```

| 项 | 规则 |
| --- | --- |
| 类型 | TEXT（≤4096）、INTEGER（JS 安全整数）、DECIMAL（numeric(28,8)，十进制字符串）、BOOLEAN、UUID、TIMESTAMP（ISO-8601）、JSON（≤8192）、DATE（`YYYY-MM-DD`）、ENUM（1–100 个选项，值 `[A-Za-z0-9_-]{1,64}`，CHECK 约束）、REF（同应用的实体；外键 `ON DELETE RESTRICT` 并自动建索引） |
| 字段 | 每个实体 1–100 个；`required` 字段必须可写；JSON 不能唯一或建索引；`label` ≤80 |
| 索引 | 每个实体最多 8 个，每个 1–3 个字段（可含 `created_at`、`updated_at`）；`unique` 可选 |
| 系统字段 | `id`、`version`、`created_at`、`updated_at`，由宿主维护，名称保留。没有平台用户列（`created_by` 等）；应用需要记录操作人时自己建字段 |
| 表 | 实体名即应用 schema 中的表名；`_dsh_` 开头的名称保留给平台标记表 |

`renamedFrom` 是迁移指令，不进入已保存的定义；保留在工作区文件里的已生效重命名会被视为无变化。

## 2. 迁移计划与应用

| 方法与路径（前缀 `/v1/tenants/{t}/apps/{a}/envs/dev`） | 权限 | 说明 |
| --- | --- | --- |
| `POST /schema:plan` | `schema:manage`（应用 OWNER） | 提交**完整**目标实体集合，返回不可变计划（30 分钟有效） |
| `GET /schema-plans/{planId}` | `data:read` | 读取计划 |
| `POST /schema:apply` | 同 plan | `{planId, confirmDestructive}`；需审批的计划必须带 `confirmDestructive: true` |
| `GET /schema`（dev 或 prod） | `data:read` | 应用 schema 名、当前版本、实体、已废弃实体与字段 |
| `GET /schema/types.d.ts` | `data:read` | 生成的 TypeScript 声明，写入工作区 `.dsh/types.d.ts` |

请求体严格解析（未知字段返回 `details.path`，如 `entities[0].fields[0].requird`；已取消的 `users` 同样报错），上限 1 MiB。prod 的计划接口返回 409：prod 表结构随发布迁移（M4）。

```json
{"entities": [ ... 全部实体 ... ], "purge": ["orders.client", "legacy_entity"]}
```

### 2.1 步骤分类

| 类别 | 动作 |
| --- | --- |
| SAFE | `create_entity`、`add_field`（可空）、`add_index`、`drop_index`、`drop_required`、`drop_unique`、`restore_field`、`restore_entity`、`change_access`（readable/writable）、`relabel`、ENUM 新增选项、ENUM→TEXT |
| DATA_CHECK | `add_field`（必填，要求表为空）、`set_required`（要求无空值）、`add_unique` / 唯一索引（要求无重复）、INTEGER→DECIMAL |
| APPROVAL | `rename_entity`、`rename_field`、`deprecate_field`、`deprecate_entity`、`purge_field`、`purge_entity`、ENUM 删除选项（同时做数据检查） |

- 计划生成时统计会阻塞的行数（`violations`）。任何步骤有违规时计划 `blocked`，不能应用；修正数据后重新生成。
- 只支持 INTEGER→DECIMAL、ENUM→TEXT 两种类型扩宽；其他类型变更和 REF 目标变更会被拒绝并提示“新建字段并迁移数据”。
- 删除分两阶段：从目标中去掉字段或实体时，它被**废弃**——撤销 DML 权限、去掉 NOT NULL、数据保留，不再出现在类型文件中。以相同名称和兼容类型重新加入即**恢复**，数据仍在。只有在**之前版本**已废弃的项才能通过 `purge` 物理删除；被 REF 引用的实体需先清理引用。
- 重命名使用 `renamedFrom`：字段执行 `ALTER TABLE … RENAME COLUMN`，实体执行 `ALTER TABLE … RENAME TO`（表名始终等于实体名），引用它的 REF 自动跟随新名称。两个实体互换名称时先改成临时名 `dsh_tmp_<24位十六进制>` 再改回，同一事务内完成。PostgreSQL 的重命名是元数据操作，数据、索引、约束与外键都保留。
- 应用时以计划中保存的请求在**未变化的基础版本**上重新计算步骤，基础版本变化返回 `plan_stale`。全部 DDL 在一个目标库事务中执行（PostgreSQL DDL 事务性），任一步失败则整体不生效并报告失败的步骤。目标库提交后若控制库更新中断，重试同一 `planId` 会识别目标库标记并只补齐目录。
- 每次应用生成新的 schema 版本（`schema_versions` 保存当时的完整定义）；P2 的单实体创建接口也会增加版本。

## 3. 查询

函数中的 `ctx.db` 与 HTTP `.../data/{entity}/query` 使用同一结构：

```json
{
  "where": {"and": [
    {"field": "status", "op": "IN", "value": ["draft", "approved"]},
    {"or": [{"field": "customer", "op": "CONTAINS", "value": "华东"}, {"field": "order_no", "op": "STARTS_WITH", "value": "SO2026"}]}
  ]},
  "fields": ["id", "order_no", "inventory"],
  "include": {"inventory": ["sku"]},
  "orderBy": [{"field": "created_at", "descending": true}],
  "limit": 20, "offset": 0, "withTotal": true
}
```

- `where` 可以是单个条件、数组（AND）或 `{and}` / `{or}` 嵌套，最多 3 层、32 个条件。
- 操作符：EQ、NE、LT、LTE、GT、GTE、IN、NOT_IN（≤50 个值）、IS_NULL（布尔值）、CONTAINS / STARTS_WITH（TEXT，转义 `%` `_` 后 ILIKE）、BETWEEN（`[下限, 上限]`，INTEGER、DECIMAL、DATE、TIMESTAMP、TEXT）。
- `withTotal: true` 返回 `{rows, total}`；`include` 把 REF 字段替换为 `{id, …目标字段}`，目标字段同样受可读性约束。
- `ctx.db.count(entity, where)` 返回行数；`ctx.db.aggregate(entity, {where, groupBy, metrics: [{fn, field, as}]})`：fn 为 count、sum、avg、min、max，最多 3 个分组字段、8 个指标、1000 组；sum 与 avg 返回保留 8 位小数的十进制字符串。

## 4. 函数 SDK 补充

| 能力 | 说明 |
| --- | --- |
| `ctx.decimal.add/sub/mul(a, b)` | 十进制字符串或安全整数；结果去掉末尾 0，如 `add('0.1','0.2')` → `"0.3"` |
| `ctx.decimal.div(a, b, scale = 8, mode = 'HALF_UP')`、`round(a, scale, mode)` | 固定小数位，如 `div('10', 3, 2)` → `"3.33"`；mode 为 HALF_UP、HALF_EVEN、DOWN、UP |
| `ctx.decimal.cmp(a, b)` | -1、0、1 |
| `ctx.time.now()` | 当前时刻（UTC ISO-8601） |
| `ctx.time.today()`、`toDate(instant)`、`startOfDay(date)`、`format(instant, 'date' \| 'datetime' \| 'time')` | 按租户时区（`dsh.dispatch.timezone`，默认 Asia/Shanghai） |
| `ctx.time.addDays(date, n)`、`addMonths(date, n)`、`diffDays(from, to)` | 日期运算，月末自动对齐 |

`ctx.decimal` 与 `ctx.time` 在宿主中用 `BigDecimal` 与 `java.time` 实现，参数错误作为普通脚本错误返回，不会锁存事务失败。

## 5. 测试种子数据

调用接口的请求体可带 `seed`（仅试运行）：

```json
{"input": {"sku": "A-1", "quantity": 9}, "seed": {"inventory": [{"sku": "A-1", "available": 5}]}}
```

种子行在函数执行前写入同一事务，结束时与函数写入一起回滚；轨迹中记为 `seed.insert`，失败时 `operation` 为 `seed.insert`。最多 16 个实体、50 行、64 KiB，并由执行信封的 SHA-256 绑定。插件的 `app_test` 用它执行 `tests/*.json`。

## 6. 读写 dev 数据

页面的 `app.query`（设计第 8.2 节）和插件的 `data_query` / `data_seed` 工具（第 10 节）使用下面两个接口。它们在 API 进程中直接执行，不启动 Worker；字段可读性与函数中一致。两者都要求应用 OWNER/EDITOR（`action:execute`），并且 dev 已有修订（用其中的 app.json 判断 `pageRead`）。请求体严格解析，拼错的键返回 `details.path`，不会被忽略。

| 接口 | 说明 |
| --- | --- |
| `POST …/envs/dev/data/{entity}:query` | 请求体 `{query, page}`。`query` 与 `ctx.db.select` 相同；返回 `{rows}`，`withTotal` 时另有 `total`。`page: true` 时按页面规则执行：实体须在 app.json 中有 `entities.<实体>.pageRead: true`，否则 403、`rule: page_read`。不带 `page` 时是开发者检查，不受 `pageRead` 限制。需要 `data:read` |
| `POST …/envs/dev/data:seed` | 请求体 `{seed: {实体: [行…]}}`，按键的顺序在一个事务中写入并提交（不是试运行），最多 16 个实体、50 行、64 KiB。返回 `{inserted: {实体: [id…]}, rows}`。任一行失败则全部回滚，诊断带 `details.path`（如 `seed.orders[1]`）。需要 `data:write` |

`page: true` 的规则也是 M4 发布链接中页面执行 `app.query` 的规则；dev 预览与发布后的行为因此一致。

## 7. 诊断补充

新增数据规则：`enum`（附允许值）、`ref_missing`、`referenced`（附引用它的实体）、`check`、`where_depth`、`include`、`aggregate`。唯一、外键与枚举约束按“实体资源 id + 列”确定性命名（`u_` / `f_` / `e_` + 哈希，REF 索引 `x_`），实体改名时约束名不变，字段改名时一并改名；诊断据此定位字段，不读取错误详情中的数据值。

迁移失败返回 409，消息包含失败的步骤（如 `set_required orders.quantity 存在空值`），并提示重新生成计划查看数据检查结果。

## 8. 限制

- prod 迁移、发布与回滚在 M4。
- 迁移 DDL 在一个事务内执行，单条语句上限 30 秒；类型扩宽会重写表，大表需要另行评估（不使用 `CREATE INDEX CONCURRENTLY`）。
- 计划阶段的数据检查在一个回滚的保存点内执行，会短暂持有相关表的锁。
- `CONTAINS` 不使用普通索引；未启用 pg_trgm。
- 字段类型变更只支持两种扩宽；其他变更需要新建字段并迁移数据。
