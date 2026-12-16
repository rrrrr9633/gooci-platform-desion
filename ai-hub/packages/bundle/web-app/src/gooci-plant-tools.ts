/** Model tools for hosts that can bind an invocation to a verified employee session. */
import { defineTool, type ToolRunContext } from '@deepseek-ai/dsh-tools'
import type { JsonValue } from '@deepseek-ai/dsh-util-values'
import type { createGoociEmployeeSessions } from './gooci-employee-sessions.ts'
import { PlantError, type createGoociPlants, type PlantActor } from './gooci-plant.ts'

const LABELS: Record<string, string> = {
  draft: '草稿', submitted: '待审核', approved: '审核通过', rejected: '已退回', planted: '已上线', offline: '已下线',
}

export interface PlantToolDeps {
  readonly plants: ReturnType<typeof createGoociPlants>
  readonly sessions: ReturnType<typeof createGoociEmployeeSessions>
  /** Read only from the trusted host's invocation binding, never from model arguments or shared state. */
  readonly sessionToken: (context: ToolRunContext) => string | undefined
}

function plantToolActor(deps: PlantToolDeps, context: ToolRunContext): PlantActor {
  const employee = deps.sessions.identify(deps.sessionToken(context))
  if (!employee) throw new PlantError(403, '本次调用未绑定有效的工作台员工会话')
  return employee
}

function renderPlantCall(kind: 'create' | 'list', value: JsonValue) {
  if (kind === 'list') {
    const list = value as { plants?: Array<{ appCode: string; appName: string; status: string }> }
    const rows = list.plants ?? []
    const text = rows.length === 0
      ? '自研系统清单为空。'
      : rows.map(row => `- ${row.appCode}（${row.appName}）｜${LABELS[row.status] ?? row.status}`).join('\n')
    return [{ type: 'text' as const, text: `自研系统清单：\n${text}` }]
  }
  return [{ type: 'text' as const, text: `已在自研系统管理中登记：${JSON.stringify(value)}` }]
}

/** Each call needs a live employee session and a fresh workbench ownership decision. */
export function createGoociPlantTools(deps: PlantToolDeps) {
  const create = defineTool({
    name: 'gooci_plant_create',
    description: 'Register a self-developed system for the authenticated employee before writing code. '
      + 'Write only inside the returned sandboxRel directory.',
    parameters: {
      appCode: { type: 'string', required: true, description: 'EXT_ prefixed uppercase module code, e.g. EXT_MES.' },
      appName: { type: 'string', required: true, description: 'Human-readable system name.' },
    },
    output: {
      schema: { type: 'json' },
      render: (_args, value) => renderPlantCall('create', value),
    },
    async execute(args, context) {
      const actor = plantToolActor(deps, context)
      const plant = await deps.plants.create(actor, { appCode: args.appCode, appName: args.appName })
      return {
        id: plant.id,
        appCode: plant.appCode,
        appName: plant.appName,
        status: plant.status,
        sandboxRel: plant.sandboxRel,
        message: `已登记自研系统 ${plant.appCode}（${plant.appName}），沙箱目录 ${plant.sandboxRel}。请只在该沙箱内编写代码。`,
      } as unknown as JsonValue
    },
  })

  const list = defineTool({
    name: 'gooci_plant_list',
    description: 'List only projects verified for this employee’s enterprise and deployment, including sandbox paths.',
    parameters: {},
    output: {
      schema: { type: 'json' },
      render: (_args, value) => renderPlantCall('list', value),
    },
    async execute(_args, context) {
      const actor = plantToolActor(deps, context)
      const rows = await deps.plants.list(actor)
      return {
        plants: rows.map(row => ({
          id: row.id,
          appCode: row.appCode,
          appName: row.appName,
          status: row.status,
          mode: row.mode ?? 'temporary',
          binding: row.binding ?? 'none',
          services: row.composeServices ?? [],
          serviceState: row.serviceState ?? 'unknown',
          serviceMessage: row.serviceMessage ?? '',
          sandboxRel: row.sandboxRel,
        })),
      } as unknown as JsonValue
    },
  })

  return { create, list }
}
