import { BellOutlined, SafetyCertificateOutlined, TeamOutlined } from '@ant-design/icons-vue'

export const notificationReadKey = Symbol('notificationRead')

export const NOTIFICATION_TYPES = {
  review: { label: '审核', icon: SafetyCertificateOutlined, tone: 'blue' },
  group: { label: '群组', icon: TeamOutlined, tone: 'purple' },
  system: { label: '系统', icon: BellOutlined, tone: 'cyan' }
}
