<template>
  <a-tag :color="role?.tone || 'default'">{{ role?.label || value || '—' }}</a-tag>
</template>

<script setup>
import { computed } from 'vue'
import { roles } from '../constants.js'

const props = defineProps({ value: { type: String, default: '' } })
const role = computed(() => roles.find(({ value }) => value === props.value))
</script>
