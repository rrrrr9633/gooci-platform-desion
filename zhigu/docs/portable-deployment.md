# Linux 可搬运部署包

部署包自带 Node 24.21.0、已构建的 DSH、Gooci 插件、网页资源和运行依赖。目标服务器只解压和启动，不运行 npm/pnpm 安装、不编译项目源码。账号、模型凭据、租户数据和 SSH 凭据不进入发布包。

固定在 `/gooci-dsh` 部署、更新、启停、备份和回滚，可使用 [服务器运维脚本与说明](server-operations.md)。**当前包不兼容标准 CentOS 7.9 的 glibc 2.17**；脚本会先检查系统基线，不能通过脚本消除 Node 与系统运行库的不兼容。

## 构建端

保持 `deepseek-harness` 和 `gooci-dsh-plugins` 相邻。先按各工程流程安装依赖并完成构建，再在插件工程执行：

```sh
npm run test:portable
npm run package:portable -- --arch x64
```

打包工具读取现有构建结果，不修改上游工程或开发依赖。按包的发布文件清单收集运行文件，递归收集运行依赖和已安装 peer，保留共享模块身份，使用包内相对链接。目标平台缺失的预编译包按锁文件的精确版本和 SHA-512 下载；本仓库 native workspace 的预编译系统包按相同版本下载并记录 npm 完整性摘要。Node 归档按官方发布的 SHA-256 校验。运行文件中的 Markdown、YAML、图片、WASM 等资源会保留。

当前已验证 macOS ARM64 构建机组装 Linux x64 包，在 Ubuntu 24.04.4 x64 / glibc 2.39 上运行。JavaScript 和网页使用已有构建产物，Linux 原生组件使用相应平台的预编译文件，不复制 macOS 原生二进制作为 Linux 运行依赖。其他 Linux 版本及 ARM64 需另行验收。

产物位于 `.artifacts/portable/`：

- `gooci-dsh-linux-x64.tar.gz`：完整发布包。
- `gooci-dsh-linux-x64.tar.gz.sha256`：传输校验。
- `gooci-dsh-linux-x64/manifest.json`：目标平台、Node 版本、上游与插件提交、组件清单及下载校验信息。

首次构建需要从 Node 官方站点和 npm 获取目标平台文件；后续缓存放在 `.artifacts/portable/cache/`。构建机需要 Node 及其 npm（打包工具使用 npm 自带的 packlist/semver）、tar 和 xz 支持。Linux 启动包仅携带 Node 可执行文件，不要求服务器安装 npm 或 pnpm。

## 目标服务器

需使用普通服务账号，并满足系统层要求：Bubblewrap 0.8+ 位于 `/usr/bin/bwrap`，内核和安全策略允许所需命名空间；标准 shell、系统库和基础命令可用。已有 Nginx/AIOS 不需要重新部署。

将程序解压到固定路径，将数据与配置放在程序目录外。例如：

```text
/srv/gooci-dsh/
├── gooci-dsh-linux-x64/
├── dsh.env
└── data/
```

`dsh.env` 使用仅服务账号可读取的权限，内容例如：

```dotenv
DSH_HOME=/srv/gooci-dsh/data
DSH_HOST=127.0.0.1
DSH_PORT=3080
GOOCI_PUBLIC_ORIGIN=https://dsh.example.com
GOOCI_ADMIN_USERNAME=admin
GOOCI_ADMIN_PASSWORD=替换为至少12字符的初始化密码
```

校验、检查、启动：

```sh
sha256sum -c gooci-dsh-linux-x64.tar.gz.sha256
tar -xzf gooci-dsh-linux-x64.tar.gz
./gooci-dsh-linux-x64/bin/check
DSH_ENV_FILE=/srv/gooci-dsh/dsh.env ./gooci-dsh-linux-x64/bin/start
```

`bin/check` 检查平台、原生模块加载器、PTY、图像处理和真实 Bubblewrap 命名空间。`bin/start` 从包内加载 Node，以官方 DSH CLI 启动 `web` profile。首次启动只初始化本地 profile 清单、插件链接和数据；保留已有 patch 与用户文件。初始化完成后可以移除初始管理员密码变量。systemd 的 ExecStart 指向 `bin/start`，通过 `DSH_ENV_FILE` 指定配置。

## Ubuntu 24.04 AppArmor

Ubuntu 的非特权 user namespace 限制可能使普通账号的 Bubblewrap 失败。可针对这份部署包的 Node 绝对路径配置应用规则；不需要全局关闭 AppArmor 或修改全局 sysctl。以下路径必须换成实际安装路径：

```text
abi <abi/4.0>,
include <tunables/global>
profile gooci-dsh /srv/gooci-dsh/gooci-dsh-linux-x64/runtime/bin/node flags=(unconfined) {
  userns,
}
```

由管理员放入 `/etc/apparmor.d/gooci-dsh` 并通过 `apparmor_parser -r` 加载，再以服务账号执行 `bin/check`。这条规则允许指定运行时创建命名空间，工具的文件与网络边界仍由插件的 Bubblewrap 挂载和参数执行。依据见 [Ubuntu 24.04 发布说明](https://discourse.ubuntu.com/t/ubuntu-24-04-lts-noble-numbat-release-notes/39890)。

## 更新与验证边界

当前版本要求使用固定程序安装路径。个人 profile 中存在绝对链接；启动脚本遇到指向另一安装位置的链接会拒绝启动，不会静默重定向。更新时停服，备份完整 DSH_HOME，替换固定路径下的程序目录，再启动。数据库 schema 升级后的回退需要匹配的数据备份，不能仅回退程序。

包内提供预装的 Gooci 插件组合。新增运行插件应重新制作并验证发布包；首版未把运行时在线安装插件作为离线交付验收范围。模型 API、业务 MCP 和 AIOS 接入仍需配置，并要求相应网络连通。

2026-10-16 测试覆盖：不依赖 PATH 中的 Node/pnpm 启动、包传输校验、首次 profile 初始化、管理员与租户登录、静态资源、工作区/会话、认证 WebSocket、模拟模型流式响应、重启恢复，以及 Linux 文件/网络隔离、PTY 输入/调整尺寸/中断、取消后子进程清理和命名空间被拒绝时的拒绝执行。模拟模型不验证真实服务商密钥和外部模型网络。

局域网 HTTP 下的管理员模型配置由 Gooci 界面插件适配，复用原生设置表单和后端权限校验；无需修改上游代码。`node --test tests/remote-settings-ui.test.mjs` 使用真实非回环 IPv4 地址，覆盖模型地址及凭据保存、刷新回读、服务重启持久化，以及非超级管理员不能获得配置能力。
