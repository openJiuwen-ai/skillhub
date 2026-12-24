<template>
  <a-modal :open="Boolean(notification)" :width="560" centered wrap-class-name="notification-detail-dialog"
    @cancel="$emit('close')">
    <template #title>
      <NotificationMessage v-if="notification" :type="notification.type" :title="notification.title"
        :is-unread="isUnread" class="notification-detail-title" />
    </template>
    <p v-if="notification" class="notification-detail-content m-0">{{ notification.content }}</p>
    <template #footer>
      <div v-if="notification?.time" class="notification-detail-footer">
        <ClockCircleOutlined aria-hidden="true" />
        <time :datetime="notification.time.replace(' ', 'T')">{{ notification.time }}</time>
      </div>
    </template>
  </a-modal>
</template>

<script setup>
import { inject, ref, watch } from 'vue'
import { ClockCircleOutlined } from '@ant-design/icons-vue'
import NotificationMessage from './NotificationMessage.vue'
import { notificationReadKey } from './notification-types.js'

const props = defineProps({
  notification: { type: Object, default: null }
})
defineEmits(['close'])

const notificationRead = inject(notificationReadKey)
const isUnread = ref(false)

watch(() => props.notification?.notificationId, async (notificationId) => {
  isUnread.value = props.notification?.isRead === 0
  if (!notificationId || !isUnread.value) return

  const marked = await notificationRead.markRead({ notificationId })
  if (marked && props.notification?.notificationId === notificationId) isUnread.value = false
}, { immediate: true })
</script>

<style scoped lang="less">
:global(.notification-detail-dialog .ant-modal-content) {
  padding: 0;
  overflow: hidden;
}

:global(.notification-detail-dialog .ant-modal-header),
:global(.notification-detail-dialog .ant-modal-footer) {
  margin: 0;
  background: transparent;
}

.notification-detail-title.notification-message {
  align-items: center;
  padding: 18px 56px 18px 22px;
  border-bottom: 1px solid @border-color;
}

.notification-detail-title :deep(.message-symbol) {
  width: 42px;
  height: 42px;
  font-size: 18px;
}

.notification-detail-title :deep(.message-title) {
  flex: 0 0 100%;
  font-size: 18px;
  line-height: 1.35;
}

.notification-detail-content {
  min-height: 76px;
  max-height: 55vh;
  overflow: auto;
  overflow-wrap: anywhere;
  padding: 16px 22px 20px;
  line-height: 1.7;
  white-space: pre-wrap;
}

.notification-detail-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 7px;
  padding: 10px 22px;
  border-top: 1px solid @border-color;
  color: @text-secondary;
  font-size: 12px;
}
</style>
