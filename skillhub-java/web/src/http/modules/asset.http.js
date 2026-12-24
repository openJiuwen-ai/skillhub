import qs from 'qs'
import request from '@/utils/request.js'

const assetPath = (id) => '/assets/' + encodeURIComponent(id)
const artifactPath = (id) => '/artifacts/' + encodeURIComponent(id)

function publicationForm(file, options) {
  const form = new FormData()
  if (file) form.append('file', file)
  for (const [key, value] of Object.entries(options)) {
    for (const item of Array.isArray(value) ? value : [value]) {
      if (item != null && item !== '') form.append(key, item)
    }
  }
  return form
}

export default {
  // 查询制品下载元数据
  artifactMeta({ id, versionId }, options = {}) {
    return request({ ...options, method: 'get', url: artifactPath(id) + '/meta', params: { versionId } })
  },

  // 下载制品接口
  download({ id, versionId }, options = {}) {
    return request({ ...options, method: 'get', url: artifactPath(id), params: { versionId, source: 'web' }, responseType: 'blob' })
  },

  // 下载流水分页查询
  listDownloads({ pageNum, pageSize } = {}, options = {}) {
    return request({ ...options, method: 'get', url: '/downloads', params: { pageNum, pageSize } })
  },

  // 版本包内文件清单查询接口
  files({ id, versionId }, options = {}) {
    return request({
      ...options, method: 'get', url: assetPath(id) + '/versions/' + encodeURIComponent(versionId) + '/files'
    })
  },

  // 资产包上传与发布
  publish({ file, assetId, versionId, visibility, categoryId, changelog, flowId }, options = {}) {
    return request({
      ...options, method: 'post', url: '/assets/create',
      data: publicationForm(file, { assetId, versionId, visibility, categoryId, changelog, flowId })
    })
  },

  // 资产包校验与解析管线
  inspect({ file, expectedName, expectedType }, options = {}) {
    return request({ ...options, method: 'post', url: '/assets/validate', data: publicationForm(file, { expectedName, expectedType }) })
  },

  // 资产向量与BM25索引重建
  rebuildIndex(data) {
    return request({ method: 'post', url: '/admin/search/rebuild', data })
  },

  // 资产详情查询
  detail({ id }, options = {}) {
    return request({ ...options, method: 'get', url: assetPath(id) })
  },

  // 资产版本列表
  versions({ id, pageNum, pageSize }, options = {}) {
    return request({ ...options, method: 'get', url: assetPath(id) + '/versions', params: { pageNum, pageSize } })
  },

  // 资产列表（公开资产 / 本人草稿 / 废弃资产）
  list({ lifecycle = 'published', categoryId, publisherName, assetType, tags, keyword, sort, pageNum, pageSize } = {}, options = {}) {
    return request({
      ...options, method: 'get', url: '/assets',
      params: { lifecycle, categoryId, publisherName, assetType, tags, keyword, sort, pageNum, pageSize },
      paramsSerializer: (params) => qs.stringify(params, { arrayFormat: 'repeat' })
    })
  },

  // 资产草稿保存
  saveDraft({ file, assetId, visibility, categoryId, changelog, tags }, options = {}) {
    return request({
      ...options, method: 'post', url: '/assets/draft/save', data: publicationForm(file, { assetId, visibility, categoryId, changelog, tags })
    })
  },

  // 版本下架/恢复
  changeVersion({ versionId, status }) {
    return request({ method: 'post', url: '/assets/version/lifecycle', data: { versionId, status } })
  },

  // 版本删除
  removeVersion({ versionId, confirmDeleteAsset }) {
    return request({ method: 'post', url: '/assets/version/delete', data: { versionId, confirmDeleteAsset } })
  },

  // 资产物理删除
  removeAsset({ assetId }) {
    return request({ method: 'post', url: '/assets/delete', data: { assetId } })
  },

  // 资产生命周期变更
  changeAsset({ assetId, status }) {
    return request({ method: 'post', url: '/assets/lifecycle', data: { assetId, status } })
  }
}
