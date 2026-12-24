<template>
  <a-table
    class="asset-list-table"
    :row-key="rowKey"
    size="middle"
    table-layout="fixed"
    :data-source="rows"
    :columns="columns"
    :pagination="false"
    :row-selection="rowSelection"
    :scroll="tableScroll"
  >
    <template #bodyCell="{ column, record }">
      <component
        v-if="column.key === 'name'"
        :is="assetLink ? RouterLink : 'div'"
        class="flex items-center gap-sm"
        :to="assetLink?.(record)"
        :title="record.name"
      >
        <AssetIcon :type="record.type" class="font-md" />
        <span class="flex flex-column flex-1 min-w-0">
          <span class="text-ellipsis">{{ record.name }}</span>
          <span v-if="record.key" class="text-ellipsis font-xs text-prompt font-mono" :title="record.key">{{ record.key }}</span>
        </span>
      </component>
      <a-tag v-else-if="column.key === 'type'" :color="assetTypes.find(({ value }) => value === record.type)?.tone">{{ optionLabel(assetTypes, record.type) }}</a-tag>
      <a-tag v-else-if="column.key === 'status'" :color="record.status === 'draft' ? 'default' : 'green'">
        {{ record.status === 'draft' ? '草稿' : '已上架' }}
      </a-tag>
      <span v-else-if="column.key === 'updatedAt'" class="update-time" :title="formatDate(record.updatedAt)">
        {{ formatDate(record.updatedAt).slice(0, 16) }}
      </span>
      <slot v-else-if="column.key === 'actions'" name="actions" :record="record" />
    </template>
  </a-table>
</template>

<script setup>
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { assetTypes, optionLabel } from '../constants.js'
import { formatDate } from '../use-workspace.js'
import AssetIcon from './AssetIcon.vue'
import { assetListScroll } from './asset-data.js'

const props = defineProps({
  rows: { type: Array, required: true },
  columns: { type: Array, required: true },
  assetLink: { type: Function, default: null },
  rowSelection: { type: Object, default: undefined }
})

const tableScroll = computed(() => {
  const { x } = assetListScroll(props.columns)
  return { x: x + (Number(props.rowSelection?.columnWidth) || 0) }
})

/** 使用版本标识区分同一资产的多条草稿。 */
function rowKey(record) {
  return record.status === 'draft' ? record.versionId || record.id : record.id
}
</script>

<style scoped lang="less">
.asset-list-table :deep(.ant-tag) {
  margin-inline-end: 0;
}

.update-time {
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
</style>
