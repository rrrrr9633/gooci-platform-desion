# P2 验收记录 — 2026-10-28

本轮开发环境为 macOS arm64 / JDK 25，GraalJS Community Isolate 固定为 25.4.4.1.1，数据库为指定远程 `192.168.0.223:5432/aios_v2026`，实测 PostgreSQL 17.11。没有安装、启动本机 PostgreSQL 或 PostgreSQL 容器，没有复用或依赖 apix。

## 最终结果

`./scripts/verify-remote.sh` 在 2026-10-28 17:17:16（Asia/Shanghai）完成 `clean verify`，9 个 reactor 项目全部成功，用时 3 分 3 秒。

| 测试组 | 用例数 | 失败 / 错误 / 跳过 |
| --- | ---: | --- |
| 控制库与授权 / 真实 PG | 10 | 0 / 0 / 0 |
| 凭据加密与私有密钥文件 | 2 | 0 / 0 / 0 |
| JWT | 13 | 0 / 0 / 0 |
| HTTP / 真实 PG | 4 | 0 / 0 / 0 |
| GraalJS 沙箱与同步代码边界 | 31 | 0 / 0 / 0 |
| P2 数据资源、隔离与事务 SDK / 真实 PG | 13 | 0 / 0 / 0 |
| 独立 Worker 进程 | 4 | 0 / 0 / 0 |
| Worker 强杀与真实 PG 未提交事务清理 | 1 | 0 / 0 / 0 |
| **合计** | **78** | **0 / 0 / 0** |

## 验证内容

- **数据源**：固定目标允许列表、AES-256-GCM 加密、随机 nonce、租户/资源 AAD、错误主密钥与跨用途解密拒绝；成功更新初始化密码会重加密，验证失败保留旧凭据；停用阻止后续业务调用。
- **数据库隔离**：同租户同环境共享 namespace，不同租户和 dev/prod 使用独立 schema；应用独立 DML 登录角色。使用真实受限连接直接验证跨应用、跨租户、控制表、隐藏列、DDL 和切换管理员角色均被拒绝。
- **资源初始化**：PENDING 名称/秘密先落控制库，目标 DDL 后激活。模拟目标已提交、控制状态尚未激活，重试复用同一 schema/角色/表；同名不同定义拒绝覆盖。
- **业务 CRUD**：类型校验、参数绑定、查询/排序/分页、字段读写权限、OWNER RLS、ALL 应用内共享、系统字段防伪造、显式更新/删除条件、超过 100 行整体回滚。
- **业务事务**：真实 GraalJS 两表写入成功提交，直接查询 `xmin` 验证两行来自同一个 PG 事务；第二步异常、被 catch 的 SDK/编码错误、ctx.fail、嵌套 tx、非法结果与超时均不留下写入。异步语法和 Promise 在执行前拒绝。
- **并发与资源**：版本冲突拒绝；8 次库存扣减请求在最多 2 个并发连接下竞争 3 个库存，恰好 3 次成功且无负库存；只读连接、事务截止时间及后续连接复用有回归。该用例验证正确性，不构成吞吐量基准。
- **进程故障**：真实子 JVM 写入未提交数据并发出标记后，父进程确认它仍运行，再 SIGKILL，要求退出码 137 且没有正常响应。轮询 PG 确认角色会话归零、未提交行消失，再启动新 Worker 成功提交。
- **HTTP**：真实端口、Token exchange 和远程 PG，覆盖数据源/绑定/资源/CRUD、字段权限、行隔离、VIEWER 只读、数据源停用、当前授权撤销与 128 KiB 请求限制。
- **同步语言边界**：在 UNTRUSTED isolate 中执行 Acorn 检查，禁止 async/await、Promise 标识符、动态 import、静态外部模块与重导出；移除异步全局能力。eval、Function 与生成器函数构造器不能生成代码，计算属性不能重新取到 Promise。解析器同样受资源预算约束。

## 打包与脚本

实际运行 `prepare-dev.sh` 和可执行 API JAR 的 `run-api.sh`，用 `dev-client.py --data-file -` 完成 7 项冒烟检查：未认证 401、Token exchange/空租户列表、stdin 创建租户、P2 配置加载、远程数据源注册且响应不包含秘密、数据源列表、连接检查。脚本记录在被忽略的 `.local/p2-script-smoke-result.json`。冒烟进程已停止，专用控制 schema 已删除。

密钥文件只有所有者权限，位于 Git 忽略目录。Maven Enforcer 在全部模块阻断 apix 及指定旧项目依赖；业务测试不会调用旧后端。API 与 Worker 的生产依赖保持分离，测试依赖不打入发布 JAR。

最终 JAR 检查通过：API 不含 Graal/Truffle/Worker/SDK；Worker 不含 control/migration/Flyway；两者均不含 apix。使用最终 Worker JAR 实际运行 `run-worker.sh`，返回 `SUCCEEDED`、`UNTRUSTED` 和 `{sum:42}`。OpenAPI 的 10 个路径、14 个操作及本地文档链接检查通过。

## 复现与证据

```bash
# 从仓库根目录执行；凭据通过环境变量提供，不写进命令参数。
./scripts/prepare-dev.sh
set -a
source .env
set +a
./scripts/verify-remote.sh
```

最终构建日志在本机忽略目录 `.local/p2-acceptance-verify.log`，机器可读结果在各模块 `target/surefire-reports/TEST-*.xml`。测试只创建唯一的 `dsh_rt_test_*` schema/角色，结束只清理各测试自身资源，不修改现有业务表。常规 `package` 未显式开启远程测试时会跳过它们，不能代替本次 `verify-remote.sh`。

全部测试结束后，独立只读 JDBC 查询确认 `dsh_rt_test_*` schema 和角色残留均为 **0**；默认 `dsh_runtime_control` 尚未部署。记录在本机 `.local/p2-database-cleanup-audit.txt`。正常启动 API 才会迁移默认控制 schema。

## 当前边界

本轮验收覆盖 P2 数据资源、隔离、CRUD 与同步本地事务 SDK。动作版本、签名执行信封、调度器/授权租约属于 P3；幂等、COMMIT_UNKNOWN 恢复和 Outbox 属于 P4；DSH 插件与静态页面发布尚未接入。没有公开任意脚本执行或 SQL 端点。

密码更新仅针对数据源初始化凭据；DBA 预绑定、主密钥无停机轮换、资源定义变更、跨实例总配额和生产容量验证未实现。Worker 私有绑定文件是可信启动输入，不能替代后续签名调度协议。

P0 的 Linux 容器报告是此前版本的历史证据；本轮 P2 及新增同步语法检查在 macOS 与远程 PG 上验证，没有重新验证 Linux 生产镜像，也没有完成生产安全审计。
