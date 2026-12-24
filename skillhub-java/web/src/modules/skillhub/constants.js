export const assetTypes = [
  { value: 'skill', label: 'Skill', short: 'SK', tone: 'blue' },
  { value: 'swarmskill', label: 'SwarmSkill', short: 'SW', tone: 'geekblue' },
  { value: 'agent-plugin', label: '插件', short: 'PL', tone: 'cyan' },
  { value: 'agent-mcp', label: 'MCP 连接器', short: 'MC', tone: 'purple' },
  { value: 'agent-template', label: '专家', short: 'EX', tone: 'green' },
  { value: 'agent-group', label: '专家团', short: 'TE', tone: 'gold' }
]

export const roles = [
  { value: 'USER', label: '普通用户', tone: 'default' },
  { value: 'REVIEWER', label: '审核员', tone: 'blue' },
  { value: 'SYSTEM_ADMIN', label: '系统管理员', tone: 'red' }
]

export const groupTypes = [
  { value: 'user', label: '用户组' },
  { value: 'app', label: '应用组' },
  { value: 'agent', label: '智能体组' }
]

export const providerNames = { gitcode: 'GitCode', github: 'GitHub', agentos: 'AgentOS' }
export const visibilityOptions = [{ value: 'public', label: '公开' }, { value: 'private', label: '私有' }]

export const statusMap = {
  draft: ['草稿', 'default'], published: ['已发布', 'green'], offline: ['已下架', 'default'],
  deprecated: ['已废弃', 'default'], DRAFT: ['草稿', 'default'], PENDING: ['待审核', 'orange'],
  APPROVED: ['已通过', 'green'], REJECTED: ['已驳回', 'red'], scanning: ['扫描中', 'processing'],
  pending: ['待处理', 'orange'], approved: ['已通过', 'green'], rejected: ['已驳回', 'red'],
  done: ['已完成', 'green'], failed: ['失败', 'red'], running: ['运行中', 'processing'],
  active: ['启用', 'green'], disabled: ['停用', 'default'], syncing: ['同步中', 'processing'],
  success: ['成功', 'green'], partial_failure: ['部分失败', 'orange'], open: ['待处理', 'orange'],
  resolved: ['已解决', 'green'], public: ['公开', 'blue'], private: ['私有', 'purple']
}

export function optionLabel(options, value) {
  return options.find((entry) => entry.value === value)?.label || value || '—'
}

export function toOptions(values) {
  return Object.entries(values).map(([value, label]) => ({ value, label }))
}
