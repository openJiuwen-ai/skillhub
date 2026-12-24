import { createApp } from 'vue'
import 'ant-design-vue/dist/reset.css'
import '@/assets/css/base.less'
import '@/assets/css/global.css'
import setupPlugins from '@/plugins/index.js'
import App from './App.vue'

createApp(App).use(setupPlugins).mount('#app')
