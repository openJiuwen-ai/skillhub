<template>
  <section>
    <PageHeader title="资产市场" description="搜索或按分类浏览 Skill、连接器与智能体资产。" />

    <div class="market-layout">
      <aside class="market-filters" aria-label="分类和标签筛选">
        <a-card size="small" class="filter-card">
          <h2 class="filter-heading m-b-sm">资产分类</h2>
          <div class="category-list" role="group" aria-label="资产分类">
            <a-button
              v-for="item in categoryChoices"
              :key="item.value"
              type="text"
              class="filter-choice category-choice"
              :class="{ 'is-selected': filters.categoryId === item.value }"
              :aria-pressed="filters.categoryId === item.value"
              @click="search({ categoryId: item.value })"
            >
              <span class="truncate" :title="item.label">{{ item.label }}</span>
              <span v-if="item.count != null" class="filter-count">{{ item.count }}</span>
            </a-button>
            <p v-if="catalog && categoryChoices.length === 1" class="filter-hint">暂无可用分类</p>
          </div>
        </a-card>

        <a-card size="small" class="filter-card">
          <h2 class="filter-heading m-b-sm">资产标签</h2>
          <a-flex v-if="visibleTags.length" wrap="wrap" :gap="6" role="group" aria-label="资产标签">
            <a-button
              v-for="item in visibleTags"
              :key="item.value"
              size="small"
              class="filter-choice tag-choice"
              :class="{ 'is-selected': filters.tag === item.value }"
              :aria-pressed="filters.tag === item.value"
              :title="item.value"
              @click="handleTag(item.value)"
            >
              <span class="truncate">{{ item.value }}</span>
            </a-button>
          </a-flex>
          <p v-else-if="catalog" class="filter-hint">暂无可用标签</p>
          <a-input-search v-model:value="tagInput" size="small" :maxlength="64" class="m-t-sm" placeholder="输入完整标签"
            aria-label="按完整标签筛选" @search="applyTagSearch" />
          <a-button
            v-if="tags.length > TAG_LIMIT"
            type="link"
            size="small"
            class="tag-toggle m-t-xs"
            :aria-expanded="showAllTags"
            @click="showAllTags = !showAllTags"
          >{{ showAllTags ? '收起标签' : '查看全部 ' + tags.length + ' 个标签' }}</a-button>
        </a-card>

        <a-alert v-if="catalogError" type="warning" show-icon message="筛选选项加载失败">
          <template #action><a-button type="link" size="small" @click="loadCatalog">重试</a-button></template>
        </a-alert>
      </aside>

      <div class="market-results">
        <a-card size="small" class="filter-card m-b-md">
          <a-flex wrap="wrap" :gap="6" class="type-row" role="group" aria-label="资产类型">
            <a-button
              v-for="item in typeChoices"
              :key="item.value"
              type="text"
              class="filter-choice type-choice"
              :class="{ 'is-selected': filters.type === item.value }"
              :aria-pressed="filters.type === item.value"
              @click="search({ type: item.value })"
            >
              {{ item.label }} <span v-if="item.count != null" class="filter-count">{{ item.count }}</span>
            </a-button>
          </a-flex>

          <a-flex align="center" wrap="wrap" :gap="10" class="m-t-sm">
            <a-input-search
              v-model:value="keyword"
              class="market-search"
              placeholder="搜索名称、描述或标签"
              aria-label="搜索资产"
              :maxlength="512"
              enter-button="搜索"
              allow-clear
              @search="handleSearch"
            />
            <a-radio-group :value="filters.view" button-style="solid" aria-label="资产展示方式" @change="update({ view: $event.target.value })">
              <a-radio-button value="cards">卡片</a-radio-button>
              <a-radio-button value="table">列表</a-radio-button>
            </a-radio-group>
          </a-flex>

          <a-flex v-if="activeFilters.length" align="center" wrap="wrap" :gap="6" class="active-filters m-t-sm" aria-label="已选筛选条件">
            <a-tag v-for="item in activeFilters" :key="item.key" color="blue" closable @close="handleRemoveFilter(item.key)">
              {{ item.label }}
            </a-tag>
            <a-button type="link" size="small" @click="handleClearFilters">清除筛选</a-button>
          </a-flex>
        </a-card>

        <p class="result-count m-b-sm" aria-live="polite" aria-atomic="true">
          <template v-if="isLoading">正在查找资产…</template>
          <template v-else-if="!error">共 <strong>{{ data?.total || 0 }}</strong> 项资产<span v-if="data?.degraded"> · 当前使用备用检索</span></template>
        </p>

        <ContentState :loading="isLoading" :error="error" :empty="!isLoading && !rows.length" :empty-text="emptyText" @retry="load">
          <template #empty><a-button v-if="activeFilters.length" @click="handleClearFilters">清除筛选</a-button></template>
          <template #loading>
            <TableSkeleton v-if="filters.view === 'table'" :columns="columns" :scroll="assetListScroll(columns)" size="middle" table-layout="fixed" />
            <div v-else class="market-grid">
              <a-card v-for="index in 6" :key="index"><a-skeleton active avatar :paragraph="{ rows: 3 }" /></a-card>
            </div>
          </template>
          <div v-if="filters.view !== 'table'" class="market-grid">
            <AssetCard
              v-for="asset in rows"
              :key="asset.id"
              :asset="asset"
              :from="route.fullPath"
              :selected-tag="filters.tag"
              @select-tag="handleTag"
            />
          </div>
          <AssetListTable v-else :rows="rows" :columns="columns" :asset-link="assetLink" />
        </ContentState>

        <a-pagination v-if="!error && data?.total" class="flex justify-end m-t-lg" :current="data.pageNum" :page-size="data.pageSize" :total="data.total"
          :disabled="isLoading" :page-size-options="['9', '18', '36']" show-size-changer @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { assetTypes, optionLabel } from '../constants.js'
import { readPage, useListState, useQuery } from '../use-workspace.js'
import PageHeader from '../components/PageHeader.vue'
import ContentState from '../components/ContentState.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import AssetListTable from './AssetListTable.vue'
import AssetCard from './AssetCard.vue'
import { ASSET_LIST_COLUMNS, assetCategories, assetListScroll, marketAsset } from './asset-data.js'

const TAG_LIMIT = 12
const session = useAuthStore()
const { route, filters, keyword, update, search } = useListState({
  keyword: '', type: '', categoryId: '', tag: '', view: 'cards', pageNum: 1, pageSize: 9
})
const { data, error, isLoading, load } = useQuery(() => {
  const { keyword, type, categoryId, tag, pageNum, pageSize } = filters.value
  const term = keyword.trim()
  return readPage(http.AssetAPI.list, {
    keyword: term || undefined,
    sort: term ? 'relevance' : 'latest',
    assetType: type || undefined,
    categoryId: categoryId || undefined,
    tags: tag ? [tag] : undefined,
    pageNum, pageSize
  }, { silentError: true })
})
const { data: catalog, error: catalogError, load: loadCatalog } = useQuery(() =>
  http.AssetAPI.list({ pageNum: 1, pageSize: 100 }, { silentError: true })
)
const rows = computed(() => (data.value?.records || []).map(marketAsset))
const tagInput = ref('')
const showAllTags = ref(false)
const typeChoices = [{ value: '', label: '全部类型' }, ...assetTypes]
const facetRows = computed(() => [...(catalog.value?.records || []), ...(data.value?.records || [])])
const categoryChoices = computed(() => {
  const items = assetCategories(facetRows.value)
  const selected = filters.value.categoryId
  if (selected && !items.some(({ value }) => value === selected)) items.push({ value: selected, label: selected })
  return [{ value: '', label: '全部分类' }, ...items]
})
const tags = computed(() => [...new Set(facetRows.value.flatMap((item) => item.tags || []).concat(filters.value.tag).filter(Boolean))]
  .map((value) => ({ value })))
const visibleTags = computed(() => {
  if (showAllTags.value) return tags.value
  const items = tags.value.slice(0, TAG_LIMIT)
  const selected = tags.value.find(({ value }) => value === filters.value.tag)
  return selected && !items.includes(selected) ? [...items, selected] : items
})
const activeFilters = computed(() => {
  const { keyword, type, categoryId, tag } = filters.value
  return [
    keyword && { key: 'keyword', label: '关键词 ' + keyword },
    type && { key: 'type', label: optionLabel(assetTypes, type) },
    categoryId && { key: 'categoryId', label: categoryChoices.value.find(({ value }) => value === categoryId)?.label || categoryId },
    tag && { key: 'tag', label: tag }
  ].filter(Boolean)
})
const emptyText = computed(() => activeFilters.value.length ? '没有匹配的资产，可以移除一项筛选或更换关键词。' : '暂无可浏览的资产')
const columns = ASSET_LIST_COLUMNS

/** 生成保留市场筛选位置的资产详情链接。 */
function assetLink(record) {
  return { name: 'asset-detail', params: { id: record.id }, query: { from: route.fullPath } }
}

function handleSearch(value) {
  search({ keyword: value.trim(), sort: undefined })
}

function applyTagSearch(value) {
  const tag = value.trim()
  if (/[,，\x00-\x1f\x7f]/.test(tag)) {
    message.warning('标签不能包含逗号或控制字符')
    return
  }
  search({ tag })
}

function handleTag(tag) {
  search({ tag: filters.value.tag === tag ? '' : tag })
}

function handleRemoveFilter(key) {
  if (key === 'keyword') keyword.value = ''
  search({ [key]: '' })
}

function handleClearFilters() {
  keyword.value = ''
  tagInput.value = ''
  search({ keyword: '', type: '', categoryId: '', tag: '', sort: undefined, dimension: undefined })
}

watch(() => session.user?.id, () => {
  data.value = null
  catalog.value = null
  loadCatalog()
}, { immediate: true })
watch([
  ...['keyword', 'type', 'categoryId', 'tag', 'pageNum', 'pageSize'].map((key) => () => filters.value[key]),
  () => session.user?.id
], load, { immediate: true })
</script>

<style scoped lang="less">
.market-layout {
  display: grid;
  grid-template-columns: 218px minmax(0, 1fr);
  align-items: start;
  gap: 20px;
}

.market-filters {
  display: grid;
  align-content: start;
  gap: 14px;
}

.filter-card {
  border-color: #e1e7f2;
  border-radius: 12px;
}

.filter-heading {
  color: #263858;
  font-size: 14px;
  font-weight: 650;
}


.category-list {
  display: grid;
  gap: 3px;
}

.filter-choice {
  min-width: 0;
  color: #40516c;

  &.is-selected {
    background: #eaf1ff;
    color: #184fc5;
    font-weight: 600;
  }

  &:focus-visible {
    outline: 2px solid @primary-color;
    outline-offset: 1px;
  }
}

.category-choice {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding-inline: 8px;
  text-align: start;
}

.type-row {
  padding-bottom: 9px;
  border-bottom: 1px solid #ecf0f7;
}

.type-choice {
  padding-inline: 10px;
}

.filter-count {
  flex: none;
  min-width: 18px;
  padding-inline: 3px;
  border-radius: 5px;
  background: #f0f3f8;
  color: #50627e;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  text-align: center;
}

.is-selected .filter-count {
  background: #dbe8ff;
  color: #194db7;
}

.tag-choice {
  display: inline-flex;
  max-width: 100%;
  align-items: center;
  gap: 2px;
  padding-inline: 6px;
  border-color: #dde6f3;
  border-radius: 7px;
}

.tag-toggle {
  padding-inline: 0;
}

.filter-hint,
.result-count {
  min-height: 20px;
  color: #52647f;
  font-size: 13px;
}

.market-search {
  flex: 1 1 250px;
  width: auto;
}


.active-filters :deep(.ant-tag) {
  max-width: 100%;
  margin-inline-end: 0;
  white-space: normal;
  overflow-wrap: anywhere;
}

.market-results {
  min-width: 0;
  container-type: inline-size;
}

.market-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

@container (max-width: 870px) {
  .market-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 1320px) {
  .market-layout { grid-template-columns: 196px minmax(0, 1fr); gap: 14px; }
}
</style>
