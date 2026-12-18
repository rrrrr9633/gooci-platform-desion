import { defineConfig, mergeConfig } from 'vite'
import config from './vite.config.js'

export default defineConfig(async env => {
  const base = await (typeof config === 'function' ? config(env) : config)
  const bind = { host: '127.0.0.1', strictPort: true, port: 20002,
    proxy: { '/api': { target: 'http://127.0.0.1:20003', changeOrigin: false } } }
  return { ...base, base: '/', server: bind, preview: bind }
})
