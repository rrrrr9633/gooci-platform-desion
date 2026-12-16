# Linux 部署与本地工具隔离

默认保持一个 `dsh web` 进程，所有账号在该进程中使用独立 Cordis 服务上下文。Linux 适配只替换插件中的本地命令和终端 provider；不修改 DSH 源码，也不为用户启动常驻 DSH、Worker 或容器。执行工具时才产生 Bubblewrap 和实际命令进程；交互式终端持续到终端关闭或服务释放。

## 服务器准备

要求 Node.js 24.14+、已构建的相邻 DSH 0.2.1-alpha.2、原生 node-pty 依赖，以及 Bubblewrap 0.8+。必须以普通 Linux 服务账号运行 DSH，不能以 root 运行本地工具。运行账号需要能创建 user、mount、PID、IPC、network、UTS 和 cgroup namespaces，且能在新的 PID namespace 中挂载 proc。

Debian / Ubuntu 的系统依赖可由运维安装：

```sh
sudo apt-get update
sudo apt-get install bubblewrap procps
# 以下仅用于本工程的动态加载攻击测试；也是需要编译 Node 原生依赖时的构建环境
sudo apt-get install build-essential python3
```

安装后回到普通服务账号，在插件工程执行：

```sh
pnpm install --frozen-lockfile
pnpm run build
pnpm run test:linux
pnpm run install:local
node --env-file=.env.local ../deepseek-harness/apps/cli/lib/bin.js web --host 127.0.0.1 --port 3080 --no-open
```

`.env.local` 中的 DSH_HOME、插件安装路径和上游路径必须使用目标服务器路径。运行目录放在服务账号拥有的独立数据目录（例如 `/srv/gooci/home-gooci`），不要放进只读系统或运行依赖目录。首次安装新服务器需要初始化管理员密码；迁移已有数据则沿用已有账号。HTTPS 代理部署按主 README 设置 GOOCI_PUBLIC_ORIGIN。

跨机器迁移时停服备份完整 DSH_HOME。已有个人 profile 的依赖链接和工作区/会话 cwd 包含绝对路径；应保持原有部署路径，或另做路径迁移，不能把 macOS 的 `/Users/...` 链接原样放到不同 Linux 路径后直接启动。本次适配不会自动重写已有会话文件。

一些发行版的 AppArmor、user namespace 策略，或外层容器的 seccomp、只读/遮蔽 proc 挂载，会拒绝嵌套沙箱。插件启动用户服务时实际执行一次受限 `/bin/true` 进行探测。失败后仍可登录和使用模型，但命令与终端都会报“Linux 命令沙箱不可用”；不会绕过策略执行。由服务器管理员针对 DSH/Bubblewrap 设置所需权限，不要为解决探测失败而把 DSH 改为 root，或全局关闭系统安全策略。

## 工具能访问什么

| 资源 | Linux 本地工具 |
| --- | --- |
| 当前用户 workspaces、tmp | 可读写，保留原路径 |
| 其他用户、主身份库、管理员密钥 | 不挂载，不能读取或修改 |
| 自己的 DSH 配置、会话数据库、附件库 | 不挂载，交给 DSH 原生接口管理 |
| 系统命令、库、DSH/插件运行依赖 | 指定目录只读 |
| 宿主 HOME、/run、Docker socket | 不挂载 |
| /proc | 仅显示本次沙箱的进程 |
| 工具网络 | 独立 namespace，仅沙箱自身回环，无宿主回环或外网 |
| 管理员模型 API | 由共享 DSH 模型服务调用，不受工具网络隔离影响 |

Linux 工具 HOME 指向自己的 workspaces，TMPDIR 指向自己的 tmp；PATH 使用系统路径和运行 DSH 的 Node 所在目录。不会继承主进程密码、密钥或代理认证。显式工具环境在沙箱内部设置，不能借 LD_PRELOAD 等变量劫持 Bubblewrap 的启动。需要联网安装依赖时，应由部署流程预装或另行设计受控出口；当前没有开放宿主网络的开关。

用户不能通过符号链接跳到未挂载目录。普通进程、交互式 PTY 和它们的后代使用相同文件边界；即使命令通过 setsid 脱离原进程组，取消时仍会随本次 PID namespace 退出。PTY 保留原生输入、窗口尺寸调整、前台中断和退出操作。原生工具控制管道也继续可用。

Bubblewrap 的保护由调用方选择的参数决定，单纯“安装 bwrap”不构成隔离。本插件使用明确挂载清单，不把宿主根目录整体挂进沙箱；设计依据见 [Bubblewrap 官方说明](https://github.com/containers/bubblewrap) 和 [选项说明](https://github.com/containers/bubblewrap/blob/main/bwrap.xml)。这里没有实现 CPU/内存/磁盘配额，也不把共享 DSH 中的服务端 Node 插件视为不可信代码隔离边界。

## 验证范围

`pnpm run test:linux` 必须在 Linux 上运行；缺少沙箱或原生终端能力会失败，不能以跳过结果代替验证。测试以临时数据建立两个用户，在同一个 Node 进程中调用原生 LocalSubprocessRuntime 的命令与 PTY 接口，验证：

- 并发读写自己的文件，拒绝另一用户文件、配置、符号链接及 /proc 路径。
- 用户动态加载环境只在沙箱中生效，宿主密码不进入子进程。
- 不能连接宿主测试服务，私有控制管道保持可用。
- 终端输入、尺寸调整和中断正常；取消后脱离 session 的后台进程停止写入。

当前实测环境：Debian 12 ARM64、Node 24.21.0、Bubblewrap 0.8.0、普通 uid 1000，运行于本机 Docker 的 Linux 虚拟机。测试容器仅包含测试文件及运行依赖；为允许内层 Bubblewrap 建 namespace/proc，外层测试容器放行了对应限制。这是测试环境配置，不是生产 Docker 安全配置模板。另以保留外层 proc 限制的容器实测探测失败，确认命令和终端都不会降级执行。目标服务器仍需运行此验证，尤其是不同 CPU 架构或发行版策略。
