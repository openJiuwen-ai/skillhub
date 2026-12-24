<template>
  <div class="asset-overview" :class="{ 'summary-only': !canListFiles }">
    <section v-if="canListFiles" ref="documentSection" class="asset-document" aria-label="资产文档">
      <a-card size="small" :body-style="{ padding: '20px' }">
        <template #title>
          <a-space><FileTextOutlined />{{ documentName }}</a-space>
        </template>
        <ContentState :loading="isLoadingDocument" :error="documentError" :empty="!document?.html"
          :empty-text="emptyText" @retry="handleRetry">
          <template #loading>
            <a-skeleton active :paragraph="{ rows: 7, width: ['92%', '78%', '96%', '69%', '93%', '78%', '55%'] }" />
          </template>
          <AssetMarkdown :html="document.html" />
        </ContentState>
      </a-card>
    </section>

    <aside class="asset-overview-sidebar">
      <section aria-label="资产介绍">
        <h2 class="sidebar-title">资产介绍</h2>
        <p class="whitespace-pre-line break-words">{{ asset.description || '暂无资产说明' }}</p>
        <a-descriptions size="small" :column="1">
          <a-descriptions-item label="分类">{{ asset.categoryName || '未分类' }}</a-descriptions-item>
        </a-descriptions>
        <a-flex v-if="asset.tags?.length" wrap="wrap" gap="small" class="m-t-xs">
          <a-tag v-for="tag in asset.tags" :key="tag" class="!m-0">{{ tag }}</a-tag>
        </a-flex>
      </section>

      <section v-if="statistics" class="sidebar-section" aria-label="资产统计">
        <div class="asset-statistics">
          <a-statistic title="下载" :value="statistics.downloadCount ?? 0" />
          <a-statistic title="评分" :value="statistics.averageScore ?? '—'" :precision="1" />
          <a-statistic title="浏览" :value="statistics.viewCount ?? 0" />
          <a-statistic title="收藏" :value="statistics.starCount ?? 0" />
        </div>
      </section>

      <nav v-if="isLoadingDocument || document?.headings.length" class="document-outline-panel" aria-label="文档目录">
        <a-flex align="center" :gap="8" class="outline-heading">
          <UnorderedListOutlined class="text-prompt" aria-hidden="true" />
          <h2 class="sidebar-title">目录</h2>
        </a-flex>
        <a-skeleton v-if="isLoadingDocument" active :title="false" :paragraph="{ rows: 4, width: ['72%', '82%', '66%', '80%'] }" />
        <ul v-else class="document-outline">
          <li v-for="heading in document.headings" :key="heading.id"
            :style="{ '--outline-indent': (heading.level - firstHeadingLevel) * 12 + 'px' }">
            <a :href="'#' + heading.id" @click.prevent="handleHeadingClick(heading.id)">{{ heading.title }}</a>
          </li>
        </ul>
      </nav>
    </aside>
  </div>
</template>

<script setup>
import { computed, ref, useId, watch } from 'vue'
import { FileTextOutlined, UnorderedListOutlined } from '@ant-design/icons-vue'
import { readAssetArchiveFile } from '@/utils/asset-archive.js'
import ContentState from '../components/ContentState.vue'
import { useQuery } from '../use-workspace.js'
import AssetMarkdown from './AssetMarkdown.vue'
import { MAX_TEXT_PREVIEW_BYTES, renderAssetMarkdown } from './asset-markdown.js'

const props = defineProps({
  asset: { type: Object, required: true },
  statistics: { type: Object, default: null },
  canListFiles: Boolean,
  files: { type: Array, default: () => [] },
  filesError: { type: Object, default: null },
  isLoadingFiles: Boolean,
  archive: { type: Blob, default: null },
  archiveError: { type: Object, default: null },
  canLoadArchive: Boolean,
  isGuest: Boolean
})
const emit = defineEmits(['document-visible', 'retry-files', 'load-archive', 'retry-archive'])
const documentSection = ref(null)
const headingPrefix = 'asset-doc-' + useId()
const documentFile = computed(() => {
  const files = props.files
  return files.find(({ path }) => /^readme\.md$/i.test(path)) ||
    files.find(({ path }) => /(?:^|\/)readme\.md$/i.test(path)) ||
    files.find(({ path }) => /^skill\.md$/i.test(path)) ||
    files.find(({ path }) => /(?:^|\/)skill\.md$/i.test(path))
})
const documentName = computed(() => documentFile.value?.path.split('/').pop() || 'README')
const isDocumentTooLarge = computed(() => documentFile.value?.fileSize > MAX_TEXT_PREVIEW_BYTES)
const shouldLoadArchive = computed(() => Boolean(documentFile.value && !isDocumentTooLarge.value && props.canLoadArchive &&
  !props.isLoadingFiles && !props.archive && !props.archiveError))
const { data: document, isLoading, error, load } = useQuery(async () => {
  if (!props.archive || !documentFile.value || isDocumentTooLarge.value) return null
  const blob = await readAssetArchiveFile(props.archive, documentFile.value.path, MAX_TEXT_PREVIEW_BYTES)
  const text = new TextDecoder('utf-8', { fatal: true }).decode(await blob.arrayBuffer())
  return renderAssetMarkdown(text, headingPrefix)
})
const isLoadingDocument = computed(() => props.canListFiles && (props.isLoadingFiles || shouldLoadArchive.value || isLoading.value))
const documentError = computed(() => props.filesError || (documentFile.value && !isDocumentTooLarge.value ? props.archiveError || error.value : null))
const firstHeadingLevel = computed(() => Math.min(...(document.value?.headings.map(({ level }) => level) || [])))
const emptyText = computed(() => {
  if (isDocumentTooLarge.value) return '文档超过在线预览大小上限'
  if (!documentFile.value) return '暂无 README 或 SKILL.md'
  if (props.isGuest) return '登录后可预览文档'
  return '暂无可预览的文档内容'
})

watch(documentSection, (section, _previous, onCleanup) => {
  if (!section) return
  if (typeof IntersectionObserver !== 'function') {
    emit('document-visible')
    return
  }

  const observer = new IntersectionObserver(([entry]) => {
    if (!entry?.isIntersecting) return
    observer.disconnect()
    emit('document-visible')
  }, { rootMargin: '160px 0px' })
  observer.observe(section)
  onCleanup(() => observer.disconnect())
}, { flush: 'post' })

watch(shouldLoadArchive, (shouldLoad) => {
  if (shouldLoad) emit('load-archive')
}, { immediate: true })

watch([() => props.archive, documentFile], () => {
  document.value = null
  load()
}, { immediate: true })

// 重试当前失败的加载阶段。
function handleRetry() {
  if (props.filesError) emit('retry-files')
  else if (props.archiveError) emit('retry-archive')
  else load()
}

/** 将目录条目定位到文档中的标题。 */
function handleHeadingClick(id) {
  const heading = documentSection.value?.querySelector('#' + CSS.escape(id))
  heading?.focus({ preventScroll: true })
  heading?.scrollIntoView({ block: 'start' })
}
</script>

<style scoped lang="less">
.asset-overview {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(230px, 26%);
  gap: 24px;
  align-items: start;
}

.asset-overview.summary-only { grid-template-columns: minmax(0, 640px); }
.asset-document, .asset-overview-sidebar { min-width: 0; }
.asset-overview-sidebar { align-self: stretch; }
.sidebar-title { margin: 0 0 10px; font-size: 16px; font-weight: 600; }
.sidebar-section { margin-top: 16px; padding-top: 16px; border-top: 1px solid #edf0f5; }
.asset-statistics { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }

.document-outline-panel {
  --outline-top: calc(var(--workspace-header-height, 56px) + 16px);
  position: sticky;
  top: var(--outline-top);
  display: flex;
  flex-direction: column;
  max-block-size: min(60vh, calc(100vh - var(--outline-top) - 16px));
  margin-top: 16px;
  padding: 12px;
  border: 1px solid @border-color;
  border-radius: 10px;
  background: @bg-secondary;
}

.outline-heading {
  padding: 0 8px 8px;
  .sidebar-title { margin: 0; }
}

.document-outline {
  min-height: 0;
  margin: 0;
  padding: 2px;
  overflow-y: auto;
  scrollbar-width: thin;
  list-style: none;

  a {
    display: block;
    padding: 5px 8px;
    padding-inline-start: calc(8px + var(--outline-indent));
    border-radius: 6px;
    color: @text-secondary;
    overflow-wrap: anywhere;

    &:hover, &:focus-visible {
      color: @primary-color;
      background: fade(@primary-color, 8%);
    }
  }
}

@media (max-width: 840px) {
  .asset-overview { grid-template-columns: minmax(0, 1fr); gap: 20px; }
  .document-outline-panel { position: static; max-block-size: none; }
  .document-outline { overflow: visible; }
}
</style>
