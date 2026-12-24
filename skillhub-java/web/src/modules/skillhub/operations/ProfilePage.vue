<template>
  <section>
    <PageHeader title="个人中心" :description="session.user ? session.user.name + ' · ' + optionLabel(roles, session.user.role) : ''">
      <template #actions><a-button type="primary" @click="router.push({ name: 'publish' })">发布资产</a-button></template>
    </PageHeader>

    <a-card :body-style="{ paddingTop: '8px' }">
      <a-tabs :active-key="tab" @change="search({ tab: $event, keyword: '' })">
        <a-tab-pane v-for="item in tabs" :key="item.key" :tab="item.label" />
      </a-tabs>
      <a-flex justify="space-between" align="center" gap="12" wrap="wrap" class="m-b-md">
        <a-input-search v-model:value="keyword" :placeholder="searchPlaceholder" allow-clear class="!w-[250px]" @search="search({ keyword })" />
        <a-input-search v-if="tab === 'assets'" v-model:value="assetIdInput" class="!w-[280px]"
          :maxlength="50" placeholder="输入资产 ID，打开私有资产或草稿" enter-button="管理资产" @search="manageById" />
      </a-flex>

      <ContentState :loading="isLoading" :error="error" :empty="!data?.records?.length" :empty-text="emptyText" @retry="load">
        <template #empty>
          <a-button v-if="filters.keyword" @click="search({ keyword: '' })">清除搜索</a-button>
          <router-link v-else-if="tab === 'drafts'" :to="{ name: 'publish' }">发布资产</router-link>
        </template>
        <template #loading><TableSkeleton :columns="columns" :scroll="tab === 'drafts' ? assetListScroll(columns) : { x: 780 }" /></template>
        <AssetListTable v-if="tab === 'drafts'" :rows="data?.records || []" :columns="columns" :asset-link="assetLink">
          <template #actions="{ record }"><router-link :to="publishDraftLink(record)">发布草稿</router-link></template>
        </AssetListTable>
        <a-table v-else row-key="id" :data-source="data?.records || []" :columns="columns" :pagination="false" :scroll="{ x: 780 }">
          <template #bodyCell="{ column, record }">
            <router-link v-if="column.key === 'name'" :to="assetLink(record)">{{ record.name }}</router-link>
            <template v-else-if="column.key === 'state'">
              <StatusTag :value="tab === 'deprecated' ? record.lifecycle : record.review || record.status" />
            </template>
            <span v-else-if="column.key === 'latestVersion'">{{ record.currentVersion || '—' }}</span>
            <template v-else-if="column.key === 'date'">{{ formatDate(record.updatedAt || record.createdAt) }}</template>
            <template v-else-if="column.key === 'action'">
              <router-link v-if="tab === 'assets'" :to="assetLink(record)">管理资产</router-link>
              <template v-else-if="tab === 'deprecated'">
                <a-button v-if="canDeleteAsset(record)" type="link" size="small" danger :disabled="isDeleting"
                  @click="handleDeleteAsset(record)">永久删除</a-button>
                <span v-else>—</span>
              </template>
              <router-link v-else :to="{ name: 'moderation', query: { status: 'history', record: record.id } }">查看审核</router-link>
            </template>
          </template>
        </a-table>
      </ContentState>
      <a-pagination v-if="!error && data?.total" :disabled="isLoading" class="flex justify-end m-t-md" :current="data.pageNum" :page-size="data.pageSize" :total="data.total" show-size-changer
        @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
    </a-card>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { optionLabel, roles } from '../constants.js'
import { reviewRow } from '../review/review-data.js'
import { ASSET_LIST_COLUMNS, assetListScroll, draftAsset, marketAsset } from '../assets/asset-data.js'
import AssetListTable from '../assets/AssetListTable.vue'
import { confirmAction, formatDate, readPage, useAction, useListState, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusTag from '../components/StatusTag.vue'

const session = useAuthStore()
const router = useRouter()
const { route, filters, keyword, update, search } = useListState({ tab: 'assets', keyword: '', pageNum: 1, pageSize: 10 })
const assetIdInput = ref('')
const { isSaving: isDeleting, run: runDelete } = useAction()
const canManageAssets = computed(() => Boolean(session.user?.permissions?.includes('asset.manage_own')))
const assetLifecycles = { assets: 'published', drafts: 'draft', deprecated: 'deprecated' }
const tabs = computed(() => {
  const items = [
    { key: 'assets', label: '我的公开资产' }, { key: 'drafts', label: '我的草稿' }
  ]
  if (canManageAssets.value) items.push({ key: 'deprecated', label: '废弃资产' })
  if (session.user?.permissions?.includes('moderation.review')) items.push({ key: 'reviews', label: '审核历史' })
  return items
})
const tab = computed(() => tabs.value.some(({ key }) => key === filters.value.tab) ? filters.value.tab : 'assets')
const searchPlaceholder = computed(() => ({
  drafts: '搜索草稿名称、标识或标签',
  deprecated: '搜索废弃资产'
})[tab.value] || '搜索资产')
const emptyText = computed(() => {
  if (filters.value.keyword) return tab.value === 'drafts' ? '未找到匹配的草稿' : '未找到匹配的记录'
  if (tab.value === 'drafts') return '暂无草稿'
  if (tab.value === 'deprecated') return '暂无废弃资产'
  if (tab.value === 'assets') return data.value?.total ? '此页暂无你的公开资产' : '暂无公开资产'
  return '此处暂无记录'
})
const { data, error, isLoading, load } = useQuery(async () => {
  const options = { silentError: true }
  const { keyword, pageNum, pageSize } = filters.value
  if (tab.value === 'reviews') {
    const page = await readPage(http.ReviewAPI.history, {
      pageNum, pageSize, assetName: keyword.trim() || undefined
    }, options)
    return { ...page, records: (page?.records || []).map(reviewRow) }
  }
  const ownerId = session.user?.id
  if (!ownerId) return null

  const activeTab = tab.value
  const publisherName = activeTab === 'deprecated' ? undefined : session.user?.name?.trim()
  if (activeTab === 'assets' && !publisherName) return null
  const page = await readPage(http.AssetAPI.list, {
    lifecycle: assetLifecycles[activeTab], publisherName, keyword: keyword.trim() || undefined, pageNum, pageSize
  }, options)
  const records = page?.records || []
  if (activeTab === 'assets') {
    // 显示名允许重复，管理入口仍按发布者 ID 限定本人。
    return { ...page, records: records.filter(({ publisherId }) => publisherId === ownerId).map(marketAsset) }
  }
  return { ...page, records: records.map(activeTab === 'drafts' ? draftAsset : marketAsset) }
})
const draftColumns = [
  ...ASSET_LIST_COLUMNS.filter(({ dataIndex }) => dataIndex !== 'owner').map((column) =>
    column.dataIndex === 'currentVersion' ? { ...column, title: '草稿版本' } : column),
  { title: '操作', key: 'actions', width: 105 }
]
const columns = computed(() => {
  if (tab.value === 'drafts') return draftColumns
  const name = { title: '资产', key: 'name' }
  const date = { title: '更新时间', key: 'date', width: 170 }
  const action = { title: '操作', key: 'action', width: 120 }
  const state = { title: '状态', key: 'state', width: 110 }
  if (tab.value === 'reviews') return [name, { title: '版本', dataIndex: 'version' }, state, date, action]
  const version = { title: '最新版本', key: 'latestVersion', width: 115 }
  if (tab.value === 'deprecated') return [name, { title: '发布者', dataIndex: 'owner', width: 140 }, version, state, date, action]
  return [name, version, state, date, action]
})

watch([filters, tab, () => session.user?.id, () => session.user?.name], load, { immediate: true })

/** 作者和系统管理员可删除废弃资产。 */
function canDeleteAsset(record) {
  return Boolean(record.id && record.lifecycle === 'deprecated' && canManageAssets.value &&
    (record.publisherId === session.user?.id || session.user?.role === 'SYSTEM_ADMIN'))
}

/** 确认后按资产 ID 永久删除，并按当前分页重新查询。 */
function handleDeleteAsset(record) {
  if (isDeleting.value || !canDeleteAsset(record)) return
  const operatorId = session.user.id
  const assetId = record.id
  confirmAction('永久删除「' + record.name + '」？', '该资产及所有版本将被删除，且无法恢复。', async () => {
    if (session.user?.id !== operatorId || !canDeleteAsset(record)) return
    const result = await runDelete(() => http.AssetAPI.removeAsset({ assetId }))
    if (result == null) return
    if (result.deleted !== true || result.assetId !== assetId) {
      message.error('未收到资产删除确认')
      return
    }
    message.success('资产已永久删除')
    if (session.user?.id === operatorId && tab.value === 'deprecated') await load()
  })
}

// 通过已有资产 ID 打开管理页，资源归属由后端校验。
function manageById() {
  const id = assetIdInput.value.trim()
  if (id) router.push({ name: 'asset-manage', params: { id } })
}

/** 生成资产名称在当前页签对应的详情链接。 */
function assetLink(row) {
  if (tab.value === 'drafts' || tab.value === 'deprecated') {
    return { name: 'asset-manage', params: { id: row.id }, query: { from: route.fullPath } }
  }
  if (tab.value === 'assets') return { name: 'asset-manage', params: { id: row.id } }
  return { name: 'asset-detail', params: { id: row.assetId || row.id }, query: { from: route.fullPath } }
}

/** 预选待送审的草稿版本。 */
function publishDraftLink(record) {
  return { name: 'publish', query: { mode: 'draft', asset: record.id, version: record.versionId } }
}
</script>
