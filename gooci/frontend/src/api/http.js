import axios from 'axios'
import { ElMessage } from 'element-plus'

const http = axios.create({
  baseURL: '/api',
  timeout: 15000
})

http.interceptors.request.use((config) => {
  const token = localStorage.getItem('gooci-token')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => {
    if (response.config.responseType === 'blob') {
      const data = response.data
      if (data instanceof Blob && /json/i.test(data.type || '')) {
        return data.text().then((text) => {
          try {
            const body = JSON.parse(text)
            if (body && body.code !== 0) {
              ElMessage.error(body.message || '请求失败')
              return Promise.reject(new Error(body.message))
            }
          } catch {
            /* 按文件下载 */
          }
          return data
        })
      }
      return data
    }
    const body = response.data
    if (body && body.code !== 0) {
      // 旧版网关把 Spring 的状态写在业务错误中，统一交给入口页处理。
      const url = response.config?.url || ''
      const status = Number(body.code) === 503 || /^503\b/.test(body.message || '') ? 503 : 0
      if (url === '/cloud-launch/issue' && status === 503) {
        return Promise.reject(Object.assign(new Error('AI 服务部署不可用'), { status }))
      }
      const revoked = /^\/console\/tools\/AI_(?:HUB|ZHIGU)\/open$/.test(url)
        && (Number(body.code) === 403 || /^403\b/.test(body.message || ''))
      if (!revoked) ElMessage.error(body.message || '请求失败')
      return Promise.reject(new Error(body.message))
    }
    return body.data
  },
  (error) => {
    const status = error.response?.status
    if (status === 401) {
      if (window.location.pathname.startsWith('/ops')) {
        return Promise.reject(error)
      }
      localStorage.removeItem('gooci-token')
      if (!window.location.pathname.startsWith('/login') && !window.location.pathname.startsWith('/register')) {
        window.location.href = '/login'
      }
    }
    // 内置 AI 交接页按版本提示部署问题，不再同时报“网络异常”。
    if (status === 503 && error.config?.url === '/cloud-launch/issue') {
      return Promise.reject(error)
    }
    ElMessage.error(error.response?.data?.message || '网络异常')
    return Promise.reject(error)
  }
)

export default http
