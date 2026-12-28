// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useMemo } from 'react'
import { useQuery } from 'react-query'
import { getPlugins, type EnterprisePresets, type MarketplacePluginItem, type MarketplacePluginListRequest } from '@/api/plugin'
import { resolvePluginIconUrl } from '@/utils/resolvePluginIconUrl'
import { isAgentAssetPluginType, isModeratedMarketAssetType } from '@/utils/pluginType'

export interface MarketPlugin {
  assetId: string
  assetType: string
  name: string
  displayName: string
  shortDesc: string
  detailDesc: string
  iconUri: string
  publisherId: string
  publisherName: string
  /** 发布者是否为官方（system_admin），后端标记位；渲染时据此显示 官方/Official */
  publisherOfficial: boolean
  tags: string[]
  certification: string
  runTime: string
  latestVersion: string
  /** 全部版本号（列表接口 all_versions） */
  allVersions: string[]
  viewCount: number
  installCount: number
  likeCount: number
  starCount: number
  reviewCount: number
  averageRating: number
  hotScore: number
  createTime?: number | null
  updateTime?: number | null
  /** 与后端 pin_order 一致；非空表示置顶 */
  pinOrder: number | null
  moderationStatus: 'APPROVED' | 'PENDING' | 'REJECTED'
  /** Git 且无 SKILL 声明版本时，与 latestVersion 对齐的行展示 commit 短码 */
  gitVersionDisplayAsCommit?: boolean
  resolvedCommitSha?: string | null
  declaredSkillVersion?: string | null
  storageMode?: string | null
  accessSource?: string | null
}

export interface UsePluginMarketConfigsParams {
  presets?: EnterprisePresets
  page: number
  pageSize: number
  searchKeyword?: string
  pluginType?: string
  pluginTypeExclude?: string
  /** 类别 ID（如 software-development / office-productivity） */
  categoryId?: string
  /** 逗号分隔多标签精确过滤（与后端 tags 参数一致） */
  tags?: string
  /** 标签匹配模式：all=同时包含全部，any=任一命中 */
  tagsMatch?: 'all' | 'any'
  orderBy?: MarketplacePluginListRequest['order_by']
  desc?: boolean
  /** 热门 tab 截断：只返回前 top_k 条（total 同步封顶） */
  topK?: number
}

export interface UsePluginMarketConfigsReturn {
  marketPlugins: MarketPlugin[]
  total: number
  page: number
  pageSize: number
  loading: boolean
  fetching: boolean
  /** keepPreviousData 过渡态：当前展示的是上一个查询条件的数据、新条件仍在加载 */
  isPreviousData: boolean
  error: string | null
  refreshMarketPlugins: () => Promise<unknown>
}

function firstString(...candidates: Array<string | null | undefined>): string {
  for (const c of candidates) {
    if (c != null && String(c).length > 0) return String(c)
  }
  return ''
}

function normalizeModerationStatus(raw: string | null | undefined): 'APPROVED' | 'PENDING' | 'REJECTED' {
  const u = (raw || 'APPROVED').toString().toUpperCase()
  if (u === 'PENDING' || u === 'REJECTED') return u
  return 'APPROVED'
}

// 后端用 publisher_official 标记 system_admin 发布的资产（publisher_name 本身原样下发，
// 避免与恰好叫 official/官方 的真实用户名冲突），这里按当前语言渲染为 官方/Official。
export function displayPublisherName(
  name: string | null | undefined,
  isOfficial: boolean | undefined,
  t: (key: string) => string,
): string {
  if (isOfficial) return t('plugins.publisher.official')
  return name || ''
}

function mapPlugin(item: MarketplacePluginItem): MarketPlugin {
  const accessSource = item.access_source || 'public'
  return {
    assetId: item.asset_id,
    assetType: item.asset_type,
    name: item.name,
    displayName: firstString(item.display_name, item.displayName) || item.name,
    shortDesc: firstString(item.short_desc, item.shortDesc),
    detailDesc: firstString(item.detail_desc, item.detailDesc),
    iconUri: resolvePluginIconUrl(item.icon_uri || ''),
    publisherId: item.publisher_id,
    publisherName: item.publisher_name,
    publisherOfficial: Boolean(item.publisher_official),
    tags: item.tags || [],
    certification: item.certification || '',
    runTime: firstString(item.plugin_type, item.run_time),
    latestVersion: isModeratedMarketAssetType(item.plugin_type)
      ? (accessSource === 'group' || accessSource === 'owner' || accessSource === 'admin'
        ? firstString(item.latest_version, item.public_latest_version)
        : firstString(item.public_latest_version, item.latest_version))
      : item.latest_version || '',
    allVersions: Array.isArray(item.all_versions) ? item.all_versions : [],
    viewCount: item.view_count,
    installCount: item.install_count,
    likeCount: item.like_count,
    starCount: item.star_count ?? 0,
    reviewCount: item.review_count,
    averageRating: item.average_rating,
    hotScore: item.hot_score ?? 0,
    createTime: item.create_time ?? item.createTime ?? null,
    updateTime: item.update_time ?? item.updateTime ?? null,
    pinOrder: item.pin_order ?? item.pinOrder ?? null,
    moderationStatus: normalizeModerationStatus(item.moderation_status),
    gitVersionDisplayAsCommit: Boolean(item.git_version_display_as_commit),
    resolvedCommitSha: item.resolved_commit_sha ?? null,
    declaredSkillVersion: item.declared_skill_version ?? null,
    storageMode: item.storage_mode ?? null,
    accessSource,
  }
}

export function usePluginMarketConfigs(params: UsePluginMarketConfigsParams): UsePluginMarketConfigsReturn {
  const presets = useMemo(() => {
    if (!params.presets || params.categoryId || params.tags) return []
    const keyword = (params.searchKeyword || '').trim().toLocaleLowerCase()
    return params.presets.items.filter(item => item.plugin_type === params.pluginType
      && [item.display_name, item.description].some(text => text.toLocaleLowerCase().includes(keyword)))
  }, [params.presets, params.categoryId, params.tags, params.searchKeyword, params.pluginType])
  const offset = (params.page - 1) * params.pageSize
  const first = Math.max(0, offset - presets.length)
  const firstPage = Math.floor(first / params.pageSize) + 1
  const request: MarketplacePluginListRequest = {
    page: firstPage,
    page_size: params.pageSize,
    search_keyword: params.searchKeyword || undefined,
    asset_type: isAgentAssetPluginType(params.pluginType) ? params.pluginType : undefined,
    plugin_type: params.pluginType || undefined,
    plugin_type_exclude: params.pluginTypeExclude || undefined,
    category_id: params.categoryId || undefined,
    tags: params.tags || undefined,
    tags_match: params.tags ? (params.tagsMatch ?? 'all') : undefined,
    order_by: params.orderBy ?? 'install_count',
    desc: params.desc ?? true,
    top_k: params.topK || undefined,
  }
  const start = first % params.pageSize
  const slots = params.pageSize - presets.slice(offset, offset + params.pageSize).length
  const query = useQuery(['plugins', 'enterprise-page', request, start, slots], async () => {
    const { data } = await getPlugins(request)
    const items = data.items.slice(start, start + slots)
    if (items.length < slots && first + items.length < data.total) {
      const next = await getPlugins({ ...request, page: firstPage + 1 })
      items.push(...next.data.items.slice(0, slots - items.length))
    }
    return { items, total: data.total }
  })
  const marketPlugins = useMemo(() => {
    const packages = (query.data?.items ?? []).map(mapPlugin)
      .filter(item => item.moderationStatus !== 'PENDING' && item.moderationStatus !== 'REJECTED')
      .map(item => ({ ...item, displayName: params.presets?.titles?.[item.assetId] || item.displayName }))
    const managed = presets.slice(offset, offset + params.pageSize).map(mapPlugin)
    return [...managed, ...packages]
  }, [offset, params.pageSize, params.presets, presets, query.data])

  return {
    marketPlugins,
    total: (query.data?.total ?? 0) + presets.length,
    page: params.page,
    pageSize: params.pageSize,
    loading: query.isLoading,
    fetching: query.isFetching,
    isPreviousData: query.isPreviousData,
    error: query.error instanceof Error ? query.error.message : null,
    refreshMarketPlugins: query.refetch,
  }
}
