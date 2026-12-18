import { resolve } from 'node:path'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

const root = resolve(__dirname, '..')

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, root, '')
  const webHost = env.WEB_HOST
  const webPort = Number(env.WEB_PORT)
  const apiOrigin = `http://${env.SERVER_HOST}:${env.SERVER_PORT}`

  return {
    base: mode === 'production' ? '/yanwei/' : '/',
    envDir: root,
    plugins: [vue()],
    server: {
      host: webHost,
      port: webPort,
      strictPort: true,
      proxy: {
        '/api': apiOrigin
      }
    }
  }
})
