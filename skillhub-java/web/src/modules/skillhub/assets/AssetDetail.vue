<template>
  <section>
    <ContentState :loading="isLoading" :error="error" :empty="!data?.asset" empty-text="暂无资产信息" @retry="load">
      <template #loading>
        <a-card class="m-b-md">
          <PageHeader :title="route.meta.title" loading show-back />
          <a-skeleton active :title="false" :paragraph="{ rows: 1, width: '45%' }" />
        </a-card>
        <a-card><a-skeleton active :paragraph="{ rows: 5 }" /></a-card>
      </template>
      <template v-if="asset">
        <a-card class="m-b-md">
          <PageHeader :title="asset.displayName || asset.name" :description="asset.name" show-back>
            <template #actions>
              <template v-if="manage && canManage">
                <a-button @click="router.push({ name: 'asset-detail', params: { id: asset.assetId } })">查看详情</a-button>
                <a-dropdown v-if="['published', 'offline'].includes(asset.lifecycle)" :trigger="['click']">
                  <a-button :disabled="isSaving">资产设置 <DownOutlined /></a-button>
                  <template #overlay>
                    <a-menu>
                      <a-menu-item v-if="asset.lifecycle === 'published'" @click="changeAsset('offline', '下架资产')">下架资产</a-menu-item>
                      <a-menu-item v-if="asset.lifecycle === 'offline'" @click="changeAsset('published', '恢复上架')">恢复上架</a-menu-item>
                      <a-menu-item v-if="asset.lifecycle === 'published'" danger @click="changeAsset('deprecated', '废弃资产')">废弃资产</a-menu-item>
                    </a-menu>
                  </template>
                </a-dropdown>
                <a-button v-if="canAddVersion" type="primary" @click="openPublish">
                  发布新版本
                </a-button>
                <a-button v-else-if="draftToPublish" type="primary" @click="openDraftPublish">发布草稿</a-button>
              </template>
              <template v-else>
                <a-button v-if="canManage" @click="router.push({ name: 'asset-manage', params: { id: asset.assetId } })">管理资产</a-button>
                <a-button v-if="canOfferDownload && !canListFiles" type="primary" :loading="isDownloading" @click="download(data.effectiveVersion)">
                  <DownloadOutlined /> 下载 {{ data.effectiveVersion?.version }}
                </a-button>
              </template>
            </template>
          </PageHeader>
          <a-flex align="center" justify="space-between" wrap="wrap" :gap="12">
            <a-flex align="center" wrap="wrap" gap="small">
              <a-tag color="blue">{{ optionLabel(assetTypes, asset.assetType) }}</a-tag>
              <StatusTag :value="asset.visibility" /><StatusTag :value="asset.lifecycle" />
              <span class="text-prompt">发布者 {{ asset.publisherName || '—' }}</span>
              <span class="text-prompt">更新于 {{ formatDate(asset.updateTime) }}</span>
            </a-flex>
            <a-flex v-if="canListFiles" align="center" wrap="wrap" gap="small" class="asset-file-controls">
              <a-select :value="fileVersionId || undefined" :options="versionOptions" placeholder="选择版本"
                aria-label="文件版本" class="!w-[180px]" :loading="isLoadingVersions" @change="selectFileVersion" />
              <a-button type="primary" v-if="canDownloadSelectedVersion" :loading="isDownloading" @click="download(selectedFileVersion)">
                <DownloadOutlined /> 下载 ZIP
              </a-button>
            </a-flex>
          </a-flex>
        </a-card>

        <a-card :body-style="{ paddingTop: '8px' }">
          <a-tabs :active-key="tab" @change="setTab">
            <a-tab-pane key="overview" tab="概览" />
            <a-tab-pane key="versions" tab="版本" />
            <a-tab-pane v-if="canListFiles" key="files" tab="文件" />
          </a-tabs>
          <AssetOverview v-if="tab === 'overview'" :asset="asset" :statistics="data.statistics"
            :can-list-files="canListFiles" :files="files?.files" :files-error="filesError"
            :is-loading-files="!hasRequestedFiles || isLoadingFiles" :archive="fileArchive" :archive-error="fileArchiveError"
            :can-load-archive="canLoadFilePreview" :is-guest="!session.user"
            @document-visible="hasRequestedFiles = true" @retry-files="loadFiles"
            @load-archive="handleLoadFilePreview" @retry-archive="loadPreview" />

          <template v-else-if="tab === 'versions'">
            <ContentState :loading="isLoadingVersions" :error="versionsError" :empty="!versions?.records?.length"
              empty-text="暂无可查看的版本" @retry="loadVersions">
              <template #loading><TableSkeleton :columns="versionColumns" :scroll="versionTableScroll" /></template>
              <a-table row-key="versionId" :data-source="versions?.records || []" :columns="versionColumns" :pagination="false"
                :scroll="versionTableScroll" :row-class-name="(row) => row.versionId === route.query.version ? 'highlight-version' : ''">
                <template #bodyCell="{ column, record }">
                  <template v-if="column.key === 'version'">
                    <strong>{{ record.version }}</strong>
                    <a-tag v-if="record.isEffective" color="green" class="m-l-xs">当前可用</a-tag>
                  </template>
                  <StatusTag v-else-if="column.key === 'review'" :value="record.moderationStatus" />
                  <StatusTag v-else-if="column.key === 'result'" :value="record.publishResult" />
                  <span v-else-if="column.key === 'date'">{{ formatDate(record.createTime) }}</span>
                  <a-space v-else-if="column.key === 'actions'" wrap :size="4">
                    <a-button v-if="canListFiles && record.sha256" type="link" size="small" @click="showFiles(record.versionId)">文件</a-button>
                    <a-button v-if="canDownloadVersion(record)" type="link" size="small" :disabled="isDownloading" @click="download(record)">下载</a-button>
                    <template v-if="manage && canManage">
                      <a-button v-if="canToggleVersion(record)" type="link" size="small" :disabled="isSaving" @click="toggleVersion(record)">
                        {{ record.publishResult === 'offline' ? '恢复' : '下架' }}
                      </a-button>
                      <a-button type="link" size="small" danger
                        :disabled="isSaving || record.moderationStatus === 'PENDING' || (record.publishResult === 'pending' && record.moderationStatus !== 'DRAFT')"
                        @click="removeVersion(record)">删除</a-button>
                    </template>
                  </a-space>
                </template>
              </a-table>
            </ContentState>
            <a-pagination v-if="versions?.total" class="flex justify-end m-t-md" :current="versions.pageNum"
              :page-size="versions.pageSize" :total="versions.total" show-size-changer @change="changeVersionPage" />
          </template>

          <template v-else>
            <ContentState :loading="!hasRequestedFiles || isLoadingFiles" :error="filesError" :empty="!visibleFiles.length"
              empty-text="该版本暂无文件清单" @retry="loadFiles">
              <template #loading><AssetFileExplorer loading /></template>
              <AssetFileExplorer :files="visibleFiles" :archive="fileArchive" :archive-error="fileArchiveError"
                :can-load-archive="canLoadFilePreview" @load-archive="handleLoadFilePreview" @retry-archive="loadPreview" />
            </ContentState>
          </template>
        </a-card>
      </template>
    </ContentState>
  </section>
</template>

<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { DownloadOutlined, DownOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { assetTypes, optionLabel } from '../constants.js'
import { confirmAction, downloadFile, formatDate, readPage, useAction, useQuery } from '../use-workspace.js'
import { verifyArtifact } from './asset-data.js'
import AssetFileExplorer from './AssetFileExplorer.vue'
import AssetOverview from './AssetOverview.vue'
import ContentState from '../components/ContentState.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusTag from '../components/StatusTag.vue'
import TableSkeleton from '../components/TableSkeleton.vue'

const router = useRouter()
const route = useRoute()
const session = useAuthStore()
const id = computed(() => route.params.id)
const manage = computed(() => route.name === 'asset-manage')
const { data, error, isLoading, load } = useQuery(() => http.AssetAPI.detail({ id: id.value }, { silentError: true }))
const asset = computed(() => data.value?.asset)
const { isSaving, run } = useAction()
const isDownloading = ref(false)
const isOwner = computed(() => Boolean(asset.value && session.user?.id && session.user.id === asset.value.publisherId))
const canManage = computed(() => isOwner.value || session.user?.role === 'SYSTEM_ADMIN')
const canAddVersion = computed(() => isOwner.value && asset.value?.lifecycle === 'published')
const draftToPublish = computed(() => {
  const version = data.value?.displayVersion
  return isOwner.value && asset.value?.lifecycle === 'draft' && version?.moderationStatus === 'DRAFT' ? version : null
})
const canListFiles = computed(() => !!data.value?.permissions?.canListFiles)
const canOfferDownload = computed(() => !!data.value?.effectiveVersion && (!session.user || data.value?.permissions?.canDownload))
const tab = computed(() => {
  if (route.query.tab === 'versions') return 'versions'
  if (route.query.tab === 'files' && canListFiles.value) return 'files'
  return 'overview'
})
const versionPage = ref(1)
const versionPageSize = ref(10)
const { data: versions, error: versionsError, isLoading: isLoadingVersions, load: loadVersions } = useQuery(() =>
  readPage(http.AssetAPI.versions, { id: id.value, pageNum: versionPage.value, pageSize: versionPageSize.value }, { silentError: true })
)
const fileVersionId = computed(() => typeof route.query.version === 'string' ? route.query.version :
  (data.value?.effectiveVersion || data.value?.displayVersion)?.versionId)
const { data: files, error: filesError, isLoading: isLoadingFiles, load: loadFiles } = useQuery(() =>
  http.AssetAPI.files({ id: id.value, versionId: fileVersionId.value }, { silentError: true })
)
const visibleFiles = computed(() => (files.value?.files || []).filter((file) =>
  typeof file?.path === 'string' && !/(?:^|\/)plugin\.yaml$/i.test(file.path)
))
const knownVersions = computed(() => [data.value?.displayVersion, data.value?.effectiveVersion, ...(versions.value?.records || [])].filter(Boolean))
const selectedFileVersion = computed(() => knownVersions.value.find(({ versionId }) => versionId === fileVersionId.value))
const canDownloadSelectedVersion = computed(() => Boolean(selectedFileVersion.value && canDownloadVersion(selectedFileVersion.value)))
const canLoadFilePreview = computed(() => Boolean(session.user && canDownloadSelectedVersion.value))
const hasRequestedFiles = ref(false)
const previewRequest = shallowRef(null)
const pendingArchives = new Map()
const { data: previewPackage, error: previewError, load: loadPreview } = useQuery(() => {
  const request = previewRequest.value
  return request ? fetchVersionZip(request.assetId, request.versionId) : null
})
const fileArchive = computed(() => canLoadFilePreview.value ? previewPackage.value?.blob : null)
const fileArchiveError = computed(() => canLoadFilePreview.value ? previewError.value : null)
const versionOptions = computed(() => {
  const options = new Map(knownVersions.value.map(({ versionId, version }) => [versionId, { value: versionId, label: version }]))
  if (fileVersionId.value && !options.has(fileVersionId.value)) options.set(fileVersionId.value, { value: fileVersionId.value, label: fileVersionId.value })
  return [...options.values()]
})
const versionTableScroll = { x: 1000 }
const versionColumns = [
  { title: '版本', key: 'version', width: 175 }, { title: '审核状态', key: 'review', width: 115 },
  { title: '发布状态', key: 'result', width: 105 }, { title: '变更说明', dataIndex: 'changelog', ellipsis: true },
  { title: '创建时间', key: 'date', width: 175 }, { title: '操作', key: 'actions', width: 264 }
]

watch([id, () => session.user?.id], () => {
  data.value = null
  versions.value = null
  files.value = null
  versionPage.value = 1
  hasRequestedFiles.value = false
  if (id.value) load()
}, { immediate: true })
watch([id, () => asset.value?.assetId, tab, canListFiles, versionPage, versionPageSize], ([, assetId, activeTab, canList]) => {
  if (assetId && (activeTab === 'versions' || canList)) loadVersions()
}, { immediate: true })
watch([id, tab, () => session.user?.id], ([, activeTab]) => {
  if (activeTab === 'files') hasRequestedFiles.value = true
}, { immediate: true })
watch([id, fileVersionId, () => session.user?.id, canListFiles, hasRequestedFiles], ([, selectedId, , canList, requested]) => {
  files.value = null
  filesError.value = null
  previewRequest.value = null
  previewPackage.value = null
  previewError.value = null
  if (requested && canList && selectedId) loadFiles()
}, { immediate: true })
watch(previewRequest, loadPreview)

function setTab(value) {
  router.replace({ query: { ...route.query, tab: value === 'overview' ? undefined : value } })
}

/** 切换头部工具栏的文件版本。 */
function selectFileVersion(versionId) {
  router.replace({ query: { ...route.query, version: versionId } })
}

function showFiles(versionId) {
  router.replace({ query: { ...route.query, tab: 'files', version: versionId } })
}

function changeVersionPage(pageNum, pageSize) {
  versionPage.value = pageNum
  versionPageSize.value = pageSize
}

function openPublish() {
  router.push({ name: 'publish', query: { asset: id.value } })
}

// 打开当前草稿的送审确认页。
function openDraftPublish() {
  router.push({ name: 'publish', query: { mode: 'draft', asset: id.value, version: draftToPublish.value?.versionId } })
}

function canDownloadVersion(version) {
  return asset.value?.lifecycle === 'published' && version.moderationStatus === 'APPROVED' &&
    version.publishResult === 'success' && (data.value?.permissions?.canDownload || !session.user || canManage.value)
}

function canToggleVersion(version) {
  return asset.value?.lifecycle !== 'deprecated' && version.moderationStatus === 'APPROVED' &&
    ['success', 'offline'].includes(version.publishResult)
}

// 开始读取当前版本的预览包。
function handleLoadFilePreview() {
  if (!canLoadFilePreview.value || previewRequest.value) return
  previewRequest.value = { assetId: id.value, versionId: fileVersionId.value }
}

/** 预览和手动下载同时请求同一版本时，共用正在进行的请求。 */
function fetchVersionZip(assetId, versionId) {
  const key = JSON.stringify([session.user?.id, assetId, versionId])
  if (!pendingArchives.has(key)) {
    pendingArchives.set(key, readVersionZip(assetId, versionId).finally(() => pendingArchives.delete(key)))
  }
  return pendingArchives.get(key)
}

/** 获取固定版本的制品，并按既有元数据核对内容。 */
async function readVersionZip(assetId, versionId) {
  const metadata = await http.AssetAPI.artifactMeta({ id: assetId, versionId }, { silentError: true })
  const response = await http.AssetAPI.download({ id: assetId, versionId: metadata.versionId }, { silentError: true, withCredentials: false })
  await verifyArtifact(response.data, metadata)
  return { blob: response.data, version: metadata.version }
}

/** 保存指定版本的 ZIP。 */
async function download(version) {
  if (!version || isDownloading.value) return
  if (!session.user) {
    router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  const assetId = id.value
  const assetName = asset.value?.name?.trim() || assetId
  isDownloading.value = true
  try {
    const cached = previewRequest.value?.assetId === assetId && previewRequest.value?.versionId === version.versionId ? previewPackage.value : null
    const { blob, version: archiveVersion } = cached || await fetchVersionZip(assetId, version.versionId)
    downloadFile({ blob, name: assetName + '-' + (archiveVersion || version.version) + '.zip' })
  } catch (failure) {
    message.error(failure.message || '制品下载失败')
  } finally {
    isDownloading.value = false
  }
}

function refreshAsset() {
  return Promise.all([load(), loadVersions()])
}

function changeAsset(status, title) {
  confirmAction('确认' + title + '？', '此操作将调整整个资产的可用状态。', async () => {
    if (await run(() => http.AssetAPI.changeAsset({ assetId: id.value, status }), '资产状态已更新') !== undefined) await refreshAsset()
  })
}

function toggleVersion(version) {
  const status = version.publishResult === 'offline' ? 'published' : 'offline'
  const title = status === 'offline' ? '下架版本' : '恢复版本'
  confirmAction('确认' + title + '？', '将调整版本 ' + version.version + ' 的可用状态。', async () => {
    if (await run(() => http.AssetAPI.changeVersion({ versionId: version.versionId, status }), title + '成功') !== undefined) await refreshAsset()
  })
}

function removeVersion(version) {
  const last = versions.value?.total === 1
  confirmAction('确认删除版本？', last ? '删除最后一个版本会同时删除该资产。' : '将删除版本 ' + version.version + '。', async () => {
    const result = await run(() => http.AssetAPI.removeVersion({
      versionId: version.versionId, confirmDeleteAsset: last
    }), '版本已删除')
    if (!result) return
    if (result.assetDeleted) await router.replace({ name: 'profile', query: { tab: 'assets' } })
    else await refreshAsset()
  })
}
</script>

<style scoped lang="less">
.asset-file-controls { margin-inline-start: auto; }

:deep(.highlight-version > td) {
  background: #f0f5ff;
}
</style>
