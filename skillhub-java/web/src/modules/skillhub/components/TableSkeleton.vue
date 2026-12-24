<template>
  <a-table aria-hidden="true" :columns="columns" :data-source="placeholderRows" :pagination="false" row-key="id">
    <template #bodyCell>
      <a-skeleton-input active size="small" class="cell-skeleton" />
    </template>
  </a-table>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  columns: { type: Array, required: true },
  rows: { type: Number, default: 4 }
})
const placeholderRows = computed(() => Array.from({ length: props.rows }, (_, id) => ({ id })))
</script>

<style scoped lang="less">
.cell-skeleton {
  display: block;
  width: 66%;
  max-width: 160px;

  :deep(.ant-skeleton-input) {
    width: 100%;
    min-width: 0;
  }
}
</style>
