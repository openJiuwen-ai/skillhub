// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import assert from 'node:assert/strict'
import test from 'node:test'
import { build } from 'esbuild'

async function loadFilter(base) {
  const { outputFiles } = await build({
    entryPoints: ['src/utils/marketTagLink.ts'],
    bundle: true, write: false, platform: 'node', format: 'cjs',
    define: { 'import.meta.env.BASE_URL': JSON.stringify(base) },
  })
  const mod = { exports: {} }
  const location = new URL('https://example.org/?search_keyword=private&user=1#details')
  new Function('module', 'window', outputFiles[0].text)(mod, { location })
  return mod.exports
}

for (const base of ['/', '/hub/']) {
  test('market link round trips only the asset type and selected tags under ' + base, async () => {
    const { marketTagLink, readMarketTags } = await loadFilter(base)
    const tags = ['财务', '月结', 'C++ & R&D', 'a#b=c']
    const link = new URL(marketTagLink('skill', tags))
    assert.equal(link.origin, 'https://example.org')
    assert.equal(link.pathname, base)
    assert.equal(link.hash, '')
    assert.deepEqual([...link.searchParams], [['type', 'skill'], ...tags.map(tag => ['tag', tag])])
    assert.deepEqual(readMarketTags(link.searchParams), tags)
  })
}

test('unlisted tags survive and malformed links do not become unfiltered searches', async () => {
  const { readMarketTags } = await loadFilter('/')
  const read = query => readMarketTags(new URLSearchParams(query))
  assert.deepEqual(read('category=hot'), [])
  assert.deepEqual(read('type=swarmskill&tag=old&tag=old&tag=rare'), ['old', 'rare'])
  for (const params of ['tag=x', 'type=unknown&tag=x', 'type=skill&type=app&tag=x',
    'type=skill&tag=', 'type=skill&tag=one&tag=+', 'type=skill&tag=a%2Cb',
    'type=skill&tag=%E4', 'type=skill&tag=x，y']) {
    assert.equal(read(params), null)
  }
})

test('reject links that would exceed the tag query limits', async () => {
  const { readMarketTags } = await loadFilter('/')
  const query = new URLSearchParams({ type: 'agent-plugin' })
  for (let i = 0; i < 20; i++) query.append('tag', 't' + i)
  assert.equal(readMarketTags(query).length, 20)
  query.append('tag', 'extra')
  assert.equal(readMarketTags(query), null)
  query.set('tag', 'a'.repeat(510))
  query.append('tag', 'b')
  assert.equal(readMarketTags(query).length, 2)
  query.set('tag', 'a'.repeat(513))
  assert.equal(readMarketTags(query), null)
})
