import { createPinia, type Pinia } from 'pinia'
import piniaPluginPersistedstate from 'pinia-plugin-persistedstate'

/** 应用 Pinia 实例：启用 QDS-FE 技术栈约定的持久化插件 */
export function createCmaPinia(): Pinia {
  return createPinia().use(piniaPluginPersistedstate)
}
