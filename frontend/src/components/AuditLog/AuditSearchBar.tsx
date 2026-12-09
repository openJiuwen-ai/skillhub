// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useTranslation } from 'react-i18next'
import { useEffect, useRef, useState } from 'react'
import { Calendar, ChevronLeft, Download, Search, X } from 'lucide-react'

import { RangeDayPicker } from './RangeDayPicker'
import { auditLabel } from './labels'

export type DateRangePreset = 'today' | '7d' | '30d' | 'custom'

export interface DateRange {
  preset: DateRangePreset
  date_from_ms: number
  date_to_ms: number
}

/** 市场资产类型筛选值：可能映射到后端 asset_plugin_type 或 resource_type */
export type SkillTypeFilterValue =
  | { kind: 'all' }
  | { kind: 'asset_plugin_type'; value: string }
  | { kind: 'resource_type'; value: string }

export const SKILL_TYPE_OPTIONS: (SkillTypeFilterValue & { labelKey?: string })[] = [
  { kind: 'all' },
  { kind: 'asset_plugin_type', value: 'skill', labelKey: 'assetTypes.skill' },
  { kind: 'asset_plugin_type', value: 'swarmskill', labelKey: 'assetTypes.swarmskill' },
  { kind: 'resource_type', value: 'plugin', labelKey: 'objectTypes.plugin' },
  { kind: 'resource_type', value: 'agent-plugin', labelKey: 'objectTypes.agent-plugin' },
  { kind: 'resource_type', value: 'agent-mcp', labelKey: 'objectTypes.agent-mcp' },
  { kind: 'resource_type', value: 'agent-template', labelKey: 'objectTypes.agent-template' },
  { kind: 'resource_type', value: 'agent-group', labelKey: 'objectTypes.agent-group' },
  { kind: 'resource_type', value: 'system-plugin', labelKey: 'objectTypes.system-plugin' },
  { kind: 'resource_type', value: 'git_source', labelKey: 'objectTypes.git_source' },
  { kind: 'resource_type', value: 'skill_bundle', labelKey: 'filters.bundle' },
]

export const ACTION_OPTIONS = [
  { value: '' },
  { value: 'APPROVE' },
  { value: 'REJECT' },
  { value: 'PUBLISH' },
  { value: 'DELETE' },
  { value: 'GIT_SYNC' },
  { value: 'GIT_SOURCE_DELETE' },
  { value: 'IMPORT' },
  { value: 'AUTO_REVIEW_PASS' },
  { value: 'AUTO_REVIEW_FAIL' },
  { value: 'AUTO_REVIEW_SYS_FAIL' },
  { value: 'PENDING_MOD_SET' },
  { value: 'EXPORT' },
] as const

export const RESULT_OPTIONS = [
  { value: '' },
  { value: 'SUCCESS' },
  { value: 'FAILED' },
  { value: 'PARTIAL_FAILED' },
] as const

export const SOURCE_OPTIONS = [
  { value: '' },
  { value: 'web' },
  { value: 'cli' },
  { value: 'api' },
  { value: 'background' },
] as const

const MS_PER_DAY = 86_400_000

// 后端按北京时间（UTC+8）解释毫秒戳并与 created_at 比较，前端日界必须同口径，
// 否则非 UTC+8 用户选「今天 / 近 7 天」会差一天或漏/多几条。北京无 DST，固定偏移即可。
const BJ_OFFSET_MS = 8 * 60 * 60 * 1000

function startOfTodayMs(): number {
  const bj = new Date(Date.now() + BJ_OFFSET_MS)
  bj.setUTCHours(0, 0, 0, 0)
  return bj.getTime() - BJ_OFFSET_MS
}

function endOfTodayMs(): number {
  const bj = new Date(Date.now() + BJ_OFFSET_MS)
  bj.setUTCHours(23, 59, 59, 999)
  return bj.getTime() - BJ_OFFSET_MS
}

export function buildLast7DaysRange(): DateRange {
  return {
    preset: '7d',
    date_from_ms: startOfTodayMs() - 6 * MS_PER_DAY,
    date_to_ms: endOfTodayMs(),
  }
}

function formatDate(ms: number): string {
  // 以北京时间展示日期，和日界口径保持一致
  const bj = new Date(ms + BJ_OFFSET_MS)
  const y = bj.getUTCFullYear()
  const m = String(bj.getUTCMonth() + 1).padStart(2, '0')
  const day = String(bj.getUTCDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

function parseInputDate(value: string, endOfDay: boolean): number | null {
  if (!value) return null
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  if (!m) return null
  // 用户选的日期按北京时间的 00:00 / 23:59 解释，再换算成 UTC 毫秒戳
  const utcMs = endOfDay
    ? Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 23, 59, 59, 999)
    : Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 0, 0, 0, 0)
  return utcMs - BJ_OFFSET_MS
}

interface AuditSearchBarProps {
  keyword: string
  onKeywordChange: (kw: string) => void
  range: DateRange
  onRangeChange: (range: DateRange) => void
  onExport: () => void
  exporting?: boolean
  skillTypeFilter: SkillTypeFilterValue
  onSkillTypeFilterChange: (v: SkillTypeFilterValue) => void
  actionFilter: string
  onActionFilterChange: (v: string) => void
  resultFilter: string
  onResultFilterChange: (v: string) => void
  sourceFilter: string
  onSourceFilterChange: (v: string) => void
}

type FilterDimension = 'skill_type' | 'action' | 'result' | 'source'

/** 已选条件的小标签，展示在搜索框上方；× 可清除。 */
function ActiveFilterPill({
  label,
  value,
  onClear,
}: {
  label: string
  value: string
  onClear: () => void
}) {
  const { t } = useTranslation()
  return (
    <span className="inline-flex items-center gap-1 rounded-full bg-[#EFF6FF] px-2.5 py-1 text-xs font-medium text-[#0950DE]">
      <span>
        {label}: {value}
      </span>
      <button
        type="button"
        onClick={onClear}
        aria-label={t('audit.filters.clear', { label })}
        className="rounded-full p-0.5 hover:bg-[#DBEAFE]"
      >
        <X className="h-3 w-3" />
      </button>
    </span>
  )
}


export function AuditSearchBar({
  keyword,
  onKeywordChange,
  range,
  onRangeChange,
  onExport,
  exporting = false,
  skillTypeFilter,
  onSkillTypeFilterChange,
  actionFilter,
  onActionFilterChange,
  resultFilter,
  onResultFilterChange,
  sourceFilter,
  onSourceFilterChange,
}: AuditSearchBarProps) {
  const { t } = useTranslation()
  const dimensionLabel = (dim: FilterDimension) => t(`audit.filters.${dim}`)
  const skillTypeLabel = (filter: SkillTypeFilterValue): string => {
    if (filter.kind === 'all') return t('audit.all')
    const option = SKILL_TYPE_OPTIONS.find(
      o => o.kind !== 'all' && o.kind === filter.kind && o.value === filter.value,
    )
    return option?.labelKey ? t(`audit.${option.labelKey}`) : filter.value
  }
  const [localKw, setLocalKw] = useState(keyword)
  const [panelOpen, setPanelOpen] = useState(false)
  // null = 选维度阶段；非 null = 已选某维度，正在选值
  const [pickingDimension, setPickingDimension] = useState<FilterDimension | null>(null)
  const containerRef = useRef<HTMLDivElement | null>(null)
  const dateAnchorRef = useRef<HTMLButtonElement | null>(null)
  const [rangePickerOpen, setRangePickerOpen] = useState(false)

  useEffect(() => {
    setLocalKw(keyword)
  }, [keyword])

  // Debounce keyword input
  useEffect(() => {
    if (localKw === keyword) return
    const handle = window.setTimeout(() => {
      onKeywordChange(localKw)
    }, 400)
    return () => window.clearTimeout(handle)
  }, [localKw, keyword, onKeywordChange])

  // 点外面关闭面板
  useEffect(() => {
    if (!panelOpen) return
    const handler = (event: MouseEvent) => {
      if (!containerRef.current?.contains(event.target as Node)) {
        setPanelOpen(false)
        setPickingDimension(null)
      }
    }
    window.addEventListener('mousedown', handler)
    return () => window.removeEventListener('mousedown', handler)
  }, [panelOpen])

  // ESC 关闭/回退
  useEffect(() => {
    if (!panelOpen) return
    const handler = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        if (pickingDimension) setPickingDimension(null)
        else setPanelOpen(false)
      }
    }
    window.addEventListener('keydown', handler)
    return () => window.removeEventListener('keydown', handler)
  }, [panelOpen, pickingDimension])

  const handleDateChange = (field: 'from' | 'to', value: string) => {
    const newMs = parseInputDate(value, field === 'to')
    if (newMs == null) return
    onRangeChange({
      preset: 'custom',
      date_from_ms: field === 'from' ? newMs : range.date_from_ms,
      date_to_ms: field === 'to' ? newMs : range.date_to_ms,
    })
  }

  const openPanel = () => {
    setPanelOpen(true)
    setPickingDimension(null)
  }

  const handleApplyValue = (dim: FilterDimension, value: string) => {
    if (dim === 'skill_type') {
      // value 形如 "asset_plugin_type:skill" 或 "resource_type:plugin"，空串 = 全部
      if (!value) {
        onSkillTypeFilterChange({ kind: 'all' })
      } else {
        const [kind, raw] = value.split(':') as [
          'asset_plugin_type' | 'resource_type',
          string,
        ]
        onSkillTypeFilterChange({ kind, value: raw })
      }
    } else if (dim === 'action') onActionFilterChange(value)
    else if (dim === 'result') onResultFilterChange(value)
    else if (dim === 'source') onSourceFilterChange(value)
    setPickingDimension(null)
    setPanelOpen(false)
  }

  // 已选筛选条件
  const activePills: { key: string; label: string; value: string; onClear: () => void }[] = []
  if (skillTypeFilter.kind !== 'all') {
    activePills.push({
      key: 'skill_type',
      label: dimensionLabel('skill_type'),
      value: skillTypeLabel(skillTypeFilter),
      onClear: () => onSkillTypeFilterChange({ kind: 'all' }),
    })
  }
  if (actionFilter) {
    activePills.push({
      key: 'action',
      label: dimensionLabel('action'),
      value: auditLabel(t, 'actions', actionFilter),
      onClear: () => onActionFilterChange(''),
    })
  }
  if (resultFilter) {
    activePills.push({
      key: 'result',
      label: dimensionLabel('result'),
      value: auditLabel(t, 'results', resultFilter),
      onClear: () => onResultFilterChange(''),
    })
  }
  if (sourceFilter) {
    activePills.push({
      key: 'source',
      label: dimensionLabel('source'),
      value: auditLabel(t, 'sources', sourceFilter),
      onClear: () => onSourceFilterChange(''),
    })
  }

  // 当前正选维度对应的值列表
  let valueOptions: ReadonlyArray<{ value: string; label: string }> = []
  if (pickingDimension === 'skill_type') {
    valueOptions = SKILL_TYPE_OPTIONS.map(opt =>
      opt.kind === 'all'
        ? { value: '', label: t('audit.all') }
        : { value: `${opt.kind}:${opt.value}`, label: skillTypeLabel(opt) },
    )
  } else if (pickingDimension === 'action') {
    valueOptions = ACTION_OPTIONS.map(o => ({ value: o.value, label: o.value ? auditLabel(t, 'actions', o.value) : t('audit.all') }))
  } else if (pickingDimension === 'result') {
    valueOptions = RESULT_OPTIONS.map(o => ({ value: o.value, label: o.value ? auditLabel(t, 'results', o.value) : t('audit.all') }))
  } else if (pickingDimension === 'source') {
    valueOptions = SOURCE_OPTIONS.map(o => ({ value: o.value, label: o.value ? auditLabel(t, 'sources', o.value) : t('audit.all') }))
  }

  const inputPrefixText = pickingDimension ? `${dimensionLabel(pickingDimension)}:` : ''

  return (
    <div className="flex flex-col gap-3">
      {/* 已选筛选条件 */}
      {activePills.length > 0 ? (
        <div className="flex flex-wrap items-center gap-2">
          {activePills.map(p => (
            <ActiveFilterPill key={p.key} label={p.label} value={p.value} onClear={p.onClear} />
          ))}
        </div>
      ) : null}

      {/* 搜索框（含筛选面板） + 日期 + 导出 */}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
        <div ref={containerRef} className="relative min-w-0 flex-[6]">
          {/* 搜索框本体 */}
          <div
            className={`flex h-10 w-full items-center gap-2 rounded-lg border bg-white pl-3.5 pr-3 ${
              panelOpen
                ? 'border-[#4F46E5] ring-2 ring-[#E0E7FF]'
                : 'border-[#E5E7EB]'
            }`}
            onClick={openPanel}
          >
            <Search className="h-4 w-4 shrink-0 text-[#9CA3AF]" aria-hidden />
            {/* 已选维度的前缀 */}
            {pickingDimension ? (
              <span className="inline-flex items-center gap-1 text-sm text-[#0950DE]">
                <span className="font-medium">{inputPrefixText}</span>
                <button
                  type="button"
                  onClick={e => {
                    e.stopPropagation()
                    setPickingDimension(null)
                  }}
                  className="rounded p-0.5 text-[#6B7280] hover:bg-slate-100"
                  aria-label={t('audit.filters.backToDimensions')}
                >
                  <ChevronLeft className="h-3 w-3" />
                </button>
              </span>
            ) : null}
            {/* keyword 输入：仅在未选维度时可输入 */}
            <input
              type="text"
              value={pickingDimension ? '' : localKw}
              onChange={e => {
                if (pickingDimension) return
                setLocalKw(e.target.value)
              }}
              onFocus={openPanel}
              placeholder={
                pickingDimension
                  ? t('audit.filters.selectValue')
                  : t('audit.filters.search')
              }
              readOnly={Boolean(pickingDimension)}
              className="h-full flex-1 bg-transparent text-sm text-[#111827] placeholder:text-[#9CA3AF] focus:outline-none"
            />
          </div>

          {/* 筛选面板 */}
          {panelOpen ? (
            <div className="absolute left-0 right-0 top-full z-30 mt-2 rounded-xl border border-[#E5E7EB] bg-white py-1.5 shadow-lg">
              {pickingDimension == null ? (
                <>
                  <div className="px-3 py-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#9CA3AF]">
                    {t('audit.filters.selectDimension')}
                  </div>
                  {(['skill_type', 'action', 'result', 'source'] as FilterDimension[]).map(d => (
                    <button
                      key={d}
                      type="button"
                      onClick={() => setPickingDimension(d)}
                      className="block w-full px-3 py-2 text-left text-sm text-[#111827] hover:bg-[#F9FAFB]"
                    >
                      {dimensionLabel(d)}
                    </button>
                  ))}
                </>
              ) : (
                <>
                  <div className="flex items-center gap-1 px-3 py-1.5 text-[11px] font-semibold uppercase tracking-wider text-[#9CA3AF]">
                    <button
                      type="button"
                      onClick={() => setPickingDimension(null)}
                      className="inline-flex items-center gap-0.5 text-[11px] text-[#6B7280] hover:text-[#0950DE]"
                    >
                      <ChevronLeft className="h-3 w-3" />
                      {t('audit.filters.back')}
                    </button>
                    <span className="ml-2">{t('audit.filters.values', { dimension: dimensionLabel(pickingDimension) })}</span>
                  </div>
                  <div className="max-h-72 overflow-y-auto">
                    {valueOptions.map(opt => (
                      <button
                        key={opt.value}
                        type="button"
                        onClick={() =>
                          handleApplyValue(pickingDimension, opt.value)
                        }
                        className="block w-full px-3 py-2 text-left text-sm text-[#111827] hover:bg-[#F9FAFB]"
                      >
                        {opt.label}
                      </button>
                    ))}
                  </div>
                </>
              )}
            </div>
          ) : null}
        </div>

        {/* 日期范围 + 导出 */}
        <div className="flex items-center gap-2">
          <button
            ref={dateAnchorRef}
            type="button"
            aria-label={t('audit.dates.selectRange')}
            onClick={() => setRangePickerOpen(true)}
            className="flex h-10 items-center gap-2 rounded-lg border border-[#E5E7EB] bg-white px-3 text-sm text-[#111827] hover:border-[#9CA3AF] focus:border-[#4F46E5] focus:outline-none focus:ring-2 focus:ring-[#E0E7FF]"
          >
            <span>{formatDate(range.date_from_ms)}</span>
            <span className="text-xs text-[#9CA3AF]">~</span>
            <span>{formatDate(range.date_to_ms)}</span>
            <Calendar className="ml-1 h-4 w-4 text-[#6B7280]" aria-hidden />
          </button>
          <RangeDayPicker
            anchorEl={dateAnchorRef.current}
            open={rangePickerOpen}
            onClose={() => setRangePickerOpen(false)}
            range={range}
            onChange={onRangeChange}
          />

          <button
            type="button"
            onClick={onExport}
            disabled={exporting}
            className="inline-flex h-10 items-center gap-1.5 rounded-lg border border-[#D1D5DB] bg-white px-4 text-sm font-medium text-[#374151] hover:border-[#9CA3AF] hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-60"
          >
            <Download className="h-4 w-4" aria-hidden />
            {exporting ? t('audit.exporting') : t('audit.export')}
          </button>
        </div>
      </div>
    </div>
  )
}
