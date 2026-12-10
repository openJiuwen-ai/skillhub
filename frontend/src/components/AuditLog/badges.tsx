// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useTranslation } from 'react-i18next'
import type { ReactNode } from 'react'
import type { TFunction } from 'i18next'
import { auditLabel } from './labels'

/** 既能兼容列表项也能兼容详情，凡涉及"操作对象"列的字段子集。 */
interface ObjectLike {
  resource_type?: string | null
  resource_id?: string | null
  asset_plugin_type?: string | null
  asset_name?: string | null
  asset_display_name?: string | null
  extra?: Record<string, unknown> | null
  /** 审计操作类型，用于决定是否允许点击跳转 */
  action?: string | null
}

/**
 * 事件类型 → 配色（文案由语言包提供）
 * 未知事件类型 fallback 为灰色 + 原始 key。
 */
const EVENT_TYPE_META: Record<string, { className: string }> = {
  SKILL_MODERATION: { className: 'bg-blue-50 text-blue-700' },
  SKILL_MANAGE: { className: 'bg-purple-50 text-purple-700' },
  PLUGIN_MANAGE: { className: 'bg-orange-50 text-orange-700' },
  SKILL_REVIEW: { className: 'bg-indigo-50 text-indigo-700' },
  SKILL_USE: { className: 'bg-teal-50 text-teal-700' },
  AUDIT: { className: 'bg-amber-50 text-amber-800' },
  UNKNOWN: { className: 'bg-slate-100 text-slate-500' },
}

const ACTION_META: Record<string, { className: string }> = {
  APPROVE: { className: 'bg-emerald-50 text-emerald-800' },
  REJECT: { className: 'bg-rose-50 text-rose-800' },
  PUBLISH: { className: 'bg-blue-50 text-blue-700' },
  DELETE: { className: 'bg-rose-50 text-rose-800' },
  GIT_SYNC: { className: 'bg-cyan-50 text-cyan-800' },
  GIT_SOURCE_DELETE: { className: 'bg-orange-50 text-orange-800' },
  IMPORT: { className: 'bg-purple-50 text-purple-700' },
  // 审查相关
  AUTO_REVIEW_PASS: { className: 'bg-emerald-50 text-emerald-800' },
  AUTO_REVIEW_FAIL: { className: 'bg-rose-50 text-rose-800' },
  AUTO_REVIEW_SYS_FAIL: { className: 'bg-amber-50 text-amber-800' },
  PENDING_MOD_SET: { className: 'bg-sky-50 text-sky-800' },
  // 失败补录中可能出现的兜底
  MODERATE: { className: 'bg-slate-100 text-slate-700' },
  // 审计自身相关
  EXPORT: { className: 'bg-amber-50 text-amber-800' },
  // Skill 使用相关
  DOWNLOAD: { className: 'bg-teal-50 text-teal-700' },
}

function BaseBadge({ className, children }: { className: string; children: ReactNode }) {
  return (
    <span
      className={`inline-flex items-center rounded-full px-2 py-0.5 text-[11px] font-medium ${className}`}
    >
      {children}
    </span>
  )
}

export function AuditEventTypeBadge({ value }: { value: string }) {
  const { t } = useTranslation()
  const meta = EVENT_TYPE_META[value] || { className: 'bg-slate-100 text-slate-700' }
  return <BaseBadge className={meta.className}>{auditLabel(t, 'eventTypes', value)}</BaseBadge>
}

export function AuditActionBadge({ value }: { value: string }) {
  const { t } = useTranslation()
  const meta = ACTION_META[value] || { className: 'bg-slate-100 text-slate-700' }
  return <BaseBadge className={meta.className}>{auditLabel(t, 'actions', value)}</BaseBadge>
}

export function AuditResultBadge({ value }: { value: string }) {
  const { t } = useTranslation()
  if (value === 'SUCCESS') {
    return <BaseBadge className="bg-emerald-50 text-emerald-800">✅ {t('audit.results.SUCCESS')}</BaseBadge>
  }
  if (value === 'PARTIAL_FAILED') {
    return <BaseBadge className="bg-amber-50 text-amber-800">{t('audit.results.PARTIAL_FAILED')}</BaseBadge>
  }
  return <BaseBadge className="bg-rose-50 text-rose-800">❌ {t('audit.results.FAILED')}</BaseBadge>
}

const SOURCE_CHANNEL_META: Record<string, { className: string }> = {
  web: { className: 'bg-blue-50 text-blue-700' },
  cli: { className: 'bg-purple-50 text-purple-700' },
  api: { className: 'bg-slate-100 text-slate-700' },
  background: { className: 'bg-cyan-50 text-cyan-800' },
}

export function AuditSourceChannelBadge({ value }: { value?: string | null }) {
  const { t } = useTranslation()
  if (!value) return <span className="text-xs text-[#9CA3AF]">—</span>
  const meta = SOURCE_CHANNEL_META[value] || { className: 'bg-slate-100 text-slate-700' }
  return <BaseBadge className={meta.className}>{auditLabel(t, 'sources', value)}</BaseBadge>
}

export function getEventTypeLabel(value: string, t: TFunction): string {
  return auditLabel(t, 'eventTypes', value)
}

const AGENT_ASSET_RESOURCE_TYPES = new Set([
  'agent-plugin',
  'agent-template',
  'agent-group',
  'agent-mcp',
  'system-plugin',
  'app',
])
const MARKET_ASSET_RESOURCE_TYPES = new Set(['skill', 'swarmskill', 'plugin'])

/** 把一条审计记录归到对应的操作对象形态，名称列 / 类型 badge 都由此分支。 */
export type AuditObjectKind =
  | 'skill'
  | 'agent_asset'
  | 'audit_log'
  | 'git_source'
  | 'skill_bundle'
  | 'unknown'

export function getObjectKind(item: ObjectLike): AuditObjectKind {
  const rt = item.resource_type
  if (rt === 'audit_log') return 'audit_log'
  if (rt === 'git_source') return 'git_source'
  if (rt === 'skill_bundle') return 'skill_bundle'
  if (rt && AGENT_ASSET_RESOURCE_TYPES.has(rt)) return 'agent_asset'
  if (rt && MARKET_ASSET_RESOURCE_TYPES.has(rt)) return 'skill'
  if (item.asset_plugin_type) return 'skill'
  return 'unknown'
}

export interface ObjectDisplay {
  text: string
  /** 非 Skill 类 / 缺信息的兜底——列里用灰色斜体渲染 */
  isPlaceholder: boolean
  /** Skill / Agent 详情可点击跳转；其他形态恒为 false */
  clickable: boolean
  /** 跳转详情用的 asset_id */
  slug: string | null
  /** 用于 /skills vs /assets 分流 */
  pluginType?: string | null
  /** hover 提示，可选 */
  title?: string
}

/** 计算"操作对象"列展示内容。优先级保持与原 pickSkillName 一致，新增非 Skill 分支与早拒兜底。 */
export function pickObjectDisplay(item: ObjectLike, t: TFunction): ObjectDisplay {
  const kind = getObjectKind(item)
  const extra = (item.extra ?? {}) as Record<string, unknown>

  if (kind === 'audit_log') {
    return { text: t('audit.title'), isPlaceholder: true, clickable: false, slug: null }
  }
  if (kind === 'git_source') {
    const gitName = String(extra.git_source_name || '').trim()
    const repoUrl = String(extra.repo_url || '').trim()
    if (gitName) {
      return {
        text: gitName,
        isPlaceholder: false,
        clickable: false,
        slug: null,
        title: repoUrl || item.resource_id || undefined,
      }
    }
    const gid = item.resource_id ? `${item.resource_id.slice(0, 8)}…` : t('audit.objects.unknown')
    return {
      text: t('audit.objects.gitSource', { id: gid }),
      isPlaceholder: true,
      clickable: false,
      slug: null,
      title: item.resource_id || undefined,
    }
  }
  if (kind === 'skill_bundle') {
    const filename = String(extra.upload_filename || '').trim()
    return {
      text: filename ? t('audit.objects.importFile', { filename }) : t('audit.objects.bundleImport'),
      isPlaceholder: true,
      clickable: false,
      slug: null,
    }
  }

  // 市场资产 / unknown：跟原 pickSkillName 同优先级
  const fromExtraDisplay = String(extra.skill_display_name || '').trim()
  const extraSlug = String(extra.skill_name || '').trim()
  // 优先用 resource_id (UUID) 当跳转 slug：详情路由需要后端 asset_id (UUID)，
  // asset_name 是人类可读名，无法路由命中。仅当资源不存在或动作是"删除全部版本"时不可点。
  const isDeleteAll = String(item.action || '').trim().toUpperCase() === 'DELETE'
  const bestSlug = item.resource_id || extraSlug || item.asset_name || null
  const pluginType = item.asset_plugin_type || item.resource_type || null
  const clickable = (kind === 'skill' || kind === 'agent_asset') && Boolean(bestSlug) && !isDeleteAll
  if (fromExtraDisplay) {
    return { text: fromExtraDisplay, isPlaceholder: false, clickable, slug: bestSlug, pluginType }
  }
  if (item.asset_display_name) {
    return { text: item.asset_display_name, isPlaceholder: false, clickable, slug: bestSlug, pluginType }
  }
  if (extraSlug) {
    return { text: extraSlug, isPlaceholder: false, clickable, slug: bestSlug, pluginType }
  }
  if (item.asset_name) {
    return { text: item.asset_name, isPlaceholder: false, clickable, slug: bestSlug, pluginType }
  }
  if (item.resource_id) {
    return { text: item.resource_id, isPlaceholder: false, clickable, slug: bestSlug, pluginType }
  }

  // 早拒兜底：连资源标识都没有
  const uploadFilename = String(extra.upload_filename || '').trim()
  if (uploadFilename) {
    return {
      text: t('audit.objects.file', { filename: uploadFilename }),
      isPlaceholder: true,
      clickable: false,
      slug: null,
      title: t('audit.objects.rejectedSkill'),
    }
  }
  return {
    text: t('audit.objects.missing'),
    isPlaceholder: true,
    clickable: false,
    slug: null,
    title: t('audit.objects.rejectedObject'),
  }
}

/** "对象类型"列文本：市场资产优先使用 asset_plugin_type 保留精确分类。 */
export function getObjectTypeLabel(item: ObjectLike, t: TFunction): string {
  const kind = getObjectKind(item)
  if (kind === 'skill' || kind === 'agent_asset') {
    const sub = item.asset_plugin_type
    if (sub) return auditLabel(t, 'objectTypes', sub)
    if (
      item.resource_type &&
      (MARKET_ASSET_RESOURCE_TYPES.has(item.resource_type) ||
        AGENT_ASSET_RESOURCE_TYPES.has(item.resource_type))
    ) {
      return auditLabel(t, 'objectTypes', item.resource_type)
    }
    return t('audit.objectTypes.skill')
  }
  return auditLabel(t, 'objectTypes', kind)
}
