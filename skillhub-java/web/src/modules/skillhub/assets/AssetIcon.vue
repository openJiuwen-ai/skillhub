<template>
  <span class="asset-icon" :class="'type-' + type" aria-hidden="true">
    <component :is="icons[type] || AppstoreOutlined" />
  </span>
</template>

<script setup>
import {
  ApiOutlined, ApartmentOutlined, AppstoreOutlined, BlockOutlined, DeploymentUnitOutlined, FileDoneOutlined
} from '@ant-design/icons-vue'

defineProps({ type: { type: String, required: true } })

const icons = {
  skill: FileDoneOutlined, swarmskill: ApartmentOutlined, 'agent-plugin': BlockOutlined,
  'agent-mcp': ApiOutlined, 'agent-template': AppstoreOutlined, 'agent-group': DeploymentUnitOutlined
}
</script>

<style scoped lang="less">
.asset-icon {
  --start: #397cff;
  --end: #5644ed;
  display: grid;
  flex: none;
  place-items: center;
  width: 2em;
  height: 2em;
  color: #fff;
  border-radius: .57em;
  background: linear-gradient(140deg, var(--start), var(--end));
  box-shadow: inset 0 1px 1px #ffffff52, 0 .24em .57em color-mix(in srgb, var(--end) 19%, transparent);
}

.type-swarmskill { --start: #9975fa; --end: #6743d8; }
.type-agent-plugin { --start: #1bbfd0; --end: #1379b2; }
.type-agent-mcp { --start: #ed6a9c; --end: #c43475; }
.type-agent-template { --start: #34c79d; --end: #098b80; }
.type-agent-group { --start: #ffb157; --end: #e2672e; }
</style>
