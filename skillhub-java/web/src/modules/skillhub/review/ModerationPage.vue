<template>
  <section>
    <PageHeader title="审核工作台" description="核对扫描结果和版本信息，再提交审核决定。">
      <template #actions>
        <a-button :loading="isLoading" @click="refresh"><ReloadOutlined /> 刷新</a-button>
        <a-button type="primary" :disabled="summary?.ready === 0 || isSaving" @click="startReview">开始人工审核 <ArrowRightOutlined /></a-button>
      </template>
    </PageHeader>
    <MetricStrip selectable :items="metrics" :active="filters.status" @select="search({ status: $event })" />
    <a-card :body-style="{ padding: '18px 20px' }">
      <a-flex align="center" justify="space-between" wrap="wrap" gap="small" class="m-b-md">
        <FilterPills :options="scopes" :value="isHistory ? 'history' : 'todo'" label="审核视图" @change="search({ status: $event })" />
        <a-flex align="center" wrap="wrap" gap="small">
          <a-select :value="filters.searchBy" :options="searchTargets" aria-label="搜索字段" class="!w-[108px]"
            @change="search({ searchBy: $event, keyword: keyword.trim() })" />
          <a-input-search v-model:value="keyword" allow-clear
            :placeholder="filters.searchBy === 'publisher' ? '搜索发布者' : '搜索资产名称'" class="!w-[188px]"
            @search="search({ keyword: keyword.trim() })" />
          <a-select :value="filters.type || undefined" :options="assetTypes" placeholder="资产类型" class="!w-[132px]" allow-clear @change="search({ type: $event })" />
          <a-button v-if="filtered" @click="reset">重置筛选</a-button>
        </a-flex>
      </a-flex>
      <a-flex class="m-b-md" align="center" wrap="wrap" justify="space-between" gap="small">
        <FilterPills :value="filters.status" :options="statuses" label="审核状态" @change="search({ status: $event })" />
        <span class="text-xs text-prompt">共 {{ data?.total || 0 }} 条 · {{ isHistory ? '按审结时间倒序' : '按审核队列顺序' }}</span>
      </a-flex>
      <ContentState :loading="isLoading" :error="error" :empty="!data?.records?.length"
        :empty-text="isHistory ? '没有匹配的审核记录' : '当前没有匹配的待审版本'" @retry="load">
        <template #empty><a-button v-if="filtered" @click="reset">重置筛选</a-button></template>
        <template #loading><TableSkeleton :columns="columns" :scroll="{ x: 900 }" /></template>
        <a-table row-key="id" :columns="columns" :data-source="rows" :pagination="false" :scroll="{ x: 900 }">
          <template #bodyCell="{ column, record }">
            <div v-if="column.key === 'asset'">
              <a-button type="link" @click="open(record.id)">{{ record.assetName }}</a-button>
              <p class="text-xs text-prompt">{{ record.assetType ? optionLabel(assetTypes, record.assetType) + ' · ' : '' }}{{ record.version }}</p>
            </div>
            <template v-else-if="column.key === 'reviewer'">
              <strong>{{ record.reviewerName || '—' }}</strong>
              <p v-if="record.flowName" class="text-xs text-prompt">{{ record.flowName }}</p>
            </template>
            <template v-else-if="column.key === 'result'">
              <a-tag v-if="record.builtInScanFailed" color="red">内置扫描失败</a-tag>
              <StatusTag v-else :value="record.status" />
              <p v-if="record.rejectReason" class="text-xs text-prompt">{{ record.rejectReason }}</p>
            </template>
            <span v-else-if="column.key === 'date'">{{ formatDate(isHistory ? record.decidedAt : record.createdAt) }}</span>
            <a-button v-else-if="column.key === 'action'" type="link" @click="open(record.id)">
              {{ isHistory ? '详情' : (record.builtInScanFailed || record.status === 'pending') ? '去审核' : '查看进度' }}
            </a-button>
          </template>
        </a-table>
      </ContentState>
      <a-pagination v-if="data?.total" :current="data.pageNum" :page-size="data.pageSize" :total="data.total" class="flex justify-end m-t-md"
        @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
    </a-card>

    <a-drawer :open="Boolean(filters.record)" title="审核详情" :width="640" @close="close">
      <ContentState :loading="isDetailLoading" :error="detailError" :empty="!detail" empty-text="暂无审核详情" @retry="loadDetail">
        <template v-if="detail">
          <a-descriptions :column="2" size="small" bordered class="m-b-md">
            <a-descriptions-item label="资产">{{ detail.asset?.displayName || detail.asset?.name || '—' }}</a-descriptions-item>
            <a-descriptions-item label="版本">{{ detail.version?.version || '—' }}</a-descriptions-item>
            <a-descriptions-item label="发布者">{{ detail.asset?.publisherName || '—' }}</a-descriptions-item>
            <a-descriptions-item label="状态">
              <a-tag v-if="builtInScanFailed && isActiveReview" color="red">内置扫描失败</a-tag>
              <StatusTag v-else :value="detailStatus" />
            </a-descriptions-item>
            <a-descriptions-item v-if="detail.review.reviewerName" label="审核人">{{ detail.review.reviewerName }}</a-descriptions-item>
            <a-descriptions-item v-if="detail.review.reviewedAt" label="处理时间">{{ formatDate(detail.review.reviewedAt) }}</a-descriptions-item>
          </a-descriptions>
          <div class="version-info">
            <strong>本次送审</strong>
            <p>{{ detail.asset?.description || '未填写资产说明' }}</p>
            <p>版本说明 · {{ detail.version?.changelog || '未填写' }}</p>
          </div>
          <a-alert v-if="detail.review.rejectReason" :message="detail.review.rejectReason" type="warning" show-icon class="m-b-md" />
          <a-flex align="center" justify="space-between" class="m-b-md">
            <strong>审核进度</strong><span class="text-prompt">{{ detail.review.flowName || '内置审核流程' }}</span>
          </a-flex>
          <a-timeline class="scan-path">
            <a-timeline-item v-for="node in timeline" :key="node.key"
              :color="node.status === 'done' ? 'green' : node.status === 'failed' ? 'red' : node.enabled === false ? 'gray' : 'blue'">
              <a-flex justify="space-between" align="center" wrap="wrap" gap="small">
                <strong>{{ node.name }}</strong>
                <a-flex align="center" gap="small">
                  <a-tag v-if="node.blockOnFail && node.status === 'failed'" color="volcano">阻塞</a-tag>
                  <StatusTag v-if="node.status" :value="node.status" />
                  <a-button v-if="node.scanId" size="small" type="link" @click="openScan(node.scanId)">扫描详情</a-button>
                  <a-button v-if="canRetryScan(node)" size="small"
                    :disabled="isSaving" @click="retry(node.scanId)">重试</a-button>
                </a-flex>
              </a-flex>
              <div v-if="node.message" class="text-prompt m-t-xs">{{ node.message }}</div>
            </a-timeline-item>
            <a-timeline-item :color="detailStatus === 'approved' ? 'green' : detailStatus === 'rejected' ? 'red' : 'blue'">
              <strong>人工确认</strong>
              <div class="text-prompt">{{ isActiveReview ? decisionHint || '等待人工决定' : (detail.review.reviewerName || '审核人') + ' · ' + formatDate(detail.review.reviewedAt) }}</div>
            </a-timeline-item>
          </a-timeline>
        </template>
      </ContentState>
      <template v-if="detail && !detailError && !isDetailLoading" #footer>
        <a-flex align="center" wrap="wrap" gap="small">
          <a-checkbox v-if="canReject && !isHistory" v-model:checked="autoNext" :disabled="isSaving">处理后打开下一条</a-checkbox>
          <a-button v-if="isActiveReview" type="primary" :disabled="!canApprove || isSaving" @click="approve">通过审核</a-button>
          <a-button v-if="isActiveReview" danger :disabled="!canReject || isSaving" @click="reason = ''; showReject = true">驳回</a-button>
          <a-button v-if="nextRecord" @click="openPending(nextRecord.id)">查看下一条待审</a-button>
          <a-button size="small" :disabled="isSaving" @click="close">
            <template #icon><ArrowLeftOutlined aria-hidden="true" /></template>
            返回列表
          </a-button>
        </a-flex>
      </template>
    </a-drawer>

    <a-modal :open="Boolean(scanId)" title="扫描详情" :width="580" :footer="null" @cancel="scanId = ''">
      <ContentState :loading="isScanLoading" :error="scanError" :empty="!scan" empty-text="暂无扫描结果" @retry="loadScan">
        <a-descriptions v-if="scan" :column="2" bordered size="small">
          <a-descriptions-item label="节点">{{ scan.endpointName || '内置检查' }}</a-descriptions-item>
          <a-descriptions-item label="状态"><StatusTag :value="scanStatus(scan.status)" /></a-descriptions-item>
          <a-descriptions-item v-if="scan.runId" label="运行 ID" :span="2">{{ scan.runId }}</a-descriptions-item>
          <a-descriptions-item v-if="scan.method" label="请求方法">{{ scan.method }}</a-descriptions-item>
          <a-descriptions-item v-if="scan.timeoutSec" label="超时">{{ scan.timeoutSec }} 秒</a-descriptions-item>
          <a-descriptions-item v-if="scan.url" label="扫描地址" :span="2"><code class="break-all">{{ scan.url }}</code></a-descriptions-item>
          <a-descriptions-item v-if="scan.startedAt" label="开始时间">{{ formatDate(scan.startedAt) }}</a-descriptions-item>
          <a-descriptions-item v-if="scan.finishedAt" label="结束时间">{{ formatDate(scan.finishedAt) }}</a-descriptions-item>
          <a-descriptions-item v-if="scan.verdict" label="扫描结论" :span="2">{{ scan.verdict }}</a-descriptions-item>
        </a-descriptions>
        <a-alert v-if="scan?.error" type="error" show-icon class="m-t-md" :message="scan.error" />
      </ContentState>
    </a-modal>

    <a-modal v-model:open="showReject" :title="'驳回 ' + (detail?.asset?.displayName || detail?.asset?.name || '')"
      :confirm-loading="isSaving" :mask-closable="false" ok-text="确认驳回"
      :ok-button-props="{ danger: true, disabled: !canReject || !reason.trim() }" @ok="decide('rejected')">
      <a-flex align="center" wrap="wrap" gap="small" class="m-b-md">
        <span class="text-prompt text-xs">补充常见原因</span>
        <a-button v-for="item in reasonOptions" :key="item.label" size="small" :disabled="reason.includes(item.text) || reason.length + item.text.length + 1 > 500"
          @click="reason = reason ? reason + '\n' + item.text : item.text">{{ item.label }}</a-button>
      </a-flex>
      <a-textarea v-model:value="reason" :rows="4" :maxlength="500" show-count placeholder="写明需要修改的原因" />
    </a-modal>
  </section>
</template>

<script setup>
import { computed, inject, ref, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { ArrowLeftOutlined, ArrowRightOutlined, CheckCircleOutlined, ClockCircleOutlined, InboxOutlined, ReloadOutlined, SyncOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { formatSkillHubTime } from '@/utils/skillhub-time.js'
import MetricStrip from '../components/MetricStrip.vue'
import FilterPills from '../components/FilterPills.vue'
import { assetTypes, optionLabel } from '../constants.js'
import { readPage, formatDate, useAction, useListState, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusTag from '../components/StatusTag.vue'
import { reviewQueueKey, reviewRow, reviewStatus, scanStatus } from './review-data.js'

const { filters, keyword, update, search } = useListState({ status: 'todo', searchBy: 'asset', keyword: '', type: '', pageNum: 1, pageSize: 10, record: '' })
const historyStates = ['history', 'approved', 'rejected', 'today']
const isHistory = computed(() => historyStates.includes(filters.value.status))
const refreshQueueCount = inject(reviewQueueKey, null)?.refresh
const searchTargets = [{ value: 'asset', label: '资产名称' }, { value: 'publisher', label: '发布者' }]
const baseQuery = computed(() => ({
  [filters.value.searchBy === 'publisher' ? 'publisherName' : 'assetName']: filters.value.keyword.trim() || undefined,
  assetType: filters.value.type || undefined
}))
const { data, error, isLoading, load } = useQuery(() => {
  const { status, pageNum, pageSize } = filters.value
  const params = { ...baseQuery.value, pageNum, pageSize }
  if (isHistory.value) {
    return readPage(http.ReviewAPI.history, {
      ...params, status: ['approved', 'rejected'].includes(status) ? status : undefined,
      ...(status === 'today' ? todayRange() : {})
    }, { silentError: true })
  }
  return readPage(http.ReviewAPI.list, {
    ...params, status: status === 'ready' ? 'pending' : status === 'scanning' ? 'scanning' : undefined
  }, { silentError: true })
})
const { data: summary, load: loadSummary } = useQuery(async () => {
  const params = { ...baseQuery.value, pageNum: 1, pageSize: 1 }
  const options = { silentError: true }
  const [ready, scanning, history, today] = await Promise.all([
    http.ReviewAPI.list({ ...params, status: 'pending' }, options),
    http.ReviewAPI.list({ ...params, status: 'scanning' }, options),
    http.ReviewAPI.history(params, options),
    http.ReviewAPI.history({ ...params, ...todayRange() }, options)
  ])
  return { todo: ready.total + scanning.total, ready: ready.total, scanning: scanning.total, history: history.total, today: today.total }
})
const rows = computed(() => (data.value?.records || []).map(reviewRow))
const { data: detail, error: detailError, isLoading: isDetailLoading, load: loadDetail } = useQuery(
  () => http.ReviewAPI.detail({ reviewRecordId: filters.value.record }, { silentError: true })
)
const scanId = ref('')
const { data: scan, error: scanError, isLoading: isScanLoading, load: loadScan } = useQuery(
  () => http.ReviewAPI.scanDetail({ scanId: scanId.value }, { silentError: true })
)
const { run, isSaving } = useAction()
const showReject = ref(false)
const reason = ref('')
const nextRecord = ref(null)
const autoNext = ref(false)
const reasonOptions = [
  { label: '缺少说明', text: '请补充使用说明和可复现的输入输出示例。' },
  { label: '版本不一致', text: '请核对包内版本号与提交版本，保持两者一致。' },
  { label: '扫描未通过', text: '请根据扫描结果修复异常，并重新提交检查。' }
]

const detailStatus = computed(() => reviewStatus(detail.value?.review?.status))
const isActiveReview = computed(() => ['scanning', 'pending'].includes(detailStatus.value))
const timeline = computed(() => {
  const scans = detail.value?.scans || []
  const flowNodes = detail.value?.flowNodes || []
  const nodesByEndpoint = new Map(flowNodes.map((node) => [node.endpointId, node]))
  const items = scans.map((item) => {
    const node = nodesByEndpoint.get(item.endpointId)
    return {
      key: item.scanId, scanId: item.scanId, endpointId: item.endpointId,
      name: item.endpointName || node?.endpointName || (item.endpointId ? '外部扫描' : '内置检查'),
      sortNo: item.endpointId ? node?.sortNo ?? Number.MAX_SAFE_INTEGER : 0,
      status: scanStatus(item.status), blockOnFail: node?.blockOnFail ?? true,
      message: item.error || item.verdict
    }
  })
  for (const node of flowNodes) {
    if (scans.some(({ endpointId }) => endpointId === node.endpointId)) continue
    items.push({
      key: node.flowStepId, name: node.endpointName || '外部扫描', sortNo: node.sortNo,
      enabled: node.enabled, message: node.enabled ? '' : '节点已停用'
    })
  }
  return items.sort((first, second) => first.sortNo - second.sortNo)
})
const hasBlockingFailure = computed(() => timeline.value.some((node) => node.blockOnFail && node.status === 'failed'))
const builtInScanFailed = computed(() => detail.value?.review?.builtInScanFailed === true)
const decisionHint = computed(() => {
  if (builtInScanFailed.value) return '内置扫描失败，请驳回并说明需要修改的内容。'
  if (hasBlockingFailure.value) return '外部扫描阻塞，请重试失败节点。'
  if (detailStatus.value === 'scanning' || timeline.value.some((node) => ['pending', 'running'].includes(node.status))) return '等待扫描完成后再审核'
  return ''
})
const canApprove = computed(() => detailStatus.value === 'pending' && !decisionHint.value)
const canReject = computed(() => detailStatus.value === 'pending' || (detailStatus.value === 'scanning' && builtInScanFailed.value))
const filtered = computed(() => Boolean(filters.value.type || filters.value.keyword || !['todo', 'history'].includes(filters.value.status)))
const metrics = computed(() => [
  { key: 'todo', label: '待审核', icon: InboxOutlined },
  { key: 'ready', label: '待人工审核', icon: CheckCircleOutlined, tone: 'green' },
  { key: 'scanning', label: '扫描中', icon: SyncOutlined },
  { key: 'today', label: '今日已审', icon: ClockCircleOutlined, tone: 'violet' }
].map((item) => ({ ...item, value: summary.value?.[item.key] })))
const scopes = computed(() => [
  { value: 'todo', label: '待审队列', count: summary.value?.todo },
  { value: 'history', label: '审核历史', count: summary.value?.history }
])
const statuses = computed(() => isHistory.value
  ? [{ value: 'history', label: '全部结果' }, { value: 'approved', label: '已通过' }, { value: 'rejected', label: '已驳回' }, { value: 'today', label: '今日已审' }]
  : [{ value: 'todo', label: '全部待审' }, { value: 'ready', label: '待人工审核' }, { value: 'scanning', label: '扫描中' }])
const columns = computed(() => [
  { title: '资产 / 版本', key: 'asset' }, { title: '发布者', dataIndex: 'publisherName', width: 125 },
  ...(isHistory.value ? [{ title: '审核人 / 流程', key: 'reviewer', width: 175 }] : []),
  { title: isHistory.value ? '审核结果' : '状态', key: 'result', width: 140 },
  { title: isHistory.value ? '处理时间' : '提交时间', key: 'date', width: 180 },
  { title: '操作', key: 'action', width: 100, fixed: 'right' }
])

watch([() => filters.value.keyword, () => filters.value.searchBy, () => filters.value.type], loadSummary, { immediate: true })
watch([() => filters.value.status, () => filters.value.keyword, () => filters.value.searchBy, () => filters.value.type, () => filters.value.pageNum, () => filters.value.pageSize], load, { immediate: true })
watch(() => filters.value.record, (id) => {
  nextRecord.value = null
  showReject.value = false
  scanId.value = ''
  detail.value = null
  if (id) loadDetail()
}, { immediate: true })
watch(scanId, (id) => {
  scan.value = null
  if (id) loadScan()
})

// 统计日期与后端业务时区一致。
function todayRange() {
  const date = formatSkillHubTime(Date.now()).slice(0, 10)
  return { reviewedStartTime: date + ' 00:00:00', reviewedEndTime: date + ' 23:59:59' }
}

function reset() {
  keyword.value = ''
  search({ keyword: '', searchBy: 'asset', type: '', status: isHistory.value ? 'history' : 'todo' })
}

// 刷新当前列表、审核统计与导航徽标。
function refresh() {
  return Promise.all([load(), loadSummary(), refreshQueueCount?.()])
}

// 查找当前筛选下第一条待人工审核的记录。
async function startReview() {
  const result = await run(() => http.ReviewAPI.list({ ...baseQuery.value, status: 'pending', pageNum: 1, pageSize: 1 }))
  if (!result) return
  const first = result.records?.[0]
  if (first) openPending(first.reviewRecordId)
  else message.info('当前没有等待人工审核的版本')
}

function open(id) {
  if (!isSaving.value) update({ record: id })
}

function openPending(id) {
  update({ record: id, status: 'ready', pageNum: 1 })
}

function close() {
  if (isSaving.value) return
  autoNext.value = false
  update({ record: '' })
}

function openScan(id) {
  scanId.value = id
}

/** 检查扫描节点是否允许发起重试。 */
function canRetryScan(node) {
  return Boolean(isActiveReview.value && node.scanId && node.endpointId && node.status === 'failed')
}

async function retry(id) {
  if (!timeline.value.some((node) => node.scanId === id && canRetryScan(node))) return
  const result = await run(() => http.ReviewAPI.retryScan({ reviewRecordId: detail.value.review.reviewRecordId, scanId: id }), '已提交扫描重试')
  if (result !== undefined) await Promise.all([loadDetail(), refresh()])
}

function approve() {
  Modal.confirm({
    title: '通过本次审核？',
    content: (detail.value.asset?.displayName || detail.value.asset?.name || '') + ' · ' + (detail.value.version?.version || ''),
    okText: '确认通过', cancelText: '取消', onOk: () => decide('approved')
  })
}

/**
 * 提交人工决定，并从更新后的待审队列查找下一条。
 * @param {string} decision 审核结果
 */
async function decide(decision) {
  const rejectReason = reason.value.trim()
  if (decision === 'approved' && !canApprove.value) return
  if (decision === 'rejected' && (!canReject.value || !rejectReason)) return
  const reviewRecordId = detail.value.review.reviewRecordId
  const params = { ...baseQuery.value, status: 'pending', pageNum: 1, pageSize: 1 }
  const result = await run(() => http.ReviewAPI.decide({
    reviewRecordId, decision, rejectReason: decision === 'rejected' ? rejectReason : undefined
  }), decision === 'approved' ? '审核已通过' : '审核已驳回')
  if (result === undefined) return
  showReject.value = false
  await Promise.all([loadDetail(), refresh()])
  if (isHistory.value || filters.value.record !== reviewRecordId) return

  try {
    const { records } = await http.ReviewAPI.list(params, { silentError: true })
    const next = records?.[0]
    if (!next) {
      if (autoNext.value) message.info('当前筛选下没有更多待审核版本')
      return
    }
    if (filters.value.record !== reviewRecordId) return
    if (autoNext.value) await openPending(next.reviewRecordId)
    else nextRecord.value = { id: next.reviewRecordId }
  } catch {
    message.info('已提交审核结果，请刷新列表查看剩余队列')
  }
}
</script>

<style scoped lang="less">
.version-info {
  padding: 14px 16px;
  margin-bottom: 18px;
  border-radius: 12px;
  background: #f5f8fd;
  overflow-wrap: anywhere;
  p { margin: 5px 0 0; white-space: pre-line; color: #465b78; }
  summary { cursor: pointer; color: #245ccc; margin-top: 8px; }
  ul { margin: 8px 0 0; padding-left: 20px; max-height: 160px; overflow-y: auto; }
}
.scan-path { margin: 24px 4px 0; overflow-wrap: anywhere; }
</style>
