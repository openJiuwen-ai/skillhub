// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import test from 'node:test'
import { build } from 'esbuild'
import { createInstance } from 'i18next'
import React from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from 'react-query'

const require = createRequire(import.meta.url)
const { I18nextProvider, initReactI18next } = require('react-i18next')
const h = React.createElement

test('Git sources separate plugins and skills, explain sync triggers and render localized results', async () => {
  const bundle = await build({
    stdin: {
      contents: "export * from './GitSourceTabs'; export * from './PluginSourceEditor'",
      resolveDir: resolve('src/components/Profile'),
    },
    alias: { '@': resolve('src') },
    bundle: true, write: false, platform: 'node', format: 'cjs', packages: 'external', jsx: 'automatic',
    define: { 'import.meta': '{"env":{}}' },
  })
  const mod = { exports: {} }
  new Function('module', 'require', bundle.outputFiles[0].text)(mod, require)
  const resources = {}
  for (const language of ['en-US', 'zh-CN']) {
    resources[language] = { translation: JSON.parse(await readFile(resolve(`src/locales/${language}.json`), 'utf8')) }
  }
  const i18n = createInstance()
  await i18n.use(initReactI18next).init({ resources, lng: 'en-US', fallbackLng: false })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, cacheTime: Infinity, staleTime: Infinity } } })
  function render(repositories, enabled = true, isAdmin = true) {
    client.setQueryData(['official-plugin-sync', 'admin'], { enabled, repositories })
    return renderToStaticMarkup(h(I18nextProvider, { i18n },
      h(QueryClientProvider, { client }, h(mod.exports.GitSourceTabs, { userId: 'admin', isAdmin }, 'Skill form'))))
  }
  function renderOne(repo) {
    return render([{ source_key: 'one', repo: 'org/repo', directories: ['.'], status: 'idle', ...repo }])
  }
  function editor(projectId, storedId = '', directories = ['.'], roots = ['extensions/one/package']) {
    const url = 'https://gitcode.com/org/test.git'
    client.setQueryData(['official-source-scan', url, ''], {
      roots, head: 'a'.repeat(40), branch: 'main', project_id: projectId,
    })
    const source = { repo_url: url, directories, project_id: storedId, webhook_configured: true }
    return renderToStaticMarkup(h(I18nextProvider, { i18n },
      h(QueryClientProvider, { client }, h(mod.exports.PluginSourceEditor, { source }))))
  }
  try {
    const resolved = editor('12345678')
    assert.match(resolved, /GitCode project ID .*12345678/)
    assert.match(resolved, /type="password"/)
    assert.doesNotMatch(resolved, /inputmode="numeric"/i)
    assert.match(editor('', '12345678'), /GitCode project ID .*12345678/)
    assert.match(editor(''), /inputmode="numeric"/i)
    assert.match(editor(''), /GitCode project ID not detected/)
    assert.doesNotMatch(editor('', '12345678'), /GitCode project ID not detected/)
    assert.match(renderOne({ project_id: '' }), /GitCode project ID not detected/)
    assert.doesNotMatch(renderOne({ project_id: '123' }), /GitCode project ID not detected/)
    assert.doesNotMatch(resolved, /[a-f0-9]{40}|SHA|Starting commit|initialSync/)
    const retained = editor('12345678', '', ['plugins', 'extensions'])
    assert.match(retained, /aria-label="plugins"[^>]*checked/)
    assert.match(retained, /No valid plugins currently found/)
    assert.match(retained, /plugins · extensions/)
    const empty = editor('12345678', '', ['plugins'], [])
    assert.match(empty, /aria-label="plugins"[^>]*checked/)
    assert.match(empty, /type="submit"(?![^>]*\sdisabled=)/)
    assert.doesNotMatch(resolved, /No valid plugins currently found/)
    assert.equal(render([], false), 'Skill form')
    assert.equal(render([], true, false), 'Skill form')
    const tabs = render([])
    assert.match(tabs, /role="tab"[^>]*aria-selected="true"[^>]*id="plugins-tab"/)
    assert.match(tabs, /Plugin sync.*Skill sync/)
    assert.match(tabs, /id="plugins-panel"[^>]*>.*Official plugins/)
    assert.match(tabs, /id="skills-panel"[^>]*hidden="">Skill form/)
    assert.match(renderOne({ status: 'running' }), /<button[^>]*disabled.*Syncing/)
    assert.match(tabs, /Manual and scheduled syncs.*Webhooks check PR changes only/)
    assert.match(tabs, /agent and system plugins are submitted for review/)
    const multi = render([
      { source_key: 'one', project_id: '123', repo: 'org/first', branch: 'release/v2', status: 'running', directories: ['plugins', 'extensions'] },
      { source_key: 'two', repo: 'org/second', status: 'idle', directories: ['more'] },
    ])
    assert.ok(multi.includes('org/first') && multi.includes('org/second'))
    assert.ok(multi.includes('org/first · release/v2') && multi.includes('org/second · Repository default branch'))
    assert.ok(multi.includes('plugins · extensions') && multi.includes('more'))
    assert.ok(multi.includes('Add repository') && multi.includes('Configure'))
    assert.equal(multi.match(/<button[^>]*\sdisabled=/g)?.length, 2)
    assert.match(tabs, /Add repository/)
    assert.match(renderOne({}), /Discover plugins across the repository/)
    const lost = { status: 'failed', report: {
      counts: { cursor_not_on_branch: 1 }, issues: [{ path: 'HEAD', reason: 'cursor_not_on_branch' }],
    } }
    assert.match(renderOne(lost), /8192.*Sync now.*scheduled full sync/)
    const overlap = { status: 'success', report: {
      counts: { submitted: 1, unbound_asset_skipped: 1 },
      issues: [{ path: 'extensions/demo/package', reason: 'unbound_asset_skipped', plugin_id: 'webui.demo',
        bound_source: 'org/original/extensions/demo/package' }],
    } }
    assert.match(renderOne(overlap), /Skipped 1 · Issues 0.*ID webui.demo.*Linked source org\/original/)
    await i18n.changeLanguage('zh-CN')
    assert.match(renderOne(lost), /8192.*立即同步.*定时全量同步/)
    assert.match(editor(''), /未识别到 GitCode 项目 ID/)
    assert.doesNotMatch(editor(''), /首次同步|同步起点/)
    assert.match(editor('12345678', '', ['plugins'], []), /暂未发现有效插件/)
    const result = renderOne({ status: 'failed', report: {
      counts: { submitted: 1, same_version: 2, unbound_asset: 1 },
      issues: [{ path: 'plugins/demo', reason: 'unbound_asset' }],
    } })
    assert.match(result, /已提交 1 · 已跳过 2 · 异常 1/)
    assert.match(result, /插件同步.*Skill 同步/)
    assert.match(result, /手动和定时同步.*Webhook 只检查 PR 变更/)
    assert.match(result, /智能体插件和系统插件仅在新增或升级时提交审核/)
    assert.match(result, /plugins\/demo · 同类型插件已使用此 ID，当前目录不能覆盖。请核对同步来源或更换插件 ID。/)
    assert.match(renderOne(overlap), /已提交 1 · 已跳过 1 · 异常 0.*ID webui.demo.*已自动跳过。 已绑定到 org\/original/)
    assert.doesNotMatch(result, /officialSync\./)
    const skipped = renderOne({ status: 'success', report: {
      counts: { submitted: 1, invalid_version: 1, invalid_manifest: 1, rollback: 1 },
      issues: [{ path: 'plugins/demo', reason: 'invalid_version' }, { path: 'extensions/card/package', reason: 'invalid_manifest' }],
    } })
    assert.match(skipped, /已提交 1 · 已跳过 3 · 异常 0/)
    assert.match(skipped, /plugins\/demo · 版本号缺失或无效，已跳过/)
    assert.match(skipped, /extensions\/card\/package · manifest\.json 格式无效，已跳过/)
  } finally {
    client.clear()
  }
})
