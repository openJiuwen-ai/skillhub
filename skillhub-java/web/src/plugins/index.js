import Antd from 'ant-design-vue'
import { setupRouter } from '@/router/index.js'
import { setupStore } from '@/store/index.js'

export default {
  install(app) {
    setupStore(app)
    setupRouter(app)
    app.use(Antd)
  }
}
