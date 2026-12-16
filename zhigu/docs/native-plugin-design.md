# DSH 原生插件扩展与单进程隔离

研究对象：相邻 deepseek-harness，版本 0.2.1-alpha.2，提交 d743267388。公开入口始终是 `dsh web`；本工程不修改上游源码或构建产物。以下机制通过真实 CLI、HTTP、WebSocket 和浏览器验证，升级上游后需要重新验证。

## 原生扩展点

| 机制 | 上游位置 | 插件用途 |
| --- | --- | --- |
| Profile、bundle 与有序 Cordis patch | `apps/cli/src/profile-boot.ts`、`packages/boot/app-boot` | base → web-app → gooci-app-bundle；正式 `dsh plugin add` 安装 |
| `boot`、`loadProfileDirectory` 和独立 Cordis 根上下文 | `packages/boot/app-boot` | 在公开 DSH 进程中装配每个用户的原生服务 |
| WebServer provider、路由和升级握手注册 | `packages/host/webserver` | 公开认证入口与每用户的无监听器虚拟 WebServer |
| 原生 Connection / Gateway | `packages/client/connection`、`packages/api/gateway` | 独立 RPC、operator、事件订阅，不共享用户连接状态 |
| WorkspaceRegistry、DirectoryPicker | `packages/workspace/workspace`、`packages/host/directory-picker` | 限制个人目录，复用原生工作区操作和目录浏览界面 |
| FileSystem、SubprocessRuntime providers | `packages/fs/fs-sandbox`、`packages/subprocess/subprocess-local` | 文件命名空间限制，以及本地工具执行沙箱 |
| Settings provider、ConfigEditor | `packages/settings/settings`、`packages/boot/app-boot` | 保留原生模型设置和偏好，拒绝运行时插件注入 |
| JSONL、storage backend、attachment-local | `packages/session/session-persistence-jsonl`、`packages/storage`、`packages/attachment/attachment-local` | 复用已有个人会话、SQLite 与附件 |
| `dsh.client` 和客户端插槽 | `packages/client/modules`、`packages/client/ui-sidebar` | 原生界面增加账号操作；用户模型页只读 |

服务通过原生 patch 禁用旧 provider，再插入外部 provider。没有替换实例私有方法，也没有在不同请求之间切换进程级 cwd、DSH_HOME 或全局 Context。个人服务使用与部署端相同的模块解析基准，配置持久化仍写入个人 profile。

## 请求与生命周期

```text
浏览器
  → dsh web 的唯一公开监听器
  → gooci-auth：登录身份、Host/Origin、有效期、撤销检查
  → gooci-multi-tenant：由服务端身份取得 tenantId 和 userId
  → 用户的虚拟 WebServer（没有监听端口）
  → 用户的原生 Connection / Gateway / Session / Workspace / Agent
```

默认 `runtimeMode: single`，不为账号启动个人 DSH 子进程或 Worker。首次访问为账号建立独立 Cordis 根上下文；相同用户的并发初始化合并为一个 Promise，后续访问和重新登录复用它。管理员也使用个人上下文，模型请求由该上下文中的原生 LlmRuntime 执行。退出撤销登录并断开连接，不销毁上下文和后台任务；主进程退出统一关闭通道、刷写持久化并释放服务。

Node/V8、模块代码和公开端口共享；服务实例、内存状态、事件总线和数据路径按用户分开。当前上下文没有空闲回收，`maxUserContexts` 默认 128（包含管理员），达到上限明确拒绝创建；该值不是并发能力保证。Shell、终端等工具执行仍可产生子进程，区别于每账号常驻一个 DSH。

认证后的请求直接分派到个人原生路由，保留 `/plugins/??module1,module2&rev=...`、二进制与流式传输语义。浏览器 token 被移除，Cookie 替换为服务端私有的原生 transport Cookie。WebSocket 和活动 HTTP 响应按登录会话跟踪，退出、禁用、密码重置或到期关闭对应连接；冷初始化后再次验证登录，避免已撤销请求继续进入。

公开主上下文仍由原生 web profile 装配，但其业务 handler 由认证 WebServer 接管，不执行共享的会话和工作区接口。个人虚拟 WebServer 的初始化不调用 listen，运行期禁用自动打开浏览器、端口输出、HMR 和运行时插件管理。

浏览器安装元数据 `/manifest.webmanifest` 的 GET/HEAD 请求在 Host/Origin 检查后由主上下文的原生静态 fallback 返回，无需登录，也不初始化个人运行上下文。公开路径精确匹配；应用 HTML、插件代码、业务 API 和 WebSocket 继续要求登录，清单相关的其他路径不因此公开。

Gooci 品牌静态资源同样支持公开的 GET/HEAD。`/favicon.ico` 和 `/assets/favicon-gooci.svg` 返回黑底白色 G 的标签页图标，登录页、账号管理页和原生页面显式引用同一组图标；原生页面既有的 `/favicon.svg` 和 `/favicon-dark.svg` 也映射到同一份 Gooci SVG。不需要登录 Cookie，也不进入个人运行上下文。

## 数据与模型

`tenantId` 确定组织和资源授权范围，`(tenantId,userId)` 是个人服务与数据隔离键。租户成员之间不自动共享原生会话、工作区或文件。旧的 `<DSH_HOME>/gooci/users/<userId>/dsh`、`workspaces` 和 `tmp` 原地复用，账号 ID、JSONL、附件、工作区记录及管理员模型文件保留。即使不同账号使用相同 sessionId，也分别进入自己的 SessionStore、JSONL 和附件 provider。

账号、组织、成员、登录和 RBAC 使用版本 5 的异步 GoociStore，SQLite 是当前适配器，可另写 PostgreSQL provider。原生工作区与投影使用每用户的 storage-domain / SQLite，仍保留上游 backend 扩展点；原生会话日志继续采用 JSONL，不另写会话 CRUD 或序列化格式。

模型服务商、API Key 和新会话默认模型沿用管理员已有个人配置。普通用户禁用直接模型 adapter 和 credentials-local，挂载受限的原生模型 adapter；它通过有界进程内流通道调用管理员 `model-host`。协议只提供 catalog、resolve、stream，不提供密钥读取、写入或任意 URL 请求。每次调用检查账号状态，禁用后取消活动推理；逐条确认提供背压，请求拥有独立取消信号。目录与默认模型更新通过原生请求 admission 同步。

共享推理不建立管理员会话。图片由调用用户的附件 provider 读取，通过 `AsyncLocalStorage` 请求范围提供给管理员原生 adapter；不能回退到管理员附件。同一进程中的并发请求也拥有独立临时变体缓存，结束后删除。管理员自身的持久附件仍由原生 LocalAttachmentStore 保存。普通用户旧密钥文件保留但不再用于模型调用。

## 文件与配置边界

个人 FileSystem 继承原生 SandboxedFileSystem，保留原生文件审批和版本检查，同时限制目标及符号链接的真实路径属于个人工作目录。命名空间外的路径视为不存在；跨范围符号链接拒绝访问。该 provider 同时服务原生文件面板、文件下载、工作区指令和文件工具。目录选择、工作区创建与 session/created 再检查 cwd。

macOS 本地工具通过独立 sandbox-exec 策略运行：运行依赖可读，个人执行目录可用，其他账号、身份库和主环境配置不可读，个人 DSH 配置和上游源码不可写。工具环境不继承主进程秘密，显式环境也过滤凭证字段。Linux 使用 `linux-tool-sandbox.mjs`：通过固定的 `/usr/bin/bwrap` 建立空根目录和独立命名空间，只读映射系统及运行依赖，读写映射个人 workspace/tmp。用户 DSH_HOME、其他账号、主身份库和宿主 socket 均不挂载；宿主进程不出现在新的 /proc 中。工具没有宿主网络或外网访问，禁止再建 user namespace 并丢弃 capabilities。普通命令创建新终端会话；PTY 已由原生 provider 单独分配，保留该独立控制终端以支持窗口调整和前台信号。取消时 PID namespace 与 die-with-parent 覆盖另起 session 的子孙进程。

引导程序逐层检查目录、只读打开并核对 manifest、校验依赖链接。持久数据目录拒绝符号链接或多重硬链接文件，避免旧目录将 SQLite、附件或日志指向其他账号。租户账号的个人配置只接受支持的纯数据设置，禁止可执行表达式和自定义插件组合；在线修改与重启采用相同允许列表。平台超级管理员保留自己的原生插件组合与安装依赖，启动时仍校验基础 bundle 和 Gooci 必需依赖。普通用户的在线设置变更由认证层拒绝；租户管理员可维护个人通用偏好，模型及其他支持的设置由平台管理员维护；租户运行组件由部署端维护，平台管理员可管理其个人运行环境的组件。

单进程内的服务不是操作系统安全边界，部署的 Node 插件必须可信。租户管理员与普通成员的上下文禁用插件管理和 Cordis 动态加载服务；平台超级管理员的上下文启用原生创造模式、Cordis 检查和 Host/Client runner、插件管理及对应界面，仍保留 DSH 的原生审批。超级管理员的安装与启停记录保存在其自己的 profile，HMR 继续关闭，包和组合变更返回 `restart-required`，重启 DSH 后恢复。平台 profile 使用原生 `createRuntimeResolution` 生成的包目录提供私有查找链接，不替换共享进程的全局解析器，也不向租户上下文加载这些扩展。远端打开本机应用继续遵循原有策略。Linux 本地工具拥有单独的 network/IPC 命名空间，但共享 DSH 服务本身没有容器边界，且没有实现 CPU、内存或磁盘配额；不应将不可信服务端代码装入共享进程。沙箱启动器使用最小环境，用户环境只在进入 Linux 沙箱后设置，避免 LD_PRELOAD 等影响启动器。启动时运行 /bin/true 验证内核能力；失败保存阻断状态，本地命令与 PTY 均明确拒绝，绝不降级为直接执行。部署要求和实测范围见 [Linux 部署](linux-deployment.md)。

初始化失败不向浏览器返回内部堆栈；私有诊断写入 `<DSH_HOME>/gooci/logs/single-startup-*.log`，权限 0600，终端只输出位置。遇到不兼容的个人配置会保留文件并拒绝该上下文初始化。

## 管理与界面

没有管理员时，认证插件从 GOOCI_ADMIN_PASSWORD 初始化唯一超级管理员；缺失密码拒绝公开监听。初始化密码不进入 Cordis 配置。没有公开注册；人员操作统一在「配置中心 → 租户管理 → 管理 → 租户成员」。租户管理员管理本租户成员和角色，平台管理员额外维护全局账号状态、密码及已有账号入租户；服务端分别校验权限并保护平台账号与最后一位有效租户管理员。「配置中心」入口及面板仅对平台管理员和租户管理员注册，顶部有业务方案、租户管理、资源管理三个按权限显示的页签；普通用户通过原生会话预设选择器使用获准方案，所有用户通过侧栏账号菜单修改自己的密码。全局账号与租户成员关系继续分开存储；成员摘要分别提供局部状态、全局状态及平台账号保护标记，不返回密码或凭证。管理员不因此获得其他人的会话或工作文件。

登录和账号管理页沿用 DSH 字体、色板、圆角及深浅主题；公开登录页使用独立的 ARIA combobox/listbox，复用 DSH 菜单尺寸、色板和圆角，避免系统下拉样式。菜单悬浮定位，不改变表单高度；平台登录以同高只读范围字段替代租户选择，切换后输入框和按钮保持原位。支持方向键、Home/End、输入首字母定位、Enter 选择、Esc/Tab/外部点击关闭及窄屏边界定位；租户管理员和普通用户必须选择租户，平台管理员使用独立入口。登录名在租户下唯一，跨租户同名账号仍以不同 UUID 隔离；只有明确指定来源租户后才可将已有全局账号加入其他租户。登录后继续使用上游会话、工作区和附件组件。普通用户通过优先级插槽替换整个设置外壳为账号菜单，不挂载设置弹窗，原生设置快捷键因此不会显示页面；平台管理员与租户管理员保留设置入口。原生模型表单仅平台管理员可编辑，成员仍可在会话中选择共享模型。不另建聊天 Web 应用。

## 验证与回退

`single-process.test.mjs` 先在旧 process 模式中产生真实原生数据，再以默认 single 模式重启：验证原登录身份、工作区、历史和附件，以及管理员凭证保持；两个账号使用相同 sessionId 并发发送多轮文字和图片，检查模型输入、原生事件订阅和列表无交叉；检查文件 URL、符号链接、附件与上传越权、退出重登和进程树。默认智能体的工作区指令也覆盖并发隔离。其他测试覆盖原生浏览器、共享模型配置变更与取消、账号撤销、存储接口以及实际工具进程限制，均使用临时数据和本地模型端点。

切换前停止旧 DSH 并备份完整 DSH_HOME，再用原命令启动即可；不要同时运行两个模式写同一数据目录。旧 `process` 模式保留个人数据兼容验证，仍要求 macOS 沙箱，拒绝 RBAC 管理变更和新租户运行。正式资源交付使用 `single`，升级后的 v5 身份库不能直接交给 v4 或更旧代码。

租户资源、角色、业务方案版本及运行时授权的实现见 [多租户 RBAC](tenant-rbac.md)。业务运行上下文按租户成员隔离；旧个人目录通过迁移后的成员标记原地复用。

`creator-mode.test.mjs` 覆盖超级管理员的原生创造模式切换、Cordis 工具实际调用、插件管理保存和重启恢复，以及租户管理员和普通成员的目录过滤、直接请求与模式切换拒绝。
