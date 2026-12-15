import { createApp } from 'vue'
import { createPinia } from 'pinia'
import 'element-plus/dist/index.css'
import 'virtual:uno.css'
import './styles/design-tokens.scss'
import './styles/global.scss'
import App from './App.vue'
import { router } from './router'
import { vPerm } from './directives/perm'
import { setUnauthorizedHandler } from './api/http'

const app = createApp(App)
app.use(createPinia()).use(router)
app.directive('perm', vPerm)
setUnauthorizedHandler(() => {
  const current = router.currentRoute.value
  if (current.name === 'login') return
  router.replace({ name: 'login', query: { redirect: current.fullPath } })
})
app.mount('#app')
