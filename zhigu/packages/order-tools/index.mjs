import { defineTool } from '@deepseek-ai/dsh-tools'

export const name = 'gooci-order-tools'
export const inject = ['tools']

/** Expose orders through a task-scoped credential, never a model-selected tenant. */
export function apply(ctx) {
  const base = new URL(process.env.GOOCI_BUSINESS_URL)
  const credential = process.env.GOOCI_TASK_TOKEN
  if (base.protocol !== 'http:' || base.hostname !== '127.0.0.1' || !credential) {
    throw new Error('Verification requires a loopback business API and a task credential')
  }
  ctx.effect(() => ctx.tools.register(defineTool({
    name: 'order_lookup',
    description: 'Read an order accessible to the current task. Tenant identity is assigned by the server.',
    parameters: { orderId: { type: 'string', required: true } },
    output: {
      schema: { type: 'string' },
      render: (_args, value) => [{ type: 'text', text: value }],
    },
    async execute({ orderId }, execution) {
      const response = await fetch(new URL(`/internal/orders/${encodeURIComponent(orderId)}`, base), {
        headers: { authorization: `Bearer ${credential}` },
        signal: execution.signal,
      })
      if (!response.ok) throw new Error(`Order lookup rejected (${response.status})`)
      return JSON.stringify(await response.json())
    },
  })))
}
