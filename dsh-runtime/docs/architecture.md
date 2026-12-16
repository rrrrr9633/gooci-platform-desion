# P0–P2 架构与扩展点

## 模块和运行边界

```mermaid
flowchart LR
    DSH[可信 DSH 服务与主体签发方] -->|两个独立签名 JWT| API[runtime-api]
    API --> CONTROL[runtime-control]
    CONTROL --> PG[(远程 PG 平台 schema)]
    API --> DATA[runtime-migration 数据源与资源管理]
    DATA -->|初始化凭据 / 受控 DDL| BUSINESS[(远程 PG 应用 schema<br/>租户编码_应用编码_环境)]
    API -->|受限 DML / CRUD| BUSINESS
    SUP[可信启动器 / 后续调度器] -->|身份、制品路径| WORKER[runtime-worker 独立 JVM]
    INPUT[JSON 业务输入] --> WORKER
    WORKER --> ENGINE[UNTRUSTED GraalJS isolate]
    ENGINE -->|字符串 JSON 能力桥| SDK[runtime-sdk / runtime-persistence-pg]
    SDK -->|应用 DML 用户 / 单连接事务| BUSINESS
```

API 与 Worker 分开构建、分开运行。P1 API 不接受脚本，也不加载 GraalJS；Worker 不连接平台控制库；P2 可通过受限 DML 用户访问已绑定的业务 schema。二者的调度协议留给 P3，不通过在 API 内嵌引擎提前合并边界。

## 平台身份

外部主体用 `(issuer, subject)` 映射到不可变平台 principal UUID。`POST /oauth/token` 同时校验：

1. DSH 服务的 `private_key_jwt`，确认调用客户端；
2. 可信主体签发方的 subject JWT，确认用户身份。

两者具有不同 audience、固定 RS256、公钥和 issuer 配置；不从 JWT 的 URL 下载密钥。客户端允许使用的主体签发方必须明确绑定。断言必须包含 `iat/exp/jti`，寿命不超过 60 秒，重放检查落到数据库唯一约束；subject 重放命名空间基于实际 issuer，避免配置别名绕过。输出访问令牌有效期配置为 30–300 秒，开发默认 120 秒。

请求中的 tenant/app 只是申请授权范围。服务端查租户成员和应用授权后，取角色能力、客户端允许 scope、请求 scope 的交集。访问令牌不能自行增加角色。每次 API 请求重新查询成员及应用授权（认证时一次查询读出主体、成员、应用与授权，同一请求内的后续检查复用该结果），成员停用或 grant 撤销无需等令牌过期。

## 租户与应用隔离

平台控制表放在单独 schema，默认 `dsh_runtime_control`。SQL 均显式限定 schema，不使用可变 `search_path`。schema 名经过标识符校验，拒绝 `public` 和系统 schema。

| 表 | 内容 |
| --- | --- |
| principals / external_identities | 平台身份与外部身份映射 |
| tenants / tenant_members | 租户及 OWNER、ADMIN、MEMBER 成员角色 |
| apps / app_grants | 租户内应用及 OWNER、EDITOR、VIEWER 授权 |
| assertion_replays | 已消费断言的命名空间与 jti，到期清理 |

应用 grant 同时通过复合外键关联租户内的应用和成员，不能关联其他租户记录。成员只能看到有授权的应用；无权限和不存在的应用返回一致的 NOT_FOUND，避免枚举。应用范围令牌不能管理租户成员、创建别的应用或访问其他应用。

P2 增加了独立数据源目录、受控建表与列授权；M3 起每个应用环境一个可读命名的 schema（表名即实体名）与一个应用运行角色，没有平台终端用户、行策略或 RLS。详情见 [P2 数据资源与事务 SDK](p2-data-sdk.md) 与 [M2 维护表](m2-schema.md)。

## 事务与并发

控制面的创建租户、成员变更、应用创建及授权变更使用 Spring JDBC 事务。租户级权限写入先锁定该租户行，再读取当前管理权限并执行写入，使成员降级、停用、最后一个 OWNER 保护、应用创建及 grant 变更在同一租户内保持一致。租户之间不使用全局锁。断言消费依赖数据库唯一性进行原子防重放。

以上是平台元数据事务。P2 的业务事务已由宿主侧持有独立 JDBC Connection：

- 一个同步 JS 动作固定一个租户、数据源、连接和线程，`ctx.tx` 回调加入动作的外层事务；JS 只能用结构化能力操作该连接。
- 同步回调成功才提交；业务异常、宿主异常、取消或期限超时均回滚，finally 关闭连接。
- 禁止 Promise 跨事务存活；当前不开放外部 HTTP/通知，后续通过 Outbox 实现外部副作用。
- Worker 被杀时，PG 通过连接断开或 idle-in-transaction 期限清理未提交事务；已用真实 Worker 强杀回归验证。提交中断仍可能产生未知结果，不能直接认定回滚。
- 受控建表、参数化查询、乐观锁与条件扣减在 P2 验证；幂等、提交恢复和 Outbox 留待 P4，当前不支持跨数据源事务。

## 执行边界

GraalJS 使用 `SandboxPolicy.UNTRUSTED` 和独立 isolate，要求原生资源及预算选项可用；不支持时拒绝执行。仅通过显式 `@HostAccess.Export` 的字符串接口桥接日志、UUID 和已授权的 P2 数据能力，Java Connection 与凭据不会进入 JS。上下文身份由可信启动参数提供，输入与结果经严格 JSON 边界处理。单文件代码执行前经过同步语法检查，禁用动态代码生成及模块导入。策略与受限宿主桥依据 [GraalVM 官方沙箱文档](https://www.graalvm.org/latest/security-guide/sandboxing/)，实际兼容性以本仓库固定版本测试为准。

默认禁用 Java 类查找、宿主 IO、文件/网络访问、进程、线程、环境变量和跨语言能力。受限日志、结果、CPU、语句数、堆和墙钟预算避免单次任务无限占用。Worker 进程可以被外部强制终止；容器层另设 CPU/内存/PID 与网络限制。

P0 不作吞吐承诺。冷启动创建 JVM/isolate 的成本需要后续按实际业务测量，再设计每租户并发配额和可信调度器。不能把 Java 宿主的并发能力直接当成 JS 函数的实测吞吐。
