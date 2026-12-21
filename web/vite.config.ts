import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import UnoCSS from 'unocss/vite'
import Components from 'unplugin-vue-components/vite'
import Icons from 'unplugin-icons/vite'
import { fileURLToPath, URL } from 'node:url'

// 按组件子路径导入 Element Plus，避免入口文件把全部组件带进产物；样式统一由 main.ts 引入
const EP_GROUPED_COMPONENTS: Record<string, string> = {
  ElMenuItem: 'menu',
  ElMenuItemGroup: 'menu',
  ElSubMenu: 'menu',
  ElBreadcrumbItem: 'breadcrumb',
  ElDropdownItem: 'dropdown',
  ElDropdownMenu: 'dropdown',
  ElFormItem: 'form',
  ElTableColumn: 'table',
  ElTabPane: 'tabs',
  ElOption: 'select',
  ElOptionGroup: 'select',
  ElRadioGroup: 'radio',
  ElRadioButton: 'radio',
  ElCheckboxGroup: 'checkbox',
  ElCheckboxButton: 'checkbox',
  ElCollapseItem: 'collapse',
  ElTimelineItem: 'timeline',
  ElStep: 'steps',
  ElDescriptionsItem: 'descriptions',
  ElCarouselItem: 'carousel',
  ElHeader: 'container',
  ElAside: 'container',
  ElMain: 'container',
  ElFooter: 'container',
  ElButtonGroup: 'button',
  ElAvatarGroup: 'avatar'
}

function toKebab(name: string): string {
  return name.replace(/^El/, '').replace(/([a-z0-9])([A-Z])/g, '$1-$2').toLowerCase()
}

function elementPlusSubpathResolver() {
  return {
    type: 'component' as const,
    resolve(name: string) {
      if (!/^El[A-Z]/.test(name)) return undefined
      const folder = EP_GROUPED_COMPONENTS[name] ?? toKebab(name)
      return { name, from: `element-plus/es/components/${folder}/index` }
    }
  }
}

export default defineConfig({
  plugins: [
    vue(),
    UnoCSS(),
    Components({ dts: false, resolvers: [elementPlusSubpathResolver()] }),
    Icons({ compiler: 'vue3' })
  ],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  server: { port: 5173, proxy: { '/api': 'http://localhost:8080' } },
  build: {
    chunkSizeWarningLimit: 600,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) return undefined
          if (id.includes('/echarts/') || id.includes('/zrender/')) return 'echarts'
          if (id.includes('/element-plus/') || id.includes('/@element-plus/')) return 'element-plus'
          if (
            id.includes('/@vue/') ||
            id.includes('/vue/') ||
            id.includes('/vue-router/') ||
            id.includes('/pinia/')
          ) {
            return 'vue-vendor'
          }
          if (id.includes('/@vueuse/')) return 'vueuse'
          return 'vendor'
        }
      }
    }
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    coverage: {
      provider: 'v8',
      reporter: ['text', 'text-summary'],
      include: ['src/api/**/*.ts', 'src/router/**/*.ts', 'src/directives/**/*.ts', 'src/stores/**/*.ts'],
      exclude: ['src/api/generated/**'],
      thresholds: { lines: 60, functions: 60, branches: 60, statements: 60 }
    }
  }
})
