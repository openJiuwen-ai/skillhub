<template>
  <a-flex align="center" gap="small">
    <a-avatar class="flex-none bg-[#e9efff] text-brand" aria-hidden="true">{{ initial }}</a-avatar>
    <span>{{ displayName }}</span>
  </a-flex>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  name: {
    type: String,
    default: ''
  }
})

const displayName = computed(() => props.name?.trim() || '未知用户')
const initial = computed(() => Array.from(displayName.value)[0])
</script>
