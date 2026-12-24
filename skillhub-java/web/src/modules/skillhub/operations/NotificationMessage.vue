<template>
  <component :is="interactive ? 'button' : 'div'" :type="interactive ? 'button' : undefined"
    class="notification-message" :class="{ 'is-interactive': interactive }">
    <span class="message-symbol" aria-hidden="true"><component :is="kind.icon" /></span>
    <span class="message-copy">
      <span class="message-subject">
        <span class="message-title">
          <strong>{{ title }}</strong>
          <span v-if="isUnread" class="sr-only">未读</span>
        </span>
        <a-tag v-if="showTypeTag" :color="kind.tone" class="!mr-0">{{ kind.label }}</a-tag>
      </span>
      <span v-if="content" class="message-text">{{ content }}</span>
    </span>
    <time v-if="time" :title="time" :datetime="time.replace(' ', 'T')">{{ time.slice(0, 16) }}</time>
  </component>
</template>

<script setup>
import { computed } from 'vue'
import { NOTIFICATION_TYPES } from './notification-types.js'

const props = defineProps({
  type: { type: String, default: 'system' },
  title: { type: String, required: true },
  content: { type: String, default: '' },
  time: { type: String, default: '' },
  isUnread: Boolean,
  showTypeTag: { type: Boolean, default: true },
  interactive: Boolean
})

const kind = computed(() => NOTIFICATION_TYPES[props.type] || NOTIFICATION_TYPES.system)
</script>

<style scoped lang="less">
.notification-message {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  width: 100%;
  border: 0;
  padding: 18px 22px;
  background: transparent;
  text-align: start;

  &.is-interactive {
    cursor: pointer;
    &:hover { background: #f6f6f6; }
  }

  time {
    flex: none;
    color: #546682;
    font-size: 12px;
  }
}

.message-symbol {
  display: grid;
  flex: none;
  width: 36px;
  height: 36px;
  place-items: center;
  border-radius: 10px;
  background: #e9f0ff;
  color: #315fd4;
}

.message-copy {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.message-subject {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  color: #172b49;
}

.message-title { min-width: 0; max-width: 100%; }

.message-text {
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  margin-top: 4px;
  color: #536782;
  white-space: pre-line;
}
</style>
