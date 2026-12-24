<template>
  <a-dropdown :open="isOpen" placement="bottomRight" trigger="hover"
    :mouse-enter-delay="0.12" :mouse-leave-delay="0.25" @open-change="isOpen = $event && !isHoverSuppressed">
    <a-button ref="bellButton" type="text" class="notification-trigger"
      :aria-label="unread ? '通知，' + unread + ' 条未读' : '通知'" :aria-expanded="isOpen"
      :aria-controls="isOpen ? 'workspace-notification-panel' : undefined"
      @mouseenter="isHoverSuppressed = false" @click="handleOpenNotifications"
      @keydown.down.prevent="handleOpenWithKeyboard" @keydown.esc.stop="isOpen = false">
      <a-badge :count="unread" size="small"><BellOutlined class="text-lg" aria-hidden="true" /></a-badge>
    </a-button>

    <template #overlay>
      <section id="workspace-notification-panel" ref="panel" class="notification-panel"
        aria-labelledby="workspace-notification-heading" tabindex="-1" @keydown.esc.stop.prevent="handleCloseWithKeyboard">
        <header class="notification-panel-header">
          <a-flex align="center" justify="space-between" gap="small">
            <h2 id="workspace-notification-heading" class="m-0 text-base font-semibold">未读通知</h2>
            <a-button type="link" size="small" :loading="isMarkingAll" :disabled="!unread && !rows.length"
              @click.stop="handleMarkAllRead">全部已读</a-button>
          </a-flex>
          <FilterPills class="m-t-xs" label="通知类型" :options="filters" :value="notificationType"
            @change="notificationType = $event" />
        </header>

        <div ref="panelBody" class="notification-panel-body" :aria-busy="isLoading" @scroll.passive="handlePanelScroll">
          <a-skeleton v-if="isLoading && !rows.length" class="notification-panel-inset" active avatar :paragraph="{ rows: 2 }" />
          <div v-else-if="error && !rows.length" class="notification-panel-inset">
            <a-alert type="error" show-icon message="通知加载失败">
              <template #action><a-button size="small" @click="load">重试</a-button></template>
            </a-alert>
          </div>
          <a-empty v-else-if="!rows.length" :description="emptyText" />
          <template v-else>
            <ul class="notification-panel-list">
              <li v-for="item in rows" :key="item.notificationId">
                <NotificationMessage :type="item.type" :title="item.title" :content="item.content"
                  :time="item.time" :is-unread="item.isRead === 0" :show-type-tag="!notificationType" interactive @click="handleSelect(item)" />
              </li>
            </ul>
            <a-flex v-if="isLoading" justify="center" class="notification-panel-inset" role="status" aria-label="正在加载更多通知">
              <a-spin size="small" />
            </a-flex>
            <a-flex v-else-if="error" align="center" justify="center" gap="small" class="notification-panel-inset">
              <span class="text-prompt">加载更多通知失败</span>
              <a-button size="small" @click="load">重试</a-button>
            </a-flex>
          </template>
        </div>

        <footer class="notification-panel-footer">
          <router-link :to="{ name: 'notifications' }" class="notification-view-all" @click="isOpen = false">
            查看全部 <RightOutlined aria-hidden="true" />
          </router-link>
        </footer>
      </section>
    </template>
  </a-dropdown>

  <NotificationDetail :notification="selected" @close="selected = null" />
</template>

<script setup>
import { computed, inject, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { BellOutlined, RightOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { formatDate, useQuery } from '../use-workspace.js'
import FilterPills from '../components/FilterPills.vue'
import NotificationDetail from './NotificationDetail.vue'
import NotificationMessage from './NotificationMessage.vue'
import { notificationReadKey, NOTIFICATION_TYPES } from './notification-types.js'

defineProps({ unread: { type: Number, default: 0 } })
const emit = defineEmits(['refresh-unread'])
const router = useRouter()
const notificationRead = inject(notificationReadKey)
const isMarkingAll = ref(false)

const filters = [
  { value: '', label: '全部' },
  ...Object.entries(NOTIFICATION_TYPES).map(([value, { label }]) => ({ value, label }))
]
const isOpen = ref(false)
const isHoverSuppressed = ref(false)
const bellButton = ref(null)
const panel = ref(null)
const panelBody = ref(null)
const selected = ref(null)
const notificationType = ref('')
const pageNum = ref(1)
const records = ref([])
const { data, error, isLoading, load } = useQuery(() => http.OperationsAPI.notifications({
  unread: true, type: notificationType.value, pageNum: pageNum.value, pageSize: 5
}, { silentError: true, timeout: 10000 }))
const hasMore = computed(() => Boolean(data.value?.records?.length && data.value.pageNum < data.value.pages))
const rows = computed(() => records.value.map((item) => ({
  ...item,
  time: formatDate(item.createTime).replace('T', ' ')
})))
const emptyText = computed(() => notificationType.value
  ? '暂无未读' + NOTIFICATION_TYPES[notificationType.value].label + '通知'
  : '暂无未读通知')

watch([isOpen, notificationType, notificationRead.revision], ([open], [wasOpen]) => {
  if (!open) return
  if (!wasOpen) emit('refresh-unread')
  pageNum.value = 1
  records.value = []
  data.value = null
  if (panelBody.value) panelBody.value.scrollTop = 0
  load()
})

watch(data, (page) => {
  if (!page) return
  const merged = new Map(records.value.map((item) => [item.notificationId, item]))
  for (const item of page.records || []) merged.set(item.notificationId, item)
  records.value = [...merged.values()]
})

// 首屏内容不足以产生滚动条时，继续加载以填充列表。
watch([data, panelBody], handlePanelScroll, { flush: 'post' })

// 标记当前账户的全部未读通知，包含其他分类和未加载的分页。
async function handleMarkAllRead() {
  if (isMarkingAll.value) return
  isMarkingAll.value = true
  try {
    await notificationRead.markRead({ isAll: true })
  } finally {
    isMarkingAll.value = false
  }
}

// 接近列表底部时追加下一页。
function handlePanelScroll() {
  const body = panelBody.value
  if (!isOpen.value || !body || body.clientHeight === 0 || !hasMore.value || isLoading.value || error.value) return
  if (body.scrollHeight - body.scrollTop - body.clientHeight > 24) return
  pageNum.value = data.value.pageNum + 1
  load()
}

// 点击铃铛时忽略当前悬停尚未结束的展开延时。
function handleOpenNotifications() {
  isHoverSuppressed.value = true
  isOpen.value = false
  router.push({ name: 'notifications' })
}

// 键盘展开后将焦点移入下拉面板。
async function handleOpenWithKeyboard() {
  isOpen.value = true
  await nextTick()
  panel.value?.focus()
}

// 关闭下拉面板时将焦点还给铃铛。
function handleCloseWithKeyboard() {
  isOpen.value = false
  bellButton.value?.$el.focus()
}

/**
 * 在当前页面查看所选通知。
 * @param {object} item 通知内容
 */
function handleSelect(item) {
  isOpen.value = false
  selected.value = item
}
</script>

<style scoped lang="less">
.notification-trigger {
  flex: none;
  width: 34px;
  padding-inline: 0;
  color: #4a5872;
}

.notification-trigger[aria-expanded='true'] {
  background: #eaf1ff;
  color: @primary-color;
}

.notification-panel {
  width: 600px;
  max-width: calc(100vw - 24px);
  overflow: hidden;
  border: 1px solid #e7ebf3;
  border-radius: 12px;
  background: @bg-primary;
  box-shadow: 0 8px 28px rgba(23, 43, 73, 0.14);
  white-space: normal;
}

.notification-panel-header,
.notification-panel-footer,
.notification-panel-inset {
  padding: 8px 14px;
}

.notification-panel-header {
  border-bottom: 1px solid @border-color;
}

.notification-panel-body {
  display: flow-root;
  max-height: 320px;
  overflow-y: auto;
}

.notification-panel-list {
  margin: 0;
  padding: 0;
  list-style: none;

  :deep(.notification-message) {
    gap: 9px;
    padding: 9px 14px;
  }

  :deep(.message-symbol) {
    width: 28px;
    height: 28px;
    border-radius: 8px;
  }

  :deep(.message-subject) {
    gap: 3px 6px;
  }

  :deep(.message-text) {
    margin-top: 2px;
  }

  li + li {
    border-top: 1px solid @border-color;
  }
}

.notification-panel-footer {
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid @border-color;
}

.notification-view-all {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
}
</style>
