// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation } from 'react-query'
import { Plus, RefreshCw } from 'lucide-react'
import dayjs from 'dayjs'
import { requestOfficialSync, type RepositorySyncStatus, type SyncStatus } from '@/api/officialPluginSync'
import { PluginSourceEditor } from './PluginSourceEditor'

export const running = (status: RepositorySyncStatus['status']) => status === 'running' || status === 'queued'
const skippedResults = [
  'same_version', 'deleted', 'rollback', 'invalid_version', 'invalid_manifest', 'unbound_asset_skipped',
]

export function OfficialPluginSync({ data, refresh }: { data: SyncStatus; refresh: () => Promise<void> }) {
  const { t } = useTranslation()
  const [editing, setEditing] = useState<RepositorySyncStatus | 'new' | null>(null)
  return (
    <section className="mb-5 rounded-xl border border-slate-200 bg-white p-4 text-[13px] text-slate-600">
      <div className="flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-slate-900">{t('officialSync.title')}</h3>
        <button type="button" disabled={!!editing} onClick={() => setEditing('new')}
          className="flex items-center gap-1 font-medium text-blue-700 disabled:opacity-50">
          <Plus size={15} />{t('officialSync.add')}
        </button>
      </div>
      <p className="mt-2 text-xs leading-5">{t('officialSync.syncHelp')}</p>
      {editing && <PluginSourceEditor source={editing === 'new' ? undefined : editing}
        onCancel={() => setEditing(null)} onSaved={async () => { setEditing(null); await refresh() }} />}
      {data.repositories.map(repo => (
        <RepositorySync key={repo.source_key} data={repo}
          onEdit={editing ? undefined : () => setEditing(repo)} onSuccess={refresh} />
      ))}
    </section>
  )
}

function RepositorySync({ data, onSuccess, onEdit }: {
  data: RepositorySyncStatus; onSuccess: () => Promise<void>; onEdit?: () => void
}) {
  const { t } = useTranslation()
  const request = useMutation(() => requestOfficialSync(data.source_key), { onSuccess })
  const busy = request.isLoading || running(data.status)
  const { report } = data
  const counts = report?.counts ?? {}
  const skipped = skippedResults.reduce((n, key) => n + (counts[key] ?? 0), 0)
  const issues = Object.entries(counts).reduce((n, [key, value]) =>
    skippedResults.includes(key) || ['submitted', 'no_changes'].includes(key) ? n : n + value, 0)
  return (
    <div className="mt-4 border-t border-slate-100 pt-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0 flex-1">
          <p className="break-all font-medium text-slate-900">
            {data.repo} · {data.branch || t('officialSync.defaultBranch')}
          </p>
          <p className="mt-1 break-all text-xs">
            {data.directories.includes('.') ? t('officialSync.auto') : data.directories.join(' · ')}
          </p>
        </div>
        <button type="button" disabled={busy || !onEdit} onClick={onEdit}
          className="text-blue-700 disabled:opacity-50">{t('officialSync.edit')}</button>
        <button type="button" disabled={busy || !onEdit} onClick={() => request.mutate()}
          className="flex items-center gap-2 rounded-lg bg-[#1E54F9] px-4 py-2 text-white disabled:opacity-60">
          <RefreshCw size={14} className={busy ? 'animate-spin' : ''} />
          {t(busy ? 'officialSync.busy' : 'officialSync.run')}
        </button>
      </div>
      <div className="mt-3 flex flex-wrap gap-x-5 text-xs">
        {data.last_completed && <span>{t('officialSync.last')} {dayjs.unix(data.last_completed).format('YYYY-MM-DD HH:mm')}</span>}
        {data.next_daily && <span>{t('officialSync.next')} {dayjs.unix(data.next_daily).format('YYYY-MM-DD HH:mm')}</span>}
      </div>
      {!data.project_id && <p className="mt-2 text-xs text-amber-800">{t('officialSync.projectIdMissing')}</p>}
      {report && !busy && <div aria-live="polite" className="mt-2">
        {counts.no_changes ? t('officialSync.current') : t('officialSync.result', {
          sent: counts.submitted ?? 0, skipped, issues,
        })}
        {report.issues.map(({ path, reason, plugin_id, bound_source }, i) => (
          <p className="mt-1 break-all text-amber-800" key={i}>
            {path}{plugin_id && ` · ID ${plugin_id}`} · {t('officialSync.' + reason, reason)}
            {bound_source && <> {t('officialSync.boundSource')} {bound_source}</>}
          </p>
        ))}
      </div>}
      {request.isError && <p role="alert" className="text-red-600">{t('officialSync.error')}</p>}
    </div>
  )
}
