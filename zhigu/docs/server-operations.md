# `/gooci-dsh` 离线部署与运维

脚本：[`scripts/server/gooci-dsh.sh`](../scripts/server/gooci-dsh.sh)。上传到服务器 `/gooci-dsh/gooci-dsh.sh` 后使用。部署包由管理员自行上传；脚本不连接构建机、不下载包、不安装 npm、不构建源码。只管理 DSH 和 Gooci 插件，不管理 AIOS、数据库、Redis 或 Nginx。

## 先确认 CentOS 7.9 的兼容性限制

**当前完整包不能直接运行在标准 CentOS Linux 7.9.2009 上。运维脚本不是 CentOS 7 兼容运行包。**

| 项目 | 标准 CentOS 7.9 | 当前部署基线 |
| --- | --- | --- |
| glibc | 2.17 | Node 24 官方包需要 ≥ 2.28 |
| 内核 | 3.10 系列 | 本脚本采用 Node 24 官方支持基线 ≥ 4.18 |
| libstdc++ | 旧系统版本 | Node 官方构建要求 `GLIBCXX_3.4.25`；实际运行包内 Node 时检查 |
| 工具隔离 | 取决于安装版本和系统策略 | `/usr/bin/bwrap` ≥ 0.8，实际命名空间探测通过 |

来源：[Node 24 构建与平台要求](https://github.com/nodejs/node/blob/v24.x/BUILDING.md#platform-list)、[官方二进制工具链](https://github.com/nodejs/node/blob/v24.x/BUILDING.md#official-binary-platforms-and-toolchains)、[CentOS 7 glibc 包索引](https://vault.centos.org/centos/7/updates/x86_64/Packages/)。Node 官方说明部分旧内核可能工作；本脚本采用其支持基线，不将未知组合当成已验收环境。

`check` 会输出实际系统、内核、glibc、Bubblewrap 和缺失命令。在标准 CentOS 7 上，`check`、`init` 和 `deploy` 会失败；兼容性检查发生在停服、替换程序和创建账号之前。即便预检通过，仍需加载目标包的 Node、原生模块并执行真实隔离探测。

已验证的应用运行组合是 Ubuntu 24.04.4 x64。若必须保留 CentOS 7，需另做运行环境及原生依赖适配并在目标机验证；仅换一个旧 Node 版本或替换系统 glibc 不能视为可行方案。脚本不会修改系统 glibc、内核、SELinux、AppArmor 或全局 sysctl，也不会绕过隔离探测。

脚本使用 Bash 4.2 / systemd 219 可识别的语法，归档校验支持系统 Python 2.7 或 Python 3 标准库；这表示检测脚本可以在 CentOS 7 执行，不表示应用兼容。

## 上传布局

先由管理员创建目录，再上传脚本、完整包和校验文件：

```sh
sudo mkdir -p /gooci-dsh/incoming
sudo chown root:root /gooci-dsh
sudo chmod 755 /gooci-dsh
```

```text
/gooci-dsh/
├── gooci-dsh.sh
├── incoming/
│   ├── gooci-dsh-linux-x64.tar.gz
│   └── gooci-dsh-linux-x64.tar.gz.sha256
├── gooci-dsh-linux-x64/     # 固定程序路径；deploy 创建/替换
├── dsh.env                 # 初始化生成，后续更新保留
├── data/                   # 全部 DSH_HOME 数据，更新保留
├── service-home/           # 普通服务账号 HOME
├── backups/                # 停服时完整备份，root 私有
└── failures/               # 恢复时保留的失败/被替换状态
```

上传使用有权限的账号或先上传到临时目录再由管理员移动。不要让应用运行账号拥有 `/gooci-dsh` 顶层目录。运维命令以 root/sudo 执行，应用进程由专用普通账号 `gooci-dsh` 运行。不要将旧安装的 `data` 直接拷贝到另一安装路径；已有 profile 的链接需要单独迁移。

## 首次部署

先运行检测；**CentOS 7 默认环境在此停止，不能继续把下面步骤视为部署成功方案。**

```sh
sudo bash /gooci-dsh/gooci-dsh.sh check
```

在满足基线的服务器上，先由管理员安装 Bubblewrap、curl、Python 和标准 GNU 工具。Ubuntu 24.04 还需按 [部署文档](portable-deployment.md#ubuntu-2404-apparmor) 配置 AppArmor，规则中的 Node 路径改为 `/gooci-dsh/gooci-dsh-linux-x64/runtime/bin/node`。其他系统按实际策略处理权限；脚本不会关闭 SELinux 或自动放开防火墙。

以下将 `192.168.0.224` 换成实际 IP；初始化要求 HTTP 和显式的非特权端口：

```sh
sudo bash /gooci-dsh/gooci-dsh.sh init http://192.168.0.224:3081
sudoedit /gooci-dsh/dsh.env
sudo bash /gooci-dsh/gooci-dsh.sh deploy /gooci-dsh/incoming/gooci-dsh-linux-x64.tar.gz
sudo bash /gooci-dsh/gooci-dsh.sh status
```

初始化自动生成随机管理员密码，仅写入权限 `600` 的 `dsh.env`，不输出到终端或日志。可在首次启动前通过 `sudoedit` 查看/修改；账号为 `admin`。`init` 不启动服务，遇到已有配置、数据或服务文件会拒绝覆盖。重置现有管理员密码不能靠重新执行 `init`。

配置示例：

```dotenv
DSH_HOME=/gooci-dsh/data
DSH_HOST=192.168.0.224
DSH_PORT=3081
GOOCI_PUBLIC_ORIGIN=http://192.168.0.224:3081
GOOCI_ADMIN_USERNAME=admin
GOOCI_ADMIN_PASSWORD='初始化自动生成的密码'
```

`dsh.env` 由包内 Node 的 `--env-file` 读取，脚本不使用 shell `source` 执行配置。`$` 等字符不会被当作 shell 变量展开。首次部署成功后可移除初始化密码变量；账号已持久化到 `data`。不要把 `DSH_HOME` 改到其他目录，脚本按固定位置备份和恢复。

DSH CLI 要求绑定具体地址，不接受 `0.0.0.0` 或 `::`；`DSH_HOST` 应填写本机实际 IP。经 Nginx 反向代理时可绑定 `127.0.0.1`，`GOOCI_PUBLIC_ORIGIN` 仍填写浏览器实际访问来源。脚本的 HTTP 健康检查会携带对应 Host 请求头。

`deploy` 校验 SHA-256、归档路径、架构、配置与包内 Node，随后停服、备份、替换固定程序目录，运行 `bin/check` 并启动服务。连续三次 HTTP 登录租户接口检查通过后，设置开机自启。归档须来自可信构建方；随包 SHA-256 用于完整性校验，不是签名认证。

由管理员按实际局域网范围开放 TCP 3081，然后访问 `http://实际IP:3081`，验证管理员登录、模型配置、测试会话和需要的工具。HTTP 检查不等于模型 API 或 AIOS 联调已经通过。

## 更新和日常管理

把新包及对应 `.sha256` 上传完成后，再运行相同的 `deploy` 命令。可以在上传完成后原子改名，避免脚本读到尚未上传完成的文件。程序目录保持固定；配置、账号、模型密钥、会话和工作区保留。

```sh
sudo bash /gooci-dsh/gooci-dsh.sh deploy /gooci-dsh/incoming/gooci-dsh-linux-x64.tar.gz
sudo bash /gooci-dsh/gooci-dsh.sh start
sudo bash /gooci-dsh/gooci-dsh.sh stop
sudo bash /gooci-dsh/gooci-dsh.sh restart
sudo bash /gooci-dsh/gooci-dsh.sh status
sudo bash /gooci-dsh/gooci-dsh.sh logs 200
sudo bash /gooci-dsh/gooci-dsh.sh logs --follow
```

服务名称为系统级 `gooci-dsh.service`，不是测试机现有的用户级 `gooci-dsh-test.service`。等价管理命令为 `sudo systemctl restart gooci-dsh` 和 `sudo journalctl -u gooci-dsh`，不带 `--user`。`status` 同时显示 systemd 内存和主进程 RSS（KiB）；不同口径不能相加。

脚本不自动清理备份、失败状态或已上传的包。每次更新暂存一份新程序并完整备份旧程序和数据，需要预留相应磁盘空间。确认新版本正常后，再按保留周期处理旧文件。

## 备份、回滚和中断恢复

```sh
sudo bash /gooci-dsh/gooci-dsh.sh backup
sudo bash /gooci-dsh/gooci-dsh.sh backups
sudo bash /gooci-dsh/gooci-dsh.sh rollback 20261016-160000-12345 --restore-data
```

把示例 ID 换成 `backups` 列出的真实 ID。`backup` 停服后复制完整程序、配置、数据（包括凭据密钥）、systemd 文件及原启用状态；原本运行时备份后重新启动，原本停止则保持停止。仅出现 `COMPLETE` 标记的目录是完整备份。首次部署前的空数据备份不含程序，不能作为人工版本回滚目标。

**回滚恢复到备份时刻，备份之后的新会话、配置等不会继续出现在恢复后的服务中。** 因为数据 schema 可能升级，脚本要求显式 `--restore-data`，程序和数据配套恢复。回滚前另存一份当前完整备份；被替换状态也保留在 `failures` 下。

安装/更新失败后，会尝试自动恢复旧程序、配置、数据和原运行状态。若磁盘写满或恢复本身失败，会保留 `.transaction` 并报错，不假称恢复成功。断电、`kill -9` 等未执行退出处理的中断也可能留下该文件。先排查磁盘与权限，然后执行：

```sh
sudo bash /gooci-dsh/gooci-dsh.sh recover
sudo bash /gooci-dsh/gooci-dsh.sh status
```

`recover` 恢复 `.transaction` 指向的完整备份，不需要当前程序/数据目录完整。不要直接删除事务文件后继续更新。

## 验证范围

`node --test tests/server-operations.test.mjs`：在 Linux 临时目录中测试正常更新、SHA 不符拒绝、更新后检查失败的数据恢复、人工回滚、停止状态备份、中断恢复、CentOS 7 基线拒绝和不安全归档拒绝。用替代的服务控制函数隔离 systemd 操作，不停止现有服务，不等同于在 CentOS 7 上运行 DSH。macOS 只执行语法/帮助测试，Linux 流程明确标记跳过。

实际部署包另经归档校验。尚未在用户目标 CentOS 7.9 机器上执行；该系统的默认运行库与当前包不兼容。
