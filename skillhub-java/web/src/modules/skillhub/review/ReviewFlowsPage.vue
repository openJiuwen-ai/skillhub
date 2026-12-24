<template>
  <section>
    <PageHeader title="审核流程配置" description="配置外部扫描服务的执行顺序和失败处理策略。"
      :show-back="Boolean(focusId && canManageScanServices)" :back-to="servicesLink" back-label="返回扫描服务">
      <template #actions>
        <a-button v-if="canManageScanServices && !focusId" @click="router.push(servicesLink)"><ApiOutlined /> 扫描服务</a-button>
        <a-button v-if="endpointOptions.some(option => !option.disabled)" type="primary" @click="edit()"><PlusOutlined /> 新建流程</a-button>
      </template>
    </PageHeader>
    <a-flex v-if="focusId" class="reference m-b-md" align="center" justify="space-between" wrap="wrap" gap="small">
      <span>正在查看引用「{{ endpointName(focusId) }}」的流程</span>
      <a-button size="small" @click="resetScope">查看全部流程</a-button>
    </a-flex>
    <a-flex wrap="wrap" align="center" justify="space-between" class="m-b-md" gap="small">
      <FilterPills label="流程状态" :value="filters.scope" :options="scopes" @change="search({ scope: $event })" />
      <a-input-search v-model:value="keyword" placeholder="搜索流程名称" class="!w-[250px]" allow-clear
        @search="search({ keyword: keyword.trim() })" />
    </a-flex>
    <ContentState :loading="isLoading || isLoadingEndpoints" :error="error || endpointsError" @retry="reload">
      <a-empty v-if="!visibleFlows.length" description="暂无匹配的流程">
        <a-button v-if="filters.keyword || filters.scope !== 'all' || focusId" @click="resetScope">清除筛选</a-button>
        <a-button v-else @click="edit()">创建首个流程</a-button>
      </a-empty>
      <article v-for="flow in visibleFlows" :key="flow.id" class="flow-card">
        <a-flex align="center" justify="space-between" wrap="wrap" gap="small">
          <a-flex align="center" wrap="wrap" gap="small" class="min-w-0">
            <span class="flow-icon"><BranchesOutlined /></span>
            <h2>{{ flow.name }}</h2>
            <StatusTag :value="flow.enabled ? 'active' : 'disabled'" />
          </a-flex>
          <a-flex gap="small" align="center">
            <a-button @click="edit(flow)"><EditOutlined /> 编辑流程</a-button>
            <a-button :disabled="isSaving" @click="toggleFlow(flow)">{{ flow.enabled ? '停用' : '启用' }}</a-button>
            <a-button danger type="text" :disabled="isSaving" @click="remove(flow)">删除</a-button>
          </a-flex>
        </a-flex>
        <div class="path">
          <template v-for="(node, index) in flow.nodes" :key="node.endpointId">
            <ArrowRightOutlined v-if="index > 0" class="text-prompt" />
            <span class="node" :class="{ skipped: !nodeActive(node), highlighted: node.endpointId === focusId }">
              {{ node.endpointName || endpointName(node.endpointId) }}
              <small>{{ !nodeActive(node) ? '跳过' : node.blockOnFail ? '失败阻塞' : '失败继续' }}</small>
            </span>
          </template>
          <ArrowRightOutlined v-if="flow.nodes.length" class="text-prompt" />
          <span class="fixed-step"><UserOutlined /> 人工确认</span>
        </div>
        <a-flex align="center" gap="small" class="text-prompt text-xs" wrap="wrap">
          <span>外部节点 {{ flow.nodes.filter(nodeActive).length }} / {{ flow.nodes.length }} {{ canManageScanServices ? '可执行' : '已启用' }}</span>
          <span v-if="canManageScanServices && flow.nodes.some(node => node.enabled && !nodeActive(node))" class="warning">有服务已停用，对应节点将跳过</span>
        </a-flex>
      </article>
      <a-pagination v-if="totalFlows" :current="currentPage" :total="totalFlows"
        :page-size="data?.pageSize || filters.pageSize" :page-size-options="['8', '16', '24']" show-size-changer
        :show-total="(total) => '共 ' + total + ' 条'" class="flex justify-end m-t-md"
        @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
    </ContentState>

    <a-drawer :open="Boolean(editing)" :title="editing?.id ? '编辑审核流程' : '新建审核流程'" :width="680" :mask-closable="false" @close="cancel">
      <a-form v-if="editing" layout="vertical" :disabled="isSaving">
        <a-flex gap="large">
          <a-form-item label="流程名称" required class="flex-1 min-w-0">
            <a-input v-model:value="editing.name" :maxlength="128" placeholder="例如，发布前安全检查" />
          </a-form-item>
        </a-flex>

        <a-flex align="center" justify="space-between" class="sequence-heading">
          <span class="font-md font-bold">执行顺序</span>
          <span v-if="editing.nodes.length" class="text-prompt font-xs">
            外部节点 {{ editing.nodes.filter(nodeActive).length }} / {{ editing.nodes.length }} {{ canManageScanServices ? '可执行' : '已启用' }}
          </span>
        </a-flex>
        <p class="text-prompt m-t-xs m-b-md">
          <template v-if="editing.nodes.length">扫描节点从上到下依次执行，拖动 <HolderOutlined /> 或点击上下箭头调整顺序。</template>
          <template v-else>添加至少一个外部扫描节点后即可保存流程。</template>
        </p>

        <div class="sequence">
          <ol class="scan-list" aria-label="外部扫描顺序" @dragleave="handleDragLeave">
            <li
              v-for="(node, index) in editing.nodes"
              :key="node.endpointId"
              class="scan-step"
              :class="{
                'is-skipped': !nodeActive(node),
                'is-dragging': dragSource === index,
                'drop-before': dragTarget === index && index < dragSource,
                'drop-after': dragTarget === index && index > dragSource
              }"
              @dragover="handleDragOver($event, index)"
              @drop="handleDrop($event, index)"
            >
              <span class="step-marker">{{ index + 1 }}</span>
              <div class="scan-card">
                <a-flex align="center" gap="small">
                  <span
                    class="drag-handle"
                    :draggable="editing.nodes.length > 1 && !isSaving"
                    :title="editing.nodes.length > 1 ? '拖动调整顺序' : '添加更多扫描节点后可拖动排序'"
                    @dragstart="handleDragStart($event, index)"
                    @dragend="resetDrag"
                  ><HolderOutlined /></span>
                  <a-select
                    v-model:value="node.endpointId"
                    :options="availableOptions(node)"
                    class="flex-1 min-w-0"
                    :aria-label="'节点 ' + (index + 1) + ' 的扫描服务'"
                    placeholder="选择扫描服务"
                  />
                  <a-flex align="center" gap="small" class="m-l-sm">
                    <span class="font-xs text-prompt">{{ node.enabled ? '已启用' : '已停用' }}</span>
                    <a-switch v-model:checked="node.enabled" size="small" :aria-label="'启用' + endpointName(node.endpointId)" />
                  </a-flex>
                  <a-divider type="vertical" />
                  <a-flex align="center" :gap="4">
                    <a-button type="text" size="small" title="上移" :aria-label="'上移' + endpointName(node.endpointId)"
                      :disabled="index === 0 || isSaving" @click="moveNode(index, index - 1)">
                      <template #icon><ArrowUpOutlined /></template>
                    </a-button>
                    <a-button type="text" size="small" title="下移" :aria-label="'下移' + endpointName(node.endpointId)"
                      :disabled="index === editing.nodes.length - 1 || isSaving" @click="moveNode(index, index + 1)">
                      <template #icon><ArrowDownOutlined /></template>
                    </a-button>
                    <a-button type="text" size="small" danger title="移除节点" :aria-label="'移除' + endpointName(node.endpointId)"
                      @click="editing.nodes.splice(index, 1)">
                      <template #icon><DeleteOutlined /></template>
                    </a-button>
                  </a-flex>
                </a-flex>
                <a-flex class="node-policy" align="center" gap="small" wrap="wrap">
                  <a-checkbox v-model:checked="node.blockOnFail" :disabled="!node.enabled || isSaving">失败时阻塞</a-checkbox>
                  <span v-if="!node.enabled" class="text-prompt font-xs">节点已停用，执行时将跳过</span>
                  <span v-else-if="canManageScanServices && !nodeActive(node)" class="warning font-xs">扫描服务已停用，执行时将跳过</span>
                  <span v-else class="text-prompt font-xs">{{ node.blockOnFail ? '重试成功后才能继续' : '记录失败原因并继续执行' }}</span>
                </a-flex>
              </div>
            </li>
          </ol>

          <div class="add-step">
            <a-button v-if="nextEndpoint" block type="dashed" @click="addNode"><PlusOutlined /> 添加扫描节点</a-button>
            <a-flex v-else align="center" gap="small" class="text-prompt">
              暂无可添加的扫描服务
              <router-link :to="servicesLink">前往配置</router-link>
            </a-flex>
          </div>
          <div class="sequence-end flex items-center gap-sm">
            <span class="step-marker"><UserOutlined /></span>
            <span class="font-bold">人工确认</span>
            <span class="text-prompt font-xs"><LockOutlined /> 固定</span>
          </div>
        </div>
      </a-form>
      <template #footer><a-space><a-button type="primary" :loading="isSaving" :disabled="!editing?.name?.trim() || !editing?.nodes?.length" @click="save">保存流程</a-button><a-button @click="cancel">取消</a-button></a-space></template>
    </a-drawer>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import {
  ApiOutlined, ArrowDownOutlined, ArrowRightOutlined, ArrowUpOutlined, BranchesOutlined,
  DeleteOutlined, EditOutlined, HolderOutlined, LockOutlined, PlusOutlined,
  UserOutlined
} from '@ant-design/icons-vue'
import FilterPills from '../components/FilterPills.vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { scanEndpoint, scanServicesLocation } from './review-data.js'
import { confirmAction, confirmDiscard, readPage, readSequence, useAction, useListState, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusTag from '../components/StatusTag.vue'

const router = useRouter()
const auth = useAuthStore()
const canManageScanServices = computed(() => auth.user?.permissions?.includes('system.config'))
const { route, filters, keyword, update, search } = useListState({ scope: 'all', keyword: '', pageNum: 1, pageSize: 8 })
const focusId = computed(() => typeof route.query.endpoint === 'string' ? route.query.endpoint : '')
const servicesLink = computed(() => scanServicesLocation(route.query))
const options = { silentError: true }
const flowRequest = computed(() => {
  if (focusId.value) return { endpointId: focusId.value }
  const { pageNum, pageSize, keyword, scope } = filters.value
  return { pageNum, pageSize, flowName: keyword.trim() || undefined, enabled: scope === 'all' ? undefined : scope === 'enabled' }
})
const { data, isLoading, error, load } = useQuery(async () => {
  const { endpointId, ...params } = flowRequest.value
  if (endpointId) {
    // 流程接口只支持按名称和状态筛选，引用视图需按节点匹配。
    const rows = await readSequence(http.ReviewAPI.flows, {}, options)
    return { records: rows.filter((flow) => flow.nodes?.some((node) => node.endpointId === endpointId)).map(mapFlow) }
  }
  const result = await readPage(http.ReviewAPI.flows, params, options)
  return { ...result, records: (result?.records || []).map(mapFlow) }
})
const { data: endpoints, isLoading: isLoadingEndpoints, error: endpointsError, load: loadEndpoints } = useQuery(async () => {
  if (canManageScanServices.value) return (await readSequence(http.ReviewAPI.scanServices, {}, options)).map(scanEndpoint)
  const catalog = new Map()
  const flows = await readSequence(http.ReviewAPI.flows, {}, options)
  for (const { nodes } of flows) {
    for (const { endpointId, endpointName } of nodes || []) {
      if (endpointId && endpointName) catalog.set(endpointId, { id: endpointId, name: endpointName })
    }
  }
  return [...catalog.values()]
})
const { isSaving, run } = useAction()
const editing = ref(null)
const dragSource = ref(-1)
const dragTarget = ref(-1)
const endpointOptions = computed(() => (endpoints.value || []).map(({ id, name, enabled }) => ({
  value: id, label: name + (enabled === false ? '（停用）' : ''), disabled: enabled === false
})))
const referencedFlows = computed(() => {
  if (!focusId.value) return []
  const { scope, keyword } = filters.value
  const term = keyword.trim().toLowerCase()
  return (data.value?.records || []).filter((flow) =>
    (scope === 'all' || flow.enabled === (scope === 'enabled')) && flow.name.toLowerCase().includes(term))
})
const totalFlows = computed(() => focusId.value ? referencedFlows.value.length : data.value?.total || 0)
const currentPage = computed(() => focusId.value
  ? Math.min(filters.value.pageNum, Math.max(1, Math.ceil(totalFlows.value / filters.value.pageSize)))
  : data.value?.pageNum || filters.value.pageNum)
const visibleFlows = computed(() => {
  if (!focusId.value) return data.value?.records || []
  const size = filters.value.pageSize
  return referencedFlows.value.slice((currentPage.value - 1) * size, currentPage.value * size)
})
const scopes = computed(() => [
  { value: 'all', label: '全部流程' },
  { value: 'enabled', label: '已启用' },
  { value: 'disabled', label: '已停用' }
].map((item) => ({ ...item, count: item.value === filters.value.scope && data.value && !isLoading.value ? totalFlows.value : undefined })))
const nextEndpoint = computed(() => endpoints.value?.find((endpoint) => endpoint.enabled !== false &&
  !editing.value?.nodes.some((node) => node.endpointId === endpoint.id)))
let original = '{}'

watch(flowRequest, load, { immediate: true })

/**
 * 转换审核流程数据，按后端的节点顺序展示。
 * @param {object} flow 审核流程
 */
function mapFlow({ flowId, flowName, nodes, ...flow }) {
  return {
    ...flow, id: flowId, name: flowName,
    nodes: [...(nodes || [])].sort((first, second) => first.sortNo - second.sortNo)
  }
}

// 重新获取流程和扫描服务。
function reload() {
  return Promise.all([load(), loadEndpoints()])
}

// 清除来源服务、状态和关键字，恢复全部流程。
function resetScope() {
  keyword.value = ''
  if (focusId.value) router.replace({ name: 'review-flows' })
  else search({ scope: 'all', keyword: '' })
}

/** 不允许重复选择同一服务，旧节点仍可看到已停用的服务。 */
function availableOptions(node) {
  return endpointOptions.value.map((option) => ({
    ...option,
    disabled: option.disabled ||
      editing.value.nodes.some((item) => item !== node && item.endpointId === option.value)
  }))
}

function nodeActive(node) {
  return node.enabled && (!canManageScanServices.value || endpoints.value?.some((endpoint) => endpoint.id === node.endpointId && endpoint.enabled))
}

// 优先选取第一个可用且未添加的服务。
function addNode() {
  if (nextEndpoint.value) editing.value.nodes.push({ endpointId: nextEndpoint.value.id, enabled: true, blockOnFail: true })
}

/** 变更只影响后续送审，既有记录继续使用提交时的节点。 */
function toggleFlow(flow) {
  const action = flow.enabled ? '停用' : '启用'
  const effect = flow.enabled ? '此操作会停用流程中的所有节点。' : '此操作会启用流程中的所有节点。'
  confirmAction(action + '「' + flow.name + '」？', effect + '已有审核记录保持不变。', async () => {
    const result = await run(() => http.ReviewAPI.toggleFlow({ flowId: flow.id, enabled: !flow.enabled }), '流程已' + action)
    if (result !== undefined) await load()
  })
}

function endpointName(id) {
  return endpointOptions.value.find(({ value }) => value === id)?.label || '未配置服务'
}
function edit(row) {
  resetDrag()
  editing.value = row ? { ...row, nodes: row.nodes.map((node) => ({ ...node })) } : { name: '', nodes: [] }
  original = JSON.stringify(editing.value)
}

// 清除拖动反馈，取消拖动时保留原有顺序。
function resetDrag() {
  dragSource.value = -1
  dragTarget.value = -1
}

/** 仅通过手柄开始拖动，避免选择服务或操作开关时误排序。 */
function handleDragStart(event, index) {
  const card = event.currentTarget.closest('.scan-card')
  const bounds = card.getBoundingClientRect()
  event.dataTransfer.effectAllowed = 'move'
  event.dataTransfer.setData('application/x-skillhub-node', String(index))
  event.dataTransfer.setDragImage(card, event.clientX - bounds.left, event.clientY - bounds.top)
  dragSource.value = index
}

/** 向上拖动时插入目标节点之前，向下拖动时插入其后。 */
function handleDragOver(event, index) {
  if (dragSource.value < 0) return
  event.preventDefault()
  event.dataTransfer.dropEffect = 'move'
  dragTarget.value = index
}

/** 离开可排序区域时隐藏插入线。 */
function handleDragLeave(event) {
  if (!event.currentTarget.contains(event.relatedTarget)) dragTarget.value = -1
}

/** 松手后才修改草稿，固定的首尾步骤不参与排序。 */
function handleDrop(event, index) {
  if (dragSource.value < 0) return
  event.preventDefault()
  moveNode(dragSource.value, index)
  resetDrag()
}

/** 拖拽和上下移动共用同一顺序，保存时按数组位置写入 sortNo。 */
function moveNode(from, to) {
  const nodes = editing.value?.nodes
  if (!nodes || isSaving.value || from === to || from < 0 || to < 0 || from >= nodes.length || to >= nodes.length) return
  const [node] = nodes.splice(from, 1)
  nodes.splice(to, 0, node)
}

function canDiscard() {
  return !editing.value || JSON.stringify(editing.value) === original ? true : confirmDiscard()
}
async function cancel() {
  if (!isSaving.value && await canDiscard()) editing.value = null
}
async function save() {
  if (await run(() => http.ReviewAPI.saveFlow({ ...editing.value }), '审核流程已保存') !== undefined) {
    editing.value = null
    await load()
  }
}
function remove(row) {
  confirmAction('删除审核流程？', '流程「' + row.name + '」将被移除。', async () => {
    if (await run(() => http.ReviewAPI.removeFlow({ flowIds: [row.id] }), '审核流程已删除') !== undefined) await load()
  })
}

watch(canManageScanServices, loadEndpoints, { immediate: true })
onBeforeRouteLeave(canDiscard)
</script>

<style scoped lang="less">
.reference {
  padding: 12px 16px;
  border-radius: 10px;
  background: #eaf1ff;
  color: #204f9d;
  overflow-wrap: anywhere;
}
.flow-card {
  padding: 20px 22px;
  border: 1px solid #e1e8f3;
  border-radius: 15px;
  background: #fff;
  margin-bottom: 16px;
  h2 { font-weight: 650; font-size: 17px; margin: 0; color: #182a48; overflow-wrap: anywhere; }
}
.flow-icon {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  color: #3563dc;
  font-size: 18px;
  background: #ebf1ff;
}
.path {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  background-color: #f7f9fd;
  background-image: radial-gradient(#dfe6f3 .85px, transparent .85px);
  background-size: 12px 12px;
  border-radius: 12px;
  margin: 16px 0 12px;
  padding: 20px;
  .node, .fixed-step {
    display: inline-flex;
    align-items: center;
    gap: 10px;
    border-radius: 10px;
    padding: 10px 14px;
    color: #253f77;
    background: #fff;
    border: 1px solid #d8e2f5;
    overflow-wrap: anywhere;
  }
  .fixed-step { background: #e3f6ee; color: #14735b; border-color: #cce9df; }
  small { font-size: 12px; color: #657590; white-space: nowrap; }
  .node.highlighted { border-color: @primary-color; box-shadow: 0 0 0 3px #e0ebff; }
  .skipped { border-style: dashed; color: #78869b; }
}
.warning { color: #a6530a; }

.sequence-heading {
  border-top: 1px solid #e6ebf4;
  padding-top: 18px;
}
.sequence {
  position: relative;
  &::before {
    content: '';
    position: absolute;
    inset: 36px auto 16px 15px;
    width: 2px;
    background: #d8e3f7;
  }
}
.sequence-end, .scan-step {
  position: relative;
  padding-left: 44px;
}
.sequence-end {
  min-height: 32px;
  .step-marker { background: #e3f6ee; color: #14735b; font-size: 16px; }
}
.step-marker {
  position: absolute;
  left: 0;
  top: 0;
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  border-radius: 50%;
  box-shadow: 0 0 0 4px #fff;
  background: @primary-color;
  color: #fff;
  font-weight: 600;
}
.scan-list {
  margin: 6px 0 0;
  padding: 0;
  list-style: none;
}
.scan-step {
  padding-block: 8px;
  .step-marker { top: 21px; }
  &.is-skipped {
    .step-marker { background: #e9eef6; color: #63738d; }
    .scan-card { border-style: dashed; background: #f8fafc; }
  }
  &.is-dragging .scan-card { opacity: .45; border-color: @primary-color; }
  &.drop-before::after, &.drop-after::after {
    content: '';
    position: absolute;
    left: 44px;
    right: 0;
    height: 3px;
    border-radius: 3px;
    background: @primary-color;
    pointer-events: none;
  }
  &.drop-before::after { top: -1px; }
  &.drop-after::after { bottom: -1px; }
}
.scan-card {
  border: 1px solid #dce5f3;
  border-radius: 12px;
  background: #fff;
  padding: 12px 14px 12px 10px;
  &:hover, &:focus-within { border-color: #adc4f9; }
}
.drag-handle {
  display: grid;
  place-items: center;
  width: 22px;
  height: 32px;
  color: #b9c4d6;
  font-size: 18px;
  user-select: none;
  &[draggable='true'] {
    color: #677a99;
    cursor: grab;
    &:hover { color: @primary-color; }
    &:active { cursor: grabbing; }
  }
}
.node-policy { margin: 9px 0 0 30px; }
.add-step { margin: 8px 0 16px 44px; }
</style>
