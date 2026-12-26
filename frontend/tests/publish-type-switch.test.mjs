// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import test from 'node:test'
import { build } from 'esbuild'

const bundled = await build({
  stdin: {
    contents: `export { keepsPublishInputOnTypeSwitch, publishInputKind, shouldInspectAgentZip } from './src/utils/publishTypeSwitch'`,
    resolveDir: resolve('.'),
    loader: 'ts',
  },
  bundle: true,
  write: false,
  platform: 'node',
  format: 'esm',
  alias: { '@': resolve('src') },
})
const { keepsPublishInputOnTypeSwitch, publishInputKind, shouldInspectAgentZip } = await import(
  `data:text/javascript;base64,${Buffer.from(bundled.outputFiles[0].text).toString('base64')}`
)

test('Skill 类发布类型以目录为输入，Agent 资产类型以 zip 为输入', () => {
  assert.equal(publishInputKind('skill'), 'skill_directory')
  assert.equal(publishInputKind('swarmskill'), 'skill_directory')
  for (const pluginType of ['agent-plugin', 'agent-mcp', 'agent-template', 'agent-group', 'system-plugin', 'app']) {
    assert.equal(publishInputKind(pluginType), 'agent_zip')
  }
})

test('同一输入形态内切换发布类型时保留已选文件', () => {
  assert.equal(keepsPublishInputOnTypeSwitch('skill', 'swarmskill'), true)
  assert.equal(keepsPublishInputOnTypeSwitch('swarmskill', 'skill'), true)
  assert.equal(keepsPublishInputOnTypeSwitch('agent-plugin', 'agent-mcp'), true)
  assert.equal(keepsPublishInputOnTypeSwitch('agent-mcp', 'app'), true)
  assert.equal(keepsPublishInputOnTypeSwitch('system-plugin', 'system-plugin'), true)
})

test('目录与 zip 之间切换发布类型时不沿用旧文件', () => {
  assert.equal(keepsPublishInputOnTypeSwitch('skill', 'agent-mcp'), false)
  assert.equal(keepsPublishInputOnTypeSwitch('swarmskill', 'agent-plugin'), false)
  assert.equal(keepsPublishInputOnTypeSwitch('agent-mcp', 'swarmskill'), false)
  assert.equal(keepsPublishInputOnTypeSwitch('app', 'skill'), false)
})

test('Agent zip 识别门禁：有文件、处于 Agent 形态且识别类型与当前类型不一致时才（重新）识别', () => {
  assert.equal(shouldInspectAgentZip(true, true, null, 'agent-mcp'), true)
  assert.equal(shouldInspectAgentZip(true, true, 'agent-plugin', 'agent-mcp'), true)
  assert.equal(shouldInspectAgentZip(true, true, 'agent-mcp', 'agent-mcp'), false)
  assert.equal(shouldInspectAgentZip(true, false, null, 'agent-mcp'), false)
  assert.equal(shouldInspectAgentZip(false, true, null, 'skill'), false)
})
