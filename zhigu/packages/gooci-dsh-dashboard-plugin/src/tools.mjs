import { defineTool } from '@deepseek-ai/dsh-tools'
import { TOOL_SCHEMAS, dshSchema } from './tool-schemas.mjs'
import { TOOL_NAMES } from '@gooci/dsh-analytics-core'
import { dashboardPresentation } from './presentation.mjs'

const descriptions = {
  data_source_list: '列出当前方案授权的数据源及 sourceVersionId。',
  data_catalog_search: '搜索真实数据库字典。传 sourceVersionId、search（可选）。',
  data_entity_describe: '读取实体字段。传 sourceVersionId、entity。',
  data_entity_profile: '读取字段和可选的小样本。传 sourceVersionId、entity、queryDefinition（可选）。',
  analysis_checkpoint: '保存分析进度。传 status、stage、checkpoint；更新时传 id、expectedRevision。',
  data_query_preview: '验证只读 SQL 并预览最多50行。传 sourceVersionId、queryDefinition、previewParameters。',
  dataset_save_version: '验证并保存数据集版本。传 name、sourceVersionId、queryDefinition、previewParameters、semantics；更新需 id、baseVersionId。',
  artifact_create_draft: '保存可运行大屏。传 spec（DashboardSpec）、idempotencyKey（可选）。返回产物ID和链接。',
  artifact_read: '查找或读取可编辑的大屏。不传 artifactId 时按 search（可选名称）列出当前方案的大屏；选定后传 artifactId、versionId（可选）读取配置和数据集。结果会显示在对话卡片中。',
  artifact_patch_draft: '局部修改并创建新草稿版本。传 artifactId、baseVersionId、changes（JSON Patch数组）。',
  artifact_validate: '检查版本的配置、绑定和数据。传 artifactId、versionId。',
  artifact_publish: '用户明确要求发布时才使用。传 artifactId、versionId、expectedRevision、idempotencyKey（可选）。',
}
export const name = 'gooci-dashboard'
export const inject = ['tools', 'agentPresets']
export function apply(ctx) {
  const runtime = ctx.get('goociAnalyticsRuntime'), access = ctx.get('goociAccess')
  if (!runtime || !access) throw new Error('Dashboard tools require a trusted tenant runtime')
  ctx.on('webserver/index-inject', table => table.push({ kind: 'html', placement: 'head', html: '<link rel="stylesheet" href="/gooci/analytics/client.css">' }))
  for (const name of TOOL_NAMES) ctx.tools.register(defineTool({
    name, description: descriptions[name] + ' 输入不能指定租户或用户，身份来自当前会话。',
    parameters: name === 'data_source_list' ? {} : { input: { ...dshSchema(TOOL_SCHEMAS[name]), required: true, description: '按结构填写操作输入；嵌套对象的必填项见各自 schema。' } },
    output: { schema: { type: 'object', additionalProperties: true }, render: (_args, value) => [{ type: 'text', text: JSON.stringify(value) }], presentationMeta: (_args, value) => dashboardPresentation(name, value.result) },
    async execute({ input = {} }, exec) {
      if (!exec.agent) throw new Error('缺少可信分析会话。')
      await access.refresh()
      const solution = access.solution(access.versionFor(exec.agent))
      try { return { result: await runtime.run(solution.id, exec.agent.id, name, input, exec.signal) } }
      catch (error) { if (error.status) throw error; throw new Error(exec.signal?.aborted ? '分析操作已取消。' : '分析工具执行失败，请检查数据源配置或稍后重试。') }
    },
  }))
}
