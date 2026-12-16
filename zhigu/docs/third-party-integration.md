# 第三方 iframe 接入（第一期）

本实现位于 `@gooci/dsh-integration-plugin`，通过 DSH 官方插件入口安装；不修改 `deepseek-harness`。DSH 管理租户、成员、角色、方案和接入应用，第三方后端负责证明自己的已登录用户。业务工具仅经 MCP 调用；iframe、票据接口和身份接口不承载业务数据查询/操作。

## 1. 本机 AIOS 接入

| 项目 | 配置 |
| --- | --- |
| AIOS 页面 | `http://127.0.0.1:5555/#/dsh` |
| AIOS 后端 | `http://127.0.0.1:28080` |
| DSH | `http://127.0.0.1:3080` |
| DSH 租户名称 | `aios`（内部使用不可变 UUID） |
| AIOS 租户编码 | `ai-demo1` |
| 身份源 | `aios` |
| 默认角色 | DSH `aios` 的普通成员 |
| 交付方案 | 精简助手、通用助手；MCP 验收时另发布含对应 MCP 的方案 |
| MCP | `http://127.0.0.1:28080/mcp`，命名空间 `aios` |

AIOS 的 `superadmin` 是上游登录账号；自动生成的 DSH 成员仍是普通用户，不继承其名称暗示的管理员权限。接入应用的业务权限由方案授权决定；MCP 验收可使用只读工具 `get_current_auth_context`。

接入配置集中维护在 AIOS 后端 `src/main/resources/application-dev.yml` 的 `aios.dsh` 下，包括当前开发凭据；`AIOS_DSH_CLIENT_ID` 和 `AIOS_DSH_CLIENT_SECRET` 环境变量可覆盖默认值。结构模板见 `aios-apix/docs/dsh-integration.example.yml`。前端不保存接入密钥。

启动命令（分别在三个工程目录执行）：

```sh
# gooci-dsh-plugins；.env.local 已有管理员和 DSH_HOME 配置
pnpm install --offline
node scripts/install-local.mjs ../home-gooci
node --env-file=.env.local ../deepseek-harness/apps/cli/lib/bin.js web --port 3080 --no-open

# aios-apix；接入配置位于 application-dev.yml 的 aios.dsh 下
mvn spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.jvmArguments=-Dspring.devtools.restart.enabled=false

# aios-ui；开发环境 /api 由 Vite 代理至 28080
pnpm dev:play --host 127.0.0.1
```

AIOS 的 `dev` 配置通过 classpath 加载，不依赖启动工作目录。其他 profile 需维护自己的 `aios.dsh` 配置。若重启后配置接口返回“当前租户尚未配置 DSH 接入”，先检查后端 profile、租户映射及环境变量覆盖值；此时尚未调用 DSH，不需要重建租户或密钥。

当前接入 schema 为 v12，仅支持当前开发协议和数据结构，不提供历史接入库迁移。初始化开发环境后，在 DSH 重新维护租户、应用与授权。备份应包含完整 DSH_HOME 和 `gooci/credential.key`。

## 2. 管理员接入步骤

1. 在 DSH 以平台超级管理员登录，进入“配置中心 → 租户”，创建租户。
2. 为租户交付业务方案，给普通成员或自定义角色授予这些方案。业务方案按精确工具列表授权。
3. 在该租户“第三方接入”页新增应用：手动填写全局唯一的 `clientId`（1–128 位字母、数字、下划线或连字符，以字母或数字开头；唯一性不区分大小写），以及名称、身份源、外部租户编码、精确父页面 origin、默认角色和允许方案，启用自动注册。默认角色不能选择租户管理员。Client ID 创建后固定。
4. 保存时自动生成 `clientSecret`，将 `clientId/clientSecret` 配置到第三方后端。应用以表格展示，超级管理员可随时点击「查看密钥」，停用的应用也可以查看；「更新密钥」会自动生成新值，旧值立即失效，需要同步修改第三方后端配置。「停用接入」立即阻止该应用认证并撤销嵌入会话；重新启用后使用当前密钥。列表接口不返回密钥，查看操作单独鉴权、禁止缓存并记录审计。数据库同时保存 SHA-256 摘要和 AES-256-GCM 加密记录，使用 `gooci/credential.key`，备份时需同时保留该文件。
5. 第三方前端嵌入 `/embed/{clientId}?parent_origin=...`，按下面的握手协议调用自己的后端。AIOS 已有完整实现。
6. 对需要用户身份的 MCP 勾选“传递已验证的第三方用户身份”；业务 MCP 服务按第 5 节验签并再次检查本系统权限。

应用方案白名单 ∩ 租户已交付方案 ∩ 成员角色方案权限共同决定实际能力。首次注册赋予默认角色；后续登录保留管理员调整的角色。修改应用配置、停用或轮换密钥会撤销该应用现有嵌入会话，用户重新进入后应用新配置。

如果已完成租户和角色授权，iframe 新建会话仍提示“没有此方案的使用权限，或方案依赖已撤销”，还需进入“第三方接入 → 对应应用 → 编辑接入”，检查“允许使用的方案”是否已勾选。空列表表示该应用不能使用任何方案；后续给租户或角色增加方案不会自动扩大应用白名单。保存后刷新 AIOS 的 `/dsh` 页面，重新取得嵌入会话并选择当前可用方案。

AI 大屏也遵循此交集：先在「应用 → AI 大屏 → 数据源中心」配置数据源、创建分析方案并给成员角色授权，再将该方案加入对应接入应用的「允许使用的方案」。用户拥有可用分析方案及创作或观看能力时，DSH 侧栏自动显示「应用」，iframe 中同样显示；只读用户只显示「产物中心」，创作者可见「AI 分析生成」。隐藏账号区不影响此入口，嵌入用户不会因此获得数据源管理权限。已有会话的角色授权变化在页面可见时最多 5 秒刷新；修改接入应用配置后需重新进入 `/dsh`。

平台管理员在数据源中心先选择「管理租户」，再配置该租户的数据源及方案。开启第三方身份的 MCP 在大屏数据网关中同样逐请求签发用户令牌，覆盖连接里的固定 Authorization。此类数据源不复用查询缓存，确保每次访问都经过上游身份校验。只有管理员保存数据源时的连接验证使用已保存请求头，运行查询不会回退到这些凭据，本地登录会返回 `MCP_IDENTITY_REQUIRED`。

逐用户大屏数据源还必须映射 `authContext` 操作（低代码适配自动使用 `get_current_auth_context`），在同一 MCP 连接中先核对身份再查询业务数据。返回的单行 `userId` 必须等于签名令牌中的 `sub`（AIOS 用户 UUID），不能用显示名、DSH 用户 UUID 或 `client_SYSTEM` 代替；上游仍负责校验签名、租户和业务权限。返回其他身份或缺少 `userId` 会得到 `MCP_IDENTITY_MISMATCH`，缺少身份工具则返回 `MCP_IDENTITY_UNVERIFIED`。管理端连接测试成功不代表逐用户鉴权已接通。

若本地账号已有角色方案授权，但原生方案选择器仍没有该方案，检查 MCP 是否开启「传递已验证的第三方用户身份」。该选项要求从第三方免登进入；DSH 账号密码登录没有可信的外部用户身份，依赖初始化会失败，原生选择器会隐藏不可用预设。`/gooci/rbac/solutions` 反映方案授权与资源可用性，`agentPresets/list` 中的 `broken` 还反映实际初始化失败，两者含义不同。MCP 的连接测试使用管理端已配置的请求头，并不验证本地用户的第三方身份。需要支持本地登录时，应另配符合该租户数据范围的 MCP 凭据及连接；不要仅为显示方案而取消逐用户身份校验。

## 3. iframe 登录与生命周期

```mermaid
sequenceDiagram
  participant P as 第三方前端
  participant B as 第三方后端
  participant I as DSH iframe
  participant D as DSH 接入插件
  participant M as 业务 MCP
  P->>I: 打开 embed/clientId（仅公开标识）
  I->>P: dsh:ready + nonce + PKCE challenge
  P->>B: 握手参数 + 本系统登录态
  B->>B: 获取当前用户及租户，检查有效状态
  B->>D: Basic 应用凭据 + 用户声明
  D-->>B: 60 秒一次性票据
  B-->>P: ticket
  P->>I: postMessage ticket + nonce
  I->>D: ticket + PKCE verifier + nonce
  D->>D: 原子验证、查用户/注册、默认角色、消费票据
  D-->>I: 10 分钟嵌入 Bearer 会话
  I->>D: 原生对话 HTTP / WebSocket
  D->>M: MCP + 60 秒受众绑定的签名用户身份
  M->>M: 验签、还原本地用户、校验租户与业务权限
```

- 父子双方同时验证 `event.origin` 和 `event.source`，`postMessage` 使用精确 `targetOrigin`。iframe 的 CSP `frame-ancestors` 由管理员允许的来源生成，禁止通配来源。
- PKCE 使用随机 32 字节 verifier、S256 challenge，另有随机 nonce。票据仅在后端和 `postMessage` 中传递，不进入 URL、localStorage 或 sessionStorage。数据库只保存票据/会话的摘要。
- iframe 会话与普通 DSH Cookie 登录分离，不依赖第三方 Cookie。iframe 内存中的 Bearer 为原生 fetch、插件资源及媒体请求提供认证。WebSocket 使用 15 秒单次连接票据；代理转发前移除票据查询参数。
- 默认会话 10 分钟，提前 60 秒重新向第三方后端申请票据。刷新页面重新握手；父系统登录失效则无法续期。插件配置项 `sessionTtlMs` 可调整（最大 1 小时，建议保持默认）。
- `dsh:authenticated` 表示会话已建立，`dsh:error` 表示握手或续期失败。父页面可以发送 `dsh:logout`，iframe 会退出当前用户在该应用内的所有嵌入会话。
- 第三方退出登录时后端调用撤销接口。AIOS 的 `/api/auth/logout` 已接入：按上游登录 token 摘要撤销相应会话；若 DSH 暂时不可达，AIOS 仍完成退出，残留嵌入会话最长到其 10 分钟有效期结束。停用/过期的 AIOS 用户无法拿到新票据，业务 MCP 每次调用还会检查实时用户和租户状态。
- DSH 成员/租户禁用、应用停用及外部身份禁用均会阻止继续使用。长连接和工具执行仍经过服务端认证/授权检查。

### 用户唯一性

DSH 仍以 `(tenant_id, login_name)`（不区分大小写）约束成员账号唯一。接入绑定另以 `(tenant_id, identity_source, subject)` 保存稳定外部身份。首次登录创建普通用户和成员关系；之后按稳定 subject 复用同一用户。账户更名不会生成新用户，但第一期不会自动修改 DSH 已绑定登录名。

若同一租户已有同名账号而没有匹配的外部绑定，返回 `409 IDENTITY_CONFLICT`，不自动接管本地账号或把另一外部身份合并。需要管理员核对后迁移绑定（第一期无自动合并界面）。不同应用若声明同一身份源和 subject，可以复用同一成员；原生运行目录、工作区和会话仍按应用隔离。对不共享身份域的业务系统使用不同身份源，并为同名账号采用不同租户或明确的账号命名策略。

自动注册的账号 `local_login_enabled=0`，不能通过 DSH 密码登录。`identitySource` 与 `externalTenant` 创建后不可改；更换身份域需新建应用。

登录层处理当前应用的 `dsh:ready`、`dsh:authenticated`、`dsh:error` 消息，三者均携带 `clientId`。登录完成消息还必须携带本次 `embed_nonce`。AIOS 同时等待本次登录完成和下述 UI 配置成功，再解除加载状态。AIOS 菜单路由为 `/dsh`，组件为 `/dsh/index`；前端不拼接业务 hash、不处理业务编辑回调。业务数据和操作统一走 MCP。

### UI 交互契约 v1

通过 `/embed/{clientId}` 进入时，DSH 默认不挂载左下角账号区（头像、用户名、角色、账号菜单和退出按钮），首屏也不会闪现；独立访问 DSH 保留原有账号区。父系统可以按需动态显示。配置只属于当前 iframe 文档，不写入用户偏好或本地存储，不改变身份、角色和服务端权限。隐藏时已打开的账号菜单也一起卸载。

沿用 `postMessage` 作为跨域传输，UI 命名空间为 `dsh:ui:*`，与登录协议独立。所有 UI 消息都有 `version: 1`、`clientId`、`channelId`；`channelId` 是 DSH 为本次文档生成的随机值，刷新后更换，登录续期时保持。继续同时校验精确 `origin` 和 iframe `source`，禁止 `targetOrigin: '*'`。传输原则参见 [MDN postMessage](https://developer.mozilla.org/en-US/docs/Web/API/Window/postMessage)。

| 方向 | 消息 | 附加字段 / 含义 |
| --- | --- | --- |
| DSH → 父页面 | `dsh:ui:ready` | `capabilities: string[]`、`state: { accountVisible: boolean }`；UI 插件已注册操作，可以接收请求 |
| 父页面 → DSH | `dsh:ui:request` | `requestId`、`method`、`params`；只调用已声明能力 |
| DSH → 父页面 | `dsh:ui:response` | 同一 `requestId`；成功为 `ok: true, result: { accountVisible }`，失败为 `ok: false, error: { code, message }` |
| DSH → 父页面 | `dsh:ui:event` | `event: 'state.changed'`、`state: { accountVisible }`；配置实际变化时发送 |

| method | params | 行为 |
| --- | --- | --- |
| `ui.configure` | `{ accountVisible: boolean }` | 控制整个账号区；当前版本必须提供该字段，不接受未知字段 |
| `ui.getState` | `{}` | 读取当前账号区显示配置 |
| `sidebar.toggle` | `{}` | 调用原生 layout 服务切换侧栏折叠状态 |
| `conversation.show` | `{}` | 调用原生 layout 服务返回当前对话；不新建会话、不发送消息 |

回执表示命令已执行、配置状态已更新，React 随后完成渲染。`result`/`state` 当前只包含账号区配置，不表示侧栏几何状态。协议不接受 CSS 选择器、任意脚本、路由、用户凭据或业务操作。后续增加能力需先在 DSH 中实现并公布于 `capabilities`，父页面不能仅凭方法名假定支持。

父页面应在设置 iframe `src` 前监听消息。收到 `dsh:ui:ready` 后发送配置，例如：

```js
// dshOrigin / clientId 来自已有后端接入配置，frame 是当前 iframe。
let channelId
const pending = new Set()
window.addEventListener('message', event => {
  if (event.origin !== dshOrigin || event.source !== frame.contentWindow) return
  const data = event.data
  if (!data || data.version !== 1 || data.clientId !== clientId) return
  if (data.type === 'dsh:ui:ready') {
    if (typeof data.channelId !== 'string' || !/^[A-Za-z0-9_-]{22,128}$/.test(data.channelId)
      || !Array.isArray(data.capabilities) || !data.capabilities.includes('ui.configure')) return
    if (channelId === data.channelId) return
    channelId = data.channelId
    pending.clear()
    const requestId = crypto.randomUUID()
    pending.add(requestId)
    frame.contentWindow.postMessage({
      type: 'dsh:ui:request', version: 1, clientId, channelId, requestId,
      method: 'ui.configure', params: { accountVisible: false },
    }, dshOrigin)
  } else if (data.type === 'dsh:ui:response' && data.channelId === channelId
    && pending.delete(data.requestId)) {
    // 与本次 dsh:authenticated 一起判断是否可解除加载遮罩。
    console.log('UI 配置结果', data.ok, data.result, data.error)
  }
})
```

上例只展示消息结构；完整父端实现见 AIOS 的 `playground/src/views/dsh/ui-client.ts` 和 `index.vue`，包含运行时校验、Promise 回执、10 秒请求超时、45 秒初始化超时，以及卸载/账号切换时清理待处理请求。Vue 容器暴露 `configureUi`、`getUiState`、`toggleSidebar`、`showConversation` 供上层组件调用。AIOS 明确配置 `accountVisible: false`，成功登录和 UI 配置缺一不可。新 AIOS 前端需与支持 v1 的插件一起部署；旧父页面仍可按原登录协议使用新插件，并获得默认隐藏账号区的行为。

`requestId` 使用 1–128 位字母、数字、`_` 或 `-`（推荐 UUID）。DSH 缓存最近 128 个已执行请求的回执，相同请求 ID 和内容重发会复用回执，避免重复折叠；同 ID 不同内容返回 `REQUEST_ID_REUSED`。这不是无限期幂等保证，超时后不要盲目重试切换命令。错误码另包括 `UNSUPPORTED_VERSION`、`NOT_READY`、`INVALID_PARAMS`、`UNKNOWN_METHOD`、`UI_ACTION_FAILED`。不匹配应用、通道或无效请求 ID 的消息直接忽略。刷新后父页面废弃旧通道和待处理请求，重新应用配置；登录续期不重置 UI。退出或登录失败后停止接受 UI 命令。

## 4. HTTP 接口

端点支持 HTTP 和 HTTPS，包括局域网 IP 的 HTTP 部署。父页面仍须在接入应用中登记精确来源（协议、主机、端口），不允许通配符、路径或用户凭据。HTTP 浏览器环境由插件提供 SHA-256 和 UUID 兼容处理，PKCE 保持 S256，随机数仍使用 `crypto.getRandomValues`。第三方只需要实现自身后端桥接，不能从浏览器直调带应用凭据的开放接口。

| 接口 | 认证 | 用途 |
| --- | --- | --- |
| `GET /gooci/integrations?tenantId=UUID` | DSH 超管会话 | 列表，不返回密钥 |
| `POST /gooci/integrations` | DSH 超管会话 | 新建/修改/更新密钥/停用 |
| `POST /gooci/integrations/secret` | DSH 超管会话 | `{ "clientId": "aios-demo1" }`，返回当前密钥；停用时仍可查看 |
| `POST /openapi/v1/embed/tickets` | HTTP Basic `clientId:clientSecret` | 申请一次性登录票据 |
| `POST /openapi/v1/sessions/revoke` | 同上 | 按外部 subject 或上游会话撤销 |
| `POST /openapi/v1/users/status` | 同上 | 禁用/恢复已有外部身份 |
| `GET /.well-known/gooci-jwks.json` | 无 | MCP 签名公钥 |
| `GET /embed/{clientId}?parent_origin=...` | 无；仅握手壳页 | iframe 入口 |
| `POST /embed-api/v1/session/exchange` | PKCE 票据；同源 | 兑换嵌入会话 |
| `GET /embed-api/v1/me` | 嵌入 Bearer | 当前身份 |
| `POST /embed-api/v1/session/logout` | 嵌入 Bearer | 退出该应用下当前用户 |
| `POST /embed-api/v1/ws-ticket` | 嵌入 Bearer | 单次 WebSocket 凭据 |

**管理接口**：新建时必须传 `create: true` 和手动输入的 `clientId`；修改时省略 `create` 或设为 `false`，并传已有 ID。两种操作都传完整的可编辑配置（`tenantId/name/identitySource/externalTenant/origins/defaultRoles/solutions/autoProvision/disabled`）。重复创建返回 `409 CLIENT_ID_EXISTS`，不会覆盖已有应用；修改不存在的 ID 返回 404。`rotateSecret: true` 自动更新密钥，`disabled: true` 停用接入。响应中的 `revision` 是只读字段，保存时不要回传。列表不包含密钥，创建、更新密钥及单独查看接口才返回 `clientSecret`。

**申请票据**：`Authorization: Basic BASE64(clientId:clientSecret)`、`Content-Type: application/json`。

```json
{
  "external_tenant": "ai-demo1",
  "user": {
    "subject": "第三方不可变用户ID",
    "login_name": "superadmin",
    "display_name": "管理员"
  },
  "parent_origin": "http://127.0.0.1:5555",
  "external_session_id": "第三方登录会话的不透明引用或摘要",
  "embed_nonce": "来自iframe的随机nonce",
  "code_challenge": "来自iframe的43字符S256摘要",
  "code_challenge_method": "S256"
}
```

成功返回 `{"ticket":"随机43字符票据","expires_in":60}`。第三方后端必须从自己的登录态取 `subject/login_name/external_tenant`，不得相信浏览器提交的用户、角色或租户。第三方登录名格式为 1–64 位字母、数字或 `_.@-`，支持 AIOS 的 `dw` 等短账号；自动注册的成员禁用本地密码登录，稳定身份仍按 `subject` 绑定。应用一旦创建只绑定一个 DSH 租户和一个外部租户。

**兑换**：`POST /embed-api/v1/session/exchange`，body 为 `ticket/code_verifier/embed_nonce`。响应包含 `access_token/token_type/expires_in/created/user`。会话只留在 iframe；不回传给父页面。消费票据、查用户、创建用户/成员/角色/外部绑定、创建会话在同一 SQLite 事务中完成，支持并发首次登录去重。

**撤销**：`{"subject":"用户ID"}` 或 `{"external_session_id":"会话引用"}`，二选一；仅作用于该应用。成功返回 `{"revoked":true}`。

**外部身份状态**：`{"subject":"用户ID","disabled":true}`；同一租户同一身份源下的应用共享该用户禁用状态。不存在返回 404。需要即时同步上游停用事件时由业务系统调用此接口，第一期不提供通用用户目录同步任务。

错误统一为 `{error,message}`：常见 400 参数错误，401 凭据/票据/会话失效，403 租户/来源/角色拒绝，404 不存在，409 身份冲突，429 频率或容量限制。开放接口每来源 IP 每分钟最多 120 次，每应用最多 1000 张未过期票据；反向代理部署还应在边缘按应用限流，不信任任意 `X-Forwarded-For`。

## 5. MCP 身份协议

勾选身份传递后，DSH 每次向登记的 MCP 来源发送请求时生成 RS256 JWT：

```json
{
  "iss": "https://dsh.example.com",
  "aud": "https://business.example.com/mcp",
  "sub": "第三方用户ID",
  "tenant_id": "ai-demo1",
  "dsh_tenant_id": "DSH租户UUID",
  "dsh_user_id": "DSH用户UUID",
  "client_id": "接入应用UUID",
  "identity_source": "aios",
  "iat": 1700000000,
  "exp": 1700000060,
  "jti": "随机标识",
  "scope": "mcp:invoke"
}
```

通过 `Authorization: Bearer JWT` 传递，附带 `X-Gooci-Tenant` 仅便于追踪。MCP 服务必须验证签名、固定算法 RS256、可信 `iss`、精确 `aud`、时间窗、作用域、配置中的 `client_id`，再用 `sub` 查自己的用户，确认其真实租户等于 `tenant_id`，应用本地角色、数据权限和操作审批。不能只相信普通请求头或工具参数里的用户/租户。

AIOS 的 `DshMcpIdentityService` 已实现这一流程：只从配置好的 DSH URL 取 JWKS（5 分钟缓存），不接受 JWT 自带的任意公钥地址；检查实时用户、租户停用及租户有效期，最后设置原有 `ServiceContext`。`McpAuthFilter` 每次请求前后清理线程上下文。原有 OAuth accessKey 和 Sa-Token 调用路径保持可用。

MCP 连接跟随 `(租户, 用户, 应用)` 原生运行环境隔离，身份头逐次生成，不能把某个固定管理员 token 配给所有用户。重定向被拒绝，身份不随跨来源请求发送。浏览器无法构造 MCP 委托身份，模型也不能通过参数覆盖它。

DSH 私钥持久化在 `$DSH_HOME/gooci/integration-signing.pem`，仅服务器可读；随用户库一起备份。第一期单活动签名 key，尚无双 key 自动轮换；主动换 key 后应重启 DSH，并考虑业务服务 JWKS 缓存窗口。JWT 不是一次性业务操作授权；业务写工具仍需自己的幂等键、审批及审计。

## 6. 实现边界与部署

- 仅支持默认 `single` 运行模式，SQLite schema v12、GoociStore contract v8。接入应用创建时一次性写入完整凭据，不接受仅保存摘要的历史接入数据。
- iframe 原生目录为 `gooci/users/tenants/<tenant>/users/<user>/apps/<client>/...`，同一用户不同应用的对话文件和会话绑定分离。
- 嵌入用户禁止切换租户、访问管理和修改模型/平台设置。普通方案仅开放授权 MCP 和可选的用户问答工具；分析方案按角色能力开放大屏插件的受控工具，数据查询仍经只读 MCP 网关校验。两类方案均禁止本地 shell、文件和通用网络工具；分析方案不直接开放原始 MCP 工具。嵌入身份的 subprocess provider 同时拒绝本地命令和原生终端，避免绕过工具入口。
- 原生界面初始化可调用 `POST /api/settings/describe`，仅返回当前用户的 `ui-settings-general` 界面偏好，标记为只读。模型、平台和其他设置不出现在此响应中；设置写入及打开本地配置文件仍被禁止。
- 已验证原生方案选择、对话 HTTP/流式 WebSocket、插件加载、刷新登录及定时续期。iframe 资源适配依赖当前上游前端入口和支持的 transport hook；升级 DSH 后重跑浏览器测试。第一期不承诺所有原生下载、独立弹窗及第三方前端插件都兼容嵌入模式。
- 本协议是预注册应用的专用免密接入，并非完整 OIDC/OAuth 授权服务器；不包含企业目录同步、SCIM、跨系统角色映射及自动账号合并。
- 反向代理公开 origin（含协议和端口）、AIOS `platform-url`、MCP `iss` 必须一致，`mcp-audience` 必须与 DSH 登记的 MCP URL 完全相同；嵌入页的反向代理不能添加冲突的 `X-Frame-Options: DENY/SAMEORIGIN`。
- 内部业务权限仍由业务 MCP 执行；DSH 的方案权限不能代替业务系统的数据权限。

## 7. 测试与验收

```sh
# 插件工程：真实 DSH CLI + SQLite + 原生 runtime + 浏览器 + MCP
node --test --test-concurrency=1 tests/integration*.test.mjs
# 插件全量回归
pnpm test
# AIOS 后端：独立 HTTP JWKS/票据服务，无数据库依赖
mvn -Dtest=DshIntegrationTest,DshConfigLoadingTest test
```

插件测试覆盖票据重放、PKCE、来源与外部租户检查、同名冲突、并发注册、默认普通角色、禁用/轮换/撤销、过期票据、跨应用运行隔离、重启恢复和签名公钥持久化；双用户真实原生 MCP 调用验证不同 `sub`；跨站 iframe 在禁用第三方 Cookie 的 Chrome 中发送消息并收到回复。浏览器测试当前使用 macOS Chrome 路径（与工程已有浏览器测试一致）。

手动验收：用 AIOS 测试租户账号登录，打开 `/#/dsh`，无需再次登录 DSH；在方案入口切换“AIOS 对话助手”和“AIOS 身份验证助手”；后者询问“请调用工具确认我当前的账号和租户”，应看到 MCP 调用和真实 `superadmin` 身份。刷新复用同一 DSH 成员；退出 AIOS 后原上游会话关联的嵌入授权被撤销。

### 真实 AIOS 自动验收脚本

插件工程提供 `scripts/verify-aios-integration.mjs`，在三个本地服务已启动且身份预设配置好之后运行。将 `AIOS_TEST_PASSWORD` 通过本机环境变量或受保护的 env 文件传入，然后执行：

```sh
node scripts/verify-aios-integration.mjs
```

默认 `AIOS_TENANT=ai-demo1`、`AIOS_USERNAME=superadmin`；可以设置 `AIOS_URL`、`AIOS_PARENT_ORIGIN`、`AIOS_PRESET_NAME`。脚本会实际登录、获取配置和票据、验证普通成员身份、选择预设、创建一条真实模型对话、验证 MCP 返回的用户 ID 与上游 subject 一致，最后调用 AIOS 退出接口并断言 DSH 会话被撤销。它使用已配置模型，会产生一条验收对话，并退出所用 AIOS 登录会话；不输出 token 或接入密钥。

### 本次本机验收结果

已在 AIOS `/#/dsh` 页面选择“AIOS 身份验证助手”并完成真实模型/MCP 对话，返回 `superadmin` 对应的 AIOS 用户及租户 ID。首次注册为 DSH 普通成员，重复进入复用账号。真实退出接口已验证撤销嵌入会话。插件全量测试 83 项通过、2 项 Linux 专属测试在 macOS 跳过；AIOS 后端 5 项通过；插件 12 个组件构建和 AIOS 前端生产构建通过。AIOS 全量类型检查仍报 67 项工程既有错误，均未指向本次 DSH 页面。截图、对话文本和日志位于插件工程 `.artifacts/integration/`。
