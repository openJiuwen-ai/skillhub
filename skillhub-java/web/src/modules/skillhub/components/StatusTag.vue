<template>
  <a-tag :color="statusMap[value]?.[1] || 'default'">{{ statusMap[value]?.[0] || value || '—' }}</a-tag>
</template>

<script setup>
import { statusMap } from '../constants.js'

defineProps({ value: { type: String, default: '' } })
</script>
