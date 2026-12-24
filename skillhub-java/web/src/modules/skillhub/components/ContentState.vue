<template>
  <a-result v-if="error" :status="status" :title="title" :sub-title="detail">
    <template #extra>
      <a-button v-if="status === 'error'" @click="$emit('retry')">重试</a-button>
      <PageBackButton v-else :to="{ name: 'dashboard' }" label="返回总览" />
    </template>
  </a-result>
  <div v-else-if="loading" aria-busy="true" role="status" aria-label="正在加载内容">
    <slot name="loading">
      <a-skeleton active :paragraph="{ rows: 4 }" />
    </slot>
  </div>
  <div v-else-if="empty" class="py-9">
    <a-empty :description="emptyText">
      <slot name="empty" />
    </a-empty>
  </div>
  <slot v-else />
</template>

<script setup>
import { computed } from 'vue'
import PageBackButton from './PageBackButton.vue'

const props = defineProps({
  loading: Boolean,
  error: { type: Object, default: null },
  empty: Boolean,
  emptyText: { type: String, default: '暂无数据' }
})

defineEmits(['retry'])

const status = computed(() => {
  const code = props.error?.response?.status
  return code === 403 || code === 404 ? String(code) : 'error'
})
const title = computed(() => ({ 403: '无权访问', 404: '资源未找到', error: '暂时无法显示' })[status.value])
const detail = computed(() => props.error?.message || '请稍后重试')
</script>
