import { realpathSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { SandboxedFileSystem } from '@deepseek-ai/dsh-fs-sandbox'
import { FsError } from '@deepseek-ai/dsh-fs'
import { inside } from './runtime-workspace.mjs'

/** Check existing ancestors too, so missing paths cannot hide a foreign symlink. */
export function confinedPath(root, input) {
  const path = resolve(input)
  // Native project-root discovery walks ancestors and stops only at absent paths.
  // Outside this user's namespace, paths are absent even if another account owns them.
  if (!inside(root, path)) throw new FsError('个人工作目录中不存在此路径。', 'FS_NOT_FOUND')
  let parent = path
  for (;;) {
    try {
      if (!inside(root, realpathSync(parent))) throw new FsError('不能通过符号链接访问其他目录。', 'FS_PERMISSION_DENIED')
      return path
    } catch (error) {
      if (error.code !== 'ENOENT' && error.code !== 'ENOTDIR') throw error
      const next = dirname(parent)
      if (next === parent) throw error
      parent = next
    }
  }
}

/** All native file tools and file-preview APIs use this user-owned provider. */
export default class PersonalFileSystem extends SandboxedFileSystem {
  constructor(ctx, config = {}) { super(ctx, SandboxedFileSystem.Config({ ...config, cwd: ctx.goociUser.workspaceRoot })); this.root = ctx.goociUser.workspaceRoot }
  check(target) { confinedPath(this.root, String(target.targetKey)); return target }
  async resolve(path, options = {}) {
    confinedPath(this.root, resolve(options.cwd ?? this.root, path))
    return this.check(await super.resolve(path, options))
  }
  processPath(target) { return super.processPath(this.check(target)) }
  processPathFromHostPath(path) { try { return confinedPath(this.root, path) } catch { return undefined } }
  async lstat(path, options = {}, signal) { confinedPath(this.root, resolve(options.cwd ?? this.root, path)); return super.lstat(path, options, signal) }
  async stat(target, ...args) { return super.stat(this.check(target), ...args) }
  async readText(target, ...args) { return super.readText(this.check(target), ...args) }
  async streamText(target, ...args) { return super.streamText(this.check(target), ...args) }
  async readBytes(target, ...args) { return super.readBytes(this.check(target), ...args) }
  async readByteRange(target, ...args) { return super.readByteRange(this.check(target), ...args) }
  async writeText(target, ...args) { return super.writeText(this.check(target), ...args) }
  async editText(target, ...args) { return super.editText(this.check(target), ...args) }
  async watch(target, ...args) { return super.watch(this.check(target), ...args) }
  async listDir(target, ...args) {
    return (await super.listDir(this.check(target), ...args)).filter(entry => {
      try { this.check(entry.target); return true } catch { return false }
    })
  }
}
