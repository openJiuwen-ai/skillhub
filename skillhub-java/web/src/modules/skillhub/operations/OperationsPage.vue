<template>
  <section>
    <PageHeader :title="route.meta.title" :description="isAudit ? '按操作人、对象或关键词定位审计事件。' : '查看全站概览和所选时段的趋势与排行。'">
      <template #actions>
        <a-button :loading="isLoading || (!isAudit && isLoadingTop)" @click="refresh"><ReloadOutlined /> 刷新</a-button>
        <a-button v-if="!isAudit" type="primary" :loading="isSaving" :disabled="!stats || isLoading" @click="exportCurrent">
          <DownloadOutlined /> 导出统计
        </a-button>
      </template>
    </PageHeader>
    <a-flex wrap="wrap" align="center" justify="space-between" gap="small" class="period m-b-md">
      <FilterPills :options="periods" label="统计时间" :value="period" @change="handlePeriod" />
      <a-flex align="center" gap="small" wrap="wrap">
        <span v-if="range" class="text-prompt text-xs">共 {{ dayCount }} 天</span>
        <a-range-picker :value="range" value-format="YYYY-MM-DD" :allow-clear="isAudit" @change="handleDates" />
      </a-flex>
    </a-flex>
    <ContentState :error="isAudit ? auditError : statsError" @retry="refresh">
      <AuditEvents v-if="isAudit" v-model:keyword="keyword" :data="audit" :filters="filters" :loading="isLoadingAudit" @search="search" @update="update" />
      <UsageTrends v-else :data="stats" :loading="isLoadingStats" :ranks="top?.top || []" :dimension="dimension"
        :top-loading="isLoadingTop" :top-error="topError" @change-dimension="dimension = $event" @retry-top="loadTop" />
    </ContentState>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { formatSkillHubTime } from '@/utils/skillhub-time.js'
import { downloadFile, readPage, useAction, useListState, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import PageHeader from '../components/PageHeader.vue'
import FilterPills from '../components/FilterPills.vue'
import AuditEvents from './AuditEvents.vue'
import UsageTrends from './UsageTrends.vue'

const { route, filters, keyword, update, search } = useListState({
  keyword: '', operatorId: '', operatorName: '', objectId: '', status: '', source: '', operationType: '', objectType: '', from: '', to: '', pageNum: 1, pageSize: 10
})
const isAudit = computed(() => route.name === 'audit')
const DAY = 86400000
const countdowns = [7, 30, 90]
const periods = computed(() => [
  ...(isAudit.value ? [{ value: 'all', label: '全部时间' }] : []),
  ...countdowns.map((days) => ({ value: String(days), label: '近 ' + days + ' 天' }))
])
const range = computed(() => {
  const { from, to } = filters.value
  return from && to ? [from, to] : isAudit.value ? null : recent(7)
})
const period = computed(() => !range.value ? 'all' : String(countdowns.find((value) => recent(value).join() === range.value.join()) || 'custom'))
const dayCount = computed(() => range.value ? (Date.parse(range.value[1]) - Date.parse(range.value[0])) / DAY + 1 : 0)
const statsParams = computed(() => period.value === 'custom'
  ? { range: 'custom', from: range.value[0], to: range.value[1] }
  : { range: period.value + 'd' })
const dimension = ref('asset')
const queryOptions = { silentError: true }
const { isSaving, run } = useAction()
const { data: audit, error: auditError, isLoading: isLoadingAudit, load: loadAudit } = useQuery(() =>
  readPage(http.OperationsAPI.auditList, filters.value, queryOptions)
)
const { data: stats, error: statsError, isLoading: isLoadingStats, load: loadStats } = useQuery(async () => {
  const params = statsParams.value
  const [overview, trend] = await Promise.all([
    http.OperationsAPI.statsOverview({}, queryOptions),
    http.OperationsAPI.statsTrend(params, queryOptions)
  ])
  return { overview, days: trend?.trend || [] }
})
const { data: top, error: topError, isLoading: isLoadingTop, load: loadTop } = useQuery(() =>
  http.OperationsAPI.statsTop({ ...statsParams.value, dimension: dimension.value, limit: 10 }, queryOptions)
)
const isLoading = computed(() => isAudit.value ? isLoadingAudit.value : isLoadingStats.value)

watch([isAudit, filters], ([showAudit]) => {
  if (showAudit) loadAudit()
}, { immediate: true })
watch([isAudit, statsParams], ([showAudit]) => {
  if (!showAudit) loadStats()
}, { immediate: true })
watch([isAudit, statsParams, dimension], ([showAudit]) => {
  if (!showAudit) loadTop()
}, { immediate: true })

// 刷新当前页面的数据与排行。
function refresh() {
  if (isAudit.value) return loadAudit()
  return Promise.all([loadStats(), loadTop()])
}

/** 起止日期按北京时间计算，包含今天。 */
function recent(days) {
  const now = Date.now()
  return [now - (days - 1) * DAY, now].map((time) => formatSkillHubTime(time).slice(0, 10))
}

function handlePeriod(value) {
  handleDates(value === 'all' ? [] : recent(Number(value)))
}

function handleDates(value) {
  const [from = '', to = ''] = value || []
  const maxDays = isAudit.value ? 90 : 366
  if (from && to && Date.parse(to) - Date.parse(from) >= maxDays * DAY) {
    message.warning('单次最多查询 ' + maxDays + ' 天，请缩小日期范围。')
    return
  }
  search({ from, to })
}

// 保存后端生成的 CSV 文件。
async function exportCurrent() {
  const response = await run(() => http.OperationsAPI.exportStats({ ...statsParams.value, limit: 10 }))
  if (!response) return
  if (!(response.data instanceof Blob) || !response.headers?.['content-type']?.includes('text/csv')) {
    message.error('统计导出未返回 CSV 文件，请稍后重试。')
    return
  }
  const header = response.headers['content-disposition'] || ''
  const name = header.match(/filename="?([^";]+)"?/i)?.[1] || 'skillhub-stats.csv'
  downloadFile({ blob: response.data, name })
}
</script>

<style scoped lang="less">
.period {
  padding: 12px 16px;
  background: #fff;
  border: 1px solid #e2e8f3;
  border-radius: 12px;
}
</style>
