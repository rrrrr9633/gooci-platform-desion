import { readdir, mkdir } from 'node:fs/promises'
import { join, relative } from 'node:path'
import DirectoryPicker, { DirectoryPickerError } from '@deepseek-ai/dsh-host-directory-picker'
import { privatePath } from './runtime-workspace.mjs'

/** Fill DSH's documented directory-picker seam; its original browse UI stays intact. */
export default class PersonalDirectoryPicker extends DirectoryPicker {
  constructor(ctx) {
    super(ctx)
    this.root = ctx.get('goociUser')?.workspaceRoot ?? process.env.GOOCI_WORKSPACE_ROOT
    if (!this.root) throw new Error('GOOCI_WORKSPACE_ROOT is required')
    this.backend = {
      kind: 'browse',
      list: async (path = this.root, signal) => {
        try {
          signal?.throwIfAborted()
          const canonical = await privatePath(this.root, path)
          const entries = []
          for (const entry of await readdir(canonical, { withFileTypes: true })) {
            if (entry.isDirectory() && !entry.isSymbolicLink()) entries.push({ name: entry.name, path: join(canonical, entry.name), hidden: entry.name.startsWith('.') })
          }
          const crumbs = [{ name: '我的工作区', path: this.root, hidden: false }]
          let current = this.root
          for (const name of relative(this.root, canonical).split('/').filter(Boolean)) { current = join(current, name); crumbs.push({ name, path: current, hidden: false }) }
          return { path: canonical, home: this.root, crumbs, entries: entries.sort((a, b) => a.name.localeCompare(b.name)).slice(0, 1000), truncated: entries.length > 1000 }
        } catch (error) { throw new DirectoryPickerError('directory-unreadable', path, error.message) }
      },
      createDirectory: async (path, name) => {
        try {
          const parent = await privatePath(this.root, path)
          if (typeof name !== 'string' || !name.trim() || name === '.' || name === '..' || /[\\/\x00-\x1f:]/.test(name)) throw new Error('请输入有效文件夹名称。')
          const child = join(parent, name)
          await mkdir(child, { mode: 0o700 })
          return child
        } catch (error) { throw new DirectoryPickerError(error.code === 'EEXIST' ? 'directory-exists' : 'directory-create-failed', path, error.message) }
      },
    }
  }
  capability() { return this.backend }
}
