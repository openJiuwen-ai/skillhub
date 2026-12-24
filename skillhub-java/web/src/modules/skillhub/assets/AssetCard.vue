<template>
  <article class="asset-card" :class="'type-' + asset.type">
    <header class="asset-header">
      <AssetIcon :type="asset.type" class="card-icon" />
      <h3 class="asset-title">
        <router-link class="asset-name" :to="destination" :title="asset.name">
          <span class="text-ellipsis">{{ asset.name }}</span>
        </router-link>
      </h3>
      <span class="asset-type">{{ type?.label || '资产' }}</span>
      <a-flex class="version" align="center" :gap="7">
        <span v-if="asset.key" class="text-ellipsis" :title="asset.key">{{ asset.key }}</span>
        <span v-if="asset.currentVersion" class="version-number text-ellipsis" :title="asset.currentVersion">v{{ asset.currentVersion }}</span>
      </a-flex>
    </header>

    <p class="asset-description text-ellipsis-2" :title="asset.description">{{ asset.description || '暂无描述' }}</p>
    <a-flex class="asset-tags" :gap="6">
      <a-button
        v-for="tag in asset.tags?.slice(0, 3) || []"
        :key="tag"
        size="small"
        class="asset-tag"
        :aria-label="(selectedTag === tag ? '取消筛选标签 ' : '按标签筛选 ') + tag"
        :aria-pressed="selectedTag === tag"
        :title="tag"
        @click="$emit('select-tag', tag)"
      ><span class="text-ellipsis">{{ tag }}</span></a-button>
    </a-flex>

    <a-flex class="byline" align="center" justify="space-between" :gap="10">
      <a-flex class="min-w-0" align="center" :gap="5">
        <UserOutlined aria-hidden="true" />
        <span class="text-ellipsis" :title="asset.owner">{{ asset.owner }}</span>
      </a-flex>
      <span v-if="asset.updatedAt" class="shrink-0" :title="updatedAt">更新于 {{ updatedAt.slice(0, 10) }}</span>
    </a-flex>

    <footer class="asset-footer">
      <span class="text-prompt">{{ asset.categoryName || '未分类' }}</span>
      <router-link :to="destination" class="asset-card-more">查看详情 <ArrowRightOutlined /></router-link>
    </footer>
  </article>
</template>

<script setup>
import { computed } from 'vue'
import { ArrowRightOutlined, UserOutlined } from '@ant-design/icons-vue'
import { assetTypes } from '../constants.js'
import { formatDate } from '../use-workspace.js'
import AssetIcon from './AssetIcon.vue'

const props = defineProps({
  asset: { type: Object, required: true },
  from: { type: String, required: true },
  selectedTag: { type: String, default: '' }
})

defineEmits(['select-tag'])

const type = computed(() => assetTypes.find(({ value }) => value === props.asset.type))
const destination = computed(() => ({
  name: 'asset-detail', params: { id: props.asset.id }, query: { from: props.from }
}))
const updatedAt = computed(() => formatDate(props.asset.updatedAt))
</script>

<style scoped lang="less">
.asset-card {
  container-type: inline-size;
  --tint: #eff1ff;
  --ink: #414bcb;
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 17px 18px 13px;
  border: 1px solid #e1e7f3;
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 2px 5px #253e6d04;
  transition: border-color .16s, box-shadow .16s;

  &:hover, &:focus-within {
    border-color: #aac1ff;
    box-shadow: 0 7px 22px #294f9b14;
  }
}

.type-swarmskill { --tint: #f3eeff; --ink: #6641be; }
.type-agent-plugin { --tint: #e5f8fc; --ink: #08768e; }
.type-agent-mcp { --tint: #fff0f6; --ink: #b32767; }
.type-agent-template { --tint: #e4f8f2; --ink: #087966; }
.type-agent-group { --tint: #fff2e3; --ink: #a85413; }

.asset-header {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 3px 10px;
}

.card-icon {
  grid-row: span 2;
  font-size: 21px;
}

.asset-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
}

.asset-name {
  min-width: 0;
  color: #172540;
  span { display: block; }
  &::after { content: ''; position: absolute; inset: 0; border-radius: 16px; }
  &:hover { color: #245bd7; }
  &:focus-visible { outline: none; }
  &:focus-visible::after { outline: 2px solid @primary-color; outline-offset: 2px; }
}

.asset-type {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  white-space: nowrap;
  font-size: 12px;
  font-weight: 600;
}

.asset-type {
  color: var(--ink);
  background: var(--tint);
  border-radius: 7px;
  padding: 2px 8px;
  line-height: 19px;
}

.version {
  grid-column: 2 / -1;
  color: #687a97;
  font: 12px/17px ui-monospace, Consolas, monospace;
  .version-number { flex: none; max-width: 55%; }
  span + span { border-left: 1px solid #d8e0ed; padding-left: 7px; line-height: 14px; }
}

.asset-description {
  margin: 12px 0 10px;
  color: #4c5e79;
  font-size: 14px;
  line-height: 21px;
  min-height: 42px;
  overflow-wrap: anywhere;
}

.asset-tags { min-height: 22px; }
.asset-tag {
  position: relative;
  display: inline-flex;
  align-items: center;
  min-width: 0;
  height: 22px;
  padding-inline: 8px;
  border-color: #e1e7f1;
  background: #fafbfe;
  color: #50627e;
  font-size: 12px;
  box-shadow: none;

  &[aria-pressed='true'], &:hover { border-color: #b2c8ff; background: #eef4ff; color: #245bd7; }
}

.byline, .asset-footer {
  color: #667793;
  font-size: 12px;
  line-height: 18px;
}

.byline { padding-block: 11px; }
.asset-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px dashed #e0e7f3;
  font-variant-numeric: tabular-nums;
}

.asset-card-more {
  position: relative;
  margin-left: auto;
  font-weight: 600;
}

@container (max-width: 310px) {
  .asset-header { column-gap: 8px; }
  .card-icon { font-size: 18px; }
  .asset-type { padding-inline: 6px; }
  .asset-footer { column-gap: 9px; }
}
</style>
