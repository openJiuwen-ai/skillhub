// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { cloneElement, useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState, type ReactElement } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import {
  BarChart3,
  CalendarClock,
  CalendarPlus,
  ChevronLeft,
  ChevronRight,
  Cpu,
  Download,
  Eye,
  Flame,
  Heart,
  Info,
  LayoutGrid,
  MessageCircle,
  RefreshCw,
  ScrollText,
  Search,
  Sparkles,
  Star,
  Tag,
  ChevronDown,
  X,
  BookOpen,
  AlignLeft,
  BadgeCheck,
  Pin,
  User,
} from 'lucide-react'
import {
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  CircularProgress,
  FormControl,
  IconButton,
  InputLabel,
  MenuItem,
  Select,
  Tooltip,
  Typography,
} from '@mui/material'
import { useQuery, useQueryClient, type Query } from 'react-query'
import { pluginCardTooltipProps, pluginDetailHeaderTooltipProps } from '@/components/Common/pluginCardTooltip'
import { TAG_NEUTRAL, buildTagColorMap, TAG_MAX_VISIBLE, type TagColor } from '@/utils/tagColors'
import { PluginMarkdown } from '@/components/Common/PluginMarkdown'
import { AppHeader } from '@/components/Common/AppHeader'
import { usePublishDrawer } from '@/contexts/PublishDrawer'
import { Empty } from '@/components/Common/Empty'
import { TagSearchBox } from '@/components/Marketplace/TagSearchBox'
import { SelectedTagsBar } from '@/components/Marketplace/SelectedTagsBar'
import { readMarketTags, validMarketTags } from '@/utils/marketTagLink'
import { saveRecentTag } from '@/utils/recentTags'
import axios from 'axios'
import { pinyin } from 'pinyin-pro'
import {
  getPluginArtifactDownload,
  getPluginCategoryTotals,
  getPluginInteractionsBatch,
  getPluginTagOptions,
  getPluginVersionDetail,
  togglePluginInteract,
  type AssetInteractionState,
  type MarketplacePluginListResponse,
} from '@/api/plugin'
import { usePluginListQuery } from '@/api'
import { getSiteConfig } from '@/api/playground'
import { useGitCodeAuth } from '@/auth/GitCodeAuthContext'
import { setPostLoginRedirect } from '@/auth/postLoginRedirect'
import { usePluginMarketConfigs, displayPublisherName, type MarketPlugin } from '@/hooks/usePluginMarketConfigs'
import { useMediaQuery } from '@/hooks/useMediaQuery'
import {
  formatMarketSkillVersionLabel,
  marketSkillVersionFilenameSegment,
} from '@/utils/formatSkillVersionLabel'
import {
  assetDetailPath,
  getPrimarySkillPluginType,
  isAgentAssetPluginType,
  parseMarketTabType,
  type MarketTabPluginType,
} from '@/utils/pluginType'

const MARKETPLACE_ACTIVE_TYPE_KEY = 'skillhub.marketplace.activeType'

function isCanceledRequest(err: unknown): boolean {
  if (axios.isCancel(err)) return true
  if (!axios.isAxiosError(err)) return false
  return err.code === 'ERR_CANCELED' || err.name === 'CanceledError'
}

async function triggerPluginFileDownload(url: string, filename: string): Promise<void> {
  // 下载触发器：只保留两种对 CSP 与 OBS CORS 均鲁棒的路径。
  //
  // 背景（测试环境主页面下载全灭的根因）：OBS 桶未配置 CORS（preflight 403），
  // fetch-blob 主路径从未可用；隐藏 iframe 降级路径曾长期兜底，但 !351 给前端
  // nginx 加了 CSP `default-src 'self'`（无 frame-src）后 iframe 加载跨域 OBS 被
  // 静默拦截，且 iframe 失败不抛异常、函数已 return，末段锚点兜底永远不可达。
  // 详情页用 `<a target=_blank>` 导航（CSP/CORS 均不约束导航）从未受影响。
  //
  // 现顺序：
  // 1) fetch-blob：OBS 配好 CORS（AllowedOrigin + GET）后可用，跨域响应头
  //    `Content-Disposition` 仍由服务端签名 URL 自带，可自定义文件名；
  // 2) 锚点新标签导航：与详情页同款，对未配 CORS 的桶立即生效。
  try {
    const res = await fetch(url, { mode: 'cors', credentials: 'omit' })
    if (res.ok) {
      const blob = await res.blob()
      const objUrl = URL.createObjectURL(blob)
      try {
        const a = document.createElement('a')
        a.href = objUrl
        a.download = filename
        a.rel = 'noopener'
        document.body.appendChild(a)
        a.click()
        document.body.removeChild(a)
      } finally {
        URL.revokeObjectURL(objUrl)
      }
      return
    }
  } catch {
  }

  const a = document.createElement('a')
  a.href = url
  a.target = '_blank'
  a.rel = 'noopener noreferrer'
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
}

// 市场列表查询识别：key 形如 ['plugins', request 对象, ...]，用于把
// category-totals / tag-options 等同前缀异形缓存排除在写入与取消之外。
function isMarketListQuery(query: Query): boolean {
  return (
    Array.isArray(query.queryKey) &&
    query.queryKey[0] === 'plugins' &&
    typeof query.queryKey[1] === 'object' &&
    query.queryKey[1] !== null
  )
}

// 下载量排序的市场列表（usePluginMarketConfigs 默认 order_by=install_count）：
// 下载计数变化后这类查询需要静默纠序，其他排序（热门等）不受影响。
function isInstallCountOrdered(query: Query): boolean {
  return (
    isMarketListQuery(query) &&
    (query.queryKey[1] as { order_by?: string }).order_by === 'install_count'
  )
}

const PLUGIN_INTRO_DISPLAY_MAX = 120

type ViewMode = 'grid' | 'list'

function SkillHubGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <rect x="4.5" y="6" width="15" height="12" rx="4" stroke="currentColor" strokeWidth="1.8" />
      <path d="M9 9.5h6" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" />
      <path d="M9 12h6" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" />
      <path d="M9.8 14.5h4.4" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" />
    </svg>
  )
}

function SwarmHubGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <circle cx="8" cy="8" r="2.2" stroke="currentColor" strokeWidth="1.7" />
      <circle cx="16" cy="8" r="2.2" stroke="currentColor" strokeWidth="1.7" />
      <circle cx="12" cy="15.5" r="2.4" stroke="currentColor" strokeWidth="1.7" />
      <path d="M9.9 9.2 10.8 10.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <path d="M14.1 9.2 13.2 10.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <path d="M10 13.8h4" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
    </svg>
  )
}

type SkillTypeTab = MarketTabPluginType

function getMarketTypeFromSearchParams(searchParams: URLSearchParams): SkillTypeTab | null {
  return parseMarketTabType(searchParams.get('type'))
}

function AgentPluginGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <rect x="5" y="7" width="14" height="11" rx="2.5" stroke="currentColor" strokeWidth="1.7" />
      <path d="M9 7V5.5a3 3 0 0 1 6 0V7" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <circle cx="9.5" cy="12.5" r="1.1" fill="currentColor" />
      <circle cx="14.5" cy="12.5" r="1.1" fill="currentColor" />
    </svg>
  )
}

function AgentTemplateGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <rect x="4.5" y="5" width="15" height="14" rx="2.5" stroke="currentColor" strokeWidth="1.7" />
      <path d="M8 9h8M8 12.5h8M8 16h5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
    </svg>
  )
}

function AgentGroupGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <circle cx="9" cy="9.2" r="2.3" stroke="currentColor" strokeWidth="1.7" />
      <path d="M5 17.2c.5-2.3 2.1-3.5 4-3.5s3.5 1.2 4 3.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <circle cx="15.4" cy="9.5" r="2" stroke="currentColor" strokeWidth="1.7" />
      <path d="M12.6 17.2c.5-1.8 1.8-2.8 3.3-2.8 1.5 0 2.9 1 3.4 2.8" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
    </svg>
  )
}

function AgentMcpGlyph({ className = '' }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" className={className} aria-hidden="true">
      <circle cx="12" cy="12" r="3" stroke="currentColor" strokeWidth="1.7" />
      <path d="M12 5v2.2M12 16.8V19M5 12h2.2M16.8 12H19" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <path d="M7.05 7.05l1.56 1.56M15.39 15.39l1.56 1.56M16.95 7.05l-1.56 1.56M8.61 15.39l-1.56 1.56" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
    </svg>
  )
}

type CategoryKey =
  | 'hot'
  | 'newest'
  | 'all'
  | 'featured'
  | 'software-development'
  | 'office-productivity'
  | 'content-creation'
  | 'multimodal-media'
  | 'data-science-research'
  | 'compliance-legal'
  | 'lifestyle-health'
  | 'finance-wealth'

function truncatePluginIntro(
  text: string,
  maxChars: number,
): { display: string; full: string; truncated: boolean } {
  const full = text
  const chars = [...full]
  if (chars.length <= maxChars) {
    return { display: full, full, truncated: false }
  }
  return { display: `${chars.slice(0, maxChars).join('')}...`, full, truncated: true }
}

const AVATAR_PALETTE = [
  { bg: 'linear-gradient(135deg, #EBF7FF, #C2E4FF)', color: '#1E54F9', shadow: '0 2px 15px rgba(30,84,249,0.25)' },
  { bg: 'linear-gradient(135deg, #FFF0F5, #FFD2E1)', color: '#E04379', shadow: '0 2px 15px rgba(224,67,121,0.25)' },
  { bg: 'linear-gradient(135deg, #F5F0FF, #E6DAFF)', color: '#7C3AED', shadow: '0 2px 15px rgba(124,58,237,0.25)' },
  { bg: 'linear-gradient(135deg, #F0FFD9, #D5FFB9)', color: '#2D8B4E', shadow: '0 2px 15px rgba(45,139,78,0.25)' },
  { bg: 'linear-gradient(135deg, #FFF3E8, #FFE1C5)', color: '#D97706', shadow: '0 2px 15px rgba(217,119,6,0.25)' },
  { bg: 'linear-gradient(135deg, #E5FFF6, #B1F5E0)', color: '#0891B2', shadow: '0 2px 15px rgba(8,145,178,0.25)' },
]

const HAN_SCRIPT_RE = /\p{Script=Han}/u
const PINYIN_AVATAR_OPTS = { toneType: 'none' as const, type: 'string' as const }

function getStandardPinyinInitial(ch: string): string {
  const initial = pinyin(ch, { ...PINYIN_AVATAR_OPTS, pattern: 'initial' }).trim()
  if (initial) return initial.toUpperCase()
  const head = pinyin(ch, { ...PINYIN_AVATAR_OPTS, pattern: 'first' }).trim()
  if (head) return head.charAt(0).toUpperCase()
  return ''
}

function getPluginAvatarChar(displayName: string): string {
  const trimmed = displayName.trim()
  if (!trimmed) return ''
  const first = [...trimmed][0]
  if (!first) return ''
  if (/^[a-z]$/i.test(first)) return first.toUpperCase()
  if (HAN_SCRIPT_RE.test(first)) return getStandardPinyinInitial(first)
  return first
}

function paletteIndexForChar(ch: string): number {
  let h = 0
  for (let i = 0; i < ch.length; i += 1) h = (h * 31 + ch.charCodeAt(i)) | 0
  return Math.abs(h) % AVATAR_PALETTE.length
}

function hasPluginIconSrc(icon: string | undefined): boolean {
  if (typeof icon !== 'string' || !icon.trim()) return false
  const t = icon.trim()
  if (t.startsWith('http://') || t.startsWith('https://')) return true
  if (t.startsWith('/') && !t.startsWith('//')) return true
  if (t.startsWith('data:image/')) return true
  if (t.startsWith('blob:')) return true
  return t.includes('.')
}

function isPluginIconNaturalSizeOk(img: HTMLImageElement): boolean {
  const w = img.naturalWidth
  const h = img.naturalHeight
  return w >= 2 && h >= 2
}

function PluginAvatar({ iconUri, displayName }: { iconUri?: string; displayName: string }) {
  const ch = getPluginAvatarChar(displayName)
  const palette = ch === '' ? AVATAR_PALETTE[0] : AVATAR_PALETTE[paletteIndexForChar(ch)] ?? AVATAR_PALETTE[0]
  const [iconShown, setIconShown] = useState(false)
  const shouldTryIcon = hasPluginIconSrc(iconUri)

  useEffect(() => {
    setIconShown(false)
  }, [iconUri])

  const handleImgLoad = useCallback((e: React.SyntheticEvent<HTMLImageElement>) => {
    setIconShown(isPluginIconNaturalSizeOk(e.currentTarget))
  }, [])

  const handleImgError = useCallback(() => {
    setIconShown(false)
  }, [])

  return (
    <div
      className={`relative flex h-12 w-12 min-w-12 items-center justify-center overflow-hidden rounded-[12px] px-0.5 font-semibold leading-[22px] shadow-none ${ch.length > 1 ? 'text-lg' : 'text-[24px]'}`}
      style={{ background: palette.bg, color: palette.color }}
    >
      <span style={{ opacity: iconShown ? 0 : 1 }}>{ch || '?'}</span>
      {shouldTryIcon && (
        <img
          key={iconUri}
          src={iconUri}
          alt=""
          className="absolute inset-0 h-full w-full rounded-[15px] object-cover"
          style={{ display: iconShown ? 'block' : 'none' }}
          onLoad={handleImgLoad}
          onError={handleImgError}
        />
      )}
    </div>
  )
}

const SPECIAL_CATEGORY_KEYS = ['hot', 'newest', 'all', 'featured'] as const

const CATEGORY_KEYS: CategoryKey[] = [
  'hot',
  'newest',
  'all',
  'featured',
  'software-development',
  'office-productivity',
  'content-creation',
  'multimodal-media',
  'data-science-research',
  'compliance-legal',
  'lifestyle-health',
  'finance-wealth',
]

function isSpecialCategoryKey(k: CategoryKey): k is (typeof SPECIAL_CATEGORY_KEYS)[number] {
  return (SPECIAL_CATEGORY_KEYS as readonly string[]).includes(k)
}

function isConcreteCategoryKey(k: CategoryKey): k is Exclude<CategoryKey, (typeof SPECIAL_CATEGORY_KEYS)[number]> {
  return !isSpecialCategoryKey(k)
}

const CONCRETE_CATEGORY_KEYS = CATEGORY_KEYS.filter(isConcreteCategoryKey)

function CategoryIcon({ category, active }: { category: CategoryKey; active: boolean }) {
  const gradientId = useId()

  if (active) {
    if (category === 'hot') {
      return (
        <svg className="h-5 w-5" viewBox="0 0 20 20" aria-hidden="true">
          <defs>
            <linearGradient id={gradientId} x1="3" y1="3" x2="17" y2="17" gradientUnits="userSpaceOnUse">
              <stop stopColor="#1767F7" />
              <stop offset="1" stopColor="#902BFA" />
            </linearGradient>
          </defs>
          <path fill={`url(#${gradientId})`} d="M10.2 1.65c.46 3.14 2.95 4.78 4.15 6.4 1.15 1.55 1.7 3.08 1.7 4.8a6.05 6.05 0 0 1-12.1 0c0-1.9.67-3.6 1.94-4.94.23 1.55.95 2.44 1.96 2.92-.18-2.84.67-5.83 2.35-9.18Z" />
          <path fill="#EFF3FF" d="M10.16 7.5c.62 1.53 1.83 2.47 1.83 4.22a2.98 2.98 0 0 1-5.95.03c0-.85.32-1.68.9-2.34.4.8.93 1.12 1.42 1.21.55-.75.78-1.78 1.8-3.12Z" />
        </svg>
      )
    }

    return (
      <>
        <svg className="absolute h-0 w-0 overflow-hidden" aria-hidden="true">
          <defs>
            <linearGradient id={gradientId} x1="3" y1="3" x2="17" y2="17" gradientUnits="userSpaceOnUse">
              <stop stopColor="#1767F7" />
              <stop offset="1" stopColor="#902BFA" />
            </linearGradient>
          </defs>
        </svg>
        {cloneElement(CATEGORY_ICONS[category] as ReactElement<{ className?: string; fill?: string; stroke?: string; strokeWidth?: number }>, {
          className: 'h-5 w-5',
          fill: 'none',
          stroke: `url(#${gradientId})`,
          strokeWidth: 2.35,
        })}
      </>
    )
  }

  return <span className="text-[#191919]">{CATEGORY_ICONS[category]}</span>
}

const CATEGORY_ICONS: Record<CategoryKey, React.ReactNode> = {
  hot: <Flame className="h-5 w-5" />,
  newest: <Sparkles className="h-5 w-5" />,
  all: <LayoutGrid className="h-5 w-5" />,
  featured: <Star className="h-5 w-5" />,
  'software-development': <Cpu className="h-5 w-5" />,
  'office-productivity': <AlignLeft className="h-5 w-5" />,
  'content-creation': <BookOpen className="h-5 w-5" />,
  'multimodal-media': <Search className="h-5 w-5" />,
  'data-science-research': <BarChart3 className="h-5 w-5" />,
  'compliance-legal': <Heart className="h-5 w-5" />,
  'lifestyle-health': <MessageCircle className="h-5 w-5" />,
  'finance-wealth': <ScrollText className="h-5 w-5" />,
}

function formatPluginDateTime(ts: number | null | undefined, locale: string): string {
  if (ts == null || ts === 0) return '-'
  const ms = ts > 1_000_000_000_000 ? ts : ts * 1000
  return new Date(ms).toLocaleString(locale.startsWith('zh') ? 'zh-CN' : 'en-US', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

function SkeletonCard() {
  return (
    <div className="animate-pulse rounded-[16px] border border-[#E6E6E6] bg-white p-6">
      <div className="mb-4 flex items-start gap-4">
        <div className="h-12 w-12 shrink-0 rounded-[12px] bg-slate-100" />
        <div className="flex-1 space-y-2 pt-1">
          <div className="h-4 w-3/4 rounded bg-slate-200" />
          <div className="h-3 w-1/2 rounded bg-slate-200" />
        </div>
      </div>
      <div className="mb-5 space-y-2">
        <div className="h-3 rounded bg-slate-200" />
        <div className="h-3 w-5/6 rounded bg-slate-200" />
      </div>
      <div className="flex items-center justify-between">
        <div className="h-3 w-1/3 rounded bg-slate-200" />
        <div className="h-8 w-20 rounded-full bg-slate-200" />
      </div>
    </div>
  )
}

function SkeletonRow() {
  return (
    <div className="animate-pulse rounded-[16px] border border-[#E6E6E6] bg-white px-8 py-6">
      <div className="flex items-center gap-4">
        <div className="h-12 w-12 rounded-[12px] bg-slate-100" />
        <div className="flex-1 space-y-2">
          <div className="h-4 w-48 rounded bg-slate-200" />
          <div className="h-3 w-full max-w-[560px] rounded bg-slate-200" />
        </div>
        <div className="hidden h-9 w-24 rounded-full bg-slate-200 md:block" />
      </div>
    </div>
  )
}

function RefetchGridOverlay() {
  return (
    <div className="pointer-events-none absolute inset-0 z-10 rounded-[16px] bg-white/45 backdrop-blur-[1px]">
      <div className="grid h-full grid-cols-1 gap-4 p-0 md:grid-cols-2 xl:grid-cols-3">
        {Array.from({ length: 6 }).map((_, i) => (
          <div
            key={i}
            className="animate-pulse rounded-[16px] border border-[#E6E6E6] bg-white/70 p-6"
          >
            <div className="mb-4 flex items-start gap-4">
              <div className="h-12 w-12 shrink-0 rounded-[12px] bg-slate-100/80" />
              <div className="flex-1 space-y-2 pt-1">
                <div className="h-4 w-3/4 rounded bg-white/80" />
                <div className="h-3 w-1/2 rounded bg-white/80" />
              </div>
            </div>
            <div className="mb-5 space-y-2">
              <div className="h-3 rounded bg-white/80" />
              <div className="h-3 w-5/6 rounded bg-white/80" />
            </div>
            <div className="flex items-center justify-between">
              <div className="h-3 w-1/3 rounded bg-white/80" />
              <div className="h-8 w-20 rounded-full bg-white/80" />
            </div>
          </div>
        ))}
      </div>
    </div>
  )
}

function RefetchListOverlay() {
  return (
    <div className="pointer-events-none absolute inset-0 z-10 rounded-[16px] bg-white/45 backdrop-blur-[1px]">
      <div className="space-y-3 p-0">
        {Array.from({ length: 6 }).map((_, i) => (
          <div
            key={i}
            className="animate-pulse rounded-[16px] border border-[#E6E6E6] bg-white/70 px-8 py-6"
          >
            <div className="flex items-center gap-4">
              <div className="h-12 w-12 rounded-[12px] bg-slate-100/80" />
              <div className="flex-1 space-y-2">
                <div className="h-4 w-48 rounded bg-white/80" />
                <div className="h-3 w-full max-w-[560px] rounded bg-white/80" />
              </div>
              <div className="hidden h-9 w-24 rounded-full bg-white/80 md:block" />
            </div>
          </div>
        ))}
      </div>
    </div>
  )
}

function DetailPluginTags({ tags, tagColorMap }: { tags: string[]; tagColorMap: Map<string, TagColor> }) {
  const list = tags ?? []
  if (list.length === 0) return null
  const visible = list.slice(0, TAG_MAX_VISIBLE)
  const hidden = list.slice(TAG_MAX_VISIBLE)
  return (
    <div className="flex min-w-0 flex-wrap items-center gap-1.5">
      {visible.map((tag) => {
        const c = tagColorMap.get(tag) ?? TAG_NEUTRAL
        return (
          <span
            key={tag}
            className="shrink-0 rounded-[3px] border border-black/5 px-1.5 py-0.5 text-[12px] font-normal leading-[18px]"
            style={{ backgroundColor: c.bg, color: c.fg }}
          >
            {tag}
          </span>
        )
      })}
      {hidden.length > 0 && (
        <Tooltip {...pluginCardTooltipProps} title={hidden.join(' · ')}>
          <span className="shrink-0 cursor-default rounded-[3px] border border-gray-300/80 bg-gray-200 px-1.5 py-0.5 text-[12px] font-normal leading-[18px] text-gray-700">
            +{hidden.length}
          </span>
        </Tooltip>
      )}
    </div>
  )
}

// 网格卡 meta 行：单行恒定 = 发布者（弹性）+ 标签（自适应）+ 可选 "+N"。
// 标签用隐藏量测层按真实宽度贪心取最多（≤ TAG_MAX_VISIBLE 个，且整段总宽 ≤ CARD_META_TAGS_AREA_MAX）；
// "+N" 汇总 chip 可选：放得下才显示，放不下就让位（隐藏标签明细在详情页可见）。
// 发布者是行内唯一弹性项（min-w-0），空间不足时被压缩出省略号，但不低于 CARD_META_PUBLISHER_FLOOR；
// 版本号不在本行（固定在标题行右端，见网格卡 JSX）。
const CARD_META_GAP_PX = 6 // 与 gap-1.5 对应
const CARD_META_PUBLISHER_FLOOR = 56 // 发布者最低保留宽度（px），保证作者始终可见
const CARD_META_TAGS_AREA_MAX = 190 // 标签区（含 "+N"）总宽上限（px）：约束标签栏总长，保留行尾留白

function CardMetaLine({
  publisherName,
  publisherOfficial,
  tags,
  tagColorMap,
  t,
}: {
  publisherName?: string
  publisherOfficial?: boolean
  tags: string[]
  tagColorMap: Map<string, TagColor>
  t: (key: string) => string
}) {
  const list = tags ?? []
  const hasPub = !!publisherName
  const rowRef = useRef<HTMLDivElement | null>(null)
  const measureRef = useRef<HTMLDivElement | null>(null)
  const [rowWidth, setRowWidth] = useState(0)
  const [fit, setFit] = useState(() => ({ count: Math.min(list.length, TAG_MAX_VISIBLE), chip: true }))

  useLayoutEffect(() => {
    const el = rowRef.current
    if (!el) return
    const update = () => setRowWidth(el.clientWidth)
    update()
    if (typeof ResizeObserver === 'undefined') {
      window.addEventListener('resize', update)
      return () => window.removeEventListener('resize', update)
    }
    const ro = new ResizeObserver(update)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  useLayoutEffect(() => {
    const layer = measureRef.current
    if (!layer || rowWidth <= 0) return
    // 量测层子节点用 data-m 标记类型，按类取宽，避免条件渲染导致的位置错位
    const tagWs = [...layer.querySelectorAll<HTMLElement>('[data-m="tag"]')].map(el => el.offsetWidth)
    const pubW = layer.querySelector<HTMLElement>('[data-m="pub"]')?.offsetWidth ?? 0
    const chipW = layer.querySelector<HTMLElement>('[data-m="chip"]')?.offsetWidth ?? 0
    let fitK = 0
    let fitChip = false
    // 作者右额外间距 mr-1.5（6px）：行 gap 只覆盖 flex 子项之间，作者自身 margin 不在其中，
    // 不计入预算会让边界宽度下末位标签/"+N"溢出被裁切（行容器 overflow-hidden）。
    const pubMargin = hasPub ? CARD_META_GAP_PX : 0
    const pubNeed = hasPub ? Math.min(pubW, CARD_META_PUBLISHER_FLOOR) + pubMargin : 0
    for (let k = list.length; k >= 0; k--) {
      const tagsW = tagWs.slice(0, k).reduce((acc, w) => acc + w, 0)
      const chipNeeded = list.length > 0 && k < list.length
      // 候选 1：带 "+N" 汇总（提示还有隐藏标签）；标签区总宽超上限则放弃
      if (chipNeeded) {
        const segChip = tagsW + chipW + CARD_META_GAP_PX * k
        if (segChip <= CARD_META_TAGS_AREA_MAX && segChip + CARD_META_GAP_PX <= rowWidth - pubNeed) {
          fitK = k
          fitChip = true
          break
        }
      }
      // 候选 2：不带 "+N"（k 取满时无隐藏标签；或放不下汇总芯片时不显示）
      const segBare = tagsW + CARD_META_GAP_PX * Math.max(0, k - 1)
      if (segBare <= CARD_META_TAGS_AREA_MAX && segBare + CARD_META_GAP_PX <= rowWidth - pubNeed) {
        fitK = k
        fitChip = false
        break
      }
    }
    setFit({ count: fitK, chip: fitChip })
  }, [rowWidth, publisherName, list])

  // 真实行：发布者是唯一弹性项（min-w-0），空间不足时被压缩出省略号；
  // 量测层：shrink-0 保证量到自然宽度。作者为纯文本署名（无底色圆角），与彩色标签 chip
  // 用样式区分分组；作者→首个标签 12px（mr-1.5 + 行 gap 6px），标签间 6px。
  const publisherNode = (measure: boolean) =>
    hasPub ? (
      <span
        data-m="pub"
        title={measure ? undefined : publisherName}
        className={`inline-flex ${measure ? 'shrink-0' : 'min-w-0'} mr-1.5 items-center gap-0.5 truncate text-[12px] font-normal leading-[18px] text-[#595959]`}
      >
        <User className="h-3 w-3 shrink-0 text-[#7B7B7B]" />
        <span className="truncate">{publisherName}</span>
        {publisherOfficial && (
          <BadgeCheck
            className="h-3 w-3 shrink-0 text-[#344DFA]"
            aria-label={t('plugins.publisher.officialBadgeAria')}
          />
        )}
      </span>
    ) : null
  const tagNode = (tag: string) => {
    const c = tagColorMap.get(tag) ?? TAG_NEUTRAL
    return (
      <span
        key={tag}
        data-m="tag"
        className="max-w-[120px] shrink-0 truncate rounded-[3px] border border-black/5 px-1.5 py-0.5 text-[12px] font-normal leading-[18px]"
        style={{ backgroundColor: c.bg, color: c.fg }}
      >
        {tag}
      </span>
    )
  }
  const chipNode = (hiddenCount: number, hiddenTags: string[]) => (
    <Tooltip {...pluginCardTooltipProps} title={hiddenTags.join(' · ')}>
      <span data-m="chip" className="shrink-0 rounded-[3px] border border-gray-300/80 bg-gray-200 px-1.5 py-0.5 text-[12px] font-normal leading-[18px] text-gray-700">
        +{hiddenCount}
      </span>
    </Tooltip>
  )
  const visibleTags = list.slice(0, fit.count)
  const hiddenTags = list.slice(fit.count)

  return (
    <div ref={rowRef} className="relative mt-2 flex min-w-0 items-center gap-1.5 overflow-hidden">
      {publisherNode(false)}
      {visibleTags.map(tag => tagNode(tag))}
      {fit.chip && hiddenTags.length > 0 && chipNode(hiddenTags.length, hiddenTags)}
      {/* 量测层：渲染完整集合，与真实行同构，仅供宽度计算 */}
      <div
        ref={measureRef}
        aria-hidden
        className="invisible pointer-events-none absolute left-0 top-0 flex items-center gap-1.5 whitespace-nowrap"
        style={{ width: rowWidth > 0 ? rowWidth : undefined }}
      >
        {publisherNode(true)}
        {list.map(tag => tagNode(tag))}
        {list.length > 0 && chipNode(list.length, list)}
      </div>
    </div>
  )
}

const PAGE_SIZE_OPTIONS = [12, 24, 48]
const MODEL_ACCESS_NOTICE_DISMISSED_KEY = 'marketplace_model_access_notice_dismissed_version1'

function ViewModeIcon({ mode }: { mode: ViewMode }) {
  return mode === 'grid' ? (
    <svg className="h-4 w-4" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="1.5" y="1.5" width="5" height="5" rx="1" stroke="currentColor" strokeWidth="1.5" />
      <rect x="9.5" y="1.5" width="5" height="5" rx="1" stroke="currentColor" strokeWidth="1.5" />
      <rect x="1.5" y="9.5" width="5" height="5" rx="1" stroke="currentColor" strokeWidth="1.5" />
      <rect x="9.5" y="9.5" width="5" height="5" rx="1" stroke="currentColor" strokeWidth="1.5" />
    </svg>
  ) : (
    <svg className="h-4 w-4" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="2.25" cy="3" r="1" fill="currentColor" />
      <circle cx="2.25" cy="8" r="1" fill="currentColor" />
      <circle cx="2.25" cy="13" r="1" fill="currentColor" />
      <path d="M5 3h9M5 8h9M5 13h9" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
    </svg>
  )
}

function ViewToggle({ value, onChange, t }: { value: ViewMode; onChange: (mode: ViewMode) => void; t: (key: string) => string }) {
  const modes: ViewMode[] = ['grid', 'list']

  return (
    <div className="grid h-7 w-16 grid-cols-2 overflow-hidden rounded-[8px] bg-[#E5E5E5] p-px">
      {modes.map(mode => {
        const active = value === mode
        const label = t(`plugins.viewMode.${mode}`)
        return (
          <button
            key={mode}
            type="button"
            onClick={() => onChange(mode)}
            aria-label={label}
            aria-pressed={active}
            title={label}
            className={`inline-flex h-full w-full items-center justify-center transition-colors ${
              active ? 'rounded-[7px] border-2 border-transparent text-[#344DFA]' : 'bg-white text-[#1F1F1F] hover:bg-[#FAFAFA]'
            }`}
            style={
              active
                ? {
                    background:
                      'linear-gradient(#FFFFFF, #FFFFFF) padding-box, linear-gradient(135deg, #1767F7 0%, #902BFA 100%) border-box',
                  }
                : undefined
            }
          >
            <ViewModeIcon mode={mode} />
          </button>
        )
      })}
    </div>
  )
}

export default function PluginMarketPage() {
  const { t } = useTranslation()
  const [params] = useSearchParams()
  const tags = useMemo(() => readMarketTags(params), [params])
  if (!tags) {
    return (
      <main className="mx-auto max-w-xl px-4 py-16 text-center">
        <p role="alert">{t('marketTagLink.invalid')}</p>
        <Link className="mt-3 inline-block text-[#1E54F9]" to="/">{t('marketTagLink.reset')}</Link>
      </main>
    )
  }
  return <MarketBrowser sharedTags={tags} />
}

function MarketBrowser({ sharedTags }: { sharedTags: string[] }) {
  const { t, i18n } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [searchParams, setSearchParams] = useSearchParams()
  const { user, isAuthenticated } = useGitCodeAuth()
  const [searchInput, setSearchInput] = useState('')
  const [searchKeyword, setSearchKeyword] = useState('')
  // 仅显式复制时把标签放进链接。编辑共享筛选后移除旧参数，后续勾选只保存在本页。
  const [localTags, setLocalTags] = useState<string[]>([])
  const selectedTags = sharedTags.length ? sharedTags : localTags
  // 左栏视图：分类 / 标签 二选一。切换即互斥--切到分类清已选标签，
  // 切到标签清分类回 all。标签与分类都是「浏览态导航」，同一时刻只一个生效。
  const [sidebarView, setSidebarView] = useState<'category' | 'tag'>(selectedTags.length ? 'tag' : 'category')
  const [viewMode, setViewMode] = useState<ViewMode>('grid')
  const [noticeDismissed, setNoticeDismissed] = useState<boolean>(() => {
    if (typeof window === 'undefined') return false
    try {
      return window.localStorage.getItem(MODEL_ACCESS_NOTICE_DISMISSED_KEY) === '1'
    } catch {
      return false
    }
  })
  const dismissModelAccessNotice = useCallback(() => {
    setNoticeDismissed(true)
    try {
      window.localStorage.setItem(MODEL_ACCESS_NOTICE_DISMISSED_KEY, '1')
    } catch {
    }
  }, [])
  const activeCategory = useMemo<CategoryKey>(() => {
    if (selectedTags.length) return 'all'
    const cat = searchParams.get('category')
    return cat && (CATEGORY_KEYS as string[]).includes(cat) ? (cat as CategoryKey) : 'all'
  }, [searchParams, selectedTags])
  const fallbackType = useMemo<SkillTypeTab>(() => {
    if (typeof window === 'undefined') return getPrimarySkillPluginType()
    try {
      return parseMarketTabType(window.sessionStorage.getItem(MARKETPLACE_ACTIVE_TYPE_KEY)) ?? getPrimarySkillPluginType()
    } catch {
      return getPrimarySkillPluginType()
    }
  }, [])
  const activeType = useMemo<SkillTypeTab>(() => {
    return getMarketTypeFromSearchParams(searchParams) ?? fallbackType
  }, [fallbackType, searchParams])
  const [currentPage, setCurrentPage] = useState(1)
  const [pageSize, setPageSize] = useState(12)
  const [selectedPlugin, setSelectedPlugin] = useState<MarketPlugin | null>(null)
  const [detailDialogOpen, setDetailDialogOpen] = useState(false)
  const [downloadingAssetId, setDownloadingAssetId] = useState<string | null>(null)
  const downloadLockRef = useRef(false)
  // 用户主动触发的列表刷新（刷新按钮/搜索）：此类 refetch 显示遮罩与按钮加载态，
  // 下载后的静默纠序刷新不显示。
  const [manualRefreshing, setManualRefreshing] = useState(false)
  const [detailDownloadVersion, setDetailDownloadVersion] = useState('')
  const [detailChangelog, setDetailChangelog] = useState<string | null>(null)
  const [detailChangelogLoading, setDetailChangelogLoading] = useState(false)
  const [detailChangelogError, setDetailChangelogError] = useState<string | null>(null)

  const detailDialogFullScreen = useMediaQuery('(max-width: 639px)')

  const handleSearch = useCallback(() => {
    setSearchKeyword(searchInput.trim())
    setCurrentPage(1)
  }, [searchInput])

  useEffect(() => {
    setCurrentPage(1)
  }, [activeCategory, activeType])

  useEffect(() => {
    const rawType = searchParams.get('type')
    const normalizedType = parseMarketTabType(rawType)
    const resolvedType = normalizedType ?? fallbackType
    if (rawType === resolvedType) return
    setSearchParams(
      prev => {
        const next = new URLSearchParams(prev)
        next.set('type', resolvedType)
        return next
      },
      { replace: true },
    )
  }, [fallbackType, searchParams, setSearchParams])

  useEffect(() => {
    if (typeof window === 'undefined') return
    try {
      window.sessionStorage.setItem(MARKETPLACE_ACTIVE_TYPE_KEY, activeType)
    } catch {
    }
  }, [activeType])

  const handleSetCategory = useCallback(
    (key: CategoryKey) => {
      // 选分类 = 切回分类视图 + 清标签 + 清搜索（标签/分类互斥，同时只一个生效）。
      setSidebarView('category')
      setLocalTags([])
      setSearchInput('')
      setSearchKeyword('')
      setCurrentPage(1)
      setSearchParams(
        prev => {
          const next = new URLSearchParams(prev)
          next.delete('tag')
          next.set('category', key)
          return next
        },
        { replace: true },
      )
    },
    [setSearchParams],
  )

  const isHotCategory = activeCategory === 'hot'
  const isNewestCategory = activeCategory === 'newest'
  const isFeaturedCategory = activeCategory === 'featured'
  const activeCategoryId = isSpecialCategoryKey(activeCategory) ? undefined : activeCategory
  const activeAssetType = isAgentAssetPluginType(activeType) ? activeType : undefined

  // 互斥模式：选了任一标签即进入过滤态——搜索框置灰、关键词清空。
  // 反向置灰：因果直接（点标签的直接后果就是禁搜索），无需额外模式切换器命名当前态。
  // selectedTags 为空时搜索恢复，searchKeyword 在标签激活期间恒为 ''，二者天然不同时下发。
  const searchDisabled = selectedTags.length > 0

  const siteConfigQuery = useQuery(['site-config'], getSiteConfig, {
    staleTime: 60_000,
  })
  const featuredListTopK = siteConfigQuery.data?.rec_list_top_k
  const hotListTopK = siteConfigQuery.data?.hot_list_top_k

  const { marketPlugins, total, page, loading, fetching, isPreviousData, error, refreshMarketPlugins } = usePluginMarketConfigs({
    page: currentPage,
    pageSize,
    searchKeyword: searchDisabled ? '' : searchKeyword,
    pluginType: activeType,
    categoryId: activeCategoryId,
    tags: selectedTags.length ? selectedTags.join(',') : undefined,
    tagsMatch: 'all',
    // 推荐精选目前仅 Skill/SwarmSkill 有召回；Agent Tab 退回按下载量，避免空列表。
    orderBy: selectedTags.length > 0
      ? 'install_count'
      : isHotCategory
        ? 'hot_score'
        : isNewestCategory
          ? 'create_time'
          : isFeaturedCategory
            ? (isAgentAssetPluginType(activeType) ? 'install_count' : 'recommend')
            : 'hot_score',
    desc: isHotCategory || isNewestCategory || (isFeaturedCategory && isAgentAssetPluginType(activeType)) ? true : undefined,
    // 热门 tab 无搜索/无标签时截断到 top_k，只展示最火爆的；搜索和标签态走全量
    topK: isHotCategory && !searchKeyword && selectedTags.length === 0
      ? hotListTopK
      : undefined,
  })

  // 侧栏分类计数：一次拉全部 tab 类型，切类型走本地缓存不再发请求
  // 用户主动驱动的列表加载：切条件（keepPreviousData 过渡）或手动刷新。
  // 下载后的静默纠序刷新（invalidateQueries 触发）不属于此类。
  const userDrivenFetching = fetching && (manualRefreshing || isPreviousData)

  const categoryTotalsQuery = useQuery(['plugins', 'category-totals'], () => getPluginCategoryTotals(), {
    staleTime: 60_000,
  })
  const activeTypeTotals = categoryTotalsQuery.data?.[activeType]
  const categoryTotals = activeTypeTotals?.totals
  const approvedSkillMarketTotal = activeTypeTotals?.all

  // 标签筛选选项：热门自动推荐 + 运营配置优先展示
  const tagOptionsQuery = useQuery(
    ['plugins', 'tag-options', activeType],
    () => getPluginTagOptions({ plugin_type: activeType, limit: 20 }),
    { staleTime: 60_000, keepPreviousData: true },
  )
  const tagOptions = useMemo(() => tagOptionsQuery.data ?? [], [tagOptionsQuery.data])
  const tagColorMap = useMemo(() => buildTagColorMap(tagOptions.map(o => o.tag)), [tagOptions])

  const toggleSelectedTag = useCallback((tag: string) => {
    // 点标签 = 进入标签视图 + 清分类回 all + 清搜索。标签/分类互斥，
    // 同一时刻只一个生效，避免 AND 交集把「标签下所有 skill」被分类截断。
    setSidebarView('tag')
    const willAdd = !selectedTags.includes(tag)
    const tags = willAdd ? [...selectedTags, tag] : selectedTags.filter(t => t !== tag)
    if (!validMarketTags(tags)) {
      window.alert(t('marketTagLink.limit'))
      return
    }
    if (willAdd) saveRecentTag(activeType, tag)
    setSearchInput('')
    setSearchKeyword('')
    setLocalTags(tags)
    setSearchParams(prev => {
      const next = new URLSearchParams(prev)
      next.delete('tag')
      next.set('category', 'all')
      return next
    }, { replace: true })
    setCurrentPage(1)
  }, [activeType, selectedTags, setSearchParams, t])

  // 切左栏视图（纯 tab 点击）：切到分类清已选标签；切到标签清分类回 all。
  const handleSidebarViewChange = useCallback((view: 'category' | 'tag') => {
    if (view === 'category') {
      handleSetCategory(activeCategory)
    } else {
      setSidebarView('tag')
      setSearchParams(
        prev => {
          const next = new URLSearchParams(prev)
          if (next.get('category') && next.get('category') !== 'all') {
            next.set('category', 'all')
          }
          return next
        },
        { replace: true },
      )
      setCurrentPage(1)
    }
  }, [activeCategory, handleSetCategory, setSearchParams])

  useEffect(() => {
    // 浏览器前进/后退打开分享链接时，恢复与手动选择相同的状态。
    if (sharedTags.length) {
      setSidebarView('tag')
      setLocalTags([])
      setSearchKeyword('')
      setSearchInput('')
      setCurrentPage(1)
    }
  }, [sharedTags])

  const categorySkillCount = useMemo((): Partial<Record<CategoryKey, number>> => {
    const out: Partial<Record<CategoryKey, number>> = {}
    if (typeof approvedSkillMarketTotal === 'number') {
      out.hot = approvedSkillMarketTotal
      out.newest = approvedSkillMarketTotal
      out.all = approvedSkillMarketTotal
    }
    if (
      typeof approvedSkillMarketTotal === 'number'
      && typeof featuredListTopK === 'number'
      && featuredListTopK > 0
    ) {
      out.featured = Math.min(approvedSkillMarketTotal, featuredListTopK)
    }
    for (const key of CONCRETE_CATEGORY_KEYS) {
      // 空分类显示 0（与旧请求行为一致）；未加载完成时不显示
      const n = categoryTotals != null ? (categoryTotals[key] ?? 0) : undefined
      if (typeof n === 'number') out[key] = n
    }
    return out
  }, [approvedSkillMarketTotal, categoryTotals, featuredListTopK])

  const marketAssetIds = useMemo(() => marketPlugins.map(plugin => plugin.assetId).filter(Boolean), [marketPlugins])
  const interactionViewerKey = isAuthenticated ? `user:${user?.id ? String(user.id) : 'token'}` : 'guest'

  const interactionStatesQuery = useQuery(
    ['market-interactions', interactionViewerKey, ...marketAssetIds],
    () => getPluginInteractionsBatch(marketAssetIds),
    { enabled: marketAssetIds.length > 0, keepPreviousData: true },
  )

  const interactionStateMap = useMemo(() => {
    const map: Record<string, AssetInteractionState> = {}
    for (const plugin of marketPlugins) {
      if (!plugin.assetId) continue
      map[plugin.assetId] = {
        asset_id: plugin.assetId,
        liked: false,
        starred: false,
        like_count: plugin.likeCount,
        star_count: plugin.starCount,
      }
    }
    for (const item of interactionStatesQuery.data ?? []) {
      if (item.asset_id) map[item.asset_id] = item
    }
    return map
  }, [interactionStatesQuery.data, marketPlugins])
  const [interactingKey, setInteractingKey] = useState<string | null>(null)

  const handleSetType = useCallback(
    (nextType: SkillTypeTab) => {
      if (nextType === activeType) return
      // 切换资产类型时清空标签和搜索：不同类型的标签集不互通，残留旧标签会导致列表为空或状态矛盾。
      setLocalTags([])
      setSearchInput('')
      setSearchKeyword('')
      setCurrentPage(1)
      setSearchParams(
        prev => {
          const next = new URLSearchParams(prev)
          next.delete('tag')
          next.set('type', nextType)
          return next
        },
        // REPLACE：切类型只是刷新列表内容，PUSH 会让 ScrollRestoration 跳回顶部
        { replace: true },
      )
    },
    [activeType, setSearchParams],
  )

  const defaultDownloadVersion = useCallback((plugin: MarketPlugin) => {
    const versions = plugin.allVersions
    const latest = plugin.latestVersion?.trim()
    if (latest && versions.includes(latest)) return latest
    if (versions.length) return versions[versions.length - 1]
    return latest || ''
  }, [])

  const effectiveDetailVersion = useMemo(() => {
    if (!selectedPlugin) return ''
    return (detailDownloadVersion || defaultDownloadVersion(selectedPlugin)).trim()
  }, [selectedPlugin, detailDownloadVersion, defaultDownloadVersion])

  const selectedAssetId = selectedPlugin?.assetId ?? ''

  useEffect(() => {
    if (!detailDialogOpen || !selectedAssetId || !effectiveDetailVersion) {
      setDetailChangelog(null)
      setDetailChangelogLoading(false)
      setDetailChangelogError(null)
      return
    }
    const ac = new AbortController()
    setDetailChangelogLoading(true)
    setDetailChangelogError(null)
    setDetailChangelog(null)
    void getPluginVersionDetail(selectedAssetId, effectiveDetailVersion, { signal: ac.signal })
      .then(data => {
        const raw = data.changelog?.trim()
        setDetailChangelog(raw && raw.length > 0 ? raw : null)
        setDetailChangelogLoading(false)
        if (data.view_count != null && Number.isFinite(Number(data.view_count))) {
          const vc = Number(data.view_count)
          const aid = data.asset_id
          setSelectedPlugin(prev => (prev && prev.assetId === aid ? { ...prev, viewCount: vc } : prev))
        }
        void queryClient.invalidateQueries({ queryKey: ['plugins'] })
      })
      .catch((err: unknown) => {
        if (isCanceledRequest(err)) return
        setDetailChangelogError(err instanceof Error ? err.message : t('plugins.detail.changelogLoadFailed'))
        setDetailChangelogLoading(false)
      })
    return () => ac.abort()
  }, [detailDialogOpen, selectedAssetId, effectiveDetailVersion, t, queryClient])

  const handleViewPlugin = (plugin: MarketPlugin) => {
    const version = defaultDownloadVersion(plugin)
    const query = version ? `?version=${encodeURIComponent(version)}` : ''
    navigate(`${assetDetailPath(plugin.assetId, plugin.runTime || activeType)}${query}`)
  }

  const handleRefresh = async () => {
    setManualRefreshing(true)
    try {
      await refreshMarketPlugins()
    } finally {
      setManualRefreshing(false)
    }
  }

  const { openPublish } = usePublishDrawer()
  const handlePublishClick = useCallback(() => {
    if (isAuthenticated) {
      openPublish(activeType)
      return
    }
    setPostLoginRedirect(`/profile/publish?kind=${activeType}`)
    navigate('/login')
  }, [activeType, isAuthenticated, navigate, openPublish])

  const handleFavoriteComingSoon = () => {
    window.alert(t('plugins.actions.favoritePending'))
  }

  const isOwnSkill = useCallback(
    (plugin: MarketPlugin) => Boolean(user?.id && plugin.publisherId && String(user.id) === String(plugin.publisherId)),
    [user?.id],
  )

  const handleToggleInteract = useCallback(
    async (plugin: MarketPlugin, actionType: 'like' | 'star') => {
      const blockedByModeration = plugin.moderationStatus === 'PENDING' || plugin.moderationStatus === 'REJECTED'
      if (!isAuthenticated) {
        const redirect = searchParams.toString()
        setPostLoginRedirect(`/${redirect ? `?${redirect}` : ''}`)
        navigate('/login')
        return
      }
      if (isOwnSkill(plugin) || blockedByModeration) return
      const key = `${plugin.assetId}:${actionType}`
      if (interactingKey === key) return
      const snapshotIds = marketAssetIds
      const snapshotViewerKey = interactionViewerKey
      setInteractingKey(key)
      try {
        const result = await togglePluginInteract(plugin.assetId, actionType)
        queryClient.setQueryData<AssetInteractionState[]>(['market-interactions', snapshotViewerKey, ...snapshotIds], old => {
          const base =
            old?.length
              ? old
              : snapshotIds.map(aid => {
                  const p = marketPlugins.find(x => x.assetId === aid)
                  return {
                    asset_id: aid,
                    liked: false,
                    starred: false,
                    like_count: p?.likeCount ?? 0,
                    star_count: p?.starCount ?? 0,
                  }
                })
          return base.map(item =>
            item.asset_id !== plugin.assetId
              ? item
              : {
                  ...item,
                  liked: actionType === 'like' ? result.active : item.liked,
                  starred: actionType === 'star' ? result.active : item.starred,
                  like_count: actionType === 'like' ? (result.like_count ?? item.like_count) : item.like_count,
                  star_count: actionType === 'star' ? (result.star_count ?? item.star_count) : item.star_count,
                },
          )
        })
        void queryClient.invalidateQueries(['skill-interactions', plugin.assetId])
      } catch (e) {
        const msg = e instanceof Error ? e.message : t('plugins.actions.favoritePending')
        window.alert(msg)
      } finally {
        setInteractingKey(null)
      }
    },
    [interactionViewerKey, interactingKey, isAuthenticated, isOwnSkill, marketAssetIds, marketPlugins, navigate, queryClient, t],
  )

  const handleDownloadPlugin = useCallback(
    async (plugin: MarketPlugin, version?: string) => {
      if (downloadLockRef.current) return
      downloadLockRef.current = true
      setDownloadingAssetId(plugin.assetId)
      try {
        const meta = await getPluginArtifactDownload(plugin.assetId, version)
        const baseName = meta.name.trim() || plugin.displayName.trim() || plugin.assetId || 'plugin'
        const safeName = baseName.replace(/\s+/g, '-')
        const versionSeg = marketSkillVersionFilenameSegment(meta.version, plugin)
        const filename = `${safeName}_${versionSeg}.zip`
        // 收到预签名响应即校准缓存（此时后端已完成计量），无需等待文件传输完成。
        // 匹配集合 = 「市场列表 && 缓存含该资产 && 计数确实落后于权威值 && （未失效
        // 或正在后台重取的活动查询）」，
        // 取消/写入/恢复统一使用同一集合：
        // - 热门、最新等其他排序的在途旧请求也一并取消，避免旧响应落地覆盖权威
        //   计数；被取消的活动刷新随后 invalidate 静默恢复，不丢用户数据；
        // - isInvalidated 的非活动历史查询不写入——setQueriesData 即使原样返回
        //   也会清除失效标记（v3 行为），重复下载不得抵消上一轮设置的排序失效，
        //   由下次访问直接取后端权威计数与排序；但正在后台重取的活动查询即使
        //   已失效也要校准，否则连续下载第二个资产时其落后计数会被过滤丢失，
        //   下方 invalidate 会重新标记其失效并恢复重取；
        // - 计数相等/领先（同日重复下载、缓存已校准）时匹配为空，不取消任何在途
        //   请求（手动刷新不受干扰），也不清除失效标记。
        if (typeof meta.install_count === 'number') {
          const matchedQueries = queryClient.getQueryCache().findAll({
            queryKey: ['plugins'],
            predicate: query => {
              if (!isMarketListQuery(query)) return false
              // 仅跳过已失效的非活动历史查询；正在后台重取的活动查询仍需校准。
              if (query.state.isInvalidated && !query.isActive()) return false
              const item = (query.state.data as MarketplacePluginListResponse | undefined)?.data?.items?.find(
                i => i.asset_id === plugin.assetId,
              )
              return !!item && item.install_count < (meta.install_count as number)
            },
          })
          if (matchedQueries.length > 0) {
            await queryClient.cancelQueries({
              queryKey: ['plugins'],
              predicate: query => matchedQueries.includes(query),
            })
            queryClient.setQueriesData<MarketplacePluginListResponse | undefined>(
              { predicate: query => matchedQueries.includes(query) },
              old => {
                if (!old?.data || !Array.isArray(old.data.items)) return old
                return {
                  ...old,
                  data: {
                    ...old.data,
                    items: old.data.items.map(item =>
                      item.asset_id === plugin.assetId
                        ? { ...item, install_count: Math.max(item.install_count, meta.install_count as number) }
                        : item,
                    ),
                  },
                }
              },
            )
            // 恢复被取消的活动刷新（invalidate 对活动查询静默重取，不触发遮罩/
            // 按钮加载态），同时把 install_count 排序的历史列表标记失效完成纠序；
            // 已失效的非活动历史查询在匹配时已排除，原有失效标记原样保留；匹配
            // 中被 setQueriesData 清掉失效标记的失效活动查询会在此重新标记。
            queryClient.invalidateQueries({
              predicate: query => matchedQueries.includes(query) || isInstallCountOrdered(query),
            })
          }
        } else {
          // 兼容旧后端（响应无 install_count）：无权威计数可校准，回退为静默失效
          // 全部市场列表——v3 对活动查询立即静默重取、历史分页仅标记失效不请求，
          // 确保热门/最新/推荐等其他排序也能更新下载量，不取消/写任何缓存。
          void queryClient.invalidateQueries({ queryKey: ['plugins'], predicate: isMarketListQuery })
        }
        await triggerPluginFileDownload(meta.download_url, filename)
      } catch {
        window.alert(t('plugins.actions.downloadFailed'))
      } finally {
        downloadLockRef.current = false
        setDownloadingAssetId(null)
      }
    },
    [queryClient, t],
  )

  const locale = i18n.language?.startsWith('zh') ? 'zh-CN' : 'en-US'
  const marketTypeLabel = t(`plugins.marketTypeLabel.${activeType}`)
  const isPluginGroupTab = activeType === 'agent-plugin' || activeType === 'system-plugin'
  const noMatchingSkillTitle = t(`plugins.noMatchingSkillByType.${activeType}`)
  const totalPages = Math.max(1, Math.ceil(total / pageSize))

  const renderInteractionTip = (plugin: MarketPlugin) => {
    const ownSkill = isOwnSkill(plugin)
    const blockedByModeration = plugin.moderationStatus === 'PENDING' || plugin.moderationStatus === 'REJECTED'
    return ownSkill
      ? t('plugins.actions.selfInteractForbidden')
      : blockedByModeration
        ? plugin.moderationStatus === 'PENDING'
          ? t('plugins.skillPage.moderationPending')
          : t('plugins.skillPage.moderationRejected')
        : ''
  }

  const renderStats = (plugin: MarketPlugin, compact = false) => {
    const ownSkill = isOwnSkill(plugin)
    const blockedByModeration = plugin.moderationStatus === 'PENDING' || plugin.moderationStatus === 'REJECTED'
    const interactDisabled = ownSkill || blockedByModeration
    const tip = renderInteractionTip(plugin)
    const itemClass = compact
      ? 'inline-flex h-5 items-center gap-1 text-[12px] leading-5 text-[#777777]'
      : 'inline-flex h-5 items-center gap-1 text-[12px] leading-5 text-[#777777]'
    return (
      <div
        className={`flex flex-wrap items-center ${
          compact ? 'gap-4' : 'gap-6'
        }`}
      >
        <span className={itemClass} title={t('plugins.detail.hotScore')}>
          <Flame className="h-4 w-4 shrink-0 text-orange-500" />
          {Math.round(plugin.hotScore)}
        </span>
        <Tooltip {...pluginCardTooltipProps} title={tip} disableHoverListener={!tip}>
          <span className="inline-flex">
            <button
              type="button"
              disabled={interactDisabled || interactingKey === `${plugin.assetId}:like`}
              onClick={e => {
                e.stopPropagation()
                void handleToggleInteract(plugin, 'like')
              }}
              className={`${itemClass} tabular-nums transition-colors ${
                ownSkill
                  ? 'cursor-default'
                  : blockedByModeration
                    ? 'cursor-default'
                    : (interactionStateMap[plugin.assetId]?.liked ?? false)
                      ? 'text-rose-600'
                      : 'hover:text-rose-600'
              }`}
            >
              <Heart
                className={`h-4 w-4 shrink-0 ${(interactionStateMap[plugin.assetId]?.liked ?? false) ? 'fill-rose-600 text-rose-600' : 'text-[#777777]'}`}
              />
              {interactionStateMap[plugin.assetId]?.like_count ?? plugin.likeCount}
            </button>
          </span>
        </Tooltip>
        <Tooltip {...pluginCardTooltipProps} title={tip} disableHoverListener={!tip}>
          <span className="inline-flex">
            <button
              type="button"
              disabled={interactDisabled || interactingKey === `${plugin.assetId}:star`}
              onClick={e => {
                e.stopPropagation()
                void handleToggleInteract(plugin, 'star')
              }}
              className={`${itemClass} tabular-nums transition-colors ${
                ownSkill
                  ? 'cursor-default'
                  : blockedByModeration
                    ? 'cursor-default'
                    : (interactionStateMap[plugin.assetId]?.starred ?? false)
                      ? 'text-amber-600'
                      : 'hover:text-amber-600'
              }`}
            >
              <Star
                className={`h-4 w-4 shrink-0 ${(interactionStateMap[plugin.assetId]?.starred ?? false) ? 'fill-amber-500 text-amber-500' : 'text-[#777777]'}`}
              />
              {interactionStateMap[plugin.assetId]?.star_count ?? plugin.starCount}
            </button>
          </span>
        </Tooltip>
        <span className={itemClass} title={t('plugins.detail.installCount')}>
          <Download className="h-4 w-4 shrink-0 text-[#777777]" />
          {plugin.installCount}
        </span>
        <span className={itemClass} title={t('plugins.detail.viewCount')}>
          <Eye className="h-4 w-4 shrink-0 text-[#777777]" />
          {plugin.viewCount}
        </span>
      </div>
    )
  }

  const gridView = useMemo(() => {
    if (marketPlugins.length === 0) {
      return (
        <div className="rounded-[16px] border border-dashed border-[#E6E6E6] bg-white px-6 py-16">
          <Empty
            searchTerm={searchKeyword}
            type="plugins"
            customTitle={noMatchingSkillTitle}
            customDescription={t(searchDisabled ? 'marketTagLink.empty' : 'plugins.noMatchingSkillDescription')}
          />
        </div>
      )
    }

    return (
      <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3 xl:gap-x-4 xl:gap-y-6">
        {marketPlugins.map(plugin => {
          const intro = truncatePluginIntro(plugin.shortDesc || t('plugins.noDescription'), PLUGIN_INTRO_DISPLAY_MAX)
          return (
            <article
              key={plugin.assetId}
              className="group relative flex min-h-[194px] w-full cursor-pointer flex-col overflow-hidden rounded-[16px] border border-[#E6E6E6] bg-white transition-colors duration-200 hover:border-[#B9B2FF]"
              onClick={() => handleViewPlugin(plugin)}
            >
              <div className="flex h-full min-h-[194px] flex-col bg-white px-6 py-6">
              {plugin.pinOrder != null && (
                <Tooltip {...pluginCardTooltipProps} title={t('plugins.pinnedBadge')}>
                  <span aria-label={t('plugins.pinnedBadgeAria')} className="absolute right-2.5 top-2.5 inline-flex h-5 w-5 items-center justify-center rounded-md bg-amber-50 text-amber-600 ring-1 ring-amber-200/80">
                    <Pin className="h-[10px] w-[10px]" strokeWidth={2.2} />
                  </span>
                </Tooltip>
              )}
              <div className="relative flex items-start gap-4">
                <div className="shrink-0"><PluginAvatar iconUri={plugin.iconUri} displayName={plugin.displayName} /></div>
                <div className="min-w-0 flex-1">
                  <div className="flex min-w-0 items-center gap-2">
                    <h3 className="truncate text-[16px] font-semibold leading-6 text-[#191919]">{plugin.displayName}</h3>
                    {plugin.accessSource === 'group' ? (
                      <span className="shrink-0 rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-700">
                        {t('plugins.groupGrantedBadge')}
                      </span>
                    ) : null}
                    {plugin.latestVersion && (
                      <span className="ml-auto shrink-0 rounded-full bg-[#F4F7FF] px-1.5 py-[3px] text-[11px] font-medium leading-none text-[#5D6B85]">
                        {formatMarketSkillVersionLabel(plugin.latestVersion, plugin)}
                      </span>
                    )}
                  </div>
                  <CardMetaLine
                    publisherName={displayPublisherName(plugin.publisherName, plugin.publisherOfficial, t)}
                    publisherOfficial={plugin.publisherOfficial}
                    tags={plugin.tags ?? []}
                    tagColorMap={tagColorMap}
                    t={t}
                  />
                </div>
              </div>
              <div className="flex min-h-0 flex-1 flex-col justify-between gap-4 pt-3">
                <div className="flex min-h-0 flex-1 items-center">
                  <div className="relative w-full overflow-hidden px-0 py-0">
                    <p
                      className="text-[14px] leading-[22px] text-[#808080]"
                      style={{
                        display: '-webkit-box',
                        WebkitLineClamp: 2,
                        WebkitBoxOrient: 'vertical',
                        wordBreak: 'break-word',
                        overflowWrap: 'anywhere',
                      }}
                      title={intro.truncated ? intro.full : undefined}
                    >
                      {intro.display}
                    </p>
                  </div>
                </div>
                <div className="relative flex items-end justify-between gap-2">
                  <div className="min-w-0">{renderStats(plugin, true)}</div>
                  <button
                    type="button"
                    disabled={downloadingAssetId === plugin.assetId}
                    onClick={e => {
                      e.stopPropagation()
                      const v = defaultDownloadVersion(plugin).trim()
                      void handleDownloadPlugin(plugin, v || undefined)
                    }}
                    className="mt-auto inline-flex h-auto min-w-0 shrink-0 items-center justify-center self-end px-0 py-0 text-sm font-semibold leading-none text-transparent bg-[linear-gradient(90deg,#5B57F6_0%,#8B5CFF_100%)] bg-clip-text drop-shadow-[0_0_0_rgba(123,92,255,0)] transition-all duration-200 hover:scale-[1.05] hover:bg-[linear-gradient(90deg,#4F46E5_0%,#A855F7_100%)] hover:drop-shadow-[0_3px_8px_rgba(123,92,255,0.24)] disabled:pointer-events-none disabled:opacity-50"
                  >
                    {downloadingAssetId === plugin.assetId ? `${t('plugins.actions.download')}...` : t('plugins.actions.download')}
                  </button>
                </div>
              </div>
              </div>
            </article>
          )
        })}
      </div>
    )
  }, [defaultDownloadVersion, downloadingAssetId, handleDownloadPlugin, handleToggleInteract, handleViewPlugin, interactionStateMap, interactingKey, isOwnSkill, marketPlugins, searchDisabled, searchKeyword, t])

  const listView = useMemo(() => {
    if (marketPlugins.length === 0) {
      return (
        <div className="rounded-[16px] border border-dashed border-[#E6E6E6] bg-white px-6 py-16">
          <Empty
            searchTerm={searchKeyword}
            type="plugins"
            customTitle={noMatchingSkillTitle}
            customDescription={t(searchDisabled ? 'marketTagLink.empty' : 'plugins.noMatchingSkillDescription')}
          />
        </div>
      )
    }

    return (
      <div className="space-y-4">
        {marketPlugins.map(plugin => {
          const intro = truncatePluginIntro(plugin.shortDesc || t('plugins.noDescription'), PLUGIN_INTRO_DISPLAY_MAX)
          return (
            <article
              key={plugin.assetId}
              className="group min-h-[98px] cursor-pointer rounded-[16px] border border-[#E6E6E6] bg-white px-6 py-6 transition-colors duration-200 hover:border-[#B9B2FF] xl:px-8 xl:py-6"
              onClick={() => handleViewPlugin(plugin)}
            >
              <div className="flex flex-col gap-4 xl:flex-row xl:items-center xl:gap-6">
                <div className="flex min-w-0 flex-1 items-center gap-4">
                  <PluginAvatar iconUri={plugin.iconUri} displayName={plugin.displayName} />
                  <div className="min-w-0 flex-1">
                    <div className="flex min-w-0 flex-wrap items-center gap-2">
                      <h3 className="truncate text-[16px] font-semibold leading-6 text-[#191919]">{plugin.displayName}</h3>
                      {plugin.pinOrder != null && (
                        <span className="inline-flex items-center gap-1 rounded-full bg-amber-50 px-2 py-0.5 text-xs font-medium text-amber-700 ring-1 ring-amber-200/80">
                          <Pin className="h-3 w-3" />
                          {t('plugins.pinnedBadge')}
                        </span>
                      )}
                      <span className="inline-flex shrink-0 items-center gap-0.5 truncate text-xs font-normal leading-[18px] text-[#595959]">
                        <User className="h-3 w-3 shrink-0 text-[#7B7B7B]" />
                        {displayPublisherName(plugin.publisherName, plugin.publisherOfficial, t)}
                        {plugin.publisherOfficial && (
                          <BadgeCheck className="h-3 w-3 shrink-0 text-[#344DFA]" aria-label={t('plugins.publisher.officialBadgeAria')} />
                        )}
                      </span>
                      {plugin.tags && plugin.tags.length > 0 && plugin.tags.slice(0, TAG_MAX_VISIBLE).map((tag) => {
                        const c = tagColorMap.get(tag) ?? TAG_NEUTRAL
                        return (
                          <span
                            key={tag}
                            className="max-w-[120px] shrink-0 truncate rounded-[3px] border border-black/5 px-1.5 py-0.5 text-[12px] font-normal leading-[18px]"
                            style={{ backgroundColor: c.bg, color: c.fg }}
                          >
                            {tag}
                          </span>
                        )
                      })}
                      {plugin.tags && plugin.tags.length > TAG_MAX_VISIBLE && (
                        <Tooltip {...pluginCardTooltipProps} title={plugin.tags.slice(TAG_MAX_VISIBLE).join(' · ')}>
                          <span className="shrink-0 rounded-[3px] border border-gray-300/80 bg-gray-200 px-1.5 py-0.5 text-[12px] font-normal leading-[18px] text-gray-700">+{plugin.tags.length - TAG_MAX_VISIBLE}</span>
                        </Tooltip>
                      )}
                      {plugin.latestVersion && (
                        <span className="shrink-0 rounded-full bg-[#F4F7FF] px-1.5 py-[3px] text-xs font-medium leading-none text-[#5D6B85]">
                          {formatMarketSkillVersionLabel(plugin.latestVersion, plugin)}
                        </span>
                      )}
                    </div>
                    <p className="mt-1 truncate text-[14px] leading-[22px] text-[#808080]" title={intro.truncated ? intro.full : undefined}>
                      {intro.display}
                    </p>
                  </div>
                </div>
                <div className="flex flex-col gap-2 xl:min-w-[258px] xl:self-stretch">
                  <div className="flex justify-end pt-0.5">{renderStats(plugin, true)}</div>
                  <button
                    type="button"
                    disabled={downloadingAssetId === plugin.assetId}
                    onClick={e => {
                      e.stopPropagation()
                      const v = defaultDownloadVersion(plugin).trim()
                      void handleDownloadPlugin(plugin, v || undefined)
                    }}
                    className="mt-auto inline-flex h-auto min-w-0 shrink-0 items-center justify-center self-end px-0 py-0 text-sm font-semibold leading-none text-transparent bg-[linear-gradient(90deg,#5B57F6_0%,#8B5CFF_100%)] bg-clip-text drop-shadow-[0_0_0_rgba(123,92,255,0)] transition-all duration-200 hover:scale-[1.08] hover:bg-[linear-gradient(90deg,#4F46E5_0%,#A855F7_100%)] hover:drop-shadow-[0_4px_10px_rgba(123,92,255,0.32)] disabled:pointer-events-none disabled:opacity-50"
                  >
                    {downloadingAssetId === plugin.assetId ? `${t('plugins.actions.download')}...` : t('plugins.actions.download')}
                  </button>
                </div>
              </div>
            </article>
          )
        })}
      </div>
    )
  }, [defaultDownloadVersion, downloadingAssetId, handleDownloadPlugin, handleToggleInteract, handleViewPlugin, interactionStateMap, interactingKey, isOwnSkill, marketPlugins, searchDisabled, searchKeyword, t])

  // 推荐区：从热门标签里去掉已选，已选只显示在已选区，两区不重复。
  const availableTagOptions = useMemo(
    () => tagOptions.filter(opt => !selectedTags.includes(opt.tag)),
    [tagOptions, selectedTags],
  )

  const sidebar = useMemo(
    () => (
      <aside className="hidden w-[248px] shrink-0 xl:block">
        {/* 顶部分段切换器：分类 / 标签 二选一。切到另一个即清当前选择（互斥）。
            工具栏已上移横跨，左栏从分段切换器开始，与右栏第一排卡片顶部对齐。 */}
        <div className="mb-4 grid grid-cols-2 gap-1 rounded-[8px] bg-[#F1F3F9] p-1" role="tablist" aria-label={t('plugins.sidebarViewSwitchAria')}>
          <button
            type="button"
            role="tab"
            aria-selected={sidebarView === 'category'}
            onClick={() => handleSidebarViewChange('category')}
            className={`flex h-8 items-center justify-center rounded-[6px] text-[14px] font-medium leading-none transition-colors ${
              sidebarView === 'category' ? 'bg-white text-[#191919] shadow-[0_1px_3px_rgba(0,0,0,0.08)]' : 'text-gray-500 hover:text-[#191919]'
            }`}
          >
            {t('plugins.sidebarViewCategory')}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={sidebarView === 'tag'}
            onClick={() => handleSidebarViewChange('tag')}
            className={`flex h-8 items-center justify-center rounded-[6px] text-[14px] font-medium leading-none transition-colors ${
              sidebarView === 'tag' ? 'bg-white text-[#191919] shadow-[0_1px_3px_rgba(0,0,0,0.08)]' : 'text-gray-500 hover:text-[#191919]'
            }`}
          >
            {t('plugins.sidebarViewTag')}
          </button>
        </div>
        {sidebarView === 'category' ? (
          <nav aria-label={t('plugins.categoryNavAria')}>
            <div>
              {CATEGORY_KEYS.map(key => {
                const isActive = activeCategory === key
                const count = categorySkillCount[key]
                const label = t(`plugins.category.${key}`)
                return (
                  <button
                    key={key}
                    type="button"
                    onClick={() => handleSetCategory(key)}
                    aria-label={count != null ? `${label}, ${count.toLocaleString(locale)}` : label}
                    className={`flex h-10 w-full items-center justify-between rounded-[4px] px-3 text-[16px] leading-[22px] transition-colors ${
                      isActive ? 'bg-[linear-gradient(90deg,rgba(221,233,255,0.76)_0%,rgba(244,235,255,0.76)_100%)] text-[#191919]' : 'bg-transparent text-[#191919] hover:bg-black/[0.03]'
                    }`}
                  >
                    <span className="flex min-w-0 items-center gap-2">
                      <CategoryIcon category={key} active={isActive} />
                      <span className="truncate text-left font-normal">{label}</span>
                    </span>
                    {count != null && <span className="shrink-0 text-xs tabular-nums text-gray-500">{count.toLocaleString(locale)}</span>}
                  </button>
                )
              })}
            </div>
          </nav>
        ) : (
          <nav aria-label={t('plugins.tagNavAria')} className="flex flex-col gap-3">
            <TagSearchBox activeType={activeType} selectedTags={selectedTags} onToggle={toggleSelectedTag} />
            <SelectedTagsBar variant="desktop" activeType={activeType} selectedTags={selectedTags} onToggle={toggleSelectedTag} />
            <div className="flex flex-col gap-1.5">
              <p className="px-1 text-xs font-medium uppercase tracking-wide text-gray-500">
                {t('plugins.tagRecommendedHeader')}
              </p>
              <div className="max-h-[calc(100vh-340px)] overflow-y-auto pr-1">
                {availableTagOptions.length === 0 ? (
                  tagOptions.length === 0 ? (
                    <p className="px-3 py-4 text-[14px] text-gray-500">{t('plugins.tagListEmpty')}</p>
                  ) : null
                ) : (
                  availableTagOptions.map(opt => (
                    <button
                      key={opt.tag}
                      type="button"
                      onClick={() => toggleSelectedTag(opt.tag)}
                      className="flex h-10 w-full items-center justify-between rounded-[4px] px-3 text-sm leading-[22px] transition-colors bg-transparent text-[#191919] hover:bg-black/[0.03]"
                    >
                      <span className="truncate text-left font-normal">{opt.tag}</span>
                      <span className="shrink-0 text-xs tabular-nums text-gray-500">{opt.count.toLocaleString(locale)}</span>
                    </button>
                  ))
                )}
              </div>
            </div>
          </nav>
        )}
      </aside>
    ),
    [activeCategory, activeType, categorySkillCount, handleSetCategory, handleSidebarViewChange, locale, selectedTags, sidebarView, tagOptions, availableTagOptions, toggleSelectedTag, t],
  )

  const categoryMobileNav = useMemo(
    () => (
      <div className="xl:hidden">
        <h2 className="mb-3 text-[16px] font-semibold leading-none text-[#191919]">{t('plugins.marketTitle')}</h2>
        {/* 顶部分段切换器：与桌面左栏同构 */}
        <div className="mb-2 grid grid-cols-2 gap-1 rounded-[8px] bg-[#F1F3F9] p-1" role="tablist" aria-label={t('plugins.sidebarViewSwitchAria')}>
          <button
            type="button"
            role="tab"
            aria-selected={sidebarView === 'category'}
            onClick={() => handleSidebarViewChange('category')}
            className={`flex h-8 items-center justify-center rounded-[6px] text-[14px] font-medium leading-none transition-colors ${
              sidebarView === 'category' ? 'bg-white text-[#191919] shadow-[0_1px_3px_rgba(0,0,0,0.08)]' : 'text-gray-500 hover:text-[#191919]'
            }`}
          >
            {t('plugins.sidebarViewCategory')}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={sidebarView === 'tag'}
            onClick={() => handleSidebarViewChange('tag')}
            className={`flex h-8 items-center justify-center rounded-[6px] text-[14px] font-medium leading-none transition-colors ${
              sidebarView === 'tag' ? 'bg-white text-[#191919] shadow-[0_1px_3px_rgba(0,0,0,0.08)]' : 'text-gray-500 hover:text-[#191919]'
            }`}
          >
            {t('plugins.sidebarViewTag')}
          </button>
        </div>
        {sidebarView === 'category' ? (
          <nav
            className="-mx-1 flex gap-2 overflow-x-auto px-1 pb-1"
            style={{ WebkitOverflowScrolling: 'touch' }}
            aria-label={t('plugins.categoryNavAria')}
          >
            {CATEGORY_KEYS.map(key => {
              const isActive = activeCategory === key
              const count = categorySkillCount[key]
              const label = t(`plugins.category.${key}`)
              return (
                <button
                  key={key}
                  type="button"
                  onClick={() => handleSetCategory(key)}
                  aria-label={count != null ? `${label}, ${count.toLocaleString(locale)}` : label}
                  className={`flex shrink-0 items-center gap-2 rounded-full border px-[14px] py-[6px] text-[14px] font-medium shadow-[0_2px_8px_rgba(15,23,42,0.03)] transition-colors ${
                    isActive ? 'border-[#c8d9ff] bg-[#EEF3FF] text-[#1E54F9]' : 'border-slate-200 bg-white/90 text-slate-600'
                  }`}
                >
                  <CategoryIcon category={key} active={isActive} />
                  <span className="whitespace-nowrap">{label}</span>
                  {count != null && <span className="shrink-0 text-[12px] tabular-nums opacity-70">{count.toLocaleString(locale)}</span>}
                </button>
              )
            })}
          </nav>
        ) : (
          <div className="flex flex-col gap-2">
            <TagSearchBox activeType={activeType} selectedTags={selectedTags} onToggle={toggleSelectedTag} />
            <SelectedTagsBar variant="mobile" activeType={activeType} selectedTags={selectedTags} onToggle={toggleSelectedTag} />
            <nav
              className="-mx-1 flex gap-2 overflow-x-auto px-1 pb-1"
              style={{ WebkitOverflowScrolling: 'touch' }}
              aria-label={t('plugins.tagNavAria')}
            >
              {availableTagOptions.length === 0 ? (
                tagOptions.length === 0 ? (
                  <span className="px-1 py-1 text-xs text-gray-500">{t('plugins.tagListEmpty')}</span>
                ) : null
              ) : (
                availableTagOptions.map(opt => (
                  <button
                    key={opt.tag}
                    type="button"
                    onClick={() => toggleSelectedTag(opt.tag)}
                    className="flex shrink-0 items-center gap-1.5 rounded-full border border-slate-200 bg-white/90 px-[14px] py-[6px] text-[14px] font-medium shadow-[0_2px_8px_rgba(15,23,42,0.03)] text-slate-600 transition-colors"
                  >
                    <span className="whitespace-nowrap">{opt.tag}</span>
                    <span className="shrink-0 text-[12px] tabular-nums opacity-70">{opt.count.toLocaleString(locale)}</span>
                  </button>
                ))
              )}
            </nav>
          </div>
        )}
      </div>
    ),
    [activeCategory, activeType, categorySkillCount, handleSetCategory, handleSidebarViewChange, locale, selectedTags, sidebarView, tagOptions, availableTagOptions, toggleSelectedTag, t],
  )

  return (
    <div className="relative flex min-h-dvh flex-col overflow-x-hidden bg-white">
      <div className="pointer-events-none absolute inset-x-0 top-16 h-[900px] bg-[radial-gradient(ellipse_at_27%_16%,rgba(222,241,255,0.85)_0%,rgba(235,239,255,0.48)_31%,rgba(253,244,255,0.40)_62%,rgba(255,255,255,0)_100%)]" />

      <AppHeader onPublish={handlePublishClick} />

      <main className="relative z-10 flex-1 pb-2">
        <div className="mx-auto w-full max-w-[1600px] px-4 sm:px-5 xl:px-0">
          <section className="pb-2 pt-16 sm:pb-4 lg:pt-[112px]">
            <div className="mx-auto max-w-[840px] text-center">
              <h1 className="mx-auto max-w-[800px] text-balance text-[30px] font-semibold leading-[1.4] tracking-normal text-[#191919] sm:text-[36px] lg:text-[40px] lg:leading-[56px]">
                {t('plugins.marketTitle')}
              </h1>
              <p className="mx-auto mt-4 max-w-[760px] text-pretty text-sm tracking-[0.08em] text-[#595959] sm:text-base">
                {t('plugins.marketSubtitleLead')}{' '}
                {typeof approvedSkillMarketTotal === 'number' && (
                  <>
                    <span className="font-semibold text-[#1E54FA]">{approvedSkillMarketTotal.toLocaleString(locale)}</span>{' '}
                    {t('plugins.marketSubtitleCountSuffix')}{' '}
                  </>
                )}
                {t('plugins.marketSubtitleTail', { typeLabel: marketTypeLabel })}
              </p>
            </div>

            <div className="mt-16 flex justify-center sm:mt-[72px]">
              <div
                className="flex h-auto w-full max-w-[960px] flex-wrap justify-center gap-1 overflow-hidden rounded-[10px] bg-[linear-gradient(99.61deg,rgba(30,84,250,0.10)_0%,rgba(132,46,253,0.10)_100%)] p-0.5 sm:flex-nowrap"
                role="tablist"
                aria-label={t('plugins.marketTypeTabsAria')}
              >
                {([
                  {
                    value: 'swarmskill' as const,
                    label: t('plugins.marketTypeLabel.swarmskill'),
                    icon: SwarmHubGlyph,
                  },
                  {
                    value: 'skill' as const,
                    label: t('plugins.marketTypeLabel.skill'),
                    icon: SkillHubGlyph,
                  },
                  {
                    value: 'agent-plugin' as const,
                    label: t('plugins.marketTypeLabel.agent-plugin'),
                    icon: AgentPluginGlyph,
                  },
                  {
                    value: 'agent-mcp' as const,
                    label: t('plugins.marketTypeLabel.agent-mcp'),
                    icon: AgentMcpGlyph,
                  },
                  {
                    value: 'agent-template' as const,
                    label: t('plugins.marketTypeLabel.agent-template'),
                    icon: AgentTemplateGlyph,
                  },
                  {
                    value: 'agent-group' as const,
                    label: t('plugins.marketTypeLabel.agent-group'),
                    icon: AgentGroupGlyph,
                  },
                  {
                    value: 'app' as const,
                    label: t('plugins.marketTypeLabel.app'),
                    icon: AgentPluginGlyph,
                  },
                ]).map(option => {
                  const active =
                    activeType === option.value ||
                    (option.value === 'agent-plugin' && activeType === 'system-plugin')
                  const Icon = option.icon
                  return (
                    <button
                      key={option.value}
                      type="button"
                      role="tab"
                      aria-selected={active}
                      onClick={() => handleSetType(option.value)}
                      className={`flex min-h-[48px] flex-1 items-center justify-center gap-1.5 rounded-[10px] px-2 py-2 text-center transition-colors duration-200 sm:min-h-[52px] sm:gap-2 sm:px-3 ${
                        active
                          ? 'bg-white text-[#191919] shadow-[0_4px_16px_rgba(0,0,0,0.08)]'
                          : 'bg-transparent text-[#191919] hover:bg-white/40'
                      }`}
                    >
                      <Icon className="h-4 w-4 shrink-0 text-[#191919] sm:h-5 sm:w-5" />
                      <span className="text-[12px] font-semibold leading-[16px] text-[#191919] sm:text-[14px] sm:leading-[20px]">
                        {option.label}
                      </span>
                    </button>
                  )
                })}
              </div>
            </div>

            <div className="mt-16 h-px sm:mt-[71px]" />

            <div className="mx-auto flex max-w-[1000px] justify-center">
              <div
                className={`relative w-full rounded-[99px] px-6 py-0 shadow-[0_4px_45px_rgba(0,0,0,0.10)] transition-opacity ${
                  searchDisabled ? 'bg-slate-100 opacity-60' : 'bg-white'
                }`}
              >
                <div className="pointer-events-none absolute left-6 top-1/2 -translate-y-1/2 text-[#A3A3A3]">
                  <Search className="h-5 w-5" />
                </div>
                <input
                  type="text"
                  placeholder={t('plugins.searchPlaceholder')}
                  value={searchInput}
                  disabled={searchDisabled}
                  onChange={e => {
                    const val = e.target.value
                    setSearchInput(val)
                    if (!val.trim()) {
                      setSearchKeyword('')
                      setCurrentPage(1)
                    }
                  }}
                  onKeyDown={e => {
                    if (e.key === 'Enter') handleSearch()
                  }}
                  className="h-14 w-full rounded-full bg-transparent pl-10 pr-24 text-[16px] leading-[22px] text-[#191919] outline-none placeholder:text-[#A3A3A3] disabled:cursor-not-allowed sm:pr-[104px]"
                />
                {(searchInput || searchKeyword) && !searchDisabled && (
                  <button
                    type="button"
                    onClick={() => {
                      setSearchInput('')
                      setSearchKeyword('')
                      setCurrentPage(1)
                    }}
                    className="absolute right-[52px] top-1/2 inline-flex h-[26px] w-[26px] -translate-y-1/2 items-center justify-center rounded-full text-slate-400 transition-colors hover:bg-slate-50 hover:text-slate-600 sm:right-[56px]"
                  >
                    <X className="h-4 w-4" />
                  </button>
                )}
                <button
                  type="button"
                  onClick={handleSearch}
                  disabled={userDrivenFetching || searchDisabled}
                  className="absolute right-3 top-1/2 inline-flex h-[30px] w-[30px] -translate-y-1/2 items-center justify-center rounded-full text-[#8A98AC] transition-colors hover:bg-slate-50 hover:text-slate-700 disabled:cursor-not-allowed disabled:opacity-70 sm:h-8 sm:w-8"
                >
                  {userDrivenFetching && searchKeyword ? <RefreshCw className="h-[14px] w-[14px] animate-spin" /> : <Search className="h-[14px] w-[14px]" />}
                </button>
              </div>
            </div>

            {searchDisabled && (
              <p className="mx-auto mt-2 max-w-[1000px] text-center text-xs text-slate-400">
                {t('plugins.searchDisabledHint')}
              </p>
            )}
          </section>

          {!noticeDismissed && (
            <div className="mb-[10px] flex items-start gap-2 rounded-[10px] border border-[#F1F3F7] bg-white/45 px-3 py-[6px] text-[12px] text-slate-400 sm:items-center">
              <span className="mt-0.5 inline-flex h-[22px] w-[22px] shrink-0 items-center justify-center rounded-full bg-[#F7F8FF] text-[#6B7CF6] sm:mt-0">
                <Info className="h-3 w-3" />
              </span>
              <span className="min-w-0 flex-1 leading-5">{t('plugins.modelAccessNotice')}</span>
              <button
                type="button"
                onClick={dismissModelAccessNotice}
                aria-label={t('common.buttons.close')}
                title={t('common.buttons.close')}
                className="inline-flex h-[26px] w-[26px] shrink-0 items-center justify-center rounded-full text-slate-400 transition-colors hover:bg-slate-50 hover:text-slate-700"
              >
                <X className="h-[14px] w-[14px]" />
              </button>
            </div>
          )}

          {isPluginGroupTab && (
            <div className="mt-6 flex justify-center">
              <div
                className="flex gap-1 rounded-[8px] bg-[#F1F3F9] p-1"
                role="tablist"
                aria-label={t('plugins.pluginSubTypeAria')}
              >
                {([
                  { value: 'agent-plugin' as const, label: t('plugins.pluginSubTypeLabel.agent-plugin') },
                  { value: 'system-plugin' as const, label: t('plugins.pluginSubTypeLabel.system-plugin') },
                ]).map(option => {
                  const active = activeType === option.value
                  return (
                    <button
                      key={option.value}
                      type="button"
                      role="tab"
                      aria-selected={active}
                      onClick={() => handleSetType(option.value)}
                      className={`min-w-[96px] rounded-[6px] px-4 py-1.5 text-[13px] font-medium transition-colors duration-200 ${
                        active
                          ? 'bg-white text-[#191919] shadow-[0_1px_3px_rgba(0,0,0,0.08)]'
                          : 'text-gray-500 hover:text-[#191919]'
                      }`}
                    >
                      {option.label}
                    </button>
                  )
                })}
              </div>
            </div>
          )}

          {error && (
            <div className="mb-6 rounded-2xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700">
              {error}
            </div>
          )}

          <section className={`pb-2 ${isPluginGroupTab ? 'pt-8' : 'pt-16 lg:pt-[64px]'}`}>
            {categoryMobileNav}
            {/* 桌面端标题与视图切换按钮同行：左栏标题（248px）与右栏右对齐工具栏高度对齐 */}
            <div className="mb-4 hidden items-center xl:grid xl:grid-cols-[248px_minmax(0,1fr)] xl:gap-6">
              <h2 className="text-[16px] font-semibold leading-none text-[#191919]">{t('plugins.marketTitle')}</h2>
              <div className="flex h-7 items-center justify-end gap-1.5">
                <ViewToggle value={viewMode} onChange={setViewMode} t={t} />
                <button
                  type="button"
                  onClick={handleRefresh}
                  disabled={loading || userDrivenFetching}
                  className="inline-flex h-7 w-7 items-center justify-center rounded-full border border-[#EEF0F4] bg-white text-slate-400 transition-colors hover:border-[#DCE3EE] hover:text-slate-600 disabled:opacity-60"
                  title={t('plugins.actions.refresh')}
                  aria-label={t('plugins.actions.refresh')}
                >
                  <RefreshCw className={`h-[14px] w-[14px] ${loading || userDrivenFetching ? 'animate-spin' : ''}`} />
                </button>
              </div>
            </div>
            <div className="mt-[6px] flex flex-col gap-3 xl:grid xl:grid-cols-[248px_minmax(0,1fr)] xl:items-start xl:gap-6">
              {sidebar}
              <div className="min-w-0">
                {/* 移动端工具栏：横滚分段下方右对齐（桌面版已在上方横跨） */}
                <div className="mb-4 flex h-7 items-center justify-end gap-1.5 xl:hidden">
                  <div className="flex shrink-0 items-center gap-1.5">
                    <ViewToggle value={viewMode} onChange={setViewMode} t={t} />
                    <button
                      type="button"
                      onClick={handleRefresh}
                      disabled={loading || userDrivenFetching}
                      className="inline-flex h-7 w-7 items-center justify-center rounded-full border border-[#EEF0F4] bg-white text-slate-400 transition-colors hover:border-[#DCE3EE] hover:text-slate-600 disabled:opacity-60"
                      title={t('plugins.actions.refresh')}
                      aria-label={t('plugins.actions.refresh')}
                    >
                      <RefreshCw className={`h-[14px] w-[14px] ${loading || userDrivenFetching ? 'animate-spin' : ''}`} />
                    </button>
                  </div>
                </div>
                <div className="relative rounded-[16px] border border-transparent bg-white/10 p-0 shadow-none backdrop-blur-[1px]">
                  {fetching && marketPlugins.length > 0 && userDrivenFetching ? (
                    viewMode === 'grid' ? <RefetchGridOverlay /> : <RefetchListOverlay />
                  ) : null}

                  {loading && marketPlugins.length === 0 ? (
                  viewMode === 'grid' ? (
                    <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
                      {Array.from({ length: 6 }).map((_, i) => <SkeletonCard key={i} />)}
                    </div>
                  ) : (
                    <div className="space-y-3">
                      {Array.from({ length: 6 }).map((_, i) => <SkeletonRow key={i} />)}
                    </div>
                  )
                ) : viewMode === 'grid' ? (
                  gridView
                ) : (
                  listView
                )}
                </div>
              </div>
            </div>
          </section>

          {total > 0 && (
            <section className="pb-1 pt-0">
              <div className="flex flex-col gap-1.5 rounded-[15px] border border-[#EEF1F6] bg-white/64 px-4 py-2 shadow-[0_1px_3px_rgba(15,23,42,0.012)] sm:px-5 lg:flex-row lg:items-center lg:justify-between">
                <div className="flex flex-wrap items-center gap-1.5 text-[12px] text-slate-500">
                  <span>{t('common.pagination.pageSize')}</span>
                  <select
                    value={pageSize}
                    onChange={e => {
                      setPageSize(Number(e.target.value))
                      setCurrentPage(1)
                    }}
                    className="h-8 rounded-full border border-[#E7EAF3] bg-white px-3 text-xs text-slate-600 outline-none"
                  >
                    {PAGE_SIZE_OPTIONS.map(opt => (
                      <option key={opt} value={opt}>{opt}</option>
                    ))}
                  </select>
                  <span>{t('common.pagination.items')}</span>
                  <span className="text-slate-300">•</span>
                  <span>{t('common.pagination.total', { total })}</span>
                </div>
                <div className="flex flex-wrap items-center gap-1 text-[12px] text-slate-600 lg:justify-end">
                  <button
                    type="button"
                    onClick={() => setCurrentPage(p => Math.max(1, p - 1))}
                    disabled={page <= 1}
                    className="inline-flex h-7 w-7 items-center justify-center rounded-full border border-[#E7EAF3] bg-white text-slate-500 transition-colors hover:bg-slate-50 disabled:opacity-50"
                    title={t('common.pagination.previous')}
                  >
                    <ChevronLeft className="h-[14px] w-[14px]" />
                  </button>
                  <div className="rounded-full border border-[#E7EAF3] bg-white px-3 py-[6px] text-xs font-medium text-slate-600">
                    {t('common.pagination.pagePrefix')} {page} {t('common.pagination.pageSuffix', { total: totalPages })}
                  </div>
                  <button
                    type="button"
                    onClick={() => setCurrentPage(p => Math.min(totalPages, p + 1))}
                    disabled={page >= totalPages}
                    className="inline-flex h-7 w-7 items-center justify-center rounded-full border border-[#E7EAF3] bg-white text-slate-500 transition-colors hover:bg-slate-50 disabled:opacity-50"
                    title={t('common.pagination.next')}
                  >
                    <ChevronRight className="h-[14px] w-[14px]" />
                  </button>
                </div>
              </div>
            </section>
          )}
        </div>
      </main>



      <Dialog
        open={detailDialogOpen}
        onClose={() => setDetailDialogOpen(false)}
        maxWidth="md"
        fullWidth
        fullScreen={detailDialogFullScreen}
        slotProps={{
          paper: {
            sx: detailDialogFullScreen ? { borderRadius: 0, margin: 0, maxHeight: '100%' } : { borderRadius: 3 },
          },
        }}
      >
        {selectedPlugin && (
          <>
            <DialogTitle className="flex items-start justify-between gap-3">
              <div className="flex min-w-0 items-center space-x-3">
                <PluginAvatar iconUri={selectedPlugin.iconUri} displayName={selectedPlugin.displayName} />
                <div className="min-w-0">
                  <div className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
                    <Typography variant="h6" className="min-w-0 truncate font-black text-[#111827]">
                      {selectedPlugin.displayName}
                    </Typography>
                    {selectedPlugin.latestVersion ? (
                      <span className="shrink-0 rounded-md border border-indigo-100/80 bg-indigo-50 px-2 py-0.5 text-xs font-semibold text-indigo-700">
                        {formatMarketSkillVersionLabel(selectedPlugin.latestVersion, selectedPlugin)}
                      </span>
                    ) : null}
                  </div>
                  <Typography variant="caption" color="text.secondary" className="mt-0.5 block truncate">
                    {t('plugins.detail.publisher')}:{' '}
                    <span className="inline-flex items-center gap-0.5">
                      {displayPublisherName(selectedPlugin.publisherName, selectedPlugin.publisherOfficial, t) || '-'}
                      {selectedPlugin.publisherOfficial && (
                        <BadgeCheck className="h-[14px] w-[14px] shrink-0 text-[#344DFA]" aria-label={t('plugins.publisher.officialBadgeAria')} />
                      )}
                    </span>
                  </Typography>
                </div>
              </div>
              <div className="flex shrink-0 items-center gap-2">
                <Tooltip {...pluginDetailHeaderTooltipProps} title={t('plugins.detail.ratingTooltip')}>
                  <span className="inline-flex cursor-default items-center gap-1 rounded-full border border-amber-100 bg-amber-50 px-2 py-1 text-xs font-semibold text-amber-700">
                    <BarChart3 className="h-[14px] w-[14px] text-amber-500" />
                    {selectedPlugin.averageRating}
                  </span>
                </Tooltip>
                <Tooltip {...pluginDetailHeaderTooltipProps} title={t('plugins.actions.favorite')}>
                  <IconButton size="small" onClick={handleFavoriteComingSoon} sx={{ color: '#64748b' }}>
                    <Star className="h-4 w-4" />
                  </IconButton>
                </Tooltip>
              </div>
            </DialogTitle>
            <DialogContent>
              <div className="space-y-5">
                <div>
                  <div className="flex min-w-0 items-center gap-2">
                    <div className="flex shrink-0 items-center gap-1.5">
                      <AlignLeft className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" component="span" className="font-bold text-gray-900">
                        {t('plugins.detail.summary')}:
                      </Typography>
                    </div>
                    <div className="flex min-w-0 flex-1 items-center">
                      {selectedPlugin.shortDesc ? (
                        <PluginMarkdown
                          source={selectedPlugin.shortDesc}
                          className="prose prose-sm prose-neutral min-w-0 max-w-none flex-1 text-gray-900 prose-p:my-0 prose-headings:scroll-mt-2 [&_p]:text-[0.9375rem] [&_p]:leading-snug"
                        />
                      ) : (
                        <Typography variant="body2">{t('plugins.noDescription')}</Typography>
                      )}
                    </div>
                  </div>
                </div>
                <div>
                  <div className="grid grid-cols-2 gap-3 md:grid-cols-4">
                    <div className="min-h-[108px] rounded-lg border border-[#DCEEFE] bg-[#F3FAFF] px-3 py-3">
                      <div className="flex flex-col items-center text-center">
                        <Eye className="mb-2 h-4 w-4 text-sky-600" />
                        <div className="text-lg font-extrabold leading-7 tabular-nums text-sky-700">{selectedPlugin.viewCount}</div>
                        <div className="mt-2 text-xs text-sky-600">{t('plugins.detail.viewCount')}</div>
                      </div>
                    </div>
                    <div className="min-h-[108px] rounded-lg border border-[#E0E7FF] bg-[#F4F6FF] px-3 py-3">
                      <div className="flex flex-col items-center text-center">
                        <Download className="mb-2 h-4 w-4 text-indigo-600" />
                        <div className="text-lg font-extrabold leading-7 tabular-nums text-indigo-700">{selectedPlugin.installCount}</div>
                        <div className="mt-2 text-xs text-indigo-600">{t('plugins.detail.installCount')}</div>
                      </div>
                    </div>
                    <div className="min-h-[108px] rounded-lg border border-[#FFE2EA] bg-[#FFF4F7] px-3 py-3">
                      <div className="flex flex-col items-center text-center">
                        <Heart className="mb-2 h-4 w-4 text-rose-600" />
                        <div className="text-lg font-extrabold leading-7 tabular-nums text-rose-700">
                          {interactionStateMap[selectedPlugin.assetId]?.like_count ?? selectedPlugin.likeCount}
                        </div>
                        <div className="mt-2 text-xs text-rose-600">{t('plugins.detail.likeCount')}</div>
                      </div>
                    </div>
                    <div className="min-h-[108px] rounded-lg border border-[#D8F2F5] bg-[#F2FBFC] px-3 py-3">
                      <div className="flex flex-col items-center text-center">
                        <MessageCircle className="mb-2 h-4 w-4 text-cyan-600" />
                        <div className="text-lg font-extrabold leading-7 tabular-nums text-cyan-700">{selectedPlugin.reviewCount}</div>
                        <div className="mt-2 text-xs text-cyan-600">{t('plugins.detail.reviewCount')}</div>
                      </div>
                    </div>
                  </div>
                </div>
                {(selectedPlugin.detailDesc || '').trim().length > 0 && (
                  <div>
                    <div className="mb-2 flex items-center gap-1.5">
                      <BookOpen className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.description')}
                      </Typography>
                    </div>
                    <PluginMarkdown
                      source={selectedPlugin.detailDesc}
                      className="prose prose-sm prose-neutral h-64 max-w-none overflow-y-auto rounded-lg border border-blue-100 bg-blue-50 p-4 shadow-sm prose-headings:scroll-mt-2 prose-pre:bg-gray-900 prose-pre:text-gray-100"
                    />
                  </div>
                )}
                {effectiveDetailVersion ? (
                  <div className="rounded-lg border border-slate-200/90 bg-slate-50/80 p-4">
                    <div className="mb-2 flex items-center gap-1.5">
                      <ScrollText className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.versionChangelog', {
                          version: formatMarketSkillVersionLabel(effectiveDetailVersion, selectedPlugin),
                        })}
                      </Typography>
                    </div>
                    {detailChangelogLoading ? (
                      <div className="flex items-center gap-2 py-2 text-slate-600">
                        <CircularProgress size={18} />
                        <Typography variant="body2">{t('plugins.detail.changelogLoading')}</Typography>
                      </div>
                    ) : detailChangelogError ? (
                      <Typography variant="body2" color="error">
                        {detailChangelogError}
                      </Typography>
                    ) : detailChangelog ? (
                      <PluginMarkdown
                        source={detailChangelog}
                        className="prose prose-sm prose-neutral max-h-48 max-w-none overflow-y-auto text-gray-900 prose-p:my-1 prose-headings:my-2 prose-headings:scroll-mt-2 [&_p]:text-[0.9375rem]"
                      />
                    ) : (
                      <Typography variant="body2" color="text.secondary">
                        {t('plugins.detail.changelogEmpty')}
                      </Typography>
                    )}
                  </div>
                ) : null}
                {selectedPlugin.allVersions.length > 1 ? (
                  <FormControl fullWidth size="small">
                    <InputLabel id="plugin-detail-version-label">{t('plugins.detail.downloadVersion')}</InputLabel>
                    <Select
                      labelId="plugin-detail-version-label"
                      label={t('plugins.detail.downloadVersion')}
                      value={detailDownloadVersion || defaultDownloadVersion(selectedPlugin)}
                      onChange={e => setDetailDownloadVersion(String(e.target.value))}
                    >
                      {[...selectedPlugin.allVersions].reverse().map(v => (
                        <MenuItem key={v} value={v}>
                          {formatMarketSkillVersionLabel(v, selectedPlugin)}
                        </MenuItem>
                      ))}
                    </Select>
                  </FormControl>
                ) : null}
                <div className="grid grid-cols-2 gap-4 text-sm">
                  <div>
                    <div className="flex items-center gap-1.5">
                      <Cpu className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.runtime')}
                      </Typography>
                    </div>
                    <Typography variant="body2" className="mt-0.5">{selectedPlugin.runTime}</Typography>
                  </div>
                  <div>
                    <div className="flex items-center gap-1.5">
                      <Tag className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.tags')}
                      </Typography>
                    </div>
                    <div className="mt-1 min-h-[22px]">
                      {selectedPlugin.tags?.length ? <DetailPluginTags tags={selectedPlugin.tags} tagColorMap={tagColorMap} /> : <Typography variant="body2" color="text.secondary">-</Typography>}
                    </div>
                  </div>
                  <div>
                    <div className="flex items-center gap-1.5">
                      <CalendarPlus className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.createTime')}
                      </Typography>
                    </div>
                    <Typography variant="body2" className="mt-0.5">{formatPluginDateTime(selectedPlugin.createTime, i18n.language)}</Typography>
                  </div>
                  <div>
                    <div className="flex items-center gap-1.5">
                      <CalendarClock className="h-4 w-4 shrink-0 text-slate-600" />
                      <Typography variant="subtitle1" className="font-bold text-gray-900">
                        {t('plugins.detail.updateTime')}
                      </Typography>
                    </div>
                    <Typography variant="body2" className="mt-0.5">{formatPluginDateTime(selectedPlugin.updateTime, i18n.language)}</Typography>
                  </div>
                </div>
              </div>
            </DialogContent>
            <DialogActions sx={{ flexWrap: 'wrap', gap: 1 }}>
              <Button onClick={() => setDetailDialogOpen(false)}>{t('common.buttons.close')}</Button>
              <Button
                variant="contained"
                startIcon={<Download className="h-4 w-4" />}
                disabled={downloadingAssetId === selectedPlugin.assetId}
                onClick={() => {
                  const v = (detailDownloadVersion || defaultDownloadVersion(selectedPlugin)).trim()
                  void handleDownloadPlugin(selectedPlugin, v || undefined)
                }}
                sx={{ textTransform: 'none' }}
              >
                {t('plugins.actions.download')}
              </Button>
            </DialogActions>
          </>
        )}
      </Dialog>
    </div>
  )
}
