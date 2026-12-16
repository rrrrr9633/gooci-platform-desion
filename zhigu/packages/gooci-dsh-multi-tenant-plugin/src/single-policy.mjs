export const name = 'gooci-single-user-policy'
export const inject = ['tools']
export function apply(ctx) {
  // The trusted platform administrator owns Creator services in its own root.
  // Tenant administrators and ordinary members cannot change runtime code.
  if (ctx.goociUser.role === 'superadmin') return
  ctx.effect(() => ctx.tools.guard(exec => /^(cordis_|plugin_)/.test(exec.name) ? '运行组件由管理员部署，不能通过对话修改。' : undefined))
  ctx.on('connection/request', async (request, response, next) => {
    const path = new URL(request.url, 'http://internal').pathname
    if (/^\/api\/(?:pluginManager|dynamicCordisRunner)\//.test(path)) {
      response.writeHead(403, { 'content-type': 'application/json' })
      response.end(JSON.stringify({ ok: false, error: { code: 'FORBIDDEN', message: '此配置由超级管理员维护。' } })); return
    }
    await next()
  })
}
