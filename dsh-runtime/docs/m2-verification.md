# M2 运行时验收记录 — 2026-10-29

开发环境为 macOS arm64 / JDK 25（Temurin 25.0.5+8），GraalJS Community Isolate 25.4.4.1.1，数据库为指定远程 `192.168.0.223:5432/aios_v2026`。没有安装或启动本机 PostgreSQL，没有依赖 apix。范围见 [M2 说明](m2-schema.md)。

## 最终结果

`./scripts/verify-remote.sh` 在 2026-10-29 19:49:29（Asia/Shanghai）完成 `clean verify`，10 个 reactor 项目全部成功，用时 3 分 50 秒。

| 测试组 | 用例数 | 失败 / 错误 / 跳过 |
| --- | ---: | --- |
| app.json 规则与严格解析 | 4 | 0 / 0 / 0 |
| 控制库与授权 / 真实 PG（V4 后控制表 18 张） | 10 | 0 / 0 / 0 |
| 迁移计划器：分类、重命名、废弃与恢复、purge、类型变更、REF、用户字段（新） | 5 | 0 / 0 / 0 |
| 凭据加密与私有密钥文件 | 2 | 0 / 0 / 0 |
| 引擎诊断 | 5 | 0 / 0 / 0 |
| GraalJS 沙箱与同步代码边界 | 31 | 0 / 0 / 0 |
| 函数运行器 | 5 | 0 / 0 / 0 |
| M2 表结构迁移、查询、用户字段、ctx.decimal / ctx.time / seed / 旧表升级 / 真实 PG（新） | 5 | 0 / 0 / 0 |
| P2 数据资源、隔离与事务 SDK / 真实 PG | 13 | 0 / 0 / 0 |
| 独立 Worker 进程 | 4 | 0 / 0 / 0 |
| Worker 强杀与真实 PG 未提交事务清理 | 1 | 0 / 0 / 0 |
| 信封验签、过期、内容篡改 | 2 | 0 / 0 / 0 |
| JWT | 13 | 0 / 0 / 0 |
| M1 + M2 HTTP 闭环 / 真实 PG / 真实 Worker JVM | 7 | 0 / 0 / 0 |
| P0–P2 HTTP / 真实 PG | 4 | 0 / 0 / 0 |
| **合计** | **111** | **0 / 0 / 0** |

M1 结束时的 100 个用例保持通过；新增 11 个。

## 验证内容

- **建表与新类型**：ENUM（CHECK）、DATE、REF（外键与索引）、普通与唯一索引、`updated_by` / `updated_at`；非法枚举值、引用不存在的行、删除仍被引用的行分别给出 `enum`、`ref_missing`、`referenced`（附引用实体），唯一冲突定位到字段。
- **查询**：CONTAINS 对 `%` `_` 转义、STARTS_WITH、DATE 上的 BETWEEN、NOT_IN、and/or 嵌套与 3 层上限、`withTotal`、`count`、分组聚合（count、sum、avg 的十进制结果）、REF `include`。
- **迁移不丢数据**：已有数据的表加可空字段；有空值时设必填被阻塞（报告 3 行违规）且不能应用，回填后成功；字段重命名需审批，未确认时拒绝，确认后数据在新字段名下；唯一约束与删除在用的枚举选项被阻塞；INTEGER→DECIMAL 保留数值；废弃字段后不可读，恢复后数据仍在；之后的版本中 purge 后列被物理删除；基础版本变化后旧计划返回 `plan_stale`；实体重命名后 REF 自动跟随，`include` 仍可用。
- **用户自定义字段**：应用范围令牌不能修改 `_users`；租户管理员添加 `dept`（可读）与 `badge`（不可读）后，测试用户可带字段值，`ctx.user.fields` 与 `_users` 只读查询只包含 `dept`；应用 DML 角色直接查询 `badge` 或 `password_hash` 被数据库拒绝；写 `_users` 返回 `read_only`。
- **函数 SDK**：`ctx.decimal`（`0.1+0.2="0.3"`、`div('10',3,2)="3.33"`、比较）、`ctx.time`（租户时区的今天、月末对齐、天数差、零点时刻）、`ctx.db.count` / `aggregate` / `withTotal`；seed 行在函数中可见、轨迹记为 `seed.insert`，结束后回滚；除数为 0 作为脚本错误报告。
- **旧表升级**：模拟 P2 时期缺少 `updated_*` 的表，计划只产生 `upgrade_system_fields`，应用后更新会写入 `updated_by`。
- **HTTP**：严格解析报告 `entities[0].fields[0].requird`；prod 计划返回 409；计划、读取计划、应用、导出、`types.d.ts`；含 ENUM 的类型声明；新应用提交修订并以带自定义字段的测试用户执行带 seed 的函数，seed 回滚、非试运行携带 seed 返回 400、seed 中缺少必填字段时 `operation` 为 `seed.insert`。
- **打包后的冒烟**：`run-api.sh` + `-jar` Worker，用 `dev-client.py` 提交 `examples/m2/orders-plan.json`、应用、导出、获取类型文件，并以带 `dept` 的测试用户执行带 seed 的函数。使用一次性控制 schema 与 `dsh_rt_test_` 前缀，结束后已删除，远程库无残留。

## 本轮发现并修正

- PostgreSQL 对启用行级安全的表不在唯一、外键错误详情中给出键值，按错误详情定位字段的做法在业务表上不可用。约束与 REF 索引改为按“表 + 列”确定性命名，重命名字段时一并改名，诊断据此定位字段；外键错误按操作类型区分“仍被引用”和“引用的行不存在”，不依赖服务器消息语言。
- 保留在工作区定义里、已经生效的 `renamedFrom` 原本会让下一次计划报错，现在视为无变化。
- 实体重命名时，引用它的 REF 字段原本会被当作“改变 REF 目标”而拒绝，现在自动跟随新名称，已废弃字段中的引用也一并更新。
- `dev-client.py` 现在可以输出纯文本响应（类型文件）。

## 延迟

一次性 Worker 空函数调用（8 次顺序，试运行）：`totalMs` p50 809 ms、p95 829 ms；Worker JVM 存活 p50 676 ms，执行阶段 p50 403 ms。与 M1 记录同量级，仍需 M4 预热池。

## 未覆盖

插件侧（`schema_plan` / `schema_apply` 工具、`app_test`、`app_validate`、`page_check`、`lib/` 打包）；prod 迁移与发布；大表迁移的耗时与锁影响。

## 2026-10-30 补充：dev 数据接口与插件侧

新增以测试用户读写 dev 数据的接口（[M2 说明](m2-schema.md) 第 6 节），完成 M1、M2 的插件侧（gooci-dsh-plugins 的 `gooci-dsh-app-studio-plugin`：页面预览与 `page_check` 中的 `app.query`，新工具 `data_query`、`data_seed`）。

**运行时**：`./scripts/verify-remote.sh` 在 2026-10-30 09:42（Asia/Shanghai）完成 `clean verify`，共 112 个用例（新增 1 个），0 失败 / 0 错误 / 0 跳过，用时 4 分 09 秒。新用例覆盖：以测试用户写入种子并提交、`created_by` 为该用户；开发者查询不受 `pageRead` 限制；`page: true` 时没有角色或实体未开放分别返回 403 `page_read`；查询键拼错返回 `details.path = query.were`，未知字段带 `field`；种子第二行缺必填字段时整体回滚并返回 `seed.orders[1]`；超过 50 行被拒绝；VIEWER 不能查询或写入；未知测试用户 404。

**插件**（Node 24.21.0，macOS arm64，本机 Chrome）：

| 测试 | 结果 |
| --- | --- |
| `tests/app-studio.test.mjs`、`tests/app-studio-m2.test.mjs`（模拟运行时，含无头 Chrome `page_check`） | 16 / 16 通过 |
| `tests/app-studio-application.test.mjs`（真实 DSH + 脚本化模型 + Chrome：建应用、建表、写函数、试运行、`app_test`、`app_validate`、对话卡片与应用中心预览中真实下单、审批后废弃字段） | 1 / 1 通过 |
| `tests/app-studio-runtime.test.mjs`（`GOOCI_APP_RUNTIME_E2E=1`，对打包后的 `run-api.sh` 与真实 Worker JVM） | 1 / 1 通过 |

真实运行时用例使用一次性控制 schema `dsh_rt_test_studio_<8位>` 与对象前缀 `dsh_rt_test_<8位>_`，在 M1 + M2 流程之外验证：`data_seed` 写入后 `data_query` 以 STARTS_WITH 与排序读回、总数正确；错误种子返回 `seed.inventory[0]`；`page: true` 对未向业务员开放的 `orders` 返回 `page_read`；预览中 `app.query` 的 CONTAINS 不区分大小写；使用 `app.query` 的页面经 `page_check` 渲染出 `total:2 Q-1=9,Q-2=4`。结束后删除了 2 个业务 schema、4 个角色和控制 schema，复查无残留。

插件侧耗时（一次性 Worker）：`app_create` 2.0 s，`schema_plan` 0.1–0.3 s，`schema_apply` 0.7 s，`fn_run` 1.4–1.6 s，`app_test`（3 个用例）3.7 s，`data_seed` 0.44 s，`data_query` 0.48 s，`page_check` 2.1–3.7 s。

真实模型在日常开发环境 DSH 中的验收见下一节。

## 2026-10-30 补充：真实模型在开发环境 DSH 中的 M1 验收

环境：工作区统一入口 `./.codex/dev.sh` 新增 `runtime` 服务（本仓库打包产物，8080，控制表 `dsh_runtime_control`），DSH 通过 `.env.local` 的 `GOOCI_APP_RUNTIME_*` 连接；超级管理员在 Chrome 中访问 `http://127.0.0.1:3080`，模型 DeepSeek-V4.1-Flash。

一句话需求（库存 + 订单两表、业务员/主管角色、`createOrder` / `listOrders`、`app.query` 库存列表带模糊搜索与总数、下单弹窗、“我的订单”页、两个测试用户、`data_seed`、试运行、`tests/`、`app_validate`、`page_check`）由模型在一轮内完成：53 步、6 分 50 秒、3.8M token（缓存命中 98%）。

| 验收项 | 结果 |
| --- | --- |
| 建表与函数 | `schema_plan` / `schema_apply` 建 inventory（ALL）与 orders（OWNER）；createOrder、listOrders 及模型自行补充的主管维护库存函数 saveInventory |
| 试运行不留数据 | createOrder 试运行成功后 `data_query` 读回库存仍为 25、订单 0 条 |
| 用例与检查 | `app_test` 15/15 通过；`app_validate` 0 错误；`page_check` 以业务员、主管分别检查首页与订单页无错误 |
| 行策略 | 真实下单后业务员 `data_query` 看到 1 单，主管 0 单 |
| 预览中真实下单 | 右侧预览以业务员身份：`app.query` 列表 5 条；搜索“3”只剩 SKU-003、小写“sku-00”匹配 5 条；SKU-003 下 1 件成功（3→2），“我的订单”页显示该单；SKU-004（库存 0）返回“库存不足”，调用记录带 `functions/createOrder.mjs:22:26` |
| 故意写错字段 | 第二轮把写入字段改为 `qty` 后 `fn_run`：`DATA / VALIDATION_ERROR / field qty / rule unknown_field`，位置 `functions/createOrder.mjs:24:24`（`db.insert` 调用起始行；字段在第 26 行），改回后试运行恢复，27 秒 |

**本次发现并修正（插件）**

- 预览与 `page_check` 的 iframe 只有 `sandbox="allow-scripts"`，浏览器不会为表单派发 submit 事件，模板 `Form` 组件和搜索框在预览中都不生效（搜索后列表不变）。改为 `allow-scripts allow-forms`（CSP 的 sandbox 指令同步），`form-action 'none'` 仍阻止任何实际提交；`page_check` 回归用例新增表单提交。
- 模型为“告诉用户预览入口”翻查 DSH 源码约 2 分钟。`app_create` / `app_read` 结果新增 `preview` 字段，模板 `AGENTS.md` 说明对话中的页面卡片即预览入口、没有独立网址。

**观察到、未在本仓库处理**

- 本机 DSH 的 shell 工具报 `sandbox-exec: sandbox_apply: Operation not permitted`，模型随后把会话切到“完全权限”运行命令，DSH 没有要求确认。这是 DSH 会话权限策略与本机沙箱环境的问题，与 AI 应用工具无关。
- 诊断行号是数据操作调用的起始行，多行对象中的字段名不单独定位。

## 2026-10-30 补充：改用独立数据库 gooci_dsh_apps

按用户要求在 `192.168.0.223:5432` 新建数据库 `gooci_dsh_apps`（UTF8、zh_CN.UTF-8），运行时的控制表与 AI 原生应用数据都在这里，与 AIOS 的 `aios_v2026` 完全隔离：默认连接库、数据源允许目标、`prepare-dev.sh`、远程测试和 `AGENTS.md` 都改为新库。旧数据不迁移：`aios_v2026` 中运行时创建的 `dsh_runtime_control`、一个业务 schema 和两个角色已删除，DSH 插件中指向旧运行时的租户与应用记录已重置（备份在工作区 `.codex/runtime/`），旧应用工作区目录改名归档。

- `./scripts/verify-remote.sh` 在新库上 112 个用例全部通过（5 分 38 秒），结束后新库只剩日常运行时的控制 schema，`aios_v2026` 无任何运行时对象。
- 插件真实运行时端到端用例在新库的一次性控制 schema 上通过，清理后无残留。
- 日常环境：`./.codex/dev.sh` 启动的运行时在新库完成 Flyway 迁移；真实模型以「AI原生应用开发助手」预设新建便签应用，建表、测试用户与 `data_seed` 的两行都位于 `gooci_dsh_apps`。
