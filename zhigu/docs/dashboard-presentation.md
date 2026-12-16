# 大屏视觉呈现与验证

## 本次问题与改造

2026-10-18 的实际会话要求“更有科技感、工厂 SVG”，模型却将 SVG 字符串写进 `text`，并新增数据查询。旧播放器使用 `textContent`，因此不可能将该内容绘成图形；固定 32px 网格行高、520px 预览窗和基础主题也无法形成整屏构图。

新增呈现层，保持 `schemaVersion: 1`、数据集、授权、不可变版本及发布接口兼容。纯视觉编辑复用已保存数据集，只修改 `presentation/widgets`。需要真实指标时仍先校验数据；参考图中的演示数字不能冒充实际质量、设备或安全指标。

## 工业模板

```js
presentation: {
  mode: 'industrial', width: 1920, height: 1080,
  subtitle: '精益生产 · 数字制造 · 高效协同',
  footnote: '统计范围与数据口径'
}
```

使用原有八类组件及其数据权限。可用presentation.css微调模板样式；自定义HTML/JS使用code模式。`appearance` 提供以下选项：

| 字段 | 用途 |
| --- | --- |
| `variant` | `default/gauge/progress/status/factory/safety/quality` |
| `unit/precision` | 单位、0–4 位小数 |
| `icon` | `chart/target/gear/cube/shield/factory/trophy/alarm/clipboard` |
| `accent` | 六位十六进制颜色 |
| `subtitle` | 简短说明 |
| `max/targetField` | 仪表及进度的最大值，默认100；targetField引用真实数值列 |
| `progressField` | 进度条与大数字不同时，指定进度分子字段 |
| `trendField` | 环比百分数字段，必须来自绑定数据集 |
| `columns` | 表格列 `{field,label,format:'text/number/progress/status'}`；quality第一列为右侧指标，其余为统计明细 |

仪表及进度字段使用0–100百分数口径，或显式传入最大值。缺失数据和查询失败显示明确状态。图形装饰不代表真实车间布局。所有业务字符串通过文本节点呈现。表格长内容在面板内滚动；模板表格按每页50行加载，并提供上一页/下一页操作。

推荐24列、24行：上方5行KPI，中间6行业务概况，下方8行表格/排名，最后5行趋势；标题和口径放在呈现配置中，不单独占用大组件。数据集真实字段与 `appearance` 字段引用会一起验证。

## 自由页面

```js
presentation: {
  mode: 'code', width: 1920, height: 1080,
  html: '<h1>库存看板</h1><strong id="qty">—</strong>',
  css: '#canvas{padding:48px}#qty{font-size:80px;color:cyan}',
  js: `dashboard.onData(({data,errors}) => {
    document.getElementById('qty').textContent = errors.stock
      ? '数据不可用' : (dashboard.rows(data.stock)[0]?.qty ?? '—');
  });`
},
widgets: []
```

`html`是片段，可含内联SVG；CSS和普通JS脚本分开保存。不支持模块导入、CDN、npm安装或顶层await。每个源码字段最多120,000字符，整个产物仍受原JSON大小限制。

SDK：

- `dashboard.onData(({data,errors,filters,spec}) => {})`：订阅初始数据及后续刷新，返回取消订阅函数。
- 初次加载逐块推送，`loading`列出尚未完成的绑定ID，页面必须容忍尚未返回的数据。播放器按每用户2路并发取数，避免多数据集占满服务端队列并在执行前超时。
- `dashboard.rows(result)`：将原二维结果转换为对象数组；结果为空时返回空数组。
- `dashboard.setFilter(id,value)`：只更新产物已声明的筛选，复用服务端类型和查询参数校验。
- `dashboard.setPage(bindingId,offset)`：已绑定数据集的受控分页，offset范围0–100000，当前页信息在result.meta中。
- `dashboard.refresh()`：请求宿主刷新，同一画布操作合并且最快每2秒一次。

数据以绑定ID为键。页面不能提交SQL、URL、用户身份或其他产物ID；宿主批量查询当前固定版本的绑定数据并推送。生成代码不应将真实查询结果硬编码进源码，也不应自行轮询。无数据与局部失败由页面明确呈现。

## 嵌入与隔离

AIOS → DSH载体 → 可信播放器 → 隔离画布。播放器继续使用载体实时的 `__DSH_TRANSPORT__.fetch`；画布使用 `sandbox="allow-scripts"`，不包含 `allow-same-origin`，以专用MessageChannel接收当前版本数据。凭证、SQL与通用HTTP接口不进入画布。握手只接受父窗口且只能初始化一次；更换版本/销毁/失去权限时关闭通道并移除画布。

画布CSP限制脚本为nonce授权内容，禁用fetch/WebSocket、外部资源、子frame及表单。HTML装配还去掉脚本标签、事件属性、导航链接和嵌入内容。播放器的CSP允许内联脚本供嵌套srcdoc继承，生成代码始终只装配到无同源权限的子画布。模板和自由代码都无需外部资源。

这不是独立进程或CPU配额隔离。恶意死循环仍可能影响浏览器响应；CSP也不构成对任意脚本自身导航的完整出站网络隔离（宿主在导航后销毁画布）。若要执行来源不可信的任意第三方代码，仍需单独隔离域/进程和网络出口策略。当前能力面向授权创作者与AI生成的页面。

## 验证范围

真实模型运行发现，查询预览与保存数据集原先共用10次额度，核实数据后无法生成完整看板。现按分析任务最近30分钟分别计数：元数据20次、预览10次、保存校验20次；每用户100次总额度不变。错误明确说明所处阶段与时间窗口，避免模型误以为发新消息会重置额度。SQL拒绝信息包含具体函数名，方便模型一次修正。

`artifact_validate`检查配置、JS解析、绑定字段和实际查询，返回`browserVerified:false`，不宣称已完成视觉验收。运行时异常显示在画布和播放器状态栏。浏览器测试包括：

- `dashboard-canvas.test.mjs`：参考图布局、两种嵌入尺寸、自由代码数据回调、宿主DOM不可访问、CSP拦截、错误展示、撤权清空；输出`.artifacts/visual/workshop-reference.png`。
- `analytics-chat-ui.test.mjs`：受控模型工具调用生成industrial草稿、同会话修改成code、当前身份取数、卡片恢复；使用模型测试替身。
- `analytics-embed-ui.test.mjs`：跨站无Cookie工业模板、筛选刷新、管理员Cookie不串号、撤权清空。
- `analytics-ui.test.mjs`及`analytics-application.test.mjs`：基础渲染、字段编辑、发布、历史版本、租户与权限兼容。

测试用参考图数据仅存在于`tests/fixtures/workshop-dashboard.mjs`，不会写入生产数据或自动发布。真实业务产物的视觉调整应另存草稿，发布仍由用户明确操作。
