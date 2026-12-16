# Gooci DSH 原生插件工程

安装到 DSH 的 **web profile**，从 **`dsh web`** 启动。访客先登录，登录后进入 DSH 原有界面，继续使用原生会话、工作区、文件面板和实时连接。没有独立产品 Web 服务或 `npm start` 入口；不修改 `deepseek-harness` 的源码或构建产物。

当前对应相邻上游 `0.2.1-alpha.2`，提交 `d743267388`。插件扩展点及关键取舍见 [原生扩展研究](docs/native-plugin-design.md)。

## 插件组织

```text
gooci-dsh-plugins/
├── packages/
│   ├── gooci-dsh-auth-plugin/             # 登录、会话、DSH WebServer 认证扩展
│   ├── gooci-dsh-access-control-plugin/  # 租户 RBAC、资源方案版本和执行权限
│   ├── gooci-dsh-multi-tenant-plugin/     # 组织归属、单进程中的用户服务与数据隔离
│   ├── gooci-dsh-apps-plugin/            # 原生应用入口、服务端权限目录和通用 UI 注册
│   ├── gooci-dsh-dashboard-plugin/        # MCP 数据源、AI 分析工具、版本化大屏与播放器
│   ├── gooci-dsh-ui-plugin/               # 品牌标识、登录页、原生侧栏账号操作
│   ├── gooci-dsh-storage-sqlite-plugin/   # 账号与组织的 SQLite 适配器
│   ├── gooci-dsh-app-bundle/              # dsh.bundle + cordis.patch.yml 装配
│   └── order-tools/                      # 早期 SDK 验证示例，与本组合独立
├── libs/gooci-dsh-analytics-core/         # 数据源/查询/大屏契约与 SQL 校验
├── libs/gooci-dsh-storage/                # 数据库无关的 GoociStore 接口
├── scripts/                              # 调用正式 dsh plugin 命令安装
├── tests/                                # 真实 dsh web 集成测试与存储契约
└── verification/                         # 早期 SDK 与模拟模型验证
```

认证与多租户分为两个插件：认证负责“谁在访问”，多租户负责组织成员关系及个人运行环境。界面和数据库也分别实现为插件，组合包只负责声明装配关系。后续业务插件继续放在 `packages/<name>/`；可复用的非插件契约放在 `libs/`。

**租户是资源与业务运行的授权边界。** 平台管理员创建租户、登记预设/MCP/工具，并授予租户资源上限；租户管理员管理本租户成员与业务角色，发布不可变的业务方案版本并分配给角色。普通用户只能使用角色获准的方案，执行时同时检查租户授权和当前会话的资源清单。详见 [多租户 RBAC 与交付操作](docs/tenant-rbac.md)。

默认一个 DSH 进程、一个公开监听端口，运行实例按 `(tenantId,userId)` 隔离；同租户用户的原生会话、工作区、附件和文件分别保存。旧个人数据原地保留，企业租户的新成员进入租户下的个人目录。模型服务商、API Key 和部署默认模型仍由平台管理员维护。MCP 使用租户独立的加密凭证，授权撤销、资源停用和凭证轮换会影响后续执行。

## 数据分析与大屏（第一期）

完成数据源配置与授权后，用户可在新对话中选择 AI 大屏方案，直接生成、预览并继续修改大屏。侧栏「应用 → AI 大屏」保留数据源配置与产物管理工作台；应用入口和内部页签由服务端按当前租户、角色及方案能力计算，无可用应用时隐藏入口。只读用户默认进入产物中心，创作者默认进入 AI 分析生成，管理员可在没有分析方案时进入数据源中心完成首次配置。当前支持 MCP 数据源，使用现有账号、租户、角色、业务方案及加密 MCP 凭证；无需新增模型服务或 Web 服务。数据库直连与 Excel 只预留连接器契约，未开放为可选来源。

1. 在「配置中心」登记 MCP。租户管理员使用已授权连接；超级管理员选用平台 MCP 时，应用在数据源验证成功后同时授予当前租户所需连接与工具。
2. 进入「应用 → AI 大屏 → 数据源中心」，选择 MCP。低代码 MCP 自动映射实体搜索、物理字段、SQL 和鉴权上下文，自动锁定 SQL 当前数据库，避免跨库同名字段混入。通用 MCP 可手动配置映射、方言及访问范围。
3. 选择只读策略并验证。上游声明 `readOnly: false` 时，不能保存为“上游只读”；可以在上游开启只读，或明确选择“仅本应用网关强制只读”。后者不改变上游账号权限，也不约束其他插件的 MCP 使用。租户隔离仍须通过上游请求头、凭证或账号落实；页面显示验证到的上游租户。
4. 点击数据源的“创建分析方案”，新建方案或绑定已有租户方案。绑定会发布新版本，保留业务指令，自动配置受控工具与数据源。仅将普通方案命名为“AI 大屏”不能启用分析能力；原版本和已有会话不会被改写。
5. 选择角色和分析方案版本，授予“创作者能力”或“只读观看能力”。缺少选择时页面解释保存按钮禁用的原因。超级管理员可直接试用已绑定方案；租户管理员仍需角色能力。新方案版本需重新授权。
6. 新建对话，在输入框上方选择已授权的 AI 大屏方案，直接描述需求。AI 自动读取方案数据源，探索真实物理字段、确认口径、验证 SQL，并保存数据集和大屏草稿；多个数据源存在歧义时在对话中确认。“AI 分析生成”表单保留为预先指定数据源的快捷方式。
7. 生成、读取或修改结果直接显示为对话大屏卡片。点击“预览与操作”即可在当前对话预览、筛选、刷新、管理版本和按权限发布、分享；“继续修改”将要求发送到当前会话。也可直接说“查找库存大屏”或描述修改要求，无需跳转应用。产物中心仍保存全部授权产物，关闭聊天不影响已保存的大屏。

对话卡片使用工具执行结果的持久化展示元数据，刷新或重开会话后可恢复；操作与预览重新校验当前身份，不把模型回复中的链接当作授权。`artifact_read` 不传 `artifactId` 时按可选名称搜索当前方案的可编辑大屏，不跨租户、方案或产物权限。`analytics-chat-ui.test.mjs` 覆盖嵌入页直接选方案生成、卡片预览、同会话修改、方案隔离搜索与会话重放。

第三方嵌入需同时将分析方案加入接入应用允许列表，并授予当前成员相应角色能力。嵌入产物预览复用业务账号的无 Cookie 会话加载播放器与查询，支持筛选、刷新和全屏；不会跳到使用独立 DSH 登录态的新标签页。`analytics-embed-ui.test.mjs` 覆盖跨站无 Cookie 预览、已有管理员 Cookie 时的身份隔离，以及撤权后清除已展示数据。

分析方案只向模型提供当前角色可用的分析与提问工具，不暴露原始 MCP、文件、shell 或子代理工具。普通方案隐藏无绑定的分析工具。通用管理页面“发布新版本”保留已有分析绑定，并拒绝移除必需依赖。旧数据源可通过“配置新版本”重新验证低代码适配，再绑定方案的新版本。

已提供指标、折线、面积、柱图、饼图、排行、表格和文本组件，支持参数筛选、点击联动、分页、深浅主题、网格布局、发布/下架/回滚/复制/归档。基本属性直接编辑，复杂配置可用 JSON 或继续 AI 对话调整。分享列表第一期使用角色/成员 ID；接收者须已有相同方案和观看、绑定查询能力。

大屏还支持 `presentation.mode: industrial` 工业科技模板，以及 `presentation.mode: code` 自由 HTML/CSS/JS 页面。模板提供蓝色发光切角面板、立体 SVG、仪表、状态卡、进度条、排名和中文明细表；自由页面可用原生 SVG/Canvas 自行设计。两种模式均按设计画布等比缩放，在 AIOS 嵌入卡片和全屏中复用当前身份取数。原有不含 `presentation` 的版本继续使用基础播放器。详见 [大屏视觉呈现与验证](docs/dashboard-presentation.md)。

应用中心复用 DSH 原生导航、按钮、页签、菜单和主题色板；权限在打开应用、窗口重新获得焦点及页面可见时每 5 秒刷新，撤权后移除入口和受限页面。新业务插件通过服务端登记应用与权限、客户端登记页面接入，见 [应用插件接入](docs/applications.md)。

数据源是 AI 大屏内部的 MCP 查询配置，只在「数据源中心」管理；通用资源与租户资源授权仍只包含预设、MCP 和工具。同一个 MCP 可以被多个插件复用，停用大屏的数据源不会停用 MCP，撤销 MCP 授权则会阻止依赖它的查询。

部署使用默认 `single` 模式。已有安装按原方式重新执行 `npm run install:local -- <原 DSH_HOME>` 并重启该 DSH 实例；SQLite 自动迁移至 v10（包含 v9 数据源迁移），将已有数据源收回插件内部并保留方案、版本及产物引用，旧方案不会自动获得新分析能力。实施边界、接口、测试与实际 MCP 接入说明见 [设计方案第 16 节](docs/ai-dashboard-plugin-design.md#16-第一期实现与接入说明2026-10-15)。

## 品牌界面

`gooci-dsh-ui-plugin/assets/logo-gooci.png` 是统一品牌资源，覆盖登录页、用户管理页、原生侧栏和新对话输入框上方的标识。通过 DSH 的 `sidebar.brand.mark`、`sidebar.brand.name` 和 `conversation.hero.brand.mark` 插槽注册，组合配置禁用 `ui-brand-official`，无需修改或重新构建 DSH。横向字标按原比例显示，侧栏图标从同一图片显示首字母 G；使用透明通道与 DSH 文本颜色适配明暗主题，原图保持不变。替换同尺寸图片后重启 DSH 并刷新页面即可。

登录页、账号管理页和主界面的标签页共用黑底白色 G 图标，优先使用 `favicon-gooci.svg`，同时提供标准 `/favicon.ico` 兼容浏览器的自动请求。图标无需登录即可读取。

“预览版说明”由界面插件统一跳过：通过 `settings.onboarding` 插槽覆盖 `welcome-notice`，不渲染弹窗或遮罩，并继续后续初始化。此策略适用于管理员、租户成员、直接访问及 iframe，刷新、重启或重新创建 DSH_HOME 均无需确认。无需在 home 中预设 `welcomeNoticeVersion`；该字段只确认某个上游文案版本，且远程访问可能只在浏览器内存中记录，不能作为永久屏蔽方案。模型设置和密钥配置仍按原有权限工作。

“配置中心”位于侧栏“新会话”下方、“应用”上方，“设置”仍位于底部；两者仅平台管理员、租户管理员可见。普通用户只保留账号菜单，通过会话中的预设选择器使用已授权方案。普通用户不挂载设置弹窗，设置快捷键也不会打开它，服务端同时拒绝设置修改接口。配置中心内通过顶部页签切换业务方案、租户管理和资源管理；页签按当前身份权限显示。人员操作统一在租户明细的“租户成员”，不再提供顶部“用户管理”页签。账号菜单提供“修改我的密码”和“退出登录”，展开与收起侧栏均可使用。

登录页默认使用“租户账号”：租户管理员、普通用户必须先选租户，再输入该租户的账号和密码；“超级管理员”入口不需要选择租户，在相同位置显示只读的“平台管理”登录范围。两种方式的表单尺寸、账号/密码输入框和登录按钮位置保持一致；租户选择使用 DSH 色板、圆角和选中标记的菜单，支持键盘、Esc、外部点击及深浅主题。账号名在同一租户内唯一（不区分大小写），不同租户可独立创建同名账号。底层全局账号仍以 UUID 标识；平台管理员“添加已有账号”时需指定来源租户，显式关联的多个租户共享该账号及密码，独立创建的同名账号互不影响。

租户卡片的“管理”进入明细，默认进入“租户方案”，通过“租户方案、业务角色、租户成员、MCP 连接、审计记录”页签切换；搜索只筛选当前明细页签。当前工作租户也可直接进入，加载失败可重试，无需刷新整个页面。

租户交付按“新增租户 → 租户方案 → 业务角色 → 租户成员”进行。“授予方案”可同时补齐依赖资源，已有其他租户的方案（如系统租户中的业务模板）可明确以副本交付，原方案不变。资源授权支持类型分组、搜索、全选、分组全选，以及按业务方案勾选依赖；MCP 凭证仍由目标租户单独配置。

## 安装与启动

Linux 也可使用自带 Node 的完整部署包，将依赖准备与构建放在发布端，目标服务器只解压和启动。构建、离线初始化、AppArmor 和升级要求见 [可搬运部署包](docs/portable-deployment.md)。

服务器固定目录 `/gooci-dsh` 的部署和运维入口是 [`scripts/server/gooci-dsh.sh`](scripts/server/gooci-dsh.sh)，包括系统检查、初始化、更新、启停、日志、备份及回滚。使用方法和 CentOS 7.9 兼容性限制见 [服务器部署与运维](docs/server-operations.md)；当前 Node 24 部署包不能直接运行在标准 CentOS 7 上。

需要尝试 Docker 时，使用 [Docker 离线部署说明](docs/docker-deployment.md) 和 `scripts/docker/` 中的镜像构建、启动、检测及运维脚本。Docker 交付包上传和部署在服务器 `/opt/gooci-dsh`，配置、数据及备份也保存在该目录下。镜像提供用户态运行库，目标机的内核与本地命令隔离仍需检测。

要求 Node.js 24.14+、pnpm，以及已经构建好的相邻 `deepseek-harness`。当前已验证 macOS，以及 Debian 12 ARM64 上的 Linux 原生命令/PTY 执行。macOS 使用 sandbox-exec；Linux 使用 Bubblewrap 和用户命名空间。Linux 必须以普通服务账号运行，安装 bubblewrap 0.8+，并允许创建所需命名空间。详见 [Linux 部署与验证](docs/linux-deployment.md)。

```sh
cd /Users/duwei/aiProject/gooci-dsh/gooci-dsh-plugins
pnpm install --offline
npm run install:local
```

安装脚本只调用正式 DSH CLI 初始化 `web` profile，并执行 `dsh plugin --profile web add <本地组合包>`。默认独立开发数据目录为相邻 `home-gooci`，不会修改原有 `home`。也可传入明确的数据目录：`npm run install:local -- /absolute/path/to/dsh-home`。

启动仍然使用 DSH：

```sh
export DSH_HOME=/Users/duwei/aiProject/gooci-dsh/home-gooci
# 首次启动必填：至少 12 个字符，最多 128 字节
export GOOCI_ADMIN_PASSWORD='替换为你的初始管理员密码'
node /Users/duwei/aiProject/gooci-dsh/deepseek-harness/apps/cli/lib/bin.js web --host 127.0.0.1 --port 3081 --no-open
```

上面的 `node .../bin.js` 就是该检出版本的 `dsh` CLI；如果它已经加入 PATH，等价于 `dsh web --host 127.0.0.1 --port 3081 --no-open`。安装一次后直接执行这条 DSH 命令即可。

也可以把启动变量放在本插件工程的 `.env.local`：复制 `.env.local.example`，填写 `GOOCI_ADMIN_PASSWORD` 后执行：

```sh
cd /Users/duwei/aiProject/gooci-dsh/gooci-dsh-plugins
node --env-file=.env.local /Users/duwei/aiProject/gooci-dsh/deepseek-harness/apps/cli/lib/bin.js web --host 127.0.0.1 --port 3081 --no-open
```

Node 会在 DSH 启动前将文件内容加载为环境变量，已有进程环境变量优先。DSH 自己自动读取的 `.env` 禁止声明 `DSH_HOME` 等启动变量；因此将管理员密码和 `DSH_HOME` 放在同一个文件时，使用上述 `.env.local` 方式。`.env` 和 `.env.*` 已加入 Git 忽略，示例模板除外。

浏览器打开 <http://127.0.0.1:3081>，切换到“超级管理员”，使用 `admin` 和初始化密码登录。首次启动在没有超级管理员时要求 `GOOCI_ADMIN_PASSWORD`；如果缺失，DSH 拒绝启动，不会创建默认密码。可通过 `GOOCI_ADMIN_USERNAME` 指定其他初始化账号名称。初始化仅执行一次；已有管理员后不会根据环境变量覆盖其密码，也无须继续提供该变量。

管理员登录后，进入“配置中心 → 租户管理 → 管理 → 租户成员”。租户管理员可创建成员、分配角色及启停本租户成员；平台管理员额外可添加已有账号、重置密码和启停全局账号。列表分别显示成员状态和全局账号状态；全局操作明确提示影响所有租户，启用全局账号不会恢复已停用的租户成员关系。所有用户从侧栏账号菜单修改自己的密码，成功后重新登录。底层仍保留全局账号和各租户成员关系，创建成员不会另建个人租户。面板切换保留当前会话和输入草稿。登录页不开放注册，`/auth/register` 始终拒绝访问；平台管理员受保护，不能通过成员列表停用或重置密码，旧普通用户不会自动提升权限。

账号 3–64 位，支持英文字母、数字及 `_.@-`，统一转小写；密码至少 12 字符且不超过 128 字节。超级管理员通过原生「设置 → 模型」维护服务商、API Key、模型目录和默认模型。普通用户隐藏设置功能，无需填写密钥，也不能修改配置；仍可在自己的会话中切换共享的可用模型。

共享配置沿用超级管理员已有的 `<DSH_HOME>/gooci/users/<adminUserId>/dsh/.credentials.yaml` 和 `profiles/web/cordis.patch.yml`，无需重新输入已有密钥。管理员修改密钥或服务地址后，下一次调用使用新配置；目录及新会话默认模型自动同步，已有会话保留自己的模型选择。普通用户以前的 `.credentials.yaml` 保留，但不再读取或用于模型调用。升级后重启主 `dsh web` 进程即可启用此模式，不需要删除运行数据。

超级管理员可通过局域网 HTTP 直接进入原生「设置 → 模型」配置提供商、API 地址和密钥。Gooci 界面插件根据服务端 `goociUser` 身份，在页面启动前通过 DSH 的 `__DSH_TRANSPORT__.ownsHost` 扩展点启用服务器设置表单；无需修改 DSH 源库或浏览器地址。本适配只作用于非嵌入的超级管理员页面，租户管理员、普通成员和 AIOS 内嵌页面不注入该能力；设置和凭据写入仍由后端逐次校验权限。

配置入口是 profile 的 `cordis.patch.yml`，或原生 `dsh --patch <文件>`：

| 入口 | 默认值 | 含义 |
| --- | --- | --- |
| 原生 `--host` / `--port` / TLS 参数 | `127.0.0.1:3080` | DSH 的公开监听地址 |
| `GOOCI_PUBLIC_ORIGIN` | 根据 DSH 监听地址生成 | 设为浏览器实际访问的准确 HTTP 或 HTTPS origin，包含端口 |
| `GOOCI_ADMIN_PASSWORD` | 无 | 仅首次初始化必填的管理员密码，不写入 Cordis 配置 |
| `GOOCI_ADMIN_USERNAME` | `admin` | 仅首次初始化的管理员账号 |
| `gooci-auth.config.sessionTtlMs` | 86400000 | 登录有效期 |
| `gooci-multi-tenant.config.runtimeMode` | `single` | 同进程用户上下文；`process` 仅用于旧个人模式兼容，不支持 RBAC 交付 |
| `gooci-multi-tenant.config.maxUserContexts` | 128 | 单进程可保留的用户上下文上限，含管理员；不是任务并发承诺 |
| `gooci-multi-tenant.config.maxRuntimes` | 16 | 仅旧 `process` 模式的个人进程上限 |
| `gooci-multi-tenant.config.runtimeRoot` | DSH_HOME/gooci/users | 个人数据目录 |
| `gooci-storage.config.filename` | DSH_HOME/gooci/gooci.sqlite | 账号数据库 |

域名访问需保留正确的 Host 并设置 `GOOCI_PUBLIC_ORIGIN`；HTTPS origin 自动使用 Secure、HttpOnly、SameSite=Strict Cookie。IP 限流读取直接连接地址，不信任任意 X-Forwarded-For。公开部署还需在代理层配置可信来源与客户端限流。

## 单进程与隔离

默认 `runtimeMode: single`。认证入口根据服务端登录身份取得 userId，将 HTTP 和 WebSocket 交给该用户的虚拟 WebServer。虚拟 WebServer 只保存原生路由，不创建监听器、子进程或用户 Worker。每个账号使用独立 Cordis 根上下文，原生 SessionStore、工作区注册表、SQLite、附件、Gateway 和实时订阅分别实例化；Node/V8、模块代码和公开端口共享。即使两个用户的会话 ID 相同，也分别解析到各自的数据。

首次进入页面创建用户服务对象；后续访问和重新登录复用该租户成员上下文。退出只撤销相关登录并断开连接，后台任务继续。主进程退出时统一释放各上下文并完成持久化。上下文仍消耗内存，当前没有空闲回收；单进程不表示任意数量用户或任务没有资源成本。Shell、终端等工具执行时仍可能产生受限子进程。

已有 `<DSH_HOME>/gooci/users/<userId>/dsh` 和 `workspaces` 原地复用，不迁移、覆盖或重建会话日志、工作区数据库和附件。原生会话仍使用 JSONL，工作区及投影使用各用户 `domains.sqlite`；账号、组织、登录和 RBAC 通过版本 5 的异步 GoociStore 接口读写，可替换 PostgreSQL provider。新模式不修改进程级 DSH_HOME 或 cwd；路径配置通过不可变的用户上下文传递。

文件接口复用原生沙箱文件系统，并额外限制在个人工作目录；GET/HEAD `/api/file`、文件面板及工具均检查路径和符号链接。附件从所属用户的原生附件存储读取，会话引用检查也在该用户上下文内完成。模型推理由管理员服务处理，普通用户使用进程内有界流通道；图片通过请求局部存储传递，不回退读取管理员附件。管理员 API Key 不复制到普通用户文件、环境或浏览器。

本地工具进程精简环境变量，禁止读取其他用户目录、身份数据库和主进程秘密，禁止修改个人 DSH 配置目录。Linux 为每次命令/终端创建独立 mount、PID、IPC、network、UTS 和 cgroup 命名空间，只映射自己的工作目录/临时目录及只读运行依赖；不挂载用户 DSH 配置、宿主 HOME、/run 或 Docker socket。Linux 本地工具默认无外网及宿主回环访问，模型 API 仍由主 DSH 管理员服务正常调用。启动探测不通过时仅拒绝本地工具，登录和模型对话可继续。用户不能通过插件管理、Cordis 工具或个人设置加载任意服务端插件。个人配置只接受已支持的纯数据设置，不执行 `!!js` 或用户自定义插件组合；原文件保留，遇到不兼容配置会拒绝初始化并输出私有诊断文件路径。部署方安装的 Node 插件仍属于可信代码；单进程服务之间不是操作系统安全边界。

切换默认模式需要正常停止旧 DSH 后重启；不要同时运行两种模式访问同一份数据。旧 `process` 模式只保留个人数据兼容，拒绝 RBAC 管理变更和新租户运行；正式交付使用 `single`。更新前应停服备份整个 DSH_HOME，包含租户凭证密钥。

## 清理与批量构建

在插件工程目录执行：

```sh
npm run build          # 按依赖顺序构建并打包全部插件和共享库
npm run clean:cache    # 清理工程内的 Node 编译缓存、构建工具缓存及增量状态
npm run clean:modules  # 删除根目录及各组件的 node_modules
npm run clean          # 清理上述两项以及本工程构建包
npm run rebuild        # 清理 → pnpm install --frozen-lockfile → 批量构建
```

可先使用 `npm run rebuild -- --dry-run` 查看计划。依赖已经缓存时，可执行 `npm run rebuild -- --offline`。

组件从根 package.json 的 workspaces 自动发现，按 dependencies、devDependencies 和 optionalDependencies 排序。有 `build` 任务时先执行该任务，否则执行 `bundle`；当前原生 JavaScript 组件直接检查语法和运行入口，然后生成 `.tgz`。新 TypeScript/JSX 组件需在自己的 package.json 中声明构建任务。

产物位于 `.artifacts/build/`，包含每个组件的包及记录文件清单、版本和 SHA-256 的 `manifest.json`。全部组件成功后才替换上一批构建包；中途失败保留上一批结果。组件包只包含各自 `files` 声明的运行文件。

清理只处理 `gooci-dsh-plugins` 工程内的缓存、依赖和构建包；保留源码、环境配置、SQLite 及 DSH_HOME 数据，不删除相邻 deepseek-harness 的依赖，也不清空共享 npm/pnpm 缓存。验证清理边界与批量构建流程可执行 `npm run test:maintenance`。

这里清理的是磁盘缓存；Node 的内存模块缓存随进程退出释放。已运行的 DSH 在代码更新后需要重启以加载新代码。

## 验证

```sh
npm test
npm run verify
# 在目标 Linux 服务器，以普通服务账号执行
npm run test:linux
```

`single-process.test.mjs` 先用旧进程模式生成数据，再在默认单进程中验证恢复；覆盖相同会话 ID、并发文本与图片、原生事件订阅、默认智能体的工作区指令、直接文件 URL、符号链接、跨用户附件和上传、配置注入、退出重登，并检查没有个人 Node 子进程。`personal-subprocess.test.mjs` 实际执行受限命令，验证跨用户文件和主进程秘密不可读、个人配置不可改。`linux-sandbox.test.mjs` 在同一进程内并发启动两套原生 subprocess provider，覆盖越权读取/写入、符号链接、/proc、动态加载环境注入、私有控制管道、网络隔离、PTY 输入/尺寸/中断和取消后后台进程清理；另在内核拒绝命名空间的环境中验证拒绝执行。`test:linux` 在非 Linux 上直接失败，不把跳过测试算作验证成功。

主测试实际执行 `dsh plugin` 安装及 `dsh web` 启动，覆盖登录门禁、原生 HTML 与组合脚本、工作区/会话/RPC/WebSocket 隔离、同组织不同用户、目录越权、文件沙箱、撤销与禁用账号、重启恢复、SQLite 契约及符号链接防护。浏览器人工验证登录、管理员创建/停用/重置用户、原生侧栏入口和深浅主题。测试还覆盖初始化幂等、缺失管理员密码时拒绝启动、v2 迁移、管理员自我保护和普通用户越权拒绝。

共享模型测试使用本地模拟端点，验证管理员维护、普通用户拒绝写入、真实原生会话流、图片、取消、密钥轮换、端点与默认模型更新及重启恢复。`model-ui.test.mjs` 使用 DSH web 的 Playwright 依赖和本机 Chrome，在独立浏览器中验证原生界面启动、管理员编辑入口与普通用户隐藏设置和管理入口，并保存深浅主题截图到 `.artifacts/ui/`；缺少浏览器或测试依赖时明确跳过。测试使用临时目录，不调用真实模型。`verify` 是保留的早期 SDK、订单工具和模拟模型验证，不能代替原生 Web 的集成测试。备份应停服后包含整个 DSH_HOME；只备份账号 SQLite 不包含原生会话和工作文件。

新增 `rbac.test.mjs`、`rbac-application.test.mjs` 和 `rbac-ui.test.mjs`，覆盖租户授权上限、角色与成员归属、不可变方案、MCP 实际调用与未授权调用拒绝、动态新增工具、凭证轮换、授权撤销、租户切换、重启恢复，以及浏览器中的完整交付流程。

普通登录与第三方嵌入恢复已有会话时，未指定方案的 `session/create` 沿用会话已绑定的方案版本；新会话才使用默认方案。`session-solution-restore.test.mjs` 覆盖切换方案后的重复打开、服务重启恢复、显式版本冲突和授权撤销。

MCP 管理支持 HTTP/RPC 与 SSE，可导入 `mcpServers` JSON。超级管理员在「资源管理」创建平台连接，或在任意租户「MCP 连接」管理租户连接；租户管理员只管理当前租户。保存自动测试并登记工具，请求头加密保存，租户可覆盖平台连接的请求头。方案需显式包含 MCP 和工具，并授权业务角色，才能在对话使用。详见 [租户 RBAC](docs/tenant-rbac.md)。

默认单进程模式保留平台超级管理员的 DSH「创造模式」：可检查 Cordis 能力、使用原生 Host/Client 扩展和插件管理，原生审批继续生效；插件包安装和组件启停需要重启 DSH。租户管理员和普通成员仍只使用已授权的业务方案，不能管理运行组件。平台扩展仅加载到平台管理员自身的运行环境，不自动授权或加载到租户。

## 第三方系统接入

新增 `@gooci/dsh-integration-plugin`，支持 iframe 免密登录、首次登录自动注册、默认角色、应用方案白名单和 MCP 签名用户身份。AIOS 前后端已经接入，配置步骤、接口、生命周期、运行命令与测试见 [第三方接入文档](docs/third-party-integration.md)。本期 SQLite schema 为 v12、存储契约为 v8；接入应用支持手动 Client ID、超管随时查看加密保存的密钥，以及密钥更新和停用。
