// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import test from 'node:test'
import { build } from 'esbuild'
import JSZip from 'jszip'

const bundled = await build({
  stdin: {
    contents: `export { buildSkillPublishZip } from './src/utils/buildSkillPublishZip'`,
    resolveDir: resolve('.'),
    loader: 'ts',
  },
  bundle: true,
  write: false,
  platform: 'node',
  format: 'esm',
  alias: { '@': resolve('src') },
})
const { buildSkillPublishZip } = await import(
  `data:text/javascript;base64,${Buffer.from(bundled.outputFiles[0].text).toString('base64')}`
)

function skillFile(rel, content = '') {
  const file = new File([content], rel.split('/').pop())
  Object.defineProperty(file, 'webkitRelativePath', { value: rel })
  return file
}

test('plugin.yaml quotes author so YAML 1.1 parsers keep numeric logins as strings', async () => {
  const zip = await buildSkillPublishZip({
    name: 'demo-skill',
    version: '1.0.0',
    displayName: '演示技能',
    description: 'demo',
    tags: ['demo'],
    // PyYAML 遵循 YAML 1.1：未加引号的 2301_12345678 会被解析成整数 230112345678。
    authorLogin: '2301_12345678',
    skillDirectoryFiles: [
      skillFile('demo-skill/SKILL.md', '# Demo\n'),
      skillFile('demo-skill/main.py', 'print(1)\n'),
    ],
  })
  const archive = await JSZip.loadAsync(await zip.arrayBuffer())
  const pluginYaml = await archive.file('demo-skill/plugin.yaml').async('string')
  assert.match(pluginYaml, /author:\s*"2301_12345678"/)
})
