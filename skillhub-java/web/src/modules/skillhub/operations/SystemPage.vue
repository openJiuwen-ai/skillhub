<template>
  <section>
    <PageHeader title="系统管理" description="管理站点设置、通知事件与后台任务。">
      <template #actions>
        <a-button @click="router.push({ name: 'review-flows' })"><BranchesOutlined /> 审核流程配置</a-button>
      </template>
    </PageHeader>
    <a-card :body-style="{ padding: '4px 20px 20px' }">
      <a-tabs :active-key="active" @change="switchTab">
        <a-tab-pane key="settings"><template #tab><SettingOutlined />站点设置</template></a-tab-pane>
        <a-tab-pane key="endpoints"><template #tab><ApiOutlined />扫描服务 {{ scanServices?.total ?? '' }}</template></a-tab-pane>
        <a-tab-pane key="notifications"><template #tab><BellOutlined />通知事件</template></a-tab-pane>
        <a-tab-pane key="jobs"><template #tab><DatabaseOutlined />任务与索引</template></a-tab-pane>
      </a-tabs>
      <ContentState :loading="activeLoading" :error="activeError" @retry="refreshTab">
        <template v-if="active === 'settings' && site.config">
          <div class="settings-grid">
            <section class="setting-block">
              <h2><SafetyCertificateOutlined /> 登录方式</h2>
              <div v-for="item in providers" :key="item.value" class="setting-row">
                <div>
                  <strong>{{ item.label }}</strong>
                  <p>{{ settings[item.value] ? '登录页已展示此入口' : '登录页已隐藏此入口' }}</p>
                </div>
                <a-tooltip :title="lastProvider(item.value) ? '至少保留一种可用的登录方式' : ''">
                  <a-switch v-model:checked="settings[item.value]" :disabled="isSaving || lastProvider(item.value)" :aria-label="item.label + ' 登录'" />
                </a-tooltip>
              </div>
            </section>
            <section class="setting-block retrieval">
              <h2><SearchOutlined /> 检索配置</h2>
              <div class="setting-row">
                <div><strong>融合排序参数 RRF k</strong><p>取值 1 至 200，数值越小越偏重靠前的结果</p></div>
                <a-input-number v-model:value="settings.retrieval_rrf_k" :disabled="isSaving" :min="1" :max="200" :precision="0" aria-label="RRF 参数" />
              </div>
              <div class="weight">
                <a-flex justify="space-between" wrap="wrap" gap="small">
                  <strong>关键词 BM25 · {{ weight }}%</strong>
                  <strong>向量 · {{ 100 - weight }}%</strong>
                </a-flex>
                <a-slider v-model:value="settings.retrieval_rrf_bm25_weight" :disabled="isSaving" :min="0" :max="1" :step="0.01" aria-label="关键词检索权重" />
                <p>向量权重由服务端按 1 减去 BM25 权重计算。</p>
              </div>
            </section>
          </div>
          <a-flex align="center" justify="space-between" class="settings-save" wrap="wrap" gap="small">
            <span v-if="settingsDirty" class="changed">待保存 · {{ changedLabels.join('、') }}</span>
            <span v-else class="text-prompt">当前为已保存的配置</span>
            <a-flex gap="small">
              <a-button :disabled="!settingsDirty || isSaving" @click="restoreSettings">撤销修改</a-button>
              <a-button type="primary" :disabled="!settingsDirty || !validSettings || isSaving" :loading="isSaving" @click="saveSettings">应用设置</a-button>
            </a-flex>
            <span v-if="settingsDirty && !validSettings" class="changed">RRF k 应为 1 至 200 的整数，BM25 权重应在 0 至 1 之间。</span>
          </a-flex>
        </template>

        <div v-else-if="active === 'endpoints'">
          <a-flex justify="space-between" align="center" wrap="wrap" gap="small" class="m-b-md">
            <a-flex gap="small" align="center" wrap="wrap">
              <a-input-search v-model:value="endpointKeyword" placeholder="搜索服务名称" class="!w-[235px]" allow-clear
                @search="searchServices" />
              <FilterPills label="服务状态" :value="endpointState" :options="serviceOptions" @change="setServiceState" />
            </a-flex>
            <a-button type="primary" @click="editEndpoint()"><PlusOutlined /> 添加扫描服务</a-button>
          </a-flex>
          <a-empty v-if="!visibleServices.length && !isLoadingServices" description="没有匹配的扫描服务">
            <a-button v-if="endpointKeyword || endpointState" @click="clearServiceFilters">清除筛选</a-button>
          </a-empty>
          <div class="settings-grid">
            <article v-for="item in visibleServices" :key="item.id" class="setting-block">
              <a-flex align="center" justify="space-between" wrap="wrap" gap="small">
                <a-flex align="center" wrap="wrap" gap="small">
                  <strong class="text-base">{{ item.name }}</strong><StatusTag :value="item.enabled ? 'active' : 'disabled'" />
                </a-flex>
                <a-switch :checked="item.enabled" :disabled="isSaving || isEndpointSaving" :aria-label="'启用' + item.name" @change="toggleService(item)" />
              </a-flex>
              <a-flex class="address" align="center" :gap="8">
                <b>{{ item.method }}</b><code class="truncate" :title="item.url">{{ item.url }}</code>
              </a-flex>
              <a-flex align="center" wrap="wrap" :gap="14" class="text-prompt">
                <span><ClockCircleOutlined /> 超时 {{ item.timeoutSec }} 秒</span>
                <span><ReloadOutlined /> 重试 {{ item.retryTimes }} 次</span>
              </a-flex>
              <a-flex align="center" justify="space-between" wrap="wrap" gap="small" class="service-footer">
                <a-tooltip v-if="item.flows?.length" :title="item.flows.join('、')">
                  <router-link :to="flowLink(item.id)">{{ item.flows.length }} 个流程引用</router-link>
                </a-tooltip>
                <span v-else-if="flowReferences" class="text-prompt">暂无流程引用</span>
                <a-flex gap="small">
                  <a-button size="small" :disabled="isSaving" @click="editEndpoint(item)">编辑</a-button>
                  <a-tooltip :title="item.flows?.length ? '请先从引用流程中移除服务' : ''">
                    <a-button size="small" danger :disabled="Boolean(item.flows?.length) || isSaving" @click="removeEndpoint(item)">删除</a-button>
                  </a-tooltip>
                </a-flex>
              </a-flex>
            </article>
          </div>
          <a-pagination v-if="scanServices?.total > 8" :current="scanServices?.pageNum || servicePage" :total="scanServices.total"
            :page-size="8" :show-size-changer="false" class="flex justify-end m-t-md" @change="servicePage = $event" />
        </div>

        <NotificationTrigger v-else-if="active === 'notifications'" />

        <div v-else-if="active === 'jobs'">
          <MetricStrip :items="metrics" :loading="isLoadingOverview" />
          <a-flex class="index-job m-b-lg" justify="space-between" align="center" wrap="wrap" gap="small">
            <div>
              <a-flex align="center" gap="small" class="m-b-xs">
                <strong class="text-base">检索索引</strong>
                <a-tag v-if="jobLabels[indexJob?.status]">{{ jobLabels[indexJob.status] }}</a-tag>
                <StatusTag v-else-if="indexJob" :value="indexJob.status" />
              </a-flex>
              <span class="text-prompt">定时任务最近结束 {{ showDate(indexJob?.lastFinishTime) }}</span>
            </div>
            <a-space>
              <a-select v-model:value="indexMode" :options="indexModes" aria-label="索引重建模式" :disabled="indexBusy" />
              <a-button type="primary" :loading="indexBusy" :disabled="isLoadingJobs || isSaving" @click="handleRebuildIndex">
                {{ indexBusy ? '正在重建' : '重建索引' }}
              </a-button>
            </a-space>
          </a-flex>
          <a-flex align="center" justify="space-between" class="m-b-md">
            <strong class="text-base">后台任务</strong>
            <a-button size="small" :loading="isLoadingJobs" @click="loadJobs"><ReloadOutlined /> 刷新</a-button>
          </a-flex>
          <a-table row-key="taskId" :columns="jobColumns" :data-source="jobs" :pagination="false" :scroll="{ x: 960 }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'status'">
                <a-tag v-if="jobLabels[record.status]">{{ jobLabels[record.status] }}</a-tag>
                <StatusTag v-else :value="record.status" />
              </template>
              <template v-else-if="column.key === 'start'">{{ showDate(record.lastStartTime) }}</template>
              <template v-else-if="column.key === 'finish'">{{ showDate(record.lastFinishTime) }}</template>
              <template v-else-if="column.key === 'elapsed'">{{ record.durationMs == null ? '—' : record.durationMs + ' ms' }}</template>
            </template>
          </a-table>
        </div>
      </ContentState>
    </a-card>

    <a-modal v-model:open="showAssetIndex" title="增量重建检索索引" :width="1100" ok-text="确认重建"
      :confirm-loading="isRebuildingIndex" :mask-closable="false" :closable="!isRebuildingIndex" destroy-on-close
      :keyboard="!isRebuildingIndex" :cancel-button-props="{ disabled: isRebuildingIndex }"
      :ok-button-props="{ disabled: !indexAssetIds.length || indexBusy || isLoadingIndexAssets || Boolean(indexAssetsError) }"
      @ok="handleRebuildSelectedAssets">
      <a-flex justify="space-between" align="center" wrap="wrap" gap="small" class="m-b-md">
        <a-input-search class="max-w-[440px]" allow-clear :maxlength="512" :disabled="isRebuildingIndex"
          placeholder="搜索名称、描述或标签" aria-label="搜索待重建资产" enter-button="搜索" @search="searchIndexAssets" />
        <a-space>
          <span class="text-prompt">已选 {{ indexAssetIds.length }} / {{ maxIndexAssets }}</span>
          <a-button type="link" size="small" :disabled="isRebuildingIndex || !indexAssetIds.length"
            @click="indexAssetIds = []">清空选择</a-button>
        </a-space>
      </a-flex>
      <ContentState :loading="isLoadingIndexAssets" :error="indexAssetsError" :empty="!indexAssetRows.length"
        :empty-text="indexAssetSearch ? '没有匹配的资产' : '暂无已发布的公开资产'" @retry="loadIndexAssets">
        <AssetListTable :rows="indexAssetRows" :columns="ASSET_LIST_COLUMNS" :row-selection="indexAssetSelection" />
      </ContentState>
      <a-pagination class="flex flex-wrap justify-end m-t-md"
        :current="indexAssetPageData?.pageNum || indexAssetPage" :page-size="indexAssetsPageSize"
        :total="indexAssetPageData?.total || 0" :show-total="(total) => '共 ' + total + ' 项资产'"
        show-size-changer :page-size-options="['5', '10', '20']" :hide-on-single-page="false"
        :disabled="isLoadingIndexAssets || isRebuildingIndex || Boolean(indexAssetsError)" @change="changeIndexAssetPage" />
    </a-modal>

    <RecordDrawer :record="editing" :title="editing?.id ? '编辑扫描服务' : '添加扫描服务'" :fields="fields" :saving="isEndpointSaving"
      allow-next @close="editing = null" @save="saveEndpoint" />
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import {
  ApiOutlined, AppstoreOutlined, BellOutlined, BranchesOutlined, ClockCircleOutlined, DatabaseOutlined, FileSearchOutlined,
  PlusOutlined, ReloadOutlined, SafetyCertificateOutlined, SearchOutlined, SettingOutlined, TeamOutlined
} from '@ant-design/icons-vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import http from '@/http/index.js'
import { scanEndpoint } from '../review/review-data.js'
import { useSiteConfigStore } from '@/store/modules/site-config.store.js'
import { providerNames } from '../constants.js'
import AssetListTable from '../assets/AssetListTable.vue'
import { ASSET_LIST_COLUMNS, marketAsset } from '../assets/asset-data.js'
import { confirmAction, confirmDiscard, formatDate, useAction, useQuery, useSequenceEditor, readPage, readSequence } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import FilterPills from '../components/FilterPills.vue'
import MetricStrip from '../components/MetricStrip.vue'
import PageHeader from '../components/PageHeader.vue'
import RecordDrawer from '../components/RecordDrawer.vue'
import StatusTag from '../components/StatusTag.vue'
import NotificationTrigger from './NotificationTrigger.vue'

const route = useRoute()
const router = useRouter()
const active = computed(() => ['endpoints', 'jobs', 'notifications'].includes(route.query.tab) ? route.query.tab : 'settings')
const site = useSiteConfigStore()
const { error: siteError, isLoading: isLoadingSite, load: loadSite } = useQuery(site.load)
const { data: scanServices, error: servicesError, isLoading: isLoadingServices, load: loadServices } = useQuery(() =>
  readPage(http.ReviewAPI.scanServices, { ...serviceFilters.value, pageNum: servicePage.value, pageSize: 8 }, { silentError: true })
)
const { data: flowReferences, load: loadFlowReferences } = useQuery(() =>
  readSequence(http.ReviewAPI.flows, {}, { silentError: true })
)
const { data: taskRows, error: jobsError, isLoading: isLoadingJobs, load: loadJobs } = useQuery(() =>
  http.OperationsAPI.schedulerTasks({}, { silentError: true, timeout: 15000 })
)
const { data: overview, isLoading: isLoadingOverview, load: loadOverview } = useQuery(() =>
  http.OperationsAPI.statsOverview({}, { silentError: true })
)
const activeLoading = computed(() => ({
  settings: isLoadingSite.value && !site.config,
  endpoints: isLoadingServices.value && !scanServices.value,
  jobs: isLoadingJobs.value && !taskRows.value
})[active.value] || false)
const activeError = computed(() => ({
  settings: siteError.value, endpoints: servicesError.value, jobs: jobsError.value
})[active.value])
const { run, isSaving } = useAction()
const settings = ref({})
const baseline = ref({})
const providers = Object.entries(providerNames).map(([key, label]) => ({ value: key + '_oauth_enabled', label }))
const labels = {
  ...Object.fromEntries(providers.map(({ value, label }) => [value, label + ' 登录'])),
  retrieval_rrf_k: 'RRF 参数', retrieval_rrf_bm25_weight: '检索权重'
}
const changedKeys = computed(() => Object.keys(labels).filter((key) => settings.value[key] !== baseline.value[key]))
const changedLabels = computed(() => changedKeys.value.map((key) => labels[key]))
const settingsDirty = computed(() => Boolean(changedKeys.value.length))
const validSettings = computed(() => Number.isInteger(settings.value.retrieval_rrf_k)
  && settings.value.retrieval_rrf_k >= 1 && settings.value.retrieval_rrf_k <= 200
  && Number.isFinite(settings.value.retrieval_rrf_bm25_weight)
  && settings.value.retrieval_rrf_bm25_weight >= 0 && settings.value.retrieval_rrf_bm25_weight <= 1
  && providers.some(({ value }) => settings.value[value] === true))
const weight = computed(() => Math.round(settings.value.retrieval_rrf_bm25_weight * 100))

const endpointKeyword = ref(typeof route.query.serviceSearch === 'string' ? route.query.serviceSearch : '')
const endpointState = ref(['enabled', 'disabled'].includes(route.query.serviceState) ? route.query.serviceState : '')
const serviceOptions = [{ value: '', label: '全部' }, { value: 'enabled', label: '已启用' }, { value: 'disabled', label: '已停用' }]
const appliedServiceSearch = ref(endpointKeyword.value.trim())
const serviceFilters = computed(() => ({
  name: appliedServiceSearch.value || undefined,
  enabled: endpointState.value ? endpointState.value === 'enabled' : undefined
}))
const servicePage = ref(Math.max(1, Math.trunc(Number(route.query.servicePage)) || 1))
const flowNamesByEndpoint = computed(() => {
  const result = new Map()
  for (const flow of flowReferences.value || []) {
    for (const node of flow.nodes || []) {
      const names = result.get(node.endpointId) || []
      names.push(flow.flowName)
      result.set(node.endpointId, names)
    }
  }
  return result
})
const visibleServices = computed(() => (scanServices.value?.records || []).map((endpoint) => ({
  ...scanEndpoint(endpoint), flows: flowNamesByEndpoint.value.get(endpoint.endpointId) || []
})))
const fields = [
  { key: 'name', label: '服务名称', required: true }, { key: 'url', label: '请求地址', required: true },
  { key: 'method', label: '方法', type: 'select', options: [{ value: 'POST', label: 'POST' }, { value: 'GET', label: 'GET' }], initial: 'POST', required: true },
  { key: 'headersJson', label: '请求头 JSON', type: 'textarea', initial: '{}' }, { key: 'bodyTemplate', label: '请求体 JSON 模板', type: 'textarea' },
  { key: 'timeoutSec', label: '超时秒数', type: 'number', min: 1, initial: 10, required: true },
  { key: 'retryTimes', label: '失败重试次数', type: 'number', min: 0, initial: 1, required: true },
  { key: 'enabled', label: '启用服务', type: 'switch', initial: true }
]
const { editing, edit: editEndpoint, save: saveEndpoint, isSaving: isEndpointSaving } = useSequenceEditor({
  saveRecord: (values) => http.ReviewAPI.saveEndpoint(values),
  fetchRows: async () => (await readSequence(http.ReviewAPI.scanServices, serviceFilters.value)).map(scanEndpoint),
  reload: loadServices
})

const jobs = computed(() => Array.isArray(taskRows.value) ? taskRows.value : [])
const indexJob = computed(() => jobs.value.find(({ taskId }) => taskId === 'index-rebuild'))
const { run: runIndexRebuild, isSaving: isRebuildingIndex } = useAction()
const indexBusy = computed(() => isRebuildingIndex.value || indexJob.value?.status === 'running')
const indexMode = ref('full')
const indexModes = [{ value: 'incremental', label: '增量重建' }, { value: 'full', label: '全量重建' }]
const maxIndexAssets = 100
const indexAssetsPageSize = ref(5)
const showAssetIndex = ref(false)
const indexAssetPage = ref(1)
const indexAssetSearch = ref('')
const indexAssetIds = ref([])
const {
  data: indexAssetPageData, error: indexAssetsError, isLoading: isLoadingIndexAssets, load: loadIndexAssets
} = useQuery(() => readPage(http.AssetAPI.list, {
  lifecycle: 'published',
  keyword: indexAssetSearch.value || undefined,
  pageNum: indexAssetPage.value,
  pageSize: indexAssetsPageSize.value
}, { silentError: true }))
const indexAssetRows = computed(() => (indexAssetPageData.value?.records || []).map(marketAsset))
const indexAssetSelection = computed(() => ({
  selectedRowKeys: indexAssetIds.value,
  columnWidth: 44,
  fixed: true,
  preserveSelectedRowKeys: true,
  hideSelectAll: true,
  getCheckboxProps: ({ id }) => ({
    disabled: isRebuildingIndex.value || (indexAssetIds.value.length >= maxIndexAssets && !indexAssetIds.value.includes(id))
  }),
  onChange: (keys) => {
    if (keys.length > maxIndexAssets) {
      message.warning('单次最多可选择 ' + maxIndexAssets + ' 项资产')
      return
    }
    indexAssetIds.value = keys
  }
}))
const jobLabels = { never: '尚未运行', skipped: '已跳过' }
const metrics = computed(() => [
  { key: 'totalAssets', label: '资产', icon: AppstoreOutlined },
  { key: 'published', label: '已发布', icon: FileSearchOutlined, tone: 'green' },
  { key: 'totalGroups', label: '群组', icon: TeamOutlined, tone: 'violet' },
  { key: 'totalAccessKeys', label: '访问密钥', icon: SafetyCertificateOutlined, tone: 'orange' }
].map((item) => ({ ...item, value: overview.value?.[item.key] })))
const jobColumns = [
  { title: '任务', dataIndex: 'name', width: 154 }, { title: '周期', dataIndex: 'cron', width: 136 },
  { title: '运行状态', key: 'status', width: 110 }, { title: '最近开始', key: 'start', width: 170 },
  { title: '最近结束', key: 'finish', width: 170 }, { title: '耗时', key: 'elapsed', width: 90 },
  { title: '运行结果', dataIndex: 'message', ellipsis: true }
]
let timer

watch([serviceFilters, servicePage], () => {
  if (active.value === 'endpoints') loadServices()
})
watch(() => site.config, () => {
  if (!settingsDirty.value && !isSaving.value) restoreSettings()
}, { immediate: true })
watch([active, jobs, isSaving, isLoadingJobs], () => {
  window.clearTimeout(timer)
  if (active.value === 'jobs' && !isLoadingJobs.value && !jobsError.value && (isSaving.value || jobs.value.some(({ status }) => status === 'running'))) {
    timer = window.setTimeout(loadJobs, 2500)
  }
})
watch([showAssetIndex, indexAssetPage, indexAssetsPageSize, indexAssetSearch], ([open]) => {
  if (open) loadIndexAssets()
})
watch(active, refreshTab, { immediate: true })
onBeforeUnmount(() => window.clearTimeout(timer))
onBeforeRouteLeave(() => settingsDirty.value ? confirmDiscard() : true)

// 加载当前页签的数据。
function refreshTab() {
  if (active.value === 'settings') return loadSite()
  if (active.value === 'endpoints') return Promise.all([loadServices(), loadFlowReferences()])
  if (active.value === 'jobs') return Promise.all([loadJobs(), loadOverview()])
}

function showDate(value) {
  return formatDate(value).replace('T', ' ')
}

// 将服务搜索提交给后端。
function searchServices() {
  servicePage.value = 1
  appliedServiceSearch.value = endpointKeyword.value.trim()
}

/**
 * 切换扫描服务的启用状态筛选。
 * @param {string} state 启用状态
 */
function setServiceState(state) {
  servicePage.value = 1
  endpointState.value = state
}

// 清除扫描服务筛选。
function clearServiceFilters() {
  endpointKeyword.value = ''
  searchServices()
  setServiceState('')
}

/**
 * 保留服务筛选，便于从审核流程返回。
 * @param {string} endpoint 扫描服务 ID
 */
function flowLink(endpoint) {
  return {
    name: 'review-flows',
    query: {
      endpoint, serviceSearch: appliedServiceSearch.value || undefined, serviceState: endpointState.value || undefined,
      servicePage: servicePage.value === 1 ? undefined : servicePage.value
    }
  }
}

/** 保留至少一个可用入口。 */
function lastProvider(key) {
  return settings.value[key] && providers.filter((item) => settings.value[item.value]).length === 1
}

/** 停用前显示关联流程。 */
function toggleService(item) {
  const verb = item.enabled ? '停用' : '启用'
  const affected = item.flows?.length ? '关联流程为「' + item.flows.join('、') + '」。' : ''
  const impact = item.enabled ? '新提交的版本将跳过此服务。' : '新提交的版本会按流程节点配置调用此服务。'
  confirmAction(verb + '「' + item.name + '」？', affected + impact, async () => {
    const result = await run(() => http.ReviewAPI.saveEndpoint({ ...item, enabled: !item.enabled }), '服务已' + verb)
    if (result !== undefined) await loadServices()
  })
}

// 恢复服务端最后一次确认的配置。
function restoreSettings() {
  settings.value = { ...(site.config || {}) }
  baseline.value = { ...settings.value }
}

async function switchTab(next) {
  if (active.value === 'settings' && settingsDirty.value && !await confirmDiscard()) return
  restoreSettings()
  await router.replace({ query: { ...route.query, tab: next } })
}

// 先启用新登录方式，再关闭旧入口。逐项保存并保留失败的修改。
function saveSettings() {
  if (isSaving.value || !settingsDirty.value || !validSettings.value) return
  const isEnablingLogin = (key) => key.endsWith('_oauth_enabled') && settings.value[key] === true
  const updates = [...changedKeys.value].sort((first, second) => Number(isEnablingLogin(second)) - Number(isEnablingLogin(first)))
    .map((configKey) => ({ configKey, configValue: settings.value[configKey] }))
  confirmAction('应用站点设置？', '本次修改涉及' + changedLabels.value.join('、') + '。', async () => {
    if (isSaving.value) return
    let applied = 0
    const pending = new Map(updates.map(({ configKey, configValue }) => [configKey, configValue]))
    const completed = await run(async () => {
      for (const change of updates) {
        const persisted = await http.OperationsAPI.saveSiteConfig(change)
        pending.delete(change.configKey)
        site.setConfig(persisted)
        baseline.value = { ...persisted }
        settings.value = { ...persisted, ...Object.fromEntries(pending) }
        applied += 1
      }
      restoreSettings()
      return true
    }, '站点设置已保存')
    if (!completed && applied > 0) message.warning('已保存 ' + applied + ' 项，其余修改可重试。')
  })
}

function removeEndpoint(row) {
  confirmAction('删除扫描服务？', '「' + row.name + '」若仍被审核流程引用，页面会提示处理方式。', async () => {
    if (await run(() => http.ReviewAPI.removeEndpoint({ endpointIds: [row.id] }), '扫描服务已删除') !== undefined) await loadServices()
  })
}

function changeIndexAssetPage(page, pageSize) {
  indexAssetPage.value = pageSize === indexAssetsPageSize.value ? page : 1
  indexAssetsPageSize.value = pageSize
}

function searchIndexAssets(keyword = '') {
  const search = keyword.trim()
  if (indexAssetPage.value === 1 && indexAssetSearch.value === search) {
    loadIndexAssets()
    return
  }
  indexAssetSearch.value = search
  indexAssetPage.value = 1
}

function handleRebuildIndex() {
  if (indexBusy.value || isLoadingJobs.value) return
  if (indexMode.value === 'incremental') {
    indexAssetIds.value = []
    indexAssetSearch.value = ''
    indexAssetPage.value = 1
    showAssetIndex.value = true
    return
  }
  confirmAction('确认全量重建检索索引？', '将重新构建全部符合条件的资产索引。', () =>
    submitIndexRebuild({ mode: 'full' })
  )
}

async function handleRebuildSelectedAssets() {
  if (isLoadingIndexAssets.value || indexAssetsError.value) return
  const assetIds = [...indexAssetIds.value]
  if (!assetIds.length || assetIds.length > maxIndexAssets) return
  if (await submitIndexRebuild({ mode: 'incremental', assetIds })) showAssetIndex.value = false
}

// 重建接口同步返回结果，失败时保留所选资产，便于重试。
async function submitIndexRebuild(data) {
  if (indexBusy.value) return
  const result = await runIndexRebuild(() => http.AssetAPI.rebuildIndex(data))
  if (!result) return
  message.success('索引重建完成，已索引 ' + (result.indexed ?? 0) + ' 项，已清理 ' + (result.deleted ?? 0) + ' 项索引')
  loadJobs()
  return result
}
</script>

<style scoped lang="less">
.settings-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
.setting-block {
  padding: 18px 20px;
  border-radius: 13px;
  border: 1px solid #e2e9f4;
  overflow-wrap: anywhere;
  min-width: 0;
  h2 { font-size: 16px; margin: 0 0 6px; font-weight: 650; color: #1a3251; }
  h2 :deep(.anticon) { margin-right: 6px; color: @primary-color; }
  p { font-size: 13px; color: #66768d; margin: 3px 0 0; }
}
.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 0;
  & + & { border-top: 1px solid #edf1f7; }
  &:last-child { padding-bottom: 0; }
  :deep(.ant-input-number), :deep(.ant-switch) { flex: none; }
}
.retrieval .weight {
  padding-top: 14px;
  strong:first-child { color: #235bc8; }
}
.settings-save {
  background: #fff;
  padding: 14px 0 0;
  margin: 14px 0 0;
  border-top: 1px solid #e8edf5;
  .changed { color: #a95408; }
}
.address { margin: 16px 0; padding: 10px 12px; border-radius: 9px; background: #f5f8fd; color: #405373; font-size: 13px; b { color: #235ecd; } }
.service-footer { border-top: 1px solid #edf1f7; margin-top: 15px; padding-top: 14px; }
.index-job { background: linear-gradient(105deg,#eef4ff,#f5f9ff); padding: 20px; border-radius: 14px; }
@media (max-width: 1180px) {
  .setting-block { padding: 16px; }
}
</style>
