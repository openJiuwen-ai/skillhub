<template>
  <section aria-labelledby="notification-trigger-title">
    <h2 id="notification-trigger-title" class="m-t-0 m-b-sm text-lg font-semibold">触发通知事件</h2>

    <div class="notification-layout">
      <a-card class="notification-form-card" :body-style="{ padding: '16px 18px' }">
        <a-form layout="vertical" :model="draft" @finish="handleTrigger">
          <div class="notification-targets">
            <a-form-item name="eventType" label="事件类型" required>
              <a-radio-group v-model:value="draft.eventType" button-style="solid" :disabled="isSaving">
                <a-radio-button v-for="type in EVENT_TYPES" :key="type.value" :value="type.value">
                  <component :is="type.icon" class="m-r-xs" aria-hidden="true" />{{ type.label }}
                </a-radio-button>
              </a-radio-group>
            </a-form-item>

            <a-form-item name="receivers" label="接收人" required
              :validate-status="draft.receivers.length > MAX_RECEIVERS ? 'error' : undefined"
              :help="draft.receivers.length > MAX_RECEIVERS ? '每次最多选择 1000 位接收人' : undefined">
              <a-select v-model:value="draft.receivers" mode="multiple" label-in-value show-search
                :filter-option="false" max-tag-count="responsive" :loading="isFinding" :disabled="isSaving"
                :options="receiverOptions" placeholder="搜索姓名或账号，可选择多位用户"
                @search="receiverKeyword = $event" />
              <a-flex v-if="receiverError" align="center" gap="small" class="m-t-xs">
                <span role="status" class="text-prompt">接收人列表加载失败</span>
                <a-button type="link" size="small" :disabled="isSaving" @click="loadUsers">重试</a-button>
              </a-flex>
            </a-form-item>
          </div>

          <a-form-item name="title" label="标题" required>
            <a-input v-model:value="draft.title" :maxlength="255" :disabled="isSaving" show-count
              placeholder="用一句话概括这条通知" />
          </a-form-item>

          <a-form-item name="content" label="内容" required>
            <a-textarea v-model:value="draft.content" :maxlength="4096" :disabled="isSaving" show-count
              :auto-size="{ minRows: 3, maxRows: 8 }" placeholder="说明发生了什么，以及接收人需要做什么" />
          </a-form-item>

          <a-flex align="end" justify="space-between" gap="middle" class="notification-form-footer">
            <a-form-item name="eventId" label="事件 ID（可选）" class="event-id-field !mb-0">
              <a-input v-model:value="draft.eventId" :maxlength="64" :disabled="isSaving" placeholder="留空自动生成" />
            </a-form-item>
            <a-button type="primary" html-type="submit" :loading="isSaving" :disabled="!valid">
              <template #icon><SendOutlined /></template>
              发送通知
            </a-button>
          </a-flex>
        </a-form>
      </a-card>

      <aside>
        <a-card class="notification-preview" size="small" title="通知预览" :body-style="{ padding: 0 }">
          <NotificationMessage :type="previewType" :title="draft.title.trim() || '通知标题'"
            :content="draft.content.trim() || '通知正文'" is-unread />
        </a-card>

        <a-alert v-if="receipt" class="m-t-md" :type="receipt.acceptedCount > 0 ? 'success' : 'info'" show-icon
          :message="receipt.acceptedCount > 0 ? '通知事件已受理' : '本次未新增投递'">
          <template #description>
            <p class="m-b-xs">受理 {{ receipt.acceptedCount }} 人 · 去重 {{ receipt.deduplicatedCount }} 人</p>
            <a-typography-text type="secondary" class="receipt-id"
              :copyable="{ text: receipt.eventId, tooltips: ['复制事件 ID', '已复制'] }">
              事件 ID {{ receipt.eventId }}
            </a-typography-text>
          </template>
        </a-alert>
      </aside>
    </div>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { KeyOutlined, SendOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { confirmAction, useAction, useQuery } from '../use-workspace.js'
import NotificationMessage from './NotificationMessage.vue'
import { NOTIFICATION_TYPES } from './notification-types.js'

const EVENT_TYPES = [
  { value: 'system', ...NOTIFICATION_TYPES.system },
  { value: 'review', ...NOTIFICATION_TYPES.review },
  { value: 'group', ...NOTIFICATION_TYPES.group },
  { value: 'grant', label: '授权', icon: KeyOutlined }
]
const MAX_RECEIVERS = 1000
const draft = ref({ eventType: 'system', receivers: [], title: '', content: '', eventId: '' })
const receiverKeyword = ref('')
const receipt = ref(null)
const { run, isSaving } = useAction()
const { data: users, isLoading: isFinding, error: receiverError, load: loadUsers } = useQuery(() => http.AuthAPI.users({
  keyword: receiverKeyword.value.trim(), status: 'active', pageNum: 1, pageSize: 30
}, { silentError: true, timeout: 10000 }))
const receiverOptions = computed(() => (users.value?.records || []).map(({ userId, name, login }) => ({
  value: userId, label: name && name !== login ? name + ' · ' + login : login || userId
})))
// 授权事件在通知中心归入群组类型。
const previewType = computed(() => draft.value.eventType === 'grant' ? 'group' : draft.value.eventType)
const valid = computed(() => draft.value.receivers.length > 0 && draft.value.receivers.length <= MAX_RECEIVERS &&
  Boolean(draft.value.title.trim() && draft.value.content.trim()))

watch(receiverKeyword, (_value, _previous, onCleanup) => {
  const timer = window.setTimeout(loadUsers, 230)
  onCleanup(() => window.clearTimeout(timer))
}, { immediate: true })

// 确认接收人数后提交事件，并展示后端受理结果。
function handleTrigger() {
  if (!valid.value || isSaving.value) return
  const { eventType, receivers, title, content, eventId } = draft.value
  const payload = {
    eventType,
    receiverIds: receivers.map(({ value }) => value),
    title: title.trim(),
    content: content.trim(),
    eventId: eventId.trim() || 'web-' + Array.from(crypto.getRandomValues(new Uint8Array(16)), (value) => value.toString(16).padStart(2, '0')).join('')
  }
  confirmAction('确认发送通知？', '将向 ' + payload.receiverIds.length + ' 位用户提交这条通知。', async () => {
    if (isSaving.value) return
    draft.value.eventId = payload.eventId
    receipt.value = null
    const result = await run(() => http.OperationsAPI.triggerNotification(payload))
    if (!result) return
    receipt.value = result
    draft.value = { eventType, receivers: [], title: '', content: '', eventId: '' }
  })
}
</script>

<style scoped lang="less">
.notification-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(280px, 1fr);
  align-items: start;
  gap: 16px;
}

.notification-targets {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(320px, 100%), 1fr));
  gap: 0 16px;
}

.notification-form-card :deep(.ant-form-item) {
  margin-bottom: 14px;
}

.notification-form-footer {
  margin-top: 18px;
  padding-top: 12px;
  border-top: 1px solid @border-color;
}

.event-id-field {
  flex: 1;
  max-width: 360px;
}

.notification-preview {
  overflow: hidden;
}

.receipt-id {
  overflow-wrap: anywhere;
}

@media (max-width: 1120px) {
  .notification-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
