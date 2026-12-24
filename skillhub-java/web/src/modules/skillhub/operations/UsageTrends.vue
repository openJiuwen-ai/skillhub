<template>
  <MetricStrip :items="metrics" :loading="loading" />
  <div class="analytics">
    <article class="trend-panel">
      <a-flex align="center" justify="space-between" wrap="wrap" gap="small" class="m-b-md">
        <h2>访问趋势</h2>
        <a-radio-group v-model:value="mode" option-type="button" size="small">
          <a-radio-button value="chart"><LineChartOutlined /> 趋势</a-radio-button>
          <a-radio-button value="table"><TableOutlined /> 明细</a-radio-button>
        </a-radio-group>
      </a-flex>
      <a-skeleton v-if="loading" active :paragraph="{ rows: 7 }" />
      <a-empty v-else-if="!days.length" description="暂无每日数据" />
      <a-table v-else-if="mode === 'table'" size="small" :columns="columns" :data-source="days" row-key="id"
        :pagination="{ pageSize: 7, showSizeChanger: false }" />
      <template v-else>
        <a-flex align="center" wrap="wrap" :gap="16" class="reading" aria-live="polite">
          <strong>{{ focusDay.id }}</strong>
          <span v-for="series in lines" :key="series.key">
            <i :style="{ background: series.color }" />{{ series.label }} <b>{{ focusDay[series.key] }}</b>
          </span>
          <span>新增资产 <b>{{ focusDay.newAssets }}</b></span>
          <span>新增群组 <b>{{ focusDay.newGroups }}</b></span>
        </a-flex>
        <div class="plot" role="slider" tabindex="0" aria-label="按左右方向键查看单日访问数据"
          :aria-valuemin="1" :aria-valuemax="days.length" :aria-valuenow="cursor + 1"
          :aria-valuetext="focusDay.id + '，浏览 ' + focusDay.views + '，下载 ' + focusDay.downloads"
          @pointermove="handlePoint" @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)"
          @keydown.home.prevent="cursor = 0" @keydown.end.prevent="cursor = days.length - 1">
          <div v-for="level in 5" :key="level" class="gridline" :style="{ bottom: (level - 1) * 25 + '%' }">
            <span>{{ (level - 1) * step }}</span>
          </div>
          <svg viewBox="0 0 600 240" preserveAspectRatio="none" aria-hidden="true">
            <defs>
              <linearGradient id="usage-fill" x1="0" y1="0" x2="0" y2="1">
                <stop stop-color="#487aff" stop-opacity=".18" />
                <stop offset="1" stop-color="#487aff" stop-opacity="0" />
              </linearGradient>
            </defs>
            <polygon v-if="days.length > 1" :points="'0,240 ' + lines[0].points + ' 600,240'" fill="url(#usage-fill)" />
            <polyline v-for="series in lines" :key="series.key" :points="series.points" :stroke="series.color"
              stroke-width="2.5" stroke-linejoin="round" vector-effect="non-scaling-stroke" fill="none" />
          </svg>
          <div class="marker" :style="{ left: position(cursor) + '%' }">
            <i v-for="line in lines" :key="line.key" :style="{ bottom: focusDay[line.key] / (step * 4) * 100 + '%', background: line.color }" />
          </div>
          <span v-for="tick in ticks" :key="tick" class="tick" :style="{ left: position(tick) + '%' }">{{ days[tick].id.slice(5) }}</span>
        </div>
        <span class="text-prompt text-xs">{{ peakHint }}</span>
      </template>
    </article>

    <article class="trend-panel">
      <a-flex align="center" justify="space-between" gap="small" wrap="wrap" class="m-b-md">
        <h2>时段排行</h2>
        <FilterPills label="排行维度" :value="dimension" :options="dimensions" @change="$emit('change-dimension', $event)" />
      </a-flex>
      <p class="text-prompt text-xs m-b-md">{{ rankHint }}</p>
      <ContentState :loading="topLoading" :error="topError" :empty="!ranks.length" empty-text="所选时段暂无排行数据" @retry="$emit('retry-top')">
        <a-table :columns="rankColumns" :data-source="ranks" :row-key="(row) => row.rank" :pagination="false" size="small">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'name'">
              <strong>{{ record.displayName || record.name || record.groupName || '—' }}</strong>
              <p v-if="dimension === 'key' && record.groupName" class="text-xs text-prompt !m-0">{{ record.groupName }}</p>
            </template>
            <template v-else-if="column.key === 'lastUsedAt'">{{ formatDate(record.lastUsedAt).replace('T', ' ') }}</template>
          </template>
        </a-table>
      </ContentState>
    </article>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { formatDate } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import { AppstoreOutlined, DownloadOutlined, EyeOutlined, LineChartOutlined, StarOutlined, TableOutlined } from '@ant-design/icons-vue'
import MetricStrip from '../components/MetricStrip.vue'
import FilterPills from '../components/FilterPills.vue'

const props = defineProps({
  data: { type: Object, default: null },
  loading: Boolean,
  ranks: { type: Array, default: () => [] },
  dimension: { type: String, default: 'asset' },
  topLoading: Boolean,
  topError: { type: Object, default: null }
})
defineEmits(['change-dimension', 'retry-top'])
const days = computed(() => (props.data?.days || []).map((day) => ({ ...day, id: day.date })))
const metrics = computed(() => {
  const info = props.data?.overview || {}
  return [
    { key: 'assets', label: '资产总数', value: info.totalAssets, icon: AppstoreOutlined, note: '当前已发布 ' + (info.published ?? '—') + ' 项' },
    { key: 'views', label: '累计浏览量', value: info.totalViews, icon: EyeOutlined, tone: 'violet', note: '详情页访问次数' },
    { key: 'downloads', label: '累计下载量', value: info.totalDownloads, icon: DownloadOutlined, tone: 'green', note: '包含全部版本' },
    { key: 'rating', label: '平均评分', value: info.avgRating?.toFixed(1), icon: StarOutlined, tone: 'orange', note: (info.totalRatings || 0) + ' 条评分 · 满分 5 分' }
  ]
})
const route = useRoute()
const mode = ref(route.query.view === 'table' ? 'table' : 'chart')
const cursor = ref(0)
const focusDay = computed(() => days.value[cursor.value] || {})
const dimensions = [{ value: 'asset', label: '资产' }, { value: 'group', label: '群组' }, { value: 'key', label: '访问密钥' }]
const rankHint = computed(() => ({
  asset: '按资产下载量排序',
  group: '按群组授权资产的下载量排序',
  key: '按访问密钥的最近使用时间排序'
})[props.dimension])
const rankColumns = computed(() => [
  { title: '排名', dataIndex: 'rank', width: 54 },
  { title: dimensions.find((item) => item.value === props.dimension)?.label || '名称', key: 'name' },
  props.dimension === 'key'
    ? { title: '最近使用', key: 'lastUsedAt', width: 152 }
    : { title: '下载量', dataIndex: 'downloads', width: 76, align: 'right' }
])
const columns = [
  { title: '日期', dataIndex: 'id' }, { title: '浏览量', dataIndex: 'views' }, { title: '下载量', dataIndex: 'downloads' },
  { title: '新增资产', dataIndex: 'newAssets' }, { title: '新增群组', dataIndex: 'newGroups' }
]
const step = computed(() => Math.ceil(Math.max(1, ...days.value.map((day) => Math.max(day.views, day.downloads))) / 4))
const lines = computed(() => [
  { key: 'views', label: '浏览', color: '#3b6ff1' },
  { key: 'downloads', label: '下载', color: '#0b9d89' }
].map((line) => ({
  ...line, points: days.value.map((day, index) => position(index) * 6 + ',' + (240 - 60 * day[line.key] / step.value)).join(' ')
})))
const ticks = computed(() => {
  const count = Math.min(7, days.value.length)
  return Array.from({ length: count }, (_, i) => Math.round(i * (days.value.length - 1) / Math.max(1, count - 1)))
})
const peakHint = computed(() => {
  const peak = days.value.reduce((best, row) => row.views > best.views ? row : best, { views: 0 })
  return peak.views ? '浏览峰值在 ' + peak.id + '，共 ' + peak.views + ' 次' : '所选时段暂无浏览记录'
})
watch(days, (rows) => { cursor.value = Math.max(0, rows.length - 1) }, { immediate: true })

/** 单日数据点在图表中间。 */
function position(index) {
  return days.value.length === 1 ? 50 : index * 100 / (days.value.length - 1)
}

function handlePoint(event) {
  const rect = event.currentTarget.getBoundingClientRect()
  cursor.value = Math.round(Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width)) * (days.value.length - 1))
}

function move(delta) {
  cursor.value = Math.max(0, Math.min(days.value.length - 1, cursor.value + delta))
}
</script>

<style scoped lang="less">
.analytics { display: grid; grid-template-columns: minmax(0, 1.7fr) minmax(300px, 1fr); gap: 16px; align-items: start; }
.trend-panel {
  background: #fff;
  border: 1px solid #e2e8f3;
  border-radius: 16px;
  padding: 20px;
  min-width: 0;
  h2 { margin: 0; font-size: 17px; font-weight: 650; color: #162846; }
}
.reading {
  background: #f6f8fc;
  padding: 10px 12px;
  border-radius: 9px;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  i { display: inline-block; width: 9px; height: 9px; border-radius: 50%; margin-right: 6px; }
}
.plot {
  position: relative;
  height: 240px;
  margin: 32px 18px 44px 44px;
  cursor: crosshair;
  font-size: 12px;
  color: #62748d;
  svg { position: absolute; inset: 0; width: 100%; height: 100%; overflow: visible; }
  .gridline {
    position: absolute;
    width: 100%;
    border-top: 1px dashed #e0e7f3;
    span { position: absolute; right: calc(100% + 10px); transform: translateY(-50%); }
  }
  .marker {
    position: absolute;
    height: 100%;
    border-left: 1px dashed #9badcc;
    i { position: absolute; width: 10px; height: 10px; border-radius: 50%; border: 2px solid #fff; transform: translate(-55%,50%); box-shadow: 0 0 0 1px #d9e0ec; }
  }
  .tick { position: absolute; bottom: -26px; transform: translateX(-50%); white-space: nowrap; }
}
@media (max-width: 1100px) {
  .analytics { grid-template-columns: 1fr; }
}
</style>
