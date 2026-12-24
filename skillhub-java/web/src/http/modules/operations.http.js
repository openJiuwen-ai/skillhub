import request from '@/utils/request.js'

export default {
  // 通知事件触发
  triggerNotification({ eventId, eventType, receiverIds, title, content }) {
    return request({
      url: '/notifications/trigger',
      method: 'post',
      data: { eventId, eventType, receiverIds, title, content }
    })
  },

  // 通知列表
  notifications({ unread, type, pageNum, pageSize }, options = {}) {
    return request({
      ...options,
      url: '/notifications',
      method: 'get',
      params: { unread: unread || undefined, type: type || undefined, pageNum, pageSize }
    })
  },

  // 标记当前账户的单条或全部通知为已读
  markNotificationsRead(data) {
    return request({ url: '/notifications/read', method: 'post', data, timeout: 10000 })
  },

  // 未读通知计数
  unread(_data = {}, options = {}) {
    return request({ ...options, url: '/notifications/unread-count', method: 'get' })
  },

  // 审计日志分页查询
  auditList({ objectType, objectId, operationType, status, operatorId, operatorName, source, keyword, from, to, pageNum, pageSize }, options = {}) {
    return request({
      ...options,
      url: '/audit/logs',
      method: 'get',
      params: {
        objectType: objectType || undefined, objectId: objectId || undefined,
        operationType: operationType || undefined, status: status || undefined,
        operatorId: operatorId || undefined, operatorName: operatorName || undefined,
        source: source || undefined, keyword: keyword || undefined,
        from: from || undefined, to: to || undefined, pageNum, pageSize
      }
    })
  },

  // 审计详情查询
  auditDetail({ auditId }, options = {}) {
    return request({ ...options, url: '/audit/logs/' + encodeURIComponent(auditId), method: 'get' })
  },

  // 统计概览
  statsOverview(_data = {}, options = {}) {
    return request({ ...options, url: '/stats/overview', method: 'get' })
  },

  // 统计趋势
  statsTrend({ range, from, to }, options = {}) {
    return request({ ...options, url: '/stats/trend', method: 'get', params: { range, from, to } })
  },

  // 统计 Top 查询
  statsTop({ dimension, limit, range, from, to }, options = {}) {
    return request({ ...options, url: '/stats/top', method: 'get', params: { dimension, limit, range, from, to } })
  },

  // 统计导出
  exportStats({ range, from, to, limit }) {
    return request({
      url: '/stats/export',
      method: 'get',
      params: { range, from, to, limit },
      headers: { Accept: 'text/csv' },
      responseType: 'blob'
    })
  },

  // 站点配置查询
  siteConfig(_data = {}, options = {}) {
    return request({ ...options, url: '/site/config', method: 'get' })
  },

  // 站点配置保存
  saveSiteConfig({ configKey, configValue }, options = {}) {
    return request({ ...options, url: '/admin/site/config', method: 'post', data: { configKey, configValue } })
  },

  // 定时任务状态查询
  schedulerTasks(_data = {}, options = {}) {
    return request({ ...options, url: '/admin/scheduler/tasks', method: 'get' })
  }
}
