// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

/**
 * 生成 UTF-8 的 zh-CN.json（源码仅用 \\u 转义，避免编辑器/工具链写坏中文）
 */
import fs from 'fs'
import path from 'path'
import { fileURLToPath } from 'url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const out = path.join(__dirname, '../src/locales/zh-CN.json')

const data = {
  marketTagLink: {
    limit: '\u6700\u591a\u9009\u62e9 20 \u4e2a\u6807\u7b7e\uff0c\u6807\u7b7e\u548c\u5206\u9694\u7b26\u603b\u957f\u4e0d\u80fd\u8d85\u8fc7 512 \u4e2a\u5b57\u7b26\u3002',
    copy: '\u590d\u5236\u7b5b\u9009\u94fe\u63a5',
    copied: '\u94fe\u63a5\u5df2\u590d\u5236',
    failed: '\u590d\u5236\u5931\u8d25\uff0c\u8bf7\u91cd\u8bd5',
    empty: '\u6ca1\u6709\u53ef\u89c1\u7684\u8d44\u6e90\u540c\u65f6\u5339\u914d\u5168\u90e8\u6807\u7b7e\u3002\u6807\u7b7e\u53ef\u80fd\u5df2\u505c\u7528\uff0c\u8bf7\u5c1d\u8bd5\u79fb\u9664\u90e8\u5206\u6807\u7b7e\u3002',
    invalid: '\u7b5b\u9009\u94fe\u63a5\u4e2d\u7684\u8d44\u6e90\u7c7b\u578b\u6216\u6807\u7b7e\u65e0\u6548\uff0c\u8bf7\u91cd\u65b0\u9009\u62e9\u7b5b\u9009\u6761\u4ef6\u3002',
    reset: '\u8fd4\u56de\u5e02\u573a',
  },
  officialSync: {
    sourcesSubtitle: '\u7ba1\u7406\u4ed3\u5e93\u7684\u540c\u6b65\u8bbe\u7f6e\uff0c\u67e5\u770b\u540c\u6b65\u8fdb\u5ea6\u3002',
    pluginsTab: '\u63d2\u4ef6\u540c\u6b65',
    skillsTab: 'Skill \u540c\u6b65',
    scope: '\u540c\u6b65\u8303\u56f4',
    auto: '\u5168\u4ed3\u81ea\u52a8\u53d1\u73b0',
    autoHelp: '\u6309 manifest.json \u8bc6\u522b\u667a\u80fd\u4f53\u63d2\u4ef6\u548c\u7cfb\u7edf\u63d2\u4ef6\uff0c\u81ea\u52a8\u53d1\u73b0\u65b0\u589e\u548c\u6539\u540d\u7684\u76ee\u5f55\u3002',
    add: '\u6dfb\u52a0\u4ed3\u5e93',
    edit: '\u914d\u7f6e',
    repoUrl: 'GitCode \u4ed3\u5e93\u5730\u5740',
    branch: '\u540c\u6b65\u5206\u652f\uff08\u53ef\u9009\uff09',
    defaultBranch: '\u4ed3\u5e93\u9ed8\u8ba4\u5206\u652f',
    scannedBranch: '\u5df2\u626b\u63cf\u5206\u652f {{branch}}',
    branchChanged: '\u5207\u6362\u5206\u652f\u4f1a\u91cd\u7f6e\u540c\u6b65\u8fdb\u5ea6\u3002\u4fdd\u5b58\u540e\u53ef\u70b9\u51fb\u300c\u7acb\u5373\u540c\u6b65\u300d\u68c0\u67e5\u65b0\u5206\u652f\u7684\u5df2\u6709\u63d2\u4ef6\u3002',
    scan: '\u626b\u63cf\u76ee\u5f55',
    scanning: '\u626b\u63cf\u4e2d\u2026',
    directories: '\u9009\u62e9\u540c\u6b65\u76ee\u5f55',
    unavailableDirectory: '\u6682\u672a\u53d1\u73b0\u6709\u6548\u63d2\u4ef6',
    recursive: '\u53ef\u591a\u9009\u3002\u9009\u62e9\u7236\u76ee\u5f55\u4f1a\u5305\u542b\u73b0\u6709\u548c\u65b0\u589e\u7684\u5b50\u76ee\u5f55\u3002\u6bcf\u4e2a\u63d2\u4ef6\u4ee5 manifest.json \u6240\u5728\u76ee\u5f55\u4e3a\u51c6\u3002',
    root: '\u4ed3\u5e93\u6839\u76ee\u5f55',
    badUrl: '\u8bf7\u586b\u5199 GitCode \u4ed3\u5e93\u7684 HTTPS \u5730\u5740\u3002',
    empty: '\u8be5\u5206\u652f\u4e0b\u672a\u627e\u5230\u6709\u6548\u7684\u63d2\u4ef6\u6e05\u5355\u3002',
    scanError: '\u626b\u63cf\u5931\u8d25\uff0c\u8bf7\u68c0\u67e5\u4ed3\u5e93\u5730\u5740\u3001\u5206\u652f\u548c\u670d\u52a1\u7aef\u8bbf\u95ee\u6743\u9650\u3002',
    scanHost: '\u670d\u52a1\u7aef\u672a\u80fd\u5c06\u4ed3\u5e93\u57df\u540d\u89e3\u6790\u4e3a\u5141\u8bb8\u8bbf\u95ee\u7684\u516c\u7f51\u5730\u5740\uff0c\u8bf7\u68c0\u67e5 DNS \u548c\u4ee3\u7406\u8bbe\u7f6e\u3002',
    scanAccess: '\u4ed3\u5e93\u4e0d\u5b58\u5728\u6216\u670d\u52a1\u7aef Git \u7f3a\u5c11\u8bfb\u53d6\u6743\u9650\uff0c\u8bf7\u68c0\u67e5\u5730\u5740\u548c\u51ed\u8bc1\u3002',
    scanDefault: '\u672a\u8bc6\u522b\u5230\u9ed8\u8ba4\u5206\u652f\uff0c\u8bf7\u586b\u5199\u5177\u4f53\u5206\u652f\u540d\u540e\u91cd\u8bd5\u3002',
    scanBranch: '\u672a\u627e\u5230\u6307\u5b9a\u5206\u652f\uff0c\u8bf7\u6838\u5bf9\u540d\u79f0\u6216\u7559\u7a7a\u4f7f\u7528\u9ed8\u8ba4\u5206\u652f\u3002',
    syncHelp: '\u624b\u52a8\u548c\u5b9a\u65f6\u540c\u6b65\u4f1a\u68c0\u67e5\u6240\u9009\u8303\u56f4\u5185\u7684\u5168\u90e8\u63d2\u4ef6\uff0cWebhook \u53ea\u68c0\u67e5 PR \u53d8\u66f4\u3002\u667a\u80fd\u4f53\u63d2\u4ef6\u548c\u7cfb\u7edf\u63d2\u4ef6\u4ec5\u5728\u65b0\u589e\u6216\u5347\u7ea7\u65f6\u63d0\u4ea4\u5ba1\u6838\u3002',
    webhook: '\u542f\u7528 Webhook\uff0cPR \u5408\u5165\u540e\u7acb\u5373\u540c\u6b65\uff08\u53ef\u9009\uff09',
    webhookHelp: '\u5728 GitCode \u914d\u7f6e\u76f8\u540c\u7684 Secret\uff0c\u5e76\u5c06 PR \u4e8b\u4ef6\u53d1\u5f80\u672c\u7ad9\u7684',
    projectId: 'GitCode \u9879\u76ee ID',
    projectIdMissing: '\u672a\u8bc6\u522b\u5230 GitCode \u9879\u76ee ID\u3002\u4ec5\u5728\u542f\u7528 Webhook \u65f6\u9700\u8981\u624b\u52a8\u586b\u5199\u3002',
    keep: '\u7559\u7a7a\u4fdd\u7559\u539f\u5bc6\u94a5',
    save: '\u4fdd\u5b58\u914d\u7f6e',
    saving: '\u4fdd\u5b58\u4e2d\u2026',
    cancel: '\u53d6\u6d88',
    conflict: '\u4ed3\u5e93\u5df2\u66f4\u65b0\u3001\u5df2\u914d\u7f6e\u6216\u6b63\u5728\u540c\u6b65\uff0c\u8bf7\u68c0\u67e5\u9879\u76ee ID \u5e76\u91cd\u65b0\u626b\u63cf\u3002',
    saveError: '\u4fdd\u5b58\u5931\u8d25\uff0c\u8bf7\u68c0\u67e5\u6240\u9009\u76ee\u5f55\u548c\u540c\u6b65\u8bbe\u7f6e\u3002',
    title: '\u5b98\u65b9\u63d2\u4ef6',
    run: '\u7acb\u5373\u540c\u6b65',
    busy: '\u540c\u6b65\u4e2d\u2026',
    error: '\u540c\u6b65\u8bf7\u6c42\u5931\u8d25\uff0c\u8bf7\u7a0d\u540e\u91cd\u8bd5',
    last: '\u4e0a\u6b21\u68c0\u67e5',
    next: '\u4e0b\u6b21\u68c0\u67e5',
    current: '\u5df2\u662f\u6700\u65b0',
    result: '\u5df2\u63d0\u4ea4 {{sent}} \u00b7 \u5df2\u8df3\u8fc7 {{skipped}} \u00b7 \u5f02\u5e38 {{issues}}',
    rollback: '\u7248\u672c\u56de\u9000\uff0c\u5df2\u8df3\u8fc7',
    invalid_version: '\u7248\u672c\u53f7\u7f3a\u5931\u6216\u65e0\u6548\uff0c\u5df2\u8df3\u8fc7',
    invalid_manifest: 'manifest.json \u683c\u5f0f\u65e0\u6548\uff0c\u5df2\u8df3\u8fc7',
    unbound_asset: '\u540c\u7c7b\u578b\u63d2\u4ef6\u5df2\u4f7f\u7528\u6b64 ID\uff0c\u5f53\u524d\u76ee\u5f55\u4e0d\u80fd\u8986\u76d6\u3002\u8bf7\u6838\u5bf9\u540c\u6b65\u6765\u6e90\u6216\u66f4\u6362\u63d2\u4ef6 ID\u3002',
    unbound_asset_skipped: '\u540c\u7c7b\u578b\u63d2\u4ef6\u5df2\u4f7f\u7528\u6b64 ID\uff0c\u4e14\u672a\u7ed1\u5b9a\u5f53\u524d\u76ee\u5f55\uff0c\u5df2\u81ea\u52a8\u8df3\u8fc7\u3002',
    boundSource: '\u5df2\u7ed1\u5b9a\u5230',
    binding_conflict: '\u76ee\u5f55\u4e0e\u8d44\u4ea7\u8eab\u4efd\u4e0d\u4e00\u81f4',
    unverified_commit: '\u65e0\u6cd5\u786e\u8ba4\u5408\u5e76\u6765\u6e90',
    failed: '\u5bfc\u5165\u5931\u8d25',
    repository_error: '\u4ed3\u5e93\u540c\u6b65\u5f02\u5e38\uff0c\u8bf7\u68c0\u67e5\u540c\u6b65\u65e5\u5fd7',
    merge_mismatch: '\u5408\u5165\u8bb0\u5f55\u4e0d\u4e00\u81f4',
    invalid_manifest_or_path: '\u6e05\u5355\u6216\u8def\u5f84\u65e0\u6548',
    duplicate_identity: '\u63d2\u4ef6\u6807\u8bc6\u91cd\u590d',
    missing_versions: '\u7f3a\u5c11\u7248\u672c\u8bb0\u5f55',
    pending_merge: '\u7b49\u5f85\u5408\u5165\u63d0\u4ea4\u53ef\u89c1',
    cursor_not_on_branch: '\u56de\u6eaf\u6df1\u5ea6\u5df2\u8fbe 8192\uff0c\u672a\u627e\u5230\u4e0a\u6b21\u540c\u6b65\u7684\u63d0\u4ea4\u3002\u8bf7\u786e\u8ba4\u5206\u652f\u540e\u70b9\u51fb\u300c\u7acb\u5373\u540c\u6b65\u300d\uff0c\u6216\u7b49\u5f85\u4e0b\u6b21\u5b9a\u65f6\u5168\u91cf\u540c\u6b65\u3002',
  },
  common: {
    lang: {
      zh: '\u4e2d\u6587',
      en: 'English',
      switchAria: '\u5207\u6362\u8bed\u8a00',
    },
    buttons: { close: '\u5173\u95ed' },
    view: {
      gridView: '\u7f51\u683c\u89c6\u56fe',
      tableView: '\u8868\u683c\u89c6\u56fe',
    },
    pagination: {
      previous: '\u4e0a\u4e00\u9875',
      next: '\u4e0b\u4e00\u9875',
      first: '\u9996\u9875',
      last: '\u5c3e\u9875',
      pagePrefix: '\u7b2c',
      pageSuffix: '/ {{total}} \u9875',
      total: '\u5171 {{total}} \u6761\u8bb0\u5f55',
      pageSize: '\u6bcf\u9875\u663e\u793a',
      items: '\u6761',
    },
  },
  plugins: {
    title: '\u63d2\u4ef6\u7ba1\u7406',
    searchPlaceholder: '\u641c\u7d22\u63d2\u4ef6\u540d\u79f0\u3001\u7b80\u4ecb',
    tabs: { market: '\u63d2\u4ef6\u5e02\u573a' },
    tableView: {
      columns: {
        plugin: '\u63d2\u4ef6',
        type: '\u8fd0\u884c\u65f6',
        publisher: '\u53d1\u5e03\u8005',
        version: '\u7248\u672c',
        viewCount: '\u6d4f\u89c8',
        installCount: '\u5b89\u88c5',
        likeCount: '\u70b9\u8d5e',
        actions: '\u64cd\u4f5c',
      },
    },
    metrics: {
      view: '\u6d4f\u89c8',
      install: '\u5b89\u88c5',
      like: '\u70b9\u8d5e',
    },
    filters: { allCategories: '\u5168\u90e8\u8fd0\u884c\u65f6' },
    viewMode: { grid: '\u7f51\u683c\u89c6\u56fe', list: '\u5217\u8868\u89c6\u56fe' },
    noDescription: '\u6682\u65e0\u63cf\u8ff0',
    noMatching: '\u672a\u627e\u5230\u5339\u914d\u7684\u63d2\u4ef6',
    noMatchingDescription: '\u5c1d\u8bd5\u8c03\u6574\u641c\u7d22\u6216\u7b5b\u9009\u6761\u4ef6',
    loading: '\u52a0\u8f7d\u4e2d...',
    actions: {
      view: '\u8be6\u60c5',
      refresh: '\u5237\u65b0',
    },
    runtime: {
      tools: 'Tools',
      mcpStdio: 'MCP Stdio',
      restfulApi: 'RESTful API',
      unknown: '\u672a\u77e5\u7c7b\u578b\uff1a{{type}}',
    },
    detail: {
      summary: '\u7b80\u4ecb',
      description: '\u8be6\u7ec6\u8bf4\u660e',
      publisher: '\u53d1\u5e03\u8005',
      runtime: '\u8fd0\u884c\u65f6',
      version: '\u6700\u65b0\u7248\u672c',
      rating: '\u8bc4\u5206',
      installCount: '\u4e0b\u8f7d/\u5b89\u88c5\u91cf',
      reviewCount: '\u8bc4\u8bba\u6570',
      viewCount: '\u6d4f\u89c8\u91cf',
      likeCount: '\u70b9\u8d5e\u6570',
      createTime: '\u521b\u5efa\u65f6\u95f4',
      updateTime: '\u66f4\u65b0\u65f6\u95f4',
      tags: '\u6807\u7b7e',
    },
  },
}

// A scoped rebuild preserves existing translations not yet covered by this generator.
const section = process.argv.find(arg => arg.startsWith('--section='))?.slice(10)
let output = JSON.stringify(data, null, 2) + '\n'
if (section) {
  if (!Object.hasOwn(data, section)) throw new Error('Unknown section')
  const current = fs.readFileSync(out, 'utf8')
  const parsed = JSON.parse(current)
  const previous = Object.hasOwn(parsed, section) ? JSON.stringify({ [section]: parsed[section] }, null, 2).slice(2, -2) : null
  const updated = JSON.stringify({ [section]: data[section] }, null, 2).slice(2, -2)
  if (previous && !current.includes(previous)) throw new Error('Unexpected section formatting')
  output = previous ? current.replace(previous, () => updated) : current.replace(/^\{\r?\n/, start => start + updated + ',\n')
}
fs.writeFileSync(out, output, 'utf8')
console.log('Wrote', out)
