const reviewLabels = {
  扫描中: 'scanning', 待审核: 'pending', 通过: 'approved', 驳回: 'rejected'
}

const scanLabels = {
  待执行: 'pending', 执行中: 'running', 完成: 'done', 失败: 'failed'
}

export const reviewQueueKey = Symbol('reviewQueue')

export function reviewStatus(value) {
  return reviewLabels[value] || (value || '').toLowerCase()
}

export function scanStatus(value) {
  return scanLabels[value] || (value || '').toLowerCase()
}

export function reviewRow(item) {
  return {
    ...item,
    id: item.reviewRecordId,
    name: item.assetName,
    status: reviewStatus(item.status),
    createdAt: item.submitTime ?? item.createTime,
    updatedAt: item.updateTime,
    decidedAt: item.reviewedAt
  }
}

/** 打开扫描服务页并恢复服务筛选及页码。 */
export function scanServicesLocation({ serviceSearch, serviceState, servicePage }) {
  return { name: 'system', query: { tab: 'endpoints', serviceSearch, serviceState, servicePage } }
}

export function scanEndpoint(endpoint) {
  return { ...endpoint, id: endpoint.endpointId }
}
