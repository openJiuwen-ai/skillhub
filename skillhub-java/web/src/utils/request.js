import axios from 'axios'
import qs from 'qs'
import { message } from 'ant-design-vue'
import { getEnvConfig } from '../../env.config.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { unwrapResult } from '@/http/result.js'

const { apiBase, apiBaseURL } = getEnvConfig(import.meta.env)
const apiOrigin = new URL(apiBaseURL, window.location.origin).origin

const request = axios.create({
  baseURL: apiBaseURL,
  timeout: 300000,
  paramsSerializer: (params) => qs.stringify(params),
  withCredentials: true
})

request.interceptors.request.use((config) => {
  if (config.data != null && !(config.data instanceof FormData)) {
    config.headers.setContentType('application/json;charset=utf-8', false)
  }

  // 站内令牌只随已配置的 SkillHub API 请求发送。
  const destination = new URL(request.getUri(config), window.location.href)
  const isSkillHubApi = apiBase && destination.origin === apiOrigin &&
    destination.pathname.startsWith(apiBase + '/') &&
    !destination.pathname.startsWith(apiBase + '/auth/oauth/')
  if (isSkillHubApi && !config.headers.has('Authorization') && !config.headers.has('X-Group-Key')) {
    const { token } = useAuthStore()
    if (token) config.headers.set('Authorization', 'Bearer ' + token)
  }

  return config
})

/** 只清理实际被拒绝的站内令牌，保留后来登录的新会话。 */
function clearRejectedSession(response) {
  if (response?.status !== 401 && response?.data?.code !== 10002) return
  const authorization = response.config?.headers?.get('Authorization')
  if (!authorization) return
  const authStore = useAuthStore()
  if (authorization === 'Bearer ' + authStore.token) authStore.clearSession()
}

request.interceptors.response.use((response) => {
  if (response.config.responseType === 'blob') return response

  const data = response.data
  if (data != null && typeof data === 'object' && 'status' in data) {
    if (String(data.status) === '0') return data.data
    const reason = data.errMsg || '请求处理失败'
    if (!response.config.silentError) message.error(reason)
    throw new Error(reason)
  }

  try {
    return unwrapResult(response)
  } catch (error) {
    clearRejectedSession(response)
    if (!response.config.silentError) message.error(error.message)
    throw error
  }
}, (error) => {
  const reason = error.response?.data?.message || error.response?.data?.errMsg || error.message || '请求失败'
  clearRejectedSession(error.response)
  error.message = reason
  if (!error.config?.silentError) message.error(reason)
  return Promise.reject(error)
})

export default request
