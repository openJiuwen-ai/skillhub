import request from '@/utils/request.js'

export default {
  // 我的群组列表
  list({ scope, groupType, keyword, pageNum, pageSize } = {}, options = {}) {
    return request({
      ...options,
      url: '/groups',
      method: 'get',
      params: { scope, group_type: groupType || undefined, keyword: keyword || undefined, pageNum, pageSize }
    })
  },

  // 创建群组
  create({ name, description, groupType }) {
    return request({ url: '/groups/create', method: 'post', data: { name, description, groupType } })
  },

  // 群组详情
  detail({ groupId }, options = {}) {
    return request({ ...options, url: '/groups/' + encodeURIComponent(groupId), method: 'get' })
  },

  // 编辑群组
  update({ groupId, name, description, groupType }) {
    return request({ url: '/groups/update', method: 'post', data: { groupId, name, description, groupType } })
  },

  // 删除群组
  remove({ groupId }) {
    return request({ url: '/groups/delete', method: 'post', data: { groupId } })
  },

  // 访问密钥列表
  listKeys({ groupId }, options = {}) {
    return request({ ...options, url: '/groups/' + encodeURIComponent(groupId) + '/access-keys', method: 'get' })
  },

  // 生成访问密钥
  createKey({ groupId, name }) {
    return request({ url: '/groups/key/create', method: 'post', data: { groupId, name } })
  },

  // 删除访问密钥
  removeKey({ groupId, accessKeyId }) {
    return request({ url: '/groups/key/delete', method: 'post', data: { groupId, accessKeyId } })
  },

  // 访问密钥鉴权
  authenticateKey({ keyValue }, options = {}) {
    return request({
      ...options,
      url: '/groups/key/auth',
      method: 'get',
      headers: { 'X-Group-Key': keyValue }
    })
  }
}
