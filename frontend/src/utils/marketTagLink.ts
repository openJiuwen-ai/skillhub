// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { getAppAbsoluteUrl } from './appBasePath'
import { parseMarketTabType, type MarketTabPluginType } from './pluginType'

// 对齐 marketplace/plugins_market/validation/constants.py。超限时服务端可能截断标签，不能悄悄放宽筛选。
export function validMarketTags(tags: string[]): boolean {
  return tags.length <= 20 && Array.from(tags.join(',')).length <= 512
    && tags.every(tag => tag && !tag.normalize('NFKC').includes(',') && !tag.includes('\uFFFD'))
}

export function readMarketTags(params: URLSearchParams): string[] | null {
  const tags = [...new Set(params.getAll('tag').map(tag => tag.trim()))]
  if (!tags.length) return []
  if (params.getAll('type').length !== 1 || !parseMarketTabType(params.get('type'))) return null
  return validMarketTags(tags) ? tags : null
}

export function marketTagLink(type: MarketTabPluginType, tags: string[]): string {
  // 只分享类型和标签，不带当前页面的其他参数或片段。
  const params = new URLSearchParams({ type })
  for (const tag of tags) params.append('tag', tag)
  return getAppAbsoluteUrl('/?' + params)
}
