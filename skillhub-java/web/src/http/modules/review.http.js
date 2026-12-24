import request from '@/utils/request.js'

export default {
  // 分页查询扫描服务列表
  scanServices({ pageNum, pageSize, name, method, enabled } = {}, options = {}) {
    return request({ ...options, url: '/admin/scan-endpoints', method: 'get', params: { pageNum, pageSize, name, method, enabled } })
  },

  // 保存扫描服务（新增或编辑）
  saveEndpoint({ id: endpointId, name, method, url, headersJson, bodyTemplate, timeoutSec, retryTimes, enabled }) {
    return request({
      url: '/admin/scan-endpoints/save',
      method: 'post',
      data: { endpointId, name: name.trim(), method, url: url.trim(), headersJson, bodyTemplate, timeoutSec, retryTimes, enabled }
    })
  },

  // 删除扫描服务
  removeEndpoint({ endpointIds }) {
    return request({ url: '/admin/scan-endpoints/delete', method: 'post', data: { endpointIds } })
  },

  // 分页查询审核流程列表
  flows({ pageNum, pageSize, flowName, enabled } = {}, options = {}) {
    return request({ ...options, url: '/admin/review-flows', method: 'get', params: { pageNum, pageSize, flowName, enabled } })
  },

  // 保存审核流程（新增或保存）
  saveFlow({ id: flowId, name: flowName, nodes }) {
    return request({
      url: '/admin/review-flows/save',
      method: 'post',
      data: {
        flowId,
        flowName: flowName.trim(),
        nodes: nodes.map(({ endpointId, enabled, blockOnFail }, index) => ({
          endpointId, sortNo: index + 1, enabled, blockOnFail
        }))
      }
    })
  },

  // 启停整条审核流程
  toggleFlow({ flowId, enabled }) {
    return request({ url: '/admin/review-flows/toggle', method: 'post', data: { flowId, enabled } })
  },

  // 删除审核流程
  removeFlow({ flowIds }) {
    return request({ url: '/admin/review-flows/delete', method: 'post', data: { flowIds } })
  },

  // 分页查询审核队列(待审核)
  list({ pageNum, pageSize, assetType, status, assetName, publisherName, submitStartTime, submitEndTime } = {}, options = {}) {
    return request({
      ...options, url: '/moderation/reviews', method: 'get',
      params: { pageNum, pageSize, assetType, status, assetName, publisherName, submitStartTime, submitEndTime }
    })
  },

  // 分页查询审核历史（通过/驳回）
  history(params, options = {}) {
    return request({ ...options, url: '/moderation/reviews/history', method: 'get', params })
  },

  // 查询审核详情
  detail({ reviewRecordId }, options = {}) {
    return request({ ...options, url: '/moderation/reviews/' + encodeURIComponent(reviewRecordId), method: 'get' })
  },

  // 查询扫描详情
  scanDetail({ scanId }, options = {}) {
    return request({ ...options, url: '/moderation/scans/' + encodeURIComponent(scanId), method: 'get' })
  },

  // 重试失败的扫描节点
  retryScan({ reviewRecordId, scanId }) {
    return request({ url: '/moderation/scans/retry', method: 'post', data: { reviewRecordId, scanId } })
  },

  // 人工审核决策
  decide({ reviewRecordId, decision, rejectReason }) {
    return request({ url: '/moderation/reviews/decide', method: 'post', data: { reviewRecordId, decision, rejectReason } })
  }
}
