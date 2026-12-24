<template>
  <a-flex align="center" gap="small" wrap="wrap" class="m-b-md">
    <FilterPills label="审计状态" :value="filters.status" :options="statuses" @change="$emit('search', { status: $event })" />
    <span v-if="!loading" class="text-prompt">共 {{ data?.total ?? 0 }} 条</span>
  </a-flex>
  <a-card :body-style="{ padding: '18px 20px' }">
    <a-flex align="center" wrap="wrap" gap="small" class="m-b-md">
      <a-input-search v-model:value="keyword" allow-clear class="!w-[312px]" placeholder="搜索对象名称、ID、包名或操作人"
        aria-label="搜索审计事件"
        @search="$emit('search', { keyword })" />
      <a-select v-for="field in fields" :key="field.key" :value="filters[field.key] || undefined"
        class="!w-[140px]" :aria-label="field.label" :placeholder="field.label" :options="field.options" allow-clear
        @change="$emit('search', { [field.key]: $event })" />
      <a-button v-if="filtered" @click="reset">清除筛选</a-button>
    </a-flex>
    <a-flex v-if="filters.operatorId || filters.objectId" class="m-b-md" gap="small" wrap="wrap" align="center">
      <a-tag v-if="filters.operatorId" :key="'operator-' + filters.operatorId" closable color="blue"
        @close.prevent="$emit('search', { operatorId: '' })">操作人 ID · {{ filters.operatorId }}</a-tag>
      <a-tag v-if="filters.objectId" :key="'object-' + filters.objectId" closable color="blue"
        @close.prevent="$emit('search', { objectId: '' })">对象 ID · {{ filters.objectId }}</a-tag>
    </a-flex>
    <TableSkeleton v-if="loading" :columns="columns" :scroll="{ x: 930 }" />
    <a-table v-else row-key="auditId" :columns="columns" :data-source="data?.records || []" :pagination="false" :scroll="{ x: 930 }">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'target'">
          <a-button type="link" @click="openAudit(record.auditId)">{{ record.objectName || record.objectId || '查看事件' }}</a-button>
          <p class="text-xs text-prompt">{{ labelOf('objectType', record.objectType) }} · {{ labelOf('operationType', record.operationType) }}</p>
        </template>
        <template v-else-if="column.key === 'actor'">
          {{ record.operatorName || record.operatorId }}<p class="text-xs text-prompt">{{ labelOf('source', record.source) }}</p>
        </template>
        <StatusTag v-else-if="column.key === 'result'" :value="record.status" />
        <span v-else-if="column.key === 'duration'" :class="{ slow: record.durationMs >= 1000 }">{{ duration(record) }}</span>
        <template v-else-if="column.key === 'date'">{{ formatDate(record.createTime).replace('T', ' ') }}</template>
        <a-button v-else-if="column.key === 'more'" type="link" @click="openAudit(record.auditId)">详情</a-button>
      </template>
      <template #emptyText>
        <a-empty description="当前条件没有匹配的事件"><a-button v-if="filtered" @click="reset">清除筛选</a-button></a-empty>
      </template>
    </a-table>
    <a-pagination v-if="!loading && data?.total" class="flex justify-end m-t-md" :total="data.total" :current="data.pageNum" :page-size="data.pageSize"
      @change="(pageNum, pageSize) => $emit('update', { pageNum, pageSize })" />
  </a-card>

  <a-drawer :open="Boolean(auditId)" title="审计详情" :width="490" @close="auditId = ''">
    <ContentState :loading="isLoading" :error="error" @retry="load">
      <template v-if="detail">
        <a-flex align="center" gap="small" class="m-b-md">
          <StatusTag :value="detail.status" /><strong class="text-lg">{{ labelOf('operationType', detail.operationType) }}</strong>
        </a-flex>
        <a-descriptions :column="1" bordered size="small">
          <a-descriptions-item label="操作对象">{{ detail.objectName || detail.objectId }}</a-descriptions-item>
          <a-descriptions-item v-for="field in fields" :key="field.key" :label="field.label">{{ labelOf(field.key, detail[field.key]) }}</a-descriptions-item>
          <a-descriptions-item label="操作人">{{ detail.operatorName || detail.operatorId }}</a-descriptions-item>
          <a-descriptions-item label="耗时">{{ duration(detail) }}</a-descriptions-item>
          <a-descriptions-item label="时间">{{ formatDate(detail.createTime).replace('T', ' ') }}</a-descriptions-item>
          <a-descriptions-item label="审计 ID"><a-typography-text copyable>{{ detail.auditId }}</a-typography-text></a-descriptions-item>
          <a-descriptions-item v-if="detail.objectId" label="对象 ID">{{ detail.objectId }}</a-descriptions-item>
          <a-descriptions-item v-if="detail.objectPackage" label="资产包">{{ detail.objectPackage }}</a-descriptions-item>
          <a-descriptions-item v-if="detail.objectVersion" label="版本">{{ detail.objectVersion }}</a-descriptions-item>
        </a-descriptions>
        <a-flex class="m-t-md" gap="small" wrap="wrap">
          <a-button v-if="detail.operatorId" @click="handleRelated('operatorId')">同一操作人</a-button>
          <a-button v-if="detail.objectId" @click="handleRelated('objectId')">同一操作对象</a-button>
        </a-flex>
      </template>
    </ContentState>
    <template #footer>
      <a-flex v-if="selectedIndex >= 0" align="center" justify="space-between">
        <span class="text-prompt">本页第 {{ selectedIndex + 1 }} / {{ rows.length }} 条</span>
        <a-flex gap="small">
          <a-button :disabled="selectedIndex === 0 || isLoading" @click="openAudit(rows[selectedIndex - 1].auditId)">上一条</a-button>
          <a-button :disabled="selectedIndex === rows.length - 1 || isLoading" @click="openAudit(rows[selectedIndex + 1].auditId)">下一条</a-button>
        </a-flex>
      </a-flex>
    </template>
  </a-drawer>
</template>

<script setup>
import { computed, ref } from 'vue'
import http from '@/http/index.js'
import { formatDate, useQuery } from '../use-workspace.js'
import { optionLabel, toOptions } from '../constants.js'
import ContentState from '../components/ContentState.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import StatusTag from '../components/StatusTag.vue'
import FilterPills from '../components/FilterPills.vue'

const props = defineProps({ filters: { type: Object, required: true }, data: { type: Object, default: null }, loading: Boolean })
const keyword = defineModel('keyword', { type: String, required: true })
const emit = defineEmits(['search', 'update'])
const auditId = ref('')
const rows = computed(() => props.data?.records || [])
const selectedIndex = computed(() => rows.value.findIndex((item) => item.auditId === auditId.value))
const { data: detail, isLoading, error, load } = useQuery(() => http.OperationsAPI.auditDetail({ auditId: auditId.value }, { silentError: true }))
const fields = [
  { key: 'objectType', label: '对象类型', options: toOptions({ asset: '资产', group: '群组', user: '用户', config: '配置', scan: '扫描', review: '审核' }) },
  { key: 'operationType', label: '操作类型', options: toOptions({
    publish: '资产发布', review_approve: '审核通过', review_reject: '审核驳回',
    review_flow_save: '审核流程保存', review_flow_toggle: '审核流程启停', review_flow_delete: '审核流程删除',
    scan_endpoint_save: '扫描服务保存', scan_endpoint_delete: '扫描服务删除',
    version_offline: '版本下架', version_restore: '版本恢复', version_delete: '版本删除',
    draft_cleanup: '过期草稿清理', asset_offline: '资产下架', asset_restore: '资产恢复', asset_deprecate: '资产废弃', other: '其他操作'
  }) },
  { key: 'source', label: '请求来源', options: toOptions({ web: 'Web', cli: 'CLI', api: 'API', system: '系统' }) }
]
const statuses = [{ value: '', label: '全部结果' }, { value: 'success', label: '成功' }, { value: 'failed', label: '失败' }]
const filtered = computed(() => Boolean(props.filters.keyword || props.filters.operatorId || props.filters.operatorName ||
  props.filters.objectId || props.filters.status || fields.some((field) => props.filters[field.key]) || props.filters.from))
const columns = [
  { title: '对象与操作', key: 'target' }, { title: '操作人 / 来源', key: 'actor', width: 155 },
  { title: '结果', key: 'result', width: 96 }, { title: '耗时', key: 'duration', width: 115 },
  { title: '操作时间', key: 'date', width: 188 }, { title: '操作', key: 'more', width: 80, fixed: 'right' }
]

function labelOf(key, value) {
  return optionLabel(fields.find((item) => item.key === key).options, value)
}

function duration(row) {
  return row.durationMs == null ? '—' : row.durationMs + ' ms'
}

function openAudit(id) {
  auditId.value = id
  detail.value = null
  load()
}

/** 保留时间范围，按选中字段的完整值追溯事件。 */
function handleRelated(field) {
  const value = detail.value[field]
  keyword.value = ''
  auditId.value = ''
  emit('search', { keyword: '', objectId: '', operatorId: '', operatorName: '', status: '', objectType: '', operationType: '', source: '', [field]: value })
}

function reset() {
  keyword.value = ''
  emit('search', { keyword: '', operatorId: '', operatorName: '', objectId: '', status: '', objectType: '', operationType: '', source: '', from: '', to: '' })
}
</script>

<style scoped lang="less">
:deep(.ant-descriptions-item-content), :deep(.ant-tag) { overflow-wrap: anywhere; white-space: normal; }
.slow { color: #ac5208; font-weight: 600; font-variant-numeric: tabular-nums; }
</style>
