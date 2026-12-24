import { defineStore } from 'pinia'
import { ref } from 'vue'
import AuthAPI from '@/http/modules/auth.http.js'

const sessionOptions = { silentError: true, timeout: 15000 }

export const useAuthStore = defineStore('skillhub-auth', () => {
  const token = ref('')
  const user = ref(null)
  const adminAccess = ref(null)
  let profileRequest
  let adminRequest

  /** 切换令牌时清除上一账号的身份与管理权限。 */
  function setToken(value) {
    if (token.value === value) return
    token.value = value
    user.value = null
    adminAccess.value = null
  }

  // 只清除当前浏览器会话，站内令牌从请求头和存储中移除。
  function clearSession() {
    setToken('')
  }

  /** 刷新页面时恢复当前用户，同一令牌只并发发出一次查询。 */
  function restoreUser() {
    if (!token.value || user.value) return Promise.resolve(user.value)
    if (profileRequest?.token === token.value) return profileRequest.result

    const currentToken = token.value
    const request = { token: currentToken, result: fetchUser(currentToken) }
    profileRequest = request
    return request.result
  }

  /** 从当前用户接口读取真实角色和权限码，忽略旧账号的在途响应。 */
  async function fetchUser(currentToken) {
    try {
      const profile = await AuthAPI.me({}, sessionOptions)
      if (token.value !== currentToken) return null
      const identity = profile?.user
      if (!identity?.userId || !profile.role) throw new Error('当前用户接口响应不完整')
      user.value = {
        ...identity,
        id: identity.userId,
        name: identity.name || identity.login,
        role: profile.role,
        permissions: Array.isArray(profile.permissions) ? profile.permissions : []
      }
      return user.value
    } catch (error) {
      if (token.value !== currentToken) return null
      throw error
    } finally {
      if (profileRequest?.token === currentToken) profileRequest = undefined
    }
  }

  // 管理菜单和直接访问管理路由共用后端判定。
  function checkAdminEntry() {
    if (!token.value || !user.value) return Promise.resolve(false)
    if (adminRequest?.token === token.value) return adminRequest.result

    const currentToken = token.value
    const request = { token: currentToken, result: fetchAdminAccess(currentToken) }
    adminRequest = request
    return request.result
  }

  /** 权限不足是正常结果，网络故障交由页面提示重试。 */
  async function fetchAdminAccess(currentToken) {
    try {
      const allowed = await AuthAPI.adminEntry({}, sessionOptions)
      if (token.value !== currentToken) return false
      adminAccess.value = allowed === true
      return adminAccess.value
    } catch (error) {
      if (token.value !== currentToken) return false
      if (error.response?.status === 403) {
        adminAccess.value = false
        return false
      }
      throw error
    } finally {
      if (adminRequest?.token === currentToken) adminRequest = undefined
    }
  }

  return { token, user, adminAccess, setToken, clearSession, restoreUser, checkAdminEntry }
}, {
  persist: { storage: sessionStorage, pick: ['token'] }
})
