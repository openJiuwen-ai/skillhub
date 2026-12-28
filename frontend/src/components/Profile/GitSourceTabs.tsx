// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { useState, type ReactNode } from 'react'
import { Tab, Tabs } from '@mui/material'
import { BookOpen, Package } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { useQuery } from 'react-query'
import { getOfficialSync } from '@/api/officialPluginSync'
import { OfficialPluginSync, running } from './OfficialPluginSync'

export function GitSourceTabs({ userId, isAdmin, children }: {
  userId?: string; isAdmin: boolean; children: ReactNode
}) {
  const { t } = useTranslation()
  const [active, setActive] = useState<'plugins' | 'skills'>('plugins')
  const query = useQuery(['official-plugin-sync', userId], getOfficialSync, {
    enabled: isAdmin,
    staleTime: 0,
    refetchInterval: state => state?.repositories.some(repo => running(repo.status)) ? 2500 : false,
    retry: 1,
  })
  if (!isAdmin || query.data?.enabled === false) return <>{children}</>
  if (query.isLoading) return <p role="status" className="text-sm text-slate-500">{t('plugins.loading')}</p>
  return (
    <>
      <Tabs value={active} onChange={(_, value) => setActive(value)} aria-label={t('profile.gitSourcesTitle')}
        sx={{ minHeight: 42, mb: 2.5, borderBottom: '1px solid #E5E7EB',
          '& .MuiTab-root': { minHeight: 42, textTransform: 'none', fontSize: 14, fontWeight: 500, py: 1 },
          '& .Mui-selected': { color: '#1E54F9' }, '& .MuiTabs-indicator': { bgcolor: '#1E54F9' } }}>
        <Tab id="plugins-tab" aria-controls="plugins-panel" value="plugins" label={t('officialSync.pluginsTab')}
          icon={<Package size={16} />} iconPosition="start" />
        <Tab id="skills-tab" aria-controls="skills-panel" value="skills" label={t('officialSync.skillsTab')}
          icon={<BookOpen size={16} />} iconPosition="start" />
      </Tabs>
      <div id="plugins-panel" role="tabpanel" aria-labelledby="plugins-tab" hidden={active !== 'plugins'}>
        {query.data && <OfficialPluginSync data={query.data} refresh={async () => { await query.refetch() }} />}
        {query.isError && <p role="alert" className="text-red-600">{t('officialSync.error')}</p>}
      </div>
      <div id="skills-panel" role="tabpanel" aria-labelledby="skills-tab" hidden={active !== 'skills'}>
        {children}
      </div>
    </>
  )
}
