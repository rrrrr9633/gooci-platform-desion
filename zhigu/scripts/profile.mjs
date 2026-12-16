import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const exec = promisify(execFile)
export const pluginRoot = fileURLToPath(new URL('../', import.meta.url))
export const harnessRoot = resolve(pluginRoot, '../ai-hub')
export const dshBin = join(harnessRoot, 'apps/cli/lib/bin.js')

/** Use DSH's actual profile initialization and plugin installation commands. */
export async function prepareProfile(home) {
  await exec(process.execPath, [join(pluginRoot, 'packages/gooci-dsh-access-control-plugin/scripts/build-client.mjs')], { cwd: pluginRoot })
  const options = { cwd: pluginRoot, env: { PATH: process.env.PATH, DSH_HOME: home, DSH_TELEMETRY_DISABLED: '1' }, timeout: 30000, maxBuffer: 4000000 }
  await exec(process.execPath, [dshBin, '--profile', 'web', '--dump-config'], options)
  await exec(process.execPath, [dshBin, 'plugin', '--profile', 'web', 'add', join(pluginRoot, 'packages/gooci-dsh-app-bundle'), '--offline', '--config.auto-install-peers=false'], options)
  return join(home, 'profiles/web')
}
