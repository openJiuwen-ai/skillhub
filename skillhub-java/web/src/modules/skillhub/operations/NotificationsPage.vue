<template>
  <section>
    <PageHeader title="通知中心" />
    <a-card :body-style="{ padding: 0 }">
      <a-flex class="inbox-toolbar" align="center" justify="space-between" wrap="wrap" gap="small">
        <FilterPills label="通知范围" :options="scopes" :value="scope" @change="search({ scope: $event })" />
        <a-space>
          <a-select :value="filters.type || undefined" :options="types" placeholder="全部类型"
            aria-label="通知类型" allow-clear class="!w-[130px]" @change="search({ type: $event })" />
          <a-tooltip title="刷新通知">
            <a-button type="text" aria-label="刷新通知" :loading="isLoading" @click="load">
              <template #icon><ReloadOutlined /></template>
            </a-button>
          </a-tooltip>
        </a-space>
      </a-flex>

      <ContentState :loading="isLoading" :error="error" :empty="!rows.length"
        :empty-text="scope === 'unread' ? '暂无未读通知' : '暂无通知'" @retry="load">
        <template #loading><a-skeleton class="p-6" active avatar :paragraph="{ rows: 4 }" /></template>
        <template #empty>
          <a-button v-if="scope === 'unread'" type="link" @click="search({ scope: 'all' })">查看全部通知</a-button>
          <a-button v-else-if="filters.type" type="link" @click="search({ type: '' })">清除类型筛选</a-button>
          <span v-else class="text-prompt">审核结果、群组动态和系统消息会显示在这里。</span>
        </template>
        <ul class="message-list">
          <li v-for="item in rows" :key="item.notificationId" class="message">
            <NotificationMessage :type="item.type" :title="item.title" :content="item.content"
              :time="item.time" :is-unread="item.isRead === 0" interactive @click="selected = item" />
          </li>
        </ul>
        <a-flex v-if="data?.total > data?.pageSize" class="inbox-toolbar" align="center" justify="end">
          <a-pagination :total="data.total" :current="data.pageNum" :page-size="data.pageSize" show-size-changer
            @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
        </a-flex>
      </ContentState>
    </a-card>

    <NotificationDetail :notification="selected" @close="selected = null" />
  </section>
</template>

<script setup>
import { computed, inject, ref, watch } from 'vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { formatDate, readPage, useListState, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import FilterPills from '../components/FilterPills.vue'
import PageHeader from '../components/PageHeader.vue'
import NotificationDetail from './NotificationDetail.vue'
import NotificationMessage from './NotificationMessage.vue'
import { notificationReadKey, NOTIFICATION_TYPES } from './notification-types.js'

const { filters, update, search } = useListState({ scope: 'all', type: '', pageNum: 1, pageSize: 10 })
const notificationRead = inject(notificationReadKey)
const scope = computed(() => filters.value.scope === 'unread' ? 'unread' : 'all')
const types = Object.entries(NOTIFICATION_TYPES).map(([value, { label }]) => ({ value, label }))
const scopes = [{ value: 'all', label: '全部通知' }, { value: 'unread', label: '未读' }]
const { data, error, isLoading, load } = useQuery(() => readPage(
  http.OperationsAPI.notifications, { ...filters.value, unread: scope.value === 'unread' }, { silentError: true }
))
const selected = ref(null)
const rows = computed(() => (data.value?.records || []).map((item) => ({
  ...item,
  time: formatDate(item.createTime).replace('T', ' ')
})))

watch([filters, notificationRead.revision], load, { immediate: true })
</script>

<style scoped lang="less">
.inbox-toolbar { padding: 16px 22px; border-bottom: 1px solid #e9edf5; }
.message-list { margin: 0; padding: 0; list-style: none; }
.message + .message { border-top: 1px solid #edf0f6; }
</style>
