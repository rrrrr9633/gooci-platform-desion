import { createRequire } from 'node:module'
import { createHash } from 'node:crypto'

// Use the SDK shipped with the native bridge, including its legacy SSE support.
const require = createRequire(import.meta.url)
const { Client, StreamableHTTPClientTransport, SSEClientTransport } = createRequire(require.resolve('@deepseek-ai/dsh-mcp-client/package.json'))('@modelcontextprotocol/client')
export function publicToolName(serverName, rawName) {
  const joined = `mcp__${serverName}__${rawName}`, normalized = joined.replace(/[^A-Za-z0-9_-]/g, '_')
  return joined === normalized && normalized.length <= 64 ? joined : `${normalized.slice(0, 51)}_${createHash('sha256').update(serverName + '\0' + rawName).digest('hex').slice(0, 12)}`
}
export async function connectMcp(config) {
  config.signal?.throwIfAborted()
  const client = new Client({ name: 'gooci-dsh', version: '0.1.0' })
  // Never follow a redirect with a tenant's private headers to another service.
  const safeFetch = async (url, init) => {
    const signal = config.signal ? AbortSignal.any([config.signal, ...(init?.signal ? [init.signal] : [])]) : init?.signal
    if (new URL(url).origin !== new URL(config.url).origin) throw new Error('MCP transport origin changed')
    const headers = new Headers(init?.headers ?? config.headers ?? {})
    if (config.identityHeaders) for (const [name, value] of Object.entries(await config.identityHeaders())) headers.set(name, value)
    const response = await fetch(url, { ...init, headers, signal, redirect: 'error' })
    if (!config.maxResponseBytes || !response.body) return response
    let bytes = 0
    const body = response.body.pipeThrough(new TransformStream({ transform(chunk, controller) {
      bytes += chunk.byteLength
      if (bytes > config.maxResponseBytes + 65536) throw new Error('MCP response exceeds byte limit')
      controller.enqueue(chunk)
    } }))
    return new Response(body, { status: response.status, statusText: response.statusText, headers: response.headers })
  }
  const options = { requestInit: { headers: config.headers ?? {} }, fetch: safeFetch }
  if (config.transport === 'sse') options.eventSourceInit = { fetch: safeFetch }
  const transport = config.transport === 'sse' ? new SSEClientTransport(new URL(config.url), options) : new StreamableHTTPClientTransport(new URL(config.url), options)
  let timer, cancel
  // Aborting the SSE fetch alone does not settle pending initialization or
  // tools/list RPCs. Close the client too, so cancelled work releases its slot.
  const cancelled = new Promise((_, reject) => {
    cancel = () => { reject(config.signal.reason); void client.close().catch(() => {}) }
    config.signal?.addEventListener('abort', cancel, { once: true })
  })
  const deadline = new Promise((_, reject) => { timer = setTimeout(() => { void client.close().catch(() => {}); reject(new Error('MCP discovery timeout')) }, 15000) })
  try {
    const response = await Promise.race([deadline, cancelled, (async () => {
      await client.connect(transport, { timeout: 15000, signal: config.signal })
      config.signal?.throwIfAborted()
      const tools = [], cursors = new Set(); let cursor
      do {
        config.signal?.throwIfAborted()
        const page = await client.listTools(cursor ? { cursor } : undefined, { timeout: 15000, signal: config.signal, cacheMode: 'refresh' })
        tools.push(...page.tools); cursor = page.nextCursor
        if (tools.length > 256 || cursor && (cursors.has(cursor) || cursors.size >= 32)) throw new Error('Invalid MCP inventory pagination')
        if (cursor) cursors.add(cursor)
      } while (cursor)
      return { tools }
    })()])
    if (response.tools.length > 256 || response.tools.some(tool => typeof tool.name !== 'string' || !tool.name || tool.name.length > 64 || /[\u0000-\u001f]/.test(tool.name)) || new Set(response.tools.map(tool => tool.name)).size !== response.tools.length) throw new Error('Invalid MCP inventory')
    return { client, tools: response.tools, server: client.getServerVersion() }
  } catch (error) { await client.close().catch(() => {}); throw error }
  finally { clearTimeout(timer); config.signal?.removeEventListener('abort', cancel) }
}

// Legacy SSE uses the same native tool adapter and the same tenant execution guards.
export const name = 'gooci-mcp-sse'
export const inject = ['tools']
export async function apply(ctx, config) {
  const { createMcpToolDefinition } = await import('@deepseek-ai/dsh-mcp-client')
  const access = ctx.get('goociAccess')
  const identityHeaders = config.userIdentity ? async () => {
    if (!access?.principal.integration || !access.authority.integration) throw new Error('MCP requires a verified external user')
    return { Authorization: 'Bearer ' + await access.authority.integration.mcpToken(access.principal, config.url, config.resourceId), 'X-Gooci-Tenant': access.principal.tenantId }
  } : undefined
  const { client, tools } = await connectMcp({ ...config, identityHeaders })
  const disposers = []
  ctx.effect(() => () => { for (const dispose of disposers) dispose(); return client.close() })
  for (const tool of tools) disposers.push(ctx.tools.register(createMcpToolDefinition(ctx, {
    name: publicToolName(config.serverName, tool.name), rawName: tool.name, description: tool.description ?? '',
    inputSchema: tool.inputSchema, outputSchema: tool.outputSchema, taskRequired: tool.execution?.taskSupport === 'required',
    call: (args, execution) => client.callTool({ name: tool.name, arguments: args }, { signal: execution.signal, timeout: 60000, toolDefinition: tool }),
  })))
}
