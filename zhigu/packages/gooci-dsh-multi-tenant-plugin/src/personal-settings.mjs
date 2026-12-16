import Settings from '@deepseek-ai/dsh-settings'
import { personalSettings, plainSettings } from './settings-policy.mjs'

/** Platform administrators configure their own runtime; tenant profiles store only preferences. */
export default class PersonalSettings extends Settings {
  get writable() { return !this.ctx.goociUser.integration && super.writable }
  prepareDocument() {
    if (this.ctx.goociUser.integration) throw new Error('嵌入会话不能打开设置文档。')
    return super.prepareDocument()
  }
  check(ns, value) {
    if (this.ctx.goociUser.integration) throw new Error('嵌入会话不能修改设置。')
    if (this.ctx.goociUser.role !== 'superadmin' && (!personalSettings.has(ns) || ns !== 'ui-settings-general')) throw new Error('此配置由超级管理员维护。')
    plainSettings(value)
  }
  describe(options) {
    const embedded = Boolean(this.ctx.goociUser.integration)
    return super.describe(options).filter(row => !embedded || row.ns === 'ui-settings-general')
      .map(row => ({ ...row, autoGenerate: row.autoGenerate && !embedded
        && (this.ctx.goociUser.role === 'superadmin' || row.ns === 'ui-settings-general') }))
  }
  update(ns, patch, revision) { this.check(ns, patch); return super.update(ns, patch, revision) }
  replace(ns, section, revision) { this.check(ns, section); return super.replace(ns, section, revision) }
  mutate(ns, ops, revision) { this.check(ns, ops); return super.mutate(ns, ops, revision) }
}
