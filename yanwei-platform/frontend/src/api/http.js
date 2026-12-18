import axios from 'axios'
import { handoffToken } from '../shell/handoff'

const http = axios.create({
  baseURL: `${import.meta.env.BASE_URL}api`,
  timeout: 8000
})

http.interceptors.request.use((config) => {
  const token = handoffToken()
  if (token) config.headers['X-Yanwei-Handoff'] = token
  const method = String(config.method || 'get').toLowerCase()
  if (method === 'put' || method === 'patch' || method === 'delete') {
    config.headers['X-HTTP-Method-Override'] = method.toUpperCase()
    config.method = 'post'
  }
  return config
})

http.interceptors.response.use((res) => {
  const body = res.data
  if (body && typeof body === 'object' && 'code' in body) {
    if (body.code !== 0) return Promise.reject(new Error(body.message || '请求失败'))
    return body.data
  }
  return body
}, (err) => {
  if (err.response?.status === 401) {
    try { sessionStorage.removeItem('yanwei-handoff') } catch { /* 清掉无效票，下次直开走演示人 */ }
  }
  const body = err.response?.data
  if (body && typeof body === 'object' && body.message) {
    return Promise.reject(new Error(body.message))
  }
  return Promise.reject(err)
})

export default http
