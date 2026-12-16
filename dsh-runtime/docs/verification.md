# P0/P1 验收记录

验收日期：2026-10-28。独立项目：`dsh-js-runtime`（2026-10-29 更名为 `dsh-app-runtime`），初始分支 `codex/p0-p1`。

## 最终结果

在 macOS arm64、Temurin 25.0.5+8 上执行：

```bash
# 先设置远程数据库环境变量；不把密码写在命令参数中。
./scripts/verify-remote.sh
```

该脚本实际执行 `DSH_REMOTE_PG_TESTS=true ./scripts/mvn.sh -B -ntp clean verify`。最终 **BUILD SUCCESS**，6 个 Maven reactor 项目全部成功，耗时 38.084 秒。

| 验证范围 | 用例数 | 失败 / 错误 / 跳过 |
| --- | ---: | --- |
| GraalJS 实际 isolate 执行 | 23 | 0 / 0 / 0 |
| 独立 JVM Worker 进程 | 4 | 0 / 0 / 0 |
| 控制库真实远程 PG | 10 | 0 / 0 / 0 |
| JWT 验签与授权单测 | 13 | 0 / 0 / 0 |
| HTTP + 真实远程 PG 集成 | 3 | 0 / 0 / 0 |
| **Maven 合计** | **53** | **0 / 0 / 0** |

另外完成两组实际运行验证：

- **Linux amd64 Docker：10/10**。机器可读证据见 [容器报告](../runtime-worker/validation/linux-container-results.json)，复现步骤见 [Linux 验证说明](../runtime-worker/validation/VALIDATION.md)。
- **开发脚本 + 可执行 API JAR：11/11**。实际启动 `run-api.sh`，通过 `dev-client.py` 完成创建租户和应用、应用 token 读取、Bob 隔离、跨租户/兄弟应用拒绝、应用 token 禁止成员管理、无认证 401 和不输出令牌的身份查询。测试后 API 进程已停止。

最终本机日志保存在忽略目录 `.local/acceptance-verify.log`；HTTP 脚本记录为 `.local/api-script-smoke-result.json`。各模块 `target/surefire-reports` 包含本次结果，重新构建可再生成。

## P0 已验证的行为

- 使用锁定的 GraalJS Community Isolate 25.4.4.1.1，实际 `UNTRUSTED` 与 `spawnIsolate(true)`，无降级路径。
- ES Module 默认同步函数、JSON 输入/结果、不可变可信身份、UUID 和有界日志宿主桥。
- 禁止 Java 类、宿主 IO、文件导入、网络及跨模块逃逸；拒绝 Promise/thenable 和非法结果。
- 独立验证 CPU、墙钟、语句、堆、输出、日志与结果预算。
- 等待 JS 内部发出 loop-start 后，确认进程仍存活，再外部强杀；精确要求退出码 137 且无正常响应帧。随后新 Worker 返回 42。
- 强杀用例将 stdout 重定向临时文件，避免 JDK 关闭进程管道后误报 Stream closed；保留了对真实外部终止的验证。

Linux 容器实际启用了非 root 用户、无网络、只读 rootfs、删除全部 capabilities、no-new-privileges、2 CPU、1 GiB 内存、128 PID、独立 256 MiB `/tmp` tmpfs。该临时镜像使用服务器缓存 Debian 与校验过的官方 Temurin JDK；未运行 Node，也未操作 PostgreSQL。

## P1 已验证的行为

数据库为用户指定 `192.168.0.223:5432/aios_v2026`，实测 PostgreSQL **17.11**。未安装或启动本机 PostgreSQL，也未创建 PostgreSQL 容器。

- Flyway 迁移只作用于独立平台 schema；重复执行迁移不会重复建表。
- 外部身份按 issuer/subject 映射且并发注册无孤立 principal。
- 租户隔离、同租户应用授权、不可枚举无权应用、应用范围 token 限制。
- 当前权限每请求复查；成员停用、角色降级、应用授权撤销立即影响后续请求。
- 双签名、固定 issuer/audience/RS256、有效期、断言 jti 重放、不同配置别名下同 issuer 重放、scope 越权均有回归。
- 最后一个 OWNER 的并发保护，以及创建应用等待 tenant 锁时发生撤权的并发回归；撤权后不写入应用与 OWNER grant。
- 数据库故障返回通用服务错误，不误报凭据错误，也不泄露连接细节。

自动测试使用唯一的 `dsh_rt_test_control_*`、`dsh_rt_test_api_*`，脚本冒烟使用唯一的 `dsh_rt_test_smoke_*`。每组只清理自己创建的 schema。没有往现有业务表写测试数据，也没有保留测试租户。最终通过只读 JDBC 查询确认测试 schema 残留为 0；默认 `dsh_runtime_control` 尚未部署，正常启动 API 时才创建迁移。

## 交付边界

独立 API 与 Worker 可执行 JAR 均已打包。检查 API JAR 不包含 GraalJS、Worker 或 apix 依赖；Maven Enforcer 对 apix 依赖设有阻断规则。密钥与数据库凭据均在环境变量或被 Git 忽略的开发目录中。

生产 Dockerfile 的官方基础镜像标签/digest 已核对，但远程 Docker Hub 不可达，本轮未完整构建这两份模板。Linux 实测使用专门记录的验证镜像，二者不能混为同一构建结果。

本轮完成的是 P0/P1。业务数据源、租户业务 schema/数据库角色、业务 CRUD 与事务 SDK、调度器、动作发布、DSH 插件和静态应用发布尚未实现。没有把这些后续能力写成已完成，也没有将 P0 测试视为生产性能承诺或完整安全审计。
