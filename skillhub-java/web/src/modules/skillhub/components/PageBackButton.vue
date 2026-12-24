<template>
  <router-link v-slot="{ href, navigate }" :to="to" custom>
    <a-button :href="href" size="small" class="page-back-button" @click="navigate">
      <template #icon><ArrowLeftOutlined aria-hidden="true" /></template>
      {{ label }}
    </a-button>
  </router-link>
</template>

<script setup>
import { ArrowLeftOutlined } from '@ant-design/icons-vue'

defineProps({
  to: { type: [String, Object], required: true },
  label: { type: String, required: true }
})
</script>

<style scoped lang="less">
.page-back-button { flex: none; }
</style>
