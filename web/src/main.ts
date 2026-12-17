import { createApp } from 'vue'
import 'element-plus/dist/index.css'
import 'virtual:uno.css'
import './styles/design-tokens.scss'
import './styles/global.scss'
import App from './App.vue'
import { router } from './router'
import { i18n } from './i18n'
import { createCmaPinia } from './stores/pinia'
import { vPerm } from './directives/perm'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { setUnauthorizedHandler } from './api/http'

const app = createApp(App)
app.use(createCmaPinia()).use(i18n).use(router)
app.directive('perm', vPerm)
// 组件按子路径自动导入，v-loading 需单独注册
app.directive('loading', ElLoadingDirective)
setUnauthorizedHandler(() => {
  const current = router.currentRoute.value
  if (current.name === 'login') return
  router.replace({ name: 'login', query: { redirect: current.fullPath } })
})
app.mount('#app')
