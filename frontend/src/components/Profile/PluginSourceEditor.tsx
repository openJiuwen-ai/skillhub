// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useMemo, useRef, useState } from 'react'
import { useMutation, useQuery } from 'react-query'
import { useTranslation } from 'react-i18next'
import { isAxiosError } from 'axios'
import { Folder, Package } from 'lucide-react'
import { discoverPluginSource, savePluginSource, type RepositorySyncStatus } from '@/api/officialPluginSync'
import { isPublicGitCloneUrl } from '@/utils/gitUrlSafety'
import { isValidGitSkillsSubpath } from '@/utils/gitSkillsSubpathSafety'

const input = 'mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-slate-900 focus:border-blue-600 focus:outline-none read-only:bg-slate-100'
const primary = 'shrink-0 rounded-lg bg-blue-700 px-4 py-2 text-white disabled:opacity-50'

function contains(parent: string, path: string) {
  return parent === '.' || path === parent || path.startsWith(parent + '/')
}

export function directoryOptions(roots: string[]) {
  const paths = new Set<string>()
  for (const root of roots) {
    if (!isValidGitSkillsSubpath(root)) continue
    let path = root
    paths.add(path)
    while (path.includes('/')) {
      path = path.slice(0, path.lastIndexOf('/'))
      paths.add(path)
    }
  }
  return [...paths].sort((a, b) => a.replaceAll('/', '\0').localeCompare(b.replaceAll('/', '\0')))
}

export function PluginSourceEditor({ source, onCancel, onSaved }: {
  source?: RepositorySyncStatus; onCancel: () => void; onSaved: () => Promise<void>
}) {
  const { t } = useTranslation()
  const [url, setUrl] = useState(source?.repo_url ?? '')
  const [branch, setBranch] = useState(source?.branch ?? '')
  const branchChanged = !!source && branch.trim() !== source.branch
  const [target, setTarget] = useState(url)
  const [automatic, setAutomatic] = useState(!source || source.directories.includes('.'))
  const [selected, setSelected] = useState(source?.directories.filter(path => path !== '.') ?? [])
  const [webhook, setWebhook] = useState(!!source?.webhook_configured)
  const [manualProject, setManualProject] = useState('')
  const secret = useRef<HTMLInputElement>(null)
  const scan = useQuery(['official-source-scan', target, branch.trim()], () => discoverPluginSource(target, branch.trim()), {
    enabled: !!target, retry: false, cacheTime: 0, refetchOnWindowFocus: false,
  })
  const roots = scan.data?.roots
  const projectId = scan.data?.project_id || source?.project_id
  const failure = isAxiosError(scan.error) && scan.error.response?.data?.detail?.error
  const scanError = ['scanHost', 'scanAccess', 'scanDefault', 'scanBranch'].includes(failure) ? failure : 'scanError'
  const available = useMemo(() => directoryOptions(roots ?? []).filter(path => path !== '.'), [roots])
  // A temporary manifest error must not change a saved scope when editing credentials.
  const missing = (source?.directories ?? []).filter(path => path !== '.' && !available.includes(path))
  const options = [...available, ...missing]
  const canEdit = roots && (roots.length > 0 || !!source)
  const valid = isPublicGitCloneUrl(url.trim()) && /^https:\/\/gitcode\.com\/[^/?#]+\/[^/?#]+\/?$/.test(url.trim())
  const chosen = automatic ? ['.'] : selected.filter(path => options.includes(path))
  const save = useMutation(async () => {
    if (!scan.data) return
    await savePluginSource({
      source_key: source?.source_key, repo_url: target, branch: branch.trim(), head: scan.data.head, directories: chosen,
      project_id: projectId || (webhook ? manualProject.trim() : ''),
      webhook_secret: webhook ? secret.current?.value || undefined : '',
    })
  }, { onSuccess: onSaved })
  const busy = scan.isFetching || save.isLoading

  function toggle(path: string) {
    setSelected(previous => previous.includes(path)
      ? previous.filter(dir => dir !== path)
      : [...previous.filter(dir => !contains(path, dir)), path])
  }

  return (
    <form className="mt-3 space-y-3 rounded-xl border border-slate-200 bg-slate-50 p-4" onSubmit={event => {
      event.preventDefault()
      if (busy || !valid) return
      if (!target || !scan.data) {
        if (target) void scan.refetch()
        else setTarget(url.trim())
      } else if (chosen.length) save.mutate()
    }}>
      <div className="flex flex-wrap items-end gap-2">
        <label className="min-w-0 flex-[2_1_16rem] font-medium">{t('officialSync.repoUrl')}
          <input type="url" required className={input} readOnly={!!source} value={url} disabled={save.isLoading}
            placeholder="https://gitcode.com/openJiuwen/agent-plugin.git"
            onChange={e => {
              setUrl(e.target.value); setTarget(''); setManualProject(''); setWebhook(false)
              setAutomatic(true); setSelected([]); save.reset()
            }} />
        </label>
        <label className="min-w-0 flex-[1_1_10rem] font-medium">{t('officialSync.branch')}
          <input className={input} maxLength={256} value={branch} disabled={save.isLoading}
            placeholder={t('officialSync.defaultBranch')}
            onChange={e => {
              setBranch(e.target.value)
              setTarget('')
              save.reset()
            }} />
        </label>
        <button type="button" className={primary} disabled={!valid || busy}
          onClick={() => { save.reset(); if (target) void scan.refetch(); else setTarget(url.trim()) }}>
          {t(scan.isFetching ? 'officialSync.scanning' : 'officialSync.scan')}
        </button>
      </div>
      {url && !valid && <p role="alert" className="text-red-700">{t('officialSync.badUrl')}</p>}
      {branchChanged && <p className="text-amber-700">{t('officialSync.branchChanged')}</p>}
      {scan.isError && <p role="alert" className="text-red-700">{t('officialSync.' + scanError)}</p>}
      {scan.data && <p className="break-all text-xs">
        {t('officialSync.scannedBranch', { branch: scan.data.branch })}
        {projectId && <> · {t('officialSync.projectId')} <span className="font-mono">{projectId}</span></>}
      </p>}
      {scan.data && !projectId && <p role="status" className="text-xs text-amber-800">
        {t('officialSync.projectIdMissing')}
      </p>}
      {roots && !roots.length && <p role="status">{t('officialSync.empty')}</p>}
      {canEdit && <>
        <fieldset disabled={busy}>
          <legend className="font-medium text-slate-900">{t('officialSync.scope')}</legend>
          <div className="my-2 flex flex-wrap gap-x-5 gap-y-2">
            <label className="flex cursor-pointer items-center gap-2">
              <input type="radio" name="scope" value="auto" checked={automatic} onChange={() => setAutomatic(true)} />
              {t('officialSync.auto')}
            </label>
            {!!options.length && <label className="flex cursor-pointer items-center gap-2">
              <input type="radio" name="scope" value="manual" checked={!automatic} onChange={() => setAutomatic(false)} />
              {t('officialSync.directories')}
            </label>}
          </div>
          <p className="my-2 text-xs">{t(automatic ? 'officialSync.autoHelp' : 'officialSync.recursive')}</p>
          {automatic ? <ul className="max-h-48 overflow-auto rounded-lg border border-slate-200 bg-white p-3">
            {roots.map(path => <li key={path} className="flex items-center gap-2 py-1">
              <Package size={15} className="shrink-0 text-slate-500" />
              <span className="break-all font-mono">{path === '.' ? t('officialSync.root') : path}</span>
            </li>)}
          </ul> : <div className="max-h-64 overflow-auto rounded-lg border border-slate-200 bg-white py-1">
            {options.map(path => {
              const inherited = chosen.some(parent => parent !== path && contains(parent, path))
              const unit = roots.includes(path)
              const Icon = unit ? Package : Folder
              return (
                <label key={path} className="flex cursor-pointer items-center gap-2 py-1.5 pr-2 hover:bg-blue-50"
                  style={{ paddingLeft: 12 + Math.min(6, path.split('/').length - 1) * 16 }} title={path}>
                  <input type="checkbox" aria-label={path} checked={inherited || chosen.includes(path)}
                    disabled={inherited} onChange={() => toggle(path)} />
                  <Icon size={15} className="shrink-0 text-slate-500" />
                  <span className="break-all font-mono">{path === '.' ? t('officialSync.root') : path.split('/').pop()}</span>
                  {missing.includes(path) && <span className="ml-auto text-xs text-amber-700">
                    {t('officialSync.unavailableDirectory')}
                  </span>}
                  {unit && <span className="ml-auto text-xs text-slate-500">manifest.json</span>}
                </label>
              )
            })}
          </div>}
          {!automatic && <p className="mt-1 break-all text-xs">{chosen.join(' · ')}</p>}
        </fieldset>
        <label className="flex items-center gap-2">
          <input type="checkbox" checked={webhook} onChange={e => setWebhook(e.target.checked)} />
          {t('officialSync.webhook')}
        </label>
        {webhook && <div className="space-y-2">
          <p className="break-all text-xs">{t('officialSync.webhookHelp')} <code>/api/v1/webhooks/gitcode</code></p>
          <div className={projectId ? 'grid' : 'grid gap-3 sm:grid-cols-2'}>
            {!projectId && <label>{t('officialSync.projectId')}
              <input className={input} value={manualProject} inputMode="numeric"
                required pattern="[1-9][0-9]{0,18}" onChange={e => setManualProject(e.target.value)} />
            </label>}
            <label>Webhook Secret
              <input className={input} type="password" autoComplete="new-password" ref={secret} maxLength={1024}
                required={!source?.webhook_configured} placeholder={source?.webhook_configured ? t('officialSync.keep') : ''} />
            </label>
          </div>
        </div>}
      </>}
      {save.isError && <p role="alert" className="text-red-700">
        {t(isAxiosError(save.error) && save.error.response?.status === 409 ? 'officialSync.conflict' : 'officialSync.saveError')}
      </p>}
      <div className="flex justify-end gap-4">
        <button type="button" disabled={save.isLoading} onClick={onCancel}>{t('officialSync.cancel')}</button>
        {canEdit ? <button type="submit" className={primary} disabled={!chosen.length || busy || scan.isError}>
          {t(save.isLoading ? 'officialSync.saving' : 'officialSync.save')}
        </button> : null}
      </div>
    </form>
  )
}
