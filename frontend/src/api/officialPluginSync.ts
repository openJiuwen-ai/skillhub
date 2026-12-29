// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { getApiClient } from './client'
import { API_ENDPOINTS } from './config'

export interface RepositorySyncStatus {
  source_key: string
  project_id: string
  repo: string
  repo_url: string
  branch: string
  webhook_configured: boolean
  cursor: string | null
  directories: string[]
  status: 'idle' | 'queued' | 'running' | 'success' | 'failed'
  next_daily: number
  last_completed: number | null
  report: null | {
    counts: Record<string, number>
    issues: Array<{ path: string; reason: string; plugin_id?: string; bound_source?: string }>
  }
}

export interface SyncStatus {
  enabled: boolean
  repositories: RepositorySyncStatus[]
}

export async function getOfficialSync() {
  const { data } = await getApiClient().get<SyncStatus>(API_ENDPOINTS.PLUGINS.OFFICIAL_SYNC_STATUS)
  if (!Array.isArray(data?.repositories)) throw new Error('Invalid plugin sync status')
  return data
}

export async function requestOfficialSync(sourceKey: string) {
  await getApiClient().post(API_ENDPOINTS.PLUGINS.OFFICIAL_SYNC, undefined, { params: { source_key: sourceKey } })
}

export async function discoverPluginSource(repoUrl: string, branch: string) {
  return (await getApiClient().post<{ head: string; branch: string; roots: string[]; project_id: string }>(
    API_ENDPOINTS.PLUGINS.OFFICIAL_SYNC_DISCOVER, { repo_url: repoUrl, branch }, { timeout: 150000 },
  )).data
}

export async function savePluginSource(body: {
  repo_url: string; source_key?: string; head: string; branch: string; directories: string[]
  project_id: string; webhook_secret?: string
}) {
  await getApiClient().put(API_ENDPOINTS.PLUGINS.OFFICIAL_SYNC_SOURCES, body, { timeout: 150000 })
}
