// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import assert from 'node:assert/strict'
import { mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import test from 'node:test'
import { build } from 'esbuild'
import React from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from 'react-query'
import { createInstance } from 'i18next'

// Use the same package entry points as the CommonJS test bundle so contexts are shared.
const require = createRequire(import.meta.url)
const { StaticRouter } = require('react-router-dom')
const { I18nextProvider, initReactI18next } = require('react-i18next')

const h = React.createElement
const range = { preset: 'custom', date_from_ms: Date.UTC(2026, 10, 1) - 28_800_000, date_to_ms: Date.UTC(2026, 10, 8) - 28_800_001 }
const item = {
  event_id: 'event-1', event_type: 'SKILL_MODERATION', action: 'APPROVE',
  operator_id: 'user-1', operator_name: 'reviewer01', result: 'SUCCESS',
  resource_type: 'agent-template', resource_id: 'asset-uuid', resource_version: 'all',
  asset_display_name: '客户 Skill', source_channel: 'background',
  created_at_ms: range.date_from_ms, duration_ms: 963,
}

test('audit UI follows the selected language without changing audit data', async t => {
  const resources = {}
  for (const language of ['en-US', 'zh-CN']) {
    resources[language] = { translation: JSON.parse(await readFile(resolve(`src/locales/${language}.json`), 'utf8')) }
  }
  const i18n = createInstance()
  await i18n.use(initReactI18next).init({ resources, lng: 'en-US', fallbackLng: 'zh-CN', interpolation: { escapeValue: false } })
  const components = ['AuditLogTab', 'AuditLogTable', 'AuditSearchBar', 'AuditStatsCards', 'AuditLogDetailDrawer', 'RangeDayPicker', 'badges', 'labels']
  const bundled = await build({
    stdin: {
      contents: components.map(name => `export * from './src/components/AuditLog/${name}'`).join(';') + ";export * from './src/api/audit';export * from './src/api/client'",
      resolveDir: resolve('.'), loader: 'ts',
    },
    bundle: true, write: false, platform: 'node', format: 'cjs', packages: 'external', jsx: 'automatic',
    alias: { '@': resolve('src') },
    define: { 'import.meta': '{"env":{}}' },
    plugins: [{
      name: 'audit-calendar-ssr-portal',
      setup(builder) {
        builder.onLoad({ filter: /RangeDayPicker\.tsx$/ }, async ({ path }) => ({
          // SSR has no portal target. Replace only the popover shell, retaining
          // the real DateCalendar, Dayjs adapter and MUI locale text.
          contents: (await readFile(path, 'utf8')).replace("import { Popover } from '@mui/material'", 'const Popover = ({ open, children }: { open: boolean; children: React.ReactNode }) => open ? children : null'),
          loader: 'tsx',
        }))
      },
    }],
  })
  const bundlePath = resolve(`node_modules/.cache/audit-i18n-${process.pid}.cjs`)
  await mkdir(resolve('node_modules/.cache'), { recursive: true })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, cacheTime: Infinity } } })
  try {
    await writeFile(bundlePath, bundled.outputFiles[0].text)
    const modules = createRequire(import.meta.url)(bundlePath)
    const render = (Component, props = {}, queryClient = client) => renderToStaticMarkup(
      h(I18nextProvider, { i18n }, h(QueryClientProvider, { client: queryClient }, h(StaticRouter, { location: '/profile?tab=audit-log' }, h(Component, props)))),
    )
    const { AuditLogTab, AuditLogTable, AuditSearchBar, buildLast7DaysRange, AuditStatsCards, AuditLogDetailDrawer, RangeDayPicker, auditLabel, auditErrorMessage } = modules
    const badges = modules
    const api = modules

    await t.test('Chinese and English audit keys are complete and have matching interpolation fields', () => {
      const leaves = (object, prefix = '') => Object.entries(object).flatMap(([key, value]) =>
        typeof value === 'string' ? [[prefix + key, value]] : leaves(value, `${prefix}${key}.`))
      const en = leaves(resources['en-US'].translation.audit)
      const zh = new Map(leaves(resources['zh-CN'].translation.audit))
      assert.deepEqual(en.map(([key]) => key).sort(), [...zh.keys()].sort())
      for (const [key, value] of en) {
        assert.ok(value && zh.get(key), key)
        assert.doesNotMatch(value, /[\u3400-\u9fff]/u, key)
        assert.deepEqual(value.match(/{{\w+}}/g), zh.get(key).match(/{{\w+}}/g), key)
      }
    })

    await t.test('table columns, actions, statuses and object types change language while names and IDs stay intact', async () => {
      const props = { items: [item], onOpenDetail() {} }
      const en = render(AuditLogTable, props)
      for (const label of ['Object type', 'All versions', 'Approve', 'Success', 'Expert', 'Background', 'View details', '客户 Skill', 'reviewer01']) assert.ok(en.includes(label), label)
      await i18n.changeLanguage('zh-CN')
      const zh = render(AuditLogTable, props)
      for (const label of ['对象类型', '全部版本', '审核通过', '成功', '专家', '后台', '查看详情', '客户 Skill', 'reviewer01']) assert.ok(zh.includes(label), label)
      const empty = render(AuditLogTable, { ...props, items: [] })
      assert.ok(empty.includes('当前条件下没有审计记录'))
      await i18n.changeLanguage('en-US')
      assert.ok(render(AuditLogTable, { ...props, items: [], loading: true }).includes('Loading…'))
      assert.ok(render(AuditLogTable, { ...props, items: [{ ...item, result: 'PARTIAL_FAILED' }] }).includes('Partially failed'))
    })

    await t.test('selected filter pills are translated again without storing localized labels in filter values', async () => {
      const filter = { kind: 'resource_type', value: 'agent-template' }
      const props = {
        keyword: 'reviewer01', range, skillTypeFilter: filter,
        actionFilter: 'APPROVE', resultFilter: 'SUCCESS', sourceFilter: 'background',
        onKeywordChange() {}, onRangeChange() {}, onExport() {}, onSkillTypeFilterChange() {},
        onActionFilterChange() {}, onResultFilterChange() {}, onSourceFilterChange() {},
      }
      const before = structuredClone(props.skillTypeFilter)
      const en = render(AuditSearchBar, props)
      for (const label of ['Skill type', 'Expert', 'Approve', 'Success', 'Background', 'Select date range', 'Export CSV', 'Clear Skill type filter']) assert.ok(en.includes(label), label)
      await i18n.changeLanguage('zh-CN')
      const zh = render(AuditSearchBar, props)
      for (const label of ['Skill 类型', '专家', '审核通过', '成功', '后台', '选择日期范围', '导出 CSV']) assert.ok(zh.includes(label), label)
      assert.deepEqual(filter, before)
      await i18n.changeLanguage('en-US')
      assert.ok(render(AuditSearchBar, { ...props, exporting: true }).includes('Exporting…'))
    })

    await t.test('statistics and cached record details follow language changes, preserving historical content', async () => {
      client.setQueryData(['audit-stats', range.date_from_ms, range.date_to_ms, '', '', '', '', '', ''], { total: 16, failed: 4, slow: 1, slow_threshold_ms: 3000 })
      client.setQueryData(['audit-log-detail', item.event_id], { ...item, detail: '历史摘要', request_id: 'req-1', extra: { note: '原始数据' } })
      const en = render(AuditStatsCards, { range })
      for (const label of ['Operations', 'Failed', 'Slow operations', '16', '4']) assert.ok(en.includes(label), label)
      const detail = render(AuditLogDetailDrawer, { eventId: item.event_id, onClose() {} })
      for (const label of ['Audit log', 'Audit record details', 'Actor', 'Technical information', 'Resource ID', 'Request ID', 'Extra information', 'All versions', 'Copy', '历史摘要', '原始数据', 'req-1']) assert.ok(detail.includes(label), label)
      await i18n.changeLanguage('zh-CN')
      assert.ok(render(AuditStatsCards, { range }).includes('慢操作'))
      assert.ok(render(AuditLogDetailDrawer, { eventId: item.event_id, onClose() {} }).includes('技术信息'))
      await i18n.changeLanguage('en-US')
    })

    await t.test('statistics errors render once, follow language changes and preserve server messages', async () => {
      const http = modules.getApiClient()
      const previous = http.defaults.adapter
      try {
        for (const message of [undefined, 'Statistics service unavailable']) {
          const errorClient = new QueryClient({
            defaultOptions: { queries: { retry: false, retryOnMount: false, cacheTime: Infinity } },
          })
          const statsKey = ['audit-stats', range.date_from_ms, range.date_to_ms, '', '', '', '', '', '']
          const calls = []
          http.defaults.adapter = async config => {
            calls.push({ url: config.url, params: config.params })
            return { data: { code: 503, message }, status: 200, statusText: 'OK', headers: {}, config }
          }
          try {
            await assert.rejects(
              errorClient.fetchQuery(statsKey, () => api.getAdminAuditStats(range)),
              error => error instanceof api.AuditApiError && error.status === 503,
            )
            await i18n.changeLanguage('en-US')
            const en = render(AuditStatsCards, { range }, errorClient)
            const enMessage = message || 'Failed to load audit statistics (code 503)'
            assert.equal(en.split(enMessage).length - 1, 1)
            assert.equal((en.match(/role="alert"/g) || []).length, 1)
            assert.equal((en.match(/>—</g) || []).length, 3)
            await i18n.changeLanguage('zh-CN')
            const zh = render(AuditStatsCards, { range }, errorClient)
            assert.ok(zh.includes(message || '审计统计加载失败（code 503）'))
            assert.equal((zh.match(/role="alert"/g) || []).length, 1)
            assert.equal(calls.length, 1, 'language changes must not request statistics again')
            assert.deepEqual(calls[0], {
              url: '/audit/stats', params: { date_from_ms: range.date_from_ms, date_to_ms: range.date_to_ms },
            })
          } finally {
            errorClient.clear()
          }
        }
      } finally {
        http.defaults.adapter = previous
        await i18n.changeLanguage('en-US')
      }
    })

    await t.test('statistics failure leaves the audit list visible and the error clears after recovery', async () => {
      const http = modules.getApiClient()
      const previous = http.defaults.adapter
      const integrationClient = new QueryClient({
        defaultOptions: { queries: { retry: false, retryOnMount: false, cacheTime: Infinity } },
      })
      const currentRange = buildLast7DaysRange()
      const statsKey = ['audit-stats', currentRange.date_from_ms, currentRange.date_to_ms, '', '', '', '', '', '']
      const listKey = ['audit-logs', '', currentRange.date_from_ms, currentRange.date_to_ms, '', '', '', '', '', 1, 50]
      http.defaults.adapter = async config => ({
        data: config.url === '/audit/stats'
          ? { code: 503 }
          : { code: 200, data: { items: [item], total: 1, page: 1, page_size: 50 } },
        status: 200, statusText: 'OK', headers: {}, config,
      })
      try {
        await assert.rejects(integrationClient.fetchQuery(statsKey, () => api.getAdminAuditStats(currentRange)))
        await integrationClient.fetchQuery(listKey, () => api.getAdminAuditLogs({ ...currentRange, page: 1, page_size: 50 }))
        const failed = render(AuditLogTab, {}, integrationClient)
        assert.ok(failed.includes('Failed to load audit statistics (code 503)'))
        for (const label of ['客户 Skill', 'reviewer01', 'Approve', 'View details']) assert.ok(failed.includes(label), label)
        assert.equal((failed.match(/role="alert"/g) || []).length, 1)
        integrationClient.setQueryData(statsKey, { total: 1, failed: 0, slow: 0, slow_threshold_ms: 3000 })
        const recovered = render(AuditLogTab, {}, integrationClient)
        assert.doesNotMatch(recovered, /role="alert"|Failed to load audit statistics/)
        assert.ok(recovered.includes('客户 Skill'))
      } finally {
        http.defaults.adapter = previous
        integrationClient.clear()
      }
    })

    await t.test('successful zero statistics show zero values without an error alert', () => {
      const zeroClient = new QueryClient({ defaultOptions: { queries: { cacheTime: Infinity } } })
      try {
        zeroClient.setQueryData(
          ['audit-stats', range.date_from_ms, range.date_to_ms, '', '', '', '', '', ''],
          { total: 0, failed: 0, slow: 0, slow_threshold_ms: 3000 },
        )
        const html = render(AuditStatsCards, { range }, zeroClient)
        assert.equal((html.match(/>0</g) || []).length, 3)
        assert.doesNotMatch(html, /role="alert"|>—</)
      } finally {
        zeroClient.clear()
      }
    })

    await t.test('calendar month, weekday, navigation and shortcut text use the active locale', async () => {
      const props = { anchorEl: null, open: true, range, onClose() {}, onChange() {} }
      const before = structuredClone(range)
      const en = render(RangeDayPicker, props)
      for (const label of ['November', 'Next month', 'Previous month', 'Monday', 'Select a start date', 'Last 7 days', 'Last 30 days', 'Today', 'Clear']) assert.ok(en.includes(label), label)
      await i18n.changeLanguage('zh-CN')
      const zh = render(RangeDayPicker, props)
      for (const label of ['十一月', '下个月', '上个月', '星期一', '开始日期', '近 7 天', '近 30 天', '今日', '清空']) assert.ok(zh.includes(label), label)
      assert.deepEqual(range, before)
      await i18n.changeLanguage('en-US')
    })

    await t.test('display helpers preserve unknown enums, identifiers and deletion navigation rules', async () => {
      for (const group of ['actions', 'sources', 'objectTypes', 'eventTypes']) assert.equal(auditLabel(i18n.t, group, 'FUTURE_VALUE'), 'FUTURE_VALUE')
      const object = badges.pickObjectDisplay(item, i18n.t)
      assert.equal(object.slug, 'asset-uuid')
      assert.equal(object.text, '客户 Skill')
      assert.equal(object.clickable, true)
      assert.equal(badges.pickObjectDisplay({ ...item, action: 'DELETE' }, i18n.t).clickable, false)
      assert.equal(badges.pickObjectDisplay({ resource_type: 'audit_log' }, i18n.t).text, 'Audit log')
      assert.equal(badges.pickObjectDisplay({ extra: { upload_filename: '客户.zip' } }, i18n.t).text, 'File 客户.zip')
      assert.equal(badges.getObjectTypeLabel({ ...item, asset_plugin_type: 'future-type' }, i18n.t), 'future-type')
      await i18n.changeLanguage('zh-CN')
      assert.equal(badges.pickObjectDisplay({ resource_type: 'audit_log' }, i18n.t).text, '审计日志')
      await i18n.changeLanguage('en-US')
    })

    await t.test('fallback errors switch language while server messages are preserved', async () => {
      const error = new api.AuditApiError('Audit request failed', 503, 'audit.errors.listCode')
      assert.equal(auditErrorMessage(error, i18n.t, 'load'), 'Failed to load audit logs (code 503)')
      await i18n.changeLanguage('zh-CN')
      assert.equal(auditErrorMessage(error, i18n.t, 'load'), '审计日志加载失败（code 503）')
      assert.equal(auditErrorMessage(new api.AuditApiError('Server diagnostic', 400), i18n.t, 'load'), 'Server diagnostic')
      await i18n.changeLanguage('en-US')
      assert.equal(auditErrorMessage({}, i18n.t, 'export'), 'Export failed')
    })

    await t.test('API filter values, pagination and Beijing day boundaries stay unchanged across languages', async () => {
      const { getApiClient } = modules
      const http = getApiClient()
      const previous = http.defaults.adapter
      const calls = []
      http.defaults.adapter = async config => {
        calls.push({ url: config.url, params: config.params })
        return { data: { code: 200, data: { items: [], total: 0, page: 2, page_size: 20 } }, status: 200, statusText: 'OK', headers: {}, config }
      }
      const query = { ...range, keyword: ' reviewer01 ', resource_type: 'agent-template', action: 'APPROVE', result: 'SUCCESS', source_channel: 'background', page: 2, page_size: 20 }
      try {
        await api.getAdminAuditLogs(query)
        await i18n.changeLanguage('zh-CN')
        await api.getAdminAuditLogs(query)
        assert.deepEqual(calls[0], calls[1])
        assert.deepEqual(calls[0], { url: '/audit/logs', params: { date_from_ms: range.date_from_ms, date_to_ms: range.date_to_ms, keyword: 'reviewer01', resource_type: 'agent-template', action: 'APPROVE', result: 'SUCCESS', source_channel: 'background', page: 2, page_size: 20 } })
        const sevenDays = buildLast7DaysRange()
        assert.equal((sevenDays.date_from_ms + 28_800_000) % 86_400_000, 0)
        assert.equal((sevenDays.date_to_ms + 28_800_001) % 86_400_000, 0)
        assert.equal(sevenDays.date_to_ms - sevenDays.date_from_ms + 1, 7 * 86_400_000)
      } finally {
        http.defaults.adapter = previous
      }
    })
  } finally {
    client.clear()
    try {
      await rm(bundlePath, { force: true })
    } catch (cleanupError) {
      // Report cleanup failures without replacing the original test failure.
      t.diagnostic(`Failed to remove audit test bundle: ${cleanupError.message}`)
    }
  }
})
