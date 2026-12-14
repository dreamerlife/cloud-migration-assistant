import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import 'virtual:uno.css'
import './styles/design-tokens.scss'
import './styles/global.scss'
import App from './App.vue'
import { router } from './router'
import { vPerm } from './directives/perm'

const app = createApp(App)
app.use(createPinia()).use(router).use(ElementPlus, { locale: zhCn })
app.directive('perm', vPerm)
app.mount('#app')
