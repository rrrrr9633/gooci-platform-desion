# M4 验收记录：发布、回滚、prod 调用与发布链接

范围见 [AI 原生应用平台设计](ai-native-app-plan.md) 第 12.2 节，运行时说明见 [M4 说明](m4-publishing.md)。日期 2026-11-02（Asia/Shanghai），数据库 `192.168.0.223:5432/gooci_dsh_apps`。

## 1. 运行时

`./scripts/verify-remote.sh`（`clean verify`，远程 PostgreSQL 用例全部开启）：126 个用例，0 失败 / 0 错误 / 0 跳过（M3 为 113 个）。

| 模块 | 用例 | 本轮新增或改写的检查 |
| --- | --- | --- |
| runtime-api `TokenServiceTest` | 16 | 服务令牌只含 `publish:call`、没有主体、限定租户与应用；缺少应用、带主体断言、扩大作用域、伪造或重放断言、未知或停用的应用都被拒绝；停用应用后已签发的令牌失效；开发者令牌拿不到 `publish:call`；服务客户端未允许时拒绝 |
| runtime-api `RemotePublishIntegrationTest` | 5 | 发布前 prod 调用 404 `not_published`；页面清单校验（缺少声明的页面、`../` 路径、严格请求体）、`revision_stale`；首次发布建表、`approval_required`、EDITOR 不能发布、重复应用返回同一发布、prod schema 为 `<前缀>mfour_shop_prod`；服务令牌调用：提交、业务失败只返回 `ctx.fail` 的提示、脚本错误只返回固定文案且无源码位置、不能试运行；prod 与 dev 数据分开、页面查询受 `pageRead` 限制；开发者令牌调 prod 为 403 `service_only`、服务令牌调开发与管理接口为 401、另一应用的服务令牌为 403；dev 中改表名与字段名后再发布，prod 计划为 `rename_entity` 与 `rename_field`（无新建、无废弃），改名后的列保留数据，新函数可用；内容不变时 `unchanged` 且 `nothing_to_publish`；回滚到第 1 版生成第 3 版并提醒改名，旧函数以“数据操作失败”结束；过期基准的计划 `plan_stale`；发布历史编号与当前标记 |
| runtime-migration `ProdSchemaRequestTest` | 5 | 用真实 `SchemaPlanner` 模拟多个 dev 版本：跨两个版本的连续改名、同一计划内的互换在 prod 中仍是改名；dev 先废弃再 purge 时 prod 先废弃、下一次发布才删除；恢复字段与新增实体；页面清单路径规则、上限与摘要 |
| runtime-control `ControlServiceRemotePgTest` | 11 | V6 后控制 schema 为 19 张表 |

## 2. DSH 插件（gooci-dsh-app-studio-plugin）

| 测试 | 结果 |
| --- | --- |
| `tests/app-studio-publish.test.mjs` | 6/6：发布计划与审批门槛（只接受工具层对同一计划的审批）、prod 绑定、页面摘要与运行时一致、`UNCHANGED`、发布记录修复；链接上下文、页面文件、函数调用与页面查询只用服务令牌且令牌被缓存；停用、启用、轮换立即生效；回滚后链接提供第 1 版页面；`BLOCKED` 与页面检查失败不发布；工具层审批摘要；限流 |
| `tests/app-studio.test.mjs`、`tests/app-studio-m2.test.mjs` | 18/18（工具列表加入 `app_publish`、`app_link`；`page_check` 在真实 Chrome 中执行改为按脚本地址定位的帧脚本） |
| `tests/app-studio-application.test.mjs` | 1/1：真实 DSH + 脚本化模型 + Chrome。在原有流程后第三轮对话调用 `app_publish`，在 DSH 中点「允许一次」后返回第 1 版与链接；没有 DSH 会话的浏览器打开链接：播放器 CSP、沙箱 iframe、下单在 prod 提交、库存不足提示、地址带 `#index.html`、页面不能带凭据请求 DSH；应用中心显示“第 1 版”与链接，停用后链接返回 404 并显示“链接无效、已停用或应用已下线。”。截图 `.artifacts/app-studio/publish-link.png`、`app-center-published.png` |
| `tests/app-studio-runtime.test.mjs` | 2/2，对真实运行时（一次性控制 schema `dsh_rt_test_studio_<8位>`、对象前缀 `dsh_rt_test_<8位>_`）：原 M1–M3 用例，以及发布用例——首次发布建表、链接调用提交与业务失败、链接查询、dev 中没有 prod 的数据；dev 把 `inventory` 改名为 `stock` 后再发布，prod 计划只有 `rename_entity:stock` 且数据保留；回滚到第 1 版后旧函数以“数据操作失败”结束；再次发布为第 4 版；停用后链接调用被拒绝、启用后恢复。用后已清理（3 个应用 schema、6 个角色与控制 schema） |

真实运行时测得：发布计划 0.5–1.2 秒，执行 0.4–0.8 秒；链接函数调用 1.6–1.8 秒（一次性 Worker），链接页面查询约 0.26 秒。

插件仓库全量 `npm test`：402 个，385 通过、15 跳过、2 失败。失败的是 `lowcode-preview-ui.test.mjs`（M3 时已记录的低代码 MOM 预览超时）和 `analytics-chat-ui.test.mjs`（大屏批注弹窗中出现了按钮），二者都来自工作区中他人未提交的低代码与大屏界面改动，与本轮无关；单独重跑结果相同。

## 3. 日常环境

- `./scripts/prepare-dev.sh` 把 `.local/application-dev.yml` 中 `dsh-local` 的 `allowed-scopes` 升级为包含 `publish:call`。
- 经 `./.codex/dev.sh` 重启运行时后，`dsh_runtime_control` 由 V5 迁移到 V6（只新增表与列，已有应用与数据不变）。
- 插件改动需要重启 DSH 后生效；`GOOCI_SHARE_ORIGIN` 由统一入口设置为局域网地址，发布链接可供同网段设备访问。
