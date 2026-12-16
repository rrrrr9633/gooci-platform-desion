import { realpath } from 'node:fs/promises'
import { join, relative, isAbsolute } from 'node:path'
import WorkspaceRegistry from '@deepseek-ai/dsh-workspace'

export function inside(root, path) {
  const rel = relative(root, path)
  return rel === '' || (!rel.startsWith('..' + '/') && rel !== '..' && !isAbsolute(rel))
}
export async function privatePath(root, path) {
  if (typeof path !== 'string' || !isAbsolute(path)) throw new Error('请选择个人工作目录中的文件夹。')
  const canonical = await realpath(path)
  if (!inside(root, canonical)) throw new Error('不能访问个人工作目录之外的路径。')
  return canonical
}

/** Native WorkspaceRegistry, with a stricter directory boundary at its operations. */
export default class PersonalWorkspaceRegistry extends WorkspaceRegistry {
  constructor(ctx) {
    super(ctx)
    this.personalRoot = ctx.get('goociUser')?.workspaceRoot ?? process.env.GOOCI_WORKSPACE_ROOT
    if (!this.personalRoot) throw new Error('GOOCI_WORKSPACE_ROOT is required in the personal runtime')
  }
  async create(path, title) { return super.create(await privatePath(this.personalRoot, path), title) }
  initializeDefault(_resolveDirectory) { return super.initializeDefault(async () => join(this.personalRoot, 'default-workspace')) }
}
