# DSH + Gooci Docker 离线测试包

适用架构：Linux x86_64 / amd64。镜像包含 DSH、Gooci 插件、网页资源、Node 24、Debian 12 用户态运行库、Bubblewrap、Python 3 和基础命令。AIOS、数据库、Redis、模型权重和任何账号/模型密钥均不在镜像中。服务器不需要安装 Node/npm，也不需要源码构建或 Compose。

**这是供目标 CentOS 7.9 服务器验证的镜像，不代表已在该系统上验收。** 镜像提供新版 glibc，但 Docker 仍使用宿主内核。运行时、旧 Docker/seccomp 以及工具隔离必须在目标机检测。当前运维脚本保留标准容器权限；本地命令沙箱失败时，Gooci 拒绝命令和终端执行，登录、模型配置和模型对话可以独立验证。

## 交付文件

```text
gooci-dsh-image.tar.gz            # docker save 导出的完整离线镜像
gooci-dsh-image.tar.gz.sha256     # 镜像传输校验
image-id.txt                     # 同一镜像的配置 ID / 可选 containerd ID；load/start 会核对
image-tag.txt                    # 便于查看的镜像标签
README.md                       # 本文
```

构建脚本只生成以上五个镜像更新文件，不含运维脚本、测试数据或测试账号。运维脚本统一维护在仓库 `scripts/docker/gooci-dsh-docker.sh`，首次部署或脚本升级时单独上传到服务器 `/opt/gooci-dsh/gooci-dsh-docker.sh`。后续更新镜像只需上传这五个文件。

## 服务器目录

服务器的上传、解压和运维目录统一为 **`/opt/gooci-dsh`**。脚本以自身所在目录为部署根目录，从其他工作目录调用也会使用这里的文件。

| 服务器路径 | 用途 | 容器内对应路径 |
| --- | --- | --- |
| `/opt/gooci-dsh/gooci-dsh-docker.sh` | 部署和运维入口 | 不挂载 |
| `/opt/gooci-dsh/gooci-dsh-image.tar.gz` | 待导入的离线镜像 | 不挂载 |
| `/opt/gooci-dsh/config/dsh.env` | 管理员及访问地址配置 | `/run/gooci/dsh.env`，只读 |
| `/opt/gooci-dsh/data/` | 持久化数据 | `/gooci-dsh/data/` |
| `/opt/gooci-dsh/backups/` | 运维脚本生成的备份 | 不挂载 |

镜像内的程序也位于 `/opt/gooci-dsh`，由镜像提供。脚本只挂载上表的配置和数据目录；不要把整个服务器 `/opt/gooci-dsh` 挂载到容器的同名路径，否则会遮住镜像中的程序。

## 首次安装

先在服务器准备能够正常运行的 Docker Engine。脚本不自动安装或升级 Docker，也不改动已有容器。可先保留以下输出，便于排查 CentOS 7 兼容性：

```sh
uname -r
docker version
docker info
```

在服务器准备上传目录：

```sh
sudo mkdir -p /opt/gooci-dsh
```

首次安装时，将输出目录中的五个文件上传到服务器 **`/opt/gooci-dsh/`**，另外将仓库 `scripts/docker/gooci-dsh-docker.sh` 单独上传到 `/opt/gooci-dsh/gooci-dsh-docker.sh`。然后导入镜像，脚本会自动校验 SHA-256 和镜像 ID：

```sh
cd /opt/gooci-dsh
sudo chmod 755 ./gooci-dsh-docker.sh
sudo bash ./gooci-dsh-docker.sh load
```

把下面的 `192.168.0.224` 替换为目标服务器实际 IP：

```sh
sudo bash ./gooci-dsh-docker.sh init http://192.168.0.224:3081
sudoedit /opt/gooci-dsh/config/dsh.env
sudo bash ./gooci-dsh-docker.sh start
sudo bash ./gooci-dsh-docker.sh status
sudo bash ./gooci-dsh-docker.sh doctor
```

`init` 创建全新数据目录，管理员用户名 `admin`；随机初始密码仅保存在 `/opt/gooci-dsh/config/dsh.env`，通过 `sudoedit` 查看或在首次启动前修改。配置不通过 shell 执行，密码中的 `$` 不会展开。已有 `data`/`config` 时拒绝覆盖；不要把旧裸机部署的数据目录直接用于本镜像，旧 profile 链接需要专门迁移。

配置文件示例：

```dotenv
GOOCI_PUBLIC_ORIGIN=http://192.168.0.224:3081
GOOCI_ADMIN_USERNAME=admin
GOOCI_ADMIN_PASSWORD='初始化生成的随机密码'
```

内部端口固定为 `3080`，容器内数据路径为 `/gooci-dsh/data`，对应服务器 `/opt/gooci-dsh/data`；外部端口保存在 `/opt/gooci-dsh/host-port.txt`。DSH 不接受 `0.0.0.0` 监听，容器入口会自动选择自己的具体 IPv4 地址，容器重新创建后会重新识别，不需要手动填写容器 IP。健康检查连接内部地址，并携带配置的公开 Host。

服务启动后访问 `http://目标服务器IP:3081`。主机防火墙需要允许实际使用的端口。登录后进入“设置 → 模型”配置 API；该镜像包含局域网 HTTP 管理员模型配置适配。

## 检测结果如何判断

- `start` 的原生检查通过：包内 Node、原生模块、PTY 和图片处理可以加载。
- `status` 显示 `healthy`：HTTP 服务和登录租户接口可用，不代表真实模型服务已经验收。
- `doctor` 返回 `0`：上述检查和 Bubblewrap 命名空间探测通过。
- `doctor` 返回 `2`：原生模块通过，但本地命令沙箱不可用；输出会说明命名空间/权限错误。继续测试登录、模型配置和对话，不要把此结果当作完整工具能力通过。

镜像内进程使用 UID/GID `10001:10001`，脚本为新数据目录设置相应权限。默认去掉容器 capabilities，启用 no-new-privileges，并保留 Docker 默认 seccomp、AppArmor/SELinux 行为。数据/config 绑定挂载使用 `:Z`，让 Docker 在 SELinux 系统上为这两个专用目录设置容器标签。脚本不使用 privileged、host PID、Docker socket 或自动关闭 SELinux。

在当前 Ubuntu 测试机上，默认 Docker 策略实测拒绝 Bubblewrap 创建嵌套命名空间，因此本次交付默认配置的本地命令/终端未通过验收；登录、模型配置、模拟模型流式响应和重启持久化已通过。目标 CentOS 的实际内核还可能缺少所需能力。为本地工具适配容器策略需要单独验证，不通过添加全面特权来掩盖失败。

## 运维

```sh
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh status
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh logs 200
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh logs --follow
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh stop
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh start
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh restart
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh backup
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh update /opt/gooci-dsh/incoming-20261018002
```

容器名 `gooci-dsh`，设置了 `unless-stopped` 重启策略。默认日志按每份 20 MB、3 份轮转。`backup` 停服打包完整 `data`、`config` 和镜像/端口元数据，原本运行时备份后恢复运行，文件放在 `/opt/gooci-dsh/backups`。备份包含凭据，只允许管理员读取。

更新使用 `update <交付目录>`，自动完成镜像校验、导入、原生检查、容器切换和 HTTP 健康检查。它保留绑定挂载的 `data`/`config` 及端口，不执行 `init`；数据目录此前已删除时会按 UID/GID `10001:10001`、权限 `700` 重建空目录。需要保留回滚数据时，更新前自行执行 `backup` 并保留旧镜像；用户不需要旧数据时可以直接更新。遇到数据库 schema 升级，回滚要恢复配套的旧镜像、配置和完整数据备份。脚本不自动回滚应用版本或数据。

AIOS 仍可使用 JAR + Nginx。新 DSH 的第三方接入配置需要重新登记实际 AIOS 来源和应用凭据。容器里的 `127.0.0.1` 指容器自身；MCP/AIOS 后端地址应使用容器可访问的地址，不能直接沿用宿主机回环地址。

## AIOS 使用 HTTPS 域名时接入 DSH

适用于 AIOS 页面 `https://aios.goocidata.cn/aios/#/dsh`、API `https://aios-api.goocidata.cn`、Docker 已发布 `172.21.32.9:3080` 的部署。HTTPS 页面嵌入 HTTP iframe 会被浏览器作为混合内容阻止，见 [MDN 混合内容说明](https://developer.mozilla.org/en-US/docs/Web/Security/Defenses/Mixed_content)。API 的 HTTP 200 只代表请求收到了响应，还应检查 JSON 中的 `success/code/data` 和 `data.platformUrl`。

### 先排除配置接口返回 200 空响应

2026-10-16 在已登录的线上浏览器中实测：`/api/auth/user-info` 正常返回业务码 0，而 `/api/dsh/integration/config` 返回 HTTP 200、`Content-Length: 0`，没有 JSON；省略必填的 `parentOrigin` 及访问不存在的 DSH 路由也返回同样的空响应。服务器随后提供的日志确认，运行 `gooci-aios-apix-202610161918.jar` 的进程收到此请求并抛出 `NoResourceFoundException: No static resource api/dsh/integration/config`。此时页面还没有生成 iframe，直接原因是该后端没有注册对应路由。AIOS 的 `NoResourceFoundException` / `NoHandlerFoundException` 处理只写日志且返回 void，导致缺失路由表现为 200 空响应。

在服务器查明 28080 的实际 Java 进程（当前 `aios-api.conf` 转发到此端口）：

```sh
sudo ss -lntp | grep ':28080'
ps -eo pid,args | grep '[j]ava'
```

根据进程命令中的 JAR 路径，检查**正在运行的那个版本**：

```sh
/opt/jdk-21.0.10/bin/jar tf /opt/aios/实际运行的版本.jar \
  | grep 'com/goocidata/aios/controller/DshIntegrationController.class'
```

应存在该 Controller 类。若缺失，部署包含此接口的新包；若已存在，继续根据接口响应头的 `X-Request-Id` 检查后端日志、Controller 注册情况和实际代理目标。本地已打包的 `aios-apix/target/gooci-aios-apix.jar` 包含 DSH Controller、Service 和配置类，配套 `.jar.sha256` 可用于核对上传文件。修正后，已登录请求应返回包含 `data.clientId` 和 `data.platformUrl` 的 JSON；缺少租户配置或来源未授权也应返回明确业务错误。

该次生产日志还显示 `[restartedMain]` 和 LiveReload 35729，说明 DevTools 已启用。更新后的 `deploy-aios.sh` 在 `-jar` 前添加 `-Dspring.devtools.restart.enabled=false` 和 `-Dspring.devtools.livereload.enabled=false`，用于生产部署时关闭开发热重启与 LiveReload。此调整不代表已经证实 DevTools 是路由缺失原因，仍需比对服务器 JAR 内容及校验值。

### 配置 DSH 的 HTTPS 入口

此场景使用独立公开地址 **`https://dsh.goocidata.cn`**，由 Nginx 转发到 `http://172.21.32.9:3080`。浏览器到 Nginx 使用 HTTPS，Nginx 到 Docker 仍使用 HTTP。当前 AIOS 前端只接受没有路径的 `platform-url`，DSH 的页面、资源和 WebSocket 也使用根路径，因此不要填写 `https://aios.goocidata.cn/dsh`。

1. 将 [DSH Nginx 配置](../../nginx/conf.d/dsh.conf) 上传为服务器 `/etc/nginx/conf.d/dsh.conf`。该文件复用 `/etc/nginx/certs/aios.pem` 和 `/etc/nginx/certs/aioss.pem`；提供的证书覆盖 `*.goocidata.cn`。确保 `dsh.goocidata.cn` 的 DNS 与端口映射通向这台 Nginx；若还有前置 TLS 网关，也需配置该域名的证书和转发。该配置包含 WebSocket 的 Upgrade/Connection 转发，参见 [Nginx 官方说明](https://nginx.org/en/docs/http/websocket.html)。只上传新增配置文件，不用替换整个 Nginx 目录。

   ```sh
   sudo nginx -t && sudo nginx -s reload
   ```

2. 编辑服务器 `/opt/gooci-dsh/config/dsh.env`，只更新下面这一项，保留其他配置与管理员凭据：

   ```dotenv
   GOOCI_PUBLIC_ORIGIN=https://dsh.goocidata.cn
   ```

   然后重新启动现有容器。保留当前端口映射和数据，不重新执行 `init`：

   ```sh
   sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh restart
   ```

   镜像通过挂载的 `dsh.env` 加载设置，重启即可生效。如果自行创建容器时额外用 `-e` 或 `--env-file` 固定了 `GOOCI_PUBLIC_ORIGIN`，应同时更新容器环境并按原有挂载/端口重建；进程环境优先于 Node 读取的配置文件。切换后直接使用 IP 访问可能返回 `INVALID_HOST`，管理入口改用上述 HTTPS 域名。

3. 在服务器 `/opt/aios/config/application-prod.yml` 的现有 `aios.dsh` 下合并以下地址配置。保留当前 Client ID、Client Secret、MCP audience 及其他租户配置，不要重复添加顶层 `aios:`：

   ```yaml
   aios:
     dsh:
       platform-url: "${AIOS_DSH_PLATFORM_URL:https://dsh.goocidata.cn}"
       integrations:
         ai-demo1:
           # 保留当前 client-id 和 client-secret
           allowed-origins: "${AIOS_DSH_ALLOWED_ORIGINS:https://aios.goocidata.cn}"
   ```

   检查 AIOS 启动环境中的 `AIOS_DSH_PLATFORM_URL` / `AIOS_DSH_ALLOWED_ORIGINS`，已有值会覆盖上述默认值。后端 Java 进程需要重启；当前 `deploy-aios.sh` 固定使用 `prod`，不会读取 `application-dev.yml`。只改 YAML 不需要重新构建 JAR；该部署脚本本身要求有待部署 JAR，请按实际服务的重启方式执行。AIOS 后端还会用 `platform-url` 请求 DSH 票据和 JWKS，因此 Java 所在服务器也必须能解析并访问该 HTTPS 地址。

4. 在 DSH 第三方接入应用 `aios` 中，允许来源应包含 **`https://aios.goocidata.cn`**，没有 `/aios/` 或 `/#/dsh`。AIOS 与 DSH 两端的 Client ID、Client Secret、外部租户编码保持一致。

部署后依次检查：

```sh
# 在 AIOS 后端所在服务器执行；不要通过 -k 忽略证书问题。
curl --noproxy '*' -fsS https://dsh.goocidata.cn/auth/login-tenants
curl --noproxy '*' -fsS -o /dev/null -D - \
  'https://dsh.goocidata.cn/embed/aios?parent_origin=https%3A%2F%2Faios.goocidata.cn'
```

第一条应返回带 `items` 的 JSON，第二条应返回 HTTP 200，CSP `frame-ancestors` 包含 AIOS 来源。浏览器的配置接口应返回业务成功且 `data.platformUrl` 为 `https://dsh.goocidata.cn`；接下来应出现 `/embed/aios`、票据申请、`/embed-api/v1/session/exchange` 和状态为 101 的 WebSocket。若停在某一步，检查该请求的响应 JSON 或 Console 报错；MCP 连接失败属于后续业务链路，需另行核对 DSH 中的 MCP URL 与 AIOS 的 `mcp-audience`。

本次提供的 Nginx 目录中，`aios.conf`、`klf.conf`、`yichang.conf` 都声明了 `aios.goocidata.cn` 的 80/443 虚拟主机，而 `nginx.conf` 加载所有 `conf.d/*.conf`。若服务器仍是此配置，应确认实际承载 AIOS 的文件，再将重复项移出加载范围，以免修改了被忽略的虚拟主机。新增的 `dsh.conf` 使用独立域名。

## 后续制作镜像

可以在本地 Mac（包括 Apple Silicon）上生成完整交付目录，上传后让服务器离线加载镜像。也可以继续在 Linux 构建机执行。构建入口为 `scripts/docker/build.sh`，输出固定为目标服务器需要的 **`linux/amd64`**，不随本机 CPU 架构改变。

### 1. 准备 Linux x64 运行包

先完成 DSH 与 Gooci 插件的构建，然后生成运行包。以下命令使用当前开发工作区；DSH 源码未变化且已经构建过时，可以跳过第一步的 `pnpm run build`。

```sh
cd /Users/duwei/aiProject/gooci-dsh/deepseek-harness
pnpm run build

cd /Users/duwei/aiProject/gooci-dsh/gooci-dsh-plugins
npm run build
npm run package:portable -- --arch x64
```

已有本次需要发布的 `gooci-dsh-linux-x64.tar.gz` 与同名 `.sha256` 时，可以直接复用。打包需要项目约定的 Node 24.21.0 和已安装的构建依赖。

### 2. 在本机构建并导出 Docker 镜像

Mac 上先启动 Docker Desktop，等待引擎就绪。可以用下面的命令检查本地引擎：

```sh
docker --context desktop-linux info
```

然后在插件仓库执行（版本标签按实际版本修改，建议每次发布使用新标签）：

```sh
cd /Users/duwei/aiProject/gooci-dsh/gooci-dsh-plugins

DOCKER_CONTEXT=desktop-linux \
BASE_IMAGE=m.daocloud.io/docker.io/library/debian:bookworm-slim \
APT_MIRROR=http://mirrors.ustc.edu.cn \
bash scripts/docker/build.sh \
  .artifacts/portable/gooci-dsh-linux-x64.tar.gz \
  .artifacts/docker/output-20261018002 \
  gooci-dsh:20261018002
```

三个参数依次为运行包、输出目录和镜像标签。Linux 构建机无需指定 Mac 的 `DOCKER_CONTEXT=desktop-linux`，其余用法相同：

```sh
bash scripts/docker/build.sh /path/gooci-dsh-linux-x64.tar.gz /path/docker-output gooci-dsh:新版本
```

脚本兼容 macOS 自带 Bash 3.2 和 SHA-256 工具，通过 `docker buildx build --platform linux/amd64 --load` 构建并载入本机 Docker，核对镜像架构，再用相同平台运行原生模块检查，通过后才导出。Apple Silicon 使用 Docker Desktop 的 amd64 仿真，速度可能慢于 x86_64；参见 [Docker 官方跨平台构建说明](https://docs.docker.com/build/building/multi-platform/)。构建需要 Docker Buildx，以及能运行 amd64 容器的 Linux Docker 引擎；不必在 Mac 宿主系统安装 Bubblewrap 或 Debian 软件包。

默认基础镜像为 `debian:bookworm-slim`；可通过 `BASE_IMAGE` 指定可访问的镜像源及固定 digest。上例使用 [DaoCloud 提供的镜像前缀](https://github.com/DaoCloud/public-image-mirror)。第一次构建仍需要联网下载基础镜像和 Debian 系统依赖；服务器加载完整交付镜像时不再执行 `apt-get`。构建缓存保留且相关层未变化时，后续构建可复用这些依赖。

`BASE_IMAGE` 只控制 Docker 基础镜像下载；`APT_MIRROR` 控制镜像内部 Debian 软件包下载，二者独立。`APT_MIRROR` 默认 `http://deb.debian.org`，上例按 [中科大 Debian 镜像说明](https://mirrors.ustc.edu.cn/help/debian.html)同时替换 Debian 主仓库和安全更新仓库的域名。值只填 origin，不含路径或末尾斜杠。Bookworm slim 初始不含 CA 证书包，因此示例使用 HTTP，并始终保留 Debian 官方签名校验；不会删除安全更新源或启用未认证安装。APT 下载会重试最多 3 次。

如果日志先出现 `502 Bad Gateway`，随后提示安全更新仓库 `is not signed`，应处理索引下载失败或切换 `APT_MIRROR`；不要关闭签名验证。切换源后重新执行构建即可，已有 Linux 运行包不需要重打。

成功后输出目录生成本文开头列出的五个文件，`README.md` 为必需交付文件；构建时需保留仓库中的 `docs/docker-deployment.md`。输出不包含运维脚本、`data/`、`config/`、本地 `.env` 或 `home-gooci/`。使用独立输出目录，将五个文件整体上传。若复用以前的输出目录，请先移除其中旧的 `gooci-dsh-docker.sh` 副本；打包脚本不清理用户预先放入输出目录的其他文件。

Docker Desktop 的 containerd 镜像存储与传统 Docker 可能为同一镜像报告不同 ID。构建脚本从导出包提取配置摘要，并在不同的情况下记录本机构建所得的 manifest/index ID，`image-id.txt` 因此可能有两行。服务器上的新版运维脚本兼容两种 ID 和旧包的单行 ID；旧脚本需单独升级，已升级后不必随每个镜像版本重复上传。

### 3. 上传后更新现有服务器

将输出目录中的五个文件上传到服务器 `/opt/gooci-dsh/incoming-20261018002/`，该目录不需要运维脚本。运维入口固定为 `/opt/gooci-dsh/gooci-dsh-docker.sh`；旧版本没有 `update` 命令时，先将本仓库最新的 `scripts/docker/gooci-dsh-docker.sh` 单独上传并覆盖该文件（在没有运维命令运行时执行）。

然后以 root 执行一条更新命令：

```sh
bash /opt/gooci-dsh/gooci-dsh-docker.sh update /opt/gooci-dsh/incoming-20261018002
```

`update` 会：

- 检查现有配置、端口、交付文件和容器归属，并通过部署目录锁避免运维命令并发执行。
- 将五个镜像/说明文件复制到部署目录内的临时目录，校验 SHA-256、导入镜像并验证 ID、架构和原生运行环境；这些步骤失败时保留旧容器运行状态。
- 停止并删除本部署的旧容器，替换镜像归档、校验文件、ID、标签和 README，然后沿用原配置、端口和数据创建新容器。
- 等待 HTTP 健康检查通过后输出“更新完成”。没有旧容器但原配置仍完整时，也可执行该命令创建新容器。

运维脚本独立升级：`update` 始终保留当前已安装的 `/opt/gooci-dsh/gooci-dsh-docker.sh`，不会用 incoming 中的旧脚本覆盖它；脚本有新版本时单独上传替换。单独更新运维脚本和 README 不需要重打或重传镜像。

需要保留回滚数据时，可以在 `update` 前执行 `bash /opt/gooci-dsh/gooci-dsh-docker.sh backup`；备份不是更新命令的自动步骤。更新保留旧镜像，也不会清空数据。容器切换后的启动或健康检查失败会返回非零并保留现场，执行 `logs 200` 排查；脚本不会在可能已发生数据迁移时自动切回旧镜像。

只加载镜像或执行 `restart` 不会让已有容器切换到新镜像；`update` 已包含重建容器，不需要再手动执行 `docker rm` 或 `init`。

最后检查服务状态和目标服务器上的沙箱能力：

```sh
bash /opt/gooci-dsh/gooci-dsh-docker.sh status
bash /opt/gooci-dsh/gooci-dsh-docker.sh doctor
```

本地原生检查通过不代表 CentOS 宿主内核的沙箱能力通过。发布前还应验证登录、模型配置、模型流式响应和重启持久化，不能只以构建成功为依据。
