export const ASSET_LIST_COLUMNS = [
  { title: '资产名称', key: 'name', width: 240, fixed: 'left' },
  { title: '类型', key: 'type', width: 125 },
  { title: '分类', dataIndex: 'categoryName', width: 130 },
  { title: '发布者', dataIndex: 'owner', width: 125 },
  { title: '可用版本', dataIndex: 'currentVersion', width: 110 },
  { title: '状态', key: 'status', width: 95 },
  { title: '更新时间', key: 'updatedAt', width: 165 }
]

// 按列宽计算可滚动宽度，让数据和骨架屏使用相同的表格布局。
export function assetListScroll(columns) {
  return { x: columns.reduce((width, column) => width + (column.width ?? 0), 0) }
}

// 将市场列表的返回字段转换为卡片和表格共用的数据。
export function marketAsset(row) {
  return {
    ...row,
    id: row.assetId,
    key: row.name,
    name: row.displayName || row.name,
    type: row.assetType,
    owner: row.publisherName || '—',
    currentVersion: row.version,
    updatedAt: row.updateTime,
    status: 'published',
    visibility: 'public'
  }
}

// 将草稿查询结果转换为资产表格记录。
export function draftAsset(row) {
  return { ...marketAsset(row), status: 'draft', visibility: row.visibility }
}

// 只使用市场返回的分类标识和名称。
export function assetCategories(records) {
  const names = new Map()
  for (const { categoryId, categoryName } of records) {
    if (categoryId && categoryName) names.set(categoryId, categoryName)
  }
  return Array.from(names, ([value, label]) => ({ value, label }))
}

export function fileSize(size) {
  if (typeof size !== 'number') return '—'
  if (size < 1024) return size + ' B'
  if (size < 1048576) return (size / 1024).toFixed(1) + ' KB'
  return (size / 1048576).toFixed(1) + ' MB'
}

// 按制品元数据校验下载长度与 SHA-256。
export async function verifyArtifact(blob, { size, sha256 }) {
  if (!(blob instanceof Blob) || blob.size !== size) throw new Error('下载文件大小与制品信息不一致，请重试')
  if (!sha256) return
  if (!globalThis.crypto?.subtle) throw new Error('当前页面不支持文件完整性校验')
  const hash = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  const actual = Array.from(new Uint8Array(hash), (byte) => byte.toString(16).padStart(2, '0')).join('')
  if (actual !== sha256.toLowerCase()) throw new Error('下载文件未通过完整性校验，请重试')
}
