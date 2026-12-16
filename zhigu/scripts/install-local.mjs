import { resolve } from 'node:path'
import { prepareProfile, pluginRoot, dshBin } from './profile.mjs'
const home = resolve(process.argv[2] ?? resolve(pluginRoot, '../home-gooci'))
await prepareProfile(home)
console.log(`Installed into DSH web profile: ${home}`)
console.log(`DSH_HOME=${JSON.stringify(home)} node ${JSON.stringify(dshBin)} web --no-open`)
