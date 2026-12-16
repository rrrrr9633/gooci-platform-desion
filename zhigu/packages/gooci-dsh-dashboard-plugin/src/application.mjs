// Every condition is evaluated within one authorized solution. Capabilities from
// unrelated solutions must never combine into an application's effective access.
export const creationCapabilities = ['source:explore', 'dataset:author', 'artifact:create']
export const viewingCapabilities = ['artifact:view', 'dataset:execute-bound']
export const allows = (solution, capabilities) => solution.available && capabilities.every(cap => solution.capabilities?.includes(cap))
export const dashboardApplication = {
  id: 'dashboard', name: 'AI 大屏', description: '连接业务数据，通过对话生成、编辑和查看数据大屏。', order: 10,
  pages: [{ id: 'sources', label: '数据源中心' }, { id: 'analysis', label: 'AI 分析生成' }, { id: 'artifacts', label: '产物中心' }],
  access(snapshot) {
    const solutions = snapshot.solutions.filter(s => s.tenantId === snapshot.tenantId && s.manifest.analytics)
    const pages = []
    if (snapshot.platform || snapshot.tenantAdmin) pages.push('sources')
    if (solutions.some(s => allows(s, creationCapabilities))) pages.push('analysis')
    if (solutions.some(s => allows(s, viewingCapabilities))) pages.push('artifacts')
    return { pages, defaultPage: pages.includes('analysis') ? 'analysis' : pages.includes('artifacts') ? 'artifacts' : 'sources' }
  },
}
