# 业务应用注册与权限

`@gooci/dsh-apps-plugin` 提供统一的「应用」入口。它使用 DSH 的 `sidebar.panellist` 和 `main` 插槽，不修改上游源码。应用中心负责导航、卡片、页签和权限刷新，业务插件负责自己的数据、操作及页面内容。

## 当前行为

- 普通用户只看见自己在当前租户中获准使用的应用；没有可用应用时隐藏侧栏入口。
- iframe 嵌入用户使用相同的「应用」入口和页面授权规则，不因隐藏账号区或禁止管理功能而隐藏已授权业务应用。大屏方案必须同时在接入应用的允许方案中，并授予当前成员角色；仅安装插件、交付底层资源或勾选通用助手不会生成大屏入口。
- AI 大屏：同一个可用分析方案同时具有 `source:explore`、`dataset:author`、`artifact:create` 时显示「AI 分析生成」；同时具有 `artifact:view`、`dataset:execute-bound` 时显示「产物中心」。不同方案的能力不能拼接。
- 超级管理员、当前租户管理员可进入「数据源中心」，无需先拥有分析方案。管理权限不自动授予租户管理员创作或观看能力。
- 超级管理员可在数据源中心选择「管理租户」，为该租户接入数据源、绑定分析方案和授予角色能力，无需加入该租户或切换登录身份。租户管理员仅能管理自己的租户；嵌入用户不能调用这些管理接口。
- 默认页优先为创作页，其次产物页，最后管理页。保留仍获授权的当前页；当前页被撤权时切换至剩余授权页，整个应用失权时卸载内容并移除入口。
- 授权来自现有方案和角色，不新增一套独立菜单授权。已有用户无需迁移授权记录。
- 客户端在打开应用、切换页签、窗口聚焦、恢复可见以及页面可见时每 5 秒读取服务端目录。本页面管理操作通过 `gooci:access-changed` 事件立即请求刷新。服务端业务操作始终检查最新授权；5 秒是后台权限变化的界面刷新周期。
- 权限读取失败时清空之前的目录和页面，恢复后重新加载。切换租户/账号后丢弃旧应用状态。
- 临时 MCP 网络错误不会撤销应用权限；业务页面显示连接错误。资源停用、租户资源撤销导致方案不可用时，相关功能入口消失。

## 服务端注册

新增业务插件的 Host 依赖 `goociApps`，在自己的生命周期中注册应用。服务端目录只序列化明确允许的展示字段，不传出原始权限快照、MCP 配置或凭证。

```js
export const inject = ['goociApps']
export function apply(ctx) {
  ctx.effect(() => ctx.goociApps.register({
    id: 'reports',
    name: 'AI 报表',
    description: '生成和查看业务报表。',
    order: 20,
    pages: [
      { id: 'create', label: '生成报表' },
      { id: 'library', label: '报表中心' },
    ],
    // 同步函数；每次读取目录都会获得当前用户的最新服务端快照。
    access(snapshot) {
      const solutions = snapshot.solutions.filter(solution =>
        solution.available && solution.tenantId === snapshot.tenantId &&
        solution.manifest.reports)
      const pages = []
      if (solutions.some(s => s.capabilities?.includes('report:create'))) pages.push('create')
      if (solutions.some(s => s.capabilities?.includes('report:view'))) pages.push('library')
      return { pages, defaultPage: pages.includes('create') ? 'create' : 'library' }
    },
  }))
}
```

这是未来报表插件的注册示意；`manifest.reports`、报表能力、存储和执行校验需由该业务插件实现，不是当前已提供的报表功能。可使用其他受信任的服务端授权逻辑，应用中心不依赖大屏特有字段。

`id` 和页签 ID 为 1–64 位小写字母、数字或连字符，以字母开头。名称和说明最多 240 字符，页面必须非空且 ID 唯一；重复应用注册会失败。返回空页签列表即无权进入；访问决策只能引用已声明页签。`register()` 返回注销函数，插件卸载后不再出现在目录中。

服务端接口：

| 接口 | 结果 |
| --- | --- |
| `GET /gooci/apps` | 当前身份、权限版本、可见应用及可用页签 |
| `GET /gooci/apps/:id` | 重新授权后返回单个应用；无权限返回 403 |
| `GET /gooci/apps/:id/pages/:pageId` | 重新授权应用与页面；无权限返回 403 |

所有接口使用现有认证 Cookie 或嵌入会话 Bearer、当前租户身份和 `no-store`；iframe 由现有 transport 自动携带 Bearer，无需第三方 Cookie。URL/请求体不能覆盖 principal。目录权限仅决定导航，业务 API 仍必须检查操作权限、数据范围及对象 ACL。

## 客户端注册

业务包的 `dsh.client.inject` 加入 `@gooci/dsh-apps-plugin`，在客户端插件中依赖 `goociApps` 服务：

```js
return {
  inject: ['goociApps'],
  apply(ctx) {
    ctx.effect(() => ctx.goociApps.register('reports', {
      component: Reports,
      // icon 可选，使用 DSH 原生 currentColor 图标，接收 size 属性。
    }))
  },
}
```

`Reports` 接收 `{ app, pageId, accessRevision, refreshAccess }`：

- `app.pages` 是当前授权页签，应用中心已经渲染标题、返回入口和原生 `SegmentedTabs`；业务组件只渲染 `pageId` 对应内容。
- `accessRevision` 变化时重新校验/获取敏感内容，丢弃被撤销的数据与操作。应用移除、身份变化时应用中心会卸载组件。
- `refreshAccess()` 用于需要即时更新入口的操作；成功的权限变更也可以发送 `window.dispatchEvent(new Event('gooci:access-changed'))`。
- `ctx.goociApps.open(id, pageId?)` 在重新读取权限后打开应用或指定页签。不得自行注册无权限检查的平行主面板/侧栏入口。
- 客户端登记只提供渲染器，不能授予权限。只有服务端目录与客户端渲染器都存在，应用才可见。

页面使用 `@deepseek-ai/dsh-client-ui-primitives` 的 `Button`、`Input`、图标等组件。应用中心客户端额外导出 `Select`，它复用原生 `Menu`、`Button`、键盘和焦点行为；属性为 `{ value, defaultValue, onChange, items: [{id,name,disabled?}], name?, disabled?, 'aria-label' }`。样式使用 DSH 的 `--dsw-alias-*`、`--dsw-radius-*` 变量，避免覆盖全局侧栏布局。

## 组合与升级

在组合包声明应用 Host，加入对应依赖；在用户运行时组合中加入业务插件及其客户端依赖。当前本地部署的运行时包链接由 `single-runtimes.mjs` 的部署清单维护，新包也需加入该清单。通用注册机制不安装任意包，也不允许租户上传服务端可执行插件。

AI 大屏的具体接入可参考 `packages/gooci-dsh-dashboard-plugin/src/application.mjs`、`host.mjs` 和 `client.js`。

```sh
pnpm install --offline
pnpm run build
pnpm run install:local
# 正常停止旧 DSH 实例后，使用原来的 .env.local 和启动命令重启。
```

已有个人 profile 允许补入部署定义的应用中心依赖，其他未经授权的清单改动仍拒绝加载。没有数据库结构变更；原有账号、方案、分析任务及大屏数据保留。

## 验证

`tests/apps.test.mjs` 覆盖注册/注销、未来应用独立接入、同方案权限判断及旧 profile 升级。`tests/apps-ui.test.mjs` 通过真实 DSH、MCP 和 Chrome 验证无权限用户、观看者、创作者、管理员、动态授权/撤权、租户切换、主题与窄屏。`tests/analytics-ui.test.mjs` 从统一应用入口验证数据源接入、通用资源隔离、编辑、发布和独立播放器；`tests/analytics-migration.test.mjs` 验证旧数据源迁入插件内部时保留版本和原有访问限制。

截图保存在 `.artifacts/apps/`，测试不使用真实模型或业务数据。

`tests/integration-apps.test.mjs` 通过跨站 iframe 和禁用第三方 Cookie 的 Chrome 验证接入应用方案白名单、只读入口、动态授权/撤权，以及从应用中心进入原生分析会话。嵌入分析只开放当前方案已授权的受控大屏工具，仍禁止本地文件、终端和未经网关处理的原始 MCP 工具。

## 业务配置的归属

应用注册不应把插件内部配置注册为通用资源。通用资源管理只负责预设、MCP 连接和工具；AI 大屏的数据源映射、查询范围、版本和产物由大屏插件的页面与接口管理，并持续校验底层 MCP/工具权限。后续 AI 报表等应用同样复用通用连接，维护各自的内部配置与业务授权。
