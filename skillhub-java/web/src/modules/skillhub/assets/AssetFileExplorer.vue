<template>
  <section class="file-explorer" aria-label="包内文件">
    <aside class="explorer-sidebar">
      <a-flex align="center" gap="small" class="explorer-heading">
        <strong>包内文件</strong>
        <span v-if="!loading" class="text-sm text-prompt">{{ files.length }} 个文件</span>
      </a-flex>
      <a-skeleton v-if="loading" active :title="false" :paragraph="{ rows: 5, width: ['62%', '76%', '60%', '64%', '46%'] }"
        class="explorer-skeleton" />
      <a-tree v-else :tree-data="tree" :selected-keys="selectedPath ? ['file:' + selectedPath] : []" v-model:expanded-keys="expandedKeys"
        class="explorer-tree" aria-label="文件目录" block-node @select="handleSelect">
        <template #title="{ title, isLeaf, file }">
          <a-flex align="center" gap="small" class="tree-entry" :title="isLeaf ? file.path : title">
            <FileTextOutlined v-if="isLeaf" class="tree-symbol" aria-hidden="true" />
            <FolderOutlined v-else class="tree-symbol" aria-hidden="true" />
            <span class="tree-name">{{ title }}</span>
            <span v-if="isLeaf" class="tree-size text-prompt">{{ fileSize(file?.fileSize) }}</span>
          </a-flex>
        </template>
      </a-tree>
    </aside>

    <div v-if="loading || selectedFile" class="explorer-preview">
      <a-flex align="center" justify="space-between" wrap="wrap" gap="small" class="preview-heading">
        <a-skeleton-input v-if="loading" active size="small" />
        <div v-else class="preview-identity">
          <strong class="break-all">{{ selectedFile.path }}</strong>
          <span class="text-sm text-prompt">{{ fileSize(selectedFile.fileSize) }}</span>
        </div>
        <a-segmented v-if="content?.text != null && isFormatted" v-model:value="mode"
          :options="modeOptions" aria-label="文件显示方式" />
      </a-flex>

      <div class="preview-body">
        <ContentState :loading="loading || (canPreviewFile && (awaitingArchive || (Boolean(archive) && isLoading)))"
          :error="canPreviewFile ? (archiveError || error) : null" @retry="archiveError ? emit('retry-archive') : load()">
          <template #loading><a-skeleton active :paragraph="{ rows: 5, width: ['95%', '82%', '92%', '70%', '54%'] }" /></template>
          <template v-if="content">
            <img v-if="imageUrl" :src="imageUrl" :alt="selectedFile.path" class="preview-image" />
            <AssetMarkdown v-else-if="kind === 'markdown' && mode === 'preview'" :html="renderedMarkdown" />
            <pre v-else class="file-source"><code>{{ displayedText }}</code></pre>
          </template>
          <template v-else>
            <a-alert v-if="kind && !canPreviewFile" type="info" show-icon message="文件超过预览大小上限" class="m-b-md" />
            <a-descriptions size="small" :column="1" bordered>
              <a-descriptions-item label="文件大小">{{ fileSize(selectedFile.fileSize) }}</a-descriptions-item>
              <a-descriptions-item label="类型">{{ selectedFile.contentType || '—' }}</a-descriptions-item>
              <a-descriptions-item v-if="selectedFile.fileSha256" label="SHA-256">
                <a-typography-text code class="break-all" :copyable="{ text: selectedFile.fileSha256 }">{{ selectedFile.fileSha256 }}</a-typography-text>
              </a-descriptions-item>
            </a-descriptions>
          </template>
        </ContentState>
      </div>
    </div>
    <a-empty v-else description="暂无包内文件" class="m-t-md" />
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { FileTextOutlined, FolderOutlined } from '@ant-design/icons-vue'
import { readAssetArchiveFile } from '@/utils/asset-archive.js'
import ContentState from '../components/ContentState.vue'
import { useQuery } from '../use-workspace.js'
import { fileSize } from './asset-data.js'
import AssetMarkdown from './AssetMarkdown.vue'
import { MAX_TEXT_PREVIEW_BYTES, renderAssetMarkdown } from './asset-markdown.js'

const props = defineProps({
  files: { type: Array, default: () => [] },
  loading: Boolean,
  archive: { type: Blob, default: null },
  canLoadArchive: Boolean,
  archiveError: { type: Object, default: null }
})
const emit = defineEmits(['load-archive', 'retry-archive'])
const MAX_IMAGE_BYTES = 4 * 1024 * 1024
const IMAGE_TYPES = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp' }
const TEXT_EXTENSIONS = /\.(?:txt|ya?ml|xml|csv|tsv|toml|ini|conf|log|py|m?js|cjs|ts|tsx|vue|css|less|scss|html?|sh|ps1|bat|go|rs|java|sql|lua|rb|php)$/i

const selectedPath = ref('')
const expandedKeys = ref([])
const mode = ref('preview')
const imageUrl = ref('')
const modeOptions = [{ label: '预览', value: 'preview' }, { label: '源码', value: 'source' }]
const selectedFile = computed(() => props.files.find((file) => file.path === selectedPath.value))
const extension = computed(() => selectedFile.value?.path.match(/\.([a-z0-9]+)$/i)?.[1].toLowerCase() || '')
const imageType = computed(() => Object.hasOwn(IMAGE_TYPES, extension.value) ? IMAGE_TYPES[extension.value] : '')
const kind = computed(() => {
  if (imageType.value) return 'image'
  if (['md', 'markdown'].includes(extension.value)) return 'markdown'
  if (extension.value === 'json') return 'json'
  if (TEXT_EXTENSIONS.test(selectedFile.value?.path || '') || selectedFile.value?.contentType?.startsWith('text/')) return 'text'
  return ''
})
const isFormatted = computed(() => kind.value === 'markdown' || kind.value === 'json')
const previewLimit = computed(() => kind.value === 'image' ? MAX_IMAGE_BYTES : MAX_TEXT_PREVIEW_BYTES)
const canPreviewFile = computed(() => Boolean(kind.value && !(selectedFile.value?.fileSize > previewLimit.value)))
const awaitingArchive = computed(() => props.canLoadArchive && !props.archive && !props.archiveError)
const tree = computed(() => {
  const root = []
  const directories = new Map([['', root]])
  const files = [...props.files].sort((a, b) => a.path.localeCompare(b.path))
  for (const file of files) {
    const names = file.path.split('/')
    const filename = names.pop()
    let path = ''
    let children = root
    for (const name of names) {
      path = path ? path + '/' + name : name
      if (!directories.has(path)) {
        const nested = []
        children.push({ key: 'dir:' + path, title: name, children: nested, selectable: false })
        directories.set(path, nested)
      }
      children = directories.get(path)
    }
    children.push({ key: 'file:' + file.path, title: filename, isLeaf: true, file })
  }
  for (const nodes of directories.values()) nodes.sort((a, b) => Number(Boolean(a.isLeaf)) - Number(Boolean(b.isLeaf)))
  return root
})

const { data: content, isLoading, error, load } = useQuery(async () => {
  const { archive } = props
  const file = selectedFile.value
  const type = kind.value
  const mime = imageType.value
  if (!archive || !file || !canPreviewFile.value) return null
  const blob = await readAssetArchiveFile(archive, file.path, previewLimit.value)
  if (type === 'image') return { image: new Blob([blob], { type: mime }) }
  const text = new TextDecoder('utf-8', { fatal: true }).decode(await blob.arrayBuffer())
  return { text }
})

const displayedText = computed(() => {
  const text = content.value?.text || ''
  if (kind.value !== 'json' || mode.value !== 'preview') return text
  try {
    return JSON.stringify(JSON.parse(text), null, 2)
  } catch {
    return text
  }
})
const renderedMarkdown = computed(() => renderAssetMarkdown(content.value?.text || '').html)

watch([canPreviewFile, awaitingArchive], ([canPreview, awaiting]) => {
  if (canPreview && awaiting) emit('load-archive')
}, { immediate: true })

watch(() => props.files, (files) => {
  const paths = files.map(({ path }) => path)
  selectedPath.value = paths.find((path) => /(?:^|\/)readme\.md$/i.test(path)) ||
    paths.find((path) => /(?:^|\/)skill\.md$/i.test(path)) || paths[0] || ''
  const parts = selectedPath.value.split('/').slice(0, -1)
  const ancestors = parts.map((_, index) => 'dir:' + parts.slice(0, index + 1).join('/'))
  expandedKeys.value = [...new Set([...tree.value.filter((node) => !node.isLeaf).map(({ key }) => key), ...ancestors])]
}, { immediate: true })

watch([() => props.archive, selectedFile], () => {
  content.value = null
  mode.value = 'preview'
  load()
}, { immediate: true })

watch(content, (result, _previous, onCleanup) => {
  const url = result?.image ? URL.createObjectURL(result.image) : ''
  imageUrl.value = url
  if (url) onCleanup(() => URL.revokeObjectURL(url))
})

/** 目录树选择文件时刷新右侧内容。 */
function handleSelect(keys) {
  const key = keys[0]
  if (key?.startsWith('file:')) selectedPath.value = key.slice(5)
}
</script>

<style scoped lang="less">
.file-explorer {
  display: grid;
  grid-template-columns: minmax(172px, 29%) minmax(0, 1fr);
  min-height: 320px;
  border: 1px solid #e0e7f2;
  border-radius: 12px;
  overflow: hidden;
  background: #fff;
}

.explorer-sidebar {
  min-width: 0;
  background: #f7f9fd;
  border-inline-end: 1px solid #e0e7f2;
}

.explorer-heading, .preview-heading {
  min-height: 54px;
  padding: 10px 14px;
  border-bottom: 1px solid #e8edf6;
}

.explorer-skeleton { padding: 12px 14px; }

.explorer-tree {
  max-height: 460px;
  overflow: auto;
  scrollbar-width: thin;
  padding: 8px;
  background: transparent;

  :deep(.ant-tree-node-content-wrapper) { min-width: 0; }
  :deep(.ant-tree-title) { display: block; }
}

.tree-entry { min-width: 0; min-height: 28px; }
.tree-symbol, .tree-size { flex: none; }
.tree-symbol { color: #647693; }
.tree-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tree-size { font-size: 11px; white-space: nowrap; }
.preview-identity { display: flex; flex: 1; align-items: center; flex-wrap: wrap; min-width: 0; gap: 4px 10px; }
.preview-body {
  min-height: 250px;
  max-height: 460px;
  overflow: auto;
  scrollbar-width: thin;
  padding: 16px;
}
.preview-image { display: block; max-width: 100%; max-height: 400px; margin: auto; object-fit: contain; }

.file-source {
  margin: 0;
  padding: 12px 14px;
  overflow: auto;
  border-radius: 8px;
  background: #f3f6fa;
  color: #21314a;
  font-size: 13px;
  tab-size: 2;
}

</style>
