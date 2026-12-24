<template>
  <section class="dashboard" :aria-busy="isLoading">
    <ContentState :error="error" @retry="load">
      <div class="overview" :class="{ 'has-tasks': tasks.length }">
        <section class="summary">
          <div class="summary-content">
            <h1>资产总览</h1>
            <dl class="summary-metrics" :class="{ 'metric-pair': metrics.length > 1 }">
              <div v-for="item in metrics" :key="item.key">
                <dt><component :is="item.icon" aria-hidden="true" />{{ item.label }}</dt>
                <dd :aria-busy="item.loading">
                  <a-skeleton-input v-if="item.loading" active size="small" />
                  <a-button v-else-if="item.error" type="link" size="small" class="!px-0" @click="loadDownloadCount">重试</a-button>
                  <template v-else>{{ item.value?.toLocaleString('zh-CN') ?? '—' }}</template>
                </dd>
              </div>
            </dl>
            <form class="market-search" role="search" @submit.prevent="handleSearch">
              <a-input v-model:value="keyword" :bordered="false" placeholder="搜索资产名称、标识或标签"
                aria-label="搜索资产市场" allow-clear>
                <template #prefix><SearchOutlined aria-hidden="true" /></template>
              </a-input>
              <a-button type="primary" html-type="submit">搜索市场</a-button>
            </form>
          </div>
          <div class="summary-art" aria-hidden="true">
            <div class="platform"><AppstoreFilled /></div>
          </div>
        </section>

        <section v-if="tasks.length" class="tasks">
          <a-flex align="center" justify="space-between" class="task-heading">
            <h2>我的待办</h2>
            <span v-if="taskTotal" class="text-prompt text-xs">共 {{ taskTotal }} 项</span>
            <span v-else-if="tasks.every((task) => task.count === 0)" class="task-clear"><CheckCircleOutlined /> 暂无待办</span>
          </a-flex>
          <div class="task-list">
            <router-link v-for="task in tasks" :key="task.path" :to="task.to"
              class="task" :class="{ pending: task.count > 0 }">
              <component :is="task.icon" class="task-icon" aria-hidden="true" />
              <span class="flex-1">{{ task.label }}</span>
              <strong>{{ task.count ?? '—' }}</strong>
              <RightOutlined aria-hidden="true" />
            </router-link>
          </div>
        </section>
      </div>

      <a-flex align="center" justify="space-between" wrap="wrap" :gap="12" class="discovery">
        <a-flex align="center" :gap="16">
          <h2>发现资产</h2>
        </a-flex>
        <router-link :to="marketLink" class="more">查看全部 <ArrowRightOutlined /></router-link>
      </a-flex>
      <div v-if="isLoading" class="dashboard-grid" role="status" aria-label="正在加载资产">
        <a-card v-for="index in 6" :key="index"><a-skeleton active avatar :paragraph="{ rows: 3 }" /></a-card>
      </div>
      <div v-else-if="data?.assets?.length" class="dashboard-grid">
        <AssetCard v-for="asset in data.assets" :key="asset.id" :asset="asset" :from="route.fullPath"
          @select-tag="handleTag" />
      </div>
      <a-empty v-else description="暂无已上架的公开资产" class="py-9" />
    </ContentState>
  </section>
</template>

<script setup>
import { computed, inject, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AppstoreFilled, ArrowRightOutlined, CheckCircleOutlined, DownloadOutlined,
  EditOutlined, FolderOpenOutlined, RightOutlined, SafetyCertificateOutlined, SearchOutlined, TeamOutlined
} from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { marketAsset } from './assets/asset-data.js'
import { reviewQueueKey } from './review/review-data.js'
import { useQuery } from './use-workspace.js'
import ContentState from './components/ContentState.vue'
import AssetCard from './assets/AssetCard.vue'

const route = useRoute()
const router = useRouter()
const session = useAuthStore()
const keyword = ref('')
const canViewDownloads = computed(() => Boolean(session.user?.permissions?.includes('stats.view')))
const taskIcons = { profile: EditOutlined, moderation: SafetyCertificateOutlined, groups: TeamOutlined }
const marketLink = { name: 'market' }
const { data, error, isLoading, load } = useQuery(async () => {
  const result = await http.AssetAPI.list({ sort: 'latest', pageNum: 1, pageSize: 6 }, { silentError: true })
  return {
    assets: (result.records || []).map(marketAsset),
    total: result.total
  }
})
const { data: downloadCount, error: downloadCountError, isLoading: isLoadingDownloadCount, load: loadDownloadCount } = useQuery(async () => {
  if (!canViewDownloads.value) return null
  const overview = await http.OperationsAPI.statsOverview({}, { silentError: true })
  return overview?.totalDownloads ?? null
})
const metrics = computed(() => [
  { key: 'assets', label: '公开资产', icon: FolderOpenOutlined, value: data.value?.total, loading: isLoading.value },
  ...(canViewDownloads.value ? [{
    key: 'downloads', label: '下载数量', icon: DownloadOutlined,
    value: downloadCount.value, loading: isLoadingDownloadCount.value, error: downloadCountError.value
  }] : [])
])
const reviewQueue = inject(reviewQueueKey, null)
const { data: draftCount, load: loadDraftCount } = useQuery(async () => {
  if (!session.user?.id) return null
  const page = await http.AssetAPI.list({ lifecycle: 'draft', pageNum: 1, pageSize: 1 }, { silentError: true })
  return page?.total ?? null
})
const tasks = computed(() => [
  ...(reviewQueue?.task.value ? [reviewQueue.task.value] : []),
  ...(session.user?.id ? [{ path: '/profile?tab=drafts', label: '我的草稿', count: draftCount.value }] : [])
].map((task) => {
  const { name, query } = router.resolve(task.path)
  const to = name === 'groups' && task.count ? { name, query: { ...query, pending: '1' } } : task.path
  return { ...task, to, icon: taskIcons[name] || CheckCircleOutlined }
}).sort((a, b) => b.count - a.count))
const taskTotal = computed(() => tasks.value.reduce((sum, task) => sum + (task.count ?? 0), 0))

// 在资产市场搜索，留空时浏览全部资产。
function handleSearch() {
  const term = keyword.value.trim()
  router.push({ name: 'market', query: { keyword: term || undefined } })
}

/** 沿用当前排序，在市场中查看同标签资产。 */
function handleTag(tag) {
  router.push({ name: 'market', query: { tag } })
}

watch([() => session.user?.id, canViewDownloads], () => {
  downloadCount.value = null
  loadDownloadCount()
}, { immediate: true })

watch(() => session.user?.id, () => {
  data.value = null
  draftCount.value = null
  loadDraftCount()
  load()
}, { immediate: true })
</script>

<style scoped lang="less">
.dashboard {
  container-type: inline-size;
  color: #182844;

  h1, h2, dl, dd { margin: 0; }
  h1 { font-size: 23px; line-height: 30px; font-weight: 700; }
  h2 { font-size: 18px; line-height: 26px; font-weight: 650; }
}

.overview {
  display: grid;
  gap: 16px;
  &.has-tasks { grid-template-columns: minmax(0, 2fr) minmax(288px, 1fr); }
}

.summary {
  position: relative;
  isolation: isolate;
  overflow: hidden;
  padding: 20px 24px;
  border-radius: 16px;
  border: 1px solid #dce5fd;
  background: radial-gradient(ellipse at 98% 12%, #e1e4ff, transparent 55%),
    linear-gradient(110deg, #fff 4%, #f0f5ff 59%, #dcedff);
}

.summary-content {
  position: relative;
  z-index: 1;
  width: min(68%, 570px);
}

.summary-metrics {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  padding: 16px 0;

  &.metric-pair { grid-template-columns: repeat(2, minmax(0, 1fr)); }

  > div + div { border-inline-start: 1px solid #d9e3f9; padding-left: 18%; }
  dt { display: flex; align-items: center; gap: 6px; color: #526584; font-size: 13px; }
  dt :deep(.anticon) { color: #5276d4; font-size: 15px; }
  dd { margin-top: 3px; font-size: 27px; font-weight: 700; font-variant-numeric: tabular-nums; line-height: 32px; }
}

.market-search {
  display: flex;
  align-items: center;
  padding: 3px;
  background: #fff;
  border: 1px solid #d7e1f6;
  border-radius: 11px;
  box-shadow: 0 3px 10px #3557a309;

  &:focus-within { border-color: @primary-color; box-shadow: 0 0 0 3px #336cfb18; }
  :deep(.ant-input-prefix) { color: #8090ab; margin-inline-end: 8px; }
}

.summary-art {
  position: absolute;
  inset: 0 0 0 auto;
  display: grid;
  place-items: center;
  width: 32%;
  background: radial-gradient(ellipse at 50% 80%, #93b1ff55, transparent 52%);
  pointer-events: none;

  &::before {
    content: '';
    position: absolute;
    inset: -35% -40%;
    transform: rotate(-25deg) skewX(35deg);
    background-image: linear-gradient(#fff9 1px, transparent 1px), linear-gradient(90deg, #fff9 1px, transparent 1px);
    background-size: 34px 34px;
    mask-image: radial-gradient(ellipse, #000 25%, transparent 68%);
  }
}

.platform {
  position: relative;
  display: grid;
  place-items: center;
  width: 94px;
  height: 94px;
  transform: translateY(-20px) rotateX(55deg) rotateZ(-40deg);
  transform-style: preserve-3d;
  border: 2px solid #ffffffab;
  border-radius: 22px;
  background: linear-gradient(130deg, #8fbfff, #506eff 52%, #6746ed);
  box-shadow: -4px 6px 0 #5167ea, inset 1px 3px 9px #ffffff66;
  color: white;
  font-size: 48px;

  &::before, &::after {
    position: absolute;
    content: '';
    inset: -8px;
    border: 2px solid #ffffffed;
    border-radius: 24px;
    background: linear-gradient(145deg, #ffffffd9, #a0caffaa);
    box-shadow: -3px 5px 0 #8ea9ff88, -10px 15px 24px #586ede38;
    transform: translateZ(-28px);
  }
  &::after { inset: -14px; transform: translateZ(-53px); }
}

.tasks {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px;
  border-radius: 16px;
  border: 1px solid #e1e7f2;
  background: white;
}

.task-heading { padding-inline: 4px; }
.task-clear { color: #148060; font-size: 12px; }
.task-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.task {
  display: flex;
  gap: 10px;
  align-items: center;
  min-height: 40px;
  padding: 6px 10px;
  color: #485b76;
  font-size: 14px;
  border-radius: 9px;
  .task-icon { color: #697d9a; font-size: 16px; }
  strong { color: #72839c; font-variant-numeric: tabular-nums; }
  :deep(.anticon-right) { font-size: 11px; color: #8393ad; }
  &.pending {
    color: #244caa;
    font-weight: 600;
    background: #eff4ff;
    .task-icon { color: @primary-color; }
    strong { min-width: 21px; padding-inline: 5px; line-height: 21px; border-radius: 12px; background: @primary-color; color: white; text-align: center; }
  }
  &:hover, &:focus-visible { background: #e6efff; color: #174ac1; }
}

.discovery {
  margin: 22px 0 14px;

  :deep(.ant-segmented) { background: #e9eff8; padding: 3px; }
  :deep(.ant-segmented-item-selected) { color: #245bd7; font-weight: 600; }
  .more { display: inline-flex; align-items: center; gap: 6px; font-size: 14px; color: #285cd0; }
  .more:hover { color: @primary-color; }
}

.dashboard-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

@container (max-width: 990px) {
  .summary-content { width: 75%; }
  .summary-metrics > div + div { padding-left: 12%; }
  .summary-art { width: 25%; transform: scale(.77); }
}

@container (max-width: 870px) {
  .summary { padding-inline: 18px; }
  .summary-art { display: none; }
  .summary-content { width: 100%; }
  .dashboard-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
