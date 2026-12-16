import { readFile, writeFile, mkdir } from 'node:fs/promises'

// Reuse the shipped native Client face when the Host provider is replaced.
// The canonical factory alias preserves existing consumers of its /client export.
const original = '@deepseek-ai/dsh-api-session-controller'
const name = '@gooci/dsh-access-control-plugin'
const source = await readFile(new URL(import.meta.resolve(original + '/client')), 'utf8')
const marker = `id: "${original}"`
if (!source.includes(marker)) throw new Error('Native session Client bundle format has changed')
const body = source.replace(marker, `id: "${name}"`).replace(/\n\/\/# sourceMappingURL=.*$/m, '')
await mkdir(new URL('../lib/', import.meta.url), { recursive: true })
await writeFile(new URL('../lib/client.js', import.meta.url), body + `\nwindow.__ModuleLoader__.load({ id: "${original}", factory(require) { return require("${name}") } })\n`)
