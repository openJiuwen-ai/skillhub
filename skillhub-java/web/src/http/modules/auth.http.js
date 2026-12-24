import request from '@/utils/request.js'

function getOAuthPath(provider, action) {
  return '/auth/oauth/' + encodeURIComponent(provider) + '/' + action
}

export default {
  // OAuth 授权跳转
  getOAuthAuthorizeUrl({ provider, redirectTo }) {
    if (!request.defaults.baseURL) throw new Error('请配置 SkillHub API 地址')
    const uri = request.getUri({ url: getOAuthPath(provider, 'start'), params: { redirect_to: redirectTo } })
    return new URL(uri, window.location.origin).href
  },

  // OAuth 会话换取
  exchangeOAuthSession({ provider, session }, options = {}) {
    return request({
      ...options,
      url: getOAuthPath(provider, 'session'),
      method: 'post',
      data: { session }
    })
  },

  // 当前用户查询
  me(_data = {}, options = {}) {
    return request({ ...options, url: '/auth/me', method: 'get' })
  },

  // 管理入口鉴权
  adminEntry(_data = {}, options = {}) {
    return request({ ...options, url: '/admin/entry', method: 'get' })
  },

  // 用户分页查询
  users({ keyword, role, status, pageNum, pageSize }, options = {}) {
    return request({
      ...options,
      url: '/admin/users',
      method: 'get',
      params: { keyword: keyword || undefined, role: role || undefined, status: status || undefined, pageNum, pageSize }
    })
  },

  // 用户角色变更
  updateUserRole({ userId, role }) {
    return request({ url: '/admin/users/role', method: 'post', data: { userId, role } })
  },

  // 用户停用/启用
  updateUserStatus({ userId, status }) {
    return request({ url: '/admin/users/status', method: 'post', data: { userId, status } })
  }
}
