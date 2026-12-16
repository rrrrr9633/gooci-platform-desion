# M3 验收记录：一个应用一个 schema，取消终端用户体系

范围见 [AI 原生应用平台设计](ai-native-app-plan.md) 第 12.1 节。日期 2026-10-30（Asia/Shanghai），数据库 `192.168.0.223:5432/gooci_dsh_apps`。

## 1. 运行时

`./scripts/verify-remote.sh`（`clean verify`，远程 PostgreSQL 用例全部开启）：113 个用例，0 失败 / 0 错误 / 0 跳过。

| 模块 | 用例 | 本轮新增或改写的检查 |
| --- | --- | --- |
| runtime-control | 16 | 租户/应用编码校验、全局与租户内唯一、返回编码；V5 后控制 schema 为 17 张表；app.json 不接受 `roles`、`pageRead` 为布尔、`code` 与登记编码一致 |
| runtime-migration | 7 | 新建实体的表名即实体名；实体改名改表名、资源 id 不变；两个实体互换名称；拒绝 `_users` 目标与 `dsh_` 前缀实体 |
| runtime-persistence-pg | 36 | — |
| runtime-sdk | 22 | 应用 schema 名 `<前缀><租户>_<应用>_<环境>`、角色 `<schema>_app`；同租户另一应用、他租户应用、`_dsh_app` 标记表对运行角色都不可访问；行属于应用（无 `created_by`、无 RLS）；改名与互换后数据、外键与 `include` 仍正确；函数中 `ctx.user` 为 `undefined` |
| runtime-worker | 7 | 执行信封 `channel` 只接受 `dev` / `publish`；Worker 绑定文件要求 `<schema>_app` 角色 |
| runtime-api | 25 | HTTP 创建租户/应用必须带编码（400/409）；绑定返回可读 schema；VIEWER 可读应用的全部行；`…/test-users` 已不存在（404）；函数调用请求严格解析，旧客户端的 `actAs` 返回 400 `details.path=actAs` |

一次性 Worker 顺序调用 8 次：`totalMs` p50 941、p95 1982（单次抖动）。

调整：`FunctionRunController` 原先用 Spring 默认反序列化，未知字段被忽略；现改为与 dev 数据接口相同的严格解析。`RemoteDataSdkTest` 中会话期限用例的期限由 100 ms 放宽到 500 ms：网络较慢时连接准备阶段就会耗尽 100 ms，报出的是“连接不可用”而不是期限错误。

## 2. DSH 插件（gooci-dsh-app-studio-plugin）

| 测试 | 结果 |
| --- | --- |
| `tests/app-studio.test.mjs` | 9/9：运行时租户编码由 DSH 租户编码规范化、冲突时回退到由租户 ID 派生的编码、之后不再改变；应用带编码登记，崩溃遗留的同编码应用被接管；模板无登录页与角色；`actAs` 参数被拒绝 |
| `tests/app-studio-m2.test.mjs` | 9/9（含无头 Chrome `page_check`）：遗留 `schema/_users.json` 返回 `USERS_FILE_UNSUPPORTED` 且不调用运行时；`app.query` 未开放 `pageRead` 时 `app_validate` 报 `query_not_open`；`data_seed` / `data_query` / 预览查询不带用户 |
| `tests/app-studio-application.test.mjs` | 1/1：真实 DSH + 脚本化模型 + Chrome；宿主从 DSH 读取租户编码（`tenant-<id>` → `tenant` + 10 位） |
| `tests/app-studio-runtime.test.mjs` | 1/1，对真实运行时（一次性控制 schema `dsh_rt_test_studio_<8位>`、对象前缀 `dsh_rt_test_<8位>_`）：可读 schema 与表名、有数据时的迁移、废弃与审批、`lib/` 与 `ctx.decimal`、`app_test`、`app_validate`、预览与 `page_check`、实体改名后行数不变。数据库中只有 `…_orders_dev` 一个 schema（表 `goods`、`orders` 与三张 `_dsh_` 标记表）、一个 NOLOGIN owner 和一个 LOGIN app 角色；用后已清理 |

插件仓库全量 `npm test`：388 个，373 通过、14 跳过、1 失败。失败的是 `lowcode-preview-ui.test.mjs`（低代码 MOM 预览的 Playwright 超时），属于工作区中他人未提交的低代码改动，与本轮无关。

## 3. 日常环境与真实模型

- 重置 `gooci_dsh_apps`：删除旧控制 schema 及其目录中登记的 1 个应用 schema、2 个角色（其他对象不受影响），由运行时重新执行 Flyway V1–V5。插件 SQLite 备份为 `home-gooci/gooci/app-studio.sqlite.m3-backup-<时间>` 后清空租户与应用记录；旧 `apps/notes` 工作区改名为 `notes.m2-backup-<时间>`。
- 真实模型以「AI原生应用开发助手」新建「设备巡检」应用（编码 `inspection`）：运行时租户编码 `tenant4c7fba68d4`，应用 schema `tenant4c7fba68d4_inspection_dev`，表 `devices`、`inspections`（系统列只有 `id`、`version`、`created_at`、`updated_at`）。模型生成的 app.json 没有角色，函数带描述，`devices` 开放 `pageRead: true`；写入 6 台设备、12 条巡检，`page_check` 截图正常（搜索、异常高亮）。
- 经 DSH 预览接口：`app.query('devices')` 按名称搜索返回 2 行；`inspections` 未开放，返回 `page_read`；试运行 `createInspection` 成功且未留数据；带 `actAs` 的调用返回 400。
