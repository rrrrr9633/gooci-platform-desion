# P0 与 P1 实现边界

方案来源：https://chatgpt.com/space/page_f04e008c80bc8191acca2e90b2237fe9

本仓库全新实现，不读取、复制或依赖 apix。P0 验证 GraalJS ESM、同步函数、受限宿主桥、资源预算与独立 Worker 进程。P1 实现控制库迁移、身份映射、租户成员、应用授权、服务认证与 DSH 主体委托。

业务数据源、业务 CRUD、业务事务 SDK、发布、DSH 插件和静态页面交付分别属于 P2 及以后，本轮不提供公共代码执行接口。

## 数据库边界

- 使用用户指定的远程 `192.168.0.223:5432/gooci_dsh_apps`（2026-10-30 起；此前为 `aios_v2026`，现已与其隔离）。
- 平台持久表只在 `dsh_runtime_control` 中创建，绝不写入 `public`。
- 集成测试使用随机的 `dsh_rt_test_*` schema，结束只删除本次测试创建的 schema。
- 不安装本机 PostgreSQL，不启动 PostgreSQL Docker 或 Testcontainers。
- 密码与签名私钥来自环境或 git 忽略的开发目录。

## 验证项目

P0：执行 ES Module；宿主方法边界；禁止 Java、文件和网络访问；拒绝 Promise 返回；有界日志和结果；死循环超时；父进程可以终止 Worker；失败不能降级为 TRUSTED。

P1：真实 PG 迁移；两个租户和两个应用互相隔离；同租户未授权应用不可见；成员撤权立即生效；服务 JWT 与主体 JWT 分别验证；错误 issuer/audience/签名/期限被拒绝；jti 重放被拒绝；客户端 role/tenant/app 输入不能提升权限。

实际测试结果与选定运行组合在完成验证后记录到 `verification.md`。
